package com.snapsort.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import com.snapsort.common.ErrorCode

/**
 * Processing record of one photo (basic-design 6-3 `photo_record`, detailed-design 4-1).
 * Identified by `(folder_uri, document_id)`. Never deleted unless UPLOADED (detailed-design 3-4).
 */
@Entity(
    tableName = "photo_record",
    foreignKeys = [
        ForeignKey(
            entity = BatchRunEntity::class,
            parentColumns = ["run_id"],
            childColumns = ["last_run_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["folder_uri", "document_id"], unique = true, name = "idx_photo_record_doc"),
        Index(value = ["folder_uri", "status"], name = "idx_photo_record_status"),
        Index(value = ["last_run_id"], name = "idx_photo_record_run"),
    ],
)
data class PhotoRecordEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "id") val id: Long = 0,
    @ColumnInfo(name = "folder_uri") val folderUri: String,
    @ColumnInfo(name = "document_id") val documentId: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    @ColumnInfo(name = "mime_type") val mimeType: String,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long,
    @ColumnInfo(name = "last_modified") val lastModified: Long,
    @ColumnInfo(name = "status") val status: PhotoStatus,
    @ColumnInfo(name = "label") val label: String? = null,
    /** Adopted score; for `unknown`, the top score of all detections (what the S3 metadata carries). */
    @ColumnInfo(name = "confidence") val confidence: Float? = null,
    /** EXIF capture time (or last-modified) used in the key and metadata, kept so a resend sends the same values. */
    @ColumnInfo(name = "captured_at") val capturedAt: Long? = null,
    @ColumnInfo(name = "model_name") val modelName: String? = null,
    /** Fixed after the first classification: a resend reuses the same key. */
    @ColumnInfo(name = "s3_key") val s3Key: String? = null,
    @ColumnInfo(name = "error_code") val errorCode: String? = null,
    /** At most [ERROR_MESSAGE_MAX] characters, never containing credentials. */
    @ColumnInfo(name = "error_message") val errorMessage: String? = null,
    @ColumnInfo(name = "attempt_count", defaultValue = "0") val attemptCount: Int = 0,
    @ColumnInfo(name = "last_run_id") val lastRunId: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
) {
    /** True when a previous run classified this photo and only the upload failed (detailed-design 1-3). */
    val isClassified: Boolean get() = label != null && s3Key != null

    companion object {
        const val ERROR_MESSAGE_MAX = 500
    }
}

/** File metadata captured by the folder scan, used to create or refresh a record. */
data class PhotoMeta(
    val folderUri: String,
    val documentId: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val lastModified: Long,
)

@Dao
abstract class PhotoRecordDao {
    /** Document IDs already sent from [folderUri]: excluded from the next run. */
    @Query("SELECT document_id FROM photo_record WHERE folder_uri = :folderUri AND status = 'UPLOADED'")
    abstract suspend fun findUploadedDocIds(folderUri: String): List<String>

    @Query("SELECT * FROM photo_record WHERE folder_uri = :folderUri AND document_id = :documentId")
    abstract suspend fun findByDoc(
        folderUri: String,
        documentId: String,
    ): PhotoRecordEntity?

    @Query("SELECT * FROM photo_record WHERE id = :id")
    abstract suspend fun findById(id: Long): PhotoRecordEntity?

    @Insert
    protected abstract suspend fun insert(record: PhotoRecordEntity): Long

    @Query(
        "UPDATE photo_record SET last_run_id = :runId, updated_at = :now, " +
            "status = CASE WHEN status = 'FAILED' THEN 'PENDING' ELSE status END WHERE id = :id",
    )
    protected abstract suspend fun touchForRun(
        id: Long,
        runId: String,
        now: Long,
    )

    /**
     * Returns the record for [meta], creating it as PENDING if absent. An existing record gets
     * [runId] and [now]; a FAILED one goes back to PENDING. Its classification and key are kept,
     * so a resend skips inference (detailed-design 4-1, 1-3).
     */
    @Transaction
    open suspend fun upsertPending(
        meta: PhotoMeta,
        runId: String,
        now: Long,
    ): PhotoRecordEntity {
        val existing = findByDoc(meta.folderUri, meta.documentId)
        if (existing == null) {
            val id =
                insert(
                    PhotoRecordEntity(
                        folderUri = meta.folderUri,
                        documentId = meta.documentId,
                        displayName = meta.displayName,
                        mimeType = meta.mimeType,
                        sizeBytes = meta.sizeBytes,
                        lastModified = meta.lastModified,
                        status = PhotoStatus.PENDING,
                        lastRunId = runId,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
            return checkNotNull(findById(id))
        }
        touchForRun(existing.id, runId, now)
        return checkNotNull(findById(existing.id))
    }

    @Query(
        "UPDATE photo_record SET label = :label, confidence = :confidence, captured_at = :capturedAt, " +
            "model_name = :modelName, s3_key = :s3Key, updated_at = :now WHERE id = :id",
    )
    abstract suspend fun saveClassification(
        id: Long,
        label: String,
        confidence: Float,
        capturedAt: Long,
        modelName: String,
        s3Key: String,
        now: Long,
    )

    /** Marks a photo as sent and clears the last error. */
    @Query(
        "UPDATE photo_record SET status = 'UPLOADED', error_code = NULL, error_message = NULL, " +
            "attempt_count = attempt_count + :attempts, updated_at = :now WHERE id = :id",
    )
    abstract suspend fun markUploaded(
        id: Long,
        attempts: Int,
        now: Long,
    )

    @Query(
        "UPDATE photo_record SET status = 'FAILED', error_code = :code, error_message = :message, " +
            "attempt_count = attempt_count + :attempts, updated_at = :now WHERE id = :id",
    )
    protected abstract suspend fun markFailedRaw(
        id: Long,
        code: String,
        message: String?,
        attempts: Int,
        now: Long,
    )

    /** Marks a photo as failed. [attempts] is the number of upload attempts made (0 if it failed before uploading). */
    open suspend fun markFailed(
        id: Long,
        code: ErrorCode,
        message: String?,
        attempts: Int,
        now: Long,
    ) = markFailedRaw(id, code.code, message?.take(PhotoRecordEntity.ERROR_MESSAGE_MAX), attempts, now)
}
