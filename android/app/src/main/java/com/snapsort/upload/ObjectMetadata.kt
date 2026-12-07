package com.snapsort.upload

import com.snapsort.common.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * User-defined S3 metadata of an uploaded photo (basic-design 5-2 FILE-03). Keys are given
 * without the `x-amz-meta-` prefix, which the SDK adds. Pure Kotlin.
 */
object ObjectMetadata {
    /**
     * @param label the decided label; stored sanitized like the key folder, because S3 metadata
     *   must be ASCII and a replaced model's labels may not be.
     * @param confidence the adopted score, or for `unknown` the top score of all detections (0 if none).
     * @param modelName e.g. `yolo26n-coco@1`.
     */
    fun build(
        label: String,
        confidence: Float,
        modelName: String,
        capturedAtMillis: Long,
        appVersion: String,
        clock: Clock,
    ): Map<String, String> =
        mapOf(
            "label" to S3KeyBuilder.sanitizeLabel(label),
            "confidence" to if (confidence == 0f) "0" else String.format(Locale.ROOT, "%.4f", confidence),
            "model" to modelName,
            "captured-at" to capturedAt(capturedAtMillis, clock),
            "app-version" to appVersion,
        )

    /** ISO 8601 with the device offset, to the second: `2026-12-05T10:15:30+09:00`. */
    private fun capturedAt(
        millis: Long,
        clock: Clock,
    ): String =
        OffsetDateTime
            .ofInstant(Instant.ofEpochMilli(millis), clock.zone())
            .truncatedTo(ChronoUnit.SECONDS)
            .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
}
