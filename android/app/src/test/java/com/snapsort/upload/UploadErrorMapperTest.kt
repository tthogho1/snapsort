package com.snapsort.upload

import aws.sdk.kotlin.services.s3.model.S3Exception
import aws.smithy.kotlin.runtime.InternalApi
import aws.smithy.kotlin.runtime.ServiceErrorMetadata
import aws.smithy.kotlin.runtime.http.HttpStatusCode
import aws.smithy.kotlin.runtime.http.response.HttpResponse
import com.snapsort.common.ErrorCode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import com.snapsort.upload.UploadErrorKind as K

/** docs/tests/unit/upload-error-mapper.md */
class UploadErrorMapperTest {
    /** A real SDK ServiceException subclass; [status] / [code] are optional like in a real response. */
    @OptIn(InternalApi::class)
    private fun service(
        code: String?,
        status: Int?,
        cause: Throwable? = null,
    ) = S3Exception("error from S3", cause).apply {
        if (code != null) sdkErrorMetadata.attributes[ServiceErrorMetadata.ErrorCode] = code
        if (status != null) {
            sdkErrorMetadata.attributes[ServiceErrorMetadata.ProtocolResponse] = HttpResponse(HttpStatusCode.fromValue(status))
        }
    }

    private val expiredCodes = listOf("ExpiredToken", "InvalidAccessKeyId", "TokenRefreshRequired", "RequestExpired", "InvalidToken")
    private val bucketCodes =
        listOf("NoSuchBucket", "PermanentRedirect", "AuthorizationHeaderMalformed", "IllegalLocationConstraintException")
    private val serverCodes =
        listOf("SlowDown", "RequestTimeout", "InternalError", "ServiceUnavailable", "Throttling", "ThrottlingException")

    @Test
    fun `UT-ERRMAP-001 期限切れのコードは EXPIRED_CREDENTIALS`() {
        for (code in expiredCodes) {
            for (status in listOf(null, 400, 403)) {
                assertEquals(K.EXPIRED_CREDENTIALS, UploadErrorMapper.classifyService(code, status), "UT-ERRMAP-001 $code $status")
            }
        }
    }

    @Test
    fun `UT-ERRMAP-002 バケットのコードと 301 は BUCKET`() {
        for ((code, status) in bucketCodes.zip(listOf(404, 301, 400, null))) {
            assertEquals(K.BUCKET, UploadErrorMapper.classifyService(code, status), "UT-ERRMAP-002 $code $status")
        }
        assertEquals(K.BUCKET, UploadErrorMapper.classifyService(null, 301), "UT-ERRMAP-002 301")
        assertEquals(K.BUCKET, UploadErrorMapper.classifyService("SomethingElse", 301), "UT-ERRMAP-002 other 301")
    }

    @Test
    fun `UT-ERRMAP-003 AccessDenied と 403 は FORBIDDEN`() {
        val cases = listOf("AccessDenied" to 403, "AccessDenied" to null, null to 403, "SignatureDoesNotMatch" to 403)
        for ((code, status) in cases) {
            assertEquals(K.FORBIDDEN, UploadErrorMapper.classifyService(code, status), "UT-ERRMAP-003 $code $status")
        }
    }

    @Test
    fun `UT-ERRMAP-004 スロットリング サーバーエラーは SERVER`() {
        for (code in serverCodes) {
            for (status in listOf(503, null)) {
                assertEquals(K.SERVER, UploadErrorMapper.classifyService(code, status), "UT-ERRMAP-004 $code $status")
            }
        }
        for (status in listOf(429, 500, 502, 503, 504, 599)) {
            assertEquals(K.SERVER, UploadErrorMapper.classifyService(null, status), "UT-ERRMAP-004 status $status")
        }
    }

