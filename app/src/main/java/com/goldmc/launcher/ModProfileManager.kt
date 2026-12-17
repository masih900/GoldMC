package com.goldmc.launcher

import android.content.Context
import android.content.ContentResolver
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.util.zip.ZipInputStream

/** Read-only mod discovery plus named enablement profiles; never downloads or edits mod JARs. */
class ModProfileManager(context: Context, private val directories: GameDirectoryManager, private val resolver: ContentResolver = context.contentResolver) {
    data class ModEntry(
        val fileName: String, val uri: Uri, val sizeBytes: Long?, val enabled: Boolean,
        val modId: String?, val displayName: String?, val metadataFile: String?
    )
    data class ModProfile(val name: String, val enabledFiles: Set<String>)
    data class ScanResult(val loader: MinecraftVersionInspector.ModLoader, val mods: List<ModEntry>, val profiles: List<String>, val activeProfile: String, val notes: List<String>)

    private val prefs = context.getSharedPreferences("goldmc_mod_profiles", Context.MODE_PRIVATE)

    fun profiles(): List<String> = prefs.getStringSet("profile_names", setOf("Default"))?.toList()?.sorted().orEmpty().ifEmpty { listOf("Default") }
    fun activeProfile(): String = prefs.getString("active_profile", "Default") ?: "Default"

    fun createProfile(name: String): Result<Unit> = runCatching {
        val clean = name.trim()
        require(clean.matches(Regex("[A-Za-z0-9 _.-]{1,32}"))) { "Profile name must be 1–32 basic characters." }
        val existingNames = profiles()
        require(existingNames.none { it.equals(clean, ignoreCase = true) }) { "A profile with that name already exists." }
        val names = existingNames.toMutableSet().apply { add(clean) }
        check(prefs.edit().putStringSet("profile_names", names).commit()) { "Could not save the new profile." }
        if (prefs.getString("profile:$clean", null) == null) {
            val activeName = activeProfile()
            val editor = prefs.edit()
            if (prefs.getBoolean("profile_initialized:$activeName", false)) {
                editor.putString("profile:$clean", prefs.getString("profile:$activeName", "[]"))
                    .putBoolean("profile_initialized:$clean", true)
            } else {
                editor.remove("profile:$clean").putBoolean("profile_initialized:$clean", false)
            }
            editor.apply()
        }
    }

    fun selectProfile(name: String): Result<Unit> = runCatching {
        require(name in profiles()) { "Unknown mod profile." }
        check(prefs.edit().putString("active_profile", name).commit())
    }

    fun renameProfile(oldName: String, newName: String): Result<Unit> = runCatching {
        val clean = newName.trim()
        require(oldName != "Default") { "The Default profile cannot be renamed." }
        require(oldName in profiles()) { "Unknown mod profile." }
        require(clean.matches(Regex("[A-Za-z0-9 _.-]{1,32}"))) { "Profile name must be 1–32 basic characters." }
        require(profiles().none { it.equals(clean, ignoreCase = true) && it != oldName }) { "A profile with that name already exists." }
        val names = profiles().toMutableSet().apply { remove(oldName); add(clean) }
        val editor = prefs.edit().putStringSet("profile_names", names)
        prefs.getString("profile:$oldName", null)?.let { editor.putString("profile:$clean", it) }
        editor.putBoolean("profile_initialized:$clean", prefs.getBoolean("profile_initialized:$oldName", false))
        editor.remove("profile:$oldName").remove("profile_initialized:$oldName")
        if (activeProfile() == oldName) editor.putString("active_profile", clean)
        check(editor.commit()) { "Could not save renamed profile." }
    }

    fun deleteProfile(name: String): Result<Unit> = runCatching {
        require(name != "Default") { "The Default profile cannot be deleted." }
        require(name in profiles()) { "Unknown mod profile." }
        val names = profiles().toMutableSet().apply { remove(name); add("Default") }
        val editor = prefs.edit().putStringSet("profile_names", names)
            .remove("profile:$name").remove("profile_initialized:$name")
        if (activeProfile() == name) editor.putString("active_profile", "Default")
        check(editor.commit()) { "Could not delete mod profile." }
    }

    fun setEnabled(fileName: String, enabled: Boolean, allFileNames: Set<String>): Result<Unit> = runCatching {
        require(fileName.endsWith(".jar", true))
        require(fileName in allFileNames) { "The selected mod file is not present in the current scan." }
        val profile = activeProfile()
        val current = (if (prefs.getBoolean("profile_initialized:$profile", false)) enabledSet(profile)
            else allFileNames).toMutableSet()
        if (enabled) current.add(fileName) else current.remove(fileName)
        saveEnabled(activeProfile(), current)
    }

