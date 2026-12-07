package com.snapsort.upload

import android.os.ParcelFileDescriptor
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import aws.smithy.kotlin.runtime.ServiceException
import aws.smithy.kotlin.runtime.auth.awscredentials.Credentials
import com.snapsort.common.AppLogger
import com.snapsort.common.Clock
import com.snapsort.common.ErrorCode
import com.snapsort.data.S3Settings
import com.snapsort.data.SettingsRepository
import com.snapsort.testutil.RecordingPutter
import com.snapsort.testutil.TempFiles
import com.snapsort.testutil.TestSupport
import com.snapsort.testutil.awaitUntil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import aws.smithy.kotlin.runtime.time.Instant as SdkInstant

/**
 * 結合テスト: S3 送信フロー（docs/tests/integration/upload-flow.md, android-instrumented の IT-UPL-028..030）。
 *
 * 実物の AWS SDK クライアントで AWS の公開エンドポイントへ接続する（インターネット接続が必要。接続できない環境では
 * 実行しない前提で、各ケースの先頭で接続を確認して明示的に失敗させる）。実在しない ID プールと偽の認証情報だけを使い、
 * 実認証情報は使わない。バケット名は実在しないランダム値で、実バケットには書き込めない。
 * 関数名は API 29 以下の DEX 制約を避けるため snake_case（先頭がケース ID）。
 */
@RunWith(AndroidJUnit4::class)
class UploadFlowInstrumentedTest {
    private lateinit var temp: TempFiles
    private lateinit var scope: CoroutineScope
    private val logLines = CopyOnWriteArrayList<String>()
    private val logger = AppLogger(sink = { _, _, message, _ -> logLines += message })

