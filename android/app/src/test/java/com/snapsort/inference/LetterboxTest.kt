package com.snapsort.inference

import android.graphics.Bitmap
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LetterboxTest {
    @After
    fun tearDown() = unmockkAll()

    private val baseColor = argb(200, 100, 50)
    private val pad = 114 / 255f
    private val r = 200 / 255f
    private val g = 100 / 255f
    private val b = 50 / 255f

    private fun argb(
        r: Int,
        g: Int,
        b: Int,
        a: Int = 255,
    ): Int = (a shl 24) or (r shl 16) or (g shl 8) or b

    private fun solid(
        w: Int,
        h: Int,
        color: Int = baseColor,
    ): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.eraseColor(color) }

    private fun floats(buffer: ByteBuffer): FloatArray {
        val dup = buffer.duplicate()
        dup.order(ByteOrder.nativeOrder())
        dup.clear()
        val fb = dup.asFloatBuffer()
        val out = FloatArray(fb.remaining())
        fb.get(out)
        return out
    }

    private fun run(
        size: Int,
        bitmap: Bitmap,
        layout: InputLayout,
    ): Triple<LetterboxInfo, ByteBuffer, FloatArray> {
        val lb = Letterbox(size)
        val buf = lb.newBuffer()
        val info = lb.apply(bitmap, layout, buf)
        return Triple(info, buf, floats(buf))
    }

    /** Reads (R, G, B) at pixel (x, y) from a float array in the given layout. */
    private fun px(
        data: FloatArray,
        layout: InputLayout,
        size: Int,
        x: Int,
        y: Int,
    ): FloatArray {
        val area = size * size
        return when (layout) {
            InputLayout.NHWC -> {
                val i = (y * size + x) * 3
                floatArrayOf(data[i], data[i + 1], data[i + 2])
            }

            InputLayout.NCHW -> {
                val i = y * size + x
                floatArrayOf(data[i], data[area + i], data[2 * area + i])
            }
        }
    }

    private fun assertPx(
        id: String,
        data: FloatArray,
        layout: InputLayout,
        size: Int,
        x: Int,
        y: Int,
        er: Float,
        eg: Float,
        eb: Float,
    ) {
        val p = px(data, layout, size, x, y)
        assertEquals("$id R($x,$y)", er, p[0], 0f)
        assertEquals("$id G($x,$y)", eg, p[1], 0f)
        assertEquals("$id B($x,$y)", eb, p[2], 0f)
    }

    @Test
    fun `UT-LBX-001 newBuffer は 1 テンソル分の容量のダイレクトバッファを返す`() {
        for ((size, cap) in listOf(640 to 4_915_200, 8 to 768)) {
            val buf = Letterbox(size).newBuffer()
            assertEquals("UT-LBX-001 capacity size=$size", cap, buf.capacity())
            assertTrue("UT-LBX-001 isDirect size=$size", buf.isDirect)
            assertEquals("UT-LBX-001 order size=$size", ByteOrder.nativeOrder(), buf.order())
        }
    }

    @Test
    fun `UT-LBX-002 640x480 の画像は縦横比を保って上下に余白を付ける`() {
        val (info, _, _) = run(640, solid(640, 480), InputLayout.NCHW)
        assertEquals("UT-LBX-002 scale", 1.0f, info.scale, 0f)
        assertEquals("UT-LBX-002 padX", 0, info.padX)
        assertEquals("UT-LBX-002 padY", 80, info.padY)
        assertEquals("UT-LBX-002 scaledWidth", 640, info.scaledWidth)
        assertEquals("UT-LBX-002 scaledHeight", 480, info.scaledHeight)
    }

    @Test
    fun `UT-LBX-003 縦長画像は左右に余白を付ける`() {
        val (info, _, _) = run(64, solid(96, 192), InputLayout.NHWC)
        assertEquals("UT-LBX-003 scale", 64f / 192f, info.scale, 1e-6f)
        assertEquals("UT-LBX-003 scaledWidth", 32, info.scaledWidth)
        assertEquals("UT-LBX-003 scaledHeight", 64, info.scaledHeight)
        assertEquals("UT-LBX-003 padX", 16, info.padX)
        assertEquals("UT-LBX-003 padY", 0, info.padY)
    }

    @Test
    fun `UT-LBX-004 画像が大きい場合は縮小し、小さい場合は拡大する`() {
        val (a, _, _) = run(64, solid(128, 64), InputLayout.NCHW)
        assertEquals("UT-LBX-004 A scale", 0.5f, a.scale, 0f)
        assertEquals("UT-LBX-004 A scaledWidth", 64, a.scaledWidth)
        assertEquals("UT-LBX-004 A scaledHeight", 32, a.scaledHeight)
        assertEquals("UT-LBX-004 A padX", 0, a.padX)
        assertEquals("UT-LBX-004 A padY", 16, a.padY)

        val (bInfo, _, _) = run(8, solid(2, 1), InputLayout.NCHW)
        assertEquals("UT-LBX-004 B scale", 4f, bInfo.scale, 0f)
        assertEquals("UT-LBX-004 B scaledWidth", 8, bInfo.scaledWidth)
        assertEquals("UT-LBX-004 B scaledHeight", 4, bInfo.scaledHeight)
        assertEquals("UT-LBX-004 B padX", 0, bInfo.padX)
        assertEquals("UT-LBX-004 B padY", 2, bInfo.padY)
    }

    @Test
    fun `UT-LBX-005 正方形で size と同寸の画像は余白なし・拡縮なしで入力 Bitmap を壊さない`() {
        val bitmap = solid(8, 8)
        val (info, _, data) = run(8, bitmap, InputLayout.NCHW)
        assertEquals("UT-LBX-005 scale", 1f, info.scale, 0f)
        assertEquals("UT-LBX-005 padX", 0, info.padX)
        assertEquals("UT-LBX-005 padY", 0, info.padY)
        assertEquals("UT-LBX-005 scaledWidth", 8, info.scaledWidth)
        assertEquals("UT-LBX-005 scaledHeight", 8, info.scaledHeight)
        assertFalse("UT-LBX-005 isRecycled", bitmap.isRecycled)
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                assertPx("UT-LBX-005", data, InputLayout.NCHW, 8, x, y, r, g, b)
            }
        }
    }

    @Test
    fun `UT-LBX-006 余白の幅が奇数のとき上側が小さく下側が大きくなる`() {
        val (info, _, data) = run(8, solid(8, 3), InputLayout.NHWC)
        assertEquals("UT-LBX-006 padY", 2, info.padY)
        assertEquals("UT-LBX-006 scaledHeight", 3, info.scaledHeight)
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                val isImage = y in 2..4
                if (isImage) {
                    assertPx("UT-LBX-006 image", data, InputLayout.NHWC, 8, x, y, r, g, b)
                } else {
                    assertPx("UT-LBX-006 pad", data, InputLayout.NHWC, 8, x, y, pad, pad, pad)
                }
            }
        }
    }

    @Test
    fun `UT-LBX-007 極端な縦横比でも短辺は最小 1 画素になる`() {
        val (wide, _, _) = run(64, solid(1000, 1), InputLayout.NHWC)
        assertEquals("UT-LBX-007 wide scaledWidth", 64, wide.scaledWidth)
        assertEquals("UT-LBX-007 wide scaledHeight", 1, wide.scaledHeight)
        assertEquals("UT-LBX-007 wide padX", 0, wide.padX)
        assertEquals("UT-LBX-007 wide padY", 31, wide.padY)

        val (tall, _, _) = run(64, solid(1, 1000), InputLayout.NHWC)
        assertEquals("UT-LBX-007 tall scaledWidth", 1, tall.scaledWidth)
        assertEquals("UT-LBX-007 tall scaledHeight", 64, tall.scaledHeight)
        assertEquals("UT-LBX-007 tall padX", 31, tall.padX)
        assertEquals("UT-LBX-007 tall padY", 0, tall.padY)
    }

    @Test
    fun `UT-LBX-008 NHWC 余白は 114 255 で、画像領域は基準色になる`() {
        val (info, _, data) = run(8, solid(8, 4), InputLayout.NHWC)
        assertEquals("UT-LBX-008 padY", 2, info.padY)
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                if (y in 2..5) {
                    assertPx("UT-LBX-008 image", data, InputLayout.NHWC, 8, x, y, r, g, b)
                } else {
                    assertPx("UT-LBX-008 pad", data, InputLayout.NHWC, 8, x, y, pad, pad, pad)
                }
            }
        }
    }

    @Test
    fun `UT-LBX-009 NCHW 余白は 114 255 で、画像領域は基準色になる`() {
        val (_, _, a) = run(8, solid(8, 4), InputLayout.NCHW)
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                if (y in 2..5) {
                    assertPx("UT-LBX-009 A image", a, InputLayout.NCHW, 8, x, y, r, g, b)
                } else {
                    assertPx("UT-LBX-009 A pad", a, InputLayout.NCHW, 8, x, y, pad, pad, pad)
                }
            }
        }
        val (infoB, _, bData) = run(8, solid(4, 8), InputLayout.NCHW)
        assertEquals("UT-LBX-009 B padX", 2, infoB.padX)
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                if (x in 2..5) {
                    assertPx("UT-LBX-009 B image", bData, InputLayout.NCHW, 8, x, y, r, g, b)
                } else {
                    assertPx("UT-LBX-009 B pad", bData, InputLayout.NCHW, 8, x, y, pad, pad, pad)
                }
            }
        }
    }

    private fun fourColorBitmap(): Bitmap {
        val bmp = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        bmp.setPixel(0, 0, argb(255, 0, 0))
        bmp.setPixel(1, 0, argb(0, 255, 0))
        bmp.setPixel(0, 1, argb(0, 0, 255))
        bmp.setPixel(1, 1, argb(10, 20, 30))
        return bmp
    }

    @Test
    fun `UT-LBX-010 NHWC の並びは画素ごとに R, G, B が連続する`() {
        val (_, _, data) = run(2, fourColorBitmap(), InputLayout.NHWC)
        val expected =
            floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 10 / 255f, 20 / 255f, 30 / 255f)
        assertEquals("UT-LBX-010 length", 12, data.size)
        assertArrayEquals("UT-LBX-010", expected, data, 0f)
    }

    @Test
    fun `UT-LBX-011 NCHW の並びは R 平面・G 平面・B 平面の順になる`() {
        val (_, _, data) = run(2, fourColorBitmap(), InputLayout.NCHW)
        val expected =
            floatArrayOf(1f, 0f, 0f, 10 / 255f, 0f, 1f, 0f, 20 / 255f, 0f, 0f, 1f, 30 / 255f)
        assertEquals("UT-LBX-011 length", 12, data.size)
        assertArrayEquals("UT-LBX-011", expected, data, 0f)
    }

    @Test
    fun `UT-LBX-012 値域は 0 から 1 で、0 は 0f、255 は 1f になる`() {
        val bmp = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        bmp.setPixel(0, 0, argb(0, 0, 0))
        bmp.setPixel(1, 0, argb(255, 255, 255))
        bmp.setPixel(0, 1, argb(0, 0, 0, 128))
        bmp.setPixel(1, 1, argb(255, 255, 255, 128))
        val (_, _, data) = run(2, bmp, InputLayout.NHWC)
        val expected = floatArrayOf(0f, 0f, 0f, 1f, 1f, 1f, 0f, 0f, 0f, 1f, 1f, 1f)
        assertArrayEquals("UT-LBX-012", expected, data, 0f)
        for (v in data) assertTrue("UT-LBX-012 range $v", v in 0f..1f)
    }

    @Test
    fun `UT-LBX-013 PAD_VALUE と余白の実値は 114 と 114 255 である`() {
        assertEquals("UT-LBX-013 PAD_VALUE", 114, Letterbox.PAD_VALUE)
        val (_, _, data) = run(8, solid(8, 4), InputLayout.NHWC)
        assertEquals("UT-LBX-013 pad element", 114 / 255f, data[0], 0f)
    }

    @Test
    fun `UT-LBX-014 apply 後のバッファ位置は 0 に戻る`() {
        for (layout in InputLayout.entries) {
            val (_, buf, _) = run(8, solid(8, 4), layout)
            assertEquals("UT-LBX-014 position $layout", 0, buf.position())
            assertEquals("UT-LBX-014 limit $layout", buf.capacity(), buf.limit())
            assertEquals("UT-LBX-014 capacity $layout", 768, buf.capacity())
        }
    }

    @Test
    fun `UT-LBX-015 バッファを再利用しても前回の画像が残らない`() {
        val lb = Letterbox(8)
        val buf = lb.newBuffer()
        lb.apply(solid(8, 8, argb(255, 255, 255)), InputLayout.NHWC, buf)
        lb.apply(solid(8, 4, argb(0, 0, 0)), InputLayout.NHWC, buf)
        val reused = floats(buf)
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                if (y in 2..5) {
                    assertPx("UT-LBX-015 image", reused, InputLayout.NHWC, 8, x, y, 0f, 0f, 0f)
                } else {
                    assertPx("UT-LBX-015 pad", reused, InputLayout.NHWC, 8, x, y, pad, pad, pad)
                }
            }
        }
        val (_, _, fresh) = run(8, solid(8, 4, argb(0, 0, 0)), InputLayout.NHWC)
        assertArrayEquals("UT-LBX-015 same as fresh", fresh, reused, 0f)
    }

    @Test
    fun `UT-LBX-016 同じ入力から同じ出力が得られる`() {
        fun gradient(): Bitmap {
            val bmp = Bitmap.createBitmap(128, 64, Bitmap.Config.ARGB_8888)
            val px = IntArray(128 * 64) { i -> argb(i % 128 * 2, i / 128 * 4, (i * 7) % 256) }
            bmp.setPixels(px, 0, 128, 0, 0, 128, 64)
            return bmp
        }
        for (layout in InputLayout.entries) {
            val bmp = gradient()
            val (i1, _, d1) = run(64, bmp, layout)
            val (i2, _, d2) = run(64, bmp, layout)
            assertEquals("UT-LBX-016 info $layout", i1, i2)
            assertArrayEquals("UT-LBX-016 data $layout", d1, d2, 0f)
        }
    }

    @Test
    fun `UT-LBX-017 縮小して処理しても入力 Bitmap は変更されず recycle されない`() {
        val bmp = Bitmap.createBitmap(16, 8, Bitmap.Config.ARGB_8888)
        val src = IntArray(16 * 8) { i -> argb(i % 256, (i * 3) % 256, (i * 5) % 256) }
        bmp.setPixels(src, 0, 16, 0, 0, 16, 8)
        val before = IntArray(16 * 8)
        bmp.getPixels(before, 0, 16, 0, 0, 16, 8)

        run(8, bmp, InputLayout.NCHW)

        assertFalse("UT-LBX-017 isRecycled", bmp.isRecycled)
        assertEquals("UT-LBX-017 width", 16, bmp.width)
        assertEquals("UT-LBX-017 height", 8, bmp.height)
        val after = IntArray(16 * 8)
        bmp.getPixels(after, 0, 16, 0, 0, 16, 8)
        assertArrayEquals("UT-LBX-017 pixels", before, after)
    }

    @Test
    fun `UT-LBX-018 容量が不足するバッファは IllegalArgumentException`() {
        val lb = Letterbox(8)
        val e =
            assertThrows(IllegalArgumentException::class.java) {
                lb.apply(solid(8, 8), InputLayout.NHWC, ByteBuffer.allocateDirect(767))
            }
        assertTrue("UT-LBX-018 message '${e.message}'", e.message!!.contains("buffer too small"))
        lb.apply(solid(8, 8), InputLayout.NHWC, ByteBuffer.allocateDirect(768).order(ByteOrder.nativeOrder()))
        lb.apply(solid(8, 8), InputLayout.NHWC, ByteBuffer.allocateDirect(1024).order(ByteOrder.nativeOrder()))
    }

    @Test
    fun `UT-LBX-019 幅または高さが 0 の Bitmap は IllegalArgumentException`() {
        for ((w, h) in listOf(0 to 10, 10 to 0, 0 to 0)) {
            val bmp = mockk<Bitmap>(relaxed = true)
            every { bmp.width } returns w
            every { bmp.height } returns h
            val lb = Letterbox(8)
            val buf = lb.newBuffer()
            val sentinel = 0.123f
            buf.order(ByteOrder.nativeOrder())
            val fb = buf.asFloatBuffer()
            for (i in 0 until fb.capacity()) fb.put(i, sentinel)

            val e = assertThrows(IllegalArgumentException::class.java) { lb.apply(bmp, InputLayout.NHWC, buf) }
            assertTrue("UT-LBX-019 message '${e.message}' ($w x $h)", e.message!!.contains("empty bitmap"))
            val after = floats(buf)
            for (v in after) assertEquals("UT-LBX-019 buffer untouched ($w x $h)", sentinel, v, 0f)
        }
    }
}
