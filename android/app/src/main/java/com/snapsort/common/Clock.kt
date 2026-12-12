package com.snapsort.common

import java.time.ZoneId

/** Time source, replaceable in tests (detailed-design 2-1). Stored times are UTC epoch millis (4-1). */
interface Clock {
    fun nowMillis(): Long

    /** Device time zone, used for S3 key timestamps and ISO 8601 strings sent to JS. */
    fun zone(): ZoneId

    companion object {
        val SYSTEM: Clock =
            object : Clock {
                override fun nowMillis(): Long = System.currentTimeMillis()

                override fun zone(): ZoneId = ZoneId.systemDefault()
            }
    }
}
