package com.snapsort.upload

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import aws.smithy.kotlin.runtime.auth.awscredentials.Credentials
import aws.smithy.kotlin.runtime.time.Instant
import com.snapsort.common.AppLogger
import com.snapsort.common.Clock
import com.snapsort.data.S3Settings
import com.snapsort.data.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.ZoneOffset

class CognitoCredentialsProviderTest {
    @TempDir
    lateinit var dir: File

    private lateinit var scope: CoroutineScope
    private lateinit var settings: SettingsRepository

    private var now = 1_000_000_000_000L
    private val clock =
        object : Clock {
            override fun nowMillis() = now

            override fun zone() = ZoneOffset.UTC
        }
    private val logger = AppLogger(clock = clock, sink = { _, _, _, _ -> }, debugEnabled = false)

    private val pool = "ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef"

    /** Records calls; each credentials fetch returns keys numbered by call, valid for [validMillis]. */
    private inner class FakeApi : CognitoApi {
        val calls = mutableListOf<String>()
        var nextIdentity = 1
        var validMillis = 60 * 60 * 1000L
        var notFoundTimes = 0
        var getIdError: Exception? = null

        override suspend fun getId(
            region: String,
            identityPoolId: String,
        ): String {
            calls += "GetId($region,$identityPoolId)"
            getIdError?.let { throw it }
            return "$region:identity-${nextIdentity++}"
        }

        override suspend fun getCredentials(
            region: String,
            identityId: String,
        ): Credentials {
            calls += "GetCredentials($identityId)"
            if (notFoundTimes > 0) {
                notFoundTimes--
                throw CognitoIdentityNotFoundException()
            }
            return Credentials(
                accessKeyId = "AKIA${calls.size}",
                secretAccessKey = "secret",
                sessionToken = "token",
                expiration = (now + validMillis).let { Instant.fromEpochSeconds(it / 1000, ((it % 1000) * 1_000_000).toInt()) },
            )
        }
    }

    private val api = FakeApi()
    private lateinit var provider: CognitoCredentialsProvider

