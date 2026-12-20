package com.snapsort.integration

import android.content.res.AssetManager
import com.facebook.react.bridge.JavaOnlyArray
import com.facebook.react.bridge.JavaOnlyMap
import com.snapsort.common.AppException
import com.snapsort.common.ErrorCode
import com.snapsort.data.AutoCaptureSettings
import com.snapsort.data.PhotoStatus
import com.snapsort.data.RunState
import com.snapsort.testutil.AutoCaptureRig
import com.snapsort.testutil.AutoLabels
import com.snapsort.testutil.AutoLabels.det
import com.snapsort.testutil.IntegrationEnv
import com.snapsort.testutil.ModuleSide
import com.snapsort.testutil.PromiseProbe
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * docs/tests/integration/auto-capture-flow.md (junit cases IT-AUTO-017..032).
 *
 * IT-AUTO-017..019: the real SnapSortModule over the real SettingsRepository (DataStore on a temporary file);
 * the model's label list comes from a replaced AssetManager (the boundary).
 * IT-AUTO-020..032: a real SnapCameraView -> FrameAnalyzer -> TargetMatcher -> AutoCaptureTrigger ->
 * PhotoCapturer -> SafFolderAccess over an in-memory documents provider, and (030..032) the real
 * FolderScanner and BatchRunner. Fakes: the camera model (scripted detections per frame), CameraX
 * (not bound; the shutter writes a JPEG into the stream), classifier, S3 and clock. See [AutoCaptureRig].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AutoCaptureFlowIntegrationTest {
    private companion object {
        const val NAME = AutoCaptureRig.NAME
        val JPEG = AutoCaptureRig.JPEG
        val BUS = listOf(det("bus", 0.9f))
        val NONE = emptyList<com.snapsort.inference.RawDetection>()
        const val TIMEOUT_S = 10L
    }

    @get:Rule
    val tmp = TemporaryFolder()

    private val closeables = mutableListOf<AutoCloseable>()

    @After
    fun tearDown() {
        closeables.reversed().forEach { runCatching { it.close() } }
        unmockkAll()
    }

    // ---- helpers: module ----

    private fun newEnv() = IntegrationEnv(tmp.newFolder(), useMockScheduler = true).also { closeables += it }

    private fun modelAssets(
        env: IntegrationEnv,
        labels: List<String> = AutoLabels.LIST,
    ): AssetManager {
        val json =
            env.appContext.assets
                .open("models/model.json")
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
        val files = mapOf("models/model.json" to json, "models/labels.txt" to labels.joinToString("\n") + "\n")
        return mockk<AssetManager>().also { am ->
            every { am.open(any<String>()) } answers {
                val content = files[firstArg<String>()] ?: throw FileNotFoundException(firstArg<String>())
                ByteArrayInputStream(content.toByteArray(Charsets.UTF_8))
            }
        }
    }

    private fun side(
        env: IntegrationEnv,
        assets: AssetManager = modelAssets(env),
    ) = ModuleSide(env, assets).also { closeables += it }

    private fun input(
        enabled: Boolean,
        vararg labels: String,
    ) = JavaOnlyMap.of("enabled", enabled, "labels", JavaOnlyArray.of(*labels))

    private fun labelsOf(value: Any?): List<String> = (value as JavaOnlyMap).getArray("labels")!!.toArrayList().map { it as String }

    private fun enabledOf(value: Any?): Boolean = (value as JavaOnlyMap).getBoolean("enabled")

    private fun save(
        side: ModuleSide,
        enabled: Boolean,
        vararg labels: String,
    ): Any? = PromiseProbe().also { side.module.saveAutoCaptureSettings(input(enabled, *labels), it.promise) }.awaitResolved()

    private fun load(side: ModuleSide): Any? = PromiseProbe().also { side.module.getAutoCaptureSettings(it.promise) }.awaitResolved()

    // ---- helpers: camera ----

    private fun rig(
        withTarget: Boolean = true,
        labels: Set<String> = setOf("bus"),
        threshold: Float = 0.5f,
        detectors: com.snapsort.testutil.ScriptedDetectors = com.snapsort.testutil.ScriptedDetectors(),
        start: Boolean = true,
    ) = AutoCaptureRig(tmp.newFolder(), withTarget = withTarget, labels = labels, threshold = threshold, detectors = detectors)
        .also {
            closeables += it
            if (start) it.start()
        }

    private fun autoOk(label: String) = mapOf("ok" to true, "fileName" to NAME, "errorCode" to null, "trigger" to "auto", "label" to label)

    private fun failed(
        code: ErrorCode,
        trigger: String,
        label: String?,
    ) = mapOf("ok" to false, "fileName" to null, "errorCode" to code.code, "trigger" to trigger, "label" to label)

    private fun assertNoRepeats(
        id: String,
        states: List<String>,
    ) = assertTrue("$id no state repeats: $states", states.zipWithNext().none { (a, b) -> a == b })

    // ------------------------------------------------------------------------------------------
    // IT-AUTO-017..019 module <-> SettingsRepository

    @Test
    fun `IT-AUTO-017 設定の保存と再読込`() {
        val env = newEnv()
        env.saveCompleteSettings()
        val otherSettings = runBlocking { env.settings.current() }
        val first = side(env)

        val saved = save(first, true, "dog", "person")

        assertTrue("IT-AUTO-017 returned enabled", enabledOf(saved))
        assertEquals("IT-AUTO-017 returned labels are in the model's order", listOf("person", "dog"), labelsOf(saved))

        env.reopenStore()
        val second = side(env)
        val reloaded = load(second)

        assertTrue("IT-AUTO-017 reloaded enabled", enabledOf(reloaded))
        assertEquals("IT-AUTO-017 reloaded labels", listOf("person", "dog"), labelsOf(reloaded))
        assertEquals("IT-AUTO-017 other settings unchanged", otherSettings, runBlocking { env.settings.current() })
    }

    @Test
    fun `IT-AUTO-018 モデルにないラベルの除外と既定値`() {
        // (a) nothing saved
        val a = side(newEnv())
        val ra = load(a)
        assertFalse("IT-AUTO-018 (a) enabled", enabledOf(ra))
        assertEquals("IT-AUTO-018 (a) labels", emptyList<String>(), labelsOf(ra))

        // (b) stored labels contain one the model does not have
        val envB = newEnv()
        runBlocking { envB.settings.saveAutoCapture(AutoCaptureSettings(true, linkedSetOf("dog", "person", "unicorn"))) }
        val rb = load(side(envB))
        assertTrue("IT-AUTO-018 (b) enabled", enabledOf(rb))
        assertEquals("IT-AUTO-018 (b) labels", listOf("person", "dog"), labelsOf(rb))

        // (c) saving an unknown label drops it
        val envC = newEnv()
        val rc = save(side(envC), true, "unicorn", "cat")
        assertEquals("IT-AUTO-018 (c) returned labels", listOf("cat"), labelsOf(rc))
        val stored = runBlocking { envC.settings.currentAutoCapture() }
        assertEquals("IT-AUTO-018 (c) DataStore labels", setOf("cat"), stored.labels)
        assertTrue("IT-AUTO-018 (c) DataStore enabled", stored.enabled)
    }

    @Test
    fun `IT-AUTO-019 ラベル一覧とモデルの順`() {
        val env = newEnv()
        val side = side(env)

        val modelLabels = (PromiseProbe().also { side.module.getModelLabels(it.promise) }.awaitResolved() as JavaOnlyArray).toArrayList().map { it as String }

        assertEquals("IT-AUTO-019 model order", AutoLabels.LIST, modelLabels)
        assertEquals("IT-AUTO-019 no duplicates", modelLabels.size, modelLabels.toSet().size)
        assertTrue("IT-AUTO-019 no blank", modelLabels.none { it.isBlank() })

        val savedReversed = save(side, true, *modelLabels.reversed().toTypedArray())
        assertEquals("IT-AUTO-019 save returns the model's order", modelLabels, labelsOf(savedReversed))
        assertEquals("IT-AUTO-019 load returns the model's order", modelLabels, labelsOf(load(side)))
    }

    // ------------------------------------------------------------------------------------------
    // IT-AUTO-020..029 view -> analyzer -> trigger -> capturer -> folder

    @Test
    fun `IT-AUTO-020 発火から保存・イベントまでの通し`() {
        val r = rig()

        r.frames(2, BUS)

        // The analyzer reports WAITING when it fires, then the view sends SAVING (UT-SCV-042), then WAITING again.
        val states = r.states()
        assertEquals("IT-AUTO-020 states", listOf("loading", "watching", "waiting", "saving", "waiting"), states)
        assertNoRepeats("IT-AUTO-020", states)
        assertEquals("IT-AUTO-020 one result", listOf(autoOk("bus")), r.results())
        assertTrue("IT-AUTO-020 file name format", Regex("""SNAP_\d{8}_\d{6}\.jpg""").matches(r.results().single()["fileName"] as String))
        val files = r.docs.files("A")
        assertEquals("IT-AUTO-020 exactly one file", 1, files.size)
        assertEquals("IT-AUTO-020 name", NAME, files[0].first)
        assertTrue("IT-AUTO-020 content", JPEG.contentEquals(files[0].second))
        assertEquals("IT-AUTO-020 photo_record", 0, r.env.count("photo_record"))
        assertEquals("IT-AUTO-020 batch_run", 0, r.env.count("batch_run"))
    }

    @Test
    fun `IT-AUTO-021 2 フレーム連続の条件`() {
        // (a) bus, none, bus, none: never two in a row
        val a = rig()
        listOf(BUS, NONE, BUS, NONE, NONE).forEach { a.frame(it) }
        assertEquals("IT-AUTO-021 (a) no result", emptyList<Any>(), a.results())
        assertEquals("IT-AUTO-021 (a) no file", 0, a.docs.totalFiles)
        assertEquals("IT-AUTO-021 (a) stays watching", listOf("loading", "watching"), a.states())

        // (b) two in a row
        val b = rig()
        b.frame(BUS)
        assertEquals("IT-AUTO-021 (b) nothing after the first frame", 0, b.docs.totalFiles)
        b.frame(BUS)
        assertEquals("IT-AUTO-021 (b) one file after the second", listOf(NAME), b.names())
        assertEquals("IT-AUTO-021 (b) one result", 1, b.autoResults().size)
    }

    @Test
    fun `IT-AUTO-022 対象・しきい値の判定`() {
        // (a) a non-target at a high score
        val a = rig()
        a.frames(6, listOf(det("person", 0.95f)))
        assertEquals("IT-AUTO-022 (a) no result", emptyList<Any>(), a.results())
        assertEquals("IT-AUTO-022 (a) no file", 0, a.docs.totalFiles)

        // (b) a target below the threshold
        val b = rig(threshold = 0.5f)
        b.frames(6, listOf(det("bus", 0.3f)))
        assertEquals("IT-AUTO-022 (b) no result", emptyList<Any>(), b.results())
        assertEquals("IT-AUTO-022 (b) no file", 0, b.docs.totalFiles)

        // (c) the same score above a lower threshold
        val c = rig(threshold = 0.2f)
        c.frames(2, listOf(det("bus", 0.3f)))
        assertEquals("IT-AUTO-022 (c) one file", listOf(NAME), c.names())
        assertEquals("IT-AUTO-022 (c) result", listOf(autoOk("bus")), c.results())

        // (d) a higher-scoring non-target in the same frame does not hide the target
        val d = rig()
        d.frames(2, listOf(det("person", 0.95f), det("bus", 0.6f)))
        assertEquals("IT-AUTO-022 (d) result", listOf(autoOk("bus")), d.results())
        assertEquals("IT-AUTO-022 (d) one file", 1, d.docs.totalFiles)
    }

    @Test
    fun `IT-AUTO-023 連写しないことと再武装`() {
        val r = rig()

        r.frames(30, BUS)
        assertEquals("IT-AUTO-023 first appearance: one photo", 1, r.docs.totalFiles)
        assertEquals("IT-AUTO-023 first appearance: one result", 1, r.autoResults().size)
        assertEquals("IT-AUTO-023 waits for the target to go", "waiting", r.states().last())

        // gone for 1.0 s (< 2 s), then back: no new photo
        r.frames(5, NONE)
        r.frames(3, BUS)
        assertEquals("IT-AUTO-023 absence under 2 s: still one photo", 1, r.docs.totalFiles)

        // gone for 2.6 s (>= 2 s and >= 3 frames), then back: the next photo
        r.frames(13, NONE)
        r.frames(2, BUS)
        assertEquals("IT-AUTO-023 two photos in total", 2, r.docs.totalFiles)
        assertEquals("IT-AUTO-023 two results", 2, r.autoResults().size)
        assertTrue("IT-AUTO-023 all results ok", r.autoResults().all { it["ok"] == true && it["label"] == "bus" })
        assertEquals("IT-AUTO-023 two different names", 2, r.names().toSet().size)
    }

    @Test
    fun `IT-AUTO-024 手動撮影の保存中は解析が止まり、終わったあとに自動で1枚撮る`() {
        val r = rig()
        r.holdWrites = true
        r.view.takePhoto()
        r.quiesce()
        assertEquals("IT-AUTO-024 manual write is parked", 1, r.pending.size)
        assertEquals("IT-AUTO-024 the 0-byte file exists", 1, r.docs.totalFiles)

        r.frames(4, BUS)

        assertEquals("IT-AUTO-024 no auto result while the manual one saves", emptyList<Any>(), r.autoResults())
        assertEquals("IT-AUTO-024 no auto file", 1, r.docs.totalFiles)
        assertEquals("IT-AUTO-024 no manual result yet", emptyList<Any>(), r.manualResults())

        r.releaseHeld()

        assertEquals("IT-AUTO-024 manual result once", 1, r.manualResults().size)
        assertEquals("IT-AUTO-024 manual ok", true, r.manualResults().single()["ok"])
        assertEquals("IT-AUTO-024 no auto result yet", emptyList<Any>(), r.autoResults())

        r.frames(3, BUS)

        assertEquals("IT-AUTO-024 one auto result after the manual one", listOf(autoOk("bus").minus("fileName")), r.autoResults().map { it.minus("fileName") })
        assertEquals("IT-AUTO-024 two files", 2, r.docs.totalFiles)
        assertEquals("IT-AUTO-024 results: manual then auto", listOf("manual", "auto"), r.results().map { it["trigger"] })
    }

    @Test
    fun `IT-AUTO-024 発火の通知が処理される前に手動撮影が始まった場合は結果を送らず、保存後に撮り直す`() {
        val r = rig()
        r.holdWrites = true
        r.frame(BUS)
        r.frame(BUS, quiesce = false) // fires: the notification is posted to the main thread but not handled yet

        r.view.takePhoto() // the manual save starts first
        r.quiesce()

        assertEquals("IT-AUTO-024 race: no auto result", emptyList<Any>(), r.autoResults())
        assertEquals("IT-AUTO-024 race: no saving state", listOf("loading", "watching", "waiting"), r.states())
        assertEquals("IT-AUTO-024 race: only the manual write is parked", 1, r.pending.size)

        r.releaseHeld()
        assertEquals("IT-AUTO-024 race: manual result", listOf("manual"), r.results().map { it["trigger"] })

        r.frames(3, BUS)

        assertEquals("IT-AUTO-024 race: results", listOf("manual", "auto"), r.results().map { it["trigger"] })
        assertEquals("IT-AUTO-024 race: auto ok", true, r.autoResults().single()["ok"])
        assertEquals("IT-AUTO-024 race: auto label", "bus", r.autoResults().single()["label"])
        assertEquals("IT-AUTO-024 race: two files", 2, r.docs.totalFiles)
    }

    @Test
    fun `IT-AUTO-025 自動撮影の保存中の手動撮影要求`() {
        val r = rig()
        r.holdWrites = true
        r.frames(2, BUS)
        assertEquals("IT-AUTO-025 auto write is parked", 1, r.pending.size)
        assertEquals("IT-AUTO-025 saving", "saving", r.states().last())
        assertEquals("IT-AUTO-025 the 0-byte file exists", 1, r.docs.totalFiles)

        r.view.takePhoto()
        r.quiesce()

        assertEquals(
            "IT-AUTO-025 the manual request fails once",
            listOf(failed(ErrorCode.E_CAPTURE_FAILED, "manual", null)),
            r.results(),
        )
        assertEquals("IT-AUTO-025 no new file", 1, r.docs.totalFiles)

        r.releaseHeld()

        assertEquals("IT-AUTO-025 results", listOf(failed(ErrorCode.E_CAPTURE_FAILED, "manual", null), autoOk("bus")), r.results())
        val files = r.docs.files("A")
        assertEquals("IT-AUTO-025 one file", 1, files.size)
        assertTrue("IT-AUTO-025 content", JPEG.contentEquals(files[0].second))
        assertEquals("IT-AUTO-025 back to waiting", "waiting", r.states().last())
    }

    private fun saveFailure(
        label: String,
        code: ErrorCode,
        prepare: (AutoCaptureRig) -> Unit = {},
        withTarget: Boolean = true,
    ) {
        val r = rig(withTarget = withTarget)
        prepare(r)

        r.frames(60, BUS)

        assertEquals("IT-AUTO-026 $label result once", listOf(failed(code, "auto", "bus")), r.results())
        assertEquals("IT-AUTO-026 $label no file left", 0, r.docs.totalFiles)
        assertEquals("IT-AUTO-026 $label waits for the target to go", "waiting", r.states().last())
        assertNoRepeats("IT-AUTO-026 $label", r.states())
    }

    @Test
    fun `IT-AUTO-026 権限喪失での保存失敗`() = saveFailure("(a) permission lost", ErrorCode.FOLDER_PERMISSION_LOST, { it.docs.revokeAll() })

    @Test
    fun `IT-AUTO-026 保存先未設定での保存失敗`() = saveFailure("(b) no folder", ErrorCode.E_FOLDER_NOT_SET, withTarget = false)

    @Test
    fun `IT-AUTO-026 書き込み失敗での保存失敗`() = saveFailure("(c) write fails", ErrorCode.E_CAPTURE_FAILED, { it.writeFails = true })

    @Test
    fun `IT-AUTO-027 対象の変更でのリセット`() {
        // (a) one frame counted, then the targets change: the old count is dropped
        val a = rig()
        a.frame(BUS)
        a.view.setTargetLabels(setOf("bus", "dog"))
        a.frame(BUS)
        assertEquals("IT-AUTO-027 (a) the frame before the change is not counted", 0, a.docs.totalFiles)
        a.frame(BUS)
        assertEquals("IT-AUTO-027 (a) fires after two frames under the new targets", 1, a.docs.totalFiles)
        assertEquals("IT-AUTO-027 (a) result", listOf(autoOk("bus")), a.results())

        // (b) after a photo (waiting), a new target is watched at once
        val b = rig()
        b.frames(2, BUS)
        assertEquals("IT-AUTO-027 (b) first photo", 1, b.docs.totalFiles)
        assertEquals("IT-AUTO-027 (b) waiting", "waiting", b.states().last())
        b.view.setTargetLabels(setOf("dog"))
        val dog = listOf(det("dog", 0.8f))
        b.frame(dog)
        assertEquals("IT-AUTO-027 (b) one dog frame is not enough", 1, b.docs.totalFiles)
        b.frame(dog)
        assertEquals("IT-AUTO-027 (b) two photos", 2, b.docs.totalFiles)
        assertEquals("IT-AUTO-027 (b) second label", "dog", b.autoResults().last()["label"])
        assertEquals("IT-AUTO-027 (b) two results", 2, b.autoResults().size)
    }

    @Test
    fun `IT-AUTO-028 停止とモデルの解放`() {
        for (mode in listOf("(a) autoCapture=false", "(b) active=false", "(c) release")) {
            val detectors = com.snapsort.testutil.ScriptedDetectors()
            val r = rig(detectors = detectors)
            r.frame(BUS) // loads the model; one target frame counted
            val old = checkNotNull(r.analyzer())
            r.frame(BUS, quiesce = false) // fires: its notifications are posted but not handled yet

            when (mode) {
                "(a) autoCapture=false" -> r.view.setAutoCapture(false)
                "(b) active=false" -> r.view.setActive(false)
                else -> r.view.release()
            }
            r.drainAnalysis()
            r.quiesce()
            val calls = detectors.detectCalls.get()
            r.analyzeOnAnalysisThread(old) // a frame still being delivered after the stop
            r.quiesce()

            assertEquals("IT-AUTO-028 $mode close once", 1, detectors.closeThreads.size)
            val closedOn = detectors.closeThreads.single()
            assertNotSame("IT-AUTO-028 $mode not closed on the main thread", Thread.currentThread(), closedOn)
            assertSame("IT-AUTO-028 $mode closed on the analysis thread", detectors.loadThreads.first(), closedOn)
            assertEquals("IT-AUTO-028 $mode no frame is analyzed after the stop", calls, detectors.detectCalls.get())
            assertEquals("IT-AUTO-028 $mode no result", emptyList<Any>(), r.results())
            assertEquals("IT-AUTO-028 $mode no file", 0, r.docs.totalFiles)
            val expectedStates = if (mode == "(c) release") listOf("loading", "watching") else listOf("loading", "watching", "off")
            assertEquals("IT-AUTO-028 $mode states", expectedStates, r.states())

            if (mode == "(a) autoCapture=false") {
                r.view.setAutoCapture(true)
                r.frame(BUS)
                assertEquals("IT-AUTO-028 $mode a new model is loaded", 2, detectors.created.get())
                assertEquals("IT-AUTO-028 $mode loading -> watching again", expectedStates + listOf("loading", "watching"), r.states())
            }
        }
    }

    @Test
    fun `IT-AUTO-029 モデルの読み込み失敗`() {
        val detectors = com.snapsort.testutil.ScriptedDetectors()
        detectors.failure = AppException(ErrorCode.MODEL_INVALID, "the model is broken")
        val r = rig(detectors = detectors)

        r.frames(6, BUS)

        assertEquals("IT-AUTO-029 states", listOf("loading", "error"), r.states())
        assertEquals("IT-AUTO-029 error code", ErrorCode.MODEL_INVALID.code, r.statuses().last()["errorCode"])
        assertEquals("IT-AUTO-029 the model is loaded once", 1, detectors.created.get())
        assertEquals("IT-AUTO-029 no frame is processed", 0, detectors.detectCalls.get())

        r.view.takePhoto()
        r.quiesce()

        assertEquals("IT-AUTO-029 manual capture works", 1, r.manualResults().size)
        assertEquals("IT-AUTO-029 manual ok", true, r.manualResults().single()["ok"])
        assertEquals("IT-AUTO-029 manual file", listOf(NAME), r.names())
        assertTrue("IT-AUTO-029 manual content", JPEG.contentEquals(r.docs.files("A").single().second))
        assertEquals("IT-AUTO-029 no new status event", listOf("loading", "error"), r.states())
    }

    // ------------------------------------------------------------------------------------------
    // IT-AUTO-030..032 auto-captured photos and the batch

    @Test
    fun `IT-AUTO-030 自動撮影の写真が次回の一括処理で処理される`() {
        val r = rig()
        r.readyForBatch()

        r.frames(2, BUS)
        assertEquals("IT-AUTO-030 photo_record after the capture", 0, r.env.count("photo_record"))
        assertEquals("IT-AUTO-030 batch_run after the capture", 0, r.env.count("batch_run"))
        val docId = r.scan().single().documentId

        r.env.run("run-1")

        val first = checkNotNull(r.env.runRow("run-1"))
        assertEquals("IT-AUTO-030 run 1 state", RunState.SUCCEEDED, first.state)
        assertEquals("IT-AUTO-030 run 1 total", 1, first.total)
        assertEquals("IT-AUTO-030 run 1 uploaded", 1, first.uploaded)
        assertEquals("IT-AUTO-030 run 1 failed", 0, first.failed)
        assertEquals("IT-AUTO-030 photo_record", 1, r.env.count("photo_record"))
        val record = checkNotNull(runBlocking { r.env.db.photoRecordDao().findByDoc(r.tree.toString(), docId) })
        assertEquals("IT-AUTO-030 status", PhotoStatus.UPLOADED, record.status)
        assertEquals("IT-AUTO-030 document_id", docId, record.documentId)
        assertEquals("IT-AUTO-030 S3 puts", 1, r.env.putter.calls.size)

        r.env.run("run-2")

        val second = checkNotNull(r.env.runRow("run-2"))
        assertEquals("IT-AUTO-030 run 2 total", 0, second.total)
        assertEquals("IT-AUTO-030 S3 puts unchanged", 1, r.env.putter.calls.size)
    }

    @Test
    fun `IT-AUTO-031 一括処理の実行中の自動撮影`() {
        val r = rig()
        r.docs.addFile("A", "a.jpg", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1))
        r.docs.addFile("A", "b.jpg", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 2))
        r.readyForBatch()
        val inFirstPhoto = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val first = AtomicBoolean(true)
        r.env.source.onDecode = {
            if (first.getAndSet(false)) {
                inFirstPhoto.countDown()
                check(resume.await(TIMEOUT_S, TimeUnit.SECONDS)) { "the test did not resume the run" }
            }
        }

        val run = CompletableFuture.supplyAsync { r.env.run("run-1") }
        assertTrue("IT-AUTO-031 the run is in the first photo", inFirstPhoto.await(TIMEOUT_S, TimeUnit.SECONDS))
        r.frames(2, BUS)
        val autoDuringRun = r.autoResults()
        resume.countDown()
        run.get(TIMEOUT_S, TimeUnit.SECONDS)

        assertEquals("IT-AUTO-031 the auto capture is not blocked", listOf(autoOk("bus")), autoDuringRun)
        val firstRun = checkNotNull(r.env.runRow("run-1"))
        assertEquals("IT-AUTO-031 run 1 state", RunState.SUCCEEDED, firstRun.state)
        assertEquals("IT-AUTO-031 run 1 total stays 2", 2, firstRun.total)
        assertEquals("IT-AUTO-031 run 1 uploaded", 2, firstRun.uploaded)

        r.env.run("run-2")

        val secondRun = checkNotNull(r.env.runRow("run-2"))
        assertEquals("IT-AUTO-031 run 2 total is the auto photo only", 1, secondRun.total)
        assertEquals("IT-AUTO-031 run 2 uploaded", 1, secondRun.uploaded)
        val docId = checkNotNull(r.docs.find("A", NAME)).id
        val record = checkNotNull(runBlocking { r.env.db.photoRecordDao().findByDoc(r.tree.toString(), docId) })
        assertEquals("IT-AUTO-031 auto photo", PhotoStatus.UPLOADED, record.status)
    }

    @Test
    fun `IT-AUTO-032 自動撮影の保存中に始まった一括処理`() {
        val r = rig()
        r.docs.addFile("A", "a.jpg", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1))
        r.readyForBatch()
        r.holdWrites = true

        r.frames(2, BUS)
        assertEquals("IT-AUTO-032 auto write is parked", 1, r.pending.size)
        assertEquals("IT-AUTO-032 the 0-byte file exists", 0, checkNotNull(r.docs.find("A", NAME)).bytes.size)

        r.env.run("run-1")

        val firstRun = checkNotNull(r.env.runRow("run-1"))
        assertEquals("IT-AUTO-032 run 1 total", 1, firstRun.total)
        assertEquals("IT-AUTO-032 run 1 failed", 0, firstRun.failed)
        assertEquals("IT-AUTO-032 only a.jpg has a record", 1, r.env.count("photo_record"))

        r.releaseHeld()
        assertEquals("IT-AUTO-032 the auto result", listOf(autoOk("bus")), r.results())
        r.env.run("run-2")

        val secondRun = checkNotNull(r.env.runRow("run-2"))
        assertEquals("IT-AUTO-032 run 2 total", 1, secondRun.total)
        val docId = checkNotNull(r.docs.find("A", NAME)).id
        val record = checkNotNull(runBlocking { r.env.db.photoRecordDao().findByDoc(r.tree.toString(), docId) })
        assertEquals("IT-AUTO-032 auto photo", PhotoStatus.UPLOADED, record.status)
        assertNotNull("IT-AUTO-032 record exists", record)
    }
}
