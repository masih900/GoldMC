package com.goldmc.launcher

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import android.os.ProxyFileDescriptorCallback
import java.io.Closeable
import java.io.FileNotFoundException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Exposes SAF documents as seekable proxy file descriptors without copying their bytes.
 *
 * The returned /proc/self/fd paths are valid only inside this Android process. They must be
 * consumed by an in-process/embedded JVM; they are NOT valid arguments for ProcessBuilder's
 * child process. The proxy callback forwards random reads to the selected document provider.
 */
class SafClasspathBridge(context: Context) : Closeable {
    class OpenDocument internal constructor(
        val uri: Uri,
        val processLocalPath: String,
        private val descriptor: ParcelFileDescriptor,
        private val onClosed: (OpenDocument) -> Unit
    ) : Closeable {
        private val released = AtomicBoolean(false)
        override fun close() {
            if (!released.compareAndSet(false, true)) return
            try { descriptor.close() } finally { onClosed(this) }
        }
    }

    private val resolver: ContentResolver = context.contentResolver
    private val storage = context.getSystemService(StorageManager::class.java)
    private val callbackThread = HandlerThread("GoldMC-SAF-IO").apply { start() }
    private val handler = Handler(callbackThread.looper)
    private val opened = LinkedHashSet<OpenDocument>()
    private val closed = AtomicBoolean(false)

    @Synchronized
    fun openReadOnly(uri: Uri): OpenDocument {
        check(!closed.get()) { "SAF classpath bridge is closed." }
        if (uri.scheme == "file") {
            val file = java.io.File(uri.path ?: throw FileNotFoundException("File URI has no path.")).canonicalFile
            require(file.isFile) { "Classpath entry must be a regular file: $uri" }
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            lateinit var document: OpenDocument
            document = OpenDocument(uri, file.absolutePath, descriptor) { closedDocument ->
                synchronized(this) { opened.remove(closedDocument) }
            }
            opened += document
            return document
        }
        val source = resolver.openFileDescriptor(uri, "r")
            ?: throw FileNotFoundException("Cannot open selected game document: $uri")
        try {
            val stat: StructStat = Os.fstat(source.fileDescriptor)
            require((stat.st_mode and OsConstants.S_IFMT) == OsConstants.S_IFREG) {
                "Classpath entry must be a regular file: $uri"
            }
            val sourceFd = source.fileDescriptor
            val proxy = storage.openProxyFileDescriptor(
                ParcelFileDescriptor.MODE_READ_ONLY,
                object : ProxyFileDescriptorCallback() {
                    override fun onGetSize(): Long = Os.fstat(sourceFd).st_size
                    override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
                        if (offset >= onGetSize()) return 0
                        var read = 0
                        while (read < minOf(size, data.size)) {
                            val count = Os.pread(sourceFd, data, read, minOf(size, data.size) - read, offset + read)
                            if (count <= 0) break
                            read += count
                        }
                        return read
                    }
                    override fun onWrite(offset: Long, size: Int, data: ByteArray): Int =
                        throw java.io.IOException("GoldMC game files are read-only.")
                    override fun onRelease() {
                        runCatching { source.close() }
                    }
                },
                handler
            )
            val path = "/proc/self/fd/${proxy.fd}"
            lateinit var document: OpenDocument
            document = OpenDocument(uri, path, proxy) { closedDocument ->
                synchronized(this) { opened.remove(closedDocument) }
            }
            opened += document
            return document
        } catch (error: Exception) {
            source.close()
            throw error
        }
    }

    /** Opens all jars in order and returns paths suitable for an embedded JVM in this process. */
    @Synchronized
    fun openClasspath(uris: List<Uri>): List<OpenDocument> {
        val result = mutableListOf<OpenDocument>()
        try {
            uris.distinct().forEach { result += openReadOnly(it) }
            return result
        } catch (error: Exception) {
            result.asReversed().forEach { runCatching { it.close() } }
            throw error
        }
    }

    @Synchronized
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        opened.toList().asReversed().forEach { runCatching { it.close() } }
        opened.clear()
        callbackThread.quitSafely()
    }
}
