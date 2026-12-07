package com.snapsort.upload

import com.snapsort.common.Clock
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Locale

/** docs/tests/unit/object-metadata.md */
class ObjectMetadataTest {
    private fun clock(zone: String) =
        object : Clock {
            override fun nowMillis() = 0L

            override fun zone(): ZoneId = ZoneId.of(zone)
        }

    private val tokyo = clock("Asia/Tokyo")
    private val captured = OffsetDateTime.parse("2026-12-05T10:15:30+09:00").toInstant().toEpochMilli()

    private fun build(
        label: String = "dog",
        confidence: Float = 0.8765f,
        model: String = "yolo26n-coco@1",
        at: Long = captured,
        version: String = "1.0.0",
        clock: Clock = tokyo,
    ) = ObjectMetadata.build(label, confidence, model, at, version, clock)

    @Test
    fun `UT-META-001 標準のメタデータを組み立てる`() {
        val m = build()
        assertEquals(
            mapOf(
                "label" to "dog",
                "confidence" to "0.8765",
                "model" to "yolo26n-coco@1",
                "captured-at" to "2026-12-05T10:15:30+09:00",
                "app-version" to "1.0.0",
            ),
            m,
            "UT-META-001",
        )
        assertEquals(5, m.size, "UT-META-001")
    }

    @Test
    fun `UT-META-002 confidence の書式`() {
        val cases =
            listOf(
                0f to "0",
                1f to "1.0000",
                0.5f to "0.5000",
                0.87654f to "0.8765",
                0.99996f to "1.0000",
                0.00004f to "0.0000",
            )
        for ((value, expected) in cases) {
            assertEquals(expected, build(confidence = value)["confidence"], "UT-META-002 $value")
        }
    }

    @Test
    fun `UT-META-003 confidence は端末のロケールに依存しない`() {
        val original = Locale.getDefault()
        try {
            for (locale in listOf(Locale.GERMANY, Locale.FRANCE)) {
                Locale.setDefault(locale)
                assertEquals("0.8765", build(confidence = 0.8765f)["confidence"], "UT-META-003 $locale")
            }
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun `UT-META-004 unknown のときは渡された最大スコアをそのまま書式化する`() {
        val a = build(label = "unknown", confidence = 0.42f)
        assertEquals("unknown", a["label"], "UT-META-004")
        assertEquals("0.4200", a["confidence"], "UT-META-004")
        val b = build(label = "unknown", confidence = 0f)
        assertEquals("unknown", b["label"], "UT-META-004")
        assertEquals("0", b["confidence"], "UT-META-004")
    }

    @Test
    fun `UT-META-005 label は置き換え後の値で 値はすべて ASCII`() {
        val cases = listOf("Traffic Light" to "traffic_light", "犬" to "_", "hot-dog" to "hot-dog")
        for ((input, expected) in cases) {
            val m = build(label = input)
            assertEquals(expected, m["label"], "UT-META-005 [$input]")
            for (key in m.keys) assertTrue(key.all { it.code <= 0x7F }, "UT-META-005 key $key")
            for (k in listOf("label", "confidence", "captured-at")) {
                assertTrue(m.getValue(k).all { it.code <= 0x7F }, "UT-META-005 value $k [$input]")
            }
        }
    }

    @Test
    fun `UT-META-006 captured-at は端末のオフセットで秒まで書式化する`() {
        fun at(iso: String) = OffsetDateTime.parse(iso).toInstant().toEpochMilli()
        val cases =
            listOf(
                Triple("Asia/Tokyo", "2026-12-05T10:15:30.999+09:00", "2026-12-05T10:15:30+09:00"),
                Triple("America/New_York", "2026-12-05T10:15:30-05:00", "2026-12-05T10:15:30-05:00"),
                Triple("UTC", "2026-12-05T01:15:30Z", "2026-12-05T01:15:30Z"),
                Triple("Asia/Tokyo", "2026-12-31T23:59:59+09:00", "2026-12-31T23:59:59+09:00"),
                Triple("Asia/Tokyo", "2026-12-05T10:00:00+09:00", "2026-12-05T10:00:00+09:00"),
            )
        for ((zone, input, expected) in cases) {
            assertEquals(expected, build(at = at(input), clock = clock(zone))["captured-at"], "UT-META-006 $zone $input")
        }
    }

    @Test
    fun `UT-META-007 captured-at の下限 エポック 0`() {
        assertEquals("1970-01-01T09:00:00+09:00", build(at = 0L)["captured-at"], "UT-META-007")
    }

    @Test
    fun `UT-META-008 モデル名とアプリのバージョンは加工しない`() {
        for (model in listOf("yolo26n-coco@1", "独自モデル@2")) {
            for (version in listOf("1.0.0", "1.2.3-debug")) {
                val m = build(model = model, version = version)
                assertEquals(model, m["model"], "UT-META-008 $model")
                assertEquals(version, m["app-version"], "UT-META-008 $version")
            }
        }
    }

    @Test
    fun `UT-META-009 同じ入力に対して毎回同じ結果を返す`() {
        assertEquals(build(label = "Traffic Light"), build(label = "Traffic Light"), "UT-META-009")
    }
}
