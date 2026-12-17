package com.goldmc.launcher

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Installs Android-compatible Java runtime archives supplied by a trusted runtime catalog.
 *
 * This deliberately does not bundle or download a Linux desktop JRE: those binaries are
 * not interchangeable with Android/Bionic runtimes. Catalog downloads are checksum-pinned;
 * ZIP and TAR.XZ archives are extracted with path/link traversal checks.
 */
class AndroidJavaRuntimeManager(context: Context) {
    private val runtimeRoot = File(context.filesDir, "runtimes")

    data class RuntimePackage(
        val id: String,
        val version: String,
        val abi: String,
        val downloadUrl: String,
        val sha256: String,
        val minAndroidApi: Int = 26,
    )

    data class InstalledRuntime(
        val id: String,
        val version: String,
        val abi: String,
        val directory: File,
    ) {
        val majorVersion: Int get() {
            val normalized = version.trim().trim('"')
            val first = normalized.substringBefore('.').toIntOrNull() ?: return 0
            return if (first == 1) normalized.split('.').getOrNull(1)?.takeWhile(Char::isDigit)?.toIntOrNull() ?: 8 else first
        }
    }

    sealed interface InstallResult {
        data class Success(val runtime: InstalledRuntime) : InstallResult
        data class Failure(val reason: String) : InstallResult
    }

    /** Verified Android/Bionic runtime packages. Java 21 packages require Android API 29+. */
    fun availableRuntimePackages(): List<RuntimePackage> {
        val processAbi = Build.SUPPORTED_ABIS.firstOrNull() ?: return emptyList()
        return listOf(
            RuntimePackage(
                id = "openjdk17-arm64", version = "17", abi = "arm64-v8a",
                downloadUrl = "https://github.com/PojavLauncherTeam/android-openjdk-build-multiarch/releases/download/jre17-ec28559/jre17-arm64-20210825-release.tar.xz",
                sha256 = "c64583ac2e0ec8857e43456fa9adcf482c6a8e454a7133173bf15692d2478b8d",
            ),
            RuntimePackage(
                id = "openjdk17-armv7", version = "17", abi = "armeabi-v7a",
                downloadUrl = "https://github.com/PojavLauncherTeam/android-openjdk-build-multiarch/releases/download/jre17-ec28559/jre17-arm-20210914-release.tar.xz",
                sha256 = "1c27a6a839fc76fc14618ad547b212f881f8d5b8dfa0c5853a38817ba316b428",
            ),
            RuntimePackage(
                id = "openjdk17-x86", version = "17", abi = "x86",
                downloadUrl = "https://github.com/PojavLauncherTeam/android-openjdk-build-multiarch/releases/download/jre17-ec28559/jre17-x86-20220225-release.tar.xz",
                sha256 = "51a51b05cb19a830733864c10a1a706353224353941842362dc6376cc0ab0658",
            ),
            RuntimePackage(
                id = "openjdk17-x86_64", version = "17", abi = "x86_64",
                downloadUrl = "https://github.com/PojavLauncherTeam/android-openjdk-build-multiarch/releases/download/jre17-ec28559/jre17-x86_64-20210825-release.tar.xz",
                sha256 = "ebbdf75ab864a83671a108032c30e67174f79cc19596cfc1d7bfb71be26b6e71",
            ),
            RuntimePackage(
                id = "openjdk21-arm64", version = "21.0.12.8", abi = "arm64-v8a",
                downloadUrl = "https://github.com/Unxkki/nlauncher-jre-android/releases/download/jre21-21.0.12.8-nl1/jre21-android-arm64.tar.xz",
                sha256 = "60f96068aa26f8d36241de8ff82b13484ee3a4c2033bda6aa1a0008fef7ff869",
                minAndroidApi = 29,
            ),
            RuntimePackage(
                id = "openjdk21-armv7", version = "21.0.12.8", abi = "armeabi-v7a",
                downloadUrl = "https://github.com/Unxkki/nlauncher-jre-android/releases/download/jre21-21.0.12.8-nl1/jre21-android-arm.tar.xz",
                sha256 = "10b4167773f399cec457c8abb8f9656f256bff57d651ac0468cfd9fc53a771e5",
                minAndroidApi = 29,
            ),
        ).filter { it.abi == processAbi && Build.VERSION.SDK_INT >= it.minAndroidApi }
    }

