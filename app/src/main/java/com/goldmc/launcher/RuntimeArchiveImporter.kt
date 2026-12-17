package com.goldmc.launcher

import android.content.ContentResolver
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Imports a user-selected Android/Bionic JRE archive (ZIP or TAR.XZ). This is separate from
 * Minecraft game files: only the Java runtime is imported. No game files are copied or modified.
 */
class RuntimeArchiveImporter(
    private val manager: AndroidJavaRuntimeManager,
    private val resolver: ContentResolver,
    private val stagingCache: File
) {
    data class ImportResult(val runtime: AndroidJavaRuntimeManager.InstalledRuntime, val sha256: String)

    suspend fun importRuntimeArchive(
        archiveUri: Uri,
        runtimeId: String,
        version: String,
        abi: String = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
    ): Result<ImportResult> = withContext(Dispatchers.IO) {
        runCatching {
            require(abi == Build.SUPPORTED_ABIS.firstOrNull()) { "Runtime ABI must match GoldMC's native process ABI." }
            require(runtimeId.matches(Regex("[A-Za-z0-9._-]{1,80}"))) { "Invalid runtime identifier." }
            stagingCache.mkdirs()
            val archive = File(stagingCache, "goldmc-runtime-import-${System.nanoTime()}.archive")
            try {
                val input = resolver.openInputStream(archiveUri)
                    ?: error("The selected runtime archive cannot be opened.")
                input.use { source ->
                    FileOutputStream(archive).use { target ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val count = source.read(buffer)
                            if (count < 0) break
                            total += count
                            require(total <= 1_500_000_000L) { "Runtime archive exceeds 1.5 GB." }
                            target.write(buffer, 0, count)
                        }
                    }
                }
                val digest = MessageDigest.getInstance("SHA-256")
                FileInputStream(archive).use { stream ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                    }
                }
                val checksum = digest.digest().joinToString("") { "%02x".format(it) }
                val installed = manager.installLocalArchive(runtimeId, version, abi, archive)
                    .getOrThrow()
                ImportResult(installed, checksum)
            } finally {
                archive.delete()
            }
        }
    }
}
