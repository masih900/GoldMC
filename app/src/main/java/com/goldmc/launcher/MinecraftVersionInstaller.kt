package com.goldmc.launcher

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/** Downloads official Mojang version metadata and the vanilla client dependency set. */
class MinecraftVersionInstaller(context: Context) {
    data class RemoteVersion(
        val id: String,
        val type: String,
        val releaseTime: String,
        val url: String,
        val sha1: String?,
        val complianceLevel: Int,
    )

    data class InstallProgress(val stage: String, val completed: Int, val total: Int, val current: String) {
        val fraction: Float get() = if (total <= 0) 0f else (completed.toFloat() / total).coerceIn(0f, 1f)
    }

    private val gameRoot = File(context.filesDir, "minecraft").apply { mkdirs() }
    private val manifestFile = File(context.cacheDir, "mojang-version-manifest-v2.json")

    fun installedRoot(): File = gameRoot

    fun listRemoteVersions(forceRefresh: Boolean = false): List<RemoteVersion> {
        if (forceRefresh || !manifestFile.isFile || System.currentTimeMillis() - manifestFile.lastModified() > 6 * 60 * 60 * 1000L) {
            val temporaryManifest = File(manifestFile.parentFile, "${manifestFile.name}.part")
            downloadToFile(MANIFEST_URL, temporaryManifest, null)
            promote(temporaryManifest, manifestFile)
        }
        val root = JSONObject(manifestFile.readText())
        val result = mutableListOf<RemoteVersion>()
        val array = root.optJSONArray("versions") ?: error("Mojang version manifest has no versions list.")
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val id = item.optString("id").takeIf { it.isNotBlank() } ?: continue
            val url = item.optString("url").takeIf { it.startsWith("https://") } ?: continue
            result += RemoteVersion(
                id, item.optString("type", "release"), item.optString("releaseTime"), url,
                item.optString("sha1").takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) },
                item.optInt("complianceLevel", 0)
            )
        }
        // Mojang publishes the complete manifest newest-first. ISO-8601 timestamps sort
        // chronologically, so this exposes old alpha/beta entries before current releases.
        return result.sortedWith(compareBy<RemoteVersion> { it.releaseTime }.thenBy { it.id })
    }

    fun install(version: RemoteVersion, onProgress: (InstallProgress) -> Unit = {}): File {
        require(version.url.startsWith("https://")) { "Only official HTTPS version metadata URLs are accepted." }
        val versionDir = safeChild(File(gameRoot, "versions"), safeSegment(version.id)).apply { mkdirs() }
        val metadataFile = File(versionDir, "${safeSegment(version.id)}.json")
        val clientJar = File(versionDir, "${safeSegment(version.id)}.jar")
        val installMarker = File(versionDir, ".goldmc-installed")
        versionDir.mkdirs()
        // A failed repair must never leave a stale marker claiming the version is complete.
        installMarker.delete()
        val metadataTemp = File(versionDir, "version.json.part")
        downloadToFile(version.url, metadataTemp, version.sha1) { read, total ->
            onProgress(InstallProgress("Version metadata", (if (total > 0) read.coerceAtMost(total) else read).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), (if (total > 0) total else 1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), version.id))
        }
        val metadata = JSONObject(metadataTemp.readText())
        require(metadata.optString("id") == version.id) { "Mojang metadata ID does not match the selected version." }
        promote(metadataTemp, metadataFile)

        val downloads = metadata.optJSONObject("downloads") ?: error("This version has no downloadable client metadata.")
        val client = downloads.optJSONObject("client") ?: error("This version does not publish a client JAR.")
        val clientUrl = client.optString("url").takeIf { it.startsWith("https://") } ?: error("Client download URL is invalid.")
        val clientSha = client.optString("sha1").takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) }
        if (!clientJar.isFile || !matchesSha1(clientJar, clientSha)) {
            downloadToFile(clientUrl, File(versionDir, "client.jar.part"), clientSha) { read, total ->
                onProgress(InstallProgress("Minecraft client", read.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), version.id))
            }
            promote(File(versionDir, "client.jar.part"), clientJar)
        }

        val libraries = metadata.optJSONArray("libraries")
        val libraryDownloads = mutableListOf<Triple<String, String, String?>>()
        if (libraries != null) for (i in 0 until libraries.length()) {
            val library = libraries.optJSONObject(i) ?: continue
            // Match Mojang's ordered allow/disallow rules for the Android Linux ABI.
            // Native classifiers are intentionally not downloaded here: Mojang's linux
            // classifiers are glibc desktop binaries, not Android/Bionic libraries.
            if (!libraryRulesAllowOnAndroid(library.optJSONArray("rules"))) continue
            val artifact = library.optJSONObject("downloads")?.optJSONObject("artifact")
            val path = artifact?.optString("path")?.takeIf { it.isNotBlank() }
            val url = artifact?.optString("url")?.takeIf { it.startsWith("https://") }
            val sha = artifact?.optString("sha1")?.takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) }
            if (path != null && url != null) {
                libraryDownloads += Triple(path, url, sha)
            } else if (library.optJSONObject("natives") == null) {
                // Older Mojang manifests often store only a Maven coordinate and repository.
                // Resolve that legacy form instead of silently omitting required libraries.
                val coordinate = library.optString("name")
                val resolved = resolveMavenArtifact(coordinate) ?: continue
                val repository = library.optString("url", "https://libraries.minecraft.net/")
                if (!repository.startsWith("https://")) continue
                libraryDownloads += Triple(resolved.first, repository.trimEnd('/') + "/" + resolved.first, null)
            }
        }

        val assetIndex = metadata.optJSONObject("assetIndex")
        val assetIndexFile: File? = assetIndex?.let { index ->
            val id = safeSegment(index.optString("id"))
            val url = index.optString("url").takeIf { it.startsWith("https://") } ?: error("Asset index URL is invalid.")
            val sha = index.optString("sha1").takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) }
            File(gameRoot, "assets/indexes/$id.json").also { target ->
                if (!target.isFile || !matchesSha1(target, sha)) {
                    target.parentFile?.mkdirs()
                    downloadToFile(url, File(target.parentFile, "${target.name}.part"), sha)
                    promote(File(target.parentFile, "${target.name}.part"), target)
                }
            }
        }

        val loggingFile = metadata.optJSONObject("logging")?.optJSONObject("client")?.optJSONObject("file")
        val loggingTarget: File? = loggingFile?.let { log ->
            val id = safeSegment(log.optString("id"))
            val url = log.optString("url").takeIf { it.startsWith("https://") }
                ?: error("Client logging configuration URL is invalid.")
            val sha = log.optString("sha1").takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) }
            File(gameRoot, "assets/log_configs/$id").also { target ->
                if (!target.isFile || !matchesSha1(target, sha)) {
                    target.parentFile?.mkdirs()
                    val part = File(target.parentFile, "${target.name}.part")
                    downloadToFile(url, part, sha)
                    promote(part, target)
                }
            }
        }

        val assetObjects = mutableListOf<Triple<String, String, String?>>()
        if (assetIndexFile != null) {
            val objects = JSONObject(assetIndexFile.readText()).optJSONObject("objects")
                ?: error("The asset index has no objects map.")
            val iterator = objects.keys()
            while (iterator.hasNext()) {
                val entry = objects.optJSONObject(iterator.next()) ?: continue
                val hash = entry.optString("hash").takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) } ?: continue
                val relative = "${hash.take(2)}/$hash"
                assetObjects += Triple(relative, "https://resources.download.minecraft.net/$relative", hash)
            }
        }

        val tasks = libraryDownloads.size + assetObjects.size + if (loggingTarget != null) 1 else 0
        var completed = 0
        libraryDownloads.forEach { (path, url, sha) ->
            val target = safeChild(File(gameRoot, "libraries"), path)
            if (!target.isFile || !matchesSha1(target, sha)) {
                target.parentFile?.mkdirs()
                downloadToFile(url, File(target.parentFile, "${target.name}.part"), sha)
                promote(File(target.parentFile, "${target.name}.part"), target)
            }
            completed++
            onProgress(InstallProgress("Libraries", completed, tasks, target.name))
        }
        if (loggingTarget != null) {
            completed++
            onProgress(InstallProgress("Logging configuration", completed, tasks, loggingTarget.name))
        }
        assetObjects.forEach { (relative, url, sha) ->
            val target = safeChild(File(gameRoot, "assets/objects"), relative)
            if (!target.isFile || !matchesSha1(target, sha)) {
                target.parentFile?.mkdirs()
                downloadToFile(url, File(target.parentFile, "${target.name}.part"), sha)
                promote(File(target.parentFile, "${target.name}.part"), target)
            }
            completed++
            if (completed % 10 == 0 || completed == tasks) onProgress(InstallProgress("Assets and libraries", completed, tasks, target.name))
        }

        // Some older versions use the legacy virtual/resource layout. Keep a compatibility
        // mapping for launchers that expect assets/virtual/<id>.
        val virtual = metadata.optJSONObject("assetIndex")?.optBoolean("virtual", false) ?: false
        if (virtual && assetIndexFile != null) {
            val virtualRoot = File(gameRoot, "assets/virtual/${assetIndexFile.nameWithoutExtension}")
            virtualRoot.mkdirs()
            val objects = JSONObject(assetIndexFile.readText()).optJSONObject("objects")
            if (objects != null) {
                val iterator = objects.keys()
                while (iterator.hasNext()) {
                    val name = iterator.next()
                    val hash = objects.optJSONObject(name)?.optString("hash") ?: continue
                    if (hash.length == 40) {
                        val source = File(gameRoot, "assets/objects/${hash.take(2)}/$hash")
                        val target = safeChild(virtualRoot, name)
                        if (source.isFile && !target.exists()) { target.parentFile?.mkdirs(); source.copyTo(target, false) }
                    }
                }
            }
        }
        require(metadataFile.isFile && clientJar.isFile) { "The selected version is missing its metadata or client JAR after download." }
        val markerTemp = File(versionDir, ".goldmc-installed.part")
        markerTemp.writeText("version=${version.id}\ninstalledAt=${System.currentTimeMillis()}\n")
        promote(markerTemp, installMarker)
        onProgress(InstallProgress("Complete", tasks, tasks, version.id))
        return versionDir
    }

    /**
     * Resumes an interrupted HTTPS transfer when the server supports byte ranges.
     * A partial file is retained on network failure; it is promoted only after its
     * expected SHA-1 (when published by Mojang) has been verified.
     */
    private fun downloadToFile(
        url: String,
        destination: File,
        expectedSha1: String?,
        progress: ((Long, Long) -> Unit)? = null,
    ) {
        require(url.startsWith("https://")) { "Only HTTPS downloads are allowed." }
        destination.parentFile?.mkdirs()
        var existing = destination.length().takeIf { destination.isFile } ?: 0L
        require(existing <= MAX_DOWNLOAD_BYTES) { "Saved partial download exceeds the 2 GiB safety limit." }
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 45_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "GoldMC/0.3 (Android)")
            if (existing > 0L) setRequestProperty("Range", "bytes=$existing-")
        }
        try {
            connection.connect()
            require(connection.url.protocol == "https") { "Download redirected to a non-HTTPS URL." }
            val status = connection.responseCode
            if (status == 416) {
                destination.delete()
                error("The server rejected the saved partial range. Retry the install to restart this file.")
            }
            require(status == HttpURLConnection.HTTP_OK || status == HttpURLConnection.HTTP_PARTIAL) {
                "Download failed with HTTP $status."
            }
            val append = existing > 0L && status == HttpURLConnection.HTTP_PARTIAL
            if (append) {
                val range = connection.getHeaderField("Content-Range").orEmpty()
                if (!range.startsWith("bytes $existing-")) {
                    destination.delete()
                    error("Server returned an invalid resume range. Retry the install to restart this file.")
                }
            }
            if (!append) existing = 0L
            val digest = MessageDigest.getInstance("SHA-1")
            if (append) destination.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
            }
            val remainingLength = connection.contentLengthLong
            val totalLength = if (remainingLength >= 0L) existing + remainingLength else -1L
            var received = existing
            connection.inputStream.use { input ->
                FileOutputStream(destination, append).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        received += count
                        require(received <= MAX_DOWNLOAD_BYTES) { "A single download exceeded the 2 GiB safety limit." }
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                        progress?.invoke(received, totalLength)
                    }
                    output.fd.sync()
                }
            }
            require(received > 0L) { "The server returned an empty file." }
            if (totalLength >= 0L) require(received == totalLength) { "Download ended early ($received of $totalLength bytes)." }
            val actual = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
            if (!expectedSha1.isNullOrBlank() && !actual.equals(expectedSha1, true)) {
                destination.delete()
                error("SHA-1 verification failed for downloaded file.")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun promote(part: File, target: File) {
        target.parentFile?.mkdirs()
        if (part.renameTo(target)) return
        // Keep the previous good target intact until the fallback copy is complete.
        val staging = File(target.parentFile, "${target.name}.promote")
        staging.delete()
        try {
            part.copyTo(staging, overwrite = true)
            if (target.exists() && !target.delete()) error("Could not replace ${target.name}.")
            if (!staging.renameTo(target)) error("Could not atomically promote ${target.name}.")
            part.delete()
        } finally {
            staging.delete()
        }
    }

    /** Mojang rules are ordered: the last matching action wins. Android reports a Linux
     * kernel, but only architecture-neutral/compatible artifacts are fetched; native
     * classifiers are handled separately by a future Android-native backend.
     */
    private fun libraryRulesAllowOnAndroid(rules: org.json.JSONArray?): Boolean {
        if (rules == null || rules.length() == 0) return true
        val androidArch = android.os.Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
        val archAliases = when {
            androidArch.contains("arm64") -> setOf("arm64", "aarch64", "64")
            androidArch.contains("armeabi") -> setOf("arm", "32")
            androidArch.contains("x86_64") -> setOf("x86_64", "amd64", "64")
            androidArch == "x86" -> setOf("x86", "32")
            else -> setOf(androidArch)
        }
        var allowed = false
        for (index in 0 until rules.length()) {
            val rule = rules.optJSONObject(index) ?: continue
            val os = rule.optJSONObject("os")
            val osName = os?.optString("name").orEmpty()
            val osMatches = (osName.isBlank() || osName.equals("linux", true)) &&
                (os?.optString("arch").isNullOrBlank() || archAliases.any { alias ->
                    os?.optString("arch").orEmpty().contains(alias, true)
                })
            if (osMatches) allowed = rule.optString("action") == "allow"
        }
        return allowed
    }

    /** Returns the Maven relative path and ignores malformed or traversal coordinates. */
    private fun resolveMavenArtifact(coordinate: String): Pair<String, String>? {
        if (coordinate.isBlank()) return null
        val pieces = coordinate.split('@', limit = 2)
        val fields = pieces[0].split(':')
        if (fields.size !in 3..4) return null
        val group = fields[0]
        val artifact = fields[1]
        val version = fields[2]
        val classifier = fields.getOrNull(3)?.let { "-$it" } ?: ""
        val extension = pieces.getOrNull(1)?.takeIf { it.isNotBlank() } ?: "jar"
        if (listOf(group, artifact, version, extension).any { it.contains("..") || !it.matches(Regex("[A-Za-z0-9_.+-]+")) }) return null
        val relative = "${group.replace('.', '/')}/$artifact/$version/$artifact-$version$classifier.$extension"
        return relative to coordinate
    }

    private fun matchesSha1(file: File, expected: String?): Boolean {
        if (!file.isFile || expected.isNullOrBlank()) return file.isFile
        val digest = MessageDigest.getInstance("SHA-1")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        return digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }.equals(expected, true)
    }

    private fun safeSegment(value: String): String {
        require(value.isNotBlank() && value.matches(Regex("[A-Za-z0-9._+-]{1,128}")) && value != "." && value != "..")
        return value
    }

    private fun safeChild(root: File, relative: String): File {
        val base = root.canonicalFile
        val target = File(base, relative).canonicalFile
        require(target.path.startsWith(base.path + File.separator)) { "Unsafe download path: $relative" }
        return target
    }

    companion object {
        private const val MANIFEST_URL = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
        private const val MAX_DOWNLOAD_BYTES = 2L * 1024 * 1024 * 1024
    }
}
