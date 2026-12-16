package com.goldmc.launcher

import android.content.ContentResolver
import org.json.JSONObject
import java.io.FileNotFoundException

/** Parses user-owned version metadata in place. It never fetches or modifies game files. */
class MinecraftVersionInspector(private val resolver: ContentResolver) {
    data class Inspection(
        val versionId: String,
        val mainClass: String?,
        val assetsIndex: String?,
        val libraries: List<LibraryRequirement>,
        val modLoader: ModLoader,
        val issues: List<String>,
    ) {
        val launchableMetadata: Boolean get() = mainClass != null && issues.isEmpty()
    }
    data class LibraryRequirement(val coordinate: String, val artifactPath: String?)
    enum class ModLoader { VANILLA, FABRIC, FORGE, QUILT, NEOFORGE, UNKNOWN }

    fun inspect(version: GameDirectoryManager.ImportedVersion): Inspection {
        val issues = mutableListOf<String>()
        val json = try {
            resolver.openInputStream(version.metadataUri)?.bufferedReader()?.use { it.readText() }
                ?: throw FileNotFoundException("Version JSON could not be opened.")
        } catch (error: Exception) {
            return Inspection(version.id, null, null, emptyList(), ModLoader.UNKNOWN,
                listOf("Cannot read version metadata: ${error.message ?: "unknown error"}"))
        }
        return try {
            val root = JSONObject(json)
            val id = root.optString("id", version.id)
            val mainClass = root.optString("mainClass").takeIf { it.isNotBlank() }
            if (mainClass == null) issues += "The version metadata does not define mainClass."
            val libraries = mutableListOf<LibraryRequirement>()
            val array = root.optJSONArray("libraries")
            if (array == null) issues += "The version metadata has no libraries array."
            else for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val name = item.optString("name")
                if (name.isBlank()) continue
                val artifact = item.optJSONObject("downloads")?.optJSONObject("artifact")
                    ?.optString("path")?.takeIf { it.isNotBlank() }
                libraries += LibraryRequirement(name, artifact)
            }
            val assetsIndex = root.optJSONObject("assetIndex")?.optString("id")?.takeIf { it.isNotBlank() }
            if (assetsIndex == null && root.optString("assets").isBlank()) {
                issues += "No asset index is declared; this may be an incomplete or custom version profile."
            }
            val loader = detectLoader(id, mainClass, libraries.map { it.coordinate })
            if (version.clientJarUri == null) issues += "The version client JAR was not found beside its JSON metadata."
            Inspection(id, mainClass, assetsIndex, libraries, loader, issues)
        } catch (error: Exception) {
            Inspection(version.id, null, null, emptyList(), ModLoader.UNKNOWN,
                listOf("Invalid version JSON: ${error.message ?: "parse error"}"))
        }
    }

    private fun detectLoader(id: String, mainClass: String?, libraries: List<String>): ModLoader {
        val text = (listOf(id, mainClass.orEmpty()) + libraries).joinToString(" ").lowercase()
        return when {
            "net.fabricmc" in text || "fabric" in text -> ModLoader.FABRIC
            "net.minecraftforge" in text || "forge" in text -> ModLoader.FORGE
            "org.quiltmc" in text || "quilt" in text -> ModLoader.QUILT
            "net.neoforged" in text || "neoforge" in text -> ModLoader.NEOFORGE
            "minecraft" in text -> ModLoader.VANILLA
            else -> ModLoader.UNKNOWN
        }
    }
}