package com.snapsort.upload

import com.snapsort.common.Clock
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.ZoneOffset
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds

/** RetryPolicy, UploadErrorMapper and ObjectMetadata: the pure upload rules. */
class UploadPoliciesTest {
    private class FixedRandom(
        private val value: Double,
    ) : Random() {
        override fun nextBits(bitCount: Int) = 0

        override fun nextDouble() = value
    }

    @Test
    fun `delays are 1s 2s 4s at the jitter extremes`() {
        val low = RetryPolicy(FixedRandom(0.0))
        val high = RetryPolicy(FixedRandom(1.0))
        assertEquals(listOf(800, 1600, 3200).map { it.milliseconds }, (1..3).map(low::delayFor))
        assertEquals(listOf(1200, 2400, 4800).map { it.milliseconds }, (1..3).map(high::delayFor))
        assertEquals(listOf(1000, 2000, 4000).map { it.milliseconds }, (1..3).map(RetryPolicy(FixedRandom(0.5))::delayFor))
    }

    @Test
    fun `four attempts at most`() {
        val p = RetryPolicy()
        assertEquals(4, p.maxAttempts)
        assertTrue(p.canRetry(3))
        assertFalse(p.canRetry(4))
        assertThrows<IllegalArgumentException> { p.delayFor(4) }
        assertThrows<IllegalArgumentException> { p.delayFor(0) }
    }

    @ParameterizedTest
    @CsvSource(
        "ExpiredToken,400,EXPIRED_CREDENTIALS",
        "InvalidAccessKeyId,403,EXPIRED_CREDENTIALS",
        "RequestExpired,400,EXPIRED_CREDENTIALS",
        "AccessDenied,403,FORBIDDEN",
        ",403,FORBIDDEN",
        "NoSuchBucket,404,BUCKET",
        "PermanentRedirect,301,BUCKET",
        ",301,BUCKET",
        "AuthorizationHeaderMalformed,400,BUCKET",
        "SlowDown,503,SERVER",
        "InternalError,500,SERVER",
        ",502,SERVER",
        ",429,SERVER",
        "RequestTimeout,400,SERVER",
        "InvalidArgument,400,UNKNOWN",
        ",,UNKNOWN",
    )
    fun `service errors are sorted by code and status`(
        code: String?,
        status: Int?,
        expected: UploadErrorKind,
    ) {
        assertEquals(expected, UploadErrorMapper.classifyService(code, status))
    }

    @Test
    fun `io errors anywhere in the cause chain are network errors`() {
        assertEquals(UploadErrorKind.NETWORK, UploadErrorMapper.classify(SocketTimeoutException()))
        assertEquals(UploadErrorKind.NETWORK, UploadErrorMapper.classify(RuntimeException("wrapped", IOException("reset"))))
    }

    @Test
    fun `credentials exceptions keep their transient flag`() {
        assertEquals(UploadErrorKind.CREDENTIALS_TRANSIENT, UploadErrorMapper.classify(CredentialsException(true, "throttled")))
        assertEquals(UploadErrorKind.CREDENTIALS_PERMANENT, UploadErrorMapper.classify(CredentialsException(false, "no pool")))
        // A transient Cognito failure caused by an IOException is still a credentials error
        assertEquals(UploadErrorKind.CREDENTIALS_TRANSIENT, UploadErrorMapper.classify(CredentialsException(true, "x", IOException())))
    }

    @Test
    fun `anything else is unknown`() {
        assertEquals(UploadErrorKind.UNKNOWN, UploadErrorMapper.classify(IllegalStateException("?")))
    }

    @Test
    fun `final codes per kind`() {
        assertEquals("UPLOAD_NETWORK_ERROR", UploadErrorKind.NETWORK.finalCode.code)
        assertEquals("UPLOAD_SERVER_ERROR", UploadErrorKind.SERVER.finalCode.code)
        assertEquals("UPLOAD_FORBIDDEN", UploadErrorKind.FORBIDDEN.finalCode.code)
        assertEquals("UPLOAD_BUCKET_ERROR", UploadErrorKind.BUCKET.finalCode.code)
        assertEquals("CREDENTIALS_ERROR", UploadErrorKind.CREDENTIALS_TRANSIENT.finalCode.code)
        assertEquals("UPLOAD_UNKNOWN_ERROR", UploadErrorKind.UNKNOWN.finalCode.code)
    }

    private val tokyo =
        object : Clock {
            override fun nowMillis() = 0L

            override fun zone() = ZoneOffset.ofHours(9)
        }

    @Test
    fun `metadata follows FILE-03`() {
        val m = ObjectMetadata.build("traffic light", 0.91324f, "yolo26n-coco@1", 1_796_433_330_456L, "1.0", tokyo)
        assertEquals(
            mapOf(
                "label" to "traffic_light",
                "confidence" to "0.9132",
                "model" to "yolo26n-coco@1",
                "captured-at" to "2026-12-05T10:15:30+09:00",
                "app-version" to "1.0",
            ),
            m,
        )
    }

    @Test
    fun `unknown with no detections has confidence 0`() {
        assertEquals("0", ObjectMetadata.build("unknown", 0f, "m", 0, "1.0", tokyo)["confidence"])
    }
}
