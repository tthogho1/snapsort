package com.snapsort.camera

import android.Manifest
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.snapsort.common.AppLogger
import com.snapsort.common.Clock
import com.snapsort.common.ErrorCode
import com.snapsort.common.ServiceLocator
import com.snapsort.data.PhotoStatus
import com.snapsort.data.RunState
import com.snapsort.pipeline.FolderScanner
import com.snapsort.pipeline.SafFolderAccess
import com.snapsort.testutil.BatchFlowEnv
import com.snapsort.testutil.CameraRig
import com.snapsort.testutil.CameraSignal
import com.snapsort.testutil.SafGrants
import com.snapsort.testutil.Shell
import com.snapsort.testutil.TestDocs
import com.snapsort.testutil.TestSupport
import com.snapsort.testutil.awaitUntil
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

/**
 * 結合テスト: カメラ撮影フロー（docs/tests/integration/camera-capture-flow.md, android-instrumented の IT-CAM-036..044, 051, 052）。
 * 実 ExternalStorageProvider（実 DocumentsUI で権限取得）、実 CameraX（エミュレータの仮想カメラ）、実 WorkManager・実 Room・実モデル
 * （S3 送信だけフェイク）を使う。前提: CAMERA 権限は各ケースの先頭で付与する（`pm grant` 相当）。
 * 関数名は API 29 以下の DEX 制約を避けるため snake_case（先頭がケース ID）。
 */
@RunWith(AndroidJUnit4::class)
class CameraCaptureFlowInstrumentedTest {
    private val env = BatchFlowEnv()
    private val target get() = TestSupport.target
    private val saf get() = SafFolderAccess(target.contentResolver)
    private var rig: CameraRig? = null

    @Before
    fun setUp() {
        env.setUp()
    }

    @After
    fun tearDown() {
        rig?.close()
        rig = null
        env.tearDown()
    }

    // ---- helpers ----

    /** Stages [root], saves it as the target folder of the settings and takes the permission with the real picker. */
    private fun prepareFolder(root: String) {
        SafGrants.stage(root)
        runBlocking { env.saveSettings(root) }
        SafGrants.grantAndTake(root)
    }

    private fun capturer(): PhotoCapturer = PhotoCapturer(ServiceLocator.settings, saf, CaptureFileNamer(Clock.SYSTEM), AppLogger())

    /** The file names the shell sees in the staged folder. */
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

    private fun documentUri(
        root: String,
        name: String,
    ): Uri = DocumentsContract.buildDocumentUriUsingTree(TestDocs.treeUri(root), TestDocs.documentId(root, name))

    private fun readBack(
        root: String,
        name: String,
    ): ByteArray = saf.openInputStream(documentUri(root, name)).use { it.readBytes() }

    private fun busJpeg(): ByteArray = TestSupport.readTestAsset("images/bus.jpg")

    private fun savedName(outcome: CaptureOutcome): String {
        assertTrue("saved: $outcome", outcome is CaptureOutcome.Saved)
        return (outcome as CaptureOutcome.Saved).fileName
    }

    private fun allowCamera() {
        InstrumentationRegistry
            .getInstrumentation()
            .uiAutomation
            .grantRuntimePermission(target.packageName, Manifest.permission.CAMERA)
    }

    /**
     * Waits (up to 30 s) until the latest `onCameraReadyChange` is [expected]; an `onCameraError` fails the
     * test at once. Ready events are sent on change only, so the latest value is the current state.
     * Returns the time waited in ms.
     */
    private fun awaitReadyEvent(
        host: CameraRig,
        expected: Boolean = true,
    ): Long {
        val startedNs = System.nanoTime()
        runBlocking {
            awaitUntil(
                "onCameraReadyChange(ready=$expected) (or an onCameraError: ${host.dispatcher.errors}); got ${host.dispatcher.readyChanges}",
                CAMERA_START_TIMEOUT_MS,
            ) {
                host.dispatcher.readyChanges
                    .lastOrNull()
                    ?.ready == expected || host.dispatcher.errors.isNotEmpty()
            }
        }
        assertTrue("the camera sent an error: ${host.dispatcher.errors}", host.dispatcher.errors.isEmpty())
        val waitedMs = (System.nanoTime() - startedNs) / NANOS_PER_MILLI
        Log.i(LOG_TAG, "waited ${waitedMs}ms for ready=$expected")
        println("waited ${waitedMs}ms for ready=$expected")
        return waitedMs
    }

