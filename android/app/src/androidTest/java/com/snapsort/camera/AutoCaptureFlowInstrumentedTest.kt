package com.snapsort.camera

import android.Manifest
import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.snapsort.bridge.SnapSortModule
import com.snapsort.common.AppLogger
import com.snapsort.common.Clock
import com.snapsort.common.ServiceLocator
import com.snapsort.data.AutoCaptureSettings
import com.snapsort.data.RunState
import com.snapsort.inference.ModelLoader
import com.snapsort.pipeline.SafFolderAccess
import com.snapsort.testutil.AutoCaptureFrames
import com.snapsort.testutil.AutoCaptureRig
import com.snapsort.testutil.AutoSignal
import com.snapsort.testutil.BatchFlowEnv
import com.snapsort.testutil.AutoEventDispatcher
import com.snapsort.testutil.SafGrants
import com.snapsort.testutil.Shell
import com.snapsort.testutil.TestDocs
import com.snapsort.testutil.TestReactApplicationContext
import com.snapsort.testutil.TestSupport
import com.snapsort.testutil.awaitUntil
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 結合テスト: 自動撮影フロー（docs/tests/integration/auto-capture-flow.md の android-instrumented: IT-AUTO-033..041）。
 * 実モデル（YoloDetector）、実 ExternalStorageProvider（実 DocumentsUI で権限取得）、実 CameraX（仮想カメラ）、実 WorkManager・実 Room
 * （S3 送信だけフェイク）を使う。CAMERA 権限は各ケースの先頭で付与する。
 *
 * - 実モデルのケース（034〜036・040・041）はテスト画像を「フレーム」として FrameAnalyzer.onFrame に流す（AutoCaptureFrames）。
 *   時刻は差し替え（100 ms/フレーム）、保存は実 PhotoCapturer + 実フォルダ。SnapCameraView は通さない（実 CameraX の通しは 037〜039）。
 * - IT-AUTO-033 は SnapSortModule の getModelLabels / getAutoCaptureSettings / saveAutoCaptureSettings の中身（private の
 *   modelLabels / onlyKnown）を実インスタンスにリフレクションで呼ぶ。Promise の戻り値（Arguments）は React の native ライブラリを要するため通さない。
 * 関数名は API 29 以下の DEX 制約を避けるため snake_case（先頭がケース ID）。
 */
@RunWith(AndroidJUnit4::class)
class AutoCaptureFlowInstrumentedTest {
    private val env = BatchFlowEnv()
    private val target get() = TestSupport.target
    private val saf get() = SafFolderAccess(target.contentResolver)
    private var rig: AutoCaptureRig? = null
    private var frames: AutoCaptureFrames? = null

    @Before
    fun setUp() {
        env.setUp() // also clears the settings, so auto_capture_* are back to the initial values
    }

    @After
    fun tearDown() {
        frames?.close()
        frames = null
        rig?.close()
        rig = null
        env.tearDown()
        Shell.run("rm -f /sdcard/Pictures/snapsort-it-cam/SNAP_*.jpg /sdcard/Pictures/snapsort-it-p300/SNAP_*.jpg")
    }

    // ---- helpers ----

    private fun prepareFolder(root: String) {
        SafGrants.stage(root)
        runBlocking { env.saveSettings(root) }
        SafGrants.grantAndTake(root)
    }

    private fun capturer(): PhotoCapturer = PhotoCapturer(ServiceLocator.settings, saf, CaptureFileNamer(Clock.SYSTEM), AppLogger())

    private fun busJpeg(): ByteArray = TestSupport.readTestAsset("images/bus.jpg")

    private fun newFrames(
        targets: Set<String> = setOf("bus"),
        threshold: Float,
    ): AutoCaptureFrames = AutoCaptureFrames(capturer(), busJpeg(), targets, threshold).also { frames = it }

    private fun shellNames(root: String): Set<String> =
        Shell
            .run("ls ${TestDocs.devicePath(root)}")
            .lines()
            .filter { it.isNotBlank() }
            .toSet()

    private fun shellSize(
        root: String,
        name: String,
    ): Long = Shell.run("stat -c %s ${TestDocs.devicePath(root)}/$name").trim().toLong()

