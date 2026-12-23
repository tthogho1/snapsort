package com.snapsort.bridge

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Intent
import android.content.UriPermission
import android.content.res.AssetManager
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import aws.smithy.kotlin.runtime.auth.awscredentials.Credentials
import com.facebook.react.bridge.ActivityEventListener
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.JavaOnlyArray
import com.facebook.react.bridge.JavaOnlyMap
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.bridge.WritableMap
import com.snapsort.batch.BatchNotifications
import com.snapsort.batch.BatchScheduler
import com.snapsort.common.AppException
import com.snapsort.common.AppLanguage
import com.snapsort.common.AppLogger
import com.snapsort.common.Clock
import com.snapsort.common.ServiceLocator
import com.snapsort.data.AppDatabase
import com.snapsort.data.AutoCaptureSettings
import com.snapsort.data.BatchRunDao
import com.snapsort.data.BatchRunEntity
import com.snapsort.data.RunState
import com.snapsort.data.S3Settings
import com.snapsort.data.Settings
import com.snapsort.data.SettingsRepository
import com.snapsort.upload.CognitoCredentialsProvider
import com.snapsort.upload.CredentialsException
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SnapSortModuleTest {
    private val modelJson =
        """{"name":"yolo26n-coco","version":"1","modelFile":"yolo26n.tflite","labelsFile":"labels.txt","inputSize":640,"inputLayout":"NCHW","outputFormat":"end2end_xyxy_conf_cls","maxDetections":300}"""

    /** WritableMap that does not touch native code (JavaOnlyMap) instead of WritableNativeMap. */
    private class FakeMap {
        val map: WritableMap = JavaOnlyMap()
        val store: Map<String, Any?> get() = (map as JavaOnlyMap).toHashMap()
    }

    private val createdMaps = CopyOnWriteArrayList<FakeMap>()
    private val openedAssets = CopyOnWriteArrayList<String>()
    private val openThreads = CopyOnWriteArrayList<Thread>()

    @Before
    fun setUp() {
        createdMaps.clear()
        openedAssets.clear()
        openThreads.clear()
        // Arguments.createMap() would create a native-backed WritableNativeMap; return a JavaOnlyMap instead.
        mockkStatic(Arguments::class)
        every { Arguments.createMap() } answers { FakeMap().also { createdMaps += it }.map }
        every { Arguments.createArray() } answers { JavaOnlyArray() }
    }

    @After
    fun tearDown() = unmockkAll()

    private fun labelsOf(n: Int): ByteArray = (0 until n).joinToString("\n", postfix = "\n") { "label$it" }.toByteArray()

    private fun context(
        files: Map<String, ByteArray> = defaultFiles(),
        openError: Throwable? = null,
    ): ReactApplicationContext {
        val am = mockk<AssetManager>()
        every { am.open(any<String>()) } answers {
            val name = firstArg<String>()
            openedAssets += name
            openThreads += Thread.currentThread()
            if (openError != null) throw openError
            ByteArrayInputStream(files[name] ?: throw FileNotFoundException(name))
        }
        val ctx = mockk<ReactApplicationContext>(relaxed = true)
        every { ctx.assets } returns am
        return ctx
    }

    private fun defaultFiles(labels: ByteArray = labelsOf(3)): Map<String, ByteArray> =
        mapOf(
            "models/model.json" to modelJson.toByteArray(),
            "models/labels.txt" to labels,
        )

    private fun storeOf(resolved: Any?): Map<String, Any?> {
        val found = createdMaps.firstOrNull { it.map === resolved }
        assertTrue("resolved value must be a map created by Arguments.createMap()", found != null)
        return found!!.store
    }

    private fun expectResolved(promise: Promise): Map<String, Any?> {
        val arg = slot<Any>()
        verify(exactly = 1, timeout = 5000) { promise.resolve(capture(arg)) }
        return storeOf(arg.captured)
    }

    private fun expectRejected(
        id: String,
        promise: Promise,
        code: String,
    ): Pair<String, Throwable> {
        val msg = slot<String>()
        val ex = slot<Throwable>()
        verify(exactly = 1, timeout = 5000) { promise.reject(code, capture(msg), capture(ex)) }
        verify(exactly = 0) { promise.resolve(any()) }
        assertTrue("$id message should not be empty", msg.captured.isNotEmpty())
        return msg.captured to ex.captured
    }

    @Test
    fun `UT-MOD-001 getModelInfo は name と version と numClasses と inputSize を resolve する`() {
        val promise = mockk<Promise>(relaxed = true)
        SnapSortModule(context()).getModelInfo(promise)

        val values = expectResolved(promise)
        assertEquals("UT-MOD-001 name", "yolo26n-coco", values["name"])
        assertEquals("UT-MOD-001 version", "1", values["version"])
        assertEquals("UT-MOD-001 numClasses", 3, (values["numClasses"] as Number).toInt())
        assertEquals("UT-MOD-001 inputSize", 640, (values["inputSize"] as Number).toInt())
        assertEquals("UT-MOD-001 keys", setOf("name", "version", "numClasses", "inputSize"), values.keys)
        verify(exactly = 0) { promise.reject(any<String>(), any<String>(), any<Throwable>()) }
    }

    @Test
    fun `UT-MOD-002 numClasses はラベルの行数と一致する`() {
        for (n in listOf(1, 80)) {
            val promise = mockk<Promise>(relaxed = true)
            SnapSortModule(context(defaultFiles(labelsOf(n)))).getModelInfo(promise)
            assertEquals("UT-MOD-002 n=$n", n, (expectResolved(promise)["numClasses"] as Number).toInt())
        }
    }

    @Test
    fun `UT-MOD-003 モデル設定が不正な場合は MODEL_INVALID で reject する`() {
        val cases =
            mapOf(
                "A model.json missing" to emptyMap<String, ByteArray>(),
                "B model.json invalid" to mapOf("models/model.json" to "{".toByteArray(), "models/labels.txt" to labelsOf(3)),
                "C labels empty" to defaultFiles(ByteArray(0)),
            )
        for ((name, files) in cases) {
            val promise = mockk<Promise>(relaxed = true)
            SnapSortModule(context(files)).getModelInfo(promise)
            val (_, ex) = expectRejected("UT-MOD-003 $name", promise, "MODEL_INVALID")
            assertTrue("UT-MOD-003 $name throwable is AppException", ex is AppException)
        }
    }

    @Test
    fun `UT-MOD-004 想定外の例外は E_UNEXPECTED で reject する`() {
        val boom = IllegalStateException("boom")
        val promise = mockk<Promise>(relaxed = true)
        SnapSortModule(context(openError = boom)).getModelInfo(promise)

        val msg = slot<String>()
        val ex = slot<Throwable>()
        verify(exactly = 1, timeout = 5000) { promise.reject("E_UNEXPECTED", capture(msg), capture(ex)) }
        assertEquals("UT-MOD-004 message", "boom", msg.captured)
        assertTrue("UT-MOD-004 throwable", ex.captured === boom)
        verify(exactly = 0) { promise.resolve(any()) }
    }

    @Test
    fun `UT-MOD-005 resolve か reject のどちらか一方だけが 1 回呼ばれる`() {
        // success
        val ok = mockk<Promise>(relaxed = true)
        SnapSortModule(context()).getModelInfo(ok)
        verify(exactly = 1, timeout = 5000) { ok.resolve(any()) }
        // failure (model.json missing)
        val ng = mockk<Promise>(relaxed = true)
        SnapSortModule(context(emptyMap())).getModelInfo(ng)
        verify(exactly = 1, timeout = 5000) { ng.reject(any<String>(), any<String>(), any<Throwable>()) }

        Thread.sleep(500)
        verify(exactly = 1) { ok.resolve(any()) }
        verify(exactly = 0) { ok.reject(any<String>(), any<String>(), any<Throwable>()) }
        verify(exactly = 0) { ng.resolve(any()) }
        verify(exactly = 1) { ng.reject(any<String>(), any<String>(), any<Throwable>()) }
    }

    @Test
    fun `UT-MOD-006 getModelInfo は呼び出しスレッドをブロックせず IO スレッドで処理する`() {
        val testThread = Thread.currentThread()
        val promise = mockk<Promise>(relaxed = true)
        SnapSortModule(context()).getModelInfo(promise)
        verify(exactly = 1, timeout = 5000) { promise.resolve(any()) }

        assertTrue("UT-MOD-006 assets were opened", openThreads.isNotEmpty())
        for (t in openThreads) {
            assertNotEquals("UT-MOD-006 thread differs from caller", testThread, t)
            assertTrue("UT-MOD-006 thread name '${t.name}'", t.name.startsWith("DefaultDispatcher-worker-"))
        }
    }

    @Test
    fun `UT-MOD-007 invalidate 後に getModelInfo を呼んでも Promise は決着しない`() {
        val module = SnapSortModule(context())
        val promise = mockk<Promise>(relaxed = true)
        module.invalidate()
        module.getModelInfo(promise)

        Thread.sleep(1000) // waiting is used only to confirm that nothing happens
        verify(exactly = 0) { promise.resolve(any()) }
        verify(exactly = 0) { promise.reject(any<String>(), any<String>(), any<Throwable>()) }
        assertEquals("UT-MOD-007 assets opened", 0, openedAssets.size)
    }

    @Test
    fun `UT-MOD-008 モジュール名は SnapSort である`() {
        assertEquals("UT-MOD-008 getName", "SnapSort", SnapSortModule(context()).getName())
        assertEquals("UT-MOD-008 NAME", "SnapSort", SnapSortModule.NAME)
    }

    @Test
    fun `UT-MOD-009 getModelInfo を連続して呼んでも毎回独立して結果を返す`() {
        val module = SnapSortModule(context())
        val promises = List(3) { mockk<Promise>(relaxed = true) }
        promises.forEach { module.getModelInfo(it) }
        val results = promises.map { expectResolved(it) }
        for ((i, values) in results.withIndex()) {
            assertEquals("UT-MOD-009 name #$i", "yolo26n-coco", values["name"])
            assertEquals("UT-MOD-009 version #$i", "1", values["version"])
            assertEquals("UT-MOD-009 numClasses #$i", 3, (values["numClasses"] as Number).toInt())
            assertEquals("UT-MOD-009 inputSize #$i", 640, (values["inputSize"] as Number).toInt())
        }
    }

    // ------------------------------------------------------------------------------------------
    // 2026-12-06: settings / folder pick / connection test / batch / progress events (UT-MOD-010..048)
    // ServiceLocator is replaced with mocks; ReactApplicationContext is a relaxed mock.
    // ------------------------------------------------------------------------------------------

    private val pool = "ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef"
    private val pickRequest = 0x5a5a
    private val rwFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private val newUri: Uri by lazy { Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ADCIM%2FA") }
    private val oldUri: Uri by lazy { Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ADCIM%2FB") }
    private val t0 = Instant.parse("2026-12-05T01:15:30.123Z").toEpochMilli()

    private data class LogLine(
        val level: AppLogger.Level,
        val message: String,
        val error: Throwable?,
    )

    private fun row(
        state: RunState = RunState.RUNNING,
        total: Int = 10,
        uploaded: Int = 5,
        failed: Int = 2,
        unknown: Int = 1,
        finishedAt: Long? = null,
        errorCode: String? = null,
    ) = BatchRunEntity(
        runId = "run-1",
        state = state,
        total = total,
        uploaded = uploaded,
        failed = failed,
        unknownCount = unknown,
        errorCode = errorCode,
        startedAt = t0,
        finishedAt = finishedAt,
    )

    private fun validInput(
        region: String? = "ap-northeast-1",
        bucket: String? = "snapsort-photos",
    ): ReadableMap =
        JavaOnlyMap.of(
            "awsRegion",
            region,
            "bucket",
            bucket,
            "basePrefix",
            "snapsort",
            "identityPoolId",
            pool,
            "confidenceThreshold",
            0.5,
        )

    private fun waitUntil(
        what: String,
        timeoutMs: Long = 5000,
        cond: () -> Boolean,
    ) {
        val end = System.nanoTime() + timeoutMs * 1_000_000
        while (!cond()) {
            if (System.nanoTime() > end) throw AssertionError("timeout waiting for $what")
            Thread.sleep(10)
        }
    }

    private fun errorsOf(store: Map<String, Any?>): List<Pair<String?, String?>> {
        val a = store["errors"] as JavaOnlyArray
        return (0 until a.size()).map {
            val m = a.getMap(it)!!
            m.getString("field") to m.getString("code")
        }
    }

    private inner class Env {
        val logs = CopyOnWriteArrayList<LogLine>()
        val events = CopyOnWriteArrayList<Pair<String, Any?>>()
        val settings = mockk<SettingsRepository>(relaxed = true)
        val scheduler = mockk<BatchScheduler>(relaxed = true)
        val credentials = mockk<CognitoCredentialsProvider>(relaxed = true)
        val dao = mockk<BatchRunDao>(relaxed = true)
        val db = mockk<AppDatabase>(relaxed = true)
        val resolver = mockk<ContentResolver>(relaxed = true)
        val activity = mockk<Activity>(relaxed = true)
        val ctx = mockk<ReactApplicationContext>(relaxed = true)
        val listenerSlot = slot<ActivityEventListener>()
        val persisted = CopyOnWriteArrayList<UriPermission>()
        val progress = MutableSharedFlow<BatchRunEntity?>(extraBufferCapacity = 64)
        var onEmit: (String, Any?) -> Unit = { name, data -> events += name to data }
        var folderName: String? = "A"
        var noDocument = false
        val clock =
            object : Clock {
                override fun nowMillis(): Long = t0

                override fun zone(): ZoneId = ZoneId.of("Asia/Tokyo")
            }
        val sink = AppLogger.Sink { level, _, message, error -> logs += LogLine(level, message, error) }
        val module: SnapSortModule

        init {
            mockkObject(ServiceLocator)
            every { ServiceLocator.settings } returns settings
            every { ServiceLocator.scheduler } returns scheduler
            every { ServiceLocator.credentials } returns credentials
            every { ServiceLocator.database } returns db
            every { ServiceLocator.clock } returns clock
            every { ServiceLocator.logger } answers { AppLogger(clock = clock, sink = sink, debugEnabled = false) }
            every { db.batchRunDao() } returns dao
            every { dao.observeLatest() } returns progress
            coEvery { scheduler.isActive() } returns false
            coEvery { scheduler.enqueue() } returns "run-1"
            coEvery { settings.current() } returns Settings()
            every { resolver.persistedUriPermissions } answers { persisted.toList() }
            every { ctx.contentResolver } returns resolver
            every { ctx.currentActivity } returns activity
            every { ctx.addActivityEventListener(capture(listenerSlot)) } returns Unit
            every { ctx.emitDeviceEvent(any(), any()) } answers { onEmit(firstArg(), secondArg()) }
            mockkStatic(DocumentFile::class)
            every { DocumentFile.fromTreeUri(any(), any()) } answers {
                if (noDocument) {
                    null
                } else {
                    mockk<DocumentFile>().also { d -> every { d.name } answers { folderName } }
                }
            }
            module = SnapSortModule(ctx)
        }

        fun withSettings(s: Settings) {
            coEvery { settings.current() } returns s
        }

        fun grant(
            uri: Uri,
            read: Boolean = true,
        ) {
            persisted +=
                mockk<UriPermission>().also {
                    every { it.uri } returns uri
                    every { it.isReadPermission } returns read
                }
        }

        fun result(
            code: Int = pickRequest,
            resultCode: Int = Activity.RESULT_OK,
            data: Intent? = Intent().setData(newUri),
        ) = listenerSlot.captured.onActivityResult(activity, code, resultCode, data)

        fun lines(level: AppLogger.Level) = logs.filter { it.level == level }

        fun stores() = events.map { (it.second as JavaOnlyMap).toHashMap() }

        fun awaitSubscribed() = waitUntil("progress subscription") { progress.subscriptionCount.value > 0 }

        fun emit(r: BatchRunEntity?) = runBlocking { progress.emit(r) }

        fun promise(): Promise = mockk(relaxed = true)
    }

    @Test
    fun `UT-MOD-010 getSettings は保存済みの設定を JS の形で resolve する`() {
        val env = Env()
        env.withSettings(
            Settings(
                targetFolderUri = newUri.toString(),
                targetFolderName = "A",
                awsRegion = "ap-northeast-1",
                bucket = "snapsort-photos",
                basePrefix = "snapsort",
                identityPoolId = pool,
                confidenceThreshold = 0.5f,
                cognitoIdentityId = "ap-northeast-1:guest-1",
            ),
        )
        val p = env.promise()
        env.module.getSettings(p)

        val s = expectResolved(p)
        assertEquals(
            "UT-MOD-010 keys",
            setOf("targetFolderUri", "targetFolderName", "awsRegion", "bucket", "basePrefix", "identityPoolId", "confidenceThreshold"),
            s.keys,
        )
        assertEquals("UT-MOD-010 uri", newUri.toString(), s["targetFolderUri"])
        assertEquals("UT-MOD-010 region", "ap-northeast-1", s["awsRegion"])
        assertFalse("UT-MOD-010 no guest id", s.containsKey("cognitoIdentityId"))
        verify(exactly = 0) { p.reject(any<String>(), any<String>(), any<Throwable>()) }
    }

    @Test
    fun `UT-MOD-011 saveSettings は検証に通れば保存して ok true と空の errors を resolve する`() {
        val env = Env()
        env.withSettings(Settings(targetFolderUri = newUri.toString()))
        env.grant(newUri)
        val p = env.promise()
        env.module.saveSettings(validInput(), p)

        val r = expectResolved(p)
        assertEquals("UT-MOD-011 ok", true, r["ok"])
        assertEquals("UT-MOD-011 errors empty", 0, (r["errors"] as JavaOnlyArray).size())
        coVerify(exactly = 1) {
            env.settings.saveS3(S3Settings("ap-northeast-1", "snapsort-photos", "snapsort", pool, 0.5f))
        }
        val info = env.lines(AppLogger.Level.INFO).filter { it.message.contains("settings saved") }
        assertEquals("UT-MOD-011 info log count", 1, info.size)
        assertTrue("UT-MOD-011 masked tail", info[0].message.contains("…cdef"))
        assertFalse("UT-MOD-011 full pool id not logged", info[0].message.contains(pool))
        verify(exactly = 0) { p.reject(any<String>(), any<String>(), any<Throwable>()) }
    }

    @Test
    fun `UT-MOD-012 saveSettings は検証エラーを resolve で返し保存しない`() {
        val env = Env()
        env.withSettings(Settings(targetFolderUri = newUri.toString()))
        env.grant(newUri)
        val p = env.promise()
        env.module.saveSettings(validInput(region = "tokyo", bucket = ""), p)

        val r = expectResolved(p)
        assertEquals("UT-MOD-012 ok", false, r["ok"])
        assertEquals(
            "UT-MOD-012 errors",
            listOf("awsRegion" to "V_REGION_FORMAT", "bucket" to "V_REQUIRED"),
            errorsOf(r),
        )
        coVerify(exactly = 0) { env.settings.saveS3(any()) }
        verify(exactly = 0) { p.reject(any<String>(), any<String>(), any<Throwable>()) }
    }

    @Test
    fun `UT-MOD-013 saveSettings は保存済みフォルダの永続権限の有無を hasFolder として検証に渡す`() {
        for (name in listOf("A no folder", "B no permission", "C permitted")) {
            val env = Env()
            when (name[0]) {
                'A' -> {
                    env.withSettings(Settings(targetFolderUri = null))
                }

                'B' -> {
                    env.withSettings(Settings(targetFolderUri = newUri.toString()))
                }

                else -> {
                    env.withSettings(Settings(targetFolderUri = newUri.toString()))
                    env.grant(newUri)
                }
            }
            val p = env.promise()
            env.module.saveSettings(validInput(), p)
            val r = expectResolved(p)
            if (name[0] == 'C') {
                assertEquals("UT-MOD-013 $name ok", true, r["ok"])
                coVerify(exactly = 1) { env.settings.saveS3(any()) }
            } else {
                assertEquals("UT-MOD-013 $name ok", false, r["ok"])
                assertTrue("UT-MOD-013 $name folder error", errorsOf(r).contains("targetFolderUri" to "V_FOLDER_REQUIRED"))
                coVerify(exactly = 0) { env.settings.saveS3(any()) }
            }
        }
    }

    @Test
    fun `UT-MOD-014 saveSettings は一括処理の実行中は E_BATCH_RUNNING で reject する`() {
        val env = Env()
        coEvery { env.scheduler.isActive() } returns true
        val p = env.promise()
        env.module.saveSettings(validInput(), p)

        val (_, ex) = expectRejected("UT-MOD-014", p, "E_BATCH_RUNNING")
        assertTrue("UT-MOD-014 throwable is AppException", ex is AppException)
        coVerify(exactly = 0) { env.settings.saveS3(any()) }
        verify(exactly = 0) { p.resolve(any()) }
    }

    @Test
    fun `UT-MOD-015 saveSettings の保存で想定外の例外が起きたら E_UNEXPECTED で reject する`() {
        val env = Env()
        env.withSettings(Settings(targetFolderUri = newUri.toString()))
        env.grant(newUri)
        val boom = IOException("disk full")
        coEvery { env.settings.saveS3(any()) } throws boom
        val p = env.promise()
        env.module.saveSettings(validInput(), p)

        val (msg, ex) = expectRejected("UT-MOD-015", p, "E_UNEXPECTED")
        assertEquals("UT-MOD-015 message", "disk full", msg)
        assertSame("UT-MOD-015 throwable", boom, ex)
        val errors = env.lines(AppLogger.Level.ERROR)
        assertEquals("UT-MOD-015 error log count", 1, errors.size)
        assertTrue("UT-MOD-015 error code", errors[0].message.contains("code=E_UNEXPECTED"))
    }

    @Test
    fun `UT-MOD-016 saveSettings は JS の入力の欠けや null を null として検証に渡す`() {
        val env = Env()
        env.withSettings(Settings(targetFolderUri = newUri.toString()))
        env.grant(newUri)
        val p = env.promise()
        env.module.saveSettings(JavaOnlyMap(), p)

        val r = expectResolved(p)
        assertEquals("UT-MOD-016 ok", false, r["ok"])
        val errors = errorsOf(r)
        assertEquals("UT-MOD-016 error count", 5, errors.size)
        assertEquals(
            "UT-MOD-016 fields",
            setOf("awsRegion", "bucket", "basePrefix", "identityPoolId", "confidenceThreshold"),
            errors.map { it.first }.toSet(),
        )
        assertTrue("UT-MOD-016 all V_REQUIRED", errors.all { it.second == "V_REQUIRED" })
        verify(exactly = 0) { p.reject(any<String>(), any<String>(), any<Throwable>()) }
    }

    @Test
    fun `UT-MOD-017 pickTargetFolder は Activity がなければ E_NO_ACTIVITY で reject する`() {
        val env = Env()
        every { env.ctx.currentActivity } returns null
        val p = env.promise()
        env.module.pickTargetFolder(p)

        verify(exactly = 1) { p.reject("E_NO_ACTIVITY", "no activity") }
        verify(exactly = 0) { env.activity.startActivityForResult(any<Intent>(), any<Int>()) }
    }

    @Test
    fun `UT-MOD-018 pickTargetFolder はフォルダ選択画面を永続化できる権限付きで開く`() {
        val env = Env()
        val p = env.promise()
        env.module.pickTargetFolder(p)

        val intent = slot<Intent>()
        val code = slot<Int>()
        verify(exactly = 1) { env.activity.startActivityForResult(capture(intent), capture(code)) }
        assertEquals("UT-MOD-018 action", Intent.ACTION_OPEN_DOCUMENT_TREE, intent.captured.action)
        for (f in listOf(
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
        )) {
            assertEquals("UT-MOD-018 flag $f", f, intent.captured.flags and f)
        }
        assertEquals("UT-MOD-018 request code", 0x5a5a, code.captured)
        verify(exactly = 0) { p.resolve(any()) }
        verify(exactly = 0) { p.reject(any<String>(), any<String>()) }
        verify(exactly = 0) { p.reject(any<String>(), any<String>(), any<Throwable>()) }
    }

    @Test
    fun `UT-MOD-019 画面を開けなければ E_PICK_FAILED で reject し保留を解く`() {
        val env = Env()
        val boom = ActivityNotFoundException("no picker")
        every { env.activity.startActivityForResult(any<Intent>(), any<Int>()) } throws boom
        val p = env.promise()
        env.module.pickTargetFolder(p)

        verify(exactly = 1) { p.reject("E_PICK_FAILED", "no picker", boom) }
        val errors = env.lines(AppLogger.Level.ERROR)
        assertEquals("UT-MOD-019 error log count", 1, errors.size)

        env.result()
        verify(exactly = 1) { p.reject(any<String>(), any<String>(), any<Throwable>()) }
        verify(exactly = 0) { p.resolve(any()) }
        coVerify(exactly = 0) { env.settings.saveTargetFolder(any(), any()) }
    }

    @Test
    fun `UT-MOD-020 選択を取り消したら null を resolve する`() {
        val cases =
            listOf(
                Triple("RESULT_CANCELED", Activity.RESULT_CANCELED, null as Intent?),
                Triple("RESULT_OK data null", Activity.RESULT_OK, null as Intent?),
                Triple("RESULT_OK no uri", Activity.RESULT_OK, Intent() as Intent?),
            )
        for ((name, resultCode, data) in cases) {
            val env = Env()
            val p = env.promise()
            env.module.pickTargetFolder(p)
            env.result(resultCode = resultCode, data = data)

            verify(exactly = 1) { p.resolve(null) }
            verify(exactly = 0) { env.resolver.takePersistableUriPermission(any(), any()) }
            coVerify(exactly = 0) { env.settings.saveTargetFolder(any(), any()) }
            coVerify(exactly = 0) { env.scheduler.isActive() }
            assertTrue("UT-MOD-020 $name", true)
        }
    }

    @Test
    fun `UT-MOD-021 フォルダを選ぶと権限を永続化して保存し uri と name を resolve する`() {
        val env = Env()
        val p = env.promise()
        env.module.pickTargetFolder(p)
        env.result()

        val r = expectResolved(p)
        assertEquals("UT-MOD-021 uri", newUri.toString(), r["uri"])
        assertEquals("UT-MOD-021 name", "A", r["name"])
        verify(exactly = 1) { env.resolver.takePersistableUriPermission(newUri, rwFlags) }
        coVerify(exactly = 1) { env.settings.saveTargetFolder(newUri.toString(), "A") }
        val info = env.lines(AppLogger.Level.INFO).filter { it.message.contains("target folder set: A") }
        assertEquals("UT-MOD-021 info log", 1, info.size)
    }

    @Test
    fun `UT-MOD-022 以前のフォルダの権限を解放するのは別のフォルダで権限が残っているときだけ`() {
        for (name in listOf("A different with permission", "B same folder", "C different no permission")) {
            val env = Env()
            when (name[0]) {
                'A' -> {
                    env.withSettings(Settings(targetFolderUri = oldUri.toString()))
                    env.grant(oldUri)
                }

                'B' -> {
                    env.withSettings(Settings(targetFolderUri = newUri.toString()))
                    env.grant(newUri)
                }

                else -> {
                    env.withSettings(Settings(targetFolderUri = oldUri.toString()))
                }
            }
            val p = env.promise()
            env.module.pickTargetFolder(p)
            env.result()

            expectResolved(p)
            verify(exactly = 1) { env.resolver.takePersistableUriPermission(newUri, rwFlags) }
            coVerify(exactly = 1) { env.settings.saveTargetFolder(newUri.toString(), any()) }
            if (name[0] == 'A') {
                verify(exactly = 1) { env.resolver.releasePersistableUriPermission(oldUri, rwFlags) }
            } else {
                verify(exactly = 0) { env.resolver.releasePersistableUriPermission(any(), any()) }
            }
        }
    }

    @Test
    fun `UT-MOD-023 フォルダ名は DocumentFile の名前 なければ URI の末尾 なければ URI 全体`() {
        val bare = Uri.parse("content://x")
        val cases =
            listOf(
                Triple("A document name", newUri, "A"),
                Triple("B last segment", newUri, newUri.lastPathSegment!!),
                Triple("C whole uri", bare, bare.toString()),
            )
        for ((name, uri, expected) in cases) {
            val env = Env()
            env.noDocument = name[0] != 'A'
            val p = env.promise()
            env.module.pickTargetFolder(p)
            env.result(data = Intent().setData(uri))

            val r = expectResolved(p)
            assertEquals("UT-MOD-023 $name resolve name", expected, r["name"])
            coVerify(exactly = 1) { env.settings.saveTargetFolder(uri.toString(), expected) }
        }
    }

    @Test
    fun `UT-MOD-024 一括処理の実行中にフォルダを選ばれたら E_BATCH_RUNNING で reject し権限に触れない`() {
        val env = Env()
        env.withSettings(Settings(targetFolderUri = oldUri.toString()))
        env.grant(oldUri)
        coEvery { env.scheduler.isActive() } returns true
        val p = env.promise()
        env.module.pickTargetFolder(p)
        env.result()

        expectRejected("UT-MOD-024", p, "E_BATCH_RUNNING")
        verify(exactly = 0) { env.resolver.takePersistableUriPermission(any(), any()) }
        verify(exactly = 0) { env.resolver.releasePersistableUriPermission(any(), any()) }
        coVerify(exactly = 0) { env.settings.saveTargetFolder(any(), any()) }
    }

    @Test
    fun `UT-MOD-025 権限を永続化できなければ E_PICK_FAILED で reject し保存しない`() {
        val env = Env()
        env.withSettings(Settings(targetFolderUri = oldUri.toString()))
        env.grant(oldUri)
        every { env.resolver.takePersistableUriPermission(any(), any()) } throws SecurityException("denied")
        val p = env.promise()
        env.module.pickTargetFolder(p)
        env.result()

        val (msg, ex) = expectRejected("UT-MOD-025", p, "E_PICK_FAILED")
        assertEquals("UT-MOD-025 message", "cannot keep access to the folder", msg)
        assertTrue("UT-MOD-025 throwable is AppException", ex is AppException)
        assertTrue("UT-MOD-025 cause", ex.cause is SecurityException)
        coVerify(exactly = 0) { env.settings.saveTargetFolder(any(), any()) }
        verify(exactly = 0) { env.resolver.releasePersistableUriPermission(any(), any()) }
    }

    @Test
    fun `UT-MOD-026 以前のフォルダの権限の解放に失敗しても選択自体は成功させる`() {
        val env = Env()
        env.withSettings(Settings(targetFolderUri = oldUri.toString()))
        env.grant(oldUri)
        every { env.resolver.releasePersistableUriPermission(any(), any()) } throws SecurityException("gone")
        val p = env.promise()
        env.module.pickTargetFolder(p)
        env.result()

        expectResolved(p)
        val warns = env.lines(AppLogger.Level.WARN)
        assertEquals("UT-MOD-026 warn count", 1, warns.size)
        assertTrue("UT-MOD-026 warn text", warns[0].message.contains("could not release the previous folder: gone"))
        coVerify(exactly = 1) { env.settings.saveTargetFolder(newUri.toString(), "A") }
        verify(exactly = 0) { p.reject(any<String>(), any<String>(), any<Throwable>()) }
    }

    @Test
    fun `UT-MOD-027 別のリクエストコード または保留がないときの結果は無視する`() {
        // A: another request code while pending
        run {
            val env = Env()
            val p = env.promise()
            env.module.pickTargetFolder(p)
            env.result(code = 0x1234)
            verify(exactly = 0) { p.resolve(any()) }
            verify(exactly = 0) { p.reject(any<String>(), any<String>(), any<Throwable>()) }
            env.result()
            expectResolved(p)
        }
        // B: a result without a pending pick
        run {
            val env = Env()
            env.result()
            coVerify(exactly = 0) { env.settings.saveTargetFolder(any(), any()) }
            verify(exactly = 0) { env.resolver.takePersistableUriPermission(any(), any()) }
        }
        // C: the same result twice
        run {
            val env = Env()
            val p = env.promise()
            env.module.pickTargetFolder(p)
            env.result()
            expectResolved(p)
            env.result()
            verify(exactly = 1) { p.resolve(any()) }
            coVerify(exactly = 1) { env.settings.saveTargetFolder(any(), any()) }
        }
    }

    @Test
    fun `UT-MOD-028 選択中にもう一度 pickTargetFolder を呼ぶと前の Promise を reject する`() {
        val env = Env()
        val p1 = env.promise()
        val p2 = env.promise()
        env.module.pickTargetFolder(p1)
        env.module.pickTargetFolder(p2)
        env.result()

        verify(exactly = 1) { p1.reject("E_PICK_FAILED", "another folder pick started") }
        val r = expectResolved(p2)
        assertEquals("UT-MOD-028 p2 uri", newUri.toString(), r["uri"])
        verify(exactly = 0) { p1.resolve(any()) }
    }

    @Test
    fun `UT-MOD-029 invalidate でリスナーと保留中の選択を片付ける`() {
        val env = Env()
        val p = env.promise()
        env.module.pickTargetFolder(p)
        val registered = env.listenerSlot.captured
        env.module.invalidate()
        verify(exactly = 1) { env.ctx.removeActivityEventListener(registered) }

        env.result()
        verify(exactly = 0) { p.resolve(any()) }
        verify(exactly = 0) { p.reject(any<String>(), any<String>(), any<Throwable>()) }
        coVerify(exactly = 0) { env.settings.saveTargetFolder(any(), any()) }
    }

    @Test
    fun `UT-MOD-030 testConnection は保存済みの設定でキャッシュを使わずに取得して ok true を resolve する`() {
        val env = Env()
        val creds = mockk<Credentials>(relaxed = true)
        every { creds.accessKeyId } returns "AKIDSECRET"
        every { creds.secretAccessKey } returns "SECRETKEYVALUE"
        coEvery { env.credentials.fresh() } returns creds
        val p = env.promise()
        env.module.testConnection(p)

        val r = expectResolved(p)
        assertEquals("UT-MOD-030 keys", setOf("ok", "errorCode"), r.keys)
        assertEquals("UT-MOD-030 ok", true, r["ok"])
        assertNull("UT-MOD-030 errorCode", r["errorCode"])
        coVerify(exactly = 1) { env.credentials.fresh() }
        coVerify(exactly = 0) { env.credentials.current() }
        assertTrue(
            "UT-MOD-030 no secrets in logs",
            env.logs.none { it.message.contains("AKIDSECRET") || it.message.contains("SECRETKEYVALUE") },
        )
        assertTrue("UT-MOD-030 no secrets in result", r.values.none { it.toString().contains("SECRET") })
    }

    @Test
    fun `UT-MOD-031 認証情報を取得できなければ reject ではなく ok false と errorCode を resolve する`() {
        for (transient in listOf(false, true)) {
            val env = Env()
            coEvery { env.credentials.fresh() } throws CredentialsException(transient, "refused")
            val p = env.promise()
            env.module.testConnection(p)

            val r = expectResolved(p)
            assertEquals("UT-MOD-031 transient=$transient ok", false, r["ok"])
            assertEquals("UT-MOD-031 transient=$transient code", "CREDENTIALS_ERROR", r["errorCode"])
            val warns = env.lines(AppLogger.Level.WARN)
            assertEquals("UT-MOD-031 transient=$transient warn count", 1, warns.size)
            assertTrue("UT-MOD-031 warn text", warns[0].message.contains("connection test failed: refused"))
            assertTrue("UT-MOD-031 warn code", warns[0].message.contains("code=CREDENTIALS_ERROR"))
            verify(exactly = 0) { p.reject(any<String>(), any<String>(), any<Throwable>()) }
        }
    }

    @Test
    fun `UT-MOD-032 testConnection の想定外の例外は E_UNEXPECTED で reject する`() {
        val env = Env()
        val boom = IllegalStateException("bug")
        coEvery { env.credentials.fresh() } throws boom
        val p = env.promise()
        env.module.testConnection(p)

        val (msg, ex) = expectRejected("UT-MOD-032", p, "E_UNEXPECTED")
        assertEquals("UT-MOD-032 message", "bug", msg)
        assertSame("UT-MOD-032 throwable", boom, ex)
        assertEquals("UT-MOD-032 error log count", 1, env.lines(AppLogger.Level.ERROR).size)
    }

    @Test
    fun `UT-MOD-033 startBatch は enqueue の実行 ID を resolve する`() {
        val env = Env()
        val p1 = env.promise()
        val p2 = env.promise()
        env.module.startBatch(p1)
        env.module.startBatch(p2)

        verify(exactly = 1, timeout = 5000) { p1.resolve("run-1") }
        verify(exactly = 1, timeout = 5000) { p2.resolve("run-1") }
        verify(exactly = 0) { p1.reject(any<String>(), any<String>(), any<Throwable>()) }
        verify(exactly = 0) { p2.reject(any<String>(), any<String>(), any<Throwable>()) }
    }

    @Test
    fun `UT-MOD-034 startBatch の失敗は E_UNEXPECTED で reject する`() {
        val env = Env()
        val boom = IllegalStateException("no work manager")
        coEvery { env.scheduler.enqueue() } throws boom
        val p = env.promise()
        env.module.startBatch(p)

        val (msg, ex) = expectRejected("UT-MOD-034", p, "E_UNEXPECTED")
        assertEquals("UT-MOD-034 message", "no work manager", msg)
        assertSame("UT-MOD-034 throwable", boom, ex)
    }

    @Test
    fun `UT-MOD-035 cancelBatch は取り消しを依頼して null を resolve する`() {
        val env = Env()
        coEvery { env.scheduler.cancel() } returns Unit
        val p = env.promise()
        env.module.cancelBatch(p)

        verify(exactly = 1, timeout = 5000) { p.resolve(null) }
        coVerify(exactly = 1) { env.scheduler.cancel() }
    }

    @Test
    fun `UT-MOD-036 cancelBatch の失敗は E_UNEXPECTED で reject する`() {
        val env = Env()
        val boom = RuntimeException("x")
        coEvery { env.scheduler.cancel() } throws boom
        val p = env.promise()
        env.module.cancelBatch(p)

        val (msg, ex) = expectRejected("UT-MOD-036", p, "E_UNEXPECTED")
        assertEquals("UT-MOD-036 message", "x", msg)
        assertSame("UT-MOD-036 throwable", boom, ex)
    }

    @Test
    fun `UT-MOD-037 getBatchStatus は実行記録がなければ null を resolve する`() {
        val env = Env()
        coEvery { env.dao.latest() } returns null
        val p = env.promise()
        env.module.getBatchStatus(p)

        verify(exactly = 1, timeout = 5000) { p.resolve(null) }
    }

    @Test
    fun `UT-MOD-038 getBatchStatus は最新の実行を JS の BatchStatus の形で resolve する`() {
        val env = Env()
        coEvery { env.dao.latest() } returns row()
        val p = env.promise()
        env.module.getBatchStatus(p)

        val r = expectResolved(p)
        assertEquals("UT-MOD-038 runId", "run-1", r["runId"])
        assertEquals("UT-MOD-038 state", "RUNNING", r["state"])
        assertEquals("UT-MOD-038 total", 10, (r["total"] as Number).toInt())
        assertEquals("UT-MOD-038 processed", 7, (r["processed"] as Number).toInt())
        assertEquals("UT-MOD-038 uploaded", 5, (r["uploaded"] as Number).toInt())
        assertEquals("UT-MOD-038 failed", 2, (r["failed"] as Number).toInt())
        assertEquals("UT-MOD-038 unknown", 1, (r["unknown"] as Number).toInt())
        assertEquals("UT-MOD-038 startedAt", "2026-12-05T10:15:30.123+09:00", r["startedAt"])
        assertNull("UT-MOD-038 finishedAt", r["finishedAt"])
        assertNull("UT-MOD-038 errorCode", r["errorCode"])
    }

    @Test
    fun `UT-MOD-039 getBatchStatus の DB エラーは E_UNEXPECTED で reject する`() {
        val env = Env()
        val boom = IllegalStateException("db closed")
        coEvery { env.dao.latest() } throws boom
        val p = env.promise()
        env.module.getBatchStatus(p)

        val (msg, ex) = expectRejected("UT-MOD-039", p, "E_UNEXPECTED")
        assertEquals("UT-MOD-039 message", "db closed", msg)
        assertSame("UT-MOD-039 throwable", boom, ex)
    }

    @Test
    fun `UT-MOD-040 initialize 後 最新の実行記録が変わるたびに onBatchProgress を送る`() {
        val env = Env()
        env.module.initialize()
        env.awaitSubscribed()
        val rows =
            listOf(
                row(RunState.QUEUED, total = 0, uploaded = 0, failed = 0, unknown = 0),
                row(RunState.RUNNING, total = 10, uploaded = 0, failed = 0, unknown = 0),
                row(RunState.RUNNING, total = 10, uploaded = 1, failed = 0, unknown = 0),
                row(RunState.SUCCEEDED, total = 10, uploaded = 10, failed = 0, unknown = 0, finishedAt = t0 + 60_000),
            )
        for ((i, r) in rows.withIndex()) {
            env.emit(r)
            waitUntil("event #$i") { env.events.size >= i + 1 }
        }

        assertEquals("UT-MOD-040 event count", 4, env.events.size)
        assertTrue("UT-MOD-040 event names", env.events.all { it.first == "onBatchProgress" })
        val s = env.stores()
        assertEquals("UT-MOD-040 states", listOf("QUEUED", "RUNNING", "RUNNING", "SUCCEEDED"), s.map { it["state"] })
        assertEquals("UT-MOD-040 processed", listOf(0, 0, 1, 10), s.map { (it["processed"] as Number).toInt() })
        assertEquals("UT-MOD-040 finishedAt", "2026-12-05T10:16:30.123+09:00", s[3]["finishedAt"])
        assertEquals("UT-MOD-040 constant", "onBatchProgress", SnapSortModule.EVENT_BATCH_PROGRESS)
    }

    @Test
    fun `UT-MOD-041 実行記録がない null のときはイベントを送らない`() {
        val env = Env()
        env.module.initialize()
        env.awaitSubscribed()
        env.emit(null)
        env.emit(row())
        waitUntil("running event") { env.events.isNotEmpty() }
        Thread.sleep(300) // waiting is used only to confirm that nothing more is sent
        assertEquals("UT-MOD-041 event count", 1, env.events.size)
        assertEquals("UT-MOD-041 state", "RUNNING", env.stores()[0]["state"])
    }

    @Test
    fun `UT-MOD-042 同じ内容の再通知は省く`() {
        val env = Env()
        env.module.initialize()
        env.awaitSubscribed()
        env.emit(row())
        waitUntil("first event") { env.events.size >= 1 }
        env.emit(row())
        env.emit(row())
        env.emit(row(uploaded = 6))
        waitUntil("second event") { env.events.size >= 2 }
        Thread.sleep(300) // negative confirmation only
        assertEquals("UT-MOD-042 event count", 2, env.events.size)
        assertEquals("UT-MOD-042 uploaded", listOf(5, 6), env.stores().map { (it["uploaded"] as Number).toInt() })
    }

    @Test
    fun `UT-MOD-043 JS が遅くても最新の状態 特に終了状態は必ず届く`() {
        val env = Env()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger(0)
        env.onEmit = { name, data ->
            env.events += name to data
            if (calls.incrementAndGet() == 1) {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }
        env.module.initialize()
        env.awaitSubscribed()
        env.emit(row(uploaded = 1))
        assertTrue("UT-MOD-043 first event started", entered.await(5, TimeUnit.SECONDS))
        env.emit(row(uploaded = 2))
        env.emit(row(uploaded = 3))
        env.emit(row(RunState.CANCELLED, uploaded = 3, finishedAt = t0 + 1000))
        release.countDown()

        waitUntil("final event") { env.stores().lastOrNull()?.get("state") == "CANCELLED" }
        val s = env.stores()
        assertEquals("UT-MOD-043 first uploaded", 1, (s[0]["uploaded"] as Number).toInt())
        assertEquals("UT-MOD-043 last state", "CANCELLED", s.last()["state"])
        assertEquals("UT-MOD-043 last uploaded", 3, (s.last()["uploaded"] as Number).toInt())
        assertNotNull("UT-MOD-043 last finishedAt", s.last()["finishedAt"])
        assertTrue("UT-MOD-043 at most 4 events", s.size <= 4)
        val uploaded = s.map { (it["uploaded"] as Number).toInt() }
        assertEquals("UT-MOD-043 order kept", uploaded.sorted(), uploaded)
    }

    @Test
    fun `UT-MOD-044 1 件の送信に失敗しても購読を続ける`() {
        val env = Env()
        val calls = AtomicInteger(0)
        env.onEmit = { name, data ->
            env.events += name to data
            if (calls.incrementAndGet() == 1) throw RuntimeException("js gone")
        }
        env.module.initialize()
        env.awaitSubscribed()
        env.emit(row(uploaded = 1))
        waitUntil("first call") { calls.get() >= 1 }
        env.emit(row(uploaded = 2))
        waitUntil("second call") { calls.get() >= 2 }

        assertEquals("UT-MOD-044 call count", 2, calls.get())
        waitUntil("warn log") { env.lines(AppLogger.Level.WARN).isNotEmpty() }
        val warns = env.lines(AppLogger.Level.WARN)
        assertEquals("UT-MOD-044 warn count", 1, warns.size)
        assertTrue("UT-MOD-044 warn text", warns[0].message.contains("could not send a progress event: js gone"))
        assertTrue("UT-MOD-044 warn code", warns[0].message.contains("code=E_UNEXPECTED"))
    }

    @Test
    fun `UT-MOD-045 上流のフローが失敗しても落ちずにログを残す`() {
        val env = Env()
        val boom = IllegalStateException("db closed")
        every { env.dao.observeLatest() } returns flow { throw boom }
        env.module.initialize()

        waitUntil("error log") { env.lines(AppLogger.Level.ERROR).isNotEmpty() }
        val errors = env.lines(AppLogger.Level.ERROR)
        assertEquals("UT-MOD-045 error count", 1, errors.size)
        assertTrue("UT-MOD-045 text", errors[0].message.contains("progress events stopped"))
        assertTrue("UT-MOD-045 code", errors[0].message.contains("code=E_UNEXPECTED"))
        // Coroutines may hand back a recovered copy of the exception, so compare type and message.
        val logged = errors[0].error
        assertTrue("UT-MOD-045 throwable type", logged is IllegalStateException)
        assertEquals("UT-MOD-045 throwable message", boom.message, logged?.message)
        assertEquals("UT-MOD-045 no events", 0, env.events.size)
    }

    @Test
    fun `UT-MOD-046 invalidate 後は進捗イベントを送らない`() {
        val env = Env()
        env.module.initialize()
        env.awaitSubscribed()
        env.emit(row(uploaded = 1))
        waitUntil("first event") { env.events.size >= 1 }
        env.module.invalidate()
        env.emit(row(uploaded = 2))

        Thread.sleep(1000) // waiting is used only to confirm that nothing is sent
        assertEquals("UT-MOD-046 event count", 1, env.events.size)
    }

    @Test
    fun `UT-MOD-047 addListener と removeListeners は何もしない`() {
        val env = Env()
        env.module.addListener("onBatchProgress")
        env.module.removeListeners(1.0)
        env.module.initialize()
        env.awaitSubscribed()
        env.emit(row(RunState.QUEUED, total = 0, uploaded = 0, failed = 0, unknown = 0))
        waitUntil("event after removeListeners") { env.events.size >= 1 }

        assertEquals("UT-MOD-047 name", "onBatchProgress", env.events[0].first)
        assertEquals("UT-MOD-047 state", "QUEUED", env.stores()[0]["state"])
    }

    @Test
    fun `UT-MOD-048 ある呼び出しの失敗が他の呼び出しに影響しない`() {
        val env = Env()
        coEvery { env.dao.latest() } throws IllegalStateException("db closed")
        env.module.initialize()
        env.awaitSubscribed()
        val p1 = env.promise()
        val p2 = env.promise()
        env.module.getBatchStatus(p1)
        env.module.startBatch(p2)
        env.emit(row())

        expectRejected("UT-MOD-048 p1", p1, "E_UNEXPECTED")
        verify(exactly = 1, timeout = 5000) { p2.resolve("run-1") }
        waitUntil("progress event") { env.events.size >= 1 }
        assertEquals("UT-MOD-048 event name", "onBatchProgress", env.events[0].first)
    }

    // ------------------------------------------------------------------------------------------
    // 2026-12-20 (O-05): getModelLabels / getAutoCaptureSettings / saveAutoCaptureSettings (UT-MOD-049..060)
    // Model labels come from the mocked assets (person, bicycle, car, dog, cat); settings are a MockK repository.
    // ------------------------------------------------------------------------------------------

    private val modelLabelList = listOf("person", "bicycle", "car", "dog", "cat")

    private fun assetsOf(
        files: Map<String, ByteArray>,
        openError: Throwable? = null,
    ): AssetManager {
        val am = mockk<AssetManager>()
        every { am.open(any<String>()) } answers {
            val name = firstArg<String>()
            if (openError != null) throw openError
            ByteArrayInputStream(files[name] ?: throw FileNotFoundException(name))
        }
        return am
    }

    private fun autoFiles(labels: List<String> = modelLabelList): Map<String, ByteArray> =
        mapOf(
            "models/model.json" to modelJson.toByteArray(),
            "models/labels.txt" to labels.joinToString("\n", postfix = "\n").toByteArray(),
        )

    /** An [Env] whose assets hold the 5-label model (or [files] / [openError]). */
    private fun autoEnv(
        files: Map<String, ByteArray> = autoFiles(),
        openError: Throwable? = null,
    ): Env {
        every { Arguments.fromList(any()) } answers { JavaOnlyArray.from(firstArg<List<*>>()) }
        return Env().also { every { it.ctx.assets } returns assetsOf(files, openError) }
    }

    private fun labelsInput(
        enabled: Boolean?,
        labels: List<Any?>?,
    ): ReadableMap =
        JavaOnlyMap().apply {
            if (enabled != null) putBoolean("enabled", enabled)
            if (labels != null) putArray("labels", JavaOnlyArray.from(labels))
        }

    private fun settledAuto(promise: Promise): Pair<Any?, List<Any?>> {
        val store = expectResolved(promise)
        return store["enabled"] to (store["labels"] as JavaOnlyArray).toArrayList()
    }

    @Test
    fun `UT-MOD-049 getModelLabels はモデルのラベルをクラス ID の順に resolve する`() {
        val env = autoEnv()
        val p = env.promise()

        env.module.getModelLabels(p)

        val arg = slot<Any>()
        verify(exactly = 1, timeout = 5000) { p.resolve(capture(arg)) }
        assertEquals("UT-MOD-049", modelLabelList, (arg.captured as JavaOnlyArray).toArrayList())
        verify(exactly = 0) { p.reject(any<String>(), any<String>(), any<Throwable>()) }
    }

    @Test
    fun `UT-MOD-050 getModelLabels はモデルが不正なら MODEL_INVALID で reject する`() {
        val a = autoEnv(files = mapOf("models/model.json" to modelJson.toByteArray(), "models/labels.txt" to ByteArray(0)))
        val pa = a.promise()
        a.module.getModelLabels(pa)
        val (_, ex) = expectRejected("UT-MOD-050 A", pa, "MODEL_INVALID")
        assertTrue("UT-MOD-050 A throwable", ex is AppException)

        val b = autoEnv(openError = IllegalStateException("boom"))
        val pb = b.promise()
        b.module.getModelLabels(pb)
        expectRejected("UT-MOD-050 B", pb, "E_UNEXPECTED")
    }

    @Test
    fun `UT-MOD-051 getAutoCaptureSettings は保存済みの設定を、ラベルをモデルの順にして resolve する`() {
        val env = autoEnv()
        coEvery { env.settings.currentAutoCapture() } returns AutoCaptureSettings(true, linkedSetOf("cat", "dog"))
        val p = env.promise()

        env.module.getAutoCaptureSettings(p)

        val (enabled, labels) = settledAuto(p)
        assertEquals("UT-MOD-051 enabled", true, enabled)
        assertEquals("UT-MOD-051 labels", listOf("dog", "cat"), labels)
    }

    @Test
    fun `UT-MOD-052 getAutoCaptureSettings はモデルにないラベルを除く（保存し直しはしない）`() {
        val a = autoEnv()
        coEvery { a.settings.currentAutoCapture() } returns AutoCaptureSettings(true, setOf("giraffe", "dog"))
        val pa = a.promise()
        a.module.getAutoCaptureSettings(pa)
        val (enabledA, labelsA) = settledAuto(pa)
        assertEquals("UT-MOD-052 A enabled", true, enabledA)
        assertEquals("UT-MOD-052 A labels", listOf("dog"), labelsA)
        coVerify(exactly = 0) { a.settings.saveAutoCapture(any()) }

        val b = autoEnv()
        coEvery { b.settings.currentAutoCapture() } returns AutoCaptureSettings(true, setOf("giraffe"))
        val pb = b.promise()
        b.module.getAutoCaptureSettings(pb)
        val (enabledB, labelsB) = settledAuto(pb)
        assertEquals("UT-MOD-052 B enabled", true, enabledB)
        assertEquals("UT-MOD-052 B labels", emptyList<Any?>(), labelsB)
        coVerify(exactly = 0) { b.settings.saveAutoCapture(any()) }
    }

    @Test
    fun `UT-MOD-053 何も保存していないときは enabled false と空の labels を resolve する`() {
        val env = autoEnv()
        coEvery { env.settings.currentAutoCapture() } returns AutoCaptureSettings()
        val p = env.promise()

        env.module.getAutoCaptureSettings(p)

        val (enabled, labels) = settledAuto(p)
        assertEquals("UT-MOD-053 enabled", false, enabled)
        assertEquals("UT-MOD-053 labels", emptyList<Any?>(), labels)
    }

    @Test
    fun `UT-MOD-054 getAutoCaptureSettings の失敗は reject する`() {
        val a = autoEnv()
        coEvery { a.settings.currentAutoCapture() } throws IOException("read failed")
        val pa = a.promise()
        a.module.getAutoCaptureSettings(pa)
        expectRejected("UT-MOD-054 A", pa, "E_UNEXPECTED")

        val b = autoEnv(files = emptyMap())
        coEvery { b.settings.currentAutoCapture() } returns AutoCaptureSettings(true, setOf("dog"))
        val pb = b.promise()
        b.module.getAutoCaptureSettings(pb)
        expectRejected("UT-MOD-054 B", pb, "MODEL_INVALID")
    }

    @Test
    fun `UT-MOD-055 saveAutoCaptureSettings は保存して、保存した値を resolve する`() {
        val env = autoEnv()
        val p = env.promise()

        env.module.saveAutoCaptureSettings(labelsInput(true, listOf("dog", "cat")), p)

        val (enabled, labels) = settledAuto(p)
        assertEquals("UT-MOD-055 enabled", true, enabled)
        assertEquals("UT-MOD-055 labels", listOf("dog", "cat"), labels)
        coVerify(exactly = 1) { env.settings.saveAutoCapture(AutoCaptureSettings(true, setOf("dog", "cat"))) }
    }

    @Test
    fun `UT-MOD-056 saveAutoCaptureSettings はモデルにないラベルを捨て、モデルの順にして保存・返却する`() {
        data class Case(
            val name: String,
            val enabled: Boolean,
            val labels: List<String>,
            val expected: List<String>,
        )
        val cases =
            listOf(
                Case("A", true, listOf("cat", "giraffe", "dog", "dog"), listOf("dog", "cat")),
                Case("B", true, listOf("Cat", "DOG"), emptyList()),
                Case("C", true, listOf("giraffe", "zebra"), emptyList()),
                Case("D", false, emptyList(), emptyList()),
            )
        for (c in cases) {
            val env = autoEnv()
            val p = env.promise()

            env.module.saveAutoCaptureSettings(labelsInput(c.enabled, c.labels), p)

            val (enabled, labels) = settledAuto(p)
            assertEquals("UT-MOD-056 ${c.name} enabled", c.enabled, enabled)
            assertEquals("UT-MOD-056 ${c.name} labels", c.expected, labels)
            coVerify(exactly = 1) { env.settings.saveAutoCapture(AutoCaptureSettings(c.enabled, c.expected.toSet())) }
        }
    }

    @Test
    fun `UT-MOD-057 saveAutoCaptureSettings は入力の欠け・null を オフ・ラベルなし として扱う`() {
        val inputs =
            mapOf(
                "A" to JavaOnlyMap(),
                "B" to JavaOnlyMap().apply {
                    putNull("enabled")
                    putNull("labels")
                },
            )
        for ((name, input) in inputs) {
            val env = autoEnv()
            val p = env.promise()
            env.module.saveAutoCaptureSettings(input, p)
            val (enabled, labels) = settledAuto(p)
            assertEquals("UT-MOD-057 $name enabled", false, enabled)
            assertEquals("UT-MOD-057 $name labels", emptyList<Any?>(), labels)
            coVerify(exactly = 1) { env.settings.saveAutoCapture(AutoCaptureSettings(false, emptySet())) }
        }

        val env = autoEnv()
        val p = env.promise()
        env.module.saveAutoCaptureSettings(labelsInput(true, listOf("dog", 1, null)), p)
        assertEquals("UT-MOD-057 C labels", listOf("dog"), settledAuto(p).second)
    }

    @Test
    fun `UT-MOD-058 saveAutoCaptureSettings の保存失敗は E_UNEXPECTED で reject し、成功を返さない`() {
        val a = autoEnv()
        coEvery { a.settings.saveAutoCapture(any()) } throws IOException("disk full")
        val pa = a.promise()
        a.module.saveAutoCaptureSettings(labelsInput(true, listOf("dog")), pa)
        expectRejected("UT-MOD-058 A", pa, "E_UNEXPECTED")
        verify(exactly = 0) { pa.resolve(any()) }

        val b = autoEnv(files = emptyMap())
        val pb = b.promise()
        b.module.saveAutoCaptureSettings(labelsInput(true, listOf("dog")), pb)
        expectRejected("UT-MOD-058 B", pb, "MODEL_INVALID")
        coVerify(exactly = 0) { b.settings.saveAutoCapture(any()) }
    }

    @Test
    fun `UT-MOD-059 一括処理の実行中でも自動撮影の設定は保存できる`() {
        val env = autoEnv()
        coEvery { env.scheduler.isActive() } returns true
        coEvery { env.dao.latest() } returns row(RunState.RUNNING)
        coEvery { env.settings.currentAutoCapture() } returns AutoCaptureSettings(true, setOf("dog"))
        val save = env.promise()
        val get = env.promise()

        env.module.saveAutoCaptureSettings(labelsInput(true, listOf("dog")), save)
        env.module.getAutoCaptureSettings(get)

        verify(exactly = 1, timeout = 5000) { save.resolve(any()) }
        verify(exactly = 1, timeout = 5000) { get.resolve(any()) }
        verify(exactly = 0) { save.reject(any<String>(), any<String>(), any<Throwable>()) }
        verify(exactly = 0) { get.reject(any<String>(), any<String>(), any<Throwable>()) }
        coVerify(exactly = 0) { env.scheduler.isActive() }
        coVerify(exactly = 0) { env.dao.latest() }
    }

    @Test
    fun `UT-MOD-060 続けて呼んでも、それぞれ独立して 1 回ずつ決着する`() {
        val env = autoEnv()
        val p1 = env.promise()
        val p2 = env.promise()

        env.module.saveAutoCaptureSettings(labelsInput(true, listOf("dog")), p1)
        env.module.saveAutoCaptureSettings(labelsInput(false, listOf("cat", "person")), p2)

        val (enabled1, labels1) = settledAuto(p1)
        val (enabled2, labels2) = settledAuto(p2)
        assertEquals("UT-MOD-060 p1", true to listOf("dog"), enabled1 to labels1)
        assertEquals("UT-MOD-060 p2", false to listOf("person", "cat"), enabled2 to labels2)
        verify(exactly = 0) { p1.reject(any<String>(), any<String>(), any<Throwable>()) }
        verify(exactly = 0) { p2.reject(any<String>(), any<String>(), any<Throwable>()) }
    }

    // ------------------------------------------------------------------------------------------
    // 2026-12-21: UI language (O-06), UT-MOD-061..070
    // ------------------------------------------------------------------------------------------

    /** The phone language of the module's context: its resources have this single locale. */
    private fun Env.phone(tag: String) {
        val base = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val config = android.content.res.Configuration(base.resources.configuration)
        config.setLocale(java.util.Locale.forLanguageTag(tag))
        every { ctx.resources } returns base.createConfigurationContext(config).resources
    }

    /** `renameChannel` of every [BatchNotifications] is a recording stub; the calls are appended to [order]. */
    private fun recordRename(
        order: MutableList<String>,
        failure: Throwable? = null,
    ) {
        mockkConstructor(BatchNotifications::class)
        every { anyConstructed<BatchNotifications>().renameChannel(any()) } answers {
            order += "rename:${firstArg<AppLanguage>()}"
            if (failure != null) throw failure
            Unit
        }
    }

    private fun languageEnv(
        phoneTag: String,
        order: MutableList<String> = CopyOnWriteArrayList(),
        renameFailure: Throwable? = null,
    ): Env {
        val env = Env()
        env.phone(phoneTag)
        coEvery { env.settings.saveLanguage(any()) } coAnswers {
            order += "save:${firstArg<AppLanguage>()}"
            Unit
        }
        recordRename(order, renameFailure)
        return env
    }

    @Test
    fun `UT-MOD-061 getLanguageSettings resolves the saved setting and the device language`() {
        val cases =
            listOf(
                Triple(AppLanguage.JA, "en", "en"),
                Triple(AppLanguage.EN, "ja", "ja"),
                Triple(AppLanguage.AUTO, "ja", "ja"),
            )
        for ((saved, phoneTag, expectedDevice) in cases) {
            val env = languageEnv(phoneTag)
            coEvery { env.settings.currentLanguage() } returns saved
            val p = env.promise()

            env.module.getLanguageSettings(p)

            val values = expectResolved(p)
            assertEquals("UT-MOD-061 $saved language", saved.js, values["language"])
            assertEquals("UT-MOD-061 $saved deviceLanguage", expectedDevice, values["deviceLanguage"])
            assertEquals("UT-MOD-061 $saved keys", setOf("language", "deviceLanguage"), values.keys)
            assertNotEquals("UT-MOD-061 $saved device is not auto", "auto", values["deviceLanguage"])
            verify(exactly = 0) { p.reject(any<String>(), any<String>(), any<Throwable>()) }
        }
    }

    @Test
    fun `UT-MOD-062 getLanguageSettings with nothing saved gives auto`() {
        val env = languageEnv("fr")
        coEvery { env.settings.currentLanguage() } returns AppLanguage.AUTO
        val p = env.promise()

        env.module.getLanguageSettings(p)

        val values = expectResolved(p)
        assertEquals("UT-MOD-062 language", "auto", values["language"])
        assertEquals("UT-MOD-062 deviceLanguage", "en", values["deviceLanguage"])
    }

    @Test
    fun `UT-MOD-063 getLanguageSettings rejects with E_UNEXPECTED when reading fails`() {
        val env = languageEnv("en")
        coEvery { env.settings.currentLanguage() } throws IOException("disk")
        val p = env.promise()

        env.module.getLanguageSettings(p)

        expectRejected("UT-MOD-063", p, "E_UNEXPECTED")
        verify(exactly = 0) { p.resolve(any()) }
    }

    @Test
    fun `UT-MOD-064 saveLanguage saves a valid value and resolves null`() {
        for ((input, expected) in listOf("auto" to AppLanguage.AUTO, "ja" to AppLanguage.JA, "en" to AppLanguage.EN)) {
            val env = languageEnv("en")
            val p = env.promise()

            env.module.saveLanguage(input, p)

            verify(exactly = 1, timeout = 5000) { p.resolve(null) }
            coVerify(exactly = 1) { env.settings.saveLanguage(expected) }
            verify(exactly = 0) { p.reject(any<String>(), any<String>(), any<Throwable>()) }
        }
    }

    @Test
    fun `UT-MOD-065 saveLanguage renames the notification channel to the resolved language`() {
        val cases =
            listOf(
                Triple("ja", "auto", AppLanguage.JA),
                Triple("en", "auto", AppLanguage.EN),
                Triple("en", "ja", AppLanguage.JA),
                Triple("ja", "en", AppLanguage.EN),
            )
        for ((phoneTag, input, expected) in cases) {
            val order = CopyOnWriteArrayList<String>()
            val env = languageEnv(phoneTag, order)
            val p = env.promise()

            env.module.saveLanguage(input, p)

            verify(exactly = 1, timeout = 5000) { p.resolve(null) }
            assertEquals(
                "UT-MOD-065 $phoneTag/$input: save first, then rename",
                listOf("save:${AppLanguage.fromJs(input)}", "rename:$expected"),
                order.toList(),
            )
        }
    }

    @Test
    fun `UT-MOD-066 saveLanguage rejects an invalid value with E_UNEXPECTED and saves nothing`() {
        for (input in listOf("fr", "JA", "ja-JP", "", " ja")) {
            val order = CopyOnWriteArrayList<String>()
            val env = languageEnv("en", order)
            val p = env.promise()

            env.module.saveLanguage(input, p)

            val (message, _) = expectRejected("UT-MOD-066 '$input'", p, "E_UNEXPECTED")
            assertTrue("UT-MOD-066 '$input' message mentions the language: $message", message.contains("unknown language"))
            coVerify(exactly = 0) { env.settings.saveLanguage(any()) }
            assertEquals("UT-MOD-066 '$input' no rename", emptyList<String>(), order.toList())
            verify(exactly = 0) { p.resolve(any()) }
        }
    }

    @Test
    fun `UT-MOD-067 saveLanguage still succeeds when the channel rename fails`() {
        for (failure in listOf<Throwable>(RuntimeException("boom"), SecurityException("boom"))) {
            val env = languageEnv("en", renameFailure = failure)
            val p = env.promise()

            env.module.saveLanguage("en", p)

            verify(exactly = 1, timeout = 5000) { p.resolve(null) }
            coVerify(exactly = 1) { env.settings.saveLanguage(AppLanguage.EN) }
            val warnings =
                env.logs.filter {
                    it.level == AppLogger.Level.WARN && it.message.contains("could not rename the notification channel") && it.message.contains("boom")
                }
            assertEquals("UT-MOD-067 ${failure.javaClass.simpleName} warning", 1, warnings.size)
            verify(exactly = 0) { p.reject(any<String>(), any<String>(), any<Throwable>()) }
        }
    }

    @Test
    fun `UT-MOD-068 saveLanguage rejects with E_UNEXPECTED when saving fails`() {
        val order = CopyOnWriteArrayList<String>()
        val env = languageEnv("en", order)
        coEvery { env.settings.saveLanguage(any()) } throws IOException("disk full")
        val p = env.promise()

        env.module.saveLanguage("ja", p)

        expectRejected("UT-MOD-068", p, "E_UNEXPECTED")
        assertEquals("UT-MOD-068 no rename", emptyList<String>(), order.toList())
        verify(exactly = 0) { p.resolve(any()) }
    }

    @Test
    fun `UT-MOD-069 the language can be saved while a batch is running`() {
        val env = languageEnv("en")
        coEvery { env.scheduler.isActive() } returns true
        coEvery { env.dao.latest() } returns row(RunState.RUNNING)
        val p = env.promise()

        env.module.saveLanguage("ja", p)

        verify(exactly = 1, timeout = 5000) { p.resolve(null) }
        verify(exactly = 0) { p.reject(any<String>(), any<String>(), any<Throwable>()) }
        coVerify(exactly = 0) { env.scheduler.isActive() }
        coVerify(exactly = 0) { env.dao.latest() }
    }

    @Test
    fun `UT-MOD-070 repeated language calls settle independently`() {
        val env = languageEnv("en")
        coEvery { env.settings.currentLanguage() } returns AppLanguage.JA
        val bad = env.promise()
        val good = env.promise()
        val get = env.promise()

        env.module.saveLanguage("fr", bad)
        expectRejected("UT-MOD-070 first", bad, "E_UNEXPECTED")
        env.module.saveLanguage("ja", good)
        verify(exactly = 1, timeout = 5000) { good.resolve(null) }
        env.module.getLanguageSettings(get)
        val values = expectResolved(get)

        assertEquals("UT-MOD-070 third language", "ja", values["language"])
        assertEquals("UT-MOD-070 third device", "en", values["deviceLanguage"])
        verify(exactly = 0) { bad.resolve(any()) }
        verify(exactly = 0) { good.reject(any<String>(), any<String>(), any<Throwable>()) }
        verify(exactly = 0) { get.reject(any<String>(), any<String>(), any<Throwable>()) }
        coVerify(exactly = 1) { env.settings.saveLanguage(AppLanguage.JA) }
    }
}
