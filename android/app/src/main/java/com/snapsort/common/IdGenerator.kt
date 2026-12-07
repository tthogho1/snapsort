package com.snapsort.common

import java.util.UUID

/** ID source, replaceable in tests (detailed-design 2-1). */
fun interface IdGenerator {
    /** A random UUID v4 in its standard 36-character form. */
    fun uuid(): String

    companion object {
        val RANDOM: IdGenerator = IdGenerator { UUID.randomUUID().toString() }
    }
}
