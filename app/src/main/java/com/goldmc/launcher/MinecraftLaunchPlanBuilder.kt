package com.goldmc.launcher

import android.content.ContentResolver
import org.json.JSONObject
import java.util.UUID

/**
 * Resolves the local launch manifest without changing the selected Minecraft directory.
 * The result deliberately keeps SAF document URIs instead of pretending they are filesystem
 * paths. SafClasspathBridge provides seekable in-process descriptors; the native embedded
 * JVM host must consume them before a JVM can start.
 */
class MinecraftLaunchPlanBuilder(
    private val resolver: ContentResolver,
    private val directories: GameDirectoryManager,
    private val inspector: MinecraftVersionInspector,
    private val argumentExpander: MinecraftLaunchArguments = MinecraftLaunchArguments(),
) {
    data class LaunchPlan(
        val versionId: String,
        val mainClass: String?,
        val requiredJavaMajor: Int,
        val memoryMb: Int,
        val jvmArguments: List<String>,
        val gameArguments: List<String>,
        val classpathDocuments: List<android.net.Uri>,
        val clientJar: android.net.Uri?,
        val diagnostics: List<LaunchDiagnostic>,
        val modLoader: MinecraftVersionInspector.ModLoader,
    ) {
        val canStartJvm: Boolean get() = diagnostics.none { it.blocking }
    }

    fun build(
        version: GameDirectoryManager.ImportedVersion,
        memoryMb: Int,
        playerName: String = "Player",
        accessToken: String? = null,
        playerUuid: String? = null,
        gameDirectoryPath: String? = null,
        clientId: String = "",
    ): LaunchPlan {
        val diagnostics = mutableListOf<LaunchDiagnostic>()
        val inspection = inspector.inspect(version)
        inspection.issues.forEach {
            diagnostics += LaunchDiagnostic("VERSION_METADATA", it, true)
        }
        inspection.missingFiles.forEach {
            diagnostics += LaunchDiagnostic("MISSING_LOCAL_FILE", "Missing local file: $it", true)
        }

        val metadata = runCatching {
            resolver.openInputStream(version.metadataUri)?.bufferedReader()?.use { JSONObject(it.readText()) }
        }.getOrNull()

        if (metadata == null) {
            diagnostics += LaunchDiagnostic("METADATA_UNREADABLE", "Version JSON could not be read.", true)
            return LaunchPlan(version.id, inspection.mainClass, 8, memoryMb.coerceIn(256, 16384),
                emptyList(), emptyList(), emptyList(), version.clientJarUri, diagnostics,
                inspection.modLoader)
        }

        val lwjglCore = inspection.libraries.firstOrNull { library ->
            val fields = library.coordinate.substringBefore('@').split(':')
            fields.size >= 3 && fields[1] == "lwjgl" && fields[0] in setOf("org.lwjgl", "org.lwjgl.lwjgl")
        }
        if (lwjglCore != null) {
            val fields = lwjglCore.coordinate.substringBefore('@').split(':')
            val lwjglVersion = fields.getOrNull(2).orEmpty()
            if (fields[0] == "org.lwjgl.lwjgl" || lwjglVersion.startsWith("2.")) {
                diagnostics += LaunchDiagnostic(
                    "LWJGL2_UNSUPPORTED",
                    "This Minecraft version requires LWJGL 2. GoldMC currently has the LWJGL 3 Android/GLFW backend only; this version cannot be launched yet.",
                    true,
                )
            } else if (lwjglVersion != "3.3.3") {
                diagnostics += LaunchDiagnostic(
                    "LWJGL_NATIVE_VERSION",
                    "The bundled Android LWJGL native libraries are built from 3.3.3; this version requests $lwjglVersion. Compatibility is not verified.",
                    false,
                )
            }
        }

        val requiredJavaMajor = resolveRequiredJavaMajor(metadata, version)
        val safeMemory = memoryMb.coerceIn(256, 16384)
        val uuid = playerUuid?.replace("-", "")?.takeIf { it.matches(Regex("[A-Fa-f0-9]{32}")) }
            ?: UUID.nameUUIDFromBytes("OfflinePlayer:$playerName".toByteArray()).toString().replace("-", "")
        val classpath = mutableListOf<android.net.Uri>()
        inspection.libraries.filter { it.required }.forEach { library ->
            val relative = library.artifactPath ?: coordinateToPath(library.coordinate)
            if (relative != null) directories.findDocument(version.gameRootUri, "libraries/$relative")?.let(classpath::add)
        }
        version.clientJarUri?.let(classpath::add)
            ?: directories.findDocument(version.gameRootUri, inspection.clientJarPath)?.let(classpath::add)
        val gameRootPath = version.gameRootUri.path?.let { java.io.File(it).absolutePath }
        val nativesDirectory = gameRootPath?.let { java.io.File(it, "natives/${version.id}").apply { mkdirs() }.absolutePath }.orEmpty()
        val classpathValue = classpath.mapNotNull { uri -> if (uri.scheme == "file") uri.path else null }
            .joinToString(java.io.File.pathSeparator)
        val assetIndexId = inspection.assetsIndex.orEmpty()
        val placeholders = mapOf(
            "auth_player_name" to playerName,
            "version_name" to inspection.versionId,
            "game_directory" to (gameDirectoryPath ?: version.gameRootUri.toString()),
            "assets_root" to gameDirectoryPath?.let { java.io.File(it, "assets").absolutePath }.orEmpty().ifBlank { "assets" },
            "assets_index_name" to assetIndexId,
            "game_assets" to gameDirectoryPath?.let { java.io.File(it, "assets/virtual/$assetIndexId").absolutePath }.orEmpty().ifBlank { "assets/virtual/$assetIndexId" },
            "natives_directory" to nativesDirectory,
            "classpath" to classpathValue,
            "library_directory" to gameDirectoryPath?.let { java.io.File(it, "libraries").absolutePath }.orEmpty(),
            "classpath_separator" to java.io.File.pathSeparator,
            "launcher_name" to "GoldMC",
            "launcher_version" to "0.2.0-alpha",
            "clientid" to clientId,
            "auth_xuid" to "0",
            "user_properties" to "{}",
            "auth_uuid" to uuid,
            "user_type" to if (accessToken.isNullOrBlank()) "legacy" else "msa",
            "version_type" to metadata.optString("type", "release"),
            "resolution_width" to "1280",
            "resolution_height" to "720",
        ) + if (accessToken.isNullOrBlank()) emptyMap() else mapOf("auth_access_token" to accessToken.orEmpty())

        val arguments = metadata.optJSONObject("arguments")
        val jvmExpansion = if (arguments?.optJSONArray("jvm") != null) {
            argumentExpander.expand(JSONObject().put("arguments",
                JSONObject().put("jvm", arguments.getJSONArray("jvm"))), placeholders)
        } else null
        val gameExpansion = if (arguments?.optJSONArray("game") != null) {
            argumentExpander.expand(JSONObject().put("arguments",
                JSONObject().put("game", arguments.getJSONArray("game"))), placeholders)
        } else null

        val jvmArgs = jvmExpansion?.arguments.orEmpty().toMutableList()
        val gameArgs = gameExpansion?.arguments.orEmpty().toMutableList()
        (listOfNotNull(jvmExpansion, gameExpansion)).flatMap { it.unresolvedPlaceholders }.distinct().forEach {
            diagnostics += LaunchDiagnostic("UNRESOLVED_ARGUMENT", "Launch placeholder is not available: $it", true)
        }

        if (arguments == null) {
            val legacy = argumentExpander.legacyGameArguments(metadata, placeholders)
            gameArgs += legacy.arguments
            legacy.rejectedByRules.forEach {
                diagnostics += LaunchDiagnostic("LEGACY_ARGUMENTS", it, true)
            }
            legacy.unresolvedPlaceholders.forEach {
                diagnostics += LaunchDiagnostic("UNRESOLVED_ARGUMENT", "Launch placeholder is not available: $it", true)
            }
        }

        jvmArgs.removeAll { it.startsWith("-Xmx") }
        jvmArgs.add(0, "-Xmx${safeMemory}M")

        if (version.gameRootUri.scheme != "file") {
            diagnostics += LaunchDiagnostic(
                "SAF_GAME_ROOT_NOT_MOUNTED",
                "The selected Minecraft folder is a SAF document tree, not a POSIX directory. Import or install the version into GoldMC's private game library so Minecraft can access assets, saves, config, natives, and version files through normal filesystem paths.",
                true
            )
        }
        if (accessToken.isNullOrBlank()) {
            diagnostics += LaunchDiagnostic(
                "MICROSOFT_SESSION_REQUIRED",
                "No authenticated Minecraft session was supplied. Offline identity is only a placeholder and cannot authenticate to online services.",
                true
            )
        }
        if (inspection.mainClass == null) {
            diagnostics += LaunchDiagnostic("MAIN_CLASS_MISSING", "No main class is available.", true)
        }

        return LaunchPlan(
            versionId = inspection.versionId,
            mainClass = inspection.mainClass,
            requiredJavaMajor = requiredJavaMajor,
            memoryMb = safeMemory,
            jvmArguments = jvmArgs,
            gameArguments = gameArgs,
            classpathDocuments = classpath.distinct(),
            clientJar = version.clientJarUri,
            diagnostics = diagnostics.distinctBy { it.code to it.message },
            modLoader = inspection.modLoader,
        )
    }

    private fun resolveRequiredJavaMajor(
        metadata: JSONObject,
        version: GameDirectoryManager.ImportedVersion,
    ): Int {
        fun major(json: JSONObject?): Int = json?.optJSONObject("javaVersion")
            ?.optInt("majorVersion", 0)?.takeIf { it in 8..99 } ?: 0

        major(metadata).takeIf { it > 0 }?.let { return it }
        val parentId = metadata.optString("inheritsFrom").takeIf { it.isNotBlank() } ?: return 8
        val parentUri = directories.findDocument(version.gameRootUri, "versions/$parentId/$parentId.json")
            ?: return 8
        val parent = runCatching {
            resolver.openInputStream(parentUri)?.bufferedReader()?.use { JSONObject(it.readText()) }
        }.getOrNull()
        return major(parent).takeIf { it > 0 } ?: 8
    }

    private fun coordinateToPath(coordinate: String): String? {
        val parts = coordinate.substringBefore('@').split(':')
        if (parts.size < 3) return null
        val group = parts[0].replace('.', '/')
        val artifact = parts[1]
        val version = parts[2]
        val classifier = parts.getOrNull(3)?.let { "-$it" } ?: ""
        val extension = coordinate.substringAfter('@', "jar")
        return "$group/$artifact/$version/$artifact-$version$classifier.$extension"
    }
}
