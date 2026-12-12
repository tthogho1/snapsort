package com.snapsort.pipeline

import android.net.Uri
import android.os.Build

/**
 * Finds the photos to consider in the target folder (basic-design 4-2 step 2): direct children
 * only, supported image types only, sorted by display name (detailed-design 2-4).
 */
class FolderScanner(
    private val saf: SafFolderAccess,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
) {
    fun scan(treeUri: Uri): List<ScannedFile> = select(saf.listChildren(treeUri), sdkInt)

    companion object {
        private val ALWAYS = setOf("image/jpeg", "image/png")
        private val HEIF = setOf("image/heic", "image/heif")

        /** HEIC/HEIF is decoded with ImageDecoder, available from API 28 (detailed-design 2-5). */
        const val HEIF_MIN_SDK = 28

        fun isSupported(
            mimeType: String,
            sdkInt: Int,
        ): Boolean {
            val mime = mimeType.lowercase()
            return mime in ALWAYS || (sdkInt >= HEIF_MIN_SDK && mime in HEIF)
        }

        /**
         * SUPPORTED_MIME filter and `display_name` order (stable for equal names). Visible for tests.
         * Empty files are skipped: a camera capture creates its file about a second before the JPEG is
         * written, and a batch starting in that moment must leave it for the next run.
         */
        fun select(
            files: List<ScannedFile>,
            sdkInt: Int,
        ): List<ScannedFile> =
            files
                .filter { isSupported(it.mimeType, sdkInt) && it.sizeBytes != 0L }
                .sortedBy { it.displayName }
    }
}
