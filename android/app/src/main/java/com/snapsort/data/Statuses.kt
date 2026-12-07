package com.snapsort.data

import androidx.room.TypeConverter

/** Processing state of one photo (detailed-design 5-2-1). */
enum class PhotoStatus {
    /** Being processed, or interrupted mid-way: picked up again by the next run. */
    PENDING,

    /** Sent to S3: excluded from later runs. */
    UPLOADED,

    /** Failed: picked up again by the next run (F-07). */
    FAILED,
}

/** State of one batch run (detailed-design 5-2-1). */
enum class RunState {
    QUEUED,
    RUNNING,
    SUCCEEDED,
    FAILED,
    CANCELLED,
    ;

    val isActive: Boolean get() = this == QUEUED || this == RUNNING
}

/**
 * Room cannot express the CHECK constraints of detailed-design 4-1, so the enums guard the values:
 * they are stored by name and an unknown name fails loudly instead of being silently mapped.
 */
class StatusConverters {
    @TypeConverter
    fun photoStatusToText(value: PhotoStatus): String = value.name

    @TypeConverter
    fun textToPhotoStatus(value: String): PhotoStatus = PhotoStatus.valueOf(value)

    @TypeConverter
    fun runStateToText(value: RunState): String = value.name

    @TypeConverter
    fun textToRunState(value: String): RunState = RunState.valueOf(value)
}
