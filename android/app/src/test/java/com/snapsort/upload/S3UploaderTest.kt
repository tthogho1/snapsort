package com.snapsort.upload

import aws.sdk.kotlin.services.s3.model.S3Exception
import aws.smithy.kotlin.runtime.InternalApi
import aws.smithy.kotlin.runtime.ServiceErrorMetadata
import aws.smithy.kotlin.runtime.auth.awscredentials.Credentials
import aws.smithy.kotlin.runtime.http.HttpStatusCode
import aws.smithy.kotlin.runtime.http.response.HttpResponse
import com.snapsort.common.AppLogger
import com.snapsort.common.ErrorCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class S3UploaderTest {
    private val target = UploadTarget("ap-northeast-1", "bucket", "p/dog/k.jpg", "image/jpeg", mapOf("label" to "dog"))
    private val bytes = ByteArray(1500) { it.toByte() }

    private class FakeCredentials : CredentialSource {
        var resolves = 0
        var invalidations = 0
        val failures = ArrayDeque<Exception>()

        override suspend fun current(): Credentials {
            resolves++
            failures.removeFirstOrNull()?.let { throw it }
            return Credentials("A", "S", "T")
        }

        override fun invalidate() {
            invalidations++
        }
    }

    /** Fails with the queued errors in order, then succeeds. Records what each call received. */
    private class FakePutter : ObjectPutter {
        val failures = ArrayDeque<Exception>()
        val lengths = mutableListOf<Long>()
        val bodies = mutableListOf<ByteArray>()

        override suspend fun put(
            target: UploadTarget,
            body: InputStream,
            contentLength: Long,
        ) {
            lengths += contentLength
            bodies += body.readBytes()
            failures.removeFirstOrNull()?.let { throw it }
        }
    }

    private class CountingOpener(
        private val bytes: ByteArray,
        private val missing: Boolean = false,
    ) : StreamOpener {
        var opens = 0

        override fun open(): InputStream {
            opens++
            if (missing) throw FileNotFoundException("gone")
            return ByteArrayInputStream(bytes)
        }
    }

    private val creds = FakeCredentials()
    private val putter = FakePutter()
    private val sleeps = mutableListOf<Duration>()
    private var online = true

    private fun uploader() =
        S3Uploader(
            network = { online },
            credentials = creds,
            putter = putter,
            retry = RetryPolicy(Random(1)),
            logger = AppLogger(sink = { _, _, _, _ -> }, debugEnabled = false),
            sleep = { sleeps += it },
        )

    private fun request(
        size: Long? = bytes.size.toLong(),
        opener: StreamOpener = CountingOpener(bytes),
    ) = UploadRequest(target, size, opener)

    /** A real SDK error as S3 would return it: error code plus HTTP status. Test-only use of runtime internals. */
    @OptIn(InternalApi::class)
    private fun s3Error(
        code: String,
        status: Int,
    ) = S3Exception("$code from S3").apply {
        sdkErrorMetadata.attributes[ServiceErrorMetadata.ErrorCode] = code
        sdkErrorMetadata.attributes[ServiceErrorMetadata.ProtocolResponse] = HttpResponse(HttpStatusCode.fromValue(status))
    }

    @Test
    fun `success on the first attempt sends the original bytes`() =
        runTest {
            val r = uploader().upload(request())
            assertEquals(UploadResult.Success(1), r)
            assertEquals(listOf(1500L), putter.lengths)
            assertTrue(bytes.contentEquals(putter.bodies.single()))
            assertTrue(sleeps.isEmpty())
        }

    @Test
    fun `offline fails at once without touching credentials`() =
        runTest {
            online = false
            val r = uploader().upload(request())
            assertEquals(ErrorCode.NETWORK_UNAVAILABLE, (r as UploadResult.Failure).code)
            assertEquals(0, r.attempts)
            assertEquals(0, creds.resolves)
        }

    @Test
    fun `network errors are retried with backoff and the stream is reopened each time`() =
        runTest {
            val opener = CountingOpener(bytes)
            putter.failures += listOf(IOException("reset"), IOException("reset"))
            val r = uploader().upload(request(opener = opener))
            assertEquals(UploadResult.Success(3), r)
            assertEquals(3, opener.opens)
            assertEquals(2, sleeps.size)
            assertTrue(sleeps[0].inWholeMilliseconds in 800..1200)
            assertTrue(sleeps[1].inWholeMilliseconds in 1600..2400)
            putter.bodies.forEach { assertTrue(bytes.contentEquals(it)) }
        }

    @Test
    fun `network errors stop after 4 attempts`() =
        runTest {
            repeat(4) { putter.failures += IOException("down") }
            val r = uploader().upload(request()) as UploadResult.Failure
            assertEquals(ErrorCode.UPLOAD_NETWORK_ERROR, r.code)
            assertEquals(4, r.attempts)
            assertEquals(3, sleeps.size)
            assertTrue(r.message!!.contains("IOException"))
        }

    @Test
    fun `transient credential errors are retried and end as CREDENTIALS_ERROR`() =
        runTest {
            repeat(4) { creds.failures += CredentialsException(true, "throttled") }
            val r = uploader().upload(request()) as UploadResult.Failure
            assertEquals(ErrorCode.CREDENTIALS_ERROR, r.code)
            assertEquals(4, r.attempts)
            assertTrue(putter.lengths.isEmpty())
        }

    @Test
    fun `permanent credential errors are not retried`() =
        runTest {
            creds.failures += CredentialsException(false, "guest access disabled")
            val r = uploader().upload(request()) as UploadResult.Failure
            assertEquals(ErrorCode.CREDENTIALS_ERROR, r.code)
            assertEquals(1, r.attempts)
            assertTrue(sleeps.isEmpty())
        }

    @Test
    fun `missing file is FILE_NOT_FOUND without retry`() =
        runTest {
            val r = uploader().upload(request(opener = CountingOpener(bytes, missing = true))) as UploadResult.Failure
            assertEquals(ErrorCode.FILE_NOT_FOUND, r.code)
            assertTrue(sleeps.isEmpty())
        }

    @Test
    fun `unknown size is counted first, then the file is reopened to send`() =
        runTest {
            val opener = CountingOpener(bytes)
            assertEquals(UploadResult.Success(1), uploader().upload(request(size = null, opener = opener)))
            assertEquals(2, opener.opens)
            assertEquals(listOf(1500L), putter.lengths)
        }

    @Test
    fun `missing file while counting is FILE_NOT_FOUND with no attempts`() =
        runTest {
            val r = uploader().upload(request(size = null, opener = CountingOpener(bytes, missing = true))) as UploadResult.Failure
            assertEquals(ErrorCode.FILE_NOT_FOUND, r.code)
            assertEquals(0, r.attempts)
        }

    @Test
    fun `unexpected errors are UPLOAD_UNKNOWN_ERROR without retry`() =
        runTest {
            putter.failures += IllegalStateException("bug")
            val r = uploader().upload(request()) as UploadResult.Failure
            assertEquals(ErrorCode.UPLOAD_UNKNOWN_ERROR, r.code)
            assertEquals(1, r.attempts)
        }

    @Test
    fun `expired credentials are refreshed once within the same attempt`() =
        runTest {
            putter.failures += s3Error("ExpiredToken", 400)
            val r = uploader().upload(request())
            assertEquals(UploadResult.Success(1), r)
            assertEquals(1, creds.invalidations)
            assertEquals(2, creds.resolves)
            assertTrue(sleeps.isEmpty())
        }

    @Test
    fun `expired twice in one attempt is CREDENTIALS_ERROR`() =
        runTest {
            putter.failures += listOf(s3Error("ExpiredToken", 400), s3Error("ExpiredToken", 400))
            val r = uploader().upload(request()) as UploadResult.Failure
            assertEquals(ErrorCode.CREDENTIALS_ERROR, r.code)
            assertEquals(1, creds.invalidations)
        }

    @Test
    fun `throttling is retried as a server error`() =
        runTest {
            repeat(4) { putter.failures += s3Error("SlowDown", 503) }
            val r = uploader().upload(request()) as UploadResult.Failure
            assertEquals(ErrorCode.UPLOAD_SERVER_ERROR, r.code)
            assertEquals(4, r.attempts)
        }

    @Test
    fun `403 is UPLOAD_FORBIDDEN without retry`() =
        runTest {
            putter.failures += s3Error("AccessDenied", 403)
            val r = uploader().upload(request()) as UploadResult.Failure
            assertEquals(ErrorCode.UPLOAD_FORBIDDEN, r.code)
            assertEquals(1, r.attempts)
            assertTrue(sleeps.isEmpty())
        }

    @Test
    fun `wrong bucket is UPLOAD_BUCKET_ERROR without retry`() =
        runTest {
            putter.failures += s3Error("NoSuchBucket", 404)
            assertEquals(ErrorCode.UPLOAD_BUCKET_ERROR, (uploader().upload(request()) as UploadResult.Failure).code)
            assertTrue(sleeps.isEmpty())
        }

    @Test
    fun `the real SDK exception is classified through its metadata`() {
        assertEquals(UploadErrorKind.FORBIDDEN, UploadErrorMapper.classify(s3Error("AccessDenied", 403)))
        assertEquals(UploadErrorKind.SERVER, UploadErrorMapper.classify(RuntimeException("wrapped", s3Error("InternalError", 500))))
    }

    // ---- spec-traceable cases (docs/tests/unit/s3-uploader.md) ----

    private class FixedRandom(
        private val value: Double,
    ) : Random() {
        override fun nextBits(bitCount: Int) = 0

        override fun nextDouble() = value
    }

    private class TrackedStream(
        data: ByteArray,
    ) : ByteArrayInputStream(data) {
        var closed = false

        override fun close() {
            closed = true
            super.close()
        }
    }

    private val events = mutableListOf<String>()
    private val sleepLog = mutableListOf<Duration>()
    private val logLines = mutableListOf<Pair<AppLogger.Level, String>>()

    /** Opens a new tracked stream per call; [missingAt] lists the 1-based open() calls that fail. */
    private inner class SpecOpener(
        private val data: ByteArray,
        private val missingAt: Set<Int> = emptySet(),
    ) : StreamOpener {
        val streams = mutableListOf<TrackedStream>()
        private var missed = 0

        val opens: Int get() = streams.size + missed

        override fun open(): InputStream {
            events += "open"
            if (opens + 1 in missingAt) {
                missed++
                throw FileNotFoundException("gone")
            }
            return TrackedStream(data).also { streams += it }
        }
    }

    private inner class SpecCreds : CredentialSource {
        var resolves = 0
        var invalidations = 0
        val failures = ArrayDeque<Exception>()
        var alwaysFail: Exception? = null

        override suspend fun current(): Credentials {
            events += "current"
            resolves++
            alwaysFail?.let { throw it }
            failures.removeFirstOrNull()?.let { throw it }
            return Credentials("AKIATEST", "SECRET-TEST", "TOKEN-TEST")
        }

        override fun invalidate() {
            invalidations++
        }
    }

    /** Each queued step reads from the body as it likes and may throw; an empty queue succeeds. */
    private inner class SpecPutter : ObjectPutter {
        val steps = ArrayDeque<(InputStream) -> Unit>()
        var alwaysFail: (() -> Exception)? = null
        var puts = 0
        val targets = mutableListOf<UploadTarget>()
        val lengths = mutableListOf<Long>()
        val bodies = mutableListOf<ByteArray>()

        fun failWith(e: () -> Exception) {
            steps += { _: InputStream -> throw e() }
        }

        override suspend fun put(
            target: UploadTarget,
            body: InputStream,
            contentLength: Long,
        ) {
            events += "put"
            puts++
            targets += target
            lengths += contentLength
            val step = steps.removeFirstOrNull()
            if (step != null) {
                step(body)
                bodies += ByteArray(0)
                return
            }
            alwaysFail?.let { throw it() }
            bodies += body.readBytes()
        }
    }

    private val sc = SpecCreds()
    private val sp = SpecPutter()
    private var specOnline = true
    private val specTarget =
        UploadTarget(
            "ap-northeast-1",
            "snapsort-photos",
            "snapsort/dog/20261205T101530_3f9a1c2e7b4d_IMG_0001.jpg",
            "image/jpeg",
            mapOf("label" to "dog", "confidence" to "0.8765", "model" to "yolo26n-coco@1", "captured-at" to "x", "app-version" to "1.0.0"),
        )
    private val small = ByteArray(10) { (it + 1).toByte() }
    private val large = ByteArray(200_000) { (it % 251).toByte() }

    private fun specUploader(
        sleep: suspend (Duration) -> Unit = {
            sleepLog += it
            events += "sleep"
        },
    ) = S3Uploader(
        network = { specOnline },
        credentials = sc,
        putter = sp,
        retry = RetryPolicy(FixedRandom(0.5)),
        logger = AppLogger(sink = { level, _, message, _ -> logLines += level to message }, debugEnabled = false),
        sleep = sleep,
    )

    private fun specRequest(
        size: Long? = 10,
        opener: StreamOpener = SpecOpener(small),
    ) = UploadRequest(specTarget, size, opener)

    private fun serviceError(
        code: String?,
        status: Int,
    ) = if (code != null) s3Error(code, status) else s3Error("", status)

    private val oneSecond = 1000.milliseconds

    @Test
    fun `UT-S3UP-001 1 回目で成功する`() =
        runTest {
            val r = specUploader().upload(specRequest())
            assertEquals(UploadResult.Success(1), r, "UT-S3UP-001")
            assertEquals(1, sp.puts, "UT-S3UP-001")
            assertEquals(specTarget, sp.targets.single(), "UT-S3UP-001")
            assertTrue(small.contentEquals(sp.bodies.single()), "UT-S3UP-001")
            assertEquals(10L, sp.lengths.single(), "UT-S3UP-001")
            assertEquals(1, sc.resolves, "UT-S3UP-001")
            assertTrue(sleepLog.isEmpty(), "UT-S3UP-001")
            assertEquals(0, sc.invalidations, "UT-S3UP-001")
        }

    @Test
    fun `UT-S3UP-002 ネットワークがなければ試行せずに NETWORK_UNAVAILABLE`() =
        runTest {
            specOnline = false
            val opener = SpecOpener(small)
            val r = specUploader().upload(specRequest(opener = opener)) as UploadResult.Failure
            assertEquals(UploadResult.Failure(ErrorCode.NETWORK_UNAVAILABLE, "no network", 0), r, "UT-S3UP-002")
            assertEquals(0, sc.resolves, "UT-S3UP-002")
            assertEquals(0, opener.opens, "UT-S3UP-002")
            assertEquals(0, sp.puts, "UT-S3UP-002")
            assertTrue(sleepLog.isEmpty(), "UT-S3UP-002")
        }

    @Test
    fun `UT-S3UP-003 サイズが分かるときは本体を先読みしない`() =
        runTest {
            for (size in listOf(0L, 10L)) {
                val opener = SpecOpener(small)
                sp.lengths.clear()
                specUploader().upload(specRequest(size = size, opener = opener))
                assertEquals(1, opener.opens, "UT-S3UP-003 size=$size")
                assertEquals(size, sp.lengths.last(), "UT-S3UP-003 size=$size")
            }
        }

    @Test
    fun `UT-S3UP-004 サイズが不明なときはストリームを一度最後まで読んで長さを数え 開き直して送る`() =
        runTest {
            for (size in listOf<Long?>(null, -1L)) {
                val opener = SpecOpener(large)
                sp.bodies.clear()
                sp.lengths.clear()
                val r = specUploader().upload(specRequest(size = size, opener = opener))
                assertEquals(2, opener.opens, "UT-S3UP-004 size=$size")
                assertTrue(opener.streams[0].closed, "UT-S3UP-004 counting stream closed")
                assertEquals(200_000L, sp.lengths.last(), "UT-S3UP-004 size=$size")
                assertTrue(large.contentEquals(sp.bodies.last()), "UT-S3UP-004 body size=$size")
                assertEquals(UploadResult.Success(1), r, "UT-S3UP-004 size=$size")
            }
        }

    @Test
    fun `UT-S3UP-005 長さを数える途中でファイルが消えていれば FILE_NOT_FOUND`() =
        runTest {
            val r = specUploader().upload(specRequest(size = null, opener = SpecOpener(small, missingAt = setOf(1))))
            assertEquals(UploadResult.Failure(ErrorCode.FILE_NOT_FOUND, "gone", 0), r, "UT-S3UP-005")
            assertEquals(0, sc.resolves, "UT-S3UP-005")
            assertEquals(0, sp.puts, "UT-S3UP-005")
        }

    @Test
    fun `UT-S3UP-006 試行の中でファイルが消えていれば再試行せず FILE_NOT_FOUND`() =
        runTest {
            val a = specUploader().upload(specRequest(opener = SpecOpener(small, missingAt = setOf(1)))) as UploadResult.Failure
            assertEquals(ErrorCode.FILE_NOT_FOUND, a.code, "UT-S3UP-006 A")
            assertEquals(1, a.attempts, "UT-S3UP-006 A")
            assertTrue(sleepLog.isEmpty(), "UT-S3UP-006 A")

            sp.failWith { IOException("reset") }
            val b = specUploader().upload(specRequest(opener = SpecOpener(small, missingAt = setOf(2)))) as UploadResult.Failure
            assertEquals(ErrorCode.FILE_NOT_FOUND, b.code, "UT-S3UP-006 B")
            assertEquals(2, b.attempts, "UT-S3UP-006 B")
            assertEquals(listOf(oneSecond), sleepLog, "UT-S3UP-006 B")
        }

    @Test
    fun `UT-S3UP-007 試行のたびにストリームを開き直す`() =
        runTest {
            sp.steps += { body: InputStream ->
                body.read(ByteArray(3))
                throw IOException("reset")
            }
            val opener = SpecOpener(small)
            val r = specUploader().upload(specRequest(opener = opener))
            assertEquals(UploadResult.Success(2), r, "UT-S3UP-007")
            assertEquals(2, opener.opens, "UT-S3UP-007")
            assertTrue(small.contentEquals(sp.bodies.last()), "UT-S3UP-007 second body is whole")
            assertEquals(listOf(oneSecond), sleepLog, "UT-S3UP-007")
        }

    @Test
    fun `UT-S3UP-008 通信エラーは 4 回試行して UPLOAD_NETWORK_ERROR`() =
        runTest {
            sp.alwaysFail = { IOException("connection reset") }
            val r = specUploader().upload(specRequest()) as UploadResult.Failure
            assertEquals(ErrorCode.UPLOAD_NETWORK_ERROR, r.code, "UT-S3UP-008")
            assertEquals(4, r.attempts, "UT-S3UP-008")
            assertTrue(r.message!!.contains("IOException") && r.message!!.contains("connection reset"), "UT-S3UP-008")
            assertEquals(4, sp.puts, "UT-S3UP-008")
            assertEquals(listOf(1000.milliseconds, 2000.milliseconds, 4000.milliseconds), sleepLog, "UT-S3UP-008")
        }

    @Test
    fun `UT-S3UP-009 サーバーエラー スロットリングは 4 回試行して UPLOAD_SERVER_ERROR`() =
        runTest {
            for ((code, status) in listOf<Pair<String?, Int>>("SlowDown" to 503, "InternalError" to 500, null to 429)) {
                sp.puts = 0
                sleepLog.clear()
                sp.alwaysFail = { serviceError(code, status) }
                val r = specUploader().upload(specRequest()) as UploadResult.Failure
                assertEquals(ErrorCode.UPLOAD_SERVER_ERROR, r.code, "UT-S3UP-009 $code $status")
                assertEquals(4, r.attempts, "UT-S3UP-009 $code $status")
                assertEquals(4, sp.puts, "UT-S3UP-009 $code $status")
                assertEquals(3, sleepLog.size, "UT-S3UP-009 $code $status")
            }
        }

    @Test
    fun `UT-S3UP-010 途中で成功すれば成功回数が attempts になる`() =
        runTest {
            for (failures in 0..3) {
                sleepLog.clear()
                repeat(failures) { sp.failWith { IOException("x") } }
                val r = specUploader().upload(specRequest())
                assertEquals(UploadResult.Success(failures + 1), r, "UT-S3UP-010 failures=$failures")
                assertEquals(failures, sleepLog.size, "UT-S3UP-010 failures=$failures")
            }
        }

    @Test
    fun `UT-S3UP-011 403 は再試行せず UPLOAD_FORBIDDEN`() =
        runTest {
            sp.failWith { s3Error("AccessDenied", 403) }
            val r = specUploader().upload(specRequest()) as UploadResult.Failure
            assertEquals(ErrorCode.UPLOAD_FORBIDDEN, r.code, "UT-S3UP-011")
            assertEquals(1, r.attempts, "UT-S3UP-011")
            assertEquals(1, sp.puts, "UT-S3UP-011")
            assertTrue(sleepLog.isEmpty(), "UT-S3UP-011")
            assertEquals(0, sc.invalidations, "UT-S3UP-011")
        }

    @Test
    fun `UT-S3UP-012 バケットなし リージョン違いは再試行せず UPLOAD_BUCKET_ERROR`() =
        runTest {
            val errors = listOf("NoSuchBucket" to 404, "PermanentRedirect" to 301, "AuthorizationHeaderMalformed" to 400)
            for ((code, status) in errors) {
                sp.puts = 0
                sp.failWith { s3Error(code, status) }
                val r = specUploader().upload(specRequest()) as UploadResult.Failure
                assertEquals(ErrorCode.UPLOAD_BUCKET_ERROR, r.code, "UT-S3UP-012 $code")
                assertEquals(1, r.attempts, "UT-S3UP-012 $code")
                assertEquals(1, sp.puts, "UT-S3UP-012 $code")
                assertTrue(sleepLog.isEmpty(), "UT-S3UP-012 $code")
            }
        }

    @Test
    fun `UT-S3UP-013 想定外の例外は再試行せず UPLOAD_UNKNOWN_ERROR`() =
        runTest {
            sp.failWith { IllegalStateException("boom") }
            val a = specUploader().upload(specRequest()) as UploadResult.Failure
            assertEquals(ErrorCode.UPLOAD_UNKNOWN_ERROR, a.code, "UT-S3UP-013 a")
            assertEquals("IllegalStateException: boom", a.message, "UT-S3UP-013 a")
            assertEquals(1, a.attempts, "UT-S3UP-013 a")

            sp.failWith { s3Error("MalformedXML", 400) }
            val b = specUploader().upload(specRequest()) as UploadResult.Failure
            assertEquals(ErrorCode.UPLOAD_UNKNOWN_ERROR, b.code, "UT-S3UP-013 b")
            assertEquals(1, b.attempts, "UT-S3UP-013 b")
            assertTrue(sleepLog.isEmpty(), "UT-S3UP-013")
        }

    @Test
    fun `UT-S3UP-014 期限切れの認証情報は同じ試行の中で 1 回だけ取り直す`() =
        runTest {
            sp.failWith { s3Error("ExpiredToken", 400) }
            val r = specUploader().upload(specRequest())
            assertEquals(UploadResult.Success(1), r, "UT-S3UP-014")
            assertEquals(1, sc.invalidations, "UT-S3UP-014")
            assertEquals(2, sc.resolves, "UT-S3UP-014")
            assertEquals(2, sp.puts, "UT-S3UP-014")
            assertTrue(sleepLog.isEmpty(), "UT-S3UP-014")
            val warns = logLines.filter { it.first == AppLogger.Level.WARN }
            assertEquals(1, warns.size, "UT-S3UP-014 WARN count")
            assertTrue(warns.single().second.contains("refreshing once"), "UT-S3UP-014")
            assertTrue(warns.single().second.contains("ExpiredToken"), "UT-S3UP-014 code name in log")
        }

    @Test
    fun `UT-S3UP-015 期限切れが同じ試行の中で 2 回続けば CREDENTIALS_ERROR`() =
        runTest {
            sp.alwaysFail = { s3Error("ExpiredToken", 400) }
            val r = specUploader().upload(specRequest()) as UploadResult.Failure
            assertEquals(ErrorCode.CREDENTIALS_ERROR, r.code, "UT-S3UP-015")
            assertEquals(1, r.attempts, "UT-S3UP-015")
            assertEquals(1, sc.invalidations, "UT-S3UP-015")
            assertEquals(2, sp.puts, "UT-S3UP-015")
            assertTrue(sleepLog.isEmpty(), "UT-S3UP-015")
        }

    @Test
    fun `UT-S3UP-016 期限切れの取り直しは試行が進むたびに 1 回ずつ使える`() =
        runTest {
            sp.failWith { IOException("x") }
            sp.failWith { s3Error("ExpiredToken", 400) }
            val r = specUploader().upload(specRequest())
            assertEquals(UploadResult.Success(2), r, "UT-S3UP-016")
            assertEquals(listOf(oneSecond), sleepLog, "UT-S3UP-016")
            assertEquals(1, sc.invalidations, "UT-S3UP-016")
            assertEquals(3, sp.puts, "UT-S3UP-016")
        }

    @Test
    fun `UT-S3UP-017 Cognito の一時的な失敗は再試行し 使い切れば CREDENTIALS_ERROR`() =
        runTest {
            sc.alwaysFail = CredentialsException(true, "throttled")
            val r = specUploader().upload(specRequest()) as UploadResult.Failure
            assertEquals(ErrorCode.CREDENTIALS_ERROR, r.code, "UT-S3UP-017")
            assertEquals(4, r.attempts, "UT-S3UP-017")
            assertEquals(listOf(1000.milliseconds, 2000.milliseconds, 4000.milliseconds), sleepLog, "UT-S3UP-017")
            assertEquals(0, sp.puts, "UT-S3UP-017")

            sc.alwaysFail = null
            sleepLog.clear()
            repeat(2) { sc.failures += CredentialsException(true, "throttled") }
            assertEquals(UploadResult.Success(3), specUploader().upload(specRequest()), "UT-S3UP-017 third succeeds")
        }

    @Test
    fun `UT-S3UP-018 Cognito の拒否は再試行せず CREDENTIALS_ERROR`() =
        runTest {
            sc.failures += CredentialsException(false, "refused")
            val r = specUploader().upload(specRequest()) as UploadResult.Failure
            assertEquals(ErrorCode.CREDENTIALS_ERROR, r.code, "UT-S3UP-018")
            assertEquals(1, r.attempts, "UT-S3UP-018")
            assertTrue(sleepLog.isEmpty(), "UT-S3UP-018")
            assertEquals(0, sp.puts, "UT-S3UP-018")
        }

    @Test
    fun `UT-S3UP-019 認証情報の取得は試行ごとに送信の前に行う`() =
        runTest {
            repeat(2) { sp.failWith { IOException("x") } }
            specUploader().upload(specRequest())
            assertEquals(
                listOf("current", "open", "put", "sleep", "current", "open", "put", "sleep", "current", "open", "put"),
                events,
                "UT-S3UP-019",
            )
        }

    @Test
    fun `UT-S3UP-020 ストリームは成功 失敗にかかわらず閉じる`() =
        runTest {
            val a = SpecOpener(small)
            specUploader().upload(specRequest(opener = a))
            assertTrue(a.streams.isNotEmpty() && a.streams.all { it.closed }, "UT-S3UP-020 A")

            sp.alwaysFail = { IOException("x") }
            val b = SpecOpener(small)
            specUploader().upload(specRequest(opener = b))
            assertEquals(4, b.streams.size, "UT-S3UP-020 B")
            assertTrue(b.streams.all { it.closed }, "UT-S3UP-020 B")

            sp.alwaysFail = null
            val c = SpecOpener(large)
            specUploader().upload(specRequest(size = null, opener = c))
            assertEquals(2, c.streams.size, "UT-S3UP-020 C")
            assertTrue(c.streams.all { it.closed }, "UT-S3UP-020 C")
        }

    @Test
    fun `UT-S3UP-021 キャンセルは握りつぶさず 再試行 失敗への変換もしない`() =
        runTest {
            sp.failWith { CancellationException("cancelled") }
            assertThrows<CancellationException>("UT-S3UP-021 A") { specUploader().upload(specRequest()) }
            assertEquals(1, sp.puts, "UT-S3UP-021 A")
            assertTrue(sleepLog.isEmpty(), "UT-S3UP-021 A")

            sp.failWith { IOException("x") }
            val entered = CompletableDeferred<Unit>()
            val job =
                async {
                    specUploader(sleep = {
                        entered.complete(Unit)
                        awaitCancellation()
                    }).upload(specRequest())
                }
            entered.await()
            job.cancel()
            assertThrows<CancellationException>("UT-S3UP-021 B") { job.await() }
        }

    @Test
    fun `UT-S3UP-022 失敗メッセージは例外名とメッセージだけで 認証情報を含まない`() =
        runTest {
            sp.alwaysFail = { IOException("connection reset") }
            val r = specUploader().upload(specRequest()) as UploadResult.Failure
            assertEquals("IOException: connection reset", r.message, "UT-S3UP-022")
            val all = logLines.map { it.second } + r.message!!
            for (line in all) {
                for (secret in listOf("AKIATEST", "SECRET-TEST", "TOKEN-TEST")) {
                    assertTrue(!line.contains(secret), "UT-S3UP-022 [$line] contains $secret")
                }
            }
            val warn = logLines.first { it.first == AppLogger.Level.WARN }.second
            assertTrue(warn.contains("attempt 1"), "UT-S3UP-022 attempt number: $warn")
            assertTrue(warn.contains("retrying in 1s"), "UT-S3UP-022 wait: $warn")
            assertTrue(warn.contains("UPLOAD_NETWORK_ERROR"), "UT-S3UP-022 code: $warn")
        }

    @Test
    fun `UT-S3UP-023 同じインスタンスで続けて呼んでも状態を持ち越さない`() =
        runTest {
            repeat(2) { sp.failWith { s3Error("ExpiredToken", 400) } }
            val uploader = specUploader()
            val first = uploader.upload(specRequest())
            assertEquals(ErrorCode.CREDENTIALS_ERROR, (first as UploadResult.Failure).code, "UT-S3UP-023")
            assertEquals(1, first.attempts, "UT-S3UP-023")
            assertEquals(UploadResult.Success(1), uploader.upload(specRequest()), "UT-S3UP-023")
        }
}