    @Test
    fun `UT-ERRMAP-005 ステータスの境界と判定できないものは UNKNOWN`() {
        val unknown =
            listOf(
                null to 499,
                null to 400,
                null to 404,
                "MalformedXML" to 400,
                "NoSuchKey" to 404,
                null to null,
                "" to null,
                null to 200,
                null to 0,
            )
        for ((code, status) in unknown) {
            assertEquals(K.UNKNOWN, UploadErrorMapper.classifyService(code, status), "UT-ERRMAP-005 $code $status")
        }
        assertEquals(K.SERVER, UploadErrorMapper.classifyService(null, 500), "UT-ERRMAP-005 500")
    }

    @Test
    fun `UT-ERRMAP-006 複数の条件に当たるときは優先順位に従う`() {
        val cases =
            listOf(
                ("ExpiredToken" to 403) to K.EXPIRED_CREDENTIALS,
                ("ExpiredToken" to 500) to K.EXPIRED_CREDENTIALS,
                ("NoSuchBucket" to 403) to K.BUCKET,
                ("NoSuchBucket" to 500) to K.BUCKET,
                ("AccessDenied" to 500) to K.FORBIDDEN,
                ("SlowDown" to 403) to K.FORBIDDEN,
                ("AuthorizationHeaderMalformed" to 400) to K.BUCKET,
            )
        for ((input, expected) in cases) {
            assertEquals(expected, UploadErrorMapper.classifyService(input.first, input.second), "UT-ERRMAP-006 $input")
        }
    }

    @Test
    fun `UT-ERRMAP-007 UploadErrorKind の最終コードと再試行可否`() {
        val expected =
            mapOf(
                K.EXPIRED_CREDENTIALS to (ErrorCode.CREDENTIALS_ERROR to false),
                K.CREDENTIALS_TRANSIENT to (ErrorCode.CREDENTIALS_ERROR to true),
                K.CREDENTIALS_PERMANENT to (ErrorCode.CREDENTIALS_ERROR to false),
                K.NETWORK to (ErrorCode.UPLOAD_NETWORK_ERROR to true),
                K.SERVER to (ErrorCode.UPLOAD_SERVER_ERROR to true),
                K.FORBIDDEN to (ErrorCode.UPLOAD_FORBIDDEN to false),
                K.BUCKET to (ErrorCode.UPLOAD_BUCKET_ERROR to false),
                K.UNKNOWN to (ErrorCode.UPLOAD_UNKNOWN_ERROR to false),
            )
        assertEquals(expected.keys, K.values().toSet(), "UT-ERRMAP-007 kinds")
        for ((kind, pair) in expected) {
            assertEquals(pair.first, kind.finalCode, "UT-ERRMAP-007 code $kind")
            assertEquals(pair.second, kind.retryable, "UT-ERRMAP-007 retryable $kind")
        }
    }

    @Test
    fun `UT-ERRMAP-008 CredentialsException は一時的かどうかで分類する`() {
        assertEquals(K.CREDENTIALS_TRANSIENT, UploadErrorMapper.classify(CredentialsException(true, "x")), "UT-ERRMAP-008")
        assertEquals(K.CREDENTIALS_PERMANENT, UploadErrorMapper.classify(CredentialsException(false, "x")), "UT-ERRMAP-008")
    }

    @Test
    fun `UT-ERRMAP-009 原因の連鎖の中にある CredentialsException も見つける`() {
        assertEquals(
            K.CREDENTIALS_TRANSIENT,
            UploadErrorMapper.classify(RuntimeException("wrap", CredentialsException(true, "x"))),
            "UT-ERRMAP-009 a",
        )
        assertEquals(
            K.CREDENTIALS_PERMANENT,
            UploadErrorMapper.classify(IOException("io", CredentialsException(false, "x"))),
            "UT-ERRMAP-009 b",
        )
    }

