package com.snapsort.integration

import com.snapsort.common.AppLogger
import com.snapsort.common.ErrorCode
import com.snapsort.data.PhotoRecordEntity
import com.snapsort.data.PhotoStatus
import com.snapsort.inference.Classification
import com.snapsort.pipeline.Outcome
import com.snapsort.pipeline.ScannedFile
import com.snapsort.testutil.IntegrationEnv
import com.snapsort.testutil.IntegrationKit
import com.snapsort.testutil.IntegrationKit.ACCESS_KEY_PREFIX
import com.snapsort.testutil.IntegrationKit.APP_VERSION
import com.snapsort.testutil.IntegrationKit.BUCKET
import com.snapsort.testutil.IntegrationKit.CAPTURED
import com.snapsort.testutil.IntegrationKit.POOL
import com.snapsort.testutil.IntegrationKit.POOL_B
import com.snapsort.testutil.IntegrationKit.PREFIX
import com.snapsort.testutil.IntegrationKit.REGION
import com.snapsort.testutil.IntegrationKit.SECRET
import com.snapsort.testutil.IntegrationKit.TOKEN
import com.snapsort.testutil.IntegrationKit.s3Error
import com.snapsort.upload.CredentialsException
import io.mockk.unmockkAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicReference

/**
 * docs/tests/integration/upload-flow.md (junit cases IT-UPL-001..027).
 * Real: PhotoProcessor, S3Uploader, CognitoCredentialsProvider, S3KeyBuilder, ObjectMetadata,
 * RetryPolicy, UploadErrorMapper, Room (in memory), SettingsRepository (temporary DataStore).
 * Fakes: CognitoApi, ObjectPutter, NetworkChecker, PhotoSource, PhotoClassifier, Clock, IdGenerator, sleep.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class UploadFlowIntegrationTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val closeables = mutableListOf<AutoCloseable>()

    @After
    fun tearDown() {
        closeables.reversed().forEach { runCatching { it.close() } }
        unmockkAll()
    }

    private fun newEnv(
        zone: ZoneId = ZoneOffset.ofHours(9),
        withSettings: Boolean = true,
    ) = IntegrationEnv(tmp.newFolder(), zone).also {
        closeables += it
        if (withSettings) it.saveCompleteSettings()
        it.insertRun("run-1")
    }

    private fun failed(code: ErrorCode) = Outcome.Failed(code)

    private fun rec(
        e: IntegrationEnv,
        f: ScannedFile,
    ): PhotoRecordEntity = checkNotNull(e.record(f)) { "no photo_record for ${f.displayName}" }

    private fun ms(d: kotlin.time.Duration) = d.inWholeMilliseconds

    private fun assertNoSecrets(
        id: String,
        e: IntegrationEnv,
        vararg records: PhotoRecordEntity,
    ) {
        val texts = listOf(e.logs.text()) + records.flatMap { listOfNotNull(it.errorMessage, it.errorCode, it.s3Key) }
        texts.forEach {
            assertFalse("$id no secret key", it.contains(SECRET))
            assertFalse("$id no token", it.contains(TOKEN))
            assertFalse("$id no access key", it.contains(ACCESS_KEY_PREFIX))
        }
    }

    /** The `name` part of `base/label/{time}_{uid}_{name}`. */
    private fun nameOf(key: String) = key.substringAfterLast('/').split("_", limit = 3)[2]

    private fun timeOf(key: String) = key.substringAfterLast('/').substringBefore('_')

    // ------------------------------------------------------------------------------------------

    @Test
    fun `IT-UPL-001 正常送信でキー メタデータ Content-Type 本文が設計どおりになり記録がUPLOADEDになる`() {
        val e = newEnv()
        e.ids.fixed = "3f9a1c2e-7b4d-4e6a-9c1f-0123456789ab"
        val bytes = ByteArray(1500) { (it * 7).toByte() }
        val f = e.photo("IMG_0001.jpg", bytes = bytes, exif = CAPTURED)

        val outcome = e.process(f)

        assertEquals("IT-UPL-001 outcome", Outcome.Uploaded(isUnknown = false), outcome)
        val call = e.putter.calls.single()
        assertEquals("IT-UPL-001 region", REGION, call.target.region)
        assertEquals("IT-UPL-001 bucket", BUCKET, call.target.bucket)
        val key = "snapsort/bus/20261205T101530_3f9a1c2e7b4d_IMG_0001.jpg"
        assertEquals("IT-UPL-001 key", key, call.target.key)
        assertEquals("IT-UPL-001 content type", "image/jpeg", call.target.contentType)
        assertEquals(
            "IT-UPL-001 metadata",
            mapOf(
                "label" to "bus",
                "confidence" to "0.9200",
                "model" to IntegrationKit.MODEL,
                "captured-at" to "2026-12-05T10:15:30+09:00",
                "app-version" to APP_VERSION,
            ),
            call.target.metadata,
        )
        assertTrue(
            "IT-UPL-001 no x-amz-meta- prefix",
            call.target.metadata.keys
                .none { it.startsWith("x-amz-meta-") },
        )
        assertArrayEquals("IT-UPL-001 body", bytes, call.body)
        assertEquals("IT-UPL-001 length", f.sizeBytes, call.length)

        val r = rec(e, f)
        assertEquals("IT-UPL-001 status", PhotoStatus.UPLOADED, r.status)
        assertEquals("IT-UPL-001 label", "bus", r.label)
        assertEquals("IT-UPL-001 confidence", 0.92f, r.confidence!!, 1e-6f)
        assertEquals("IT-UPL-001 captured_at", CAPTURED, r.capturedAt)
        assertEquals("IT-UPL-001 model", IntegrationKit.MODEL, r.modelName)
        assertEquals("IT-UPL-001 s3_key", key, r.s3Key)
        assertEquals("IT-UPL-001 attempts", 1, r.attemptCount)
        assertNull("IT-UPL-001 error_code", r.errorCode)
        assertNull("IT-UPL-001 error_message", r.errorMessage)
    }

    @Test
    fun `IT-UPL-002 サイズ不明の写真は数えてから開き直して送られPNGのContent-Typeが保たれる`() {
        // (a) size known
        val a = newEnv()
        val fa = a.photo("shot.png")
        a.process(fa)
        assertEquals("IT-UPL-002 a opens", 1, a.source.opened.size)
        val ca = a.putter.calls.single()
        assertEquals("IT-UPL-002 a content type", "image/png", ca.target.contentType)
        assertTrue("IT-UPL-002 a extension", ca.target.key.endsWith("_shot.png"))
        assertEquals("IT-UPL-002 a size_bytes", fa.sizeBytes, rec(a, fa).sizeBytes)

        // (b) size unknown
        val b = newEnv()
        val bytes = IntegrationKit.defaultBytes("shot.png")
        val fb = b.photo("shot.png", bytes = bytes, sizeKnown = false)
        b.process(fb)
        assertEquals("IT-UPL-002 b opens (count + send)", 2, b.source.opened.size)
        val cb = b.putter.calls.single()
        assertEquals("IT-UPL-002 b length is the real byte count", bytes.size.toLong(), cb.length)
        assertArrayEquals("IT-UPL-002 b body", bytes, cb.body)
        assertEquals("IT-UPL-002 b content type", "image/png", cb.target.contentType)
        assertTrue("IT-UPL-002 b extension", cb.target.key.endsWith("_shot.png"))
        assertEquals("IT-UPL-002 b size_bytes is 0 when unknown", 0L, rec(b, fb).sizeBytes)
    }

    @Test
    fun `IT-UPL-003 unknownの写真のキーとメタデータは最大スコアと検出なしの0になる`() {
        val e = newEnv()
        e.classifier.byName["u1.jpg"] = Classification("unknown", null, 0.31f)
        e.classifier.byName["u2.jpg"] = Classification("unknown", null, 0f)
        val f1 = e.photo("u1.jpg")
        val f2 = e.photo("u2.jpg")

        assertEquals("IT-UPL-003 a outcome", Outcome.Uploaded(isUnknown = true), e.process(f1))
        assertEquals("IT-UPL-003 b outcome", Outcome.Uploaded(isUnknown = true), e.process(f2))

        val (c1, c2) = e.putter.calls
        assertTrue("IT-UPL-003 a key", c1.target.key.startsWith("snapsort/unknown/"))
        assertTrue("IT-UPL-003 b key", c2.target.key.startsWith("snapsort/unknown/"))
        assertEquals("IT-UPL-003 a label", "unknown", c1.target.metadata["label"])
        assertEquals("IT-UPL-003 a confidence", "0.3100", c1.target.metadata["confidence"])
        assertEquals("IT-UPL-003 b confidence", "0", c2.target.metadata["confidence"])
        assertEquals("IT-UPL-003 a record", 0.31f, rec(e, f1).confidence!!, 1e-6f)
        assertEquals("IT-UPL-003 b record", 0f, rec(e, f2).confidence!!, 0f)
    }

    @Test
    fun `IT-UPL-004 ラベルとファイル名の置き換えがキーとメタデータで揃う`() {
        val e = newEnv()
        val long = "a".repeat(120) + ".jpg"
        e.classifier.byName["IMG_0001.jpg"] = Classification("traffic light", 0.77f, 0.77f)
        e.classifier.byName["日本語 写真.JPG"] = Classification("信号機", 0.8f, 0.8f)
        val f1 = e.photo("IMG_0001.jpg")
        val f2 = e.photo("日本語 写真.JPG")
        val f3 = e.photo(long)

        e.process(f1)
        e.process(f2)
        e.process(f3)

        val (c1, c2, c3) = e.putter.calls
        assertEquals("IT-UPL-004 spaced label folder", "traffic_light", c1.target.key.split('/')[1])
        assertEquals("IT-UPL-004 spaced label metadata", "traffic_light", c1.target.metadata["label"])
        val jaFolder = c2.target.key.split('/')[1]
        assertEquals("IT-UPL-004 non-ascii label is replaced", "___", jaFolder)
        assertEquals("IT-UPL-004 same value in the metadata", jaFolder, c2.target.metadata["label"])
        assertTrue(
            "IT-UPL-004 metadata is ASCII",
            c2.target.metadata.values
                .all { v -> v.all { it.code < 128 } },
        )
        assertEquals("IT-UPL-004 non-ascii file name", "______.JPG", nameOf(c2.target.key))
        assertEquals("IT-UPL-004 long name is cut to 100", 100, nameOf(c3.target.key).length)
        assertTrue("IT-UPL-004 long name keeps its extension", nameOf(c3.target.key).endsWith(".jpg"))
        listOf(f1 to c1, f2 to c2, f3 to c3).forEach { (f, c) ->
            assertEquals("IT-UPL-004 record key of ${f.displayName}", c.target.key, rec(e, f).s3Key)
        }
    }

    @Test
    fun `IT-UPL-005 撮影日時の由来と端末のタイムゾーンでの表記がキーとメタデータで揃う`() {
        val e = newEnv(zone = ZoneId.of("Asia/Tokyo"))
        val lastModified = Instant.parse("2026-12-04T14:59:59Z").toEpochMilli()
        val exifTokyo = e.photo("exif-t.jpg", exif = CAPTURED, lastModified = lastModified)
        val plainTokyo = e.photo("plain-t.jpg", lastModified = lastModified)
        e.process(exifTokyo)
        e.process(plainTokyo)

        e.clock.zoneId = ZoneId.of("UTC")
        val exifUtc = e.photo("exif-u.jpg", exif = CAPTURED, lastModified = lastModified)
        val plainUtc = e.photo("plain-u.jpg", lastModified = lastModified)
        e.process(exifUtc)
        e.process(plainUtc)

        val (et, pt, eu, pu) = e.putter.calls
        assertEquals("IT-UPL-005 tokyo exif key", "20261205T101530", timeOf(et.target.key))
        assertEquals("IT-UPL-005 tokyo exif captured-at", "2026-12-05T10:15:30+09:00", et.target.metadata["captured-at"])
        assertEquals("IT-UPL-005 tokyo last-modified key", "20261204T235959", timeOf(pt.target.key))
        assertEquals("IT-UPL-005 tokyo last-modified captured-at", "2026-12-04T23:59:59+09:00", pt.target.metadata["captured-at"])
        assertEquals("IT-UPL-005 utc exif key", "20261205T011530", timeOf(eu.target.key))
        assertEquals("IT-UPL-005 utc exif captured-at", "2026-12-05T01:15:30Z", eu.target.metadata["captured-at"])
        assertEquals("IT-UPL-005 utc last-modified key", "20261204T145959", timeOf(pu.target.key))
        assertEquals("IT-UPL-005 utc last-modified captured-at", "2026-12-04T14:59:59Z", pu.target.metadata["captured-at"])
        assertEquals("IT-UPL-005 record captured_at (exif)", CAPTURED, rec(e, exifTokyo).capturedAt)
        assertEquals("IT-UPL-005 record captured_at (last modified)", lastModified, rec(e, plainTokyo).capturedAt)
    }

    @Test
    fun `IT-UPL-006 認証情報は初回に取得され続く写真ではキャッシュが使われる`() {
        val e = newEnv()
        val files = listOf("a.jpg", "b.jpg", "c.jpg").map { e.photo(it) }

        files.forEach { assertEquals("IT-UPL-006 outcome", Outcome.Uploaded(false), e.process(it)) }

        assertEquals("IT-UPL-006 GetId", 1, e.cognito.idCalls.get())
        assertEquals("IT-UPL-006 GetCredentialsForIdentity", 1, e.cognito.credCalls.get())
        assertEquals("IT-UPL-006 all three were sent", 3, e.putter.calls.size)
        assertEquals("IT-UPL-006 guest id saved", "$REGION:identity-1", runBlocking { e.settings.current().cognitoIdentityId })
        assertNoSecrets("IT-UPL-006", e, *files.map { rec(e, it) }.toTypedArray())
    }

    @Test
    fun `IT-UPL-007 保存済みのゲストIDが再利用されGetIdは呼ばれない`() {
        val e = newEnv()
        runBlocking { e.settings.saveCognitoIdentityId("id-1") }
        val f = e.photo("a.jpg")

        assertEquals("IT-UPL-007 outcome", Outcome.Uploaded(false), e.process(f))

        assertEquals("IT-UPL-007 calls", listOf("GetCredentials($REGION,id-1)"), e.cognito.calls.toList())
        assertEquals("IT-UPL-007 sent", 1, e.putter.calls.size)
    }

    @Test
    fun `IT-UPL-008 期限の5分前を過ぎると次の写真の前に取り直される`() {
        fun twoPhotos(
            e: IntegrationEnv,
            gapMs: Long,
        ): Int {
            e.process(e.photo("one.jpg"))
            e.clock.advance(gapMs)
            e.process(e.photo("two.jpg"))
            return e.cognito.credCalls.get()
        }
        // (a) 54 minutes after the fetch: cache reused
        assertEquals("IT-UPL-008 a", 1, twoPhotos(newEnv(), 54 * 60_000L))
        // (b) 55 minutes 1 second after: fetched again
        assertEquals("IT-UPL-008 b", 2, twoPhotos(newEnv(), 55 * 60_000L + 1_000L))
        // (c) credentials without an expiration are never kept
        val c = newEnv()
        c.cognito.validMillis = null
        assertEquals("IT-UPL-008 c", 2, twoPhotos(c, 1_000L))
    }

    @Test
    fun `IT-UPL-009 期限切れを返されると認証情報を取り直して同じ試行内で成功する`() {
        val e = newEnv()
        e.putter.behavior = { n, _ -> if (n == 1) s3Error("ExpiredToken", 400) else null }
        val f = e.photo("a.jpg")

        assertEquals("IT-UPL-009 outcome", Outcome.Uploaded(false), e.process(f))

        assertEquals("IT-UPL-009 PutObject", 2, e.putter.calls.size)
        assertEquals("IT-UPL-009 GetCredentialsForIdentity", 2, e.cognito.credCalls.get())
        assertTrue("IT-UPL-009 no wait", e.sleeps.isEmpty())
        val r = rec(e, f)
        assertEquals("IT-UPL-009 attempts", 1, r.attemptCount)
        assertEquals("IT-UPL-009 status", PhotoStatus.UPLOADED, r.status)
        assertTrue(
            "IT-UPL-009 warning",
            e.logs.at(AppLogger.Level.WARN).any { it.message.contains("credentials rejected") },
        )
        assertNoSecrets("IT-UPL-009", e, r)
    }

    @Test
    fun `IT-UPL-010 取り直した認証情報も拒否されたらCREDENTIALS_ERRORで終わり次の写真に進める`() {
        val e = newEnv()
        e.putter.behavior = { _, _ -> s3Error("ExpiredToken", 400) }
        val f = e.photo("a.jpg")

        assertEquals("IT-UPL-010 outcome", failed(ErrorCode.CREDENTIALS_ERROR), e.process(f))

        assertEquals("IT-UPL-010 PutObject", 2, e.putter.calls.size)
        val r = rec(e, f)
        assertEquals("IT-UPL-010 status", PhotoStatus.FAILED, r.status)
        assertEquals("IT-UPL-010 code", "CREDENTIALS_ERROR", r.errorCode)
        assertEquals("IT-UPL-010 attempts", 1, r.attemptCount)

        e.putter.behavior = { _, _ -> null }
        assertEquals("IT-UPL-010 the next photo goes on", Outcome.Uploaded(false), e.process(e.photo("b.jpg")))
    }

    @Test
    fun `IT-UPL-011 期限切れとして扱う各コードで認証情報が取り直され成功する`() {
        val expiredCodes =
            listOf(
                "InvalidAccessKeyId" to 403,
                "TokenRefreshRequired" to 400,
                "RequestExpired" to 400,
                "InvalidToken" to 400,
            )
        expiredCodes.forEach { (code, status) ->
            val e = newEnv()
            e.putter.behavior = { n, _ -> if (n == 1) s3Error(code, status) else null }
            val f = e.photo("a.jpg")

            assertEquals("IT-UPL-011 $code outcome", Outcome.Uploaded(false), e.process(f))

            assertEquals("IT-UPL-011 $code credentials fetched again", 2, e.cognito.credCalls.get())
            assertEquals("IT-UPL-011 $code PutObject", 2, e.putter.calls.size)
            assertEquals("IT-UPL-011 $code attempts", 1, rec(e, f).attemptCount)
        }
    }

    @Test
    fun `IT-UPL-012 ゲストIDがCognitoに無いとIDを取り直して成功し取り直しても無ければ失敗する`() {
        // (a) the stored identity is gone, a new one works
        val a = newEnv()
        runBlocking { a.settings.saveCognitoIdentityId("old") }
        a.cognito.notFound += "old"
        val fa = a.photo("a.jpg")

        assertEquals("IT-UPL-012 a outcome", Outcome.Uploaded(false), a.process(fa))

        assertEquals(
            "IT-UPL-012 a calls",
            listOf("GetCredentials($REGION,old)", "GetId($REGION,$POOL)", "GetCredentials($REGION,$REGION:identity-1)"),
            a.cognito.calls.toList(),
        )
        assertEquals("IT-UPL-012 a guest id replaced", "$REGION:identity-1", runBlocking { a.settings.current().cognitoIdentityId })

        // (b) no identity is ever found
        val b = newEnv()
        runBlocking { b.settings.saveCognitoIdentityId("old") }
        b.cognito.notFoundAlways = true
        val fb = b.photo("a.jpg")

        assertEquals("IT-UPL-012 b outcome", failed(ErrorCode.CREDENTIALS_ERROR), b.process(fb))

        assertTrue("IT-UPL-012 b no retry", b.sleeps.isEmpty())
        assertEquals("IT-UPL-012 b status", PhotoStatus.FAILED, rec(b, fb).status)
        val guest = runBlocking { b.settings.current().cognitoIdentityId }
        assertNotNull("IT-UPL-012 b a new guest id was stored", guest)
        assertNotEquals("IT-UPL-012 b not the old one", "old", guest)
    }

    @Test
    fun `IT-UPL-013 IDプールを変えた直後は古い認証情報もゲストIDも使わない`() {
        val e = newEnv()
        e.process(e.photo("a.jpg"))
        assertEquals("IT-UPL-013 warm-up", 1, e.cognito.credCalls.get())

        // pool B (same region)
        runBlocking { e.settings.saveS3(com.snapsort.data.S3Settings(REGION, BUCKET, PREFIX, POOL_B, 0.5f)) }
        assertNull("IT-UPL-013 guest id cleared", runBlocking { e.settings.current().cognitoIdentityId })
        e.process(e.photo("b.jpg"))
        assertEquals(
            "IT-UPL-013 GetId for pool B",
            "GetId($REGION,$POOL_B)",
            e.cognito.calls
                .filter { it.startsWith("GetId") }
                .last(),
        )
        assertEquals("IT-UPL-013 the cache of pool A was not used", 2, e.cognito.credCalls.get())

        // same pool, another region
        runBlocking { e.settings.saveS3(com.snapsort.data.S3Settings("us-east-1", BUCKET, PREFIX, POOL_B, 0.5f)) }
        e.process(e.photo("c.jpg"))
        assertEquals("IT-UPL-013 the cache of the old region was not used", 3, e.cognito.credCalls.get())
        assertTrue(
            "IT-UPL-013 fetched for the new region",
            e.cognito.calls
                .last()
                .startsWith("GetCredentials(us-east-1,"),
        )
        assertEquals("IT-UPL-013 no new GetId (same pool)", 2, e.cognito.idCalls.get())
    }

    @Test
    fun `IT-UPL-014 Cognitoの一時的なエラーが再試行され回復すれば成功し続けば CREDENTIALS_ERROR`() {
        // (a) two transient errors, then success
        val a = newEnv()
        repeat(2) { a.cognito.credFailures.addLast(CredentialsException(transient = true, message = "throttled")) }
        val fa = a.photo("a.jpg")

        assertEquals("IT-UPL-014 a outcome", Outcome.Uploaded(false), a.process(fa))

        assertEquals("IT-UPL-014 a waits", 2, a.sleeps.size)
        assertTrue("IT-UPL-014 a first wait", ms(a.sleeps[0]) in 800..1200)
        assertTrue("IT-UPL-014 a second wait", ms(a.sleeps[1]) in 1600..2400)
        assertEquals("IT-UPL-014 a attempts", 3, rec(a, fa).attemptCount)
        assertEquals("IT-UPL-014 a status", PhotoStatus.UPLOADED, rec(a, fa).status)

        // (b) every attempt fails
        val b = newEnv()
        b.cognito.credFailureAlways = CredentialsException(transient = true, message = "down")
        val fb = b.photo("a.jpg")

        assertEquals("IT-UPL-014 b outcome", failed(ErrorCode.CREDENTIALS_ERROR), b.process(fb))

        val r = rec(b, fb)
        assertEquals("IT-UPL-014 b code", "CREDENTIALS_ERROR", r.errorCode)
        assertEquals("IT-UPL-014 b attempts", 4, r.attemptCount)
        assertEquals("IT-UPL-014 b PutObject was never reached", 0, b.putter.calls.size)
    }

    @Test
    fun `IT-UPL-015 Cognitoの恒久的な拒否と設定不足は再試行されずCREDENTIALS_ERRORになる`() {
        listOf("NotAuthorizedException", "ResourceNotFoundException").forEach { name ->
            val e = newEnv()
            e.cognito.idFailureAlways = CredentialsException(transient = false, message = "GetId failed: $name")
            val f = e.photo("a.jpg")

            assertEquals("IT-UPL-015 $name outcome", failed(ErrorCode.CREDENTIALS_ERROR), e.process(f))

            assertTrue("IT-UPL-015 $name no retry", e.sleeps.isEmpty())
            assertEquals("IT-UPL-015 $name attempts", 1, rec(e, f).attemptCount)
            assertEquals("IT-UPL-015 $name PutObject", 0, e.putter.calls.size)
        }
        // (c) region / identity pool not set
        val c = newEnv(withSettings = false)
        val fc = c.photo("a.jpg")
        assertEquals("IT-UPL-015 c outcome", failed(ErrorCode.CREDENTIALS_ERROR), c.process(fc))
        assertTrue("IT-UPL-015 c no retry", c.sleeps.isEmpty())
        assertEquals("IT-UPL-015 c attempts", 1, rec(c, fc).attemptCount)
        assertEquals("IT-UPL-015 c PutObject", 0, c.putter.calls.size)
        assertEquals("IT-UPL-015 c no Cognito call", 0, c.cognito.calls.size)
    }

    @Test
    fun `IT-UPL-016 S3のサーバー側エラーが最大4回まで再試行され尽きるとUPLOAD_SERVER_ERROR`() {
        listOf("SlowDown" to 503, "InternalError" to 500, "TooManyRequests" to 429, "RequestTimeout" to 400).forEach { (code, status) ->
            // (a) fail twice, then succeed
            val a = newEnv()
            a.putter.behavior = { n, _ -> if (n <= 2) s3Error(code, status) else null }
            val fa = a.photo("a.jpg")
            assertEquals("IT-UPL-016 $code a outcome", Outcome.Uploaded(false), a.process(fa))
            assertEquals("IT-UPL-016 $code a attempts", 3, rec(a, fa).attemptCount)

            // (b) fail every time
            val b = newEnv()
            b.putter.behavior = { _, _ -> s3Error(code, status) }
            val fb = b.photo("a.jpg")
            assertEquals("IT-UPL-016 $code b outcome", failed(ErrorCode.UPLOAD_SERVER_ERROR), b.process(fb))
            assertEquals("IT-UPL-016 $code b PutObject", 4, b.putter.calls.size)
            assertEquals("IT-UPL-016 $code b waits", 3, b.sleeps.size)
            val r = rec(b, fb)
            assertEquals("IT-UPL-016 $code b status", PhotoStatus.FAILED, r.status)
            assertEquals("IT-UPL-016 $code b code", "UPLOAD_SERVER_ERROR", r.errorCode)
            assertEquals("IT-UPL-016 $code b attempts", 4, r.attemptCount)
            assertNotNull("IT-UPL-016 $code b label kept", r.label)
            assertNotNull("IT-UPL-016 $code b key kept", r.s3Key)
        }
    }

    @Test
    fun `IT-UPL-017 通信エラーが再試行され試行ごとにストリームを開き直す`() {
        // success on the second attempt, after a connection that broke mid-body
        val a = newEnv()
        a.putter.partialBytesBeforeFailure = 3
        a.putter.behavior = { n, _ -> if (n == 1) IOException("connection reset") else null }
        val bytes = IntegrationKit.defaultBytes("a.jpg")
        val fa = a.photo("a.jpg", bytes = bytes)

        assertEquals("IT-UPL-017 a outcome", Outcome.Uploaded(false), a.process(fa))

        assertEquals("IT-UPL-017 a one open per attempt", 2, a.source.opened.size)
        assertEquals(
            "IT-UPL-017 a first attempt read a part",
            3,
            a.putter.calls[0]
                .body.size,
        )
        assertArrayEquals("IT-UPL-017 a second attempt sent the whole file", bytes, a.putter.calls[1].body)

        // every attempt fails
        val b = newEnv()
        b.putter.behavior = { _, _ -> IOException("timeout") }
        val fb = b.photo("a.jpg")
        assertEquals("IT-UPL-017 b outcome", failed(ErrorCode.UPLOAD_NETWORK_ERROR), b.process(fb))
        assertEquals("IT-UPL-017 b attempts", 4, rec(b, fb).attemptCount)
        assertEquals("IT-UPL-017 b opens", 4, b.source.opened.size)
    }

    @Test
    fun `IT-UPL-018 403は再試行されずUPLOAD_FORBIDDENになる`() {
        val e = newEnv()
        e.putter.behavior = { _, _ -> s3Error("AccessDenied", 403) }
        val f = e.photo("a.jpg")

        assertEquals("IT-UPL-018 outcome", failed(ErrorCode.UPLOAD_FORBIDDEN), e.process(f))

        assertEquals("IT-UPL-018 PutObject", 1, e.putter.calls.size)
        val r = rec(e, f)
        assertEquals("IT-UPL-018 attempts", 1, r.attemptCount)
        assertEquals("IT-UPL-018 status", PhotoStatus.FAILED, r.status)
        assertEquals("IT-UPL-018 code", "UPLOAD_FORBIDDEN", r.errorCode)
    }

    @Test
    fun `IT-UPL-019 バケットなしとリージョン違いは再試行されずUPLOAD_BUCKET_ERRORになる`() {
        listOf(
            "NoSuchBucket" to 404,
            "Redirect" to 301,
            "PermanentRedirect" to 301,
            "AuthorizationHeaderMalformed" to 400,
            "IllegalLocationConstraintException" to 400,
        ).forEach { (code, status) ->
            val e = newEnv()
            e.putter.behavior = { _, _ -> s3Error(code, status) }
            val f = e.photo("a.jpg")

            assertEquals("IT-UPL-019 $code outcome", failed(ErrorCode.UPLOAD_BUCKET_ERROR), e.process(f))

            assertEquals("IT-UPL-019 $code PutObject", 1, e.putter.calls.size)
            val r = rec(e, f)
            assertEquals("IT-UPL-019 $code attempts", 1, r.attemptCount)
            assertEquals("IT-UPL-019 $code status", PhotoStatus.FAILED, r.status)
            assertTrue("IT-UPL-019 $code message keeps the code", r.errorMessage!!.contains(code))
        }
    }

    @Test
    fun `IT-UPL-020 分類できない失敗はUPLOAD_UNKNOWN_ERRORで再試行されず次の写真に進める`() {
        listOf<Pair<String, Exception>>(
            "EntityTooLarge" to s3Error("EntityTooLarge", 400),
            "IllegalArgumentException" to IllegalArgumentException("bad argument"),
        ).forEach { (name, error) ->
            val e = newEnv()
            e.putter.behavior = { n, _ -> if (n == 1) error else null }
            val f = e.photo("a.jpg")

            assertEquals("IT-UPL-020 $name outcome", failed(ErrorCode.UPLOAD_UNKNOWN_ERROR), e.process(f))

            assertEquals("IT-UPL-020 $name PutObject", 1, e.putter.calls.size)
            assertEquals("IT-UPL-020 $name attempts", 1, rec(e, f).attemptCount)
            assertEquals("IT-UPL-020 $name next photo", Outcome.Uploaded(false), e.process(e.photo("b.jpg")))
        }
    }

    @Test
    fun `IT-UPL-021 オフラインでは即座にNETWORK_UNAVAILABLEで失敗し何も呼ばれない`() {
        val e = newEnv()
        e.online = false
        val f = e.photo("a.jpg")

        assertEquals("IT-UPL-021 outcome", failed(ErrorCode.NETWORK_UNAVAILABLE), e.process(f))

        assertEquals("IT-UPL-021 Cognito", 0, e.cognito.calls.size)
        assertEquals("IT-UPL-021 PutObject", 0, e.putter.calls.size)
        assertEquals("IT-UPL-021 open", 0, e.source.opened.size)
        assertTrue("IT-UPL-021 sleep", e.sleeps.isEmpty())
        val r = rec(e, f)
        assertEquals("IT-UPL-021 status", PhotoStatus.FAILED, r.status)
        assertEquals("IT-UPL-021 attempts", 0, r.attemptCount)
        assertNotNull("IT-UPL-021 label saved for the resend", r.label)
        assertNotNull("IT-UPL-021 key saved for the resend", r.s3Key)
    }

    @Test
    fun `IT-UPL-022 送信直前にファイルが消えるとFILE_NOT_FOUNDで失敗し再試行しない`() {
        // (a) size known: the failure is at the send attempt
        val a = newEnv()
        a.source.missing += "a.jpg"
        val fa = a.photo("a.jpg")
        assertEquals("IT-UPL-022 a outcome", failed(ErrorCode.FILE_NOT_FOUND), a.process(fa))
        assertEquals("IT-UPL-022 a attempts", 1, rec(a, fa).attemptCount)
        assertEquals("IT-UPL-022 a status", PhotoStatus.FAILED, rec(a, fa).status)
        assertTrue("IT-UPL-022 a no retry", a.sleeps.isEmpty())

        // (b) size unknown: the failure is while counting
        val b = newEnv()
        b.source.missing += "a.jpg"
        val fb = b.photo("a.jpg", sizeKnown = false)
        assertEquals("IT-UPL-022 b outcome", failed(ErrorCode.FILE_NOT_FOUND), b.process(fb))
        assertEquals("IT-UPL-022 b attempts", 0, rec(b, fb).attemptCount)
        assertEquals("IT-UPL-022 b status", PhotoStatus.FAILED, rec(b, fb).status)
        assertTrue("IT-UPL-022 b no retry", b.sleeps.isEmpty())

        // the run goes on
        a.source.missing.clear()
        assertEquals("IT-UPL-022 the next photo", Outcome.Uploaded(false), a.process(a.photo("b.jpg")))
    }

    @Test
    fun `IT-UPL-023 試行回数が実行をまたいで累積しエラーメッセージは500文字以内で機密を含まない`() {
        val e = newEnv()
        e.putter.behavior = { _, _ -> s3Error("SlowDown", 503, message = "x".repeat(1000)) }
        val f = e.photo("a.jpg")

        assertEquals("IT-UPL-023 first outcome", failed(ErrorCode.UPLOAD_SERVER_ERROR), e.process(f))

        val first = rec(e, f)
        assertEquals("IT-UPL-023 first status", PhotoStatus.FAILED, first.status)
        assertEquals("IT-UPL-023 first attempts", 4, first.attemptCount)
        assertTrue("IT-UPL-023 message is cut to 500", first.errorMessage!!.length in 1..500)

        e.putter.behavior = { _, _ -> null }
        assertEquals("IT-UPL-023 second outcome", Outcome.Uploaded(false), e.process(f))

        val second = rec(e, f)
        assertEquals("IT-UPL-023 second status", PhotoStatus.UPLOADED, second.status)
        assertEquals("IT-UPL-023 attempts accumulate", 5, second.attemptCount)
        assertNull("IT-UPL-023 error_code cleared", second.errorCode)
        assertNull("IT-UPL-023 error_message cleared", second.errorMessage)
        assertNoSecrets("IT-UPL-023", e, first, second)
    }

    @Test
    fun `IT-UPL-024 再試行の待機中に取り消されても記録は失敗にならず次回に再送できる`() {
        val e = newEnv()
        e.putter.behavior = { n, _ -> if (n == 1) IOException("reset") else null }
        e.sleepHook = {
            currentCoroutineContext().cancel()
            awaitCancellation()
        }
        val f = e.photo("a.jpg")

        assertThrows("IT-UPL-024 the cancellation propagates", CancellationException::class.java) { e.process(f) }

        val after = rec(e, f)
        assertNotEquals("IT-UPL-024 not recorded as failed", PhotoStatus.FAILED, after.status)
        assertNotNull("IT-UPL-024 label saved", after.label)
        assertNotNull("IT-UPL-024 key saved", after.s3Key)
        val classifications = e.classifier.callCount.get()

        e.sleepHook = {}
        assertEquals("IT-UPL-024 resend", Outcome.Uploaded(false), e.process(f))
        assertEquals("IT-UPL-024 no second inference", classifications, e.classifier.callCount.get())
        assertEquals(
            "IT-UPL-024 same key",
            after.s3Key,
            e.putter.calls
                .last()
                .target.key,
        )
        assertEquals(
            "IT-UPL-024 same key as the interrupted attempt",
            e.putter.calls
                .first()
                .target.key,
            e.putter.calls
                .last()
                .target.key,
        )
        assertEquals("IT-UPL-024 status", PhotoStatus.UPLOADED, rec(e, f).status)
    }

    @Test
    fun `IT-UPL-025 失敗の記録が次回にPENDINGへ戻り成功でUPLOADEDになる`() {
        class Scenario(
            val name: String,
            val expected: ErrorCode,
            val classified: Boolean,
            val setup: (IntegrationEnv) -> Unit,
            val fix: (IntegrationEnv) -> Unit,
        )
        val file = "p.jpg"
        val scenarios =
            listOf(
                Scenario("expired in a row", ErrorCode.CREDENTIALS_ERROR, true, {
                    it.putter.behavior =
                        { _, _ -> s3Error("ExpiredToken", 400) }
                }, { it.putter.behavior = { _, _ -> null } }),
                Scenario(
                    "cognito refused",
                    ErrorCode.CREDENTIALS_ERROR,
                    true,
                    { it.cognito.idFailureAlways = CredentialsException(false, "refused") },
                    { it.cognito.idFailureAlways = null },
                ),
                Scenario("5xx", ErrorCode.UPLOAD_SERVER_ERROR, true, { it.putter.behavior = { _, _ -> s3Error("SlowDown", 503) } }, {
                    it.putter.behavior =
                        { _, _ -> null }
                }),
                Scenario("network", ErrorCode.UPLOAD_NETWORK_ERROR, true, { it.putter.behavior = { _, _ -> IOException("reset") } }, {
                    it.putter.behavior =
                        { _, _ -> null }
                }),
                Scenario("403", ErrorCode.UPLOAD_FORBIDDEN, true, { it.putter.behavior = { _, _ -> s3Error("AccessDenied", 403) } }, {
                    it.putter.behavior =
                        { _, _ -> null }
                }),
                Scenario("bucket", ErrorCode.UPLOAD_BUCKET_ERROR, true, { it.putter.behavior = { _, _ -> s3Error("NoSuchBucket", 404) } }, {
                    it.putter.behavior =
                        { _, _ -> null }
                }),
                Scenario("unknown", ErrorCode.UPLOAD_UNKNOWN_ERROR, true, {
                    it.putter.behavior = {
                        _,
                        _,
                        ->
                        IllegalStateException("odd")
                    }
                }, {
                    it.putter.behavior =
                        { _, _ -> null }
                }),
                Scenario("offline", ErrorCode.NETWORK_UNAVAILABLE, true, { it.online = false }, { it.online = true }),
                Scenario("file gone", ErrorCode.FILE_NOT_FOUND, true, { it.source.missing += file }, { it.source.missing.clear() }),
                Scenario(
                    "decode failure",
                    ErrorCode.DECODE_ERROR,
                    false,
                    { it.source.undecodable += file },
                    { it.source.undecodable.clear() },
                ),
            )
        scenarios.forEach { s ->
            val id = "IT-UPL-025 ${s.name}"
            val e = newEnv()
            val f = e.photo(file)
            s.setup(e)

            assertEquals("$id outcome", failed(s.expected), e.process(f))
            val failedRecord = rec(e, f)
            assertEquals("$id status", PhotoStatus.FAILED, failedRecord.status)
            assertEquals("$id error_code", s.expected.code, failedRecord.errorCode)

            s.fix(e)
            val seen = AtomicReference<PhotoRecordEntity?>()
            val observe = { seen.set(e.record(f)) }
            if (s.classified) e.onNetworkCheck = observe else e.source.onDecode = { observe() }
            assertEquals("$id resend outcome", Outcome.Uploaded(false), e.process(f))

            val atStart = checkNotNull(seen.get()) { "$id: the second run did not start" }
            assertEquals("$id PENDING at the start of the second run", PhotoStatus.PENDING, atStart.status)
            if (s.classified) {
                assertEquals("$id label kept", failedRecord.label, atStart.label)
                assertEquals("$id key kept", failedRecord.s3Key, atStart.s3Key)
            }
            val done = rec(e, f)
            assertEquals("$id final status", PhotoStatus.UPLOADED, done.status)
            assertNull("$id error_code cleared", done.errorCode)
            assertNull("$id error_message cleared", done.errorMessage)
        }
    }

    @Test
    fun `IT-UPL-026 再試行の待ち時間が1秒2秒4秒を基準に揺らぎの範囲で並ぶ`() {
        val e = newEnv()
        e.putter.behavior = { _, _ -> s3Error("SlowDown", 503) }

        e.process(e.photo("a.jpg"))

        assertEquals("IT-UPL-026 PutObject", 4, e.putter.calls.size)
        assertEquals("IT-UPL-026 no wait after the last failure", 3, e.sleeps.size)
        assertTrue("IT-UPL-026 first ${e.sleeps[0]}", ms(e.sleeps[0]) in 800..1200)
        assertTrue("IT-UPL-026 second ${e.sleeps[1]}", ms(e.sleeps[1]) in 1600..2400)
        assertTrue("IT-UPL-026 third ${e.sleeps[2]}", ms(e.sleeps[2]) in 3200..4800)
    }

    @Test
    fun `IT-UPL-027 再送は同じキーで同名の別写真は別のキーになる`() {
        // (a) a resend keeps the key
        val a = newEnv()
        a.putter.behavior = { n, _ -> if (n <= 4) IOException("down") else null }
        val fa = a.photo("IMG_0001.jpg")
        assertEquals("IT-UPL-027 a first", failed(ErrorCode.UPLOAD_NETWORK_ERROR), a.process(fa))
        assertEquals("IT-UPL-027 a second", Outcome.Uploaded(false), a.process(fa))
        val keys =
            a.putter.calls
                .map { it.target.key }
                .toSet()
        assertEquals("IT-UPL-027 a same key every time", 1, keys.size)
        assertEquals("IT-UPL-027 a uid made once", 1, a.ids.calls)

        // (b) two photos with the same name are different objects
        val b = newEnv()
        val f1 = b.photo("IMG_0001.jpg", docId = "folder1/IMG_0001.jpg")
        val f2 = b.photo("IMG_0001.jpg", docId = "folder2/IMG_0001.jpg")
        b.process(f1)
        b.process(f2)
        val (k1, k2) = b.putter.calls.map { it.target.key }
        assertNotEquals("IT-UPL-027 b keys differ", k1, k2)
        assertNotEquals("IT-UPL-027 b uid differs", k1.substringAfterLast('/').split("_")[1], k2.substringAfterLast('/').split("_")[1])
    }
}
