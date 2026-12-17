package com.goldmc.launcher

import android.content.ContentResolver
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileNotFoundException

/** Inspects version metadata and verifies the local dependency set for an installed version. */
class MinecraftVersionInspector(
    private val resolver: ContentResolver,
    private val directories: GameDirectoryManager,
) {
    data class Inspection(
        val versionId: String,
        val mainClass: String?,
        val assetsIndex: String?,
        val libraries: List<LibraryRequirement>,
        val modLoader: ModLoader,
        val issues: List<String>,
        val missingFiles: List<String>,
        val inheritedFrom: List<String>,
        val clientJarPath: String,
        val missingAssetCount: Int = 0,
    ) {
        val launchableMetadata: Boolean get() = mainClass != null && issues.isEmpty() && missingFiles.isEmpty()
    }

    data class LibraryRequirement(
        val coordinate: String,
        val artifactPath: String?,
        val required: Boolean = true,
        val nativeClassifier: String? = null,
        val nativeArtifactPath: String? = null,
    )

    enum class ModLoader { VANILLA, FABRIC, FORGE, QUILT, NEOFORGE, UNKNOWN }

    fun inspect(version: GameDirectoryManager.ImportedVersion): Inspection {
        val issues = mutableListOf<String>()
        val missing = mutableListOf<String>()
        val inherited = mutableListOf<String>()
        val root = try {
            readJson(version.metadataUri)
        } catch (error: Exception) {
            return Inspection(version.id, null, null, emptyList(), ModLoader.UNKNOWN,
                listOf("Cannot read version metadata: ${error.message ?: "unknown error"}"),
                emptyList(), emptyList(), "versions/${version.id}/${version.id}.jar")
        }

        val merged = resolveInheritance(version, root, inherited, issues, mutableSetOf())
        val id = merged.optString("id", version.id)
        val mainClass = merged.optString("mainClass").takeIf { it.isNotBlank() }
        if (mainClass == null) issues += "The version metadata does not define mainClass."

        val libraries = parseLibraries(merged.optJSONArray("libraries"), issues)
        val assetsIndex = merged.optJSONObject("assetIndex")?.optString("id")?.takeIf { it.isNotBlank() }
            ?: merged.optString("assets").takeIf { it.isNotBlank() }
        // Pre-1.6 legacy clients can omit the modern asset-index structure entirely.
        // Do not reject those historical manifests solely for lacking assets/indexes/*.json.

        val clientJarCandidates = listOf(
            "versions/${version.id}/${version.id}.jar",
            "${version.id}/${version.id}.jar",
            "${version.id}.jar",
        )
        val clientJarPath = clientJarCandidates.firstOrNull { directories.exists(version.gameRootUri, it) }
            ?: clientJarCandidates.first()
        if (version.clientJarUri == null && !directories.exists(version.gameRootUri, clientJarPath)) {
            missing += clientJarPath
        }

        libraries.filter { it.required }.forEach { library ->
            val path = library.artifactPath ?: if (library.nativeArtifactPath == null) {
                coordinateToPath(library.coordinate)
            } else null
            if (path == null && library.nativeArtifactPath == null) {
                issues += "Cannot resolve Maven artifact path for ${library.coordinate}."
            } else if (path != null && !directories.exists(version.gameRootUri, "libraries/$path")) {
                missing += "libraries/$path"
            }
            library.nativeArtifactPath?.let { nativePath ->
                if (!directories.exists(version.gameRootUri, "libraries/$nativePath")) {
                    missing += "libraries/$nativePath"
                }
                issues += "Native library ${library.coordinate} requires an Android/Bionic-compatible build; desktop Linux natives cannot be loaded directly."
            }
        }

        var missingAssetCount = 0
        if (assetsIndex != null) {
            val indexPath = "assets/indexes/$assetsIndex.json"
            val indexText = directories.readText(version.gameRootUri, indexPath)
            if (indexText == null) {
                missing += indexPath
            } else {
                runCatching {
                    val objects = JSONObject(indexText).optJSONObject("objects")
                    if (objects == null) {
                        issues += "The asset index has no objects map."
                    } else {
                        val hashesByPrefix = linkedMapOf<String, MutableSet<String>>()
                        val keys = objects.keys()
                        while (keys.hasNext()) {
                            val asset = objects.optJSONObject(keys.next()) ?: continue
                            val hash = asset.optString("hash")
                            if (hash.length == 40) hashesByPrefix.getOrPut(hash.take(2)) { linkedSetOf() }.add(hash)
                        }
                        hashesByPrefix.forEach { (prefix, hashes) ->
                            val present = directories.listRelative(version.gameRootUri, "assets/objects/$prefix")
                                .asSequence().filterNot { it.isDirectory }.map { it.name }.toSet()
                            val absent = hashes - present
                            missingAssetCount += absent.size
                            absent.take(25).forEach { hash -> missing += "assets/objects/$prefix/$hash" }
                        }
                    }
                }.onFailure { issues += "Could not inspect the asset index: ${it.message ?: "invalid JSON"}." }
            }
        }
        if (missingAssetCount > 25) {
            issues += "At least $missingAssetCount asset objects are missing (the detailed list is capped at 25)."
        }

        val loader = detectLoader(id, mainClass, libraries.map { it.coordinate })
        if (missing.isNotEmpty()) {
            issues += "One or more required local game files are missing. Install or repair this version from the official catalog."
        }
        return Inspection(
            versionId = id,
            mainClass = mainClass,
            assetsIndex = assetsIndex,
            libraries = libraries,
            modLoader = loader,
            issues = issues.distinct(),
            missingFiles = missing.distinct(),
            inheritedFrom = inherited,
            clientJarPath = clientJarPath,
            missingAssetCount = missingAssetCount,
        )
    }

    private fun readJson(uri: android.net.Uri): JSONObject {
        val input = resolver.openInputStream(uri)
            ?: throw FileNotFoundException("Version JSON could not be opened.")
        val output = java.io.ByteArrayOutputStream()
        input.use { stream ->
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                total += count
                require(total <= 8 * 1024 * 1024) { "Version metadata exceeds the 8 MB safety limit." }
                output.write(buffer, 0, count)
            }
        }
        return JSONObject(output.toString(Charsets.UTF_8.name()))
    }

    private fun resolveInheritance(
        version: GameDirectoryManager.ImportedVersion,
        current: JSONObject,
        chain: MutableList<String>,
        issues: MutableList<String>,
        seen: MutableSet<String>,
    ): JSONObject {
        val parentId = current.optString("inheritsFrom").takeIf { it.isNotBlank() } ?: return current
        if (!seen.add(parentId) || parentId == version.id) {
            issues += "Circular version inheritance detected at $parentId."
            return current
        }
        if (chain.size >= 16) {
            issues += "Version inheritance exceeds the safe depth limit."
            return current
        }
        val parentCandidates = listOf("versions/$parentId/$parentId.json", "$parentId/$parentId.json", "$parentId.json")
        val parentPath = parentCandidates.firstOrNull { directories.exists(version.gameRootUri, it) }
            ?: parentCandidates.first()
        val parentText = directories.readText(version.gameRootUri, parentPath)
        if (parentText == null) {
            issues += "Parent version metadata is missing: $parentPath."
            return current
        }
        return try {
            val parent = JSONObject(parentText)
            chain += parentId
            val resolvedParent = resolveInheritance(version, parent, chain, issues, seen)
            mergeMetadata(resolvedParent, current)
        } catch (error: Exception) {
            issues += "Could not parse inherited metadata $parentPath."
            current
        }
    }

    private fun mergeMetadata(parent: JSONObject, child: JSONObject): JSONObject {
        val result = JSONObject(parent.toString())
        val keys = child.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key == "libraries" && parent.optJSONArray(key) != null && child.optJSONArray(key) != null) {
                result.put(key, mergeLibraries(parent.optJSONArray(key)!!, child.optJSONArray(key)!!))
            } else if (key == "arguments" && parent.optJSONObject(key) != null && child.optJSONObject(key) != null) {
                val args = JSONObject(parent.optJSONObject(key)!!.toString())
                val childArgs = child.optJSONObject(key)!!
                val argKeys = childArgs.keys()
                while (argKeys.hasNext()) {
                    val argKey = argKeys.next()
                    val mergedArray = JSONArray()
                    parent.optJSONObject(key)?.optJSONArray(argKey)?.let { old ->
                        for (i in 0 until old.length()) mergedArray.put(old.get(i))
                    }
                    val childValue = childArgs.opt(argKey)
                    if (childValue is JSONArray) {
                        for (i in 0 until childValue.length()) mergedArray.put(childValue.get(i))
                    } else if (childValue != null) {
                        mergedArray.put(childValue)
                    }
                    args.put(argKey, mergedArray)
                }
                result.put(key, args)
            } else {
                result.put(key, child.get(key))
            }
        }
        return result
    }

    private fun mergeLibraries(parent: JSONArray, child: JSONArray): JSONArray {
        val merged = linkedMapOf<String, JSONObject>()
        for (array in listOf(parent, child)) {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val key = item.optString("name")
                if (key.isNotBlank()) merged[key] = item
            }
        }
        return JSONArray().also { result -> merged.values.forEach { result.put(it) } }
    }

    private fun parseLibraries(array: JSONArray?, issues: MutableList<String>): List<LibraryRequirement> {
        if (array == null) {
            issues += "The version metadata has no libraries array."
            return emptyList()
        }
        val result = mutableListOf<LibraryRequirement>()
        val arch = if ((System.getProperty("os.arch") ?: "").contains("64")) "64" else "32"
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val name = item.optString("name")
            if (name.isBlank()) continue
            val required = rulesAllow(item.optJSONArray("rules"))
            val artifact = item.optJSONObject("downloads")?.optJSONObject("artifact")
                ?.optString("path")?.takeIf { it.isNotBlank() }
            val nativeMap = item.optJSONObject("natives")
            val nativeTemplate = nativeMap?.optString("linux")?.takeIf { it.isNotBlank() }
            val nativeClassifier = nativeTemplate?.replace("\${arch}", arch)
            val resolvedNativePath = nativeClassifier?.let { item.optJSONObject("downloads")
                ?.optJSONObject("classifiers")?.optJSONObject(it)?.optString("path") }
                ?.takeIf { it.isNotBlank() }
            // GoldMC supplies Android-native LWJGL3 core/GLFW/OpenAL/STB libraries itself.
            // Do not require Mojang's desktop Linux classifier for those modules.
            val nativePath = if (isBundledAndroidNativeLibrary(name)) null else resolvedNativePath
            val effectiveClassifier = if (nativePath == null) null else nativeClassifier
            result += LibraryRequirement(name, artifact, required, effectiveClassifier, nativePath)
        }
        return result
    }

    private fun isBundledAndroidNativeLibrary(coordinate: String): Boolean {
        val parts = coordinate.substringBefore('@').split(':')
        if (parts.size < 3) return false
        if (parts[0] != "org.lwjgl") return false
        return parts[1] in setOf("lwjgl", "lwjgl-glfw", "lwjgl-opengl", "lwjgl-openal", "lwjgl-stb")
    }

    private fun rulesAllow(rules: JSONArray?): Boolean {
        if (rules == null || rules.length() == 0) return true
        var allowed = false
        val osName = "linux"
        val arch = System.getProperty("os.arch") ?: ""
        for (index in 0 until rules.length()) {
            val rule = rules.optJSONObject(index) ?: continue
            val os = rule.optJSONObject("os")
            val osMatches = os == null ||
                (os.optString("name").takeIf { it.isNotBlank() }?.equals(osName, true) != false &&
                 os.optString("arch").takeIf { it.isNotBlank() }?.let { arch.contains(it, true) } != false)
            if (osMatches) allowed = rule.optString("action") == "allow"
        }
        return allowed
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