    @BeforeEach
    fun setUp() =
        runTest {
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(dir, "s.preferences_pb") })
            settings.saveS3(S3Settings("ap-northeast-1", "bucket", "prefix", pool, 0.5f))
            provider = CognitoCredentialsProvider(settings, api, clock, logger)
        }

    @AfterEach
    fun tearDown() = scope.cancel()

    @Test
    fun `first call gets an identity, saves it and fetches credentials`() =
        runTest {
            val c = provider.current()
            assertEquals(listOf("GetId(ap-northeast-1,$pool)", "GetCredentials(ap-northeast-1:identity-1)"), api.calls)
            assertEquals("ap-northeast-1:identity-1", settings.current().cognitoIdentityId)
            assertEquals("AKIA2", c.accessKeyId)
        }

    @Test
    fun `saved identity is reused without GetId`() =
        runTest {
            settings.saveCognitoIdentityId("ap-northeast-1:saved")
            provider.current()
            assertEquals(listOf("GetCredentials(ap-northeast-1:saved)"), api.calls)
        }

    @Test
    fun `cached credentials are reused until 5 minutes before expiry`() =
        runTest {
            val first = provider.current()
            now += 54 * 60 * 1000L // 6 minutes left
            assertEquals(first, provider.current())
            assertEquals(2, api.calls.size)

            now += 1 * 60 * 1000L // exactly 5 minutes left: refresh
            val second = provider.current()
            assertEquals(3, api.calls.size)
            assertEquals("GetCredentials(ap-northeast-1:identity-1)", api.calls.last())
            assertTrue(first.accessKeyId != second.accessKeyId)
        }

    @Test
    fun `invalidate forces a new fetch`() =
        runTest {
            provider.current()
            provider.invalidate()
            provider.current()
            assertEquals(3, api.calls.size)
        }

    @Test
    fun `fresh ignores the cache`() =
        runTest {
            provider.current()
            provider.fresh()
            assertEquals(3, api.calls.size)
        }

    @Test
    fun `changing the pool does not reuse the old cache`() =
        runTest {
            provider.current()
            val other = "ap-northeast-1:aaaaaaaa-90ab-cdef-1234-567890abcdef"
            settings.saveS3(S3Settings("ap-northeast-1", "bucket", "prefix", other, 0.5f))
            provider.current()
            assertEquals("GetId(ap-northeast-1,$other)", api.calls[2])
        }

    @Test
    fun `identity not found is replaced once`() =
        runTest {
            settings.saveCognitoIdentityId("ap-northeast-1:stale")
            api.notFoundTimes = 1
            provider.current()
            assertEquals(
                listOf(
                    "GetCredentials(ap-northeast-1:stale)",
                    "GetId(ap-northeast-1,$pool)",
                    "GetCredentials(ap-northeast-1:identity-1)",
                ),
                api.calls,
            )
            assertEquals("ap-northeast-1:identity-1", settings.current().cognitoIdentityId)
        }

    @Test
    fun `identity not found twice is a permanent credentials error`() =
        runTest {
            api.notFoundTimes = 2
            val e = assertThrows<CredentialsException> { provider.current() }
            assertFalse(e.transient)
        }

    @Test
    fun `missing settings is a permanent credentials error`() =
        runTest {
            val empty = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(dir, "empty.preferences_pb") })
            val e = assertThrows<CredentialsException> { CognitoCredentialsProvider(empty, api, clock, logger).current() }
            assertFalse(e.transient)
            assertTrue(api.calls.isEmpty())
        }

    @Test
    fun `GetId failures pass through and nothing is cached or saved`() =
        runTest {
            api.getIdError = CredentialsException(true, "throttled")
            val e = assertThrows<CredentialsException> { provider.current() }
            assertTrue(e.transient)
            assertNull(settings.current().cognitoIdentityId)
            api.getIdError = null
            provider.current()
            assertEquals(3, api.calls.size)
        }

    @Test
    fun `credentials without expiration are never cached`() =
        runTest {
            var fetches = 0
            val noExpiry =
                object : CognitoApi by api {
                    override suspend fun getCredentials(
                        region: String,
                        identityId: String,
                    ): Credentials {
                        fetches++
                        return Credentials("A", "S", "T")
                    }
                }
            val p = CognitoCredentialsProvider(settings, noExpiry, clock, logger)
            p.current()
            p.current()
            assertEquals(2, fetches)
        }

    // ---- spec-traceable cases (docs/tests/unit/cognito-credentials-provider.md) ----

    private val ms = 60 * 1000L
    private val hour = 60 * ms

    private fun gets(a: FakeApi = api) = a.calls.count { it.startsWith("GetCredentials") }

    private fun ids(a: FakeApi = api) = a.calls.count { it.startsWith("GetId") }

    @Test
    fun `UT-COG-001 ゲスト ID が未保存なら GetId して保存し 認証情報を取得する`() =
        runTest {
            val c = provider.current()
            assertEquals(
                listOf("GetId(ap-northeast-1,$pool)", "GetCredentials(ap-northeast-1:identity-1)"),
                api.calls,
                "UT-COG-001",
            )
            assertEquals("ap-northeast-1:identity-1", settings.current().cognitoIdentityId, "UT-COG-001")
            assertEquals("AKIA2", c.accessKeyId, "UT-COG-001")
        }

    @Test
    fun `UT-COG-002 保存済みのゲスト ID があれば GetId を呼ばない`() =
        runTest {
            settings.saveCognitoIdentityId("ap-northeast-1:guest-1")
            provider.current()
            assertEquals(listOf("GetCredentials(ap-northeast-1:guest-1)"), api.calls, "UT-COG-002")
            assertEquals("ap-northeast-1:guest-1", settings.current().cognitoIdentityId, "UT-COG-002")
        }

    @Test
    fun `UT-COG-003 有効期限まで余裕があればキャッシュを返す`() =
        runTest {
            val first = provider.current()
            now += 10 * ms
            val second = provider.current()
            assertEquals(1, gets(), "UT-COG-003")
            assertEquals(first, second, "UT-COG-003")
        }

    @Test
    fun `UT-COG-004 有効期限の 5 分前が境界`() =
        runTest {
            val start = now
            for (valid in listOf(hour, hour + 500L)) {
                for ((remaining, refetch) in listOf((5 * ms + 1) to false, (5 * ms) to true, (4 * ms + 59_000L) to true)) {
                    now = start
                    val a = FakeApi().also { it.validMillis = valid }
                    val p = CognitoCredentialsProvider(settings, a, clock, logger)
                    val first = p.current()
                    val g0 = gets(a)
                    now = start + valid - remaining
                    val second = p.current()
                    val label = "UT-COG-004 valid=$valid remaining=$remaining"
                    if (refetch) {
                        assertEquals(g0 + 1, gets(a), label)
                        assertTrue(first != second, label)
                    } else {
                        assertEquals(g0, gets(a), label)
                        assertEquals(first, second, label)
                    }
                }
            }
        }

    @Test
    fun `UT-COG-005 期限切れの認証情報は取り直す`() =
        runTest {
            val first = provider.current()
            now += 2 * hour
            val second = provider.current()
            val third = provider.current()
            assertTrue(first != second, "UT-COG-005")
            assertEquals(second, third, "UT-COG-005")
            assertEquals(2, gets(), "UT-COG-005")
        }

    @Test
    fun `UT-COG-006 有効期限のない認証情報はキャッシュしない`() =
        runTest {
            var fetches = 0
            val noExpiry =
                object : CognitoApi by api {
                    override suspend fun getCredentials(
                        region: String,
                        identityId: String,
                    ): Credentials {
                        fetches++
                        return Credentials("A", "S", "T", null)
                    }
                }
            val p = CognitoCredentialsProvider(settings, noExpiry, clock, logger)
            repeat(3) { p.current() }
            assertEquals(3, fetches, "UT-COG-006")
        }

    @Test
    fun `UT-COG-007 リージョンか ID プールが変わったらキャッシュを使わない`() =
        runTest {
            val regions = mutableListOf<String>()
            val recording =
                object : CognitoApi by api {
                    override suspend fun getCredentials(
                        region: String,
                        identityId: String,
                    ): Credentials {
                        regions += region
                        return api.getCredentials(region, identityId)
                    }
                }
            val p = CognitoCredentialsProvider(settings, recording, clock, logger)
            p.current()
            assertEquals(listOf("ap-northeast-1"), regions, "UT-COG-007 initial")

            // A: region changed
            settings.saveS3(S3Settings("us-east-1", "bucket", "prefix", pool, 0.5f))
            p.current()
            assertEquals(listOf("ap-northeast-1", "us-east-1"), regions, "UT-COG-007 A")

            // B: pool changed within the same region
            val other = "us-east-1:aaaaaaaa-90ab-cdef-1234-567890abcdef"
            settings.saveS3(S3Settings("us-east-1", "bucket", "prefix", other, 0.5f))
            p.current()
            assertEquals(3, regions.size, "UT-COG-007 B")
            p.current()
            assertEquals(3, regions.size, "UT-COG-007 B cached after overwrite")

            // Restoring the original settings does not bring back the overwritten cache
            settings.saveS3(S3Settings("ap-northeast-1", "bucket", "prefix", pool, 0.5f))
            p.current()
            assertEquals(4, regions.size, "UT-COG-007 restored settings fetch again")
            p.current()
            assertEquals(4, regions.size, "UT-COG-007 restored cache")
        }

    @Test
    fun `UT-COG-008 invalidate 後は取り直す`() =
        runTest {
            provider.current()
            provider.invalidate()
            provider.current()
            assertEquals(2, gets(), "UT-COG-008")
            provider.invalidate()
            provider.invalidate()
            provider.current()
            assertEquals(3, gets(), "UT-COG-008")
        }

    @Test
    fun `UT-COG-009 fresh はキャッシュを使わずに取得し キャッシュを更新する`() =
        runTest {
            val cached = provider.current()
            val fresh = provider.fresh()
            assertEquals(2, gets(), "UT-COG-009")
            assertTrue(cached != fresh, "UT-COG-009")
            assertEquals(fresh, provider.current(), "UT-COG-009")
            assertEquals(2, gets(), "UT-COG-009")
        }

    private class Capture {
        val lines = mutableListOf<Pair<AppLogger.Level, String>>()
        val sink = AppLogger.Sink { level, _, message, _ -> lines += level to message }
    }

    @Test
    fun `UT-COG-010 保存済みのゲスト ID が無効なら ID を取り直して 1 回だけやり直す`() =
        runTest {
            val cap = Capture()
            val p = CognitoCredentialsProvider(settings, api, clock, AppLogger(clock = clock, sink = cap.sink, debugEnabled = false))
            settings.saveCognitoIdentityId("ap-northeast-1:guest-1")
            api.notFoundTimes = 1
            val c = p.current()
            assertEquals(
                listOf(
                    "GetCredentials(ap-northeast-1:guest-1)",
                    "GetId(ap-northeast-1,$pool)",
                    "GetCredentials(ap-northeast-1:identity-1)",
                ),
                api.calls,
                "UT-COG-010",
            )
            assertEquals("ap-northeast-1:identity-1", settings.current().cognitoIdentityId, "UT-COG-010")
            assertEquals(c, p.current(), "UT-COG-010 cached")
            assertEquals(3, api.calls.size, "UT-COG-010")
            assertEquals(1, cap.lines.count { it.first == AppLogger.Level.WARN }, "UT-COG-010 WARN log")
        }

    @Test
    fun `UT-COG-011 新しいゲスト ID も無効なら非一時的な CredentialsException`() =
        runTest {
            api.notFoundTimes = 100
            val e = assertThrows<CredentialsException> { provider.current() }
            assertFalse(e.transient, "UT-COG-011")
            assertTrue(e.cause is CognitoIdentityNotFoundException, "UT-COG-011 cause")
            assertEquals(2, gets(), "UT-COG-011")
            assertTrue(ids() in 1..2, "UT-COG-011 getId=${ids()}")

            api.notFoundTimes = 0
            val before = gets()
            provider.current()
            assertEquals(before + 1, gets(), "UT-COG-011 not cached")
        }

    @Test
    fun `UT-COG-012 リージョンか ID プールが未設定なら Cognito を呼ばずに失敗する`() =
        runTest {
            val variants =
                listOf(
                    com.snapsort.data.Settings(awsRegion = null, identityPoolId = pool),
                    com.snapsort.data.Settings(awsRegion = "ap-northeast-1", identityPoolId = null),
                    com.snapsort.data.Settings(),
                )
            for (s in variants) {
                val repo = io.mockk.mockk<SettingsRepository>()
                io.mockk.coEvery { repo.current() } returns s
                val fresh = FakeApi()
                val p = CognitoCredentialsProvider(repo, fresh, clock, logger)
                assertFalse(assertThrows<CredentialsException>("UT-COG-012 current $s") { p.current() }.transient, "UT-COG-012")
                assertFalse(assertThrows<CredentialsException>("UT-COG-012 fresh $s") { p.fresh() }.transient, "UT-COG-012")
                assertTrue(fresh.calls.isEmpty(), "UT-COG-012 no Cognito call $s")
            }
        }

    @Test
    fun `UT-COG-013 Cognito の失敗はそのまま伝え キャッシュに残さない`() =
        runTest {
            for (transient in listOf(true, false)) {
                var n = 0
                val flaky =
                    object : CognitoApi by api {
                        override suspend fun getCredentials(
                            region: String,
                            identityId: String,
                        ): Credentials {
                            n++
                            if (n == 1) throw CredentialsException(transient, "x")
                            return Credentials("A", "S", "T", Instant.fromEpochSeconds((now + hour) / 1000))
                        }
                    }
                val p = CognitoCredentialsProvider(settings, flaky, clock, logger)
                val e = assertThrows<CredentialsException> { p.current() }
                assertEquals(transient, e.transient, "UT-COG-013 flag")
                assertEquals("A", p.current().accessKeyId, "UT-COG-013 second")
                assertEquals(2, n, "UT-COG-013 total")
            }
        }

    @Test
    fun `UT-COG-014 GetId の失敗は ID を保存せずに伝える`() =
        runTest {
            api.getIdError = CredentialsException(false, "refused")
            assertThrows<CredentialsException> { provider.current() }
            assertNull(settings.current().cognitoIdentityId, "UT-COG-014")
            assertEquals(0, gets(), "UT-COG-014")
        }

    @Test
    fun `UT-COG-015 resolve（SDK 署名用）は current と同じ動作`() =
        runTest {
            val viaResolve =
                provider.resolve(
                    aws.smithy.kotlin.runtime.collections
                        .emptyAttributes(),
                )
            val viaCurrent = provider.current()
            assertEquals(viaResolve, viaCurrent, "UT-COG-015")
            assertEquals(1, gets(), "UT-COG-015")
        }

    @Test
    fun `UT-COG-016 ログに認証情報と ID プール ID の全体を出さない`() =
        runTest {
            val cap = Capture()
            val secretApi =
                object : CognitoApi by api {
                    var notFound = 1

                    override suspend fun getCredentials(
                        region: String,
                        identityId: String,
                    ): Credentials {
                        if (notFound-- > 0) throw CognitoIdentityNotFoundException()
                        return Credentials("AKIATEST", "SECRET-TEST", "TOKEN-TEST", Instant.fromEpochSeconds((now + hour) / 1000))
                    }
                }
            val p = CognitoCredentialsProvider(settings, secretApi, clock, AppLogger(clock = clock, sink = cap.sink, debugEnabled = true))
            settings.saveCognitoIdentityId("ap-northeast-1:guest-1")
            p.current()

            val messages = cap.lines.map { it.second }.toMutableList()
            api.notFoundTimes = 100
            messages += assertThrows<CredentialsException> { provider.fresh() }.message.orEmpty()
            val emptyRepo = io.mockk.mockk<SettingsRepository>()
            io.mockk.coEvery { emptyRepo.current() } returns com.snapsort.data.Settings()
            messages +=
                assertThrows<CredentialsException> { CognitoCredentialsProvider(emptyRepo, api, clock, logger).current() }.message.orEmpty()

            val uuidPart = "12345678-90ab-cdef-1234-567890abcdef"
            for (m in messages) {
                for (secret in listOf("AKIATEST", "SECRET-TEST", "TOKEN-TEST", uuidPart, pool)) {
                    assertFalse(m.contains(secret), "UT-COG-016 [$m] contains $secret")
                }
            }
            assertTrue(cap.lines.any { it.second.contains("…cdef") }, "UT-COG-016 masked pool id in log")
        }

    @Test
    fun `UT-COG-017 同時に呼んでも Cognito への取得は 1 回`() =
        runTest {
            val slow =
                object : CognitoApi by api {
                    override suspend fun getCredentials(
                        region: String,
                        identityId: String,
                    ): Credentials {
                        kotlinx.coroutines.delay(100)
                        return api.getCredentials(region, identityId)
                    }
                }
            val p = CognitoCredentialsProvider(settings, slow, clock, logger)
            val results = (1..10).map { async { p.current() } }.awaitAll()
            assertEquals(1, results.toSet().size, "UT-COG-017")
            assertEquals(1, gets(), "UT-COG-017")
        }

    @Test
    fun `UT-COG-018 取得中にキャンセルされたら CancellationException を伝え キャッシュしない`() =
        runTest {
            val entered = CompletableDeferred<Unit>()
            var hang = true
            val blocking =
                object : CognitoApi by api {
                    override suspend fun getCredentials(
                        region: String,
                        identityId: String,
                    ): Credentials {
                        if (hang) {
                            entered.complete(Unit)
                            awaitCancellation()
                        }
                        return api.getCredentials(region, identityId)
                    }
                }
            val p = CognitoCredentialsProvider(settings, blocking, clock, logger)
            val first = async { p.current() }
            entered.await()
            first.cancel()
            assertThrows<CancellationException> { first.await() }

            hang = false
            val c = p.current()
            assertEquals("AKIA${api.calls.size}", c.accessKeyId, "UT-COG-018 second fetch works")
            assertEquals(c, p.current(), "UT-COG-018 now cached")
        }
}
