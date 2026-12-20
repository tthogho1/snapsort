package com.snapsort.inference

import android.graphics.Bitmap
import com.snapsort.common.AppException
import com.snapsort.common.ErrorCode
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.tensorflow.lite.Interpreter
import java.nio.BufferOverflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class YoloClassifierTest {
    @After
    fun tearDown() = unmockkAll()

    private val labels = listOf("cat", "dog", "bird")

    private class Row(
        val score: Float,
        val cls: Float,
    ) {
        constructor(score: Float, cls: Int) : this(score, cls.toFloat())
    }

    private fun config(
        layout: InputLayout = InputLayout.NCHW,
        name: String = "test-model",
        version: String = "1",
    ) = ModelConfig(
        name = name,
        version = version,
        modelFile = "m.tflite",
        labelsFile = "labels.txt",
        inputSize = 8,
        inputLayout = layout,
        outputFormat = OutputFormat.END2END_XYXY_CONF_CLS,
        maxDetections = 4,
    )

    private fun bitmap(color: Int = 0xFFC86432.toInt()): Bitmap =
        Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).also { it.eraseColor(color) }

    /** Overwrites the whole output buffer: zero-fills then writes [rows] from row 0 (or from [startRow]). */
    private fun writeRows(
        out: ByteBuffer,
        rows: List<Row>,
        startRow: Int = 0,
    ) {
        val fb = out.duplicate().order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (i in 0 until fb.capacity()) fb.put(i, 0f)
        rows.forEachIndexed { i, r ->
            val base = (startRow + i) * 6
            fb.put(base + 4, r.score)
            fb.put(base + 5, r.cls)
        }
    }

    private class Fixture(
        val interpreter: Interpreter,
        val model: LoadedModel,
    )

    private fun fixture(
        cfg: ModelConfig = config(),
        modelLabels: List<String> = labels,
    ): Fixture {
        val interpreter = mockk<Interpreter>(relaxed = true)
        return Fixture(interpreter, LoadedModel(cfg, modelLabels, interpreter))
    }

    private fun Fixture.fakeRun(
        rows: List<Row>?,
        startRow: Int = 0,
    ) {
        every { interpreter.run(any(), any()) } answers {
            if (rows != null) writeRows(secondArg<ByteBuffer>(), rows, startRow)
        }
    }

    private fun floatsOf(buffer: ByteBuffer): FloatArray {
        val dup = buffer.duplicate()
        dup.order(ByteOrder.nativeOrder())
        dup.clear()
        val fb = dup.asFloatBuffer()
        return FloatArray(fb.remaining()).also { fb.get(it) }
    }

    @Test
    fun `UT-CLS-001 推論結果の最大スコアのラベルを返す`() {
        val f = fixture()
        f.fakeRun(listOf(Row(0.9f, 1), Row(0.4f, 2)))
        val r = YoloClassifier(f.model).classify(bitmap(), 0.5f)
        assertEquals("UT-CLS-001", Classification("dog", 0.9f, 0.9f), r)
        verify(exactly = 1) { f.interpreter.run(any(), any()) }
    }

    @Test
    fun `UT-CLS-002 しきい値未満のときは unknown と topScore を返す`() {
        val f = fixture()
        f.fakeRun(listOf(Row(0.3f, 0), Row(0.45f, 2)))
        val r = YoloClassifier(f.model).classify(bitmap(), 0.5f)
        assertEquals("UT-CLS-002", Classification("unknown", null, 0.45f), r)
    }

    @Test
    fun `UT-CLS-003 検出が 1 件もない出力（全行が埋め草）は unknown と topScore 0`() {
        val f = fixture()
        f.fakeRun(null)
        val r = YoloClassifier(f.model).classify(bitmap(), 0.5f)
        assertEquals("UT-CLS-003", Classification("unknown", null, 0f), r)
    }

    @Test
    fun `UT-CLS-004 スコアがしきい値ちょうどの検出は採用される`() {
        val f = fixture()
        f.fakeRun(listOf(Row(0.5f, 0)))
        val classifier = YoloClassifier(f.model)
        assertEquals("UT-CLS-004 equal", Classification("cat", 0.5f, 0.5f), classifier.classify(bitmap(), 0.5f))
        assertEquals(
            "UT-CLS-004 nextUp",
            Classification("unknown", null, 0.5f),
            classifier.classify(bitmap(), Math.nextUp(0.5f)),
        )
    }

    @Test
    fun `UT-CLS-005 解析・決定に出力の classId 丸めとラベル範囲が使われる`() {
        val f = fixture()
        f.fakeRun(listOf(Row(0.95f, 7), Row(0.8f, 1.6f), Row(0.7f, 0.4f)))
        val outOfRange = mutableListOf<Int>()
        val classifier = YoloClassifier(f.model, YoloOutputParser { outOfRange += it })
        val r = classifier.classify(bitmap(), 0.5f)
        assertEquals("UT-CLS-005 result", Classification("bird", 0.8f, 0.8f), r)
        assertEquals("UT-CLS-005 callback", listOf(7), outOfRange)
    }

    @Test
    fun `UT-CLS-006 前処理済みの入力バッファが Interpreter に渡される`() {
        for (layout in InputLayout.entries) {
            val f = fixture(config(layout))
            var capacity = -1
            var position = -1
            var direct = false
            var snapshot = FloatArray(0)
            every { f.interpreter.run(any(), any()) } answers {
                val input = firstArg<ByteBuffer>()
                capacity = input.capacity()
                position = input.position()
                direct = input.isDirect
                snapshot = floatsOf(input)
            }
            YoloClassifier(f.model).classify(bitmap(), 0.5f)

            assertTrue("UT-CLS-006 direct $layout", direct)
            assertEquals("UT-CLS-006 capacity $layout", 8 * 8 * 3 * 4, capacity)
            assertEquals("UT-CLS-006 position $layout", 0, position)
            val r = 200 / 255f
            val g = 100 / 255f
            val b = 50 / 255f
            when (layout) {
                InputLayout.NCHW -> {
                    for (i in 0 until 64) {
                        assertEquals("UT-CLS-006 NCHW R[$i]", r, snapshot[i], 0f)
                        assertEquals("UT-CLS-006 NCHW G[$i]", g, snapshot[64 + i], 0f)
                        assertEquals("UT-CLS-006 NCHW B[$i]", b, snapshot[128 + i], 0f)
                    }
                }

                InputLayout.NHWC -> {
                    assertArrayEquals("UT-CLS-006 NHWC head", floatArrayOf(r, g, b), snapshot.copyOfRange(0, 3), 0f)
                }
            }
        }
    }

    @Test
    fun `UT-CLS-007 出力バッファは maxDetections x 6 の float 分で、先頭から読まれる`() {
        val f = fixture()
        var capacity = -1
        var position = -1
        var direct = false
        every { f.interpreter.run(any(), any()) } answers {
            val out = secondArg<ByteBuffer>()
            capacity = out.capacity()
            position = out.position()
            direct = out.isDirect
            writeRows(out, listOf(Row(0.9f, 2)), startRow = 3) // last row only
        }
        val r = YoloClassifier(f.model).classify(bitmap(), 0.5f)
        assertEquals("UT-CLS-007 capacity", 4 * 6 * 4, capacity)
        assertEquals("UT-CLS-007 position", 0, position)
        assertTrue("UT-CLS-007 direct", direct)
        assertEquals("UT-CLS-007 result", Classification("bird", 0.9f, 0.9f), r)
    }

    @Test
    fun `UT-CLS-008 バッファを再利用し、2 回目の分類が 1 回目の影響を受けない`() {
        val f = fixture()
        val inputs = mutableListOf<ByteBuffer>()
        val outputs = mutableListOf<ByteBuffer>()
        val firstValues = mutableListOf<Float>()
        var call = 0
        every { f.interpreter.run(any(), any()) } answers {
            val input = firstArg<ByteBuffer>()
            val output = secondArg<ByteBuffer>()
            inputs += input
            outputs += output
            firstValues += floatsOf(input)[0]
            call++
            if (call == 1) writeRows(output, listOf(Row(0.9f, 0))) else writeRows(output, listOf(Row(0.8f, 2)))
        }
        val classifier = YoloClassifier(f.model)
        val first = classifier.classify(bitmap(0xFFFFFFFF.toInt()), 0.5f)
        val second = classifier.classify(bitmap(0xFF000000.toInt()), 0.5f)

        assertEquals("UT-CLS-008 first", Classification("cat", 0.9f, 0.9f), first)
        assertEquals("UT-CLS-008 second", Classification("bird", 0.8f, 0.8f), second)
        assertEquals("UT-CLS-008 calls", 2, inputs.size)
        assertSame("UT-CLS-008 input instance", inputs[0], inputs[1])
        assertSame("UT-CLS-008 output instance", outputs[0], outputs[1])
        assertEquals("UT-CLS-008 first input head (white)", 1f, firstValues[0], 0f)
        assertEquals("UT-CLS-008 second input head (black)", 0f, firstValues[1], 0f)
    }

    @Test
    fun `UT-CLS-009 推論中の RuntimeException は INFERENCE_ERROR になる`() {
        val causes: List<RuntimeException> =
            listOf(
                IllegalArgumentException("shape"),
                IllegalStateException("closed"),
                BufferOverflowException(),
                RuntimeException("x"),
            )
        for (cause in causes) {
            val f = fixture()
            every { f.interpreter.run(any(), any()) } throws cause
            val e = assertThrows(AppException::class.java) { YoloClassifier(f.model).classify(bitmap(), 0.5f) }
            assertEquals("UT-CLS-009 code ${cause::class.simpleName}", ErrorCode.INFERENCE_ERROR, e.errorCode)
            assertSame("UT-CLS-009 cause ${cause::class.simpleName}", cause, e.cause)
            assertTrue("UT-CLS-009 message '${e.message}'", e.message!!.contains("inference failed"))
        }
    }

    @Test
    fun `UT-CLS-010 前処理の失敗（空の Bitmap）も INFERENCE_ERROR になる`() {
        val f = fixture()
        f.fakeRun(null)
        val empty = mockk<Bitmap>(relaxed = true)
        every { empty.width } returns 0
        every { empty.height } returns 8
        val e = assertThrows(AppException::class.java) { YoloClassifier(f.model).classify(empty, 0.5f) }
        assertEquals("UT-CLS-010 code", ErrorCode.INFERENCE_ERROR, e.errorCode)
        verify(exactly = 0) { f.interpreter.run(any(), any()) }
    }

    @Test
    fun `UT-CLS-011 RuntimeException 以外（OutOfMemoryError など）は変換せず伝播する`() {
        val f = fixture()
        every { f.interpreter.run(any(), any()) } throws OutOfMemoryError("oom")
        assertThrows(OutOfMemoryError::class.java) { YoloClassifier(f.model).classify(bitmap(), 0.5f) }
    }

    @Test
    fun `UT-CLS-012 推論に失敗した後も、同じ Classifier で次の写真を分類できる`() {
        val f = fixture()
        var call = 0
        every { f.interpreter.run(any(), any()) } answers {
            call++
            if (call == 1) throw IllegalStateException("first fails")
            writeRows(secondArg<ByteBuffer>(), listOf(Row(0.9f, 1)))
        }
        val classifier = YoloClassifier(f.model)
        val e = assertThrows(AppException::class.java) { classifier.classify(bitmap(), 0.5f) }
        assertEquals("UT-CLS-012 first", ErrorCode.INFERENCE_ERROR, e.errorCode)
        val second = classifier.classify(bitmap(), 0.5f)
        assertEquals("UT-CLS-012 second", Classification("dog", 0.9f, 0.9f), second)
    }

    @Test
    fun `UT-CLS-013 close は Interpreter を閉じる`() {
        val f1 = fixture()
        val spy1 = spyk(f1.model)
        YoloClassifier(spy1).close()
        verify(exactly = 1) { spy1.close() }
        verify(exactly = 1) { f1.interpreter.close() }

        val f2 = fixture()
        val spy2 = spyk(f2.model)
        YoloClassifier(spy2).use { }
        verify(exactly = 1) { spy2.close() }
        verify(exactly = 1) { f2.interpreter.close() }
    }

    @Test
    fun `UT-CLS-014 modelName は設定の name@version を返す`() {
        val f = fixture(config(name = "test-model", version = "2"))
        assertEquals("UT-CLS-014", "test-model@2", YoloClassifier(f.model).modelName)
        assertNotNull(f.model)
    }

    // ---- YoloDetector split (O-05, 2026-12-20) ----

    private fun mockDetector(detections: List<RawDetection> = emptyList()): YoloDetector {
        val detector = mockk<YoloDetector>(relaxed = true)
        every { detector.labels } returns labels
        every { detector.config } returns config()
        every { detector.detect(any()) } returns detections
        return detector
    }

    @Test
    fun `UT-CLS-015 detect の結果から LabelDecider でラベルを決める`() {
        val detector = mockDetector(listOf(RawDetection(1, 0.9f), RawDetection(2, 0.4f)))
        val bmp = bitmap()

        val r = YoloClassifier(detector).classify(bmp, 0.5f)

        assertEquals("UT-CLS-015", Classification("dog", 0.9f, 0.9f), r)
        verify(exactly = 1) { detector.detect(bmp) }
    }

    @Test
    fun `UT-CLS-016 しきい値未満・検出なしは、detector の結果から unknown と topScore を決める`() {
        val a = YoloClassifier(mockDetector(listOf(RawDetection(0, 0.3f), RawDetection(1, 0.45f)))).classify(bitmap(), 0.5f)
        assertEquals("UT-CLS-016 A", Classification("unknown", null, 0.45f), a)

        val b = YoloClassifier(mockDetector(emptyList())).classify(bitmap(), 0.5f)
        assertEquals("UT-CLS-016 B", Classification("unknown", null, 0f), b)
    }

    @Test
    fun `UT-CLS-017 detector の例外はそのまま伝播する`() {
        val detector = mockDetector()
        val boom = AppException(ErrorCode.INFERENCE_ERROR, "inference failed: boom")
        every { detector.detect(any()) } throws boom

        val e = assertThrows(AppException::class.java) { YoloClassifier(detector).classify(bitmap(), 0.5f) }

        assertSame("UT-CLS-017 same exception", boom, e)
        assertEquals("UT-CLS-017 code", ErrorCode.INFERENCE_ERROR, e.errorCode)
    }

    @Test
    fun `UT-CLS-018 close と modelName は detector に委譲する`() {
        val detector = mockDetector()
        val classifier = YoloClassifier(detector)

        assertEquals("UT-CLS-018 modelName", "test-model@1", classifier.modelName)
        classifier.close()

        verify(exactly = 1) { detector.close() }
    }

    @Test
    fun `UT-CLS-019 LoadedModel から作ると、内部の YoloDetector を使い、close でモデルを閉じる`() {
        val f = fixture()
        f.fakeRun(listOf(Row(0.9f, 1), Row(0.4f, 2)))
        val spy = spyk(f.model)
        val classifier = YoloClassifier(spy)

        assertEquals("UT-CLS-019 result", Classification("dog", 0.9f, 0.9f), classifier.classify(bitmap(), 0.5f))
        classifier.close()
        verify(exactly = 1) { spy.close() }

        // with a parser: that parser is used
        val f2 = fixture()
        f2.fakeRun(null)
        val parser = mockk<YoloOutputParser>()
        every { parser.parse(any(), any(), any(), any()) } returns listOf(RawDetection(2, 0.8f))
        val r = YoloClassifier(f2.model, parser).classify(bitmap(), 0.5f)
        verify(exactly = 1) { parser.parse(any(), any(), any(), any()) }
        assertEquals("UT-CLS-019 parser result", Classification("bird", 0.8f, 0.8f), r)
    }
}
