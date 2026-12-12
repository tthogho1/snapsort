package com.snapsort.pipeline

import com.snapsort.common.AppException
import com.snapsort.common.AppLogger
import com.snapsort.common.Clock
import com.snapsort.common.ErrorCode
import com.snapsort.data.PhotoMeta
import com.snapsort.data.PhotoRecordDao
import com.snapsort.data.PhotoRecordEntity
import com.snapsort.inference.LabelDecider
import com.snapsort.inference.PhotoClassifier
import com.snapsort.upload.ObjectMetadata
import com.snapsort.upload.S3KeyBuilder
import com.snapsort.upload.S3Uploader
import com.snapsort.upload.StreamOpener
import com.snapsort.upload.UploadRequest
import com.snapsort.upload.UploadResult
import com.snapsort.upload.UploadTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream

/** Result of processing one photo (detailed-design 2-1 `Outcome`). */
sealed interface Outcome {
    data class Uploaded(
        val isUnknown: Boolean,
    ) : Outcome

    data class Failed(
        val code: ErrorCode,
    ) : Outcome
}

/** What stays the same for every photo of one run. */
data class RunContext(
    val runId: String,
    val folderUri: String,
    val region: String,
    val bucket: String,
    val basePrefix: String,
    val threshold: Float,
    val classifier: PhotoClassifier,
)

/** How [PhotoProcessor] reads a photo; the real one is [ImageLoader] + [SafFolderAccess]. */
interface PhotoSource {
    fun decode(file: ScannedFile): LoadedImage

    fun open(file: ScannedFile): InputStream
}

/**
 * Processes one photo: record → classify → key → upload → record (detailed-design 1-3).
 *
 * - A photo classified in an earlier run whose upload failed reuses its label, key and capture
 *   time, skipping inference.
 * - Every failure is recorded on the photo and returned as [Outcome.Failed]; it never stops the run.
 * - Sends the original file's bytes, never the decoded bitmap (detailed-design 3-4).
 */
class PhotoProcessor(
    private val dao: PhotoRecordDao,
    private val source: PhotoSource,
    private val keys: S3KeyBuilder,
    private val uploader: S3Uploader,
    private val clock: Clock,
    private val logger: AppLogger,
    private val appVersion: String,
) {
    suspend fun process(
        file: ScannedFile,
        ctx: RunContext,
    ): Outcome {
        val record = dao.upsertPending(file.toMeta(ctx.folderUri), ctx.runId, clock.nowMillis())
        val log = logger.forRun(ctx.runId).forRecord(record.id)
        return try {
            val classified = if (record.isClassified) reuse(file, ctx, record, log) else classify(file, ctx, record)
            upload(file, ctx, record, classified, log)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppException) {
            log.w("${file.displayName}: ${e.message}", e.errorCode)
            dao.markFailed(record.id, e.errorCode, e.message, attempts = 0, now = clock.nowMillis())
            Outcome.Failed(e.errorCode)
        } catch (e: Exception) {
            log.e("${file.displayName}: unexpected", ErrorCode.E_UNEXPECTED, e)
            dao.markFailed(record.id, ErrorCode.E_UNEXPECTED, "${e::class.simpleName}: ${e.message}", attempts = 0, now = clock.nowMillis())
            Outcome.Failed(ErrorCode.E_UNEXPECTED)
        }
    }

    private data class Classified(
        val label: String,
        val confidence: Float,
        val capturedAt: Long,
        val modelName: String,
        val key: String,
    )

    /**
     * Re-send without re-classifying. The saved key is reused so that a retry after a lost reply
     * overwrites the same object instead of adding a duplicate. If the base folder was changed since
     * (for example, the first try failed because the folder was wrong), the key is rebuilt under the
     * current base folder and saved; otherwise the photo could never be sent.
     */
    private suspend fun reuse(
        file: ScannedFile,
        ctx: RunContext,
        record: PhotoRecordEntity,
        log: AppLogger,
    ): Classified {
        val label = checkNotNull(record.label)
        val confidence = record.confidence ?: 0f
        val capturedAt = record.capturedAt ?: record.lastModified
        val modelName = record.modelName ?: ""
        val saved = checkNotNull(record.s3Key)
        if (saved.startsWith("${ctx.basePrefix}/")) return Classified(label, confidence, capturedAt, modelName, saved)
        val key = keys.build(ctx.basePrefix, label, capturedAt, file.displayName)
        log.i("${file.displayName}: base folder changed; new key $key")
        dao.saveClassification(record.id, label, confidence, capturedAt, modelName, key, clock.nowMillis())
        return Classified(label, confidence, capturedAt, modelName, key)
    }

    private suspend fun classify(
        file: ScannedFile,
        ctx: RunContext,
        record: PhotoRecordEntity,
    ): Classified {
        val (classification, capturedAt) =
            withContext(Dispatchers.Default) {
                val image = withContext(Dispatchers.IO) { source.decode(file) }
                try {
                    ctx.classifier.classify(image.bitmap, ctx.threshold) to image.capturedAtMillis
                } finally {
                    image.bitmap.recycle()
                }
            }
        val label = classification.label
        // For `unknown`, the metadata carries the best score of all detections (basic-design FILE-03).
        val confidence = classification.confidence ?: classification.topScore
        val key = keys.build(ctx.basePrefix, label, capturedAt, file.displayName)
        dao.saveClassification(record.id, label, confidence, capturedAt, ctx.classifier.modelName, key, clock.nowMillis())
        return Classified(label, confidence, capturedAt, ctx.classifier.modelName, key)
    }

    private suspend fun upload(
        file: ScannedFile,
        ctx: RunContext,
        record: PhotoRecordEntity,
        c: Classified,
        log: AppLogger,
    ): Outcome {
        val target =
            UploadTarget(
                region = ctx.region,
                bucket = ctx.bucket,
                key = c.key,
                contentType = file.mimeType,
                metadata = ObjectMetadata.build(c.label, c.confidence, c.modelName, c.capturedAt, appVersion, clock),
            )
        val result =
            withContext(Dispatchers.IO) {
                uploader.upload(UploadRequest(target, file.sizeBytes, StreamOpener { source.open(file) }))
            }
        val now = clock.nowMillis()
        return when (result) {
            is UploadResult.Success -> {
                dao.markUploaded(record.id, result.attempts, now)
                log.i("uploaded key=${c.key}")
                Outcome.Uploaded(isUnknown = c.label == LabelDecider.UNKNOWN_LABEL)
            }

            is UploadResult.Failure -> {
                dao.markFailed(record.id, result.code, result.message, result.attempts, now)
                log.w("${file.displayName}: upload failed after ${result.attempts} attempt(s)", result.code)
                Outcome.Failed(result.code)
            }
        }
    }

    private fun ScannedFile.toMeta(folderUri: String) =
        PhotoMeta(folderUri, documentId, displayName, mimeType, sizeBytes ?: 0L, lastModified)
}
