package com.snapsort.camera

import android.net.Uri
import com.snapsort.common.AppException
import com.snapsort.common.AppLogger
import com.snapsort.common.ErrorCode
import com.snapsort.data.SettingsRepository
import com.snapsort.pipeline.SafFolderAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.util.UUID
import kotlin.coroutines.coroutineContext

/** The result of one capture (basic-design 3-2 `CaptureResult`). */
sealed interface CaptureOutcome {
    data class Saved(
        val fileName: String,
    ) : CaptureOutcome

    data class Failed(
        val errorCode: ErrorCode,
    ) : CaptureOutcome
}

/**
 * Saves one photo into the target folder (detailed-design 1-6), independent of CameraX: [capture]
 * is given the function that writes the JPEG. No photo record is made: the next batch finds the
 * file as unprocessed.
 *
 * Every failure ends as a [CaptureOutcome.Failed] (never an exception, except cancellation), and the
 * file created for a capture that did not finish is always removed, cancellation included.
 */
class PhotoCapturer(
    private val settings: SettingsRepository,
    private val saf: SafFolderAccess,
    private val namer: CaptureFileNamer,
    private val logger: AppLogger,
) {
    suspend fun capture(writeJpeg: suspend (OutputStream) -> Unit): CaptureOutcome {
        val log = logger.forCapture(UUID.randomUUID().toString())
        var created: SafFolderAccess.CreatedFile? = null
        return try {
            val folder = settings.current().targetFolderUri
            if (folder == null) {
                log.w("capture refused: no target folder", ErrorCode.E_FOLDER_NOT_SET)
                return CaptureOutcome.Failed(ErrorCode.E_FOLDER_NOT_SET)
            }
            // Not cancellable: if the screen goes away while the file is being created, the result
            // must still come back here so that the file can be removed below. Assign inside the
            // block: withContext discards its return value when the caller was cancelled meanwhile.
            withContext(NonCancellable + Dispatchers.IO) {
                created = createFile(Uri.parse(folder))
            }
            coroutineContext.ensureActive()
            val file = checkNotNull(created)
            // Opened inside the try and assigned inside the block, for the same reason as `created`:
            // a stream opened just as the capture is cancelled must still be closed below.
            var out: OutputStream? = null
            try {
                withContext(NonCancellable + Dispatchers.IO) { out = saf.openOutputStream(file.uri) }
                coroutineContext.ensureActive()
                writeJpeg(checkNotNull(out))
            } finally {
                // Off the main thread: a cloud-backed provider may wait for a sync on close.
                out?.let { stream -> withContext(NonCancellable + Dispatchers.IO) { stream.close() } }
            }
            log.i("saved ${file.displayName}")
            CaptureOutcome.Saved(file.displayName)
        } catch (e: CancellationException) {
            created?.let { removeEmpty(it, log) }
            throw e
        } catch (e: AppException) {
            log.w("capture failed: ${e.message}", e.errorCode)
            created?.let { removeEmpty(it, log) }
            CaptureOutcome.Failed(e.errorCode)
        } catch (e: Exception) {
            log.e("capture failed", ErrorCode.E_CAPTURE_FAILED, e)
            created?.let { removeEmpty(it, log) }
            CaptureOutcome.Failed(ErrorCode.E_CAPTURE_FAILED)
        }
    }

    private fun createFile(tree: Uri): SafFolderAccess.CreatedFile {
        if (!saf.hasPersistedWritePermission(tree)) {
            throw AppException(ErrorCode.FOLDER_PERMISSION_LOST, "folder write permission lost")
        }
        return saf.createUniqueFile(tree, namer.baseName(), CaptureFileNamer.EXTENSION, CaptureFileNamer.MIME_TYPE)
    }

    /** The only deletion the app makes: the file it has just created for a capture that failed (detailed-design 3-4). */
    private suspend fun removeEmpty(
        file: SafFolderAccess.CreatedFile,
        log: AppLogger,
    ) {
        // Log inside the block: when the caller was cancelled, withContext throws on return and
        // anything after it would never run.
        withContext(NonCancellable + Dispatchers.IO) {
            if (!saf.delete(file.uri)) {
                log.w("could not remove ${file.displayName} of a failed capture", ErrorCode.E_CAPTURE_FAILED)
            }
        }
    }
}