    fun scan(version: GameDirectoryManager.ImportedVersion, loader: MinecraftVersionInspector.ModLoader): ScanResult {
        val discoveredFiles = directories.listRelative(version.gameRootUri, "mods")
            .filter { !it.isDirectory && it.name.endsWith(".jar", true) }
        val files = discoveredFiles.take(MAX_MOD_SCAN)
        val selected = enabledSet(activeProfile())
        val entries = files.mapNotNull { entry ->
            val uri = directories.findDocument(version.gameRootUri, "mods/${entry.name}") ?: return@mapNotNull null
            val metadata = inspectJar(uri)
            ModEntry(entry.name, uri, null,
                !prefs.getBoolean("profile_initialized:${activeProfile()}", false) || entry.name in selected,
                metadata?.optString("id")?.takeIf { it.isNotBlank() },
                metadata?.optString("name")?.takeIf { it.isNotBlank() },
                metadata?.optString("format")?.takeIf { it.isNotBlank() })
        }
        val notes = mutableListOf<String>()
        if (loader == MinecraftVersionInspector.ModLoader.VANILLA) notes += "This version is Vanilla; Forge/Fabric-family mods require their matching loader version."
        if (loader == MinecraftVersionInspector.ModLoader.UNKNOWN) notes += "Loader could not be identified from the selected version metadata."
        if (files.isEmpty()) notes += "No local .jar mods were found in the selected game's mods folder."
        if (discoveredFiles.size > MAX_MOD_SCAN) notes += "Only the first $MAX_MOD_SCAN mod files were inspected to keep scanning bounded."
        entries.filter { it.metadataFile == null }.forEach { notes += "${it.fileName}: no recognized Fabric/Quilt/Forge/NeoForge mod metadata found." }
        notes += "Profiles store enablement choices only. GoldMC does not install loaders, download mods, or rewrite the selected mods folder."
        return ScanResult(loader, entries, profiles(), activeProfile(), notes)
    }


    private fun inspectJar(uri: Uri): JSONObject? = runCatching {
        resolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input).use zipUse@{ zip ->
                var inspectedEntries = 0
                while (true) {
                    val entry = zip.nextEntry ?: break
                    inspectedEntries += 1
                    if (inspectedEntries > MAX_JAR_ENTRIES) return@zipUse null
                    val format = when (entry.name) {
                        "fabric.mod.json" -> "fabric"
                        "quilt.mod.json" -> "quilt"
                        "META-INF/mods.toml" -> "forge"
                        "META-INF/neoforge.mods.toml" -> "neoforge"
                        "mcmod.info" -> "legacy"
                        else -> null
                    } ?: continue
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val count = zip.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > 256 * 1024) return@zipUse null
                        output.write(buffer, 0, count)
                    }
                    val bytes = output.toByteArray()
                    val text = bytes.toString(Charsets.UTF_8)
                    if (format == "fabric" || format == "legacy") {
                        val root = if (format == "legacy" && text.trimStart().startsWith("[")) {
                            org.json.JSONArray(text).optJSONObject(0) ?: JSONObject()
                        } else JSONObject(text)
                        return@zipUse JSONObject()
                            .put("id", root.optString("id", root.optString("modid")))
                            .put("name", root.optString("name"))
                            .put("format", format)
                    }
                    val id = Regex("(?m)^\\s*modId\\s*=\\s*[\"']([^\"']+)[\"']").find(text)?.groupValues?.getOrNull(1)
                    val name = Regex("(?m)^\\s*displayName\\s*=\\s*[\"']([^\"']+)[\"']").find(text)?.groupValues?.getOrNull(1)
                    return@zipUse JSONObject().put("id", id.orEmpty()).put("name", name.orEmpty()).put("format", format)
                }
                null
            }
        }
    }.getOrNull()

    private fun enabledSet(profile: String): Set<String> {
        val raw = prefs.getString("profile:$profile", null) ?: return emptySet()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }.toSet()
        }.getOrDefault(emptySet())
    }

    private fun saveEnabled(profile: String, files: Set<String>) {
        val array = JSONArray().also { out -> files.sorted().forEach(out::put) }
        check(prefs.edit().putString("profile:$profile", array.toString())
            .putBoolean("profile_initialized:$profile", true).commit())
    }

    companion object {
        private const val MAX_MOD_SCAN = 5_000
        private const val MAX_JAR_ENTRIES = 20_000
    }
}