    private fun readBack(
        root: String,
        name: String,
    ): ByteArray {
        val uri: Uri = DocumentsContract.buildDocumentUriUsingTree(TestDocs.treeUri(root), TestDocs.documentId(root, name))
        return saf.openInputStream(uri).use { it.readBytes() }
    }

    private fun savedName(result: AutoSignal.Result): String {
        assertTrue("saved: $result", result.outcome is CaptureOutcome.Saved)
        return (result.outcome as CaptureOutcome.Saved).fileName
    }

    private fun assertValidJpeg(
        root: String,
        name: String,
    ) {
        assertTrue("name format: $name", Regex("""SNAP_\d{8}_\d{6}(_\d+)?\.jpg""").matches(name))
        assertTrue("size is not 0", shellSize(root, name) > 0)
        assertEquals("the file starts with FF D8", listOf(0xFF.toByte(), 0xD8.toByte()), readBack(root, name).take(2))
    }

    private fun allowCamera() {
        InstrumentationRegistry
            .getInstrumentation()
            .uiAutomation
            .grantRuntimePermission(target.packageName, Manifest.permission.CAMERA)
    }

    private fun awaitSignal(
        host: AutoEventDispatcher,
        what: String,
        timeoutMs: Long = AWAIT_MS,
        cond: (AutoEventDispatcher) -> Boolean,
    ) {
        runBlocking {
            awaitUntil("$what (errors: ${host.errors}); signals: ${host.signals}", timeoutMs) { cond(host) || host.errors.isNotEmpty() }
        }
        assertTrue("the camera sent an error: ${host.errors}", host.errors.isEmpty())
    }

    private fun awaitReady(
        host: AutoEventDispatcher,
        expected: Boolean,
    ) = awaitSignal(host, "onCameraReadyChange(ready=$expected)") { it.readyChanges.lastOrNull()?.ready == expected }

    private fun countStatus(
        host: AutoEventDispatcher,
        state: String,
    ) = host.statuses.count { it.state == state }

    private fun settle() = runBlocking { delay(SETTLE_WINDOW_MS) }

    /** Calls a private method of the module (its Promise result needs React's native library, so the logic is called directly). */
    private fun SnapSortModule.modelLabels(): List<String> {
        val method = SnapSortModule::class.java.getDeclaredMethod("modelLabels").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        return method.invoke(this) as List<String>
    }

    private fun SnapSortModule.onlyKnown(
        value: AutoCaptureSettings,
        known: List<String>,
    ): AutoCaptureSettings {
        val method =
            SnapSortModule::class.java.declaredMethods
                .first { it.name == "onlyKnown" }
                .apply { isAccessible = true }
        return method.invoke(this, value, known) as AutoCaptureSettings
    }

    // ---- IT-AUTO-033 ----

    @Test
    fun it_auto_033_real_model_labels_and_settings_are_filtered_and_ordered_by_the_model() {
        val module = SnapSortModule(TestReactApplicationContext(target, null, AutoEventDispatcher()))
        val labels = module.modelLabels()
        assertEquals("the module reads the labels of the bundled model", ModelLoader(target.assets).readMetadata().second, labels)
        assertTrue("not empty", labels.isNotEmpty())
        assertEquals("no duplicates", labels.size, labels.toSet().size)
        assertTrue("person and bus are in the list: $labels", "person" in labels && "bus" in labels)
        assertTrue("person comes before bus (class id order)", labels.indexOf("person") < labels.indexOf("bus"))

        val input = AutoCaptureSettings(enabled = true, labels = linkedSetOf("bus", "not-a-label", "person"))
        val toSave = module.onlyKnown(input, labels)
        runBlocking { ServiceLocator.settings.saveAutoCapture(toSave) }
        val loaded = runBlocking { module.onlyKnown(ServiceLocator.settings.currentAutoCapture(), labels) }

        assertEquals("the unknown label is dropped, the rest is in the model's order", listOf("person", "bus"), toSave.labels.toList())
        assertEquals("enabled", true, loaded.enabled)
        assertEquals("same after reading back", listOf("person", "bus"), loaded.labels.toList())
    }

