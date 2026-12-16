package com.goldmc.launcher

data class MicrosoftOAuthConfig(
    val clientId: String,
    val redirectUri: String,
    val scopes: List<String> = listOf("XboxLive.signin", "offline_access")
) {
    fun validate(): String? = when {
        clientId.isBlank() -> "Microsoft OAuth client ID has not been configured."
        redirectUri.isBlank() -> "Microsoft OAuth redirect URI has not been configured."
        !redirectUri.contains("://") -> "OAuth redirect URI is invalid."
        else -> null
    }
}
data class MinecraftSession(
    val accessToken: String,
    val playerUuid: String,
    val playerName: String,
    val expiresAtEpochSeconds: Long
)
/** Implement with system-browser OAuth and Microsoft's documented Xbox/Minecraft token exchange. */
interface MicrosoftAccountProvider {
    suspend fun signIn(): Result<MinecraftSession>
    suspend fun refresh(): Result<MinecraftSession>
    suspend fun signOut()
}
class UnconfiguredMicrosoftAccountProvider : MicrosoftAccountProvider {
    override suspend fun signIn() = Result.failure<MinecraftSession>(
        IllegalStateException("Microsoft sign-in is not configured. Add the GoldMC OAuth client ID first.")
    )
    override suspend fun refresh() = Result.failure<MinecraftSession>(
        IllegalStateException("No Microsoft account provider is configured.")
    )
    override suspend fun signOut() = Unit
}