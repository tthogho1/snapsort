package com.snapsort.camera

import com.snapsort.testutil.TestClock
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** docs/tests/unit/capture-file-namer.md (UT-CFN-001..008). Pure JVM: no Robolectric. */
class CaptureFileNamerTest {
    private val tokyo = ZoneId.of("Asia/Tokyo")
    private val utc = ZoneId.of("UTC")
    private val la = ZoneId.of("America/Los_Angeles")

    private fun at(
        zone: ZoneId,
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int,
        nanos: Int = 0,
    ): Long = ZonedDateTime.of(year, month, day, hour, minute, second, nanos, zone).toInstant().toEpochMilli()

    private fun nameAt(
        millis: Long,
        zone: ZoneId,
    ): String = CaptureFileNamer(TestClock(millis, zone)).baseName()

    @Test
    fun `UT-CFN-001 SNAP_ に年月日_時分秒を付ける`() {
        assertEquals("SNAP_20261207_140509", nameAt(at(tokyo, 2026, 12, 7, 14, 5, 9), tokyo), "UT-CFN-001")
    }

    @Test
    fun `UT-CFN-002 月・日・時・分・秒は 2 桁にゼロ埋めする`() {
        val cases =
            listOf(
                at(tokyo, 2026, 1, 2, 3, 4, 5) to "SNAP_20260102_030405",
                at(tokyo, 2026, 9, 9, 9, 9, 9) to "SNAP_20260909_090909",
                at(tokyo, 2026, 12, 7, 13, 0, 0) to "SNAP_20261207_130000",
            )
        for ((millis, expected) in cases) {
            assertEquals(expected, nameAt(millis, tokyo), "UT-CFN-002 $expected")
        }
    }

    @Test
    fun `UT-CFN-003 日付・年の境目`() {
        val cases =
            listOf(
                at(tokyo, 2026, 12, 7, 0, 0, 0) to "SNAP_20261207_000000",
                at(tokyo, 2026, 12, 7, 23, 59, 59) to "SNAP_20261207_235959",
                at(tokyo, 2026, 12, 31, 23, 59, 59) to "SNAP_20261231_235959",
                at(tokyo, 2027, 1, 1, 0, 0, 0) to "SNAP_20270101_000000",
                at(tokyo, 2028, 2, 29, 12, 0, 0) to "SNAP_20280229_120000",
            )
        for ((millis, expected) in cases) {
            assertEquals(expected, nameAt(millis, tokyo), "UT-CFN-003 $expected")
        }
    }

    @Test
    fun `UT-CFN-004 同じ瞬間でも端末のタイムゾーンで日付と時刻が変わる`() {
        val instant = at(utc, 2026, 12, 7, 15, 30, 0)
        assertEquals("SNAP_20261208_003000", nameAt(instant, tokyo), "UT-CFN-004 Asia/Tokyo")
        assertEquals("SNAP_20261207_153000", nameAt(instant, utc), "UT-CFN-004 UTC")
        assertEquals("SNAP_20261207_073000", nameAt(instant, la), "UT-CFN-004 America/Los_Angeles")
    }

    @Test
    fun `UT-CFN-005 夏時間のある地域でも現地の時刻になる`() {
        val instant = at(utc, 2026, 7, 1, 12, 0, 0)
        assertEquals("SNAP_20260701_050000", nameAt(instant, la), "UT-CFN-005")
    }

    @Test
    fun `UT-CFN-006 ミリ秒は切り捨て（繰り上げない）`() {
        for (nanos in listOf(0, 1_000_000, 999_000_000)) {
            val millis = at(tokyo, 2026, 12, 7, 14, 5, 9, nanos)
            assertEquals("SNAP_20261207_140509", nameAt(millis, tokyo), "UT-CFN-006 nanos=$nanos")
        }
    }

    @Test
    fun `UT-CFN-007 呼び出しのたびに現在の時刻とタイムゾーンを読む`() {
        val clock = TestClock(at(tokyo, 2026, 12, 7, 14, 5, 9), tokyo)
        val namer = CaptureFileNamer(clock)

        val first = namer.baseName()
        val second = namer.baseName()
        clock.now = at(tokyo, 2026, 12, 7, 14, 5, 10)
        val third = namer.baseName()
        clock.zoneId = utc
        val fourth = namer.baseName()

        assertEquals("SNAP_20261207_140509", first, "UT-CFN-007 1st")
        assertEquals(first, second, "UT-CFN-007 2nd is the same as 1st")
        assertEquals("SNAP_20261207_140510", third, "UT-CFN-007 3rd")
        assertEquals("SNAP_20261207_050510", fourth, "UT-CFN-007 4th (UTC)")
    }

    @Test
    fun `UT-CFN-008 定数が設計書の値と一致する`() {
        assertEquals("SNAP_", CaptureFileNamer.PREFIX, "UT-CFN-008 PREFIX")
        assertEquals("jpg", CaptureFileNamer.EXTENSION, "UT-CFN-008 EXTENSION")
        assertEquals("image/jpeg", CaptureFileNamer.MIME_TYPE, "UT-CFN-008 MIME_TYPE")
        val file = nameAt(at(tokyo, 2026, 12, 7, 14, 5, 9), tokyo) + "." + CaptureFileNamer.EXTENSION
        assertTrue(Regex("""^SNAP_\d{8}_\d{6}\.jpg$""").matches(file), "UT-CFN-008 $file")
    }
}
