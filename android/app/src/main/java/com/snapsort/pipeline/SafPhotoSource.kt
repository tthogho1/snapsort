package com.snapsort.pipeline

import android.net.Uri
import com.snapsort.batch.FolderGateway
import java.io.InputStream

/** Real [PhotoSource] and [FolderGateway] over SAF. */
class SafPhotoSource(
    private val saf: SafFolderAccess,
    private val loader: ImageLoader,
    private val scanner: FolderScanner,
) : PhotoSource,
    FolderGateway {
    override fun decode(file: ScannedFile): LoadedImage = loader.load(file.documentUri, file.mimeType, file.lastModified)

    override fun open(file: ScannedFile): InputStream = saf.openInputStream(file.documentUri)

    override fun hasPermission(treeUri: String): Boolean = saf.hasPersistedPermission(Uri.parse(treeUri))

    override fun scan(treeUri: String): List<ScannedFile> = scanner.scan(Uri.parse(treeUri))
}