    fun installedRuntimes(): List<InstalledRuntime> {
        if (!runtimeRoot.isDirectory) return emptyList()
        val root = runCatching { runtimeRoot.canonicalFile }.getOrNull() ?: return emptyList()
        return runtimeRoot.listFiles()?.filter { it.isDirectory }?.mapNotNull { dir ->
            val safeDir = runCatching { dir.canonicalFile }.getOrNull() ?: return@mapNotNull null
            if (safeDir.parentFile != root) return@mapNotNull null
            val metadata = File(safeDir, "goldmc-runtime.properties")
            if (!metadata.isFile) return@mapNotNull null
            val values = runCatching { metadata.readLines().mapNotNull {
                val split = it.split("=", limit = 2)
                if (split.size == 2) split[0] to split[1] else null
            }.toMap() }.getOrNull() ?: return@mapNotNull null
            val version = values["version"]?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val abi = values["abi"]?.takeIf { it == Build.SUPPORTED_ABIS.firstOrNull() } ?: return@mapNotNull null
            if (!File(safeDir, "release").isFile || findJvmLibrary(safeDir) == null) return@mapNotNull null
            InstalledRuntime(safeDir.name, version, abi, safeDir)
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
            normalizeRuntimeRoot(staging)
            validateRuntimeLayout(staging, packageInfo.abi)
            listOf(File(staging, "bin/java"), File(staging, "jre/bin/java"))
                .filter { it.isFile }
                .forEach { executable ->
                    require(executable.setExecutable(true, true) || executable.canExecute()) {
                        "Could not mark the runtime Java executable as executable."
                    }
                }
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
            if (packageInfo.id.matches(Regex("[A-Za-z0-9._-]{1,80}"))) {
                File(runtimeRoot, "${packageInfo.id}.staging").deleteRecursively()
                File(runtimeRoot, "${packageInfo.id}.download").delete()
                val backup = File(runtimeRoot, "${packageInfo.id}.backup")
                val target = File(runtimeRoot, packageInfo.id)
                if (backup.exists() && !target.exists()) backup.renameTo(target)
            }
            InstallResult.Failure(error.message ?: "Runtime installation failed.")
        }
    }

    /** Installs a previously selected local archive; the archive is never treated as a game file. */
    suspend fun installLocalArchive(
        runtimeId: String,
        version: String,
        abi: String,
        archive: File,
    ): Result<InstalledRuntime> = withContext(Dispatchers.IO) {
        runCatching {
            require(runtimeId.matches(Regex("[A-Za-z0-9._-]{1,80}"))) { "Invalid runtime identifier." }
            require(version.isNotBlank()) { "Runtime version is missing." }
            require(abi == Build.SUPPORTED_ABIS.firstOrNull()) { "Runtime ABI must match GoldMC's native process ABI." }
            require(archive.isFile && archive.length() in 1..1_500_000_000L) { "Runtime archive is empty or too large." }
            runtimeRoot.mkdirs()
            val staging = File(runtimeRoot, "$runtimeId.staging")
            val target = File(runtimeRoot, runtimeId)
            val backup = File(runtimeRoot, "$runtimeId.backup")
            staging.deleteRecursively()
            backup.deleteRecursively()
            staging.mkdirs()
            try {
                extractSafely(archive, staging)
                normalizeRuntimeRoot(staging)
                validateRuntimeLayout(staging, abi)
                val detectedVersion = readRuntimeVersion(staging) ?: version
                listOf(File(staging, "bin/java"), File(staging, "jre/bin/java"))
                    .filter { it.isFile }
                    .forEach { executable ->
                        require(executable.setExecutable(true, true) || executable.canExecute()) {
                            "Could not mark runtime Java executable."
                        }
                    }
                File(staging, "goldmc-runtime.properties").writeText("version=$detectedVersion\nabi=$abi\n")
                if (target.exists()) check(target.renameTo(backup)) { "Could not back up previous runtime." }
                if (!staging.renameTo(target)) {
                    if (backup.exists()) backup.renameTo(target)
                    error("Could not activate imported runtime.")
                }
                backup.deleteRecursively()
                InstalledRuntime(runtimeId, detectedVersion, abi, target)
            } catch (error: Exception) {
                staging.deleteRecursively()
                if (backup.exists() && !target.exists()) backup.renameTo(target)
                throw error
            }
        }
    }

