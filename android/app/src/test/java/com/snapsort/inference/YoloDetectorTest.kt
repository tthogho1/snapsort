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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** docs/tests/unit/yolo-detector.md (UT-YD-001..014). The Interpreter is a MockK fake. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class YoloDetectorTest {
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

    private fun bitmap(
        color: Int = 0xFFC86432.toInt(),
        width: Int = 8,
        height: Int = 8,
    ): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { it.eraseColor(color) }

    /** Zero-fills the whole output buffer, then writes [rows] from row 0. */
    private fun writeRows(
        out: ByteBuffer,
        rows: List<Row>,
    ) {
        val fb = out.duplicate().order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (i in 0 until fb.capacity()) fb.put(i, 0f)
        rows.forEachIndexed { i, r ->
            fb.put(i * 6 + 4, r.score)
            fb.put(i * 6 + 5, r.cls)
        }
    }

    private class Fixture(
        val interpreter: Interpreter,
        val model: LoadedModel,
    )

    private fun fixture(cfg: ModelConfig = config()): Fixture {
        val interpreter = mockk<Interpreter>(relaxed = true)
        return Fixture(interpreter, LoadedModel(cfg, labels, interpreter))
    }

    private fun Fixture.fakeRun(rows: List<Row>?) {
        every { interpreter.run(any(), any()) } answers {
            if (rows != null) writeRows(secondArg<ByteBuffer>(), rows)
        }
    }

    private fun floatsOf(buffer: ByteBuffer): FloatArray {
        val dup = buffer.duplicate().order(ByteOrder.nativeOrder())
        dup.clear()
        val fb = dup.asFloatBuffer()
        return FloatArray(fb.remaining()).also { fb.get(it) }
    }

    @Test
    fun `UT-YD-001 推論結果の全検出を返す（しきい値でふるわない）`() {
        val f = fixture()
        f.fakeRun(listOf(Row(0.9f, 1), Row(0.05f, 2), Row(0.4f, 0)))

        val r = YoloDetector(f.model).detect(bitmap())

        assertEquals("UT-YD-001", listOf(RawDetection(1, 0.9f), RawDetection(2, 0.05f), RawDetection(0, 0.4f)), r)
        verify(exactly = 1) { f.interpreter.run(any(), any()) }
    }

    @Test
    fun `UT-YD-002 検出が 1 件もない出力（全行が埋め草）は空のリスト`() {
        val f = fixture()
        f.fakeRun(null)

        val r = YoloDetector(f.model).detect(bitmap())

        assertEquals("UT-YD-002", emptyList<RawDetection>(), r)
    }

    @Test
    fun `UT-YD-003 classId は丸められ、ラベル範囲外の行は捨てられる`() {
        val f = fixture()
        f.fakeRun(listOf(Row(0.9f, 5), Row(0.8f, 1.6f), Row(0.7f, -1)))

        val r = YoloDetector(f.model).detect(bitmap())

        assertEquals("UT-YD-003", listOf(RawDetection(2, 0.8f)), r)
    }

    @Test
    fun `UT-YD-004 前処理済みの入力バッファが Interpreter に渡される`() {
        for (layout in InputLayout.entries) {
            val f = fixture(config(layout))
            var capacity = -1
            var snapshot = FloatArray(0)
            every { f.interpreter.run(any(), any()) } answers {
                val input = firstArg<ByteBuffer>()
                capacity = input.capacity()
                snapshot = floatsOf(input)
            }

            YoloDetector(f.model).detect(bitmap(0xFFFF0000.toInt()))

            assertEquals("UT-YD-004 capacity $layout", 3 * 8 * 8 * 4, capacity)
            when (layout) {
                InputLayout.NCHW -> {
                    for (i in 0 until 64) {
                        assertEquals("UT-YD-004 NCHW R[$i]", 1f, snapshot[i], 0f)
                        assertEquals("UT-YD-004 NCHW G[$i]", 0f, snapshot[64 + i], 0f)
                        assertEquals("UT-YD-004 NCHW B[$i]", 0f, snapshot[128 + i], 0f)
                    }
                }

                InputLayout.NHWC -> {
                    assertArrayEquals("UT-YD-004 NHWC head", floatArrayOf(1f, 0f, 0f), snapshot.copyOfRange(0, 3), 0f)
                }
            }
        }

        // The letterbox padding is 114/255 (8x4 image in an 8x8 input: the top rows are padding).
        val f = fixture(config(InputLayout.NHWC))
        var snapshot = FloatArray(0)
        every { f.interpreter.run(any(), any()) } answers { snapshot = floatsOf(firstArg<ByteBuffer>()) }
        YoloDetector(f.model).detect(bitmap(0xFFFF0000.toInt(), width = 8, height = 4))
        val pad = 114 / 255f
        assertArrayEquals("UT-YD-004 pad", floatArrayOf(pad, pad, pad), snapshot.copyOfRange(0, 3), 1e-6f)
    }

    @Test
    fun `UT-YD-005 出力バッファは maxDetections x 6 の float 分で、先頭から読まれる`() {
        val f = fixture()
        val capacities = mutableListOf<Int>()
        val positions = mutableListOf<Int>()
        every { f.interpreter.run(any(), any()) } answers {
            val out = secondArg<ByteBuffer>()
            capacities += out.capacity()
            positions += out.position()
            writeRows(out, listOf(Row(0.9f, 1)))
        }
        val detector = YoloDetector(f.model)

        val first = detector.detect(bitmap())
        val second = detector.detect(bitmap())

        assertEquals("UT-YD-005 capacity", listOf(96, 96), capacities)
        assertEquals("UT-YD-005 position", listOf(0, 0), positions)
        assertEquals("UT-YD-005 first", RawDetection(1, 0.9f), first.first())
        assertEquals("UT-YD-005 second", RawDetection(1, 0.9f), second.first())
    }

    @Test
    fun `UT-YD-006 バッファを再利用し、2 回目の検出が 1 回目の影響を受けない`() {
        val f = fixture()
        val inputs = mutableListOf<ByteBuffer>()
        val outputs = mutableListOf<ByteBuffer>()
        var call = 0
        every { f.interpreter.run(any(), any()) } answers {
            inputs += firstArg<ByteBuffer>()
            outputs += secondArg<ByteBuffer>()
            call++
            if (call == 1) {
                writeRows(secondArg<ByteBuffer>(), listOf(Row(0.9f, 0), Row(0.8f, 1), Row(0.7f, 2)))
            } else {
                writeRows(secondArg<ByteBuffer>(), listOf(Row(0.6f, 1)))
            }
        }
        val detector = YoloDetector(f.model)

        val first = detector.detect(bitmap())
        val firstCopy = first.toList()
        val second = detector.detect(bitmap())

        assertEquals("UT-YD-006 first size", 3, first.size)
        assertEquals("UT-YD-006 second", listOf(RawDetection(1, 0.6f)), second)
        assertSame("UT-YD-006 input instance", inputs[0], inputs[1])
        assertSame("UT-YD-006 output instance", outputs[0], outputs[1])
        assertNotSame("UT-YD-006 result instance", first, second)
        assertEquals("UT-YD-006 first unchanged", firstCopy, first)
    }

    @Test
    fun `UT-YD-007 推論中の RuntimeException は INFERENCE_ERROR になる`() {
        val f = fixture()
        val cause = IllegalStateException("interpreter closed")
        every { f.interpreter.run(any(), any()) } throws cause

        val e = assertThrows(AppException::class.java) { YoloDetector(f.model).detect(bitmap()) }

        assertEquals("UT-YD-007 code", ErrorCode.INFERENCE_ERROR, e.errorCode)
        assertTrue("UT-YD-007 message '${e.message}'", e.message!!.contains("interpreter closed"))
        assertSame("UT-YD-007 cause", cause, e.cause)
    }

    @Test
    fun `UT-YD-008 前処理の失敗（空の Bitmap）も INFERENCE_ERROR になる`() {
        // A: a recycled bitmap
        val fa = fixture()
        fa.fakeRun(null)
        val recycled = bitmap().also { it.recycle() }
        val ea = assertThrows(AppException::class.java) { YoloDetector(fa.model).detect(recycled) }
        assertEquals("UT-YD-008 A code", ErrorCode.INFERENCE_ERROR, ea.errorCode)
        verify(exactly = 0) { fa.interpreter.run(any(), any()) }

        // B: a bitmap with width 0
        val fb = fixture()
        fb.fakeRun(null)
        val empty = mockk<Bitmap>(relaxed = true)
        every { empty.width } returns 0
        every { empty.height } returns 8
        val eb = assertThrows(AppException::class.java) { YoloDetector(fb.model).detect(empty) }
        assertEquals("UT-YD-008 B code", ErrorCode.INFERENCE_ERROR, eb.errorCode)
        verify(exactly = 0) { fb.interpreter.run(any(), any()) }
    }

    @Test
    fun `UT-YD-009 RuntimeException 以外（OutOfMemoryError など）は変換せず伝播する`() {
        val f = fixture()
        every { f.interpreter.run(any(), any()) } throws OutOfMemoryError("oom")

        assertThrows(OutOfMemoryError::class.java) { YoloDetector(f.model).detect(bitmap()) }
    }

    @Test
    fun `UT-YD-010 推論に失敗した後も、同じ Detector で次の画像を検出できる`() {
        val f = fixture()
        var call = 0
        every { f.interpreter.run(any(), any()) } answers {
            call++
            if (call == 1) throw IllegalStateException("first fails")
            writeRows(secondArg<ByteBuffer>(), listOf(Row(0.9f, 1)))
        }
        val detector = YoloDetector(f.model)

        val e = assertThrows(AppException::class.java) { detector.detect(bitmap()) }
        assertEquals("UT-YD-010 first", ErrorCode.INFERENCE_ERROR, e.errorCode)

        assertEquals("UT-YD-010 second", listOf(RawDetection(1, 0.9f)), detector.detect(bitmap()))
    }

    @Test
    fun `UT-YD-011 呼び出し元の Bitmap を変更・解放しない`() {
        val f = fixture()
        f.fakeRun(listOf(Row(0.9f, 1)))
        val bmp = bitmap()
        val before = IntArray(64).also { bmp.getPixels(it, 0, 8, 0, 0, 8, 8) }

        YoloDetector(f.model).detect(bmp)

        assertFalse("UT-YD-011 recycled", bmp.isRecycled)
        val after = IntArray(64).also { bmp.getPixels(it, 0, 8, 0, 0, 8, 8) }
        assertArrayEquals("UT-YD-011 pixels", before, after)
    }

    @Test
    fun `UT-YD-012 close は Interpreter を閉じる`() {
        val f1 = fixture()
        val spy1 = spyk(f1.model)
        YoloDetector(spy1).close()
        verify(exactly = 1) { spy1.close() }
        verify(exactly = 1) { f1.interpreter.close() }

        val f2 = fixture()
        val spy2 = spyk(f2.model)
        YoloDetector(spy2).use { }
        verify(exactly = 1) { spy2.close() }
        verify(exactly = 1) { f2.interpreter.close() }
    }

    @Test
    fun `UT-YD-013 config と labels は読み込んだモデルのものを返す`() {
        val f = fixture(config(name = "test-model", version = "1"))
        val detector = YoloDetector(f.model)

        assertEquals("UT-YD-013 displayName", "test-model@1", detector.config.displayName)
        assertEquals("UT-YD-013 labels", listOf("cat", "dog", "bird"), detector.labels)
    }

    @Test
    fun `UT-YD-014 パーサに設定の形式・最大検出数・ラベル数が渡される`() {
        val f = fixture()
        f.fakeRun(null)
        val parsed = listOf(RawDetection(2, 0.77f))
        val parser = mockk<YoloOutputParser>()
        every { parser.parse(any(), any(), any(), any()) } returns parsed

        val r = YoloDetector(f.model, parser).detect(bitmap())

        verify(exactly = 1) { parser.parse(any(), OutputFormat.END2END_XYXY_CONF_CLS, 4, 3) }
        assertEquals("UT-YD-014 result", parsed, r)
    }
}
