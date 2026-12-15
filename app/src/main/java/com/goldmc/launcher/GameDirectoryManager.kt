package com.goldmc.launcher

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.database.Cursor
import java.io.FileNotFoundException

/**
 * Reads an existing Minecraft game directory selected by the user.
 * GoldMC never downloads, copies, patches, or installs game files here.
 */
class GameDirectoryManager(private val context: Context) {
    data class ImportedVersion(
        val id: String,
        val folderUri: Uri,
        val metadataUri: Uri,
        val clientJarUri: Uri?,
    )

    data class ScanResult(
        val rootUri: Uri,
        val versions: List<ImportedVersion>,
        val message: String,
    )

    fun saveSelectedTree(uri: Uri, grantFlags: Int) {
        val takeFlags = grantFlags and (
            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        context.contentResolver.takePersistableUriPermission(uri, takeFlags)
        context.getSharedPreferences("goldmc_game_directory", Context.MODE_PRIVATE)
            .edit().putString("tree_uri", uri.toString()).apply()
    }

    fun savedTreeUri(): Uri? = context.getSharedPreferences(
        "goldmc_game_directory", Context.MODE_PRIVATE
    ).getString("tree_uri", null)?.let(Uri::parse)

    fun scanSavedDirectory(): ScanResult? = savedTreeUri()?.let(::scan)

    fun scan(treeUri: Uri): ScanResult {
        return try {
            val rootId = DocumentsContract.getTreeDocumentId(treeUri)
            val rootDocument = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)
            val rootName = displayName(rootDocument) ?: "Selected folder"
            val rootChildren = children(treeUri, rootId)

            val versionRoot = when {
                rootName.equals("versions", ignoreCase = true) -> rootId
                rootChildren.any { it.name.equals("versions", ignoreCase = true) && it.isDirectory } ->
                    rootChildren.first { it.name.equals("versions", ignoreCase = true) && it.isDirectory }.id
                else -> rootId
            }

            val candidateFolders = if (versionRoot == rootId && looksLikeVersionFolder(treeUri, rootId, rootName)) {
                listOf(Child(rootId, rootName, true))
            } else {
                children(treeUri, versionRoot).filter { it.isDirectory }
            }

            val versions = candidateFolders.mapNotNull { folder ->
                val contents = children(treeUri, folder.id)
                val metadata = contents.firstOrNull {
                    !it.isDirectory && it.name.equals("${folder.name}.json", ignoreCase = true)
                } ?: return@mapNotNull null
                val jar = contents.firstOrNull {
                    !it.isDirectory && it.name.equals("${folder.name}.jar", ignoreCase = true)
                }
                ImportedVersion(
                    id = folder.name,
                    folderUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, folder.id),
                    metadataUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, metadata.id),
                    clientJarUri = jar?.let { DocumentsContract.buildDocumentUriUsingTree(treeUri, it.id) },
                )
            }.sortedBy { it.id }

            ScanResult(
                rootUri = treeUri,
                versions = versions,
                message = if (versions.isEmpty()) {
                    "No version folders with matching .json metadata were found. Select the .minecraft folder, its versions folder, or one version folder."
                } else {
                    "Found ${versions.size} existing version folder(s). Game files were not changed."
                }
            )
        } catch (error: Exception) {
            ScanResult(treeUri, emptyList(), "Could not read this folder: ${error.message ?: "permission or document-provider error"}.")
        }
    }

    private data class Child(val id: String, val name: String, val isDirectory: Boolean)

    private fun looksLikeVersionFolder(treeUri: Uri, rootId: String, rootName: String): Boolean {
        return children(treeUri, rootId).any {
            !it.isDirectory && it.name.equals("$rootName.json", ignoreCase = true)
        }
    }

    private fun children(treeUri: Uri, parentDocumentId: String): List<Child> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        val result = mutableListOf<Child>()
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val typeColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (cursor.moveToNext()) {
                val id = cursor.getString(idColumn) ?: continue
                val name = cursor.getString(nameColumn) ?: continue
                val isDirectory = cursor.getString(typeColumn) == DocumentsContract.Document.MIME_TYPE_DIR
                result += Child(id, name, isDirectory)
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
}