    private fun normalizeRuntimeRoot(root: File) {
        if (File(root, "release").isFile) return
        val candidates = root.walkTopDown().maxDepth(4).filter { it.isFile && it.name == "release" }.toList()
        val release = candidates.firstOrNull() ?: return
        val runtimeDirectory = release.parentFile ?: return
        if (runtimeDirectory == root) return
        val entries = runtimeDirectory.listFiles().orEmpty()
        entries.forEach { entry ->
            val destination = File(root, entry.name)
            require(!destination.exists()) { "Runtime archive has conflicting top-level entries." }
            check(entry.renameTo(destination)) { "Could not normalize runtime archive layout." }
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
        require(Build.VERSION.SDK_INT >= info.minAndroidApi) {
            "This Java ${info.version} runtime requires Android API ${info.minAndroidApi} or newer."
        }
        require(info.abi == Build.SUPPORTED_ABIS.firstOrNull()) { "Runtime ABI must match GoldMC's native process ABI." }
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
            val declaredLength = connection.contentLengthLong
            require(declaredLength <= 1_500_000_000L || declaredLength < 0) {
                "Runtime archive exceeds the 1.5 GB safety limit."
            }
            connection.inputStream.use { input ->
                FileOutputStream(destination).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= 1_500_000_000L) { "Runtime archive exceeds the 1.5 GB safety limit." }
                        output.write(buffer, 0, count)
                    }
                }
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
        RuntimeArchiveExtractor.extract(archive, destination)
    }

    private fun readRuntimeVersion(root: File): String? {
        val release = File(root, "release")
        if (!release.isFile) return null
        val line = release.useLines { lines -> lines.firstOrNull { it.startsWith("JAVA_VERSION=") } }
            ?: return null
        return line.substringAfter('=').trim().trim('"').takeIf { it.isNotBlank() }
    }

    private fun validateRuntimeLayout(root: File, abi: String) {
        val release = File(root, "release")
        val jvmLibrary = findJvmLibrary(root)
        require(release.isFile && jvmLibrary != null) {
            "Archive is not a recognizable Java runtime (missing release metadata or libjvm.so)."
        }
        val javaExecutable = listOf(File(root, "bin/java"), File(root, "jre/bin/java"))
            .firstOrNull { it.isFile }
        require(javaExecutable != null) { "Runtime is missing its Java launcher executable." }
        val releaseText = release.readText()
        require(Regex("(?m)^JAVA_VERSION=\"?[^\r\n]+\"?$").containsMatchIn(releaseText)) {
            "Runtime release metadata does not declare JAVA_VERSION."
        }
        val expectedMachine = when (abi) {
            "arm64-v8a" -> 183 // EM_AARCH64
            "armeabi-v7a", "armeabi" -> 40 // EM_ARM
            "x86" -> 3 // EM_386
            "x86_64" -> 62 // EM_X86_64
            else -> error("Unsupported Android runtime ABI: $abi")
        }
        FileInputStream(jvmLibrary!!).use { input ->
            val header = ByteArray(20)
            var offset = 0
            while (offset < header.size) {
                val count = input.read(header, offset, header.size - offset)
                if (count < 0) break
                offset += count
            }
            require(offset == header.size && header[0] == 0x7f.toByte() &&
                header[1] == 'E'.code.toByte() && header[2] == 'L'.code.toByte() &&
                header[3] == 'F'.code.toByte()) { "libjvm.so is not a valid ELF binary." }
            val machine = (header[18].toInt() and 0xff) or ((header[19].toInt() and 0xff) shl 8)
            require(machine == expectedMachine) {
                "Runtime ELF architecture does not match $abi (machine=$machine)."
            }
        }
    }

    private fun findJvmLibrary(root: File): File? {
        val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: return null
        return root.walkTopDown().maxDepth(7).firstOrNull { file ->
            if (!file.isFile || file.name != "libjvm.so") return@firstOrNull false
            runCatching { file.canonicalFile.path.startsWith(canonicalRoot.path + File.separator) }
                .getOrDefault(false)
        }
    }

}
