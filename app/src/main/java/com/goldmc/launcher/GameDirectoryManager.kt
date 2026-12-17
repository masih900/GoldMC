package com.goldmc.launcher

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.io.FileNotFoundException
import java.io.File

/**
 * Access to GoldMC's private installed game library and a user-selected SAF tree.
 * SAF imports remain read-only; GoldMC-managed installations use ordinary private files.
 */
class GameDirectoryManager(private val context: Context) {
    data class ImportedVersion(
        val id: String,
        val gameRootUri: Uri,
        val folderUri: Uri,
        val metadataUri: Uri,
        val clientJarUri: Uri?,
    )

    data class ScanResult(
        val rootUri: Uri,
        val versions: List<ImportedVersion>,
        val message: String,
    )

    data class DocumentEntry(val id: String, val name: String, val isDirectory: Boolean)

    fun saveSelectedTree(uri: Uri, grantFlags: Int) {
        val takeFlags = grantFlags and (
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
        context.contentResolver.takePersistableUriPermission(uri, takeFlags)
        context.getSharedPreferences("goldmc_game_directory", Context.MODE_PRIVATE)
            .edit().putString("tree_uri", uri.toString()).apply()
    }

    fun savedTreeUri(): Uri? = context.getSharedPreferences(
        "goldmc_game_directory", Context.MODE_PRIVATE
    ).getString("tree_uri", null)?.let(Uri::parse)

    fun scanSavedDirectory(): ScanResult? = savedTreeUri()?.let(::scan)

    /** Scans GoldMC's private, ordinary filesystem game directory. */
    fun scanLocalDirectory(gameRoot: File): ScanResult {
        return try {
            val root = gameRoot.canonicalFile
            val versionsRoot = if (root.name.equals("versions", true)) root else File(root, "versions")
            val candidates = if (looksLikeLocalVersion(root)) listOf(root) else versionsRoot.listFiles()?.filter { it.isDirectory }.orEmpty()
            val versions = candidates.mapNotNull { folder ->
                val id = folder.name
                if (!id.matches(Regex("[A-Za-z0-9._+-]{1,128}"))) return@mapNotNull null
                val metadata = File(folder, "$id.json")
                if (!metadata.isFile) return@mapNotNull null
                val jar = File(folder, "$id.jar").takeIf { it.isFile }
                ImportedVersion(id, Uri.fromFile(root), Uri.fromFile(folder), Uri.fromFile(metadata), jar?.let(Uri::fromFile))
            }.sortedBy { it.id }
            ScanResult(Uri.fromFile(root), versions, "GoldMC library: ${versions.size} installed version(s).")
        } catch (error: Exception) {
            ScanResult(Uri.fromFile(gameRoot), emptyList(), "Could not scan GoldMC library: ${error.message ?: "unknown error"}.")
        }
    }

    private fun looksLikeLocalVersion(folder: File): Boolean =
        folder.isDirectory && File(folder, "${folder.name}.json").isFile

    fun scan(treeUri: Uri): ScanResult {
        return try {
            val rootId = DocumentsContract.getTreeDocumentId(treeUri)
            val rootDocument = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)
            val rootName = displayName(rootDocument) ?: "Selected folder"
            val rootChildren = children(treeUri, rootId)

            val versionRoot = when {
                rootName.equals("versions", ignoreCase = true) -> rootId
                rootChildren.any { it.name.equals("versions", true) && it.isDirectory } ->
                    rootChildren.first { it.name.equals("versions", true) && it.isDirectory }.id
                else -> rootId
            }

            val candidateFolders = if (versionRoot == rootId && looksLikeVersionFolder(treeUri, rootId, rootName)) {
                listOf(DocumentEntry(rootId, rootName, true))
            } else {
                children(treeUri, versionRoot).filter { it.isDirectory }
            }

            val versions = candidateFolders.mapNotNull { folder ->
                val contents = children(treeUri, folder.id)
                val metadata = contents.firstOrNull {
                    !it.isDirectory && it.name.equals("${folder.name}.json", true)
                } ?: return@mapNotNull null
                val jar = contents.firstOrNull {
                    !it.isDirectory && it.name.equals("${folder.name}.jar", true)
                }
                ImportedVersion(
                    id = folder.name,
                    gameRootUri = treeUri,
                    folderUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, folder.id),
                    metadataUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, metadata.id),
                    clientJarUri = jar?.let { DocumentsContract.buildDocumentUriUsingTree(treeUri, it.id) },
                )
            }.sortedBy { it.id }

