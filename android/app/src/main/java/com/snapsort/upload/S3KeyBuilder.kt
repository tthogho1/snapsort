package com.snapsort.upload

import com.snapsort.common.Clock
import com.snapsort.common.IdGenerator
import java.time.Instant
import java.time.format.DateTimeFormatter

/**
 * Builds the S3 key `{basePrefix}/{label}/{yyyyMMdd'T'HHmmss}_{uid12}_{originalName}`
 * (basic-design 5-2 FILE-03, detailed-design 2-5). Pure Kotlin.
 *
 * The uid makes keys unique across devices, so the same photo sent twice (e.g. after the
 * records were lost) never overwrites anything (basic-design 7-1).
 */
class S3KeyBuilder(
    private val clock: Clock,
    private val ids: IdGenerator,
) {
    /**
     * @param basePrefix validated on save: no leading/trailing `/`.
     * @param capturedAtMillis EXIF capture time, or the file's last-modified time, in epoch millis.
     */
    fun build(
        basePrefix: String,
        label: String,
        capturedAtMillis: Long,
        originalName: String,
    ): String {
        val time = TIME_FORMAT.withZone(clock.zone()).format(Instant.ofEpochMilli(capturedAtMillis))
        val uid = ids.uuid().replace("-", "").take(UID_LENGTH)
        return "$basePrefix/${sanitizeLabel(label)}/${time}_${uid}_${sanitizeName(originalName)}"
    }

    companion object {
        const val UID_LENGTH = 12
        const val ORIGINAL_NAME_MAX = 100

        /** Longest suffix after the last `.` that is kept as an extension when truncating. */
        private const val EXTENSION_MAX = 10

        private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")
        private val LABEL_INVALID = Regex("[^a-z0-9_-]")
        private val NAME_INVALID = Regex("[^A-Za-z0-9._-]")

        /** Lower case, space to `_`, anything outside `[a-z0-9_-]` to `_` (`traffic light` -> `traffic_light`). */
        fun sanitizeLabel(label: String): String = label.lowercase().replace(' ', '_').replace(LABEL_INVALID, "_")

        /**
         * Anything outside `[A-Za-z0-9._-]` becomes `_`. Names over [ORIGINAL_NAME_MAX] keep their
         * extension and lose characters from the end of the base name.
         */
        fun sanitizeName(name: String): String {
            val clean = name.replace(NAME_INVALID, "_")
            if (clean.length <= ORIGINAL_NAME_MAX) return clean
            val dot = clean.lastIndexOf('.')
            val ext = if (dot > 0 && clean.length - dot <= EXTENSION_MAX) clean.substring(dot) else ""
            return clean.substring(0, ORIGINAL_NAME_MAX - ext.length) + ext
        }
    }
}
