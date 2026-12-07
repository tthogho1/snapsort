package com.snapsort.batch

import androidx.work.Data
import androidx.work.workDataOf
import com.snapsort.data.BatchRunEntity
import com.snapsort.data.RunState

/**
 * State of one batch run as shown to the user (basic-design 3-3 `BatchStatus`). Times are epoch
 * millis here; the bridge converts them to ISO 8601 for JS.
 */
data class BatchStatus(
    val runId: String,
    val state: RunState,
    val total: Int,
    val uploaded: Int,
    val failed: Int,
    /** Among [uploaded]. */
    val unknown: Int,
    val startedAt: Long,
    val finishedAt: Long?,
    val errorCode: String?,
) {
    /** uploaded + failed (detailed-design 6-1). */
    val processed: Int get() = uploaded + failed
}

/** Converts [BatchStatus] to and from the run record and WorkManager progress data. */
object BatchStatusMapper {
    private const val KEY_STATE = "state"
    private const val KEY_TOTAL = "total"
    private const val KEY_UPLOADED = "uploaded"
    private const val KEY_FAILED = "failed"
    private const val KEY_UNKNOWN = "unknown"
    private const val KEY_STARTED = "startedAt"

    fun fromEntity(e: BatchRunEntity) =
        BatchStatus(e.runId, e.state, e.total, e.uploaded, e.failed, e.unknownCount, e.startedAt, e.finishedAt, e.errorCode)

    /** Progress published by the worker after each photo. */
    fun toProgress(s: BatchStatus): Data =
        workDataOf(
            KEY_STATE to s.state.name,
            KEY_TOTAL to s.total,
            KEY_UPLOADED to s.uploaded,
            KEY_FAILED to s.failed,
            KEY_UNKNOWN to s.unknown,
            KEY_STARTED to s.startedAt,
        )

    /** Reads progress data; null when the worker has not published any yet. */
    fun fromProgress(
        runId: String,
        data: Data,
    ): BatchStatus? {
        val state = data.getString(KEY_STATE) ?: return null
        return BatchStatus(
            runId = runId,
            state = RunState.valueOf(state),
            total = data.getInt(KEY_TOTAL, 0),
            uploaded = data.getInt(KEY_UPLOADED, 0),
            failed = data.getInt(KEY_FAILED, 0),
            unknown = data.getInt(KEY_UNKNOWN, 0),
            startedAt = data.getLong(KEY_STARTED, 0L),
            finishedAt = null,
            errorCode = null,
        )
    }
}
