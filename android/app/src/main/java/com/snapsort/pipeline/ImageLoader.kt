package com.snapsort.pipeline

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.snapsort.common.AppException
import com.snapsort.common.ErrorCode
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** A decoded, upright bitmap and the time the photo was taken (epoch millis). */
class LoadedImage(
    val bitmap: Bitmap,
    val capturedAtMillis: Long,
)

/**
 * Decodes a photo for inference (detailed-design 2-5 ImageLoader.load):
 * down-samples so the long side stays >= [minLongSide], applies EXIF rotation,
 * and reads `DateTimeOriginal` (falling back to the file's last-modified time).
 */
class ImageLoader(
    private val resolver: ContentResolver,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    fun load(
        uri: Uri,
        mimeType: String,
        lastModifiedMillis: Long,
        minLongSide: Int = DECODE_MIN_LONG_SIDE,
    ): LoadedImage {
        try {
            val exif = readExif(uri)
            val bitmap =
                if (isHeif(mimeType)) {
                    decodeHeif(uri, minLongSide)
                } else {
                    rotate(decodeSampled(uri, minLongSide), exif?.rotationDegrees ?: 0)
                }
            val capturedAt = exif?.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.let(::parseExifTime) ?: lastModifiedMillis
            return LoadedImage(bitmap, capturedAt)
        } catch (e: AppException) {
            throw e
        } catch (e: IOException) {
            throw AppException(ErrorCode.DECODE_ERROR, "cannot read image: ${e.message}", e)
        } catch (e: SecurityException) {
            throw AppException(ErrorCode.DECODE_ERROR, "no permission to read image: ${e.message}", e)
        } catch (e: IllegalArgumentException) {
            throw AppException(ErrorCode.DECODE_ERROR, "cannot decode image: ${e.message}", e)
        } catch (e: OutOfMemoryError) {
            // Caught only here so that one huge photo does not stop the whole run (detailed-design 3-2).
            throw AppException(ErrorCode.DECODE_ERROR, "out of memory while decoding", e)
        }
    }

    private fun decodeSampled(
        uri: Uri,
        minLongSide: Int,
    ): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw AppException(ErrorCode.DECODE_ERROR, "not a decodable image")
        }
        val options =
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize(maxOf(bounds.outWidth, bounds.outHeight), minLongSide)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        return open(uri).use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw AppException(ErrorCode.DECODE_ERROR, "decoder returned null")
    }

    private fun decodeHeif(
        uri: Uri,
        minLongSide: Int,
    ): Bitmap {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            throw AppException(ErrorCode.DECODE_ERROR, "HEIF requires API 28")
        }
        // ImageDecoder applies the orientation stored in the container itself.
        val source = ImageDecoder.createSource(resolver, uri)
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val longSide = maxOf(info.size.width, info.size.height)
            val sample = sampleSize(longSide, minLongSide)
            decoder.setTargetSampleSize(sample)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }

    private fun readExif(uri: Uri): ExifInterface? =
        try {
            open(uri).use { ExifInterface(it) }
        } catch (e: IOException) {
            null // EXIF is optional (PNG etc.)
        }

    private fun rotate(
        bitmap: Bitmap,
        degrees: Int,
    ): Bitmap {
        if (degrees % 360 == 0) return bitmap
        val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    private fun parseExifTime(value: String): Long? =
        try {
            LocalDateTime
                .parse(value.trim(), EXIF_FORMAT)
                .atZone(zone)
                .toInstant()
                .toEpochMilli()
        } catch (e: DateTimeParseException) {
            null
        }

    private fun open(uri: Uri) = resolver.openInputStream(uri) ?: throw IOException("cannot open $uri")

    companion object {
        const val DECODE_MIN_LONG_SIDE = 640
        private val EXIF_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

        fun isHeif(mimeType: String) = mimeType.equals("image/heic", true) || mimeType.equals("image/heif", true)

        /** Largest power of two such that `longSide / sample >= minLongSide` (at least 1). */
        fun sampleSize(
            longSide: Int,
            minLongSide: Int,
        ): Int {
            var sample = 1
            while (longSide / (sample * 2) >= minLongSide) sample *= 2
            return sample
        }
    }
}