    // ---- IT-AUTO-034..036: real model, test images as frames ----

    @Test
    fun it_auto_034_real_model_fires_once_on_bus_and_saves_a_valid_jpeg() {
        prepareFolder("cam")
        val probe = newFrames(threshold = 0.5f)
        val busScore = probe.bestScore("bus.jpg", "bus")
        assertTrue("the real model sees a bus in bus.jpg (score $busScore)", busScore > 0f)
        probe.close()
        val feed = newFrames(threshold = busScore / 2)

        feed.feed("bus.jpg", 10)
        assertEquals("watching was reported (the model is loaded)", AutoCaptureState.WATCHING, feed.states.first())
        feed.feed("bus.jpg", 30) // some seconds more of the same bus

        assertEquals("onCaptureResult is sent exactly once: ${feed.results}", 1, feed.results.size)
        val result = feed.results.single()
        assertEquals("trigger", "auto", result.trigger)
        assertEquals("label", "bus", result.label)
        val name = savedName(result)
        assertEquals("the folder holds the new file only", setOf(name), shellNames("cam"))
        assertValidJpeg("cam", name)
    }

    @Test
    fun it_auto_035_real_model_does_not_fire_for_other_objects_no_object_or_a_high_threshold() {
        prepareFolder("cam")
        val probe = newFrames(threshold = 0.5f)
        val busScore = probe.bestScore("bus.jpg", "bus")
        val personLabels = probe.detect("person.jpg").mapNotNull { probe.labels.getOrNull(it.classId) }
        probe.close()
        assertTrue("the real model sees a bus in bus.jpg (score $busScore)", busScore > 0f && busScore < 0.99f)
        assertTrue("the real model sees a person in person.jpg: $personLabels", "person" in personLabels)
        val low = busScore / 2
        val high = busScore + (1f - busScore) / 2

        // (a) a person while only bus is wanted, (b) nothing, (c) a bus under a threshold above its score
        var previous: AutoCaptureFrames? = null
        listOf(Triple("person.jpg", low, "(a)"), Triple("empty.jpg", low, "(b)"), Triple("bus.jpg", high, "(c)")).forEach { (image, threshold, tag) ->
            previous?.close()
            val feed = newFrames(threshold = threshold)
            previous = feed
            feed.feed(image, 15)
            assertTrue("$tag no result: ${feed.results}", feed.results.isEmpty())
            assertEquals("$tag state stays watching: ${feed.states}", AutoCaptureState.WATCHING, feed.states.last())
            assertEquals("$tag no file", emptySet<String>(), shellNames("cam"))
        }
    }

    @Test
    fun it_auto_036_real_model_takes_the_second_photo_only_after_the_bus_was_gone_for_two_seconds() {
        prepareFolder("cam")
        val probe = newFrames(threshold = 0.5f)
        val busScore = probe.bestScore("bus.jpg", "bus")
        probe.close()
        assertTrue("the real model sees a bus in bus.jpg (score $busScore)", busScore > 0f)
        val feed = newFrames(threshold = busScore / 2)

        feed.feed("bus.jpg", 20)
        assertEquals("one photo in the first bus section", 1, shellNames("cam").size)
        feed.feed("empty.jpg", 25) // 2.5 s without a target
        assertEquals("no photo while there is no bus", 1, shellNames("cam").size)
        feed.feed("bus.jpg", 20)

        assertEquals("two photos in total", 2, shellNames("cam").size)
        assertEquals("two results: ${feed.results}", 2, feed.results.size)
        assertTrue("both labelled bus: ${feed.results}", feed.results.all { it.label == "bus" && it.trigger == "auto" })
        feed.results.forEach { assertValidJpeg("cam", savedName(it)) }
    }

    // ---- IT-AUTO-037..039: real CameraX through SnapCameraView ----

