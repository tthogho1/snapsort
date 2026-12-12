package com.snapsort.camera

import com.snapsort.common.Clock
import java.time.Instant
import java.time.format.DateTimeFormatter

/** Base name of a captured photo: `SNAP_yyyyMMdd_HHmmss` in the device's time zone (detailed-design 5-1). */
class CaptureFileNamer(
    private val clock: Clock,
) {
    fun baseName(): String = PREFIX + FORMAT.withZone(clock.zone()).format(Instant.ofEpochMilli(clock.nowMillis()))

    companion object {
        const val PREFIX = "SNAP_"
        const val EXTENSION = "jpg"
        const val MIME_TYPE = "image/jpeg"
        private val FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
    }
}
