package com.snapsort.pipeline

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.snapsort.common.AppException
import com.snapsort.common.ErrorCode
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Random

/** ImageLoader.load (API 34). Cases UT-IMG-006..014, 016..021. UT-IMG-015 is in ImageLoaderLegacySdkTest. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageLoaderTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @After
    fun tearDown() = unmockkAll()

    private val uri: Uri = Uri.parse("content://snapsort.test/images/1")
    private val lastModified = 1_700_000_000_000L
    private val tokyo = ZoneId.of("Asia/Tokyo")
    private val utc = ZoneId.of("UTC")
    private val exifDate = "2026:12:05 10:15:30"

    private fun epoch(zone: ZoneId): Long = ZonedDateTime.of(2026, 12, 5, 10, 15, 30, 0, zone).toInstant().toEpochMilli()

    private fun encode(
        bitmap: Bitmap,
        format: Bitmap.CompressFormat,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        check(bitmap.compress(format, 95, out)) { "compress failed" }
        return out.toByteArray()
    }

    private fun solidJpeg(
        w: Int,
        h: Int,
        color: Int = Color.rgb(30, 120, 200),
    ): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        return encode(bmp, Bitmap.CompressFormat.JPEG)
    }

    /** Blue image with a red 40x40 block in the top-left corner. */
    private fun redCornerJpeg(
        w: Int = 320,
        h: Int = 240,
    ): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.BLUE)
        val red = IntArray(40 * 40) { Color.RED }
        bmp.setPixels(red, 0, 40, 0, 0, 40, 40)
        return encode(bmp, Bitmap.CompressFormat.JPEG)
    }

    private fun withExif(
        jpeg: ByteArray,
        dateTimeOriginal: String? = null,
        orientation: Int? = null,
    ): ByteArray {
        val file = tmp.newFile()
        file.writeBytes(jpeg)
        val exif = ExifInterface(file.absolutePath)
        if (dateTimeOriginal != null) exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, dateTimeOriginal)
        if (orientation != null) exif.setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
        exif.saveAttributes()
        return file.readBytes()
    }

    /** Replaces the ASCII bytes [from] with [to] (same length) so values that ExifInterface would reject can be embedded. */
    private fun patchAscii(
        bytes: ByteArray,
        from: String,
        to: String,
    ): ByteArray {
        require(from.length == to.length) { "patch must keep length" }
        val needle = from.toByteArray(Charsets.US_ASCII)
        val replacement = to.toByteArray(Charsets.US_ASCII)
        var idx = -1
        outer@ for (i in 0..bytes.size - needle.size) {
            for (j in needle.indices) if (bytes[i + j] != needle[j]) continue@outer
            idx = i
            break
        }
        check(idx >= 0) { "'$from' not found in generated EXIF" }
        val out = bytes.copyOf()
        replacement.copyInto(out, idx)
        return out
    }

    /**
     * Inserts a minimal big-endian EXIF APP1 segment (IFD0 -> ExifIFD -> DateTimeOriginal) right after SOI,
     * storing [value] verbatim (ASCII, NUL-terminated) so that values ExifInterface refuses to write can be tested.
     */
    private fun withRawDateTimeOriginal(
        jpeg: ByteArray,
        value: String,
    ): ByteArray {
        val ascii = value.toByteArray(Charsets.US_ASCII) + 0.toByte()
        val tiff = ByteArrayOutputStream()
        val t = java.io.DataOutputStream(tiff)
        t.writeBytes("MM")
        t.writeShort(0x002A)
        t.writeInt(8) // IFD0 offset
        // IFD0: one entry -> ExifIFD pointer (tag 0x8769, LONG, count 1, offset 26)
        t.writeShort(1)
        t.writeShort(0x8769)
        t.writeShort(4)
        t.writeInt(1)
        t.writeInt(26)
        t.writeInt(0) // next IFD
        // ExifIFD at offset 26: one entry DateTimeOriginal (0x9003, ASCII, count n, value offset 44)
        t.writeShort(1)
        t.writeShort(0x9003)
        t.writeShort(2)
        t.writeInt(ascii.size)
        t.writeInt(44)
        t.writeInt(0) // next IFD
        t.write(ascii) // value at offset 44
        t.flush()
        val tiffBytes = tiff.toByteArray()
        check(tiffBytes.size == 44 + ascii.size) { "unexpected TIFF layout: ${tiffBytes.size}" }

        val payload = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + tiffBytes
        val segment = ByteArrayOutputStream()
        val s = java.io.DataOutputStream(segment)
        s.writeByte(0xFF)
        s.writeByte(0xE1)
        s.writeShort(payload.size + 2)
        s.write(payload)
        s.flush()

        check(jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte()) { "not a JPEG" }
        return jpeg.copyOfRange(0, 2) + segment.toByteArray() + jpeg.copyOfRange(2, jpeg.size)
    }

    private fun resolverFor(bytes: ByteArray): ContentResolver {
        val resolver = mockk<ContentResolver>()
        every { resolver.openInputStream(uri) } answers { ByteArrayInputStream(bytes) }
        return resolver
    }

    private fun loader(
        bytes: ByteArray,
        zone: ZoneId = utc,
    ) = ImageLoader(resolverFor(bytes), zone)

    private fun isRed(p: Int) = Color.red(p) > 150 && Color.green(p) < 100 && Color.blue(p) < 100

    private fun isBlue(p: Int) = Color.blue(p) > 150 && Color.red(p) < 100 && Color.green(p) < 100

    private fun load(
        l: ImageLoader,
        mime: String = "image/jpeg",
        minLongSide: Int = ImageLoader.DECODE_MIN_LONG_SIDE,
    ) = l.load(uri, mime, lastModified, minLongSide)

    @Test
    fun `UT-IMG-006 EXIF のない JPEG を読み込み、撮影日時は lastModified になる`() {
        val result = load(loader(solidJpeg(320, 240)))
        assertEquals("UT-IMG-006 width", 320, result.bitmap.width)
        assertEquals("UT-IMG-006 height", 240, result.bitmap.height)
        assertEquals("UT-IMG-006 capturedAt", lastModified, result.capturedAtMillis)
    }

    @Test
    fun `UT-IMG-007 DateTimeOriginal を端末のタイムゾーンで解釈して撮影日時にする`() {
        val bytes = withExif(solidJpeg(320, 240), dateTimeOriginal = exifDate)
        val t = load(loader(bytes, tokyo)).capturedAtMillis
        val u = load(loader(bytes, utc)).capturedAtMillis
        assertEquals("UT-IMG-007 tokyo", epoch(tokyo), t)
        assertEquals("UT-IMG-007 utc", epoch(utc), u)
        assertEquals("UT-IMG-007 diff", 32_400_000L, u - t)
    }

    @Test
    fun `UT-IMG-008 不正な形式・空の DateTimeOriginal は lastModified にフォールバックする`() {
        val base = withExif(solidJpeg(320, 240), dateTimeOriginal = exifDate)
        val invalids =
            listOf(
                "2026-12-05 10:15:30",
                "2026:13:05 10:15:30",
                "2026:12:32 10:15:30",
                "2026:12:05 25:00:00",
                "abc",
                "",
            )
        for (invalid in invalids) {
            // ExifInterface.setAttribute rejects/normalises some of these, so patch the stored bytes directly.
            val bytes = patchAscii(base, exifDate, invalid.padEnd(exifDate.length, ' '))
            val result = load(loader(bytes, utc))
            assertEquals("UT-IMG-008 value='$invalid'", lastModified, result.capturedAtMillis)
        }
    }

    @Test
    fun `UT-IMG-009 DateTimeOriginal の前後の空白を無視する`() {
        // ExifInterface.setAttribute rejects values with surrounding spaces, so build the APP1 (EXIF) segment by hand
        // with an ASCII DateTimeOriginal of 21 chars + NUL (count = 22).
        val bytes = withRawDateTimeOriginal(solidJpeg(320, 240), " $exifDate ")
        val result = load(loader(bytes, utc))
        assertEquals("UT-IMG-009", epoch(utc), result.capturedAtMillis)
    }

    @Test
    fun `UT-IMG-010 EXIF の向きに応じて回転する（90 度・180 度・270 度）`() {
        val src = redCornerJpeg()
        val cases = listOf<Int?>(1, 3, 6, 8, null)
        for (orientation in cases) {
            val bytes = withExif(src, orientation = orientation)
            val bmp = load(loader(bytes)).bitmap
            val id = "UT-IMG-010 orientation=$orientation"
            val swapped = orientation == 6 || orientation == 8
            assertEquals("$id width", if (swapped) 240 else 320, bmp.width)
            assertEquals("$id height", if (swapped) 320 else 240, bmp.height)
            val inset = 10
            when (orientation) {
                3 -> {
                    assertTrue("$id red at bottom-right", isRed(bmp.getPixel(bmp.width - 1 - inset, bmp.height - 1 - inset)))
                    assertTrue("$id blue at top-left", isBlue(bmp.getPixel(inset, inset)))
                }

                6 -> {
                    assertTrue("$id red at top-right", isRed(bmp.getPixel(bmp.width - 1 - inset, inset)))
                    assertTrue("$id blue at top-left", isBlue(bmp.getPixel(inset, inset)))
                }

                8 -> {
                    assertTrue("$id red at bottom-left", isRed(bmp.getPixel(inset, bmp.height - 1 - inset)))
                    assertTrue("$id blue at top-left", isBlue(bmp.getPixel(inset, inset)))
                }

                else -> {
                    assertTrue("$id red at top-left", isRed(bmp.getPixel(inset, inset)))
                }
            }
        }
    }

    @Test
    fun `UT-IMG-011 長辺が大きい画像は縮小デコードし、長辺は 640 以上を保つ`() {
        val cases =
            listOf(
                Triple(4000, 3000, 1000 to 750),
                Triple(1280, 720, 640 to 360),
                Triple(1279, 720, 1279 to 720),
                Triple(640, 480, 640 to 480),
                Triple(639, 479, 639 to 479),
                Triple(100, 50, 100 to 50),
            )
        for ((w, h, expected) in cases) {
            val bmp = load(loader(solidJpeg(w, h))).bitmap
            assertEquals("UT-IMG-011 ${w}x$h width", expected.first, bmp.width)
            assertEquals("UT-IMG-011 ${w}x$h height", expected.second, bmp.height)
        }
    }

    @Test
    fun `UT-IMG-012 minLongSide を指定するとその値で縮小する`() {
        val bytes = solidJpeg(2000, 1000)
        val small = load(loader(bytes), minLongSide = 200).bitmap
        assertEquals("UT-IMG-012 200 width", 250, small.width)
        assertEquals("UT-IMG-012 200 height", 125, small.height)
        val normal = load(loader(bytes), minLongSide = 640).bitmap
        assertEquals("UT-IMG-012 640 width", 1000, normal.width)
        assertEquals("UT-IMG-012 640 height", 500, normal.height)
    }

    @Test
    fun `UT-IMG-013 PNG（EXIF なし）を読み込める`() {
        val bmp = Bitmap.createBitmap(100, 50, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.GREEN)
        val result = load(loader(encode(bmp, Bitmap.CompressFormat.PNG)), mime = "image/png")
        assertEquals("UT-IMG-013 width", 100, result.bitmap.width)
        assertEquals("UT-IMG-013 height", 50, result.bitmap.height)
        assertEquals("UT-IMG-013 capturedAt", lastModified, result.capturedAtMillis)
    }

    @Test
    fun `UT-IMG-014 HEIF 以外の MIME は通常のデコード経路を通る`() {
        val bytes = solidJpeg(320, 240)
        for (mime in listOf("image/jpeg", "IMAGE/JPEG", "application/octet-stream")) {
            val result = load(loader(bytes), mime = mime)
            assertEquals("UT-IMG-014 $mime width", 320, result.bitmap.width)
            assertEquals("UT-IMG-014 $mime height", 240, result.bitmap.height)
        }
    }

    @Test
    fun `UT-IMG-016 画像でないバイト列は DECODE_ERROR`() {
        val random = ByteArray(1024).also { Random(42).nextBytes(it) }
        val inputs =
            listOf(
                ByteArray(0),
                "not an image".toByteArray(),
                byteArrayOf(0xFF.toByte(), 0xD8.toByte()),
                random,
            )
        inputs.forEachIndexed { i, bytes ->
            val e = assertThrows(AppException::class.java) { load(loader(bytes)) }
            assertEquals("UT-IMG-016 input#$i", ErrorCode.DECODE_ERROR, e.errorCode)
        }
    }

    @Test
    fun `UT-IMG-017 ストリームを開けない場合は DECODE_ERROR`() {
        val nullResolver = mockk<ContentResolver>()
        every { nullResolver.openInputStream(uri) } returns null
        val a = assertThrows(AppException::class.java) { load(ImageLoader(nullResolver, utc)) }
        assertEquals("UT-IMG-017 null code", ErrorCode.DECODE_ERROR, a.errorCode)
        assertTrue("UT-IMG-017 null message '${a.message}'", a.message!!.contains("cannot read image"))

        val original = FileNotFoundException("gone")
        val throwing = mockk<ContentResolver>()
        every { throwing.openInputStream(uri) } throws original
        val b = assertThrows(AppException::class.java) { load(ImageLoader(throwing, utc)) }
        assertEquals("UT-IMG-017 fnf code", ErrorCode.DECODE_ERROR, b.errorCode)
        assertTrue("UT-IMG-017 fnf message '${b.message}'", b.message!!.contains("cannot read image"))
        assertTrue("UT-IMG-017 fnf cause is IOException", b.cause is IOException)
        assertSame("UT-IMG-017 fnf cause identity", original, b.cause)
    }

    @Test
    fun `UT-IMG-018 読み取り権限がない場合は DECODE_ERROR`() {
        val denied = SecurityException("denied")
        val resolver = mockk<ContentResolver>()
        every { resolver.openInputStream(uri) } throws denied
        val e = assertThrows(AppException::class.java) { load(ImageLoader(resolver, utc)) }
        assertEquals("UT-IMG-018 code", ErrorCode.DECODE_ERROR, e.errorCode)
        assertTrue("UT-IMG-018 cause", e.cause is SecurityException)
        assertTrue("UT-IMG-018 message '${e.message}'", e.message!!.contains("no permission"))
    }

    @Test
    fun `UT-IMG-019 デコード中の OutOfMemoryError は DECODE_ERROR になる`() {
        val bytes = solidJpeg(320, 240)
        val resolver = mockk<ContentResolver>()
        var calls = 0
        // calls: 1 = EXIF read, 2 = bounds decode, 3 = real decode (throws OOM)
        every { resolver.openInputStream(uri) } answers {
            calls++
            if (calls >= 3) throw OutOfMemoryError("oom")
            ByteArrayInputStream(bytes)
        }
        val e = assertThrows(AppException::class.java) { load(ImageLoader(resolver, utc)) }
        assertEquals("UT-IMG-019 code", ErrorCode.DECODE_ERROR, e.errorCode)
        assertTrue("UT-IMG-019 cause", e.cause is OutOfMemoryError)
        assertTrue("UT-IMG-019 message '${e.message}'", e.message!!.contains("out of memory"))
    }

    @Test
    fun `UT-IMG-020 内部で発生した AppException は包み直さずそのまま送出する`() {
        val e = assertThrows(AppException::class.java) { load(loader("not an image".toByteArray())) }
        assertNull("UT-IMG-020 cause", e.cause)
        assertEquals("UT-IMG-020 code", ErrorCode.DECODE_ERROR, e.errorCode)
        assertEquals("UT-IMG-020 message", "not a decodable image", e.message)
    }

    @Test
    fun `UT-IMG-021 同じ入力で繰り返し読み込んでも同じ結果になる`() {
        val bytes = withExif(solidJpeg(800, 600), dateTimeOriginal = exifDate)
        val l = loader(bytes, tokyo)
        val first = load(l)
        val second = load(l)
        assertEquals("UT-IMG-021 width", first.bitmap.width, second.bitmap.width)
        assertEquals("UT-IMG-021 height", first.bitmap.height, second.bitmap.height)
        assertEquals("UT-IMG-021 capturedAt", first.capturedAtMillis, second.capturedAtMillis)
    }
}
