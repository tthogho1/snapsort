package com.snapsort.upload

import com.snapsort.common.Clock
import com.snapsort.common.IdGenerator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.ZoneId
import java.time.ZoneOffset

class S3KeyBuilderTest {
    private fun clock(zone: ZoneId) =
        object : Clock {
            override fun nowMillis() = 0L

            override fun zone() = zone
        }

    private val tokyo = clock(ZoneOffset.ofHours(9))
    private val ids = IdGenerator { "3f9a1c0b-7e21-4d00-9b00-123456789abc" }

    /** 2026-12-05T01:15:30Z = 10:15:30 in Tokyo. */
    private val captured = 1_796_433_330_000L

    @Test
    fun `key follows the design example`() {
        assertEquals(
            "snapsort/dog/20261205T101530_3f9a1c0b7e21_IMG_0012.jpg",
            S3KeyBuilder(tokyo, ids).build("snapsort", "dog", captured, "IMG_0012.jpg"),
        )
    }

    @Test
    fun `time uses the device time zone`() {
        val key = S3KeyBuilder(clock(ZoneOffset.UTC), ids).build("p", "dog", captured, "a.jpg")
        assertEquals("p/dog/20261205T011530_3f9a1c0b7e21_a.jpg", key)
    }

    @Test
    fun `nested base prefix is kept`() {
        assertTrue(S3KeyBuilder(tokyo, ids).build("team/a", "unknown", captured, "a.jpg").startsWith("team/a/unknown/"))
    }

    @Test
    fun `uid is the first 12 hex digits of a new uuid each time`() {
        var n = 0
        val seq = IdGenerator { "0000000${n++}-0000-4000-8000-000000000000" }
        val b = S3KeyBuilder(tokyo, seq)
        val k1 = b.build("p", "dog", captured, "a.jpg")
        val k2 = b.build("p", "dog", captured, "a.jpg")
        assertEquals("p/dog/20261205T101530_000000000000_a.jpg", k1)
        assertEquals("p/dog/20261205T101530_000000010000_a.jpg", k2)
    }

    @ParameterizedTest
    @CsvSource("traffic light,traffic_light", "Dog,dog", "unknown,unknown", "hot-dog,hot-dog", "犬,_", "a.b/c,a_b_c")
    fun `labels are sanitized`(
        label: String,
        expected: String,
    ) {
        assertEquals(expected, S3KeyBuilder.sanitizeLabel(label))
    }

    @ParameterizedTest
    @CsvSource("IMG 0012.JPG,IMG_0012.JPG", "写真.jpg,__.jpg", "a+b(1).png,a_b_1_.png", "my-photo_1.jpeg,my-photo_1.jpeg")
    fun `original names are sanitized`(
        name: String,
        expected: String,
    ) {
        assertEquals(expected, S3KeyBuilder.sanitizeName(name))
    }

    @Test
    fun `long names keep their extension and are cut to 100 characters`() {
        val out = S3KeyBuilder.sanitizeName("a".repeat(150) + ".jpeg")
        assertEquals(100, out.length)
        assertEquals("a".repeat(95) + ".jpeg", out)
    }

    @Test
    fun `exactly 100 characters is unchanged`() {
        val name = "b".repeat(96) + ".jpg"
        assertEquals(name, S3KeyBuilder.sanitizeName(name))
    }

    @Test
    fun `long name without a usable extension is cut plainly`() {
        assertEquals("c".repeat(100), S3KeyBuilder.sanitizeName("c".repeat(130)))
        val oddExt = "x." + "e".repeat(120)
        assertEquals(oddExt.take(100), S3KeyBuilder.sanitizeName(oddExt))
    }

    // ---- spec-traceable cases (docs/tests/unit/s3-key-builder.md) ----

    private val specIds = IdGenerator { "3f9a1c2e-7b4d-4e6a-9c1f-0123456789ab" }
    private val specCaptured =
        java.time.OffsetDateTime
            .parse("2026-12-05T10:15:30+09:00")
            .toInstant()
            .toEpochMilli()
    private val specTokyo = clock(ZoneId.of("Asia/Tokyo"))

    @Test
    fun `UT-KEY-001 標準のキーを組み立てる`() {
        assertEquals(
            "snapsort/dog/20261205T101530_3f9a1c2e7b4d_IMG_0001.jpg",
            S3KeyBuilder(specTokyo, specIds).build("snapsort", "dog", specCaptured, "IMG_0001.jpg"),
            "UT-KEY-001",
        )
    }

