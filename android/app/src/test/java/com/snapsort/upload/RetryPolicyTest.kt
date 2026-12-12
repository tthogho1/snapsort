package com.snapsort.upload

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds

/** docs/tests/unit/retry-policy.md */
class RetryPolicyTest {
    private class FixedRandom(
        private val value: Double,
    ) : Random() {
        override fun nextBits(bitCount: Int) = 0

        override fun nextDouble() = value
    }

    private val base = listOf(1000L, 2000L, 4000L)

    @Test
    fun `UT-RETRY-001 最大試行回数は 4 回（初回 + 再試行 3 回）`() {
        assertEquals(4, RetryPolicy().maxAttempts, "UT-RETRY-001")
        assertEquals(4, RetryPolicy.MAX_ATTEMPTS, "UT-RETRY-001")
    }

    @Test
    fun `UT-RETRY-002 canRetry は 4 回目の失敗で false になる`() {
        val p = RetryPolicy()
        val expected = mapOf(1 to true, 2 to true, 3 to true, 4 to false, 5 to false, 100 to false)
        for ((attempt, value) in expected) {
            assertEquals(value, p.canRetry(attempt), "UT-RETRY-002 attempt=$attempt")
        }
    }

    @Test
    fun `UT-RETRY-003 待ち時間は 1 秒 2 秒 4 秒に比例する`() {
        val p = RetryPolicy(FixedRandom(0.5))
        assertEquals(1000.milliseconds, p.delayFor(1), "UT-RETRY-003")
        assertEquals(2000.milliseconds, p.delayFor(2), "UT-RETRY-003")
        assertEquals(4000.milliseconds, p.delayFor(3), "UT-RETRY-003")
    }

    @Test
    fun `UT-RETRY-004 ジッターは 0_8 から 1_2 の範囲`() {
        val low = RetryPolicy(FixedRandom(0.0))
        assertEquals(800.milliseconds, low.delayFor(1), "UT-RETRY-004 min")
        assertEquals(1600.milliseconds, low.delayFor(2), "UT-RETRY-004 min")
        assertEquals(3200.milliseconds, low.delayFor(3), "UT-RETRY-004 min")

        val high = RetryPolicy(FixedRandom(Math.nextDown(1.0)))
        val ranges = listOf(1199L..1200L, 2399L..2400L, 4799L..4800L)
        for (attempt in 1..3) {
            val d = high.delayFor(attempt)
            assertTrue(d.inWholeMilliseconds in ranges[attempt - 1], "UT-RETRY-004 max attempt=$attempt d=$d")
            assertTrue(d < (base[attempt - 1] * 1.2 + 1e-6).milliseconds, "UT-RETRY-004 upper attempt=$attempt")
        }
    }

    @Test
    fun `UT-RETRY-005 実際の乱数でも常に範囲内に収まる`() {
        val p = RetryPolicy()
        for (attempt in 1..3) {
            val b = base[attempt - 1]
            val values = (1..1000).map { p.delayFor(attempt) }
            for (d in values) {
                assertTrue(d >= (b * 0.8).milliseconds, "UT-RETRY-005 attempt=$attempt lower d=$d")
                assertTrue(d <= (b * 1.2).milliseconds, "UT-RETRY-005 attempt=$attempt upper d=$d")
            }
            assertTrue(values.toSet().size > 1, "UT-RETRY-005 jitter works attempt=$attempt")
        }
    }

    @Test
    fun `UT-RETRY-006 シード固定の乱数なら同じ列を返す`() {
        val a = RetryPolicy(Random(42))
        val b = RetryPolicy(Random(42))
        assertEquals((1..3).map(a::delayFor), (1..3).map(b::delayFor), "UT-RETRY-006")
    }

    @Test
    fun `UT-RETRY-007 再試行が続かない試行番号を渡すと例外`() {
        val p = RetryPolicy(FixedRandom(0.5))
        for (attempt in listOf(0, -1, 4, 5)) {
            val e = assertThrows<IllegalArgumentException>("UT-RETRY-007 attempt=$attempt") { p.delayFor(attempt) }
            assertTrue(e.message!!.contains(attempt.toString()), "UT-RETRY-007 message has $attempt: ${e.message}")
        }
        for (attempt in 4..10) {
            assertFalse(p.canRetry(attempt), "UT-RETRY-007 canRetry($attempt)")
            assertThrows<IllegalArgumentException> { p.delayFor(attempt) }
        }
        for (attempt in 1..3) {
            assertTrue(p.canRetry(attempt), "UT-RETRY-007 canRetry($attempt)")
            p.delayFor(attempt) // does not throw
        }
    }

    @Test
    fun `UT-RETRY-008 待ち時間の合計は最大でも約 8_4 秒`() {
        val p = RetryPolicy(FixedRandom(Math.nextDown(1.0)))
        val total = p.delayFor(1) + p.delayFor(2) + p.delayFor(3)
        assertTrue(total <= 8400.milliseconds, "UT-RETRY-008 total=$total")
        assertTrue(total >= 8300.milliseconds, "UT-RETRY-008 total=$total")
    }
}
