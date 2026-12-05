package com.snapsort.pipeline

import android.content.ContentResolver
import android.net.Uri
import com.snapsort.common.AppException
import com.snapsort.common.ErrorCode
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.time.ZoneId

/** ImageLoader.load on API 27 (HEIF is rejected below API 28). Case UT-IMG-015. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27], application = android.app.Application::class)
class ImageLoaderLegacySdkTest {
    @After
    fun tearDown() = unmockkAll()

    @Test
    fun `UT-IMG-015 HEIF は API 28 未満では DECODE_ERROR になる`() {
        val uri = Uri.parse("content://snapsort.test/images/heic")
        val resolver = mockk<ContentResolver>()
        every { resolver.openInputStream(uri) } answers { ByteArrayInputStream(ByteArray(64) { it.toByte() }) }

        val e =
            assertThrows(AppException::class.java) {
                ImageLoader(resolver, ZoneId.of("UTC")).load(uri, "image/heic", 1_700_000_000_000L)
            }
        assertEquals("UT-IMG-015 code", ErrorCode.DECODE_ERROR, e.errorCode)
        assertTrue("UT-IMG-015 message '${e.message}'", e.message!!.contains("API 28"))
    }
}
