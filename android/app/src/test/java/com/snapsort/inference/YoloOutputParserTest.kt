package com.snapsort.inference

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class YoloOutputParserTest {
    private val format = OutputFormat.END2END_XYXY_CONF_CLS
    private val defaultBbox = floatArrayOf(10f, 20f, 30f, 40f)

    /** One output row: score then classId (both float as in the tensor). */
    private class Row(
        val score: Float,
        val cls: Float,
    ) {
        constructor(score: Float, cls: Int) : this(score, cls.toFloat())
    }

    private fun rows(
        maxDetections: Int = 300,
        bbox: FloatArray = defaultBbox,
        vararg items: Row,
    ): FloatArray {
        val out = FloatArray(maxDetections * 6)
        items.forEachIndexed { i, r ->
            val base = i * 6
            for (k in 0 until 4) out[base + k] = bbox[k]
            out[base + 4] = r.score
            out[base + 5] = r.cls
        }
        return out
    }

    private fun rowsOf(vararg items: Row): FloatArray = rows(300, defaultBbox, *items)

    private fun newParser(recorded: MutableList<Int>) = YoloOutputParser { recorded += it }

    private fun parse(
        parser: YoloOutputParser,
        output: FloatArray,
        maxDetections: Int = 300,
        numClasses: Int = 80,
    ) = parser.parse(output, format, maxDetections, numClasses)

    @Test
    fun `UT-PARSE-001 有効な 1 行を RawDetection に変換する`() {
        val result = parse(YoloOutputParser(), rowsOf(Row(0.925f, 5)))
        assertEquals(listOf(RawDetection(5, 0.925f)), result, "UT-PARSE-001")
    }

    @Test
    fun `UT-PARSE-002 複数行を入力順に返し、bbox の値は結果に影響しない`() {
        val expected = listOf(RawDetection(7, 0.3f), RawDetection(2, 0.9f), RawDetection(7, 0.6f))
        val a = parse(YoloOutputParser(), rowsOf(Row(0.3f, 7), Row(0.9f, 2), Row(0.6f, 7)))
        assertEquals(expected, a, "UT-PARSE-002 default bbox")
        val otherBbox = floatArrayOf(-5f, -1e9f, Float.MAX_VALUE, -Float.MAX_VALUE)
        val b = parse(YoloOutputParser(), rows(300, otherBbox, Row(0.3f, 7), Row(0.9f, 2), Row(0.6f, 7)))
        assertEquals(expected, b, "UT-PARSE-002 other bbox")
    }

    @Test
    fun `UT-PARSE-003 score が 0 の行（埋め草）を捨てる`() {
        val a = parse(YoloOutputParser(), rowsOf(Row(0f, 3), Row(0.5f, 4)))
        assertEquals(listOf(RawDetection(4, 0.5f)), a, "UT-PARSE-003 first")
        val b = parse(YoloOutputParser(), FloatArray(300 * 6))
        assertEquals(emptyList<RawDetection>(), b, "UT-PARSE-003 all zero")
    }

    @Test
    fun `UT-PARSE-004 score が負の行を捨てる`() {
        val scores = listOf(-0.0f, -0.0001f, -1f, -Float.MAX_VALUE)
        val result = parse(YoloOutputParser(), rowsOf(*scores.mapIndexed { i, s -> Row(s, i + 1) }.toTypedArray()))
        assertEquals(emptyList<RawDetection>(), result, "UT-PARSE-004")
    }

    @Test
    fun `UT-PARSE-005 score が NaN の行を捨てる`() {
        val recorded = mutableListOf<Int>()
        val result = parse(newParser(recorded), rowsOf(Row(Float.NaN, 1), Row(0.7f, 2)))
        assertEquals(listOf(RawDetection(2, 0.7f)), result, "UT-PARSE-005")
        assertEquals(emptyList<Int>(), recorded, "UT-PARSE-005 callback")
    }

    @Test
    fun `UT-PARSE-006 score が 0 を僅かに超える行は採用する`() {
        val scores = listOf(Float.MIN_VALUE, 1e-6f, 1.0f, 1.5f)
        val result = parse(YoloOutputParser(), rowsOf(*scores.map { Row(it, 0) }.toTypedArray()))
        assertEquals(4, result.size, "UT-PARSE-006 size")
        scores.forEachIndexed { i, s ->
            assertEquals(s, result[i].score, "UT-PARSE-006 score[$i]")
        }
    }

    @Test
    fun `UT-PARSE-007 classId は Math_round で整数化する`() {
        val inputs = listOf(2.0f, 2.4f, 2.49f, 2.5f, 2.51f, 2.9999f)
        val expected = listOf(2, 2, 2, 3, 3, 3)
        val result = parse(YoloOutputParser(), rowsOf(*inputs.map { Row(0.5f, it) }.toTypedArray()))
        assertEquals(expected, result.map { it.classId }, "UT-PARSE-007")
    }

    @Test
    fun `UT-PARSE-008 負側の classId の丸めと範囲判定`() {
        val recorded = mutableListOf<Int>()
        val inputs = listOf(-0.4f, -0.5f, -0.6f, -1.0f)
        val result = parse(newParser(recorded), rowsOf(*inputs.map { Row(0.5f, it) }.toTypedArray()))
        assertEquals(listOf(0, 0), result.map { it.classId }, "UT-PARSE-008 adopted")
        assertEquals(listOf(-1, -1), recorded, "UT-PARSE-008 callback")
    }

    @Test
    fun `UT-PARSE-009 classId が numClasses ちょうどは範囲外、numClasses-1 は範囲内`() {
        val recorded = mutableListOf<Int>()
        val inputs = listOf(0, 79, 80, 81, 1000)
        val result = parse(newParser(recorded), rowsOf(*inputs.map { Row(0.5f, it) }.toTypedArray()), numClasses = 80)
        assertEquals(listOf(0, 79), result.map { it.classId }, "UT-PARSE-009 adopted")
        assertEquals(listOf(80, 81, 1000), recorded, "UT-PARSE-009 callback")
    }

    @Test
    fun `UT-PARSE-010 classId が NaN の行は捨てる`() {
        val recorded = mutableListOf<Int>()
        val result = parse(newParser(recorded), rowsOf(Row(0.8f, Float.NaN), Row(0.4f, 1)))
        assertEquals(listOf(RawDetection(1, 0.4f)), result, "UT-PARSE-010")
        assertEquals(0, recorded.size, "UT-PARSE-010 callback count")
    }

    @Test
    fun `UT-PARSE-011 classId が無限大・極端に大きい値の行は範囲外として捨てる`() {
        val recorded = mutableListOf<Int>()
        val inputs = listOf(Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.MAX_VALUE, -Float.MAX_VALUE)
        val result = parse(newParser(recorded), rowsOf(*inputs.map { Row(0.5f, it) }.toTypedArray()))
        assertEquals(emptyList<RawDetection>(), result, "UT-PARSE-011")
        assertEquals(4, recorded.size, "UT-PARSE-011 callback count")
    }

    private fun mixedInput(): FloatArray =
        rowsOf(
            Row(0.9f, 3),
            Row(0.8f, 99),
            Row(0f, 4),
            Row(Float.NaN, 5),
            Row(0.7f, 6),
            Row(-1f, 7),
            Row(0.6f, -2),
        )

    @Test
    fun `UT-PARSE-012 範囲外の行が混在しても有効な行は残る`() {
        val recorded = mutableListOf<Int>()
        val result = parse(newParser(recorded), mixedInput())
        assertEquals(listOf(RawDetection(3, 0.9f), RawDetection(6, 0.7f)), result, "UT-PARSE-012")
        assertEquals(listOf(99, -2), recorded, "UT-PARSE-012 callback")
    }

    @Test
    fun `UT-PARSE-013 コールバック省略時（既定）でも範囲外行で例外にならない`() {
        val result = parse(YoloOutputParser(), rowsOf(Row(0.9f, 500), Row(0.5f, 1)))
        assertEquals(listOf(RawDetection(1, 0.5f)), result, "UT-PARSE-013")
    }

    @Test
    fun `UT-PARSE-014 maxDetections を超える行は読まない`() {
        val output = FloatArray(24)
        for (i in 0 until 4) {
            output[i * 6 + 4] = 0.5f
            output[i * 6 + 5] = i.toFloat()
        }
        val result = parse(YoloOutputParser(), output, maxDetections = 2)
        assertEquals(listOf(RawDetection(0, 0.5f), RawDetection(1, 0.5f)), result, "UT-PARSE-014")
    }

    @Test
    fun `UT-PARSE-015 出力サイズが不足している場合は IllegalArgumentException`() {
        // 成功するケース
        parse(YoloOutputParser(), FloatArray(1800), maxDetections = 300)
        parse(YoloOutputParser(), FloatArray(6), maxDetections = 1)
        // 失敗するケース (maxDetections, size)
        val failing = listOf(300 to 1799, 300 to 0, 300 to 6, 1 to 5, 1 to 0)
        for ((max, size) in failing) {
            val e =
                assertThrows<IllegalArgumentException>("UT-PARSE-015 max=$max size=$size") {
                    parse(YoloOutputParser(), FloatArray(size), maxDetections = max)
                }
            assertTrue(e.message!!.contains("output too small"), "UT-PARSE-015 message '${e.message}'")
            assertTrue(e.message!!.contains(size.toString()), "UT-PARSE-015 message has size '${e.message}'")
        }
    }

    @Test
    fun `UT-PARSE-016 maxDetections=1 の最小構成で動作する`() {
        val a = parse(YoloOutputParser(), floatArrayOf(0f, 0f, 0f, 0f, 0.5f, 2f), maxDetections = 1)
        assertEquals(listOf(RawDetection(2, 0.5f)), a, "UT-PARSE-016 valid")
        val b = parse(YoloOutputParser(), floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f), maxDetections = 1)
        assertEquals(emptyList<RawDetection>(), b, "UT-PARSE-016 padding")
    }

    @Test
    fun `UT-PARSE-017 numClasses=0 のときはすべての行を捨てる`() {
        val recorded = mutableListOf<Int>()
        val result = parse(newParser(recorded), rowsOf(Row(0.9f, 0), Row(0.8f, 1)), numClasses = 0)
        assertEquals(emptyList<RawDetection>(), result, "UT-PARSE-017")
        assertEquals(listOf(0, 1), recorded, "UT-PARSE-017 callback")
    }

    @Test
    fun `UT-PARSE-018 解析は入力配列を変更せず、同じ入力で同じ結果を返す`() {
        val recorded = mutableListOf<Int>()
        val parser = newParser(recorded)
        val original = mixedInput()

        val input1 = original.copyOf()
        val result1 = parse(parser, input1)
        val callbacks1 = recorded.toList()
        recorded.clear()

        val input2 = original.copyOf()
        val result2 = parse(parser, input2)
        val callbacks2 = recorded.toList()

        assertEquals(result1, result2, "UT-PARSE-018 results")
        assertArrayEquals(original, input1, "UT-PARSE-018 input1 unchanged")
        assertArrayEquals(original, input2, "UT-PARSE-018 input2 unchanged")
        assertEquals(listOf(99, -2), callbacks1, "UT-PARSE-018 callbacks 1")
        assertEquals(listOf(99, -2), callbacks2, "UT-PARSE-018 callbacks 2")
    }
}
