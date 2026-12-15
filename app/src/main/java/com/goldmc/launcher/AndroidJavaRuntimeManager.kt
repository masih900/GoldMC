package com.goldmc.launcher

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * Installs Android-compatible Java runtime archives supplied by a trusted runtime catalog.
 *
 * This deliberately does not bundle or download a Linux desktop JRE: those binaries are
 * not interchangeable with Android/Bionic runtimes. A compatible runtime catalog still
 * needs to be configured before GoldMC can offer one-click installation.
 */
class AndroidJavaRuntimeManager(context: Context) {
    private val runtimeRoot = File(context.filesDir, "runtimes")

    data class RuntimePackage(
        val id: String,
        val version: String,
        val abi: String,
        val downloadUrl: String,
        val sha256: String,
    )

    data class InstalledRuntime(
        val id: String,
        val version: String,
        val abi: String,
        val directory: File,
    )

    sealed interface InstallResult {
        data class Success(val runtime: InstalledRuntime) : InstallResult
        data class Failure(val reason: String) : InstallResult
    }

    fun installedRuntimes(): List<InstalledRuntime> {
        if (!runtimeRoot.isDirectory) return emptyList()
        return runtimeRoot.listFiles()?.filter { it.isDirectory }?.mapNotNull { dir ->
            val metadata = File(dir, "goldmc-runtime.properties")
            if (!metadata.isFile) return@mapNotNull null
            val values = metadata.readLines().mapNotNull {
                val split = it.split("=", limit = 2)
                if (split.size == 2) split[0] to split[1] else null
            }.toMap()
            val version = values["version"] ?: return@mapNotNull null
            val abi = values["abi"] ?: return@mapNotNull null
            InstalledRuntime(dir.name, version, abi, dir)
        } ?: emptyList()
    }

    suspend fun install(packageInfo: RuntimePackage): InstallResult = withContext(Dispatchers.IO) {
        try {
            validatePackage(packageInfo)
            runtimeRoot.mkdirs()
            val archive = File(runtimeRoot, "${packageInfo.id}.download")
            val staging = File(runtimeRoot, "${packageInfo.id}.staging")
            val target = File(runtimeRoot, packageInfo.id)
            val backup = File(runtimeRoot, "${packageInfo.id}.backup")
            archive.delete()
            staging.deleteRecursively()
            backup.deleteRecursively()

            download(packageInfo.downloadUrl, archive)
            val actualHash = sha256(archive)
            require(actualHash.equals(packageInfo.sha256, ignoreCase = true)) {
                "Runtime archive checksum mismatch."
            }

            staging.mkdirs()
            extractSafely(archive, staging)
            validateRuntimeLayout(staging)
            File(staging, "goldmc-runtime.properties").writeText(
                "version=${packageInfo.version}\nabi=${packageInfo.abi}\n"
            )

            if (target.exists()) {
                check(target.renameTo(backup)) { "Could not move the previous runtime aside." }
            }
            if (!staging.renameTo(target)) {
                if (backup.exists()) backup.renameTo(target)
                error("Could not activate the installed runtime.")
            }
            backup.deleteRecursively()
            archive.delete()
            InstallResult.Success(
                InstalledRuntime(packageInfo.id, packageInfo.version, packageInfo.abi, target)
            )
        } catch (error: Exception) {
            InstallResult.Failure(error.message ?: "Runtime installation failed.")
        }
    }

    fun remove(runtimeId: String): Boolean {
        if (!runtimeId.matches(Regex("[A-Za-z0-9._-]{1,80}"))) return false
        val target = File(runtimeRoot, runtimeId)
        return target.isDirectory && target.canonicalFile.parentFile == runtimeRoot.canonicalFile &&
            target.deleteRecursively()
    }

    private fun validatePackage(info: RuntimePackage) {
        require(info.id.matches(Regex("[A-Za-z0-9._-]{1,80}"))) { "Invalid runtime identifier." }
        require(info.version.isNotBlank()) { "Runtime version is missing." }
        require(info.abi in Build.SUPPORTED_ABIS) { "This runtime does not match the device ABI." }
        require(info.downloadUrl.startsWith("https://", ignoreCase = true)) {
            "Runtime downloads must use HTTPS."
        }
        require(info.sha256.matches(Regex("[A-Fa-f0-9]{64}"))) { "A valid SHA-256 checksum is required." }
    }

    private fun download(address: String, destination: File) {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            requestMethod = "GET"
            setRequestProperty("User-Agent", "GoldMC-Launcher/0.1")
        }
        try {
            connection.connect()
            require(connection.responseCode in 200..299) {
                "Runtime download failed (HTTP ${connection.responseCode})."
            }
            require(connection.url.protocol.equals("https", ignoreCase = true)) {
                "Runtime download redirected to a non-HTTPS URL."
            }
            connection.inputStream.use { input ->
                FileOutputStream(destination).use { output -> input.copyTo(output) }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun extractSafely(archive: File, destination: File) {
        val root = destination.canonicalFile
        ZipInputStream(BufferedInputStream(FileInputStream(archive))).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val output = File(destination, entry.name).canonicalFile
                require(output == root || output.path.startsWith(root.path + File.separator)) {
                    "Runtime archive contains an unsafe path."
                }
                if (entry.isDirectory) {
                    output.mkdirs()
                } else {
                    output.parentFile?.mkdirs()
                    FileOutputStream(output).use { zip.copyTo(it) }
                }
                zip.closeEntry()
            }
        }
    }

    private fun validateRuntimeLayout(root: File) {
        val release = File(root, "release")
        val jvmLibrary = listOf(
            "lib/server/libjvm.so",
            "lib/aarch64/server/libjvm.so",
            "lib/arm/server/libjvm.so",
            "lib/libjvm.so"
        ).any { File(root, it).isFile }
        require(release.isFile && jvmLibrary) {
            "Archive is not a recognizable Java runtime (missing release metadata or libjvm.so)."
        }
    }
}