    @Test
    fun `UT-ERRMAP-010 ServiceException はコードと HTTP ステータスで分類する`() {
        val cases =
            listOf(
                ("ExpiredToken" to 400) to K.EXPIRED_CREDENTIALS,
                ("NoSuchBucket" to 404) to K.BUCKET,
                ("AccessDenied" to 403) to K.FORBIDDEN,
                ("SlowDown" to 503) to K.SERVER,
                (null to 301) to K.BUCKET,
                ("Foo" to 418) to K.UNKNOWN,
            )
        for ((input, expected) in cases) {
            assertEquals(expected, UploadErrorMapper.classify(service(input.first, input.second)), "UT-ERRMAP-010 $input")
        }
    }

    @Test
    fun `UT-ERRMAP-011 HTTP 応答を持たない ServiceException はコードだけで判定する`() {
        assertEquals(K.SERVER, UploadErrorMapper.classify(service("SlowDown", null)), "UT-ERRMAP-011")
        assertEquals(K.FORBIDDEN, UploadErrorMapper.classify(service("AccessDenied", null)), "UT-ERRMAP-011")
        assertEquals(K.UNKNOWN, UploadErrorMapper.classify(service(null, null)), "UT-ERRMAP-011")
    }

    @Test
    fun `UT-ERRMAP-012 IOException は NETWORK（サブクラス 原因の中も含む）`() {
        val errors =
            listOf(
                IOException("x"),
                SocketTimeoutException(),
                UnknownHostException(),
                ConnectException(),
                SSLException("x"),
                RuntimeException("wrap", IOException("x")),
            )
        for (e in errors) {
            assertEquals(K.NETWORK, UploadErrorMapper.classify(e), "UT-ERRMAP-012 ${e::class.simpleName}")
        }
    }

    @Test
    fun `UT-ERRMAP-013 想定外の例外は UNKNOWN`() {
        val errors: List<Throwable> =
            listOf(IllegalStateException(), RuntimeException("x"), NullPointerException(), Exception(), OutOfMemoryError())
        for (e in errors) {
            assertEquals(K.UNKNOWN, UploadErrorMapper.classify(e), "UT-ERRMAP-013 ${e::class.simpleName}")
        }
    }

    @Test
    fun `UT-ERRMAP-014 例外の種類が混在するときの優先順位`() {
        val a = RuntimeException("outer", null)
        // A: ServiceException outside, IOException as the cause
        val serviceWithIo = service("AccessDenied", 403, IOException("io"))
        assertEquals(K.FORBIDDEN, UploadErrorMapper.classify(serviceWithIo), "UT-ERRMAP-014 A")
        // B: IOException outside, ServiceException as the cause
        assertEquals(K.SERVER, UploadErrorMapper.classify(IOException("io", service("SlowDown", 503))), "UT-ERRMAP-014 B")
        // C: ServiceException outside, CredentialsException as the cause
        val serviceWithCreds = service("AccessDenied", 403, CredentialsException(true, "x"))
        assertEquals(K.CREDENTIALS_TRANSIENT, UploadErrorMapper.classify(serviceWithCreds), "UT-ERRMAP-014 C")
        assertEquals(K.UNKNOWN, UploadErrorMapper.classify(a), "UT-ERRMAP-014 sanity")
    }

    @Test
    fun `UT-ERRMAP-015 原因の連鎖は 10 段までしか辿らない`() {
        fun chain(wraps: Int): Throwable {
            var e: Throwable = IOException("end")
            repeat(wraps) { e = RuntimeException("wrap", e) }
            return e
        }
        assertEquals(K.NETWORK, UploadErrorMapper.classify(chain(9)), "UT-ERRMAP-015 A (10th)")
        assertEquals(K.UNKNOWN, UploadErrorMapper.classify(chain(10)), "UT-ERRMAP-015 B (11th)")
        val x = RuntimeException("a")
        val y = RuntimeException("b")
        x.initCause(y)
        y.initCause(x)
        assertEquals(K.UNKNOWN, UploadErrorMapper.classify(x), "UT-ERRMAP-015 C (cycle)")
    }
}