            ScanResult(
                rootUri = treeUri,
                versions = versions,
                message = if (versions.isEmpty()) {
                    "No matching version JSON files found. Select .minecraft, its versions folder, or one version folder."
                } else {
                    "Found ${versions.size} existing version folder(s). Game files were not changed."
                }
            )
        } catch (error: Exception) {
            ScanResult(treeUri, emptyList(), "Could not read this folder: ${error.message ?: "permission or document-provider error"}.")
        }
    }

    /** Resolves a relative path under the selected SAF tree without copying the file. */
    fun findDocument(treeUri: Uri, relativePath: String): Uri? {
        if (relativePath.startsWith('/') || relativePath.startsWith('\\')) return null
        val normalized = relativePath.replace('\\', '/')
        val segments = normalized.split('/').filter { it.isNotBlank() && it != "." }
        if (segments.any { it == ".." || it.contains('\u0000') }) return null
        if (treeUri.scheme == "file") {
            val root = File(treeUri.path ?: return null).canonicalFile
            val target = File(root, segments.joinToString(File.separator)).canonicalFile
            if (target != root && !target.path.startsWith(root.path + File.separator)) return null
            return if (target.exists()) Uri.fromFile(target) else null
        }
        var parentId = DocumentsContract.getTreeDocumentId(treeUri)
        var found: DocumentEntry? = null
        for ((index, segment) in segments.withIndex()) {
            found = children(treeUri, parentId).firstOrNull { it.name == segment } ?: return null
            if (index < segments.lastIndex) {
                if (!found.isDirectory) return null
                parentId = found.id
            }
        }
        val entry = found ?: return null
        return DocumentsContract.buildDocumentUriUsingTree(treeUri, entry.id)
    }

    fun exists(treeUri: Uri, relativePath: String): Boolean = findDocument(treeUri, relativePath) != null

    fun readText(treeUri: Uri, relativePath: String, maxBytes: Int = 8 * 1024 * 1024): String? {
        val uri = findDocument(treeUri, relativePath) ?: return null
        return context.contentResolver.openInputStream(uri)?.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= maxBytes) { "File exceeds the safe read limit: $relativePath" }
                output.write(buffer, 0, count)
            }
            output.toString(Charsets.UTF_8.name())
        }
    }

    /** Recursively enumerates a bounded read-only view of the selected tree. */
    fun walkFiles(
        treeUri: Uri,
        relativePath: String = "",
        maxDepth: Int = 32,
        maxEntries: Int = 100_000,
    ): List<Pair<String, DocumentEntry>> {
        require(maxDepth in 1..64) { "Directory traversal depth is outside the safe range." }
        if (treeUri.scheme == "file") {
            val start = findDocument(treeUri, relativePath)?.path?.let(::File) ?: return emptyList()
            val output = mutableListOf<Pair<String, DocumentEntry>>()
            fun visit(dir: File, prefix: String, depth: Int) {
                require(depth <= maxDepth) { "Selected game tree exceeds the safe traversal depth." }
                dir.listFiles()?.forEach { child ->
                    require(output.size < maxEntries) { "Selected game tree exceeds the safe entry limit." }
                    val rel = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                    output += rel to DocumentEntry(child.absolutePath, child.name, child.isDirectory)
                    if (child.isDirectory) visit(child, rel, depth + 1)
                }
            }
            visit(start, relativePath.trim('/'), 0)
            return output
        }
        require(maxEntries in 1..250_000) { "Directory traversal entry limit is outside the safe range." }
        val rootId = if (relativePath.isBlank()) DocumentsContract.getTreeDocumentId(treeUri)
        else {
            val root = findDocument(treeUri, relativePath) ?: return emptyList()
            if (!isDirectory(treeUri, root)) return emptyList()
            DocumentsContract.getDocumentId(root)
        }
        val output = mutableListOf<Pair<String, DocumentEntry>>()
        val visited = mutableSetOf<String>()
        fun visit(parentId: String, prefix: String, depth: Int) {
            require(depth <= maxDepth) { "Selected game tree exceeds the safe traversal depth." }
            if (!visited.add(parentId)) return
            for (entry in children(treeUri, parentId)) {
                require(output.size < maxEntries) { "Selected game tree exceeds the safe entry limit." }
                val relative = if (prefix.isEmpty()) entry.name else "$prefix/${entry.name}"
                output += relative to entry
                if (entry.isDirectory) visit(entry.id, relative, depth + 1)
            }
        }
        visit(rootId, relativePath.replace('\\', '/').trim('/'), 0)
        return output
    }

    private fun isDirectory(treeUri: Uri, documentUri: Uri): Boolean {
        val projection = arrayOf(DocumentsContract.Document.COLUMN_MIME_TYPE)
        context.contentResolver.query(documentUri, projection, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return false
            return cursor.getString(0) == DocumentsContract.Document.MIME_TYPE_DIR
        }
        return false
    }

    fun listRelative(treeUri: Uri, relativePath: String = ""): List<DocumentEntry> {
        if (treeUri.scheme == "file") {
            val dir = findDocument(treeUri, relativePath)?.path?.let(::File) ?: return emptyList()
            if (!dir.isDirectory) return emptyList()
            return dir.listFiles()?.take(MAX_CHILDREN_PER_DIRECTORY)?.map { DocumentEntry(it.absolutePath, it.name, it.isDirectory) }.orEmpty()
        }
        val parentId = if (relativePath.isBlank()) DocumentsContract.getTreeDocumentId(treeUri)
        else {
            val uri = findDocument(treeUri, relativePath) ?: return emptyList()
            DocumentsContract.getDocumentId(uri)
        }
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentId)
        if (!isDirectory(treeUri, parentUri)) return emptyList()
        return children(treeUri, parentId)
    }

    private fun looksLikeVersionFolder(treeUri: Uri, rootId: String, rootName: String): Boolean =
        children(treeUri, rootId).any { !it.isDirectory && it.name.equals("$rootName.json", true) }

    private fun children(treeUri: Uri, parentDocumentId: String): List<DocumentEntry> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        val result = mutableListOf<DocumentEntry>()
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val typeColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (cursor.moveToNext()) {
                val id = cursor.getString(idColumn) ?: continue
                val name = cursor.getString(nameColumn) ?: continue
                val isDirectory = cursor.getString(typeColumn) == DocumentsContract.Document.MIME_TYPE_DIR
                require(result.size < MAX_CHILDREN_PER_DIRECTORY) {
                    "The selected folder contains more than $MAX_CHILDREN_PER_DIRECTORY entries."
                }
                require(name != "." && name != ".." && !name.contains('/') && !name.contains('\\') && !name.contains('\u0000')) {
                    "The document provider returned an unsafe file name."
                }
                result += DocumentEntry(id, name, isDirectory)
            }
        } ?: throw FileNotFoundException("The selected folder is no longer available.")
        return result
    }

    private fun displayName(documentUri: Uri): String? {
        val projection = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        context.contentResolver.query(documentUri, projection, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) return cursor.getString(0)
        }
        return null
    }

    companion object {
        private const val MAX_CHILDREN_PER_DIRECTORY = 50_000
    }
}
