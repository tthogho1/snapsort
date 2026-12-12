package com.snapsort.batch

import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.snapsort.common.AppLogger
import com.snapsort.common.Clock
import com.snapsort.common.ErrorCode
import com.snapsort.data.BatchRunDao
import com.snapsort.data.BatchRunEntity
import com.snapsort.data.RunState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * Starts, cancels and watches the one batch (detailed-design 1-1): unique work
 * `snapsort-batch` with KEEP, so a second start returns the running run instead of a new one.
 */
class BatchScheduler(
    private val workManager: WorkManager,
    private val runs: BatchRunDao,
    private val clock: Clock,
    private val logger: AppLogger,
) {
    private val mutex = Mutex()

    /** Starts a run, or returns the active one. Returns the run ID. */
    suspend fun enqueue(): String =
        mutex.withLock {
            active()?.let { return it.id.toString() }
            val request = OneTimeWorkRequestBuilder<BatchWorker>().build()
            val runId = request.id.toString()
            // Recorded before enqueueing, so a run is visible to getBatchStatus as soon as it exists.
            runs.insert(BatchRunEntity(runId = runId, state = RunState.QUEUED, startedAt = clock.nowMillis()))
            workManager.enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, request)
            logger.forRun(runId).i("batch queued")
            runId
        }

    /**
     * Cancels the active run. A run still QUEUED never reaches the worker, so it is finalized
     * here; a RUNNING one is finalized by the worker after its current photo.
     */
    suspend fun cancel() {
        val info = active() ?: return
        workManager.cancelWorkById(info.id)
        if (info.state == WorkInfo.State.ENQUEUED || info.state == WorkInfo.State.BLOCKED) {
            val run = runs.findById(info.id.toString())
            if (run?.state == RunState.QUEUED) runs.finish(run.runId, RunState.CANCELLED, null, clock.nowMillis())
        }
    }

    /** A run is queued or running (settings cannot be saved meanwhile). */
    suspend fun isActive(): Boolean = active() != null

    /**
     * At app start: a run left QUEUED/RUNNING whose work is gone or finished (process killed, app
     * updated) would show as running forever, so it is closed here.
     */
    suspend fun reconcile() {
        for (run in runs.findActive()) {
            val info = workManager.getWorkInfoByIdFlow(UUID.fromString(run.runId)).first()
            if (info != null && !info.state.isFinished) continue
            val state = if (info?.state == WorkInfo.State.CANCELLED) RunState.CANCELLED else RunState.FAILED
            val code = if (state == RunState.FAILED) ErrorCode.E_UNEXPECTED else null
            logger.forRun(run.runId).w("closing stale run (work ${info?.state ?: "missing"})", code)
            runs.finish(run.runId, state, code, clock.nowMillis())
        }
    }

    private suspend fun active(): WorkInfo? =
        workManager.getWorkInfosForUniqueWorkFlow(UNIQUE_WORK_NAME).first().firstOrNull { !it.state.isFinished }

    companion object {
        /** UNIQUE_WORK_NAME (detailed-design 5-1-1). */
        const val UNIQUE_WORK_NAME = "snapsort-batch"
    }
}
