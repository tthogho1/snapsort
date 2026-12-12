package com.snapsort.pipeline

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import com.snapsort.common.AppException
import com.snapsort.common.ErrorCode
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream

/** One file directly inside the target folder, as found by a scan (detailed-design 6-4). */
data class ScannedFile(
    val documentId: String,
    val documentUri: Uri,
    val displayName: String,
    val mimeType: String,
    /** Null when the provider does not report a size (U-04). */
    val sizeBytes: Long?,
    val lastModified: Long,
)

/**
 * Storage Access Framework operations on the user-chosen folder (detailed-design 2-4, 6-4).
 * Reads photos, and creates new files for the camera. Never deletes or changes a user's photo
 * (detailed-design 3-4): [delete] is only for the empty file of a capture that failed.
 */
class SafFolderAccess(
    private val resolver: ContentResolver,
) {
    /** The folder's read permission was persisted and is still granted. */
    fun hasPersistedPermission(treeUri: Uri): Boolean = resolver.persistedUriPermissions.any { it.uri == treeUri && it.isReadPermission }

    /** The folder's write permission was persisted and is still granted (needed to save captures). */
    fun hasPersistedWritePermission(treeUri: Uri): Boolean =
        resolver.persistedUriPermissions.any { it.uri == treeUri && it.isWritePermission }

    /**
     * Lists the folder's direct children, excluding sub-folders.
     * Throws [AppException] FOLDER_PERMISSION_LOST when the folder cannot be read (gone or revoked).
     */
    fun listChildren(treeUri: Uri): List<ScannedFile> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
        val cursor =
            try {
                resolver.query(children, COLUMNS, null, null, null)
            } catch (e: SecurityException) {
                throw AppException(ErrorCode.FOLDER_PERMISSION_LOST, "folder permission revoked", e)
            } catch (e: IllegalArgumentException) {
                throw AppException(ErrorCode.FOLDER_PERMISSION_LOST, "folder not found", e)
            } ?: throw AppException(ErrorCode.FOLDER_PERMISSION_LOST, "folder cannot be listed")

        return cursor.use { c ->
            val files = mutableListOf<ScannedFile>()
            while (c.moveToNext()) {
                val mime = c.getString(COL_MIME) ?: continue
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                val docId = c.getString(COL_ID) ?: continue
                files +=
                    ScannedFile(
                        documentId = docId,
                        documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId),
                        displayName = c.getString(COL_NAME) ?: docId,
                        mimeType = mime,
                        sizeBytes = if (c.isNull(COL_SIZE)) null else c.getLong(COL_SIZE),
                        lastModified = if (c.isNull(COL_MODIFIED)) 0L else c.getLong(COL_MODIFIED),
                    )
            }
            files
        }
    }

    /** Opens a document for reading. Throws [FileNotFoundException] when it is gone. */
    fun openInputStream(uri: Uri): InputStream = resolver.openInputStream(uri) ?: throw FileNotFoundException("cannot open $uri")

    /** A file created by [createUniqueFile]: its URI and the name the provider actually gave it. */
    data class CreatedFile(
        val uri: Uri,
        val displayName: String,
    )

    /**
     * Creates an empty file `{baseName}.{extension}` directly in the folder. If that name is taken,
     * `{baseName}_1.{extension}`, `_2`, … is used (basic-design SCR-02).
     *
     * The folder is not listed first (it can hold thousands of photos, and a capture must save within
     * 2 s). Instead the file is created under the wanted name; a provider that finds the name taken
     * gives the new file another name (e.g. `name (1).jpg`), so that file is removed and the next
     * suffix is tried. Clashes only happen for captures within the same second.
     *
     * Throws [AppException] FOLDER_PERMISSION_LOST when the folder is gone or not writable, and
     * E_CAPTURE_FAILED when the provider creates no file or no free name is found.
     */
    fun createUniqueFile(
        treeUri: Uri,
        baseName: String,
        extension: String,
        mimeType: String,
    ): CreatedFile {
        val folder = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
        for (n in 0 until MAX_NAME_ATTEMPTS) {
            val wanted = if (n == 0) "$baseName.$extension" else "${baseName}_$n.$extension"
            val uri =
                try {
                    DocumentsContract.createDocument(resolver, folder, mimeType, wanted)
                } catch (e: SecurityException) {
                    throw AppException(ErrorCode.FOLDER_PERMISSION_LOST, "folder not writable", e)
                } catch (e: FileNotFoundException) {
                    throw AppException(ErrorCode.FOLDER_PERMISSION_LOST, "folder not found", e)
                } ?: throw AppException(ErrorCode.E_CAPTURE_FAILED, "provider created no file")
            val actual = displayName(uri) ?: wanted
            if (actual == wanted) return CreatedFile(uri, actual)
            // The name was taken and the provider renamed ours: drop it and try the next suffix.
            delete(uri)
        }
        throw AppException(ErrorCode.E_CAPTURE_FAILED, "no free file name for $baseName")
    }

    /** Opens a document for writing. Throws [FileNotFoundException] when it is gone. */
    fun openOutputStream(uri: Uri): OutputStream = resolver.openOutputStream(uri, "w") ?: throw FileNotFoundException("cannot open $uri")

    /** Deletes a document. Only for removing the empty file of a failed capture. Returns false if it could not. */
    fun delete(uri: Uri): Boolean =
        try {
            DocumentsContract.deleteDocument(resolver, uri)
        } catch (e: FileNotFoundException) {
            false
        } catch (e: SecurityException) {
            false
        }

    private fun displayName(uri: Uri): String? =
        resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    private companion object {
        val COLUMNS =
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            )
        const val COL_ID = 0
        const val COL_NAME = 1
        const val COL_MIME = 2
        const val COL_SIZE = 3
        const val COL_MODIFIED = 4

        /** Captures within one second get `_1`, `_2`, …; more than this is not a real case. */
        const val MAX_NAME_ATTEMPTS = 100
    }
}
