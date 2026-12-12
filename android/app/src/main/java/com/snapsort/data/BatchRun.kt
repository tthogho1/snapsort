package com.snapsort.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import com.snapsort.common.ErrorCode
import kotlinx.coroutines.flow.Flow

/** One batch run (basic-design 6-3 `batch_run`, detailed-design 4-1). Times are UTC epoch millis. */
@Entity(
    tableName = "batch_run",
    indices = [Index(value = ["started_at"], orders = [Index.Order.DESC], name = "idx_batch_run_started_at")],
)
data class BatchRunEntity(
    @PrimaryKey @ColumnInfo(name = "run_id") val runId: String,
    @ColumnInfo(name = "state") val state: RunState,
    @ColumnInfo(name = "total", defaultValue = "0") val total: Int = 0,
    @ColumnInfo(name = "uploaded", defaultValue = "0") val uploaded: Int = 0,
    @ColumnInfo(name = "failed", defaultValue = "0") val failed: Int = 0,
    /** Photos labelled `unknown` among the uploaded ones. */
    @ColumnInfo(name = "unknown_count", defaultValue = "0") val unknownCount: Int = 0,
    @ColumnInfo(name = "error_code") val errorCode: String? = null,
    @ColumnInfo(name = "started_at") val startedAt: Long,
    @ColumnInfo(name = "finished_at") val finishedAt: Long? = null,
) {
    /** `processed` as sent to JS: uploaded + failed (detailed-design 6-1). */
    val processed: Int get() = uploaded + failed
}

@Dao
interface BatchRunDao {
    @Insert
    suspend fun insert(run: BatchRunEntity)

    /** Inserts unless the run exists (the worker may start before or after the scheduler's insert). */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(run: BatchRunEntity)

    /** Runs still marked QUEUED or RUNNING (checked against WorkManager at app start). */
    @Query("SELECT * FROM batch_run WHERE state IN ('QUEUED', 'RUNNING')")
    suspend fun findActive(): List<BatchRunEntity>

    @Query("SELECT * FROM batch_run WHERE run_id = :runId")
    suspend fun findById(runId: String): BatchRunEntity?

    @Query("SELECT * FROM batch_run ORDER BY started_at DESC LIMIT 1")
    suspend fun latest(): BatchRunEntity?

    /**
     * The latest run, re-emitted on every write to `batch_run`. Source of the JS progress
     * events: every state change (queued, counts, the final state after cancel) is a row write.
     */
    @Query("SELECT * FROM batch_run ORDER BY started_at DESC LIMIT 1")
    fun observeLatest(): Flow<BatchRunEntity?>

    /** (Re)starts a run: also clears the end of an earlier attempt that the system stopped. */
    @Query("UPDATE batch_run SET state = 'RUNNING', finished_at = NULL, error_code = NULL WHERE run_id = :runId")
    suspend fun markRunning(runId: String)

    @Query("UPDATE batch_run SET state = :state WHERE run_id = :runId")
    suspend fun updateState(
        runId: String,
        state: RunState,
    )

    @Query(
        "UPDATE batch_run SET total = :total, uploaded = :uploaded, failed = :failed, " +
            "unknown_count = :unknown WHERE run_id = :runId",
    )
    suspend fun updateCounts(
        runId: String,
        total: Int,
        uploaded: Int,
        failed: Int,
        unknown: Int,
    )

    @Query("UPDATE batch_run SET state = :state, error_code = :errorCode, finished_at = :finishedAt WHERE run_id = :runId")
    suspend fun finishRaw(
        runId: String,
        state: RunState,
        errorCode: String?,
        finishedAt: Long,
    )

    /** Records the end of a run. [state] must be a final state. */
    suspend fun finish(
        runId: String,
        state: RunState,
        errorCode: ErrorCode?,
        finishedAt: Long,
    ) {
        require(!state.isActive) { "finish() needs a final state, got $state" }
        finishRaw(runId, state, errorCode?.code, finishedAt)
    }

    /** Deletes all but the newest [keep] runs (called at app start, BATCH_RUN_KEEP = 50). Returns rows deleted. */
    @Query(
        "DELETE FROM batch_run WHERE run_id NOT IN " +
            "(SELECT run_id FROM batch_run ORDER BY started_at DESC LIMIT :keep)",
    )
    suspend fun pruneKeepingLatest(keep: Int): Int
}