    /** The saved file is in the real folder, not empty, and starts with FF D8. */
    private fun assertSavedJpeg(
        results: List<CameraSignal.Result>,
        root: String,
    ) {
        assertEquals("onCaptureResult is sent exactly once: $results", 1, results.size)
        val name = savedName(results.single().outcome)
        assertTrue("name format: $name", Regex("""SNAP_\d{8}_\d{6}\.jpg""").matches(name))
        assertEquals("the folder holds the new file only", setOf(name), shellNames(root))
        assertTrue("size is not 0", shellSize(root, name) > 0)
        assertEquals("the file starts with FF D8", listOf(0xFF.toByte(), 0xD8.toByte()), readBack(root, name).take(2))
    }

    /** Waits for [count] results and then a while more, so an extra (second) result would be seen. */
    private fun awaitResults(
        host: CameraRig,
        count: Int,
    ): List<CameraSignal.Result> {
        runBlocking {
            awaitUntil("$count onCaptureResult event(s), got ${host.dispatcher.results}", RESULT_TIMEOUT_MS) {
                host.dispatcher.results.size >= count
            }
            // "Exactly once" needs a bounded wait for a result that must not come.
            withTimeoutOrNull(EXTRA_RESULT_WINDOW_MS) {
                while (host.dispatcher.results.size == count) delay(POLL_MS)
            }
        }
        return host.dispatcher.results
    }

    // ---- IT-CAM-036..040: real ExternalStorageProvider ----

    @Test
    fun it_cam_036_real_provider_gives_numbered_names_and_leaves_no_renamed_files() {
        prepareFolder("cam")
        val tree = TestDocs.treeUri("cam")
        val base = "SNAP_20261207_103015"

        val names = List(3) { saf.createUniqueFile(tree, base, "jpg", "image/jpeg").displayName }

        assertEquals("names returned", listOf("$base.jpg", "${base}_1.jpg", "${base}_2.jpg"), names)
        val onDisk = shellNames("cam")
        assertEquals("the real folder has these three only: $onDisk", names.toSet(), onDisk)
        assertFalse("no renamed file such as 'name (1).jpg' is left: $onDisk", onDisk.any { it.contains("(") })
    }

    @Test
    fun it_cam_037_capture_saves_into_the_real_folder_and_reads_back() {
        prepareFolder("cam")
        val bytes = busJpeg()

        val outcome = runBlocking { capturer().capture { out -> out.write(bytes) } }

        val name = savedName(outcome)
        assertTrue("name format: $name", Regex("""SNAP_\d{8}_\d{6}\.jpg""").matches(name))
        assertEquals("the folder holds the new file only", setOf(name), shellNames("cam"))
        assertEquals("size on the device", bytes.size.toLong(), shellSize("cam", name))
        assertTrue("content read through openInputStream", bytes.contentEquals(readBack("cam", name)))
    }

    @Test
    fun it_cam_038_released_permission_makes_the_capture_fail_without_leaving_a_file() {
        prepareFolder("cam")
        SafGrants.release("cam")
        assertFalse("the permission is gone", saf.hasPersistedWritePermission(TestDocs.treeUri("cam")))

        val outcome = runBlocking { capturer().capture { out -> out.write(busJpeg()) } }

        assertEquals(CaptureOutcome.Failed(ErrorCode.FOLDER_PERMISSION_LOST), outcome)
        assertEquals("no new file in the folder", emptySet<String>(), shellNames("cam"))
    }

