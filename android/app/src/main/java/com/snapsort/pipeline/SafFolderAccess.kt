package com.snapsort.pipeline

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import com.snapsort.common.AppException
import com.snapsort.common.ErrorCode
import java.io.FileNotFoundException
import java.io.InputStream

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
 * Reads only: the camera feature adds file creation. Never deletes or changes a user's photo
 * (detailed-design 3-4).
 */
class SafFolderAccess(
    private val resolver: ContentResolver,
) {
    /** The folder's read permission was persisted and is still granted. */
    fun hasPersistedPermission(treeUri: Uri): Boolean = resolver.persistedUriPermissions.any { it.uri == treeUri && it.isReadPermission }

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
    }
}
