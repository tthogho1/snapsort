package com.snapsort.integration

import android.net.Uri
import com.snapsort.batch.FolderGateway
import com.snapsort.camera.CaptureFileNamer
import com.snapsort.camera.CaptureOutcome
import com.snapsort.camera.PhotoCapturer
import com.snapsort.common.AppLogger
import com.snapsort.common.ErrorCode
import com.snapsort.data.PhotoStatus
import com.snapsort.data.RunState
import com.snapsort.pipeline.FolderScanner
import com.snapsort.pipeline.SafFolderAccess
import com.snapsort.pipeline.ScannedFile
import com.snapsort.testutil.IntegrationEnv
import com.snapsort.testutil.TestDocumentProvider
import io.mockk.unmockkAll
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * docs/tests/integration/camera-capture-flow.md (junit cases IT-CAM-019..035).
 * Real: PhotoCapturer, SafFolderAccess, SettingsRepository (temporary DataStore), CaptureFileNamer,
 * FolderScanner, BatchRunner, PhotoProcessor, Room (in memory). The target folder is a
 * [TestDocumentProvider] (in-memory, renames a clashing name to `name (1).jpg`). Fakes: classifier,
 * S3 putter, clock.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CameraCaptureFlowIntegrationTest {
    private companion object {
        const val NAME = "SNAP_20261207_103015.jpg"
        const val TIMEOUT_S = 10L
        val TOKYO: ZoneId = ZoneOffset.ofHours(9)
        val NOW: Long = OffsetDateTime.parse("2026-12-07T10:30:15+09:00").toInstant().toEpochMilli()
        val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)
    }

    @get:Rule
    val tmp = TemporaryFolder()

    private val closeables = mutableListOf<AutoCloseable>()

    @After
    fun tearDown() {
        closeables.reversed().forEach { runCatching { it.close() } }
        unmockkAll()
    }

    /** The real capture stack over a test provider with the target folder "A" granted and saved. */
    private inner class Cam(
        zone: ZoneId = TOKYO,
        withTarget: Boolean = true,
    ) {
        val env = IntegrationEnv(tmp.newFolder(), zone).also { closeables += it }
        val docs = TestDocumentProvider().also { closeables += it }
        val saf = SafFolderAccess(docs.resolver)
        val capturer = PhotoCapturer(env.settings, saf, CaptureFileNamer(env.clock), env.logger)
        val tree: Uri get() = docs.tree("A")
        val writes = AtomicInteger()

        init {
            env.clock.now = NOW
            docs.addFolder("A")
            if (withTarget) {
                docs.grant("A")
                setTarget("A")
            }
        }

        fun setTarget(folder: String) = runBlocking { env.settings.saveTargetFolder(docs.tree(folder).toString(), folder) }

        fun writer(bytes: ByteArray = JPEG): suspend (OutputStream) -> Unit =
            { out ->
                writes.incrementAndGet()
                out.write(bytes)
            }

        fun capture(write: suspend (OutputStream) -> Unit = writer()): CaptureOutcome = runBlocking { capturer.capture(write) }

        /** Settings complete for a batch run, and the batch runner scanning the provider with the real scanner. */
        fun readyForBatch() {
            env.saveCompleteSettings(folder = tree.toString())
            env.foldersOverride =
                object : FolderGateway {
                    override fun hasPermission(treeUri: String) = saf.hasPersistedPermission(Uri.parse(treeUri))

                    override fun scan(treeUri: String): List<ScannedFile> = FolderScanner(saf, sdkInt = 34).scan(Uri.parse(treeUri))
                }
        }

        fun scan(): List<ScannedFile> = FolderScanner(saf, sdkInt = 34).scan(tree)
    }

    private fun count(
        cam: Cam,
        table: String,
    ) = cam.env.count(table)

    private fun failed(code: ErrorCode) = CaptureOutcome.Failed(code)

    private fun status(
        cam: Cam,
        docId: String,
    ) = runBlocking {
        cam.env.db
            .photoRecordDao()
            .findByDoc(cam.tree.toString(), docId)
    }

    // ------------------------------------------------------------------------------------------

    @Test
    fun `IT-CAM-019 保存の通し（名前・内容・記録なし）`() {
        val cam = Cam()

        val outcome = cam.capture()

        assertEquals("IT-CAM-019 outcome", CaptureOutcome.Saved(NAME), outcome)
        val files = cam.docs.files("A")
        assertEquals("IT-CAM-019 exactly one file", 1, files.size)
        assertEquals("IT-CAM-019 name", NAME, files[0].first)
        assertTrue("IT-CAM-019 content", JPEG.contentEquals(files[0].second))
        assertEquals("IT-CAM-019 nothing else was created", 1, cam.docs.totalFiles)
        assertEquals("IT-CAM-019 photo_record", 0, count(cam, "photo_record"))
        assertEquals("IT-CAM-019 batch_run", 0, count(cam, "batch_run"))
    }

    @Test
    fun `IT-CAM-020 設定されたフォルダへの保存`() {
        val cam = Cam()
        cam.docs.addFolder("B")
        cam.docs.grant("B")

        val first = cam.capture()
        cam.setTarget("B")
        val second = cam.capture()

        assertEquals("IT-CAM-020 first", CaptureOutcome.Saved(NAME), first)
        assertEquals("IT-CAM-020 second", CaptureOutcome.Saved(NAME), second)
        assertEquals("IT-CAM-020 A has only the first", listOf(NAME), cam.docs.names("A"))
        assertEquals("IT-CAM-020 B has only the second", listOf(NAME), cam.docs.names("B"))
    }

    @Test
    fun `IT-CAM-021 ファイル名の日時と形式`() {
        val utc = Cam(zone = ZoneOffset.UTC)
        assertEquals("IT-CAM-021 UTC", CaptureOutcome.Saved("SNAP_20261207_013015.jpg"), utc.capture())
        val file = utc.docs.find("A", "SNAP_20261207_013015.jpg")
        assertEquals("IT-CAM-021 MIME type", "image/jpeg", file?.mime)
        assertTrue("IT-CAM-021 extension", file?.name.orEmpty().endsWith(".jpg"))

        val tokyo = Cam(zone = TOKYO)
        assertEquals("IT-CAM-021 Tokyo", CaptureOutcome.Saved(NAME), tokyo.capture())
        assertEquals("IT-CAM-021 Tokyo MIME type", "image/jpeg", tokyo.docs.find("A", NAME)?.mime)

        // 23:59:59 local time keeps its own date; the same instant in another zone is the next day.
        val late = Cam(zone = TOKYO)
        late.env.clock.now = OffsetDateTime.parse("2026-12-07T23:59:59+09:00").toInstant().toEpochMilli()
        assertEquals("IT-CAM-021 23:59:59", CaptureOutcome.Saved("SNAP_20261207_235959.jpg"), late.capture())
        val nextDay = Cam(zone = TOKYO)
        nextDay.env.clock.now = OffsetDateTime.parse("2026-12-07T23:59:59Z").toInstant().toEpochMilli()
        assertEquals("IT-CAM-021 next day", CaptureOutcome.Saved("SNAP_20261208_085959.jpg"), nextDay.capture())
    }

    @Test
    fun `IT-CAM-022 同じ秒の撮影の連番`() {
        val cam = Cam()
        val contents = (1..3).map { byteArrayOf(0xFF.toByte(), 0xD8.toByte(), it.toByte()) }

        val results = contents.map { cam.capture(cam.writer(it)) }

        val expected = listOf(NAME, "SNAP_20261207_103015_1.jpg", "SNAP_20261207_103015_2.jpg")
        assertEquals("IT-CAM-022 results", expected.map { CaptureOutcome.Saved(it) }, results)
        assertEquals("IT-CAM-022 folder", expected.sorted(), cam.docs.names("A"))
        assertTrue("IT-CAM-022 no renamed leftovers", cam.docs.names("A").none { it.contains("(1)") })
        expected.forEachIndexed { i, name ->
            assertTrue("IT-CAM-022 content of $name", contents[i].contentEquals(cam.docs.find("A", name)!!.bytes))
        }
    }

    @Test
    fun `IT-CAM-023 連番の上限`() {
        val cam = Cam()
        val initial = LinkedHashMap<String, ByteArray>()
        for (n in 0 until 100) {
            initial[if (n == 0) NAME else "SNAP_20261207_103015_$n.jpg"] = byteArrayOf(n.toByte())
        }
        initial.forEach { (name, bytes) -> cam.docs.addFile("A", name, bytes) }

        val outcome = cam.capture()

        assertEquals("IT-CAM-023 outcome", failed(ErrorCode.E_CAPTURE_FAILED), outcome)
        assertEquals("IT-CAM-023 writeJpeg not called", 0, cam.writes.get())
        assertEquals("IT-CAM-023 only the 100 files", initial.keys.sorted(), cam.docs.names("A"))
        initial.forEach { (name, bytes) ->
            assertTrue("IT-CAM-023 $name unchanged", bytes.contentEquals(cam.docs.find("A", name)!!.bytes))
        }
    }

    @Test
    fun `IT-CAM-024 対象フォルダ未設定`() {
        val cam = Cam(withTarget = false)

        val outcome = cam.capture()

        assertEquals("IT-CAM-024 outcome", failed(ErrorCode.E_FOLDER_NOT_SET), outcome)
        assertEquals("IT-CAM-024 no create call", 0, cam.docs.createCalls.get())
        assertEquals("IT-CAM-024 no file", 0, cam.docs.totalFiles)
        assertEquals("IT-CAM-024 writeJpeg not called", 0, cam.writes.get())
    }

    @Test
    fun `IT-CAM-025 書き込み権限の喪失`() {
        val cam = Cam()

        cam.docs.revokeAll()
        cam.docs.grant("A", read = true, write = false)
        assertEquals("IT-CAM-025 read only", failed(ErrorCode.FOLDER_PERMISSION_LOST), cam.capture())

        cam.docs.revokeAll()
        assertEquals("IT-CAM-025 none", failed(ErrorCode.FOLDER_PERMISSION_LOST), cam.capture())

        assertEquals("IT-CAM-025 no create call", 0, cam.docs.createCalls.get())
        assertEquals("IT-CAM-025 no file", 0, cam.docs.totalFiles)
        assertEquals("IT-CAM-025 writeJpeg not called", 0, cam.writes.get())
    }

    @Test
    fun `IT-CAM-026 プロバイダの作成失敗`() {
        val cam = Cam()

        cam.docs.createFailure = SecurityException("no write")
        assertEquals("IT-CAM-026 SecurityException", failed(ErrorCode.FOLDER_PERMISSION_LOST), cam.capture())

        cam.docs.createFailure = FileNotFoundException("no folder")
        assertEquals("IT-CAM-026 FileNotFoundException", failed(ErrorCode.FOLDER_PERMISSION_LOST), cam.capture())

        cam.docs.createFailure = null
        cam.docs.createsNothing = true
        assertEquals("IT-CAM-026 null", failed(ErrorCode.E_CAPTURE_FAILED), cam.capture())

        assertEquals("IT-CAM-026 no file", 0, cam.docs.totalFiles)
        assertEquals("IT-CAM-026 writeJpeg not called", 0, cam.writes.get())
    }

    @Test
    fun `IT-CAM-027 書き込み失敗時の削除`() {
        val cam = Cam()
        val existing = byteArrayOf(9, 9, 9)
        cam.docs.addFile("A", "a.jpg", existing)
        val failAtOnce: suspend (OutputStream) -> Unit = { throw IOException("disk full") }
        val failAfterPartialWrite: suspend (OutputStream) -> Unit = { out ->
            out.write(JPEG, 0, 3)
            throw IOException("disk full")
        }

        for ((label, write) in listOf("fails at once" to failAtOnce, "fails after a partial write" to failAfterPartialWrite)) {
            val outcome = cam.capture(write)

            assertEquals("IT-CAM-027 $label outcome", failed(ErrorCode.E_CAPTURE_FAILED), outcome)
            assertEquals("IT-CAM-027 $label folder", listOf("a.jpg"), cam.docs.names("A"))
            assertTrue("IT-CAM-027 $label existing file unchanged", existing.contentEquals(cam.docs.find("A", "a.jpg")!!.bytes))
        }
        assertEquals("IT-CAM-027 streams opened", 2, cam.docs.streams.size)
        assertTrue("IT-CAM-027 streams closed", cam.docs.streams.all { it.closed })
    }

    @Test
    fun `IT-CAM-028 取消時の削除（書き込み中）`() {
        val cam = Cam()
        var outcome: CaptureOutcome? = null
        var cancelled = false

        runBlocking {
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val job =
                launch(Dispatchers.Default) {
                    outcome =
                        cam.capturer.capture { out ->
                            out.write(JPEG, 0, 2)
                            started.complete(Unit)
                            gate.await()
                        }
                }
            withTimeout(TIMEOUT_S * 1000) { started.await() }
            assertEquals("IT-CAM-028 (a) the file exists while writing", listOf(NAME), cam.docs.names("A"))
            job.cancel()
            job.join()
            cancelled = job.isCancelled
        }

        assertTrue("IT-CAM-028 (a) cancelled", cancelled)
        assertNull("IT-CAM-028 (a) no Failed is returned", outcome)
        assertEquals("IT-CAM-028 (a) no file is left", 0, cam.docs.totalFiles)
        assertTrue("IT-CAM-028 (a) stream closed", cam.docs.streams.all { it.closed })
    }

    @Test
    fun `IT-CAM-028 取消時の削除（作成中）`() {
        val cam = Cam()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        cam.docs.beforeCreate = {
            started.countDown()
            check(release.await(TIMEOUT_S, TimeUnit.SECONDS)) { "the test did not release the provider" }
        }
        var outcome: CaptureOutcome? = null
        var cancelled = false

        runBlocking {
            val job = launch(Dispatchers.Default) { outcome = cam.capturer.capture(cam.writer()) }
            assertTrue("IT-CAM-028 (b) create started", started.await(TIMEOUT_S, TimeUnit.SECONDS))
            job.cancel()
            release.countDown()
            job.join()
            cancelled = job.isCancelled
        }

        assertTrue("IT-CAM-028 (b) cancelled", cancelled)
        assertNull("IT-CAM-028 (b) no Failed is returned", outcome)
        assertEquals("IT-CAM-028 (b) no file is left", 0, cam.docs.totalFiles)
        assertEquals("IT-CAM-028 (b) writeJpeg not called", 0, cam.writes.get())
    }

    private fun deleteFails(mode: TestDocumentProvider.DeleteMode) {
        val cam = Cam()
        cam.docs.deleteMode = mode

        val outcome = cam.capture { throw IOException("disk full") }

        assertEquals("IT-CAM-029 $mode outcome", failed(ErrorCode.E_CAPTURE_FAILED), outcome)
        val warnings =
            cam.env.logs
                .at(AppLogger.Level.WARN)
                .map { it.message }
        assertTrue(
            "IT-CAM-029 $mode warning: $warnings",
            warnings.any { it.contains("could not remove $NAME") && it.contains("code=E_CAPTURE_FAILED") },
        )
    }

    @Test
    fun `IT-CAM-029 削除の失敗（false）`() = deleteFails(TestDocumentProvider.DeleteMode.RETURN_FALSE)

    @Test
    fun `IT-CAM-029 削除の失敗（SecurityException）`() = deleteFails(TestDocumentProvider.DeleteMode.THROW_SECURITY)

    @Test
    fun `IT-CAM-030 ログと撮影 ID`() {
        val cam = Cam(withTarget = false)
        val capRegex = Regex("""\[cap=([0-9a-f]{8})]""")
        val logs = cam.env.logs

        cam.capture()
        val noFolder = logs.lines.toList()
        cam.setTarget("A")
        cam.docs.grant("A")
        cam.capture()
        val saved = logs.lines.drop(noFolder.size)
        cam.capture { throw IOException("disk full") }
        val writeFailed = logs.lines.drop(noFolder.size + saved.size)

        val ids =
            listOf(noFolder, saved, writeFailed).mapIndexed { i, lines ->
                assertTrue("IT-CAM-030 capture ${i + 1} has logs", lines.isNotEmpty())
                val found = lines.map { capRegex.find(it.message)?.groupValues?.get(1) }
                assertTrue("IT-CAM-030 capture ${i + 1} every line has cap", found.all { it != null })
                assertEquals("IT-CAM-030 capture ${i + 1} one captureId", 1, found.toSet().size)
                found.first()
            }
        assertEquals("IT-CAM-030 captureIds differ", 3, ids.toSet().size)
        assertTrue("IT-CAM-030 saved INFO", saved.any { it.level == AppLogger.Level.INFO && it.message.contains("saved $NAME") })
        assertTrue("IT-CAM-030 folder error", noFolder.any { it.message.contains("code=E_FOLDER_NOT_SET") })
        assertTrue("IT-CAM-030 write error", writeFailed.any { it.message.contains("code=E_CAPTURE_FAILED") })
        assertTrue("IT-CAM-030 no URI in the log", logs.lines.none { it.message.contains("content://") })
    }

    @Test
    fun `IT-CAM-031 保存した写真を一覧が拾う`() {
        val cam = Cam()
        val existing = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 5, 6, 7)
        cam.docs.addFile("A", "a.jpg", existing)

        cam.capture()
        val listed = cam.scan()

        assertEquals("IT-CAM-031 names in display-name order", listOf(NAME, "a.jpg"), listed.map { it.displayName })
        val snap = listed.first { it.displayName == NAME }
        assertEquals("IT-CAM-031 MIME", "image/jpeg", snap.mimeType)
        assertEquals("IT-CAM-031 size", JPEG.size.toLong(), snap.sizeBytes)
    }

    @Test
    fun `IT-CAM-032 保存途中（0 バイト）の除外`() {
        val cam = Cam()
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        var duringNames: List<String> = emptyList()
        var duringExists = false
        var after: List<ScannedFile> = emptyList()

        runBlocking {
            val job =
                launch(Dispatchers.Default) {
                    cam.capturer.capture { out ->
                        started.complete(Unit)
                        gate.await()
                        out.write(JPEG)
                    }
                }
            withTimeout(TIMEOUT_S * 1000) { started.await() }
            duringExists = cam.docs.find("A", NAME) != null
            duringNames = cam.scan().map { it.displayName }
            gate.complete(Unit)
            job.join()
            after = cam.scan()
        }

        assertTrue("IT-CAM-032 the file exists while writing", duringExists)
        assertFalse("IT-CAM-032 0-byte file is not listed", duringNames.contains(NAME))
        assertEquals("IT-CAM-032 listed after writing", listOf(NAME), after.map { it.displayName })
        assertEquals("IT-CAM-032 size after writing", JPEG.size.toLong(), after.single().sizeBytes)
    }

    @Test
    fun `IT-CAM-033 次回の一括処理での処理と再送なし`() {
        val cam = Cam()
        cam.readyForBatch()

        cam.capture()
        assertEquals("IT-CAM-033 photo_record after capture", 0, count(cam, "photo_record"))
        assertEquals("IT-CAM-033 batch_run after capture", 0, count(cam, "batch_run"))
        val docId = cam.scan().single().documentId

        cam.env.run("run-1")

        val first = checkNotNull(cam.env.runRow("run-1"))
        assertEquals("IT-CAM-033 run 1 state", RunState.SUCCEEDED, first.state)
        assertEquals("IT-CAM-033 run 1 total", 1, first.total)
        assertEquals("IT-CAM-033 run 1 uploaded", 1, first.uploaded)
        assertEquals("IT-CAM-033 run 1 failed", 0, first.failed)
        assertEquals("IT-CAM-033 photo_record", 1, count(cam, "photo_record"))
        val record = checkNotNull(status(cam, docId))
        assertEquals("IT-CAM-033 record status", PhotoStatus.UPLOADED, record.status)
        assertEquals("IT-CAM-033 record document_id", docId, record.documentId)
        assertEquals("IT-CAM-033 S3 puts", 1, cam.env.putter.calls.size)

        cam.env.run("run-2")

        val second = checkNotNull(cam.env.runRow("run-2"))
        assertEquals("IT-CAM-033 run 2 total", 0, second.total)
        assertEquals("IT-CAM-033 S3 puts unchanged", 1, cam.env.putter.calls.size)
    }

    @Test
    fun `IT-CAM-034 一括処理の実行中の撮影`() {
        val cam = Cam()
        cam.docs.addFile("A", "a.jpg", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1))
        cam.docs.addFile("A", "b.jpg", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 2))
        cam.readyForBatch()
        val inFirstPhoto = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val first = AtomicBoolean(true)
        cam.env.source.onDecode = {
            if (first.getAndSet(false)) {
                inFirstPhoto.countDown()
                check(resume.await(TIMEOUT_S, TimeUnit.SECONDS)) { "the test did not resume the run" }
            }
        }

        val run = CompletableFuture.supplyAsync { cam.env.run("run-1") }
        assertTrue("IT-CAM-034 run is in the first photo", inFirstPhoto.await(TIMEOUT_S, TimeUnit.SECONDS))
        val outcome = cam.capture()
        resume.countDown()
        run.get(TIMEOUT_S, TimeUnit.SECONDS)

        assertEquals("IT-CAM-034 capture is not blocked", CaptureOutcome.Saved(NAME), outcome)
        val firstRun = checkNotNull(cam.env.runRow("run-1"))
        assertEquals("IT-CAM-034 run 1 state", RunState.SUCCEEDED, firstRun.state)
        assertEquals("IT-CAM-034 run 1 total stays 2", 2, firstRun.total)
        assertEquals("IT-CAM-034 run 1 uploaded", 2, firstRun.uploaded)

        cam.env.run("run-2")

        val secondRun = checkNotNull(cam.env.runRow("run-2"))
        assertEquals("IT-CAM-034 run 2 total is the captured photo only", 1, secondRun.total)
        assertEquals("IT-CAM-034 run 2 uploaded", 1, secondRun.uploaded)
        val docId = checkNotNull(cam.docs.find("A", NAME)).id
        assertEquals("IT-CAM-034 captured photo", PhotoStatus.UPLOADED, checkNotNull(status(cam, docId)).status)
    }

    @Test
    fun `IT-CAM-035 撮影の保存中に始まった一括処理`() {
        val cam = Cam()
        cam.docs.addFile("A", "a.jpg", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1))
        cam.readyForBatch()
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val job: Job =
            scope.launch {
                cam.capturer.capture { out ->
                    started.complete(Unit)
                    gate.await()
                    out.write(JPEG)
                }
            }
        runBlocking { withTimeout(TIMEOUT_S * 1000) { started.await() } }
        assertEquals("IT-CAM-035 the 0-byte file exists", 0, checkNotNull(cam.docs.find("A", NAME)).bytes.size)

        cam.env.run("run-1")

        val firstRun = checkNotNull(cam.env.runRow("run-1"))
        assertEquals("IT-CAM-035 run 1 total", 1, firstRun.total)
        assertEquals("IT-CAM-035 run 1 failed", 0, firstRun.failed)
        assertEquals("IT-CAM-035 only a.jpg has a record", 1, count(cam, "photo_record"))

        runBlocking {
            gate.complete(Unit)
            job.join()
        }
        scope.cancel()
        cam.env.run("run-2")

        val secondRun = checkNotNull(cam.env.runRow("run-2"))
        assertEquals("IT-CAM-035 run 2 total", 1, secondRun.total)
        val docId = checkNotNull(cam.docs.find("A", NAME)).id
        assertEquals("IT-CAM-035 captured photo", PhotoStatus.UPLOADED, checkNotNull(status(cam, docId)).status)
    }
}