    @Test
    fun `UT-KEY-002 uid は UUID からハイフンを除いた先頭 12 文字`() {
        val cases =
            mapOf(
                "00000000-0000-4000-8000-000000000000" to "000000000000",
                "abcdef01-2345-4678-89ab-cdef01234567" to "abcdef012345",
                "0123456789abcdef0123456789abcdef" to "0123456789ab",
            )
        for ((uuid, uid) in cases) {
            val key = S3KeyBuilder(specTokyo, IdGenerator { uuid }).build("p", "dog", specCaptured, "a.jpg")
            assertEquals("p/dog/20261205T101530_${uid}_a.jpg", key, "UT-KEY-002 $uuid")
            assertEquals(12, uid.length, "UT-KEY-002")
        }
        assertEquals(12, S3KeyBuilder.UID_LENGTH, "UT-KEY-002")
    }

    @Test
    fun `UT-KEY-003 日時は端末のタイムゾーンで書式化する`() {
        val at =
            java.time.Instant
                .parse("2026-12-31T16:30:45Z")
                .toEpochMilli()
        val expected =
            mapOf(
                "Asia/Tokyo" to "20270101T013045",
                "UTC" to "20261231T163045",
                "America/New_York" to "20261231T113045",
            )
        for ((zone, time) in expected) {
            val key = S3KeyBuilder(clock(ZoneId.of(zone)), specIds).build("p", "dog", at, "a.jpg")
            assertEquals("p/dog/${time}_3f9a1c2e7b4d_a.jpg", key, "UT-KEY-003 $zone")
        }
    }

    @Test
    fun `UT-KEY-004 エポック 0 と秒未満の端数`() {
        val b = S3KeyBuilder(clock(ZoneOffset.UTC), specIds)
        assertEquals("p/dog/19700101T000000_3f9a1c2e7b4d_a.jpg", b.build("p", "dog", 0L, "a.jpg"), "UT-KEY-004 0")
        assertEquals("p/dog/19700101T000001_3f9a1c2e7b4d_a.jpg", b.build("p", "dog", 1_999L, "a.jpg"), "UT-KEY-004 1999")
    }

    @Test
    fun `UT-KEY-005 ラベルの置き換え`() {
        val cases =
            listOf(
                "Dog" to "dog",
                "traffic light" to "traffic_light",
                "Traffic  Light" to "traffic__light",
                "hot-dog" to "hot-dog",
                "tv/monitor" to "tv_monitor",
                "unknown" to "unknown",
                "犬" to "_",
                "a.b" to "a_b",
                "😀" to "_",
                ".." to "__",
                "A_B-9" to "a_b-9",
            )
        for ((input, expected) in cases) {
            val out = S3KeyBuilder.sanitizeLabel(input)
            assertEquals(expected, out, "UT-KEY-005 [$input]")
            assertTrue(Regex("^[a-z0-9_-]*$").matches(out), "UT-KEY-005 charset [$input]")
            val viaBuild = S3KeyBuilder(specTokyo, specIds).build("p", input, specCaptured, "a.jpg").split('/')[1]
            assertEquals(expected, viaBuild, "UT-KEY-005 build [$input]")
        }
    }

    @Test
    fun `UT-KEY-006 ファイル名の置き換え`() {
        val cases =
            listOf(
                "IMG 001(1).jpg" to "IMG_001_1_.jpg",
                "写真.JPG" to "__.JPG",
                "a b+c=d.png" to "a_b_c_d.png",
                "IMG_0001.jpg" to "IMG_0001.jpg",
                "my-photo.v2.jpeg" to "my-photo.v2.jpeg",
                "a/b.jpg" to "a_b.jpg",
                "a\\b.jpg" to "a_b.jpg",
            )
        for ((input, expected) in cases) {
            assertEquals(expected, S3KeyBuilder.sanitizeName(input), "UT-KEY-006 [$input]")
        }
    }

    @Test
    fun `UT-KEY-007 ファイル名のパス区切りで階層を抜けられない`() {
        for (name in listOf("../../etc/passwd.jpg", "/abs/path.jpg", "..\\x.jpg")) {
            val key = S3KeyBuilder(specTokyo, specIds).build("snapsort", "../x", specCaptured, name)
            assertEquals(2, key.count { it == '/' }, "UT-KEY-007 slashes [$name] $key")
            val parts = key.split('/')
            assertEquals(3, parts.size, "UT-KEY-007 [$name]")
            assertTrue('/' !in parts[1], "UT-KEY-007 label [$name]")
            assertTrue('/' !in parts[2], "UT-KEY-007 name [$name]")
        }
    }

