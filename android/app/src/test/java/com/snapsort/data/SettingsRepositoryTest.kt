package com.snapsort.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class SettingsRepositoryTest {
    @TempDir
    lateinit var dir: File

    private lateinit var scope: CoroutineScope
    private lateinit var repo: SettingsRepository

    private val s3 = S3Settings("ap-northeast-1", "snapsort-photos", "snapsort", "ap-northeast-1:pool-a", 0.6f)

    @BeforeEach
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        repo = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(dir, "settings.preferences_pb") })
    }

    @AfterEach
    fun tearDown() = scope.cancel()

    @Test
    fun `fresh install has no settings and the default threshold`() =
        runTest {
            val s = repo.current()
            assertEquals(Settings(), s)
            assertEquals(0.50f, s.confidenceThreshold)
            assertFalse(s.isComplete)
        }

    @Test
    fun `S3 settings and folder are saved and complete the settings`() =
        runTest {
            repo.saveS3(s3)
            assertFalse(repo.current().isComplete)
            repo.saveTargetFolder("content://tree/photos", "photos")

            val s = repo.current()
            assertEquals("ap-northeast-1", s.awsRegion)
            assertEquals("snapsort-photos", s.bucket)
            assertEquals("snapsort", s.basePrefix)
            assertEquals("ap-northeast-1:pool-a", s.identityPoolId)
            assertEquals(0.6f, s.confidenceThreshold)
            assertEquals("content://tree/photos", s.targetFolderUri)
            assertEquals("photos", s.targetFolderName)
            assertTrue(s.isComplete)
        }

    @Test
    fun `changing the identity pool clears the guest identity`() =
        runTest {
            repo.saveS3(s3)
            repo.saveCognitoIdentityId("ap-northeast-1:identity-1")
            repo.saveS3(s3.copy(identityPoolId = "ap-northeast-1:pool-b"))
            assertNull(repo.current().cognitoIdentityId)
        }

    @Test
    fun `saving with the same identity pool keeps the guest identity`() =
        runTest {
            repo.saveS3(s3)
            repo.saveCognitoIdentityId("ap-northeast-1:identity-1")
            repo.saveS3(s3.copy(bucket = "other-bucket", confidenceThreshold = 0.3f))
            assertEquals("ap-northeast-1:identity-1", repo.current().cognitoIdentityId)
        }

    @Test
    fun `guest identity can be cleared`() =
        runTest {
            repo.saveCognitoIdentityId("x")
            repo.clearCognitoIdentityId()
            assertNull(repo.current().cognitoIdentityId)
        }

    @Test
    fun `selecting another folder replaces the previous one`() =
        runTest {
            repo.saveTargetFolder("content://tree/a", "a")
            repo.saveTargetFolder("content://tree/b", "b")
            assertEquals("content://tree/b" to "b", repo.current().let { it.targetFolderUri to it.targetFolderName })
        }

    // ---- spec-traceable cases (docs/tests/unit/settings-repository.md) ----

    private val stdPool = "ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef"
    private val otherPool = "ap-northeast-1:aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
    private val std = S3Settings("ap-northeast-1", "snapsort-photos", "snapsort", stdPool, 0.55f)
    private val guest = "ap-northeast-1:guest-id-1"

    @Test
    fun `UT-SET-001 何も保存していないときは既定値を返す`() =
        runTest {
            val s = repo.current()
            assertNull(s.targetFolderUri, "UT-SET-001")
            assertNull(s.targetFolderName, "UT-SET-001")
            assertNull(s.awsRegion, "UT-SET-001")
            assertNull(s.bucket, "UT-SET-001")
            assertNull(s.basePrefix, "UT-SET-001")
            assertNull(s.identityPoolId, "UT-SET-001")
            assertNull(s.cognitoIdentityId, "UT-SET-001")
            assertEquals(0.50f, s.confidenceThreshold, "UT-SET-001")
            assertEquals(Settings.DEFAULT_THRESHOLD, s.confidenceThreshold, "UT-SET-001")
            assertFalse(s.isComplete, "UT-SET-001")
        }

    @Test
    fun `UT-SET-002 saveS3 は S3 の 5 項目を保存する`() =
        runTest {
            repo.saveS3(std)
            val s = repo.current()
            assertEquals("ap-northeast-1", s.awsRegion, "UT-SET-002")
            assertEquals("snapsort-photos", s.bucket, "UT-SET-002")
            assertEquals("snapsort", s.basePrefix, "UT-SET-002")
            assertEquals(stdPool, s.identityPoolId, "UT-SET-002")
            assertEquals(0.55f, s.confidenceThreshold, "UT-SET-002")
            assertNull(s.targetFolderUri, "UT-SET-002")
            assertNull(s.targetFolderName, "UT-SET-002")
            assertNull(s.cognitoIdentityId, "UT-SET-002")
        }

    @Test
    fun `UT-SET-003 saveTargetFolder はフォルダの URI と名前だけを保存する`() =
        runTest {
            repo.saveS3(std)
            val before = repo.current()
            repo.saveTargetFolder("content://tree/photos", "photos")
            val s = repo.current()
            assertEquals("content://tree/photos", s.targetFolderUri, "UT-SET-003")
            assertEquals("photos", s.targetFolderName, "UT-SET-003")
            assertEquals(before, s.copy(targetFolderUri = null, targetFolderName = null), "UT-SET-003")
        }

    @Test
    fun `UT-SET-004 saveS3 は対象フォルダを変更しない`() =
        runTest {
            repo.saveTargetFolder("content://tree/photos", "photos")
            repo.saveS3(std)
            val s = repo.current()
            assertEquals("content://tree/photos", s.targetFolderUri, "UT-SET-004")
            assertEquals("photos", s.targetFolderName, "UT-SET-004")
        }

    @Test
    fun `UT-SET-005 isComplete は 5 項目すべてが設定されたときだけ true`() {
        val full =
            Settings(
                targetFolderUri = "content://tree/photos",
                awsRegion = "ap-northeast-1",
                bucket = "b",
                basePrefix = "p",
                identityPoolId = stdPool,
            )
        assertTrue(full.isComplete, "UT-SET-005 full")
        assertFalse(full.copy(targetFolderUri = null).isComplete, "UT-SET-005 folder")
        assertFalse(full.copy(awsRegion = null).isComplete, "UT-SET-005 region")
        assertFalse(full.copy(bucket = null).isComplete, "UT-SET-005 bucket")
        assertFalse(full.copy(basePrefix = null).isComplete, "UT-SET-005 prefix")
        assertFalse(full.copy(identityPoolId = null).isComplete, "UT-SET-005 pool")
        assertFalse(
            Settings(targetFolderName = "photos", confidenceThreshold = 0.7f, cognitoIdentityId = guest).isComplete,
            "UT-SET-005 optional only",
        )
        assertTrue(full.copy(targetFolderName = null, cognitoIdentityId = null).isComplete, "UT-SET-005 optional null")
        assertTrue(full.copy(bucket = "", basePrefix = "").isComplete, "UT-SET-005 empty string counts as set")
    }

    @Test
    fun `UT-SET-006 ID プールが変わると保存済みのゲスト ID をクリアする`() =
        runTest {
            repo.saveS3(std)
            repo.saveCognitoIdentityId(guest)
            repo.saveS3(std.copy(identityPoolId = otherPool))
            val s = repo.current()
            assertNull(s.cognitoIdentityId, "UT-SET-006")
            assertEquals(otherPool, s.identityPoolId, "UT-SET-006")
        }

    @Test
    fun `UT-SET-007 ID プールが同じならゲスト ID を残す`() =
        runTest {
            repo.saveS3(std)
            repo.saveCognitoIdentityId(guest)
            repo.saveS3(std.copy(bucket = "other-bucket", confidenceThreshold = 0.3f))
            val s = repo.current()
            assertEquals(guest, s.cognitoIdentityId, "UT-SET-007")
            assertEquals("other-bucket", s.bucket, "UT-SET-007")
            assertEquals(0.3f, s.confidenceThreshold, "UT-SET-007")
        }

    @Test
    fun `UT-SET-008 初めての saveS3 でも既存のゲスト ID はクリアされる`() =
        runTest {
            repo.saveCognitoIdentityId(guest)
            repo.saveS3(std)
            assertNull(repo.current().cognitoIdentityId, "UT-SET-008")
        }

    @Test
    fun `UT-SET-009 ゲスト ID の保存 上書き クリア`() =
        runTest {
            repo.saveTargetFolder("content://tree/photos", "photos")
            repo.saveS3(std)
            val base = repo.current()
            repo.saveCognitoIdentityId("a")
            assertEquals("a", repo.current().cognitoIdentityId, "UT-SET-009")
            repo.saveCognitoIdentityId("b")
            assertEquals("b", repo.current().cognitoIdentityId, "UT-SET-009")
            assertEquals(base, repo.current().copy(cognitoIdentityId = null), "UT-SET-009 other fields untouched")
            repo.clearCognitoIdentityId()
            assertNull(repo.current().cognitoIdentityId, "UT-SET-009")
            repo.clearCognitoIdentityId()
            assertNull(repo.current().cognitoIdentityId, "UT-SET-009")
            assertEquals(base, repo.current(), "UT-SET-009")
        }

    @Test
    fun `UT-SET-010 しきい値は Float のまま往復できる`() =
        runTest {
            for (t in listOf(0.10f, 0.55f, 0.95f)) {
                repo.saveS3(std.copy(confidenceThreshold = t))
                assertEquals(t, repo.current().confidenceThreshold, "UT-SET-010 $t")
            }
        }

    @Test
    fun `UT-SET-011 settings Flow は保存のたびに最新の値を流す`() =
        runTest {
            val values = java.util.concurrent.CopyOnWriteArrayList<Settings>()
            val job = scope.launch(Dispatchers.Unconfined) { repo.settings.collect { values.add(it) } }

            fun awaitLast(
                label: String,
                predicate: (Settings) -> Boolean,
            ) {
                val deadline = System.nanoTime() + 5_000_000_000L
                while (System.nanoTime() < deadline) {
                    if (values.lastOrNull()?.let(predicate) == true) return
                    Thread.sleep(10)
                }
                throw AssertionError("UT-SET-011 timeout waiting for $label; got $values")
            }

            awaitLast("default") { it == Settings() }
            repo.saveTargetFolder("content://tree/photos", "photos")
            awaitLast("folder") { it.targetFolderUri == "content://tree/photos" }
            repo.saveS3(std)
            awaitLast("s3") { it.bucket == "snapsort-photos" }
            job.cancel()

            assertEquals(Settings(), values.first(), "UT-SET-011 first is the default")
            assertEquals(repo.current(), values.last(), "UT-SET-011 last equals current")
            val folderIdx = values.indexOfFirst { it.targetFolderUri != null }
            val s3Idx = values.indexOfFirst { it.bucket != null }
            assertTrue(folderIdx in 1 until s3Idx, "UT-SET-011 order: $values")
        }

    @Test
    fun `UT-SET-012 別のインスタンスでも同じファイルから同じ値を読める`() =
        runTest {
            repo.saveS3(std)
            repo.saveTargetFolder("content://tree/photos", "photos")
            repo.saveCognitoIdentityId(guest)
            val saved = repo.current()

            scope.coroutineContext[Job]!!.cancelAndJoin()
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            repo = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(dir, "settings.preferences_pb") })

            assertEquals(saved, repo.current(), "UT-SET-012")
            assertEquals(guest, repo.current().cognitoIdentityId, "UT-SET-012")
        }

    @Test
    fun `UT-SET-013 キー名が詳細設計 4-2 のとおりに固定されている`() =
        runTest {
            val keyScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val store = PreferenceDataStoreFactory.create(scope = keyScope) { File(dir, "keys.preferences_pb") }
                val r = SettingsRepository(store)
                r.saveS3(std)
                r.saveTargetFolder("content://tree/photos", "photos")
                r.saveCognitoIdentityId(guest)

                val map = store.data.first().asMap()
                assertEquals(
                    setOf(
                        "target_folder_uri",
                        "target_folder_name",
                        "aws_region",
                        "bucket",
                        "base_prefix",
                        "identity_pool_id",
                        "confidence_threshold",
                        "cognito_identity_id",
                    ),
                    map.keys.map { it.name }.toSet(),
                    "UT-SET-013",
                )
                assertEquals(8, map.size, "UT-SET-013")
                val threshold = map.entries.single { it.key.name == "confidence_threshold" }.value
                assertTrue(threshold is Float, "UT-SET-013 threshold is Float")
            } finally {
                keyScope.cancel()
            }
        }

    @Test
    fun `UT-SET-014 同じ内容の saveS3 を繰り返しても結果が変わらない`() =
        runTest {
            repo.saveS3(std)
            repo.saveCognitoIdentityId(guest)
            val first = repo.current()
            repo.saveS3(std)
            assertEquals(first, repo.current(), "UT-SET-014")
            assertEquals(guest, repo.current().cognitoIdentityId, "UT-SET-014")
        }

    @Test
    fun `UT-SET-015 日本語 長い文字列 特殊文字のフォルダ名を保存できる`() =
        runTest {
            val cases =
                listOf(
                    "content://com.android.externalstorage.documents/tree/primary%3ADCIM%2F写真" to "旅行 2026 📷 <b>",
                    "content://tree/long" to "長".repeat(300),
                )
            for ((uri, name) in cases) {
                repo.saveTargetFolder(uri, name)
                val s = repo.current()
                assertEquals(uri, s.targetFolderUri, "UT-SET-015")
                assertEquals(name, s.targetFolderName, "UT-SET-015")
            }
        }
}
