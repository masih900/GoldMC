package com.goldmc.launcher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.CodeVerifierUtil
import net.openid.appauth.ResponseTypeValues
import net.openid.appauth.TokenResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.coroutines.resume

data class MicrosoftOAuthConfig(
    val clientId: String,
    val redirectUri: String = "com.goldmc.launcher:/oauth2redirect",
    val scopes: List<String> = listOf("XboxLive.signin", "offline_access")
) {
    fun validate(): String? = when {
        clientId.isBlank() -> "Microsoft OAuth client ID has not been configured."
        !redirectUri.startsWith("com.goldmc.launcher:/") ->
            "Redirect URI must match the GoldMC Android redirect registered in Microsoft Entra."
        scopes.none { it.equals("XboxLive.signin", true) } ->
            "XboxLive.signin scope is required for Minecraft authentication."
        else -> null
    }
}

data class MinecraftSession(
    val accessToken: String,
    val playerUuid: String,
    val playerName: String,
    val expiresAtEpochSeconds: Long
)

interface MicrosoftAccountProvider {
    fun authorizationIntent(activity: Activity): Intent
    suspend fun completeAuthorization(result: Intent?): Result<MinecraftSession>
    suspend fun refresh(): Result<MinecraftSession>
    suspend fun signOut()
}

/**
 * Microsoft OAuth authorization-code + PKCE, followed by Xbox Live, XSTS, and Minecraft
 * Services token exchange. The client ID is public app metadata; no client secret is used.
 */