    @Test
    fun it_auto_037_turning_auto_capture_on_and_off_does_not_rebind_the_camera() {
        allowCamera()
        prepareFolder("cam")
        val host = AutoCaptureRig(capturer()).also { rig = it }
        host.setTargetLabels(setOf("person"))
        host.setActive(true)
        awaitReady(host.dispatcher, true)
        val readyBefore = host.dispatcher.readyChanges.size

        host.setAutoCapture(true)
        awaitSignal(host.dispatcher, "status watching") { countStatus(it, "watching") >= 1 }
        settle()
        host.setAutoCapture(false)
        awaitSignal(host.dispatcher, "status off") { countStatus(it, "off") >= 1 }

        val states = host.dispatcher.statuses.map { it.state }
        assertEquals("loading then watching: $states", listOf("loading", "watching"), states.take(2))
        assertFalse("no error state: $states", "error" in states)
        assertEquals("off arrives last: $states", "off", states.last())
        assertEquals(
            "no rebind: onCameraReadyChange is not repeated: ${host.dispatcher.readyChanges}",
            readyBefore,
            host.dispatcher.readyChanges.size,
        )
        assertTrue("no onCameraError: ${host.dispatcher.errors}", host.dispatcher.errors.isEmpty())
        // The virtual room should show no person; if a photo was taken anyway it is a valid auto photo.
        host.dispatcher.results.forEach {
            assertEquals("trigger of $it", "auto", it.trigger)
            assertValidJpeg("cam", savedName(it))
        }
    }

    @Test
    fun it_auto_038_stop_resume_and_destroy_release_and_reload_the_model_without_crashing() {
        allowCamera()
        prepareFolder("cam")
        val host = AutoCaptureRig(capturer()).also { rig = it }
        host.setTargetLabels(setOf("person"))
        host.setAutoCapture(true)
        host.setActive(true)
        awaitReady(host.dispatcher, true)
        awaitSignal(host.dispatcher, "first watching") { countStatus(it, "watching") >= 1 }

        host.setActive(false)
        awaitReady(host.dispatcher, false)
        awaitSignal(host.dispatcher, "status off after active=false") { countStatus(it, "off") >= 1 }

        host.setActive(true)
        awaitReady(host.dispatcher, true)
        awaitSignal(host.dispatcher, "loading and watching again") {
            countStatus(it, "loading") >= 2 && countStatus(it, "watching") >= 2
        }
        assertEquals("no error state", 0, countStatus(host.dispatcher, "error"))

        val before = host.dispatcher.signals.size
        host.destroyView()
        settle()
        assertEquals(
            "no new event after the view was destroyed: ${host.dispatcher.signals.drop(before)}",
            before,
            host.dispatcher.signals.size,
        )
        assertTrue("no onCameraError: ${host.dispatcher.errors}", host.dispatcher.errors.isEmpty())
    }

    @Test
    fun it_auto_039_manual_photo_is_saved_while_auto_capture_is_on() {
        allowCamera()
        prepareFolder("cam")
        val host = AutoCaptureRig(capturer()).also { rig = it }
        host.setTargetLabels(setOf("person"))
        host.setAutoCapture(true)
        host.setActive(true)
        awaitReady(host.dispatcher, true)
        awaitSignal(host.dispatcher, "watching") { countStatus(it, "watching") >= 1 }

        host.takePhoto()
        awaitSignal(host.dispatcher, "the manual onCaptureResult") { d -> d.results.any { it.trigger == "manual" } }
        settle() // a second manual result must not come

        val manual = host.dispatcher.results.filter { it.trigger == "manual" }
        assertEquals("exactly one manual result: ${host.dispatcher.results}", 1, manual.size)
        assertEquals("label is null for a manual photo", null, manual.single().label)
        val name = savedName(manual.single())
        assertTrue("the file is in the folder: ${shellNames("cam")}", name in shellNames("cam"))
        assertValidJpeg("cam", name)
        assertEquals("analysis did not fail", 0, countStatus(host.dispatcher, "error"))
        assertTrue("analysis still on: ${host.dispatcher.statuses}", host.dispatcher.statuses.last().state != "off")
    }

    // ---- IT-AUTO-040, 041: real batch run (real WorkManager, Room and model; S3 is the fake) ----

