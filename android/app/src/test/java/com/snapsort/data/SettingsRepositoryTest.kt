package com.snapsort.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import com.snapsort.common.AppLanguage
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
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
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

    // ---- auto-capture settings (O-05, 2026-12-20) ----

    private val stdAuto = AutoCaptureSettings(enabled = true, labels = setOf("dog", "cat"))

    private fun awaitCondition(
        label: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(10)
        }
        throw AssertionError("timeout waiting for $label")
    }

    @Test
    fun `UT-SET-016 何も保存していないときは、オフ・ラベルなしを返す`() =
        runTest {
            val empty = AutoCaptureSettings(enabled = false, labels = emptySet())
            assertEquals(empty, repo.currentAutoCapture(), "UT-SET-016 A current")
            assertEquals(empty, repo.autoCapture.first(), "UT-SET-016 A flow")

            repo.saveS3(std)
            repo.saveTargetFolder("content://tree/photos", "photos")
            assertEquals(empty, repo.currentAutoCapture(), "UT-SET-016 B current")
            assertEquals(empty, repo.autoCapture.first(), "UT-SET-016 B flow")
        }

    @Test
    fun `UT-SET-017 saveAutoCapture で保存した設定を、同じ内容で読み出せる`() =
        runTest {
            repo.saveAutoCapture(AutoCaptureSettings(true, setOf("dog", "cat")))

            val r = repo.currentAutoCapture()

            assertTrue(r.enabled, "UT-SET-017 enabled")
            assertEquals(setOf("dog", "cat"), r.labels, "UT-SET-017 labels")
        }

    @Test
    fun `UT-SET-018 上書きできる（オン→オフ、ラベルの置き換え、空にする）`() =
        runTest {
            val cases =
                mapOf(
                    "A" to AutoCaptureSettings(false, setOf("dog", "cat")),
                    "B" to AutoCaptureSettings(true, setOf("person")),
                    "C" to AutoCaptureSettings(false, emptySet()),
                )
            for ((label, next) in cases) {
                repo.saveAutoCapture(stdAuto)
                repo.saveAutoCapture(next)
                assertEquals(next, repo.currentAutoCapture(), "UT-SET-018 $label")
            }
        }

    @Test
    fun `UT-SET-019 キー名と型が詳細設計 4-2 のとおりに固定されている`() =
        runTest {
            val keyScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val store = PreferenceDataStoreFactory.create(scope = keyScope) { File(dir, "auto-keys.preferences_pb") }
                SettingsRepository(store).saveAutoCapture(stdAuto)

                val prefs = store.data.first()

                assertEquals(true, prefs[androidx.datastore.preferences.core.booleanPreferencesKey("auto_capture_enabled")], "UT-SET-019 enabled")
                assertEquals(
                    setOf("dog", "cat"),
                    prefs[androidx.datastore.preferences.core.stringSetPreferencesKey("auto_capture_labels")],
                    "UT-SET-019 labels",
                )
            } finally {
                keyScope.cancel()
            }
        }

    @Test
    fun `UT-SET-020 自動撮影の設定は、S3 設定・フォルダ・ゲスト ID と互いに影響しない`() =
        runTest {
            repo.saveS3(std)
            repo.saveTargetFolder("content://tree/photos", "photos")
            repo.saveCognitoIdentityId(guest)
            repo.saveAutoCapture(stdAuto)

            // A: saving auto-capture leaves the other settings alone
            val before = repo.current()
            repo.saveAutoCapture(AutoCaptureSettings(false, setOf("cat")))
            val after = repo.current()
            assertEquals(before, after, "UT-SET-020 A")
            assertEquals(before.isComplete, after.isComplete, "UT-SET-020 A isComplete")
            assertEquals(AutoCaptureSettings(false, setOf("cat")), repo.currentAutoCapture(), "UT-SET-020 A auto")

            // B: the other saves leave auto-capture alone (including the guest ID cleared by a new pool)
            repo.saveAutoCapture(stdAuto)
            repo.saveS3(std.copy(identityPoolId = otherPool))
            repo.saveTargetFolder("content://tree/other", "other")
            repo.clearCognitoIdentityId()
            assertEquals(stdAuto, repo.currentAutoCapture(), "UT-SET-020 B")
        }

    @Test
    fun `UT-SET-021 enabled と labels は 1 回の書き込みで同時に変わる`() =
        runTest {
            repo.saveAutoCapture(AutoCaptureSettings(false, setOf("dog")))
            val values = java.util.concurrent.CopyOnWriteArrayList<AutoCaptureSettings>()
            val job = scope.launch(Dispatchers.Unconfined) { repo.autoCapture.collect { values.add(it) } }
            awaitCondition("initial value") { values.isNotEmpty() }

            repo.saveAutoCapture(AutoCaptureSettings(true, setOf("cat")))
            awaitCondition("new value") { values.lastOrNull() == AutoCaptureSettings(true, setOf("cat")) }
            job.cancel()

            assertEquals(
                listOf(AutoCaptureSettings(false, setOf("dog")), AutoCaptureSettings(true, setOf("cat"))),
                values.toList(),
                "UT-SET-021",
            )
        }

    @Test
    fun `UT-SET-022 autoCapture の Flow は保存のたびに最新の値を流す`() =
        runTest {
            val values = java.util.concurrent.CopyOnWriteArrayList<AutoCaptureSettings>()
            val job = scope.launch(Dispatchers.Unconfined) { repo.autoCapture.collect { values.add(it) } }
            awaitCondition("default") { values.lastOrNull() == AutoCaptureSettings() }

            repo.saveAutoCapture(AutoCaptureSettings(true, setOf("dog")))
            awaitCondition("first save") { values.lastOrNull() == AutoCaptureSettings(true, setOf("dog")) }
            repo.saveAutoCapture(AutoCaptureSettings(true, setOf("dog")))
            repo.saveAutoCapture(AutoCaptureSettings(false, setOf("dog")))
            awaitCondition("third save") { values.lastOrNull() == AutoCaptureSettings(false, setOf("dog")) }
            job.cancel()

            assertEquals(AutoCaptureSettings(false, setOf("dog")), values.last(), "UT-SET-022 last")
            assertEquals(
                listOf(
                    AutoCaptureSettings(),
                    AutoCaptureSettings(true, setOf("dog")),
                    AutoCaptureSettings(false, setOf("dog")),
                ),
                values.toList().distinctUntilChangedList(),
                "UT-SET-022 sequence",
            )
        }

    private fun <T> List<T>.distinctUntilChangedList(): List<T> = fold(mutableListOf()) { acc, v -> if (acc.lastOrNull() != v) acc.add(v); acc }

    @Test
    fun `UT-SET-023 別のインスタンスでも同じファイルから同じ値を読める`() =
        runTest {
            repo.saveAutoCapture(stdAuto)

            scope.coroutineContext[Job]!!.cancelAndJoin()
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            repo = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(dir, "settings.preferences_pb") })

            assertEquals(AutoCaptureSettings(true, setOf("dog", "cat")), repo.currentAutoCapture(), "UT-SET-023")
        }

    @Test
    fun `UT-SET-024 日本語・空白・記号を含むラベルと、80 件のラベルを保存できる`() =
        runTest {
            val cocoNames =
                (
                    "person bicycle car motorcycle airplane bus train truck boat traffic_light fire_hydrant stop_sign parking_meter bench " +
                        "bird cat dog horse sheep cow elephant bear zebra giraffe backpack umbrella handbag tie suitcase frisbee skis " +
                        "snowboard sports_ball kite baseball_bat baseball_glove skateboard surfboard tennis_racket bottle wine_glass cup " +
                        "fork knife spoon bowl banana apple sandwich orange broccoli carrot hot_dog pizza donut cake chair couch " +
                        "potted_plant bed dining_table toilet tv laptop mouse remote keyboard cell_phone microwave oven toaster sink " +
                        "refrigerator book clock vase scissors teddy_bear hair_drier toothbrush"
                ).split(" ").map { it.replace('_', ' ') }.toSet()
            assertEquals(80, cocoNames.size, "UT-SET-024 fixture size")

            for ((label, labels) in listOf("A" to setOf("猫", "traffic light", "a,b", "🐱"), "B" to cocoNames)) {
                repo.saveAutoCapture(AutoCaptureSettings(true, labels))
                assertEquals(labels, repo.currentAutoCapture().labels, "UT-SET-024 $label")
            }
        }

    // ---- UI language (O-06, 2026-12-21) ----

    private val languageKey = androidx.datastore.preferences.core.stringPreferencesKey("app_language")

    /** A store and repository on their own file (the shared one stays untouched). */
    private suspend fun <R> withLangStore(
        file: String,
        block: suspend (androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>, SettingsRepository) -> R,
    ): R {
        val langScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = PreferenceDataStoreFactory.create(scope = langScope) { File(dir, file) }
            return block(store, SettingsRepository(store))
        } finally {
            langScope.cancel()
        }
    }

    @Test
    fun `UT-SET-025 nothing saved - the language is AUTO`() =
        runTest {
            assertEquals(AppLanguage.AUTO, repo.currentLanguage(), "UT-SET-025 current")
            assertEquals(AppLanguage.AUTO, repo.language.first(), "UT-SET-025 flow")
        }

    @ParameterizedTest
    @EnumSource(AppLanguage::class)
    fun `UT-SET-026 a saved language is read back`(language: AppLanguage) =
        runTest {
            repo.saveLanguage(language)
            assertEquals(language, repo.currentLanguage(), "UT-SET-026 $language")
        }

    @Test
    fun `UT-SET-026 overwrites in any order`() =
        runTest {
            for (l in listOf(AppLanguage.JA, AppLanguage.EN, AppLanguage.AUTO, AppLanguage.JA)) {
                repo.saveLanguage(l)
                assertEquals(l, repo.currentLanguage(), "UT-SET-026 sequence $l")
            }
            repo.saveLanguage(AppLanguage.EN)
            repo.saveLanguage(AppLanguage.AUTO)
            assertEquals(AppLanguage.AUTO, repo.currentLanguage(), "UT-SET-026 AUTO after EN")
        }

    @ParameterizedTest
    @ValueSource(strings = ["fr", "JA", "ja-JP", ""])
    fun `UT-SET-027 an unknown stored value is read as AUTO`(stored: String) =
        runTest {
            withLangStore("lang-unknown.preferences_pb") { store, r ->
                store.edit { it[languageKey] = stored }
                assertEquals(AppLanguage.AUTO, r.currentLanguage(), "UT-SET-027 current '$stored'")
                assertEquals(AppLanguage.AUTO, r.language.first(), "UT-SET-027 flow '$stored'")
            }
        }

    @Test
    fun `UT-SET-028 the key name and type are fixed as in design 4-2`() =
        runTest {
            withLangStore("lang-keys.preferences_pb") { store, r ->
                for ((language, raw) in listOf(AppLanguage.JA to "ja", AppLanguage.EN to "en", AppLanguage.AUTO to "auto")) {
                    r.saveLanguage(language)
                    val prefs = store.data.first()
                    assertEquals(raw, prefs[languageKey], "UT-SET-028 value $language")
                    val entry = prefs.asMap().entries.single { it.key.name == "app_language" }
                    assertTrue(entry.value is String, "UT-SET-028 type $language")
                }
            }
        }

    @Test
    fun `UT-SET-029 the language is independent from the other settings`() =
        runTest {
            repo.saveS3(std)
            repo.saveTargetFolder("content://tree/photos", "photos")
            repo.saveCognitoIdentityId(guest)
            repo.saveAutoCapture(AutoCaptureSettings(true, setOf("dog")))
            repo.saveLanguage(AppLanguage.EN)

            // A: saving the language leaves everything else alone
            val before = repo.current()
            repo.saveLanguage(AppLanguage.JA)
            assertEquals(before, repo.current(), "UT-SET-029 A settings")
            assertEquals(guest, repo.current().cognitoIdentityId, "UT-SET-029 A guest")
            assertEquals(AutoCaptureSettings(true, setOf("dog")), repo.currentAutoCapture(), "UT-SET-029 A auto")

            // B: the other saves leave the language alone
            repo.saveLanguage(AppLanguage.EN)
            repo.saveS3(std.copy(bucket = "other-bucket", confidenceThreshold = 0.3f))
            repo.saveTargetFolder("content://tree/other", "other")
            repo.saveCognitoIdentityId("ap-northeast-1:guest-id-2")
            repo.saveAutoCapture(AutoCaptureSettings(false, setOf("cat")))
            assertEquals(AppLanguage.EN, repo.currentLanguage(), "UT-SET-029 B")
        }

    @Test
    fun `UT-SET-030 the language Flow emits after every save`() =
        runTest {
            val values = java.util.concurrent.CopyOnWriteArrayList<AppLanguage>()
            val job = scope.launch(Dispatchers.Unconfined) { repo.language.collect { values.add(it) } }
            awaitCondition("initial value") { values.lastOrNull() == AppLanguage.AUTO }

            repo.saveLanguage(AppLanguage.JA)
            awaitCondition("JA") { values.lastOrNull() == AppLanguage.JA }
            repo.saveLanguage(AppLanguage.EN)
            awaitCondition("EN") { values.lastOrNull() == AppLanguage.EN }
            repo.saveLanguage(AppLanguage.EN)
            repo.saveLanguage(AppLanguage.AUTO)
            awaitCondition("AUTO") { values.lastOrNull() == AppLanguage.AUTO }
            job.cancel()

            val seq = values.toList().distinctUntilChangedList()
            assertEquals(AppLanguage.AUTO, seq.first(), "UT-SET-030 first")
            assertEquals(AppLanguage.AUTO, seq.last(), "UT-SET-030 last")
            assertTrue(seq.indexOf(AppLanguage.JA) in 0 until seq.indexOf(AppLanguage.EN), "UT-SET-030 order $seq")
            assertEquals(seq.last(), repo.currentLanguage(), "UT-SET-030 current equals last")
        }

    @Test
    fun `UT-SET-031 another instance reads the same language from the same file`() =
        runTest {
            repo.saveLanguage(AppLanguage.JA)

            scope.coroutineContext[Job]!!.cancelAndJoin()
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            repo = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(dir, "settings.preferences_pb") })

            assertEquals(AppLanguage.JA, repo.currentLanguage(), "UT-SET-031")
        }
}