    @Test
    fun it_cam_039_failed_write_removes_the_created_file_on_the_real_provider() {
        // Folder B already holds bus.jpg: it must stay as it was.
        prepareFolder("B")
        val before = shellNames("B")
        val existingSize = shellSize("B", "bus.jpg")
        assertEquals(setOf("bus.jpg"), before)

        val outcome =
            runBlocking {
                capturer().capture { out ->
                    out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()))
                    throw IOException("write failed (IT-CAM-039)")
                }
            }

        assertEquals(CaptureOutcome.Failed(ErrorCode.E_CAPTURE_FAILED), outcome)
        assertEquals("the folder is as before", before, shellNames("B"))
        assertEquals("the existing photo is untouched", existingSize, shellSize("B", "bus.jpg"))
    }

    @Test
    fun it_cam_040_real_scanner_skips_an_empty_file_and_takes_it_after_it_is_written() {
        prepareFolder("B")
        val tree = TestDocs.treeUri("B")
        val scanner = FolderScanner(saf)
        val bytes = busJpeg()

        val created = saf.createUniqueFile(tree, "SNAP_20261207_103015", "jpg", "image/jpeg")
        val whileEmpty = scanner.scan(tree).map { it.displayName }
        assertEquals("only the existing photo while the new file is empty", listOf("bus.jpg"), whileEmpty)

        saf.openOutputStream(created.uri).use { it.write(bytes) }
        val afterWrite = scanner.scan(tree)
        assertEquals(
            "both photos after the write (sorted by display name)",
            listOf("SNAP_20261207_103015.jpg", "bus.jpg"),
            afterWrite.map { it.displayName },
        )
        val written = afterWrite.first { it.displayName == created.displayName }
        assertEquals("size reported by the provider", bytes.size.toLong(), written.sizeBytes)
        assertEquals("mime type", "image/jpeg", written.mimeType)
    }

    // ---- IT-CAM-041, 042: real CameraX through SnapCameraView ----

    @Test
    fun it_cam_041_real_camerax_takes_one_photo_and_saves_a_valid_jpeg() {
        allowCamera()
        prepareFolder("cam")
        val host = CameraRig(capturer()).also { rig = it }
        host.setActive(true)
        awaitReadyEvent(host, true)

        // The 2 s guide starts here, after ready=true (the wait for the camera is not counted).
        val startedNs = System.nanoTime()
        host.takePhoto()
        val results = awaitResults(host, 1)

        assertSavedJpeg(results, "cam")

        // A guide only (2 s): over it is not a failure, the time is left in the log of the report.
        val elapsedMs = (results.single().atNanos - startedNs) / NANOS_PER_MILLI
        Log.i(LOG_TAG, "IT-CAM-041 takePhoto to result: ${elapsedMs}ms (guide: within 2000ms)")
        println("IT-CAM-041 takePhoto to result: ${elapsedMs}ms (guide: within 2000ms)")
    }

    @Test
    fun it_cam_042_take_photo_while_the_camera_is_not_running_returns_one_unavailable_result() {
        allowCamera()
        prepareFolder("cam")
        val host = CameraRig(capturer()).also { rig = it }
        val unavailable = CaptureOutcome.Failed(ErrorCode.E_CAMERA_UNAVAILABLE)

        // (1) never activated
        host.takePhoto()
        val first = awaitResults(host, 1)
        assertEquals("before the camera starts: exactly one result: $first", listOf(unavailable), first.map { it.outcome })

        // (2) activated, started, and then set back to false
        host.setActive(true)
        awaitReadyEvent(host, true)
        host.setActive(false)
        awaitReadyEvent(host, false)
        host.takePhoto()
        val second = awaitResults(host, 2)
        assertEquals(
            "after active=false: exactly one more result: $second",
            listOf(unavailable, unavailable),
            second.map { it.outcome },
        )
        assertTrue("no onCameraError was sent: ${host.dispatcher.errors}", host.dispatcher.errors.isEmpty())
        assertEquals("no file is made", emptySet<String>(), shellNames("cam"))
    }

    // ---- IT-CAM-051, 052: ready events of the real view ----

    @Test
    fun it_cam_051_ready_true_arrives_when_camerax_opens_and_the_photo_after_it_is_saved() {
        allowCamera()
        prepareFolder("cam")
        val host = CameraRig(capturer()).also { rig = it }

        host.setActive(true)
        val waitedMs = awaitReadyEvent(host, true)
        Log.i(LOG_TAG, "IT-CAM-051 waited for ready=true: ${waitedMs}ms")
        println("IT-CAM-051 waited for ready=true: ${waitedMs}ms")

        assertEquals(
            "the first ready event is true",
            true,
            host.dispatcher.readyChanges
                .first()
                .ready,
        )
        assertTrue("no onCaptureResult before takePhoto: ${host.dispatcher.results}", host.dispatcher.results.isEmpty())
        assertTrue("no onCameraError: ${host.dispatcher.errors}", host.dispatcher.errors.isEmpty())

        host.takePhoto()
        val results = awaitResults(host, 1)

        assertSavedJpeg(results, "cam")
    }

    @Test
    fun it_cam_052_ready_false_on_release_ready_true_on_resume_only_on_change_and_none_on_destroy() {
        allowCamera()
        prepareFolder("cam")
        val host = CameraRig(capturer()).also { rig = it }

        host.setActive(true)
        awaitReadyEvent(host, true)
        host.setActive(false)
        awaitReadyEvent(host, false)
        host.setActive(true)
        awaitReadyEvent(host, true)

        // A bounded wait for events that must not come (duplicates).
        runBlocking { delay(SETTLE_WINDOW_MS) }
        val values = host.dispatcher.readyChanges.map { it.ready }
        assertEquals("true, false, true in this order, on change only: ${host.dispatcher.readyChanges}", listOf(true, false, true), values)
        assertTrue("no onCameraError: ${host.dispatcher.errors}", host.dispatcher.errors.isEmpty())

        val countBefore = host.dispatcher.readyChanges.size
        host.destroyView()
        runBlocking { delay(SETTLE_WINDOW_MS) }
        assertEquals(
            "no onCameraReadyChange on destruction: ${host.dispatcher.readyChanges}",
            countBefore,
            host.dispatcher.readyChanges.size,
        )
    }

    // ---- IT-CAM-043, 044: real batch run (real WorkManager, Room and model; S3 is the fake) ----

    @Test
    fun it_cam_043_a_captured_photo_is_classified_and_uploaded_by_the_next_real_run() {
        runBlocking {
            prepareFolder("cam")
            val outcome = capturer().capture { out -> out.write(busJpeg()) }
            val name = savedName(outcome)
            assertEquals("capture makes no photo_record", 0, env.count("SELECT COUNT(*) FROM photo_record"))

            val runId = env.scheduler.enqueue()
            val final = env.awaitTerminal(runId)

            assertEquals(RunState.SUCCEEDED, final.state)
            assertEquals("total", 1, final.total)
            assertEquals("uploaded", 1, final.uploaded)
            assertEquals("failed", 0, final.failed)
            val record = env.photos.findByDoc(env.folderUri("cam"), TestDocs.documentId("cam", name))
            assertNotNull("photo_record of the captured file $name", record)
            assertEquals("document_id", TestDocs.documentId("cam", name), record!!.documentId)
            assertEquals("label", "bus", record.label)
            assertEquals("one PutObject (the fake S3)", 1, env.putter.calls.size)
            val key =
                env.putter.calls
                    .single()
                    .target.key
            assertTrue("the key is under the label folder: $key", key.startsWith("snapsort/bus/"))
        }
    }

    @Test
    fun it_cam_044_capture_during_a_real_run_is_saved_and_picked_up_by_the_next_run() {
        runBlocking {
            prepareFolder("p300")
            val runId = env.scheduler.enqueue()
            env.awaitProcessed(runId, min = 1)

            val outcome = capturer().capture { out -> out.write(busJpeg()) }
            val name = savedName(outcome)
            val during = checkNotNull(env.runs.findById(runId)) { "the run row" }
            assertTrue("the run was still going when the photo was saved: $during", during.state.isActive)

            val first = env.awaitTerminal(runId, RUN_300_TIMEOUT_MS)
            assertEquals(RunState.SUCCEEDED, first.state)
            assertEquals("the run keeps its 300 photos (not the new one)", 300, first.total)
            assertEquals("uploaded", 300, first.uploaded)
            assertNull(
                "no record of the captured file yet",
                env.photos.findByDoc(env.folderUri("p300"), TestDocs.documentId("p300", name)),
            )

            // The row can be final a moment before the job: wait, or enqueue() would return the finished run.
            env.awaitIdle()
            val secondId = env.scheduler.enqueue()
            assertFalse("a new run", secondId == runId)
            val second = env.awaitTerminal(secondId)

            assertEquals(RunState.SUCCEEDED, second.state)
            assertEquals("only the captured file", 1, second.total)
            assertEquals("uploaded", 1, second.uploaded)
            val record = env.photos.findByDoc(env.folderUri("p300"), TestDocs.documentId("p300", name))
            assertNotNull("photo_record of the captured file $name", record)
            assertEquals("status", PhotoStatus.UPLOADED, record!!.status)
        }
    }

    private companion object {
        const val LOG_TAG = "IT-CAM"
        const val CAMERA_START_TIMEOUT_MS = 30_000L
        const val RESULT_TIMEOUT_MS = 30_000L
        const val EXTRA_RESULT_WINDOW_MS = 1_500L
        const val RUN_300_TIMEOUT_MS = 180_000L
        const val SETTLE_WINDOW_MS = 3_000L
        const val POLL_MS = 50L
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