class GoldMcMicrosoftAccountProvider(
    private val context: Context,
    private val config: MicrosoftOAuthConfig
) : MicrosoftAccountProvider {
    private val serviceConfig = AuthorizationServiceConfiguration(
        Uri.parse("https://login.microsoftonline.com/consumers/oauth2/v2.0/authorize"),
        Uri.parse("https://login.microsoftonline.com/consumers/oauth2/v2.0/token")
    )
    private val authorizationService = AuthorizationService(context)
    private val secureStore = KeystoreStringStore(context, "goldmc_microsoft_auth")
    private val sessionStore = KeystoreStringStore(context, "goldmc_minecraft_session")
    private var authState: AuthState? = secureStore.read()?.let {
        runCatching { AuthState.jsonDeserialize(it) }.getOrNull()
    }

    fun configurationError(): String? = config.validate()

    override fun authorizationIntent(activity: Activity): Intent {
        config.validate()?.let { throw IllegalStateException(it) }
        val verifier = CodeVerifierUtil.generateRandomCodeVerifier()
        val challenge = CodeVerifierUtil.deriveCodeVerifierChallenge(verifier)
        val request = AuthorizationRequest.Builder(
            serviceConfig,
            config.clientId,
            ResponseTypeValues.CODE,
            Uri.parse(config.redirectUri)
        )
            .setScope(config.scopes.joinToString(" "))
            .setCodeVerifier(verifier, challenge, "S256")
            .build()
        return authorizationService.getAuthorizationRequestIntent(request)
    }

    override suspend fun completeAuthorization(result: Intent?): Result<MinecraftSession> =
        withContext(Dispatchers.IO) {
            runCatching {
                config.validate()?.let { error(it) }
                val authIntent = result ?: error("Microsoft sign-in returned no result intent.")
                val response = AuthorizationResponse.fromIntent(authIntent)
                val exception = AuthorizationException.fromIntent(result)
                if (exception != null) throw IllegalStateException(exception.errorDescription ?: exception.message)
                val authResponse = response ?: error("Microsoft sign-in was cancelled or returned no authorization code.")
                val tokenResponse = exchangeAuthorizationCode(authResponse)
                val state = AuthState(serviceConfig).apply { update(authResponse, null); update(tokenResponse, null) }
                authState = state
                secureStore.write(state.jsonSerializeString())
                val microsoftAccessToken = tokenResponse.accessToken ?: error("Microsoft did not return an access token.")
                exchangeMinecraftSession(microsoftAccessToken).also(::persistMinecraftSession)
            }
        }

    override suspend fun refresh(): Result<MinecraftSession> = withContext(Dispatchers.IO) {
        runCatching {
            val state = authState ?: secureStore.read()?.let { AuthState.jsonDeserialize(it) }
                ?: error("No Microsoft account is signed in.")
            val microsoftToken = freshMicrosoftAccessToken(state)
            authState = state
            secureStore.write(state.jsonSerializeString())
            exchangeMinecraftSession(microsoftToken).also(::persistMinecraftSession)
        }
    }

    fun cachedMinecraftSession(): MinecraftSession? {
        val stored = sessionStore.read() ?: return null
        return runCatching {
            val json = JSONObject(stored)
            val session = MinecraftSession(
                accessToken = json.getString("accessToken"),
                playerUuid = json.getString("playerUuid"),
                playerName = json.getString("playerName"),
                expiresAtEpochSeconds = json.getLong("expiresAtEpochSeconds")
            )
            session.takeIf { it.expiresAtEpochSeconds > System.currentTimeMillis() / 1000L + 60L }
        }.getOrNull()
    }

    override suspend fun signOut() {
        authState = null
        secureStore.clear()
        sessionStore.clear()
    }

    private fun persistMinecraftSession(session: MinecraftSession) {
        sessionStore.write(JSONObject()
            .put("accessToken", session.accessToken)
            .put("playerUuid", session.playerUuid)
            .put("playerName", session.playerName)
            .put("expiresAtEpochSeconds", session.expiresAtEpochSeconds)
            .toString())
    }

    private suspend fun exchangeAuthorizationCode(response: AuthorizationResponse): TokenResponse =
        suspendCancellableCoroutine { continuation ->
            authorizationService.performTokenRequest(response.createTokenExchangeRequest()) { token, error ->
                if (!continuation.isActive) return@performTokenRequest
                when {
                    error != null -> continuation.resumeWith(Result.failure(
                        IllegalStateException(error.errorDescription ?: error.message)
                    ))
                    token != null -> continuation.resume(token)
                    else -> continuation.resumeWith(Result.failure(IllegalStateException("Microsoft token exchange returned no result.")))
                }
            }
        }

    private suspend fun freshMicrosoftAccessToken(state: AuthState): String =
        suspendCancellableCoroutine { continuation ->
            state.performActionWithFreshTokens(authorizationService) { accessToken, _, error ->
                if (!continuation.isActive) return@performActionWithFreshTokens
                when {
                    error != null -> continuation.resumeWith(Result.failure(
                        IllegalStateException(error.errorDescription ?: error.message)
                    ))
                    !accessToken.isNullOrBlank() -> continuation.resume(accessToken)
                    else -> continuation.resumeWith(Result.failure(IllegalStateException("Microsoft refresh returned no access token.")))
                }
            }
        }

    private fun exchangeMinecraftSession(microsoftAccessToken: String): MinecraftSession {
        val xbl = postJson(
            "https://user.auth.xboxlive.com/user/authenticate",
            JSONObject()
                .put("Properties", JSONObject()
                    .put("AuthMethod", "RPS")
                    .put("SiteName", "user.auth.xboxlive.com")
                    .put("RpsTicket", "d=$microsoftAccessToken"))
                .put("RelyingParty", "http://auth.xboxlive.com")
                .put("TokenType", "JWT")
        )
        val xui = xbl.getJSONObject("DisplayClaims").getJSONArray("xui").getJSONObject(0)
        val userHash = xui.getString("uhs")
        val xsts = postJson(
            "https://xsts.auth.xboxlive.com/xsts/authorize",
            JSONObject()
                .put("Properties", JSONObject()
                    .put("SandboxId", "RETAIL")
                    .put("UserTokens", org.json.JSONArray().put(xbl.getString("Token"))))
                .put("RelyingParty", "rp://api.minecraftservices.com/")
                .put("TokenType", "JWT")
        )
        val xstsToken = xsts.getString("Token")
        val xstsHash = xsts.getJSONObject("DisplayClaims").getJSONArray("xui").getJSONObject(0).getString("uhs")
        check(xstsHash == userHash) { "Xbox identity changed during XSTS authentication; sign in again." }
        val minecraft = postJson(
            "https://api.minecraftservices.com/authentication/login_with_xbox",
            JSONObject().put("identityToken", "XBL3.0 x=$xstsHash;$xstsToken")
        )
        val minecraftToken = minecraft.getString("access_token")
        val expiresIn = minecraft.optLong("expires_in", 0L)
        val entitlements = getJson(
            "https://api.minecraftservices.com/entitlements/mcstore", minecraftToken
        )
        val entitlementItems = entitlements.optJSONArray("items")
        val ownsJava = entitlementItems != null && (0 until entitlementItems.length()).any { index ->
            val item = entitlementItems.optJSONObject(index) ?: return@any false
            val name = item.optString("name").lowercase()
            name in setOf("game_minecraft", "product_minecraft", "game_minecraft_java")
        }
        if (!ownsJava) error("This Microsoft account does not expose a Minecraft Java entitlement.")
        val profile = getJson("https://api.minecraftservices.com/minecraft/profile", minecraftToken)
        val id = profile.getString("id")
        val uuid = id.replace(Regex("(.{8})(.{4})(.{4})(.{4})(.{12})"), "$1-$2-$3-$4-$5")
        return MinecraftSession(
            accessToken = minecraftToken,
            playerUuid = uuid,
            playerName = profile.getString("name"),
            expiresAtEpochSeconds = System.currentTimeMillis() / 1000L + expiresIn
        )
    }

    private fun postJson(address: String, body: JSONObject): JSONObject =
        requestJson(address, "POST", body.toString(), null)

    private fun getJson(address: String, bearer: String): JSONObject =
        requestJson(address, "GET", null, bearer)

    private fun requestJson(address: String, method: String, body: String?, bearer: String?): JSONObject {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            if (bearer != null) setRequestProperty("Authorization", "Bearer $bearer")
        }
        try {
            if (body != null) connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val detail = runCatching { JSONObject(text).optString("errorMessage") }.getOrNull()
                error("Minecraft authentication failed (HTTP $code)${detail?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""}.")
            }
            return JSONObject(text)
        } finally {
            connection.disconnect()
        }
    }

}

/** AES-GCM storage backed by a non-exportable Android Keystore key. */
private class KeystoreStringStore(context: Context, private val preferenceKey: String) {
    private val preferences = context.getSharedPreferences("goldmc_secure_tokens", Context.MODE_PRIVATE)
    private val alias = "com.goldmc.launcher.$preferenceKey"

    fun write(value: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val packed = cipher.iv + encrypted
        preferences.edit().putString(preferenceKey, Base64.encodeToString(packed, Base64.NO_WRAP)).apply()
    }

    fun read(): String? {
        val encoded = preferences.getString(preferenceKey, null) ?: return null
        return runCatching {
            val packed = Base64.decode(encoded, Base64.NO_WRAP)
            require(packed.size > 12) { "Stored authentication state is invalid." }
            val iv = packed.copyOfRange(0, 12)
            val payload = packed.copyOfRange(12, packed.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(payload), Charsets.UTF_8)
        }.getOrNull()
    }

    fun clear() { preferences.edit().remove(preferenceKey).apply() }

    private fun getOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }
}
