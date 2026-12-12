package com.snapsort.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZoneOffset

class AppLoggerTest {
    private val clock =
        object : Clock {
            // 2026-12-05T01:15:30.123Z = 10:15:30.123 in Tokyo
            override fun nowMillis() = 1_796_433_330_123L

            override fun zone(): ZoneId = ZoneOffset.ofHours(9)
        }

    private data class Line(
        val level: AppLogger.Level,
        val tag: String,
        val message: String,
        val error: Throwable?,
    )

    private val lines = mutableListOf<Line>()
    private val sink = AppLogger.Sink { level, tag, message, error -> lines += Line(level, tag, message, error) }

    private fun logger(debug: Boolean = true) = AppLogger(clock = clock, sink = sink, debugEnabled = debug)

    @Test
    fun `line has local ISO time, ids, message and code`() {
        logger().forRun("3f9a1c0b-7e21-4d00-9b00-000000000000").forRecord(42).w("retry", ErrorCode.UPLOAD_NETWORK_ERROR)

        val line = lines.single()
        assertEquals(AppLogger.Level.WARN, line.level)
        assertEquals("SnapSort", line.tag)
        assertEquals("2026-12-05T10:15:30.123+09:00 [run=3f9a1c0b rec=42] retry code=UPLOAD_NETWORK_ERROR", line.message)
    }

    @Test
    fun `line without ids has no brackets`() {
        logger().i("settings saved")
        assertEquals("2026-12-05T10:15:30.123+09:00 settings saved", lines.single().message)
    }

    @Test
    fun `capture id is shown as cap`() {
        logger().forCapture("abcdef0123456789").i("saved")
        assertTrue(lines.single().message.contains("[cap=abcdef01]"))
    }

    @Test
    fun `debug lines are dropped when debug is disabled`() {
        logger(debug = false).d("inference 120ms")
        logger(debug = true).d("inference 120ms")
        assertEquals(1, lines.size)
        assertEquals(AppLogger.Level.DEBUG, lines.single().level)
    }

    @Test
    fun `error is passed to the sink`() {
        val boom = IllegalStateException("boom")
        logger().e("unexpected", ErrorCode.E_UNEXPECTED, boom)
        assertSame(boom, lines.single().error)
        assertEquals(AppLogger.Level.ERROR, lines.single().level)
    }

    @Test
    fun `pool id is masked to its last 4 characters`() {
        assertEquals("…cdef", AppLogger.maskPoolId("ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef"))
        assertEquals("-", AppLogger.maskPoolId(null))
        assertEquals("-", AppLogger.maskPoolId(""))
    }

    // ---- spec-traceable cases (docs/tests/unit/app-logger.md) ----

    private val runId = "3f9a1c2e-7b4d-4e6a-9c1f-0123456789ab"
    private val time = "2026-12-05T10:15:30.123+09:00"

    private fun clockOf(
        zone: String,
        millis: Long = 1_796_433_330_123L,
    ) = object : Clock {
        override fun nowMillis() = millis

        override fun zone(): ZoneId = ZoneId.of(zone)
    }

    private fun tokyoLogger(debug: Boolean = false) = AppLogger(clock = clockOf("Asia/Tokyo"), sink = sink, debugEnabled = debug)

    @Test
    fun `UT-LOG-001 ID がなければ 時刻 メッセージ だけの行になる`() {
        tokyoLogger().i("hello")
        assertEquals(listOf(Line(AppLogger.Level.INFO, "SnapSort", "$time hello", null)), lines, "UT-LOG-001")
        assertTrue(!lines.single().message.contains("[") && !lines.single().message.contains("]"), "UT-LOG-001")
    }

    @Test
    fun `UT-LOG-002 実行 ID は先頭 8 文字だけを出す`() {
        val cases = listOf(runId to "3f9a1c2e", "abc" to "abc", "12345678" to "12345678", "123456789" to "12345678")
        for ((id, shown) in cases) {
            lines.clear()
            tokyoLogger().forRun(id).i("m")
            assertEquals("$time [run=$shown] m", lines.single().message, "UT-LOG-002 [$id]")
        }
    }

    @Test
    fun `UT-LOG-003 記録 ID は run の後ろに rec= で付く`() {
        tokyoLogger().forRun(runId).forRecord(42).i("uploaded key=k")
        tokyoLogger().forRecord(7).i("x")
        assertEquals("$time [run=3f9a1c2e rec=42] uploaded key=k", lines[0].message, "UT-LOG-003")
        assertEquals("$time [rec=7] x", lines[1].message, "UT-LOG-003")
    }

    @Test
    fun `UT-LOG-004 撮影 ID は cap= で先頭 8 文字だけを出す`() {
        val captureId = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
        tokyoLogger().forCapture(captureId).i("m")
        tokyoLogger()
            .forRun(runId)
            .forRecord(1)
            .forCapture(captureId)
            .i("m")
        assertEquals("$time [cap=aaaaaaaa] m", lines[0].message, "UT-LOG-004")
        assertEquals("$time [run=3f9a1c2e rec=1 cap=aaaaaaaa] m", lines[1].message, "UT-LOG-004")
    }

