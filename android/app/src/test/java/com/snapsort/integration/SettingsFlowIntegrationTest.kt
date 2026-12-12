package com.snapsort.integration

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.facebook.react.bridge.JavaOnlyArray
import com.facebook.react.bridge.JavaOnlyMap
import com.facebook.react.bridge.ReadableMap
import com.snapsort.common.AppLogger
import com.snapsort.testutil.IntegrationEnv
import com.snapsort.testutil.IntegrationKit.ACCESS_KEY_PREFIX
import com.snapsort.testutil.IntegrationKit.BUCKET
import com.snapsort.testutil.IntegrationKit.FOLDER
import com.snapsort.testutil.IntegrationKit.POOL
import com.snapsort.testutil.IntegrationKit.POOL_B
import com.snapsort.testutil.IntegrationKit.PREFIX
import com.snapsort.testutil.IntegrationKit.REGION
import com.snapsort.testutil.IntegrationKit.SECRET
import com.snapsort.testutil.IntegrationKit.TOKEN
import com.snapsort.testutil.ModuleSide
import com.snapsort.testutil.PromiseProbe
import com.snapsort.testutil.asStore
import com.snapsort.testutil.errorPairs
import com.snapsort.upload.CredentialsException
import io.mockk.every
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * docs/tests/integration/settings-flow.md (junit cases IT-SET-025..041).
 * Real: SnapSortModule, SettingsValidator, SettingsRepository on a temporary DataStore file,
 * CognitoCredentialsProvider. Fakes: BatchScheduler.isActive, the ContentResolver/SafFolderAccess
 * permissions, DocumentFile, Activity, CognitoApi, emitDeviceEvent.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SettingsFlowIntegrationTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val closeables = mutableListOf<AutoCloseable>()

    @After
    fun tearDown() {
        closeables.reversed().forEach { runCatching { it.close() } }
        unmockkAll()
    }

    private val folderUri: Uri by lazy { Uri.parse(FOLDER) }
    private val oldUri: Uri by lazy { Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ADCIM%2FOld") }
    private val newUri: Uri by lazy { Uri.parse(ModuleSide.PICKED) }
    private val rwFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    private fun newEnv(store: DataStore<Preferences>? = null) =
        IntegrationEnv(tmp.newFolder(), useMockScheduler = true, storeOverride = store).also {
            closeables +=
                it
        }

    private fun side(
        env: IntegrationEnv,
        assets: android.content.res.AssetManager? = null,
    ) = ModuleSide(env, assets).also { closeables += it }

    private fun input(
        region: String? = REGION,
        bucket: String? = BUCKET,
        prefix: String? = PREFIX,
        pool: String? = POOL,
        threshold: Double? = 0.5,
    ): ReadableMap =
        JavaOnlyMap.of(
            "awsRegion",
            region,
            "bucket",
            bucket,
            "basePrefix",
            prefix,
            "identityPoolId",
            pool,
            "confidenceThreshold",
            threshold,
        )

    private fun prefs(env: IntegrationEnv): Preferences = runBlocking { env.store.data.first() }

    private val regionKey = stringPreferencesKey("aws_region")
    private val bucketKey = stringPreferencesKey("bucket")
    private val prefixKey = stringPreferencesKey("base_prefix")
    private val poolKey = stringPreferencesKey("identity_pool_id")
    private val thresholdKey = floatPreferencesKey("confidence_threshold")
    private val folderKey = stringPreferencesKey("target_folder_uri")
    private val folderNameKey = stringPreferencesKey("target_folder_name")
    private val guestKey = stringPreferencesKey("cognito_identity_id")

    /** A saved target folder whose persisted permission is still valid. */
    private fun withValidFolder(
        env: IntegrationEnv,
        m: ModuleSide,
    ) {
        runBlocking { env.settings.saveTargetFolder(FOLDER, "A") }
        m.grant(folderUri)
    }

    private fun save(
        m: ModuleSide,
        input: ReadableMap,
    ): PromiseProbe = PromiseProbe().also { m.module.saveSettings(input, it.promise) }

    private fun pick(m: ModuleSide): PromiseProbe = PromiseProbe().also { m.module.pickTargetFolder(it.promise) }

    // ------------------------------------------------------------------------------------------

    @Test
    fun `IT-SET-025 正常な保存でトリム済みの値がDataStoreに入りok trueが返る`() {
        val env = newEnv()
        val m = side(env)
        withValidFolder(env, m)

        val p = save(m, input(" ap-northeast-1 ", "  snapsort-test  ", " snapsort ", " $POOL ", 0.65))

        val r = p.awaitResolved().asStore()
        assertEquals("IT-SET-025 ok", true, r["ok"])
        assertEquals("IT-SET-025 errors", 0, (r["errors"] as JavaOnlyArray).size())
        val saved = prefs(env)
        assertEquals("IT-SET-025 region", "ap-northeast-1", saved[regionKey])
        assertEquals("IT-SET-025 bucket", "snapsort-test", saved[bucketKey])
        assertEquals("IT-SET-025 prefix", "snapsort", saved[prefixKey])
        assertEquals("IT-SET-025 pool", POOL, saved[poolKey])
        assertEquals("IT-SET-025 threshold", 0.65f, saved[thresholdKey])
        val info = env.logs.at(AppLogger.Level.INFO).filter { it.message.contains("settings saved") }
        assertEquals("IT-SET-025 info log", 1, info.size)
        assertTrue("IT-SET-025 masked pool", info[0].message.contains("…cdef"))
        assertFalse("IT-SET-025 pool not logged in full", info[0].message.contains(POOL))
    }

    @Test
    fun `IT-SET-026 入力エラー時は項目名とコードが返りDataStoreは変わらない`() {
        val env = newEnv()
        val m = side(env)
        withValidFolder(env, m)
        runBlocking { env.saveCompleteSettings() }
        val before = prefs(env).asMap()

        val p = save(m, input(region = "tokyo", bucket = "Snap_Sort", prefix = "", pool = "ap-northeast-1:xxx", threshold = 0.96))

        val r = p.awaitResolved().asStore()
        assertEquals("IT-SET-026 ok", false, r["ok"])
        val errors = r.errorPairs()
        assertEquals(
            "IT-SET-026 errors",
            setOf(
                "awsRegion" to "V_REGION_FORMAT",
                "bucket" to "V_BUCKET_FORMAT",
                "basePrefix" to "V_REQUIRED",
                "identityPoolId" to "V_POOL_FORMAT",
                "confidenceThreshold" to "V_THRESHOLD_RANGE",
            ),
            errors.toSet(),
        )
        assertEquals("IT-SET-026 one error per field", 5, errors.size)
        assertEquals("IT-SET-026 nothing written", before, prefs(env).asMap())
    }

    @Test
    fun `IT-SET-027 フォルダ未保存と権限失効はV_FOLDER_REQUIREDで有効な権限があればok`() {
        val env = newEnv()
        val m = side(env)

        // (a) no folder saved
        val a = save(m, input()).awaitResolved().asStore()
        assertEquals("IT-SET-027 a ok", false, a["ok"])
        assertTrue("IT-SET-027 a folder error", a.errorPairs().contains("targetFolderUri" to "V_FOLDER_REQUIRED"))
        assertNull("IT-SET-027 a nothing saved", prefs(env)[regionKey])

        // (b) folder saved, permission revoked
        runBlocking { env.settings.saveTargetFolder(FOLDER, "A") }
        val b = save(m, input()).awaitResolved().asStore()
        assertEquals("IT-SET-027 b ok", false, b["ok"])
        assertTrue("IT-SET-027 b folder error", b.errorPairs().contains("targetFolderUri" to "V_FOLDER_REQUIRED"))
        assertNull("IT-SET-027 b nothing saved", prefs(env)[regionKey])

        // (c) saved folder with a valid permission
        m.grant(folderUri)
        val c = save(m, input()).awaitResolved().asStore()
        assertEquals("IT-SET-027 c ok", true, c["ok"])
        assertEquals("IT-SET-027 c saved", REGION, prefs(env)[regionKey])
    }

    @Test
    fun `IT-SET-028 処理中の保存は入力が不正でもE_BATCH_RUNNINGで拒否され何も保存されない`() {
        val env = newEnv()
        val m = side(env)
        withValidFolder(env, m)
        runBlocking { env.saveCompleteSettings() }
        val before = prefs(env).asMap()
        env.schedulerActive.set(true)

        val valid = save(m, input(bucket = "another-bucket")).awaitRejected()
        assertEquals("IT-SET-028 valid input", "E_BATCH_RUNNING", valid.code)
        val invalid = save(m, input(region = "tokyo", bucket = "")).awaitRejected()
        assertEquals("IT-SET-028 invalid input is not validated first", "E_BATCH_RUNNING", invalid.code)
        assertEquals("IT-SET-028 unchanged", before, prefs(env).asMap())

        env.schedulerActive.set(false)
        val ok = save(m, input(bucket = "another-bucket")).awaitResolved().asStore()
        assertEquals("IT-SET-028 after the run ends", true, ok["ok"])
        assertEquals("IT-SET-028 saved", "another-bucket", prefs(env)[bucketKey])
    }

    @Test
    fun `IT-SET-029 IDプールを変えるとゲストIDが消え同じなら残る`() {
        val env = newEnv()
        val m = side(env)
        withValidFolder(env, m)
        runBlocking {
            env.saveCompleteSettings(pool = POOL)
            env.settings.saveCognitoIdentityId("id-A")
        }

        // (a) same pool
        assertEquals("IT-SET-029 a ok", true, save(m, input(pool = POOL)).awaitResolved().asStore()["ok"])
        assertEquals("IT-SET-029 a guest id kept", "id-A", prefs(env)[guestKey])

        // (b) another pool of the same region
        assertEquals("IT-SET-029 b ok", true, save(m, input(pool = POOL_B)).awaitResolved().asStore()["ok"])
        assertNull("IT-SET-029 b guest id cleared", prefs(env)[guestKey])
        assertEquals("IT-SET-029 b pool", POOL_B, prefs(env)[poolKey])
    }

    @Test
    fun `IT-SET-030 getSettingsの型変換はnullとしきい値の丸めでゲストIDを返さない`() {
        // (a) empty DataStore
        val envA = newEnv()
        val a = PromiseProbe().also { side(envA).module.getSettings(it.promise) }.awaitResolved().asStore()
        assertEquals(
            "IT-SET-030 a keys",
            setOf("targetFolderUri", "targetFolderName", "awsRegion", "bucket", "basePrefix", "identityPoolId", "confidenceThreshold"),
            a.keys,
        )
        listOf("targetFolderUri", "targetFolderName", "awsRegion", "bucket", "basePrefix", "identityPoolId").forEach {
            assertTrue("IT-SET-030 a $it present", a.containsKey(it))
            assertNull("IT-SET-030 a $it null", a[it])
        }
        assertEquals("IT-SET-030 a threshold", 0.5, a["confidenceThreshold"] as Double, 0.0)

        // (b) threshold 0.55f and a guest id
        val envB = newEnv()
        runBlocking {
            envB.settings.saveS3(com.snapsort.data.S3Settings(REGION, BUCKET, PREFIX, POOL, 0.55f))
            envB.settings.saveCognitoIdentityId("guest-secret-id")
        }
        val b = PromiseProbe().also { side(envB).module.getSettings(it.promise) }.awaitResolved().asStore()
        assertEquals("IT-SET-030 b threshold is 0.55, not 0.550000011920929", 0.55, b["confidenceThreshold"] as Double, 0.0)
        assertFalse("IT-SET-030 b no guest id key", b.containsKey("cognitoIdentityId"))
        assertFalse("IT-SET-030 b no guest id value", b.values.any { it.toString().contains("guest-secret-id") })
    }

    @Test
    fun `IT-SET-031 DataStoreを開き直しても設定とフォルダが残る`() {
        val env = newEnv()
        val m = side(env)

        val picked = pick(m)
        m.result()
        picked.awaitResolved()
        m.grant(newUri)
        assertEquals("IT-SET-031 save ok", true, save(m, input(threshold = 0.65)).awaitResolved().asStore()["ok"])

        env.reopenStore()

        val s = PromiseProbe().also { m.module.getSettings(it.promise) }.awaitResolved().asStore()
        assertEquals("IT-SET-031 folder uri", ModuleSide.PICKED, s["targetFolderUri"])
        assertEquals("IT-SET-031 folder name", "A", s["targetFolderName"])
        assertEquals("IT-SET-031 region", REGION, s["awsRegion"])
        assertEquals("IT-SET-031 bucket", BUCKET, s["bucket"])
        assertEquals("IT-SET-031 prefix", PREFIX, s["basePrefix"])
        assertEquals("IT-SET-031 pool", POOL, s["identityPoolId"])
        assertEquals("IT-SET-031 threshold", 0.65, s["confidenceThreshold"] as Double, 0.0)
    }

    @Test
    fun `IT-SET-032 フォルダ選択の取消はnullで解決し権限も設定も変わらない`() {
        val env = newEnv()
        val m = side(env)
        val before = prefs(env).asMap()

        // (a) RESULT_CANCELED
        val a = pick(m)
        m.result(resultCode = Activity.RESULT_CANCELED, data = null)
        assertNull("IT-SET-032 a resolves null", a.awaitResolved())

        // (b) RESULT_OK without data
        val b = pick(m)
        m.result(resultCode = Activity.RESULT_OK, data = null)
        assertNull("IT-SET-032 b resolves null", b.awaitResolved())

        verify(exactly = 0) { m.resolver.takePersistableUriPermission(any(), any()) }
        verify(exactly = 0) { m.resolver.releasePersistableUriPermission(any(), any()) }
        assertEquals("IT-SET-032 settings unchanged", before, prefs(env).asMap())

        // another request code is ignored and the pending promise stays pending
        val c = pick(m)
        m.result(code = 0x1234)
        assertFalse("IT-SET-032 c still pending", c.isSettled)
        m.result(resultCode = Activity.RESULT_CANCELED, data = null)
        assertNull("IT-SET-032 c resolves null once the real result arrives", c.awaitResolved())
    }

    @Test
    fun `IT-SET-033 フォルダ選択の成功で権限が永続化され設定が保存されuriとnameが返る`() {
        // (a) the document name is known
        val env = newEnv()
        val m = side(env)
        m.folderName = "Photos"
        val p = pick(m)
        m.result()
        val r = p.awaitResolved().asStore()
        assertEquals("IT-SET-033 uri", ModuleSide.PICKED, r["uri"])
        assertEquals("IT-SET-033 name", "Photos", r["name"])
        verify(exactly = 1) { m.resolver.takePersistableUriPermission(newUri, rwFlags) }
        assertEquals("IT-SET-033 stored uri", ModuleSide.PICKED, prefs(env)[folderKey])
        assertEquals("IT-SET-033 stored name", "Photos", prefs(env)[folderNameKey])

        // (b) no name: the last segment of the URI
        val envB = newEnv()
        val mb = side(envB)
        mb.noDocument = true
        val pb = pick(mb)
        mb.result()
        assertEquals("IT-SET-033 last segment", newUri.lastPathSegment, pb.awaitResolved().asStore()["name"])

        // (c) no name and no segment: the whole URI
        val envC = newEnv()
        val mc = side(envC)
        mc.noDocument = true
        val bare = Uri.parse("content://x")
        val pc = pick(mc)
        mc.result(data = Intent().setData(bare))
        assertEquals("IT-SET-033 whole uri", bare.toString(), pc.awaitResolved().asStore()["name"])
        assertEquals("IT-SET-033 stored whole uri", bare.toString(), prefs(envC)[folderNameKey])
    }

    @Test
    fun `IT-SET-034 処理中のフォルダ選択結果は拒否され権限も設定も変わらない`() {
        val env = newEnv()
        val m = side(env)
        runBlocking { env.settings.saveTargetFolder(oldUri.toString(), "Old") }
        m.grant(oldUri)
        env.schedulerActive.set(true)
        val before = prefs(env).asMap()

        val p = pick(m)
        m.result()

        assertEquals("IT-SET-034", "E_BATCH_RUNNING", p.awaitRejected().code)
        verify(exactly = 0) { m.resolver.takePersistableUriPermission(any(), any()) }
        verify(exactly = 0) { m.resolver.releasePersistableUriPermission(any(), any()) }
        assertEquals("IT-SET-034 folder unchanged", before, prefs(env).asMap())
        assertEquals("IT-SET-034 old folder", oldUri.toString(), prefs(env)[folderKey])
    }

    @Test
    fun `IT-SET-035 前のフォルダの権限は別のフォルダで権限が残っているときだけ解放される`() {
        // (a) another folder, the old permission is valid -> released
        run {
            val env = newEnv()
            val m = side(env)
            runBlocking { env.settings.saveTargetFolder(oldUri.toString(), "Old") }
            m.grant(oldUri)
            val p = pick(m)
            m.result()
            p.awaitResolved()
            verify(exactly = 1) { m.resolver.releasePersistableUriPermission(oldUri, rwFlags) }
            verify(exactly = 1) { m.resolver.takePersistableUriPermission(newUri, rwFlags) }
            assertEquals("IT-SET-035 a saved", ModuleSide.PICKED, prefs(env)[folderKey])
        }
        // (b) the same folder again -> not released
        run {
            val env = newEnv()
            val m = side(env)
            runBlocking { env.settings.saveTargetFolder(ModuleSide.PICKED, "New") }
            m.grant(newUri)
            val p = pick(m)
            m.result()
            p.awaitResolved()
            verify(exactly = 0) { m.resolver.releasePersistableUriPermission(any(), any()) }
            verify(exactly = 1) { m.resolver.takePersistableUriPermission(newUri, rwFlags) }
        }
        // (c) another folder, the old permission is already gone -> release not called
        run {
            val env = newEnv()
            val m = side(env)
            runBlocking { env.settings.saveTargetFolder(oldUri.toString(), "Old") }
            val p = pick(m)
            m.result()
            p.awaitResolved()
            verify(exactly = 0) { m.resolver.releasePersistableUriPermission(any(), any()) }
            verify(exactly = 1) { m.resolver.takePersistableUriPermission(newUri, rwFlags) }
            assertEquals("IT-SET-035 c saved", ModuleSide.PICKED, prefs(env)[folderKey])
        }
        // (d) releasing fails -> a warning, but the new folder is saved and the pick succeeds
        run {
            val env = newEnv()
            val m = side(env)
            runBlocking { env.settings.saveTargetFolder(oldUri.toString(), "Old") }
            m.grant(oldUri)
            every { m.resolver.releasePersistableUriPermission(any(), any()) } throws SecurityException("gone")
            val p = pick(m)
            m.result()
            p.awaitResolved()
            assertTrue(
                "IT-SET-035 d warning",
                env.logs.at(AppLogger.Level.WARN).any { it.message.contains("could not release the previous folder") },
            )
            assertEquals("IT-SET-035 d saved", ModuleSide.PICKED, prefs(env)[folderKey])
            verify(exactly = 1) { m.resolver.takePersistableUriPermission(newUri, rwFlags) }
        }
    }

    @Test
    fun `IT-SET-036 権限の永続化に失敗するとE_PICK_FAILEDで設定は変わらず旧フォルダも解放されない`() {
        val env = newEnv()
        val m = side(env)
        runBlocking { env.settings.saveTargetFolder(oldUri.toString(), "Old") }
        m.grant(oldUri)
        every { m.resolver.takePersistableUriPermission(any(), any()) } throws SecurityException("denied")
        val before = prefs(env).asMap()

        val p = pick(m)
        m.result()

        assertEquals("IT-SET-036", "E_PICK_FAILED", p.awaitRejected().code)
        verify(exactly = 0) { m.resolver.releasePersistableUriPermission(any(), any()) }
        assertEquals("IT-SET-036 unchanged", before, prefs(env).asMap())
        assertEquals("IT-SET-036 old folder kept", oldUri.toString(), prefs(env)[folderKey])
    }

    @Test
    fun `IT-SET-037 選択画面を開けない場合と二重に開く場合にPromiseが必ず決着する`() {
        // (a) no activity
        run {
            val env = newEnv()
            val m = side(env)
            every { m.ctx.currentActivity } returns null
            assertEquals("IT-SET-037 a", "E_NO_ACTIVITY", pick(m).awaitRejected().code)
        }
        // (b) two picks in a row: the first is rejected, only the second is live
        run {
            val env = newEnv()
            val m = side(env)
            val first = pick(m)
            val second = pick(m)
            val rejected = first.awaitRejected()
            assertEquals("IT-SET-037 b first", "E_PICK_FAILED", rejected.code)
            assertTrue("IT-SET-037 b message", rejected.message!!.contains("another folder pick started"))
            assertFalse("IT-SET-037 b second still pending", second.isSettled)
            m.result()
            assertEquals("IT-SET-037 b second resolves", ModuleSide.PICKED, second.awaitResolved().asStore()["uri"])
            assertEquals("IT-SET-037 b first never resolves", 0, first.resolveCalls.get())
        }
        // (c) the picker cannot be started: rejected, and nothing stays pending
        run {
            val env = newEnv()
            val m = side(env)
            every { m.activity.startActivityForResult(any<Intent>(), any<Int>()) } throws ActivityNotFoundException("no picker")
            val p = pick(m)
            assertEquals("IT-SET-037 c", "E_PICK_FAILED", p.awaitRejected().code)
            m.result()
            assertEquals("IT-SET-037 c late result is ignored", 1, p.rejectCalls.get() + p.resolveCalls.get())
            verify(exactly = 0) { m.resolver.takePersistableUriPermission(any(), any()) }
            assertNull("IT-SET-037 c nothing saved", prefs(env)[folderKey])
        }
    }

    @Test
    fun `IT-SET-038 接続テストの成功と失敗と設定不足がok errorCodeに変換される`() {
        // (a) valid settings -> ok
        val envA = newEnv()
        envA.saveCompleteSettings()
        val a = PromiseProbe().also { side(envA).module.testConnection(it.promise) }.awaitResolved().asStore()
        assertEquals("IT-SET-038 a ok", true, a["ok"])
        assertNull("IT-SET-038 a errorCode", a["errorCode"])

        // (b) Cognito refuses -> resolved with ok=false, a warning without credentials
        val envB = newEnv()
        envB.saveCompleteSettings()
        envB.cognito.credFailureAlways = CredentialsException(transient = false, message = "refused by the pool")
        val pb = PromiseProbe().also { side(envB).module.testConnection(it.promise) }
        val b = pb.awaitResolved().asStore()
        assertEquals("IT-SET-038 b ok", false, b["ok"])
        assertEquals("IT-SET-038 b errorCode", "CREDENTIALS_ERROR", b["errorCode"])
        assertEquals("IT-SET-038 b resolved, not rejected", 0, pb.rejectCalls.get())
        val warns = envB.logs.at(AppLogger.Level.WARN).filter { it.message.contains("connection test failed") }
        assertEquals("IT-SET-038 b warning", 1, warns.size)
        assertFalse(
            "IT-SET-038 b no credentials in the log",
            envB.logs.text().let {
                it.contains(SECRET) || it.contains(TOKEN) ||
                    it.contains(ACCESS_KEY_PREFIX)
            },
        )

        // (c) nothing saved, and only the region saved
        val envC = newEnv()
        val c = PromiseProbe().also { side(envC).module.testConnection(it.promise) }.awaitResolved().asStore()
        assertEquals("IT-SET-038 c1 ok", false, c["ok"])
        assertEquals("IT-SET-038 c1 errorCode", "CREDENTIALS_ERROR", c["errorCode"])
        assertEquals("IT-SET-038 c1 no Cognito call", 0, envC.cognito.calls.size)
        val envD = newEnv()
        runBlocking { envD.store.edit { it[regionKey] = REGION } }
        val d = PromiseProbe().also { side(envD).module.testConnection(it.promise) }.awaitResolved().asStore()
        assertEquals("IT-SET-038 c2 ok", false, d["ok"])
        assertEquals("IT-SET-038 c2 errorCode", "CREDENTIALS_ERROR", d["errorCode"])
        assertTrue(
            "IT-SET-038 c warnings",
            envC.logs.at(AppLogger.Level.WARN).isNotEmpty() && envD.logs.at(AppLogger.Level.WARN).isNotEmpty(),
        )
    }

    @Test
    fun `IT-SET-039 接続テストは保存済みの設定でキャッシュを使わず取り直しS3には書かない`() {
        val env = newEnv()
        val m = side(env)
        withValidFolder(env, m)
        runBlocking { env.saveCompleteSettings(pool = POOL) }
        // a valid cache exists
        runBlocking { env.credentials.current() }
        assertEquals(
            "IT-SET-039 warm-up",
            listOf("GetId($REGION,$POOL)", "GetCredentials($REGION,$REGION:identity-1)"),
            env.cognito.calls.toList(),
        )

        // step 1: the cache is valid, yet the test fetches again
        val first = PromiseProbe().also { m.module.testConnection(it.promise) }.awaitResolved().asStore()
        assertEquals("IT-SET-039 first ok", true, first["ok"])
        assertEquals("IT-SET-039 first fetched again", 2, env.cognito.credCalls.get())
        assertEquals("IT-SET-039 guest id reused", 1, env.cognito.idCalls.get())

        // step 2: save pool B, then test again
        assertEquals("IT-SET-039 save", true, save(m, input(pool = POOL_B)).awaitResolved().asStore()["ok"])
        assertNull("IT-SET-039 guest id cleared by the save", prefs(env)[guestKey])
        val second = PromiseProbe().also { m.module.testConnection(it.promise) }.awaitResolved().asStore()
        assertEquals("IT-SET-039 second ok", true, second["ok"])
        assertTrue("IT-SET-039 GetId for pool B", env.cognito.calls.contains("GetId($REGION,$POOL_B)"))
        assertEquals("IT-SET-039 new guest id saved", "$REGION:identity-2", prefs(env)[guestKey])
        assertEquals("IT-SET-039 PutObject never called", 0, env.putter.calls.size)
    }

    @Test
    fun `IT-SET-040 ログにIDプールIDもゲストIDも認証情報も生では出ない`() {
        val env = newEnv()
        val m = side(env)
        withValidFolder(env, m)
        assertEquals("IT-SET-040 save", true, save(m, input(pool = POOL)).awaitResolved().asStore()["ok"])
        env.cognito.credFailureAlways = CredentialsException(transient = false, message = "refused by the pool")

        val r = PromiseProbe().also { m.module.testConnection(it.promise) }.awaitResolved().asStore()
        assertEquals("IT-SET-040 failed", false, r["ok"])

        val text = env.logs.text()
        assertTrue("IT-SET-040 something was logged", text.contains("settings saved") && text.contains("connection test failed"))
        assertTrue("IT-SET-040 masked", text.contains("…cdef"))
        assertFalse("IT-SET-040 pool uuid", text.contains("12345678-90ab-cdef-1234-567890abcdef"))
        assertFalse("IT-SET-040 pool", text.contains(POOL))
        assertFalse("IT-SET-040 guest id", text.contains("identity-1"))
        assertFalse("IT-SET-040 credentials", text.contains(SECRET) || text.contains(TOKEN) || text.contains(ACCESS_KEY_PREFIX))
    }

    @Test
    fun `IT-SET-041 想定外の例外はE_UNEXPECTEDで返りエラーログに例外が残る`() {
        val broken =
            object : DataStore<Preferences> {
                override val data: Flow<Preferences> = flow { throw IOException("corrupt preferences file") }

                override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                    throw IOException("corrupt preferences file")
            }
        val env = newEnv(broken)
        val m = side(env)

        val g = PromiseProbe().also { m.module.getSettings(it.promise) }
        val gr = g.awaitRejected()
        assertEquals("IT-SET-041 getSettings", "E_UNEXPECTED", gr.code)
        assertTrue("IT-SET-041 getSettings cause", gr.error is IOException)

        val s = save(m, input())
        val sr = s.awaitRejected()
        assertEquals("IT-SET-041 saveSettings", "E_UNEXPECTED", sr.code)
        assertTrue("IT-SET-041 saveSettings cause", sr.error is IOException)

        assertEquals("IT-SET-041 each promise settled once", listOf(1, 1), listOf(g.rejectCalls.get(), s.rejectCalls.get()))
        val errors = env.logs.at(AppLogger.Level.ERROR)
        assertEquals("IT-SET-041 error logs", 2, errors.size)
        assertTrue("IT-SET-041 exception type kept", errors.all { it.error is IOException })
        assertTrue("IT-SET-041 code in the log", errors.all { it.message.contains("E_UNEXPECTED") })
    }
}