    @Before
    fun setUp() {
        temp = TempFiles("it-upl")
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun tearDown() {
        scope.cancel()
        temp.cleanup()
    }

    @Test
    fun it_upl_028_real_cognito_rejects_a_missing_pool_permanently_and_the_uploader_does_not_retry() {
        requireInternet()
        runBlocking {
            withTimeout(TIMEOUT_MS) {
                // step 1: the real SdkCognitoApi, called directly
                val thrown = runCatching { SdkCognitoApi().getId(REGION, MISSING_POOL) }.exceptionOrNull()
                val failure = checkNotNull(thrown as? CredentialsException) { "GetId must fail with CredentialsException, was $thrown" }
                assertFalse("a missing pool is a permanent failure", failure.transient)
                assertTrue("the cause is the service's answer (the call is unsigned): ${failure.cause}", failure.cause is ServiceException)
                assertFalse("the exception message has no pool id", failure.message.orEmpty().contains(MISSING_POOL))

                // step 2: through CognitoCredentialsProvider and S3Uploader (PutObject is a fake that must not be reached)
                val provider = CognitoCredentialsProvider(settings(MISSING_POOL), SdkCognitoApi(), Clock.SYSTEM, logger)
                val putter = RecordingPutter()
                val slept = CopyOnWriteArrayList<Duration>()
                val uploader = uploaderOf(provider, putter, slept)

                val result = uploader.upload(request(photoBytes(), BUCKET))

                assertTrue("the upload fails: $result", result is UploadResult.Failure)
                val failed = result as UploadResult.Failure
                assertEquals(ErrorCode.CREDENTIALS_ERROR, failed.code)
                assertEquals("one attempt, no retry", 1, failed.attempts)
                assertTrue("no wait between attempts: $slept", slept.isEmpty())
                assertTrue("PutObject is never reached", putter.calls.isEmpty())
                assertFalse("the failure message has no pool id: ${failed.message}", failed.message.orEmpty().contains(MISSING_POOL))
                assertTrue("the logs never carry the full pool id", logLines.none { it.contains(MISSING_POOL_UUID) })
            }
        }
    }

    @Test
    fun it_upl_029_real_s3_rejects_fake_credentials_as_expired_and_fails_after_one_refresh() {
        requireInternet()
        runBlocking {
            withTimeout(TIMEOUT_MS) {
                val cognito = FakeCognitoApi()
                val provider = CognitoCredentialsProvider(settings(DUMMY_POOL), cognito, Clock.SYSTEM, logger)
                val s3 = TimingPutter(SdkObjectPutter(S3ClientFactory(provider)))
                val slept = CopyOnWriteArrayList<Duration>()
                val uploader = uploaderOf(provider, s3, slept)
                val missingBucket = "snapsort-it-" + UUID.randomUUID()

                val result = uploader.upload(request(photoBytes(), missingBucket))

                assertTrue("the upload fails: $result", result is UploadResult.Failure)
                val failed = result as UploadResult.Failure
                assertEquals(ErrorCode.CREDENTIALS_ERROR, failed.code)
                assertEquals("the refresh does not count as an attempt", 1, failed.attempts)

                assertEquals("S3 is called twice: once, and once after the refresh", 2, s3.durationsMs.size)
                s3.errors.forEach { error ->
                    val kind = UploadErrorMapper.classify(error)
                    assertEquals("S3's answer is expired credentials: $error", UploadErrorKind.EXPIRED_CREDENTIALS, kind)
                }
                assertEquals("credentials are fetched, dropped, fetched again", 2, cognito.credentialCalls.get())
                assertEquals("the guest identity is created once and reused", 1, cognito.idCalls.get())
                assertTrue("the SDK does not retry and the uploader does not wait: $slept", slept.isEmpty())
                assertTrue("no call hits the 10 s connect timeout: ${s3.durationsMs}", s3.durationsMs.all { it < CONNECT_TIMEOUT_MS })
            }
        }
    }

    @Test
    fun it_upl_030_real_network_checker_follows_the_connectivity_of_the_device() {
        requireInternet()
        val checker = AndroidNetworkChecker(TestSupport.target)
        try {
            shell("svc wifi disable")
            shell("svc data disable")
            runBlocking { awaitUntil("the device to go offline", NETWORK_SWITCH_TIMEOUT_MS) { !checker.isConnected() } }
            assertFalse("offline", checker.isConnected())
        } finally {
            shell("svc wifi enable")
            shell("svc data enable")
            runBlocking { awaitUntil("the network to come back", NETWORK_SWITCH_TIMEOUT_MS) { checker.isConnected() } }
        }
        assertTrue("online again", checker.isConnected())
    }

    private fun requireInternet() {
        val online = AndroidNetworkChecker(TestSupport.target).isConnected()
        assertTrue("The device must be online: these cases call real AWS endpoints (upload-flow, test environment).", online)
    }

    private fun shell(command: String) {
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
    }

    /** Settings (in a temporary DataStore file) for the pool under test: the real settings of the app are not touched. */
    private suspend fun settings(pool: String): SettingsRepository {
        val store = PreferenceDataStoreFactory.create(scope = scope) { temp.file("settings.preferences_pb") }
        return SettingsRepository(store).also { it.saveS3(S3Settings(REGION, BUCKET, "snapsort", pool, 0.5f)) }
    }

    private fun uploaderOf(
        credentials: CognitoCredentialsProvider,
        putter: ObjectPutter,
        slept: MutableList<Duration>,
    ) = S3Uploader(AndroidNetworkChecker(TestSupport.target), credentials, putter, RetryPolicy(), logger, sleep = { slept += it })

    private fun photoBytes(): ByteArray = TestSupport.readTestAsset("images/empty.jpg")

    private fun request(
        bytes: ByteArray,
        bucket: String,
    ) = UploadRequest(
        target = UploadTarget(REGION, bucket, "snapsort/unknown/it-upl.jpg", "image/jpeg", mapOf("label" to "unknown")),
        sizeBytes = bytes.size.toLong(),
        source = StreamOpener { ByteArrayInputStream(bytes) },
    )

    /** Fake Cognito: obviously fake credentials valid for 60 minutes, and a count of the calls. */
    private class FakeCognitoApi : CognitoApi {
        val idCalls = AtomicInteger()
        val credentialCalls = AtomicInteger()

        override suspend fun getId(
            region: String,
            identityPoolId: String,
        ): String {
            idCalls.incrementAndGet()
            return "$region:00000000-0000-4000-8000-0000000000aa"
        }

        override suspend fun getCredentials(
            region: String,
            identityId: String,
        ): Credentials {
            credentialCalls.incrementAndGet()
            return Credentials(
                accessKeyId = "AKIAFAKEFAKEFAKEFAKE",
                secretAccessKey = "SECRET-DO-NOT-LOG-SECRET-DO-NOT-LOG0",
                sessionToken = "TOKEN-DO-NOT-LOG",
                expiration = SdkInstant.fromEpochSeconds(System.currentTimeMillis() / MILLIS_PER_SECOND + SIXTY_MINUTES_SECONDS, 0),
            )
        }
    }

    /** Wraps the real PutObject: records how long each call took and what it threw. */
    private class TimingPutter(
        private val inner: ObjectPutter,
    ) : ObjectPutter {
        val durationsMs = CopyOnWriteArrayList<Long>()
        val errors = CopyOnWriteArrayList<Throwable>()

        override suspend fun put(
            target: UploadTarget,
            body: InputStream,
            contentLength: Long,
        ) {
            val startedNs = System.nanoTime()
            try {
                inner.put(target, body, contentLength)
            } catch (e: Throwable) {
                errors += e
                throw e
            } finally {
                durationsMs += (System.nanoTime() - startedNs) / NANOS_PER_MILLI
            }
        }
    }

    private companion object {
        const val REGION = "ap-northeast-1"
        const val BUCKET = "snapsort-test"
        const val MISSING_POOL_UUID = "00000000-0000-0000-0000-000000000000"
        const val MISSING_POOL = "ap-northeast-1:$MISSING_POOL_UUID"
        const val DUMMY_POOL = "ap-northeast-1:11111111-1111-4111-8111-111111111111"
        const val TIMEOUT_MS = 90_000L
        const val CONNECT_TIMEOUT_MS = 10_000L
        const val NETWORK_SWITCH_TIMEOUT_MS = 30_000L
        const val MILLIS_PER_SECOND = 1_000L
        const val SIXTY_MINUTES_SECONDS = 3_600L
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
