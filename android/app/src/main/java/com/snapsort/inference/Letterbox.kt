package com.snapsort.inference

import android.graphics.Bitmap
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min
import kotlin.math.roundToInt

/** Geometry of a letterbox transform (kept for future bbox use and for tests). */
data class LetterboxInfo(
    val scale: Float,
    val padX: Int,
    val padY: Int,
    val scaledWidth: Int,
    val scaledHeight: Int,
)

/**
 * Resizes a bitmap into a `size x size` canvas keeping the aspect ratio, pads with 114/255,
 * and writes RGB float32 values in 0..1 into [buffer] using the requested [InputLayout].
 */
class Letterbox(
    private val size: Int,
) {
    private val pixels = IntArray(size * size)

    /** Allocates a buffer that fits one input tensor. */
    fun newBuffer(): ByteBuffer = ByteBuffer.allocateDirect(size * size * CHANNELS * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())

    fun apply(
        bitmap: Bitmap,
        layout: InputLayout,
        buffer: ByteBuffer,
    ): LetterboxInfo {
        require(bitmap.width > 0 && bitmap.height > 0) { "empty bitmap" }
        require(buffer.capacity() >= size * size * CHANNELS * Float.SIZE_BYTES) { "buffer too small" }

        val scale = min(size.toFloat() / bitmap.width, size.toFloat() / bitmap.height)
        val sw = (bitmap.width * scale).roundToInt().coerceIn(1, size)
        val sh = (bitmap.height * scale).roundToInt().coerceIn(1, size)
        val padX = (size - sw) / 2
        val padY = (size - sh) / 2

        val scaled = if (sw == bitmap.width && sh == bitmap.height) bitmap else Bitmap.createScaledBitmap(bitmap, sw, sh, true)
        try {
            pixels.fill(PAD_PIXEL)
            scaled.getPixels(pixels, padY * size + padX, size, 0, 0, sw, sh)
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }

        buffer.rewind()
        val floats = buffer.asFloatBuffer()
        val area = size * size
        when (layout) {
            InputLayout.NHWC -> {
                for (i in 0 until area) {
                    val p = pixels[i]
                    floats.put(((p shr 16) and 0xFF) / 255f)
                    floats.put(((p shr 8) and 0xFF) / 255f)
                    floats.put((p and 0xFF) / 255f)
                }
            }

            InputLayout.NCHW -> {
                for (i in 0 until area) floats.put(i, ((pixels[i] shr 16) and 0xFF) / 255f)
                for (i in 0 until area) floats.put(area + i, ((pixels[i] shr 8) and 0xFF) / 255f)
                for (i in 0 until area) floats.put(2 * area + i, (pixels[i] and 0xFF) / 255f)
            }
        }
        buffer.rewind()
        return LetterboxInfo(scale, padX, padY, sw, sh)
    }

    companion object {
        const val PAD_VALUE = 114
        private const val PAD_PIXEL = (0xFF shl 24) or (PAD_VALUE shl 16) or (PAD_VALUE shl 8) or PAD_VALUE
        private const val CHANNELS = 3
    }
}