    @Test
    fun `UT-KEY-008 ファイル名の長さの境界 100 文字`() {
        val hundred = "a".repeat(96) + ".jpg"
        assertEquals(hundred, S3KeyBuilder.sanitizeName(hundred), "UT-KEY-008 100")
        assertEquals(100, S3KeyBuilder.sanitizeName(hundred).length, "UT-KEY-008 100")
        for (n in listOf(97, 300)) {
            val out = S3KeyBuilder.sanitizeName("a".repeat(n) + ".jpg")
            assertEquals(100, out.length, "UT-KEY-008 length n=$n")
            assertEquals("a".repeat(96) + ".jpg", out, "UT-KEY-008 n=$n")
        }
    }

    @Test
    fun `UT-KEY-009 拡張子が長い ない 先頭のドットだけのときの切り詰め`() {
        val noExt = "a".repeat(150)
        assertEquals("a".repeat(100), S3KeyBuilder.sanitizeName(noExt), "UT-KEY-009 no ext")

        val ext10 = S3KeyBuilder.sanitizeName("a".repeat(150) + ".abcdefghi")
        assertTrue(ext10.endsWith(".abcdefghi"), "UT-KEY-009 10-char ext")
        assertEquals(100, ext10.length, "UT-KEY-009 10-char ext")

        val long = "a".repeat(150) + ".abcdefghij"
        assertEquals(long.take(100), S3KeyBuilder.sanitizeName(long), "UT-KEY-009 11-char ext")

        val leading = "." + "a".repeat(150)
        assertEquals(leading.take(100), S3KeyBuilder.sanitizeName(leading), "UT-KEY-009 leading dot")

        val trailing = S3KeyBuilder.sanitizeName("a".repeat(150) + ".")
        assertTrue(trailing.endsWith("."), "UT-KEY-009 trailing dot")
        assertEquals(100, trailing.length, "UT-KEY-009 trailing dot")
    }

    @Test
    fun `UT-KEY-010 日本語など置き換えで文字数が変わらないことを前提に切り詰める`() {
        val out = S3KeyBuilder.sanitizeName("写".repeat(120) + ".jpg")
        assertEquals("_".repeat(96) + ".jpg", out, "UT-KEY-010")
        assertEquals(100, out.length, "UT-KEY-010")
    }

    @Test
    fun `UT-KEY-011 ファイル名が空でもキーを組み立てられる`() {
        val key = S3KeyBuilder(specTokyo, specIds).build("snapsort", "", specCaptured, "")
        assertEquals("snapsort//20261205T101530_3f9a1c2e7b4d_", key, "UT-KEY-011")
    }

    @Test
    fun `UT-KEY-012 basePrefix はそのまま使う`() {
        val key = S3KeyBuilder(specTokyo, specIds).build("photos/2026", "dog", specCaptured, "a.jpg")
        assertTrue(key.startsWith("photos/2026/dog/"), "UT-KEY-012 $key")
    }

    @Test
    fun `UT-KEY-013 同じ入力でも uid が違えばキーが違う`() {
        var calls = 0
        val seq = IdGenerator { "0000000${calls++}-0000-4000-8000-000000000000" }
        val b = S3KeyBuilder(specTokyo, seq)
        val k1 = b.build("p", "dog", specCaptured, "a.jpg")
        assertEquals(1, calls, "UT-KEY-013 one uuid per build")
        val k2 = b.build("p", "dog", specCaptured, "a.jpg")
        assertEquals(2, calls, "UT-KEY-013 one uuid per build")
        assertTrue(k1 != k2, "UT-KEY-013")
        assertEquals(k1.replace("000000000000", "X"), k2.replace("000000010000", "X"), "UT-KEY-013 only uid differs")
    }

    @Test
    fun `UT-KEY-014 ラベルとファイル名の置き換え規則は build と共通`() {
        val label = "Traffic Light"
        val name = "旅行 1.JPG"
        val parts = S3KeyBuilder(specTokyo, specIds).build("p", label, specCaptured, name).split('/')
        assertEquals(S3KeyBuilder.sanitizeLabel(label), parts[1], "UT-KEY-014 label")
        assertTrue(parts[2].endsWith("_" + S3KeyBuilder.sanitizeName(name)), "UT-KEY-014 name ${parts[2]}")
        for (x in listOf(label, "犬 x", "a..b")) {
            val once = S3KeyBuilder.sanitizeLabel(x)
            assertEquals(once, S3KeyBuilder.sanitizeLabel(once), "UT-KEY-014 label idempotent [$x]")
        }
        for (x in listOf(name, "a/b c.jpg", "a".repeat(150) + ".jpg")) {
            val once = S3KeyBuilder.sanitizeName(x)
            assertEquals(once, S3KeyBuilder.sanitizeName(once), "UT-KEY-014 name idempotent [$x]")
        }
    }
}