    @Test
    fun `UT-LOG-005 エラーコードは行末に code= で付く`() {
        val ex = IllegalStateException("x")
        val l = tokyoLogger()
        l.w("upload failed", ErrorCode.UPLOAD_FORBIDDEN)
        l.e("boom", ErrorCode.E_UNEXPECTED, ex)
        l.w("no code")
        l.e("no code")
        assertEquals(AppLogger.Level.WARN, lines[0].level, "UT-LOG-005")
        assertEquals("$time upload failed code=UPLOAD_FORBIDDEN", lines[0].message, "UT-LOG-005")
        assertEquals(AppLogger.Level.ERROR, lines[1].level, "UT-LOG-005")
        assertEquals("$time boom code=E_UNEXPECTED", lines[1].message, "UT-LOG-005")
        assertSame(ex, lines[1].error, "UT-LOG-005")
        assertTrue(!lines[2].message.contains("code="), "UT-LOG-005")
        assertTrue(!lines[3].message.contains("code="), "UT-LOG-005")
    }

    @Test
    fun `UT-LOG-006 レベルが Sink に正しく渡る`() {
        val l = tokyoLogger(debug = true)
        l.d("a")
        l.i("b")
        l.w("c")
        l.e("d")
        assertEquals(
            listOf(AppLogger.Level.DEBUG, AppLogger.Level.INFO, AppLogger.Level.WARN, AppLogger.Level.ERROR),
            lines.map { it.level },
            "UT-LOG-006",
        )
        assertTrue(lines.all { it.tag == "SnapSort" && it.tag == AppLogger.TAG }, "UT-LOG-006")
        assertEquals(null, lines[1].error, "UT-LOG-006")
    }

    @Test
    fun `UT-LOG-007 デバッグログはデバッグビルドでだけ出る`() {
        val off = tokyoLogger(debug = false)
        off.d("x")
        off.i("y")
        assertEquals(listOf(AppLogger.Level.INFO), lines.map { it.level }, "UT-LOG-007 A")
        lines.clear()
        val on = tokyoLogger(debug = true)
        on.d("x")
        on.i("y")
        assertEquals(2, lines.size, "UT-LOG-007 B")
    }

    @Test
    fun `UT-LOG-008 forRun などは新しいインスタンスを返し 元は変わらない`() {
        val base = tokyoLogger()
        val r = base.forRun(runId)
        val rr = r.forRecord(5)
        base.i("a")
        r.i("b")
        rr.i("c")
        r.i("d")
        assertEquals("$time a", lines[0].message, "UT-LOG-008 base")
        assertEquals("$time [run=3f9a1c2e] b", lines[1].message, "UT-LOG-008 r")
        assertEquals("$time [run=3f9a1c2e rec=5] c", lines[2].message, "UT-LOG-008 rr")
        assertEquals("$time [run=3f9a1c2e] d", lines[3].message, "UT-LOG-008 r unchanged")
        assertEquals(4, lines.size, "UT-LOG-008 same sink")
    }

    @Test
    fun `UT-LOG-009 時刻は Clock のタイムゾーンで書式化する`() {
        val cases =
            mapOf(
                "Asia/Tokyo" to "2026-12-05T10:15:30.123+09:00",
                "UTC" to "2026-12-05T01:15:30.123Z",
                "America/New_York" to "2026-12-04T20:15:30.123-05:00",
            )
        for ((zone, expected) in cases) {
            lines.clear()
            AppLogger(clock = clockOf(zone), sink = sink, debugEnabled = false).i("m")
            assertEquals("$expected m", lines.single().message, "UT-LOG-009 $zone")
        }
        lines.clear()
        val zeroSeconds =
            java.time.Instant
                .parse("2026-12-05T01:15:00Z")
                .toEpochMilli()
        AppLogger(clock = clockOf("Asia/Tokyo", zeroSeconds), sink = sink, debugEnabled = false).i("m")
        assertEquals("2026-12-05T10:15:00+09:00 m", lines.single().message, "UT-LOG-009 seconds are not omitted")
    }

    @Test
    fun `UT-LOG-010 maskPoolId は末尾 4 文字だけを出す`() {
        val masked = AppLogger.maskPoolId("ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef")
        assertEquals("…cdef", masked, "UT-LOG-010")
        assertTrue(!masked.contains("ap-northeast") && !masked.contains("12345678"), "UT-LOG-010")
    }

    @Test
    fun `UT-LOG-011 maskPoolId の境界`() {
        assertEquals("-", AppLogger.maskPoolId(null), "UT-LOG-011")
        assertEquals("-", AppLogger.maskPoolId(""), "UT-LOG-011")
        assertEquals("…ab", AppLogger.maskPoolId("ab"), "UT-LOG-011")
        assertEquals("…abcd", AppLogger.maskPoolId("abcd"), "UT-LOG-011")
        assertEquals("…bcde", AppLogger.maskPoolId("abcde"), "UT-LOG-011")
    }

    @Test
    fun `UT-LOG-012 メッセージは加工せず 日本語 改行 絵文字もそのまま出す`() {
        val message = "写真 📷 IMG_0001.jpg\n2 行目 %s \${x}"
        tokyoLogger().i(message)
        assertEquals("$time $message", lines.single().message, "UT-LOG-012")
        assertTrue(lines.single().message.contains("%s"), "UT-LOG-012")
    }

    @Test
    fun `UT-LOG-013 例外オブジェクトを Sink へそのまま渡す`() {
        val ex1 = RuntimeException("1")
        val ex2 = IllegalStateException("2")
        val l = tokyoLogger()
        l.w("m", null, ex1)
        l.e("m", ErrorCode.E_UNEXPECTED, ex2)
        assertSame(ex1, lines[0].error, "UT-LOG-013")
        assertSame(ex2, lines[1].error, "UT-LOG-013")
    }
}
