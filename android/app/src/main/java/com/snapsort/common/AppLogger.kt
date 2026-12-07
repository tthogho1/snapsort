package com.snapsort.common

import android.util.Log
import com.snapsort.BuildConfig
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/**
 * Logcat logger (detailed-design 3-3). Every line carries the tag `SnapSort`, a local ISO 8601
 * timestamp and, when known, `[run=… rec=…]` (or `[cap=…]` for captures).
 *
 * Never pass credentials, signed requests, image data or a full identity pool ID: use [maskPoolId].
 */
class AppLogger(
    private val runId: String? = null,
    private val recordId: Long? = null,
    private val captureId: String? = null,
    private val clock: Clock = Clock.SYSTEM,
    private val sink: Sink = AndroidSink,
    private val debugEnabled: Boolean = BuildConfig.DEBUG,
) {
    enum class Level { DEBUG, INFO, WARN, ERROR }

    /** Where formatted lines go. Replaced in JVM tests, where android.util.Log is unavailable. */
    fun interface Sink {
        fun write(
            level: Level,
            tag: String,
            message: String,
            error: Throwable?,
        )
    }

    fun forRun(runId: String) = copy(runId = runId)

    fun forRecord(recordId: Long) = copy(recordId = recordId)

    fun forCapture(captureId: String) = copy(captureId = captureId)

    fun d(message: String) {
        if (debugEnabled) emit(Level.DEBUG, message, null, null)
    }

    fun i(message: String) = emit(Level.INFO, message, null, null)

    fun w(
        message: String,
        code: ErrorCode? = null,
        error: Throwable? = null,
    ) = emit(Level.WARN, message, code, error)

    fun e(
        message: String,
        code: ErrorCode? = null,
        error: Throwable? = null,
    ) = emit(Level.ERROR, message, code, error)

    /** Formats one line without the level (Logcat shows the level itself). Visible for tests. */
    internal fun format(
        message: String,
        code: ErrorCode?,
    ): String {
        val time =
            OffsetDateTime
                .ofInstant(Instant.ofEpochMilli(clock.nowMillis()), clock.zone())
                // Always with seconds (toString() drops ":00"), matching the JS bridge format.
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        val ids =
            listOfNotNull(
                runId?.let { "run=${it.take(RUN_ID_SHOWN)}" },
                recordId?.let { "rec=$it" },
                captureId?.let { "cap=${it.take(RUN_ID_SHOWN)}" },
            )
        val idPart = if (ids.isEmpty()) "" else " [${ids.joinToString(" ")}]"
        val codePart = code?.let { " code=${it.code}" } ?: ""
        return "$time$idPart $message$codePart"
    }

    private fun emit(
        level: Level,
        message: String,
        code: ErrorCode?,
        error: Throwable?,
    ) = sink.write(level, TAG, format(message, code), error)

    private fun copy(
        runId: String? = this.runId,
        recordId: Long? = this.recordId,
        captureId: String? = this.captureId,
    ) = AppLogger(runId, recordId, captureId, clock, sink, debugEnabled)

    private object AndroidSink : Sink {
        override fun write(
            level: Level,
            tag: String,
            message: String,
            error: Throwable?,
        ) {
            when (level) {
                Level.DEBUG -> Log.d(tag, message, error)
                Level.INFO -> Log.i(tag, message, error)
                Level.WARN -> Log.w(tag, message, error)
                Level.ERROR -> Log.e(tag, message, error)
            }
        }
    }

    companion object {
        const val TAG = "SnapSort"
        private const val RUN_ID_SHOWN = 8
        private const val POOL_ID_SHOWN = 4

        /** Identity pool IDs are logged by their last 4 characters only (detailed-design 3-3). */
        fun maskPoolId(poolId: String?): String = if (poolId.isNullOrEmpty()) "-" else "…" + poolId.takeLast(POOL_ID_SHOWN)
    }
}
