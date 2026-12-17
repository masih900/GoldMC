package com.goldmc.launcher

import android.content.ContentResolver
import android.net.Uri
import java.io.Closeable

/**
 * Read-only, no-copy access to individual files in the user's selected Minecraft tree.
 * This intentionally exposes document handles instead of pretending SAF URIs are POSIX paths.
 */
class SafGameFileAccess(
    private val resolver: ContentResolver,
    private val directories: GameDirectoryManager,
    private val descriptors: SafClasspathBridge,
    private val gameTree: Uri,
) : Closeable {
    data class FileHandle(val relativePath: String, val uri: Uri, val descriptor: SafClasspathBridge.OpenDocument) : Closeable {
        val processLocalPath: String get() = descriptor.processLocalPath
        override fun close() = descriptor.close()
    }

    class SessionFiles internal constructor(val files: List<FileHandle>) : Closeable {
        override fun close() = files.asReversed().forEach { runCatching { it.close() } }
        fun classpath(): String = files.joinToString(java.io.File.pathSeparator) { it.processLocalPath }
    }

    fun exists(relativePath: String): Boolean = directories.findDocument(gameTree, relativePath) != null

    fun list(relativePath: String = ""): List<GameDirectoryManager.DocumentEntry> =
        directories.listRelative(gameTree, relativePath)

    fun walk(relativePath: String = "", maxDepth: Int = 32, maxEntries: Int = 100_000): List<Pair<String, GameDirectoryManager.DocumentEntry>> =
        directories.walkFiles(gameTree, relativePath, maxDepth, maxEntries)

    /** Opens a group of selected files and closes all earlier handles if any open fails. */
    fun openSessionFiles(relativePaths: List<String>): Result<SessionFiles> = runCatching {
        val opened = mutableListOf<FileHandle>()
        try {
            relativePaths.distinct().forEach { path -> opened += openReadOnly(path).getOrThrow() }
            SessionFiles(opened.toList())
        } catch (error: Throwable) {
            opened.asReversed().forEach { runCatching { it.close() } }
            throw error
        }
    }

    fun readBytes(relativePath: String, maxBytes: Int = 16 * 1024 * 1024): Result<ByteArray> = runCatching {
        require(maxBytes in 1..64 * 1024 * 1024) { "Read limit must be between 1 and 64 MiB." }
        val uri = directories.findDocument(gameTree, relativePath)
            ?: error("Minecraft file is missing: $relativePath")
        resolver.openInputStream(uri)?.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= maxBytes) { "Minecraft file exceeds the safe read limit." }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        } ?: error("Could not open Minecraft file: $relativePath")
    }

    fun openReadOnly(relativePath: String): Result<FileHandle> = runCatching {
        require(relativePath.isNotBlank() && !relativePath.startsWith('/') && !relativePath.startsWith('\\')) { "A relative game path is required." }
        val segments = relativePath.replace('\\', '/').split('/')
        require(segments.none { it == ".." || it.isBlank() }) { "Unsafe game path." }
        val uri = directories.findDocument(gameTree, relativePath)
            ?: error("Minecraft file is missing: $relativePath")
        val handle = descriptors.openReadOnly(uri)
        FileHandle(relativePath, uri, handle)
    }

    fun readText(relativePath: String, maxBytes: Int = 8 * 1024 * 1024): Result<String> = runCatching {
        val uri = directories.findDocument(gameTree, relativePath)
            ?: error("Minecraft file is missing: $relativePath")
        resolver.openInputStream(uri)?.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= maxBytes) { "Game metadata exceeds the safe read limit." }
                output.write(buffer, 0, count)
            }
            output.toString(Charsets.UTF_8.name())
        } ?: error("Could not open Minecraft file: $relativePath")
    }

    override fun close() = descriptors.close()
}
