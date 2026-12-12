package com.snapsort.testutil

import android.net.Uri
import android.provider.DocumentsContract

/**
 * The test folders in real shared storage (Pictures, snapsort-it folders) that the instrumented
 * tests stage with shell commands and let the app pick through the system folder picker.
 * Every folder is a directory of the primary external storage, served by the real
 * ExternalStorageProvider, so permissions behave exactly as in the app.
 */
object TestDocs {
    const val STORAGE_AUTHORITY = "com.android.externalstorage.documents"
    private const val PICTURES = "primary:Pictures"
    private const val BIG_FOLDER_SIZE = 300

    /**
     * A and B: the two folders of the permission test. p3: three photos. p300: one photo copied 300 times.
     * cam: an empty folder for the camera capture tests (camera-capture-flow IT-CAM-036..044).
     */
    val rootIds: List<String> = listOf("A", "B", "p3", "p300", "cam")

    fun dirName(root: String): String = "snapsort-it-$root"

    fun devicePath(root: String): String = "/sdcard/Pictures/${dirName(root)}"

    /** The tree URI the picker returns for the folder (and the one persisted by the app). */
    fun treeUri(root: String): Uri = DocumentsContract.buildTreeDocumentUri(STORAGE_AUTHORITY, "$PICTURES/${dirName(root)}")

    /** The document ID of the folder itself. */
    fun folderDocumentId(root: String): String = "$PICTURES/${dirName(root)}"

    /** Where the picker is opened (the folder itself). */
    fun documentUri(root: String): Uri = DocumentsContract.buildDocumentUri(STORAGE_AUTHORITY, folderDocumentId(root))

    /** The document ID the folder scan reports for a photo, as stored in `photo_record.document_id`. */
    fun documentId(
        root: String,
        name: String,
    ): String = "$PICTURES/${dirName(root)}/$name"

    fun names(root: String): List<String> =
        when (root) {
            "A", "p3" -> listOf("bus.jpg", "empty.jpg", "person.jpg")
            "B" -> listOf("bus.jpg")
            "cam" -> emptyList()
            "p300" -> List(BIG_FOLDER_SIZE) { "IMG_" + (it + 1).toString().padStart(3, '0') + ".jpg" }
            else -> throw IllegalArgumentException("unknown test folder $root")
        }

    /** The test APK asset a photo of the folder is made from. */
    fun assetOf(
        root: String,
        name: String,
    ): String = if (root == "p300") "images/bus.jpg" else "images/$name"
}
