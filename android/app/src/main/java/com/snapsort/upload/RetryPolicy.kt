package com.snapsort.upload

import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Upload retry timing (detailed-design 1-4, 5-1-1): at most [maxAttempts] attempts (first try +
 * 3 retries), waiting 1 s, 2 s, 4 s with a 0.8–1.2 jitter. Pure Kotlin.
 */
class RetryPolicy(
    private val random: Random = Random.Default,
) {
    val maxAttempts: Int = MAX_ATTEMPTS

    /** Whether another attempt may follow the failed [attempt] (1-based). */
    fun canRetry(attempt: Int): Boolean = attempt < maxAttempts

    /** Wait before the attempt that follows the failed [attempt] (1-based): 1 s, 2 s, 4 s × jitter. */
    fun delayFor(attempt: Int): Duration {
        require(attempt in 1 until maxAttempts) { "no retry follows attempt $attempt" }
        val baseMillis = BASE_MILLIS shl (attempt - 1)
        val jitter = JITTER_MIN + random.nextDouble() * (JITTER_MAX - JITTER_MIN)
        return (baseMillis * jitter).milliseconds
    }

    companion object {
        const val MAX_ATTEMPTS = 4
        private const val BASE_MILLIS = 1_000L
        const val JITTER_MIN = 0.8
        const val JITTER_MAX = 1.2
    }
}
