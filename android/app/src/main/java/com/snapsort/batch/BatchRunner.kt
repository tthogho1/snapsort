package com.snapsort.batch

import com.snapsort.common.AppException
import com.snapsort.common.AppLogger
import com.snapsort.common.Clock
import com.snapsort.common.ErrorCode
import com.snapsort.data.BatchRunDao
import com.snapsort.data.BatchRunEntity
import com.snapsort.data.PhotoRecordDao
import com.snapsort.data.RunState
import com.snapsort.data.SettingsRepository
import com.snapsort.inference.PhotoClassifier
import com.snapsort.pipeline.Outcome
import com.snapsort.pipeline.RunContext
import com.snapsort.pipeline.ScannedFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** The target folder as the runner sees it (real one: SAF). */
interface FolderGateway {
    fun hasPermission(treeUri: String): Boolean

    /** Supported photos directly in the folder; throws [AppException] FOLDER_PERMISSION_LOST. */
    fun scan(treeUri: String): List<ScannedFile>
}

/** What the runner needs from the WorkManager worker. */
interface RunHost {
    /** Cancel was requested, or the system stopped the work: stop before the next photo. */
    val isStopped: Boolean

    /**
     * The stop came from the system (quota, constraints, the dataSync time limit), not from the
     * user: WorkManager runs the same work again later, so the run stays open.
     */
    val stoppedBySystem: Boolean get() = false

    /** Publishes progress (WorkManager progress + notification). */
    suspend fun publish(status: BatchStatus)
}

/**
 * One batch run (basic-design 4-2, detailed-design 1-2), separate from [BatchWorker] so it can
 * be tested without WorkManager.
 *
 * - Whole-run failures (settings, folder permission, model) end the run as FAILED with a code.
 * - Each photo runs to completion even if cancel is requested meanwhile; cancel is checked
 *   only between photos.
 * - The run record is always finalized, even when the coroutine is cancelled, except when the
 *   system stopped the work: the run stays RUNNING and is resumed (WorkManager reruns the same
 *   work ID). A resumed run counts this attempt from zero; photos already uploaded are skipped.
 */
class BatchRunner(
    private val runs: BatchRunDao,
    private val photos: PhotoRecordDao,
    private val settings: SettingsRepository,
    private val folders: FolderGateway,
    private val newClassifier: () -> PhotoClassifier,
    private val process: suspend (ScannedFile, RunContext) -> Outcome,
    private val clock: Clock,
    private val logger: AppLogger,
) {
    private class RunFailed(
        val code: ErrorCode,
    ) : Exception(code.code)

    suspend fun run(
        runId: String,
        host: RunHost,
    ): BatchStatus {
        val log = logger.forRun(runId)
        runs.insertIfAbsent(BatchRunEntity(runId = runId, state = RunState.QUEUED, startedAt = clock.nowMillis()))
        runs.markRunning(runId)
        var status = BatchStatusMapper.fromEntity(checkNotNull(runs.findById(runId)))
        host.publish(status)

        val (state, code) =
            try {
                status = execute(runId, status, host, log)
                val stoppedEarly = host.isStopped && status.processed < status.total
                (if (stoppedEarly) RunState.CANCELLED else RunState.SUCCEEDED) to null
            } catch (e: RunFailed) {
                val level = if (e.code == ErrorCode.SETTINGS_INCOMPLETE) log::w else log::e
                level("run failed", e.code, null)
                RunState.FAILED to e.code
            } catch (e: CancellationException) {
                if (host.stoppedBySystem) {
                    log.w("stopped by the system; the run resumes when WorkManager reruns it")
                } else {
                    withContext(NonCancellable) { finish(runId, RunState.CANCELLED, null) }
                }
                throw e
            } catch (e: Exception) {
                log.e("run failed unexpectedly", ErrorCode.E_UNEXPECTED, e)
                RunState.FAILED to ErrorCode.E_UNEXPECTED
            }
        if (state == RunState.CANCELLED && host.stoppedBySystem) {
            log.w("stopped by the system; the run resumes when WorkManager reruns it")
            return status
        }
        val final = withContext(NonCancellable) { finish(runId, state, code) }
        log.i("run ${final.state}: total=${final.total} uploaded=${final.uploaded} failed=${final.failed} unknown=${final.unknown}")
        return final
    }

    private suspend fun execute(
        runId: String,
        initial: BatchStatus,
        host: RunHost,
        log: AppLogger,
    ): BatchStatus {
        val s = settings.current()
        if (!s.isComplete) throw RunFailed(ErrorCode.SETTINGS_INCOMPLETE)
        val folder = checkNotNull(s.targetFolderUri)
        if (!folders.hasPermission(folder)) throw RunFailed(ErrorCode.FOLDER_PERMISSION_LOST)

        val classifier =
            try {
                newClassifier()
            } catch (e: AppException) {
                log.e("model cannot be loaded: ${e.message}", e.errorCode, e)
                throw RunFailed(ErrorCode.MODEL_INVALID)
            }

        return classifier.use {
            val files =
                try {
                    folders.scan(folder)
                } catch (e: AppException) {
                    throw RunFailed(e.errorCode)
                }
            val uploaded = photos.findUploadedDocIds(folder).toSet()
            val targets = files.filterNot { it.documentId in uploaded }
            log.i("scan: ${files.size} photos, ${targets.size} to process")

            // A resumed run (same ID after the system stopped it) counts this attempt from zero.
            var status = initial.copy(total = targets.size, uploaded = 0, failed = 0, unknown = 0)
            saveCounts(status)
            host.publish(status)

            val ctx =
                RunContext(
                    runId = runId,
                    folderUri = folder,
                    region = checkNotNull(s.awsRegion),
                    bucket = checkNotNull(s.bucket),
                    basePrefix = checkNotNull(s.basePrefix),
                    threshold = s.confidenceThreshold,
                    classifier = classifier,
                )
            for (file in targets) {
                if (host.isStopped) break
                val outcome = withContext(NonCancellable) { process(file, ctx) }
                status =
                    when (outcome) {
                        is Outcome.Uploaded -> {
                            status.copy(
                                uploaded = status.uploaded + 1,
                                unknown =
                                    status.unknown + if (outcome.isUnknown) 1 else 0,
                            )
                        }

                        is Outcome.Failed -> {
                            status.copy(failed = status.failed + 1)
                        }
                    }
                withContext(NonCancellable) { saveCounts(status) }
                if (!host.isStopped) host.publish(status)
            }
            status
        }
    }

    private suspend fun saveCounts(s: BatchStatus) = runs.updateCounts(s.runId, s.total, s.uploaded, s.failed, s.unknown)

    private suspend fun finish(
        runId: String,
        state: RunState,
        code: ErrorCode?,
    ): BatchStatus {
        runs.finish(runId, state, code, clock.nowMillis())
        return BatchStatusMapper.fromEntity(checkNotNull(runs.findById(runId)))
    }
}