    @Test
    fun it_auto_040_a_photo_taken_by_auto_capture_is_classified_and_uploaded_by_the_next_real_run_only_once() {
        prepareFolder("cam")
        val probe = newFrames(threshold = 0.5f)
        val busScore = probe.bestScore("bus.jpg", "bus")
        probe.close()
        assertTrue("the real model sees a bus in bus.jpg (score $busScore)", busScore > 0f)
        val feed = newFrames(threshold = busScore / 2)
        feed.feed("bus.jpg", 10)
        assertEquals("one auto photo: ${feed.results}", 1, feed.results.size)
        val name = savedName(feed.results.single())
        assertEquals("auto capture makes no photo_record", 0, env.count("SELECT COUNT(*) FROM photo_record"))

        runBlocking {
            val runId = env.scheduler.enqueue()
            val first = env.awaitTerminal(runId)
            assertEquals(RunState.SUCCEEDED, first.state)
            assertEquals("total", 1, first.total)
            assertEquals("uploaded", 1, first.uploaded)
            val record = env.photos.findByDoc(env.folderUri("cam"), TestDocs.documentId("cam", name))
            assertNotNull("photo_record of the auto photo $name", record)
            assertEquals("document_id", TestDocs.documentId("cam", name), record!!.documentId)
            assertEquals("label", "bus", record.label)
            assertEquals("one PutObject (the fake S3)", 1, env.putter.calls.size)
            val key =
                env.putter.calls
                    .single()
                    .target.key
            assertTrue("the key is under the label folder: $key", key.startsWith("snapsort/bus/"))

            env.awaitIdle()
            val secondId = env.scheduler.enqueue()
            assertFalse("a new run", secondId == runId)
            val second = env.awaitTerminal(secondId)
            assertEquals("nothing is left to process", 0, second.total)
            assertEquals("no more PutObject", 1, env.putter.calls.size)
        }
    }

    @Test
    fun it_auto_041_auto_capture_during_a_real_run_does_not_change_the_run_and_the_photo_is_picked_up_next_time() {
        prepareFolder("p300")
        val probe = newFrames(threshold = 0.5f)
        val busScore = probe.bestScore("bus.jpg", "bus")
        probe.close()
        assertTrue("the real model sees a bus in bus.jpg (score $busScore)", busScore > 0f)

        runBlocking {
            val recorder = env.startRecording(this)
            try {
                val runId = env.scheduler.enqueue()
                env.awaitProcessed(runId, min = 1)

                // A second real model (auto capture's own) runs while the batch runs.
                val feed = newFrames(threshold = busScore / 2)
                feed.feed("bus.jpg", 10)
                assertEquals("one auto photo: ${feed.results}", 1, feed.results.size)
                assertEquals("auto capture was watching", AutoCaptureState.WATCHING, feed.states.first())
                val name = savedName(feed.results.single())
                val during = checkNotNull(env.runs.findById(runId)) { "the run row" }
                assertTrue("the run was still going when the photo was saved: $during", during.state.isActive)

                val first = env.awaitTerminal(runId, RUN_300_TIMEOUT_MS)
                assertEquals(RunState.SUCCEEDED, first.state)
                assertEquals("the run keeps its 300 photos", 300, first.total)
                assertEquals("uploaded", 300, first.uploaded)
                val processed = recorder.rows.map { it.processed }
                assertEquals("progress never goes back: $processed", processed.sorted(), processed)

                env.awaitIdle()
                val secondId = env.scheduler.enqueue()
                assertFalse("a new run", secondId == runId)
                val second = env.awaitTerminal(secondId)
                assertEquals(RunState.SUCCEEDED, second.state)
                assertEquals("only the auto photo", 1, second.total)
                assertEquals("uploaded", 1, second.uploaded)
                assertNotNull(
                    "photo_record of the auto photo $name",
                    env.photos.findByDoc(env.folderUri("p300"), TestDocs.documentId("p300", name)),
                )
            } finally {
                recorder.stop()
            }
        }
    }

    private companion object {
        const val AWAIT_MS = 30_000L
        const val SETTLE_WINDOW_MS = 3_000L
        const val RUN_300_TIMEOUT_MS = 180_000L
    }
}
