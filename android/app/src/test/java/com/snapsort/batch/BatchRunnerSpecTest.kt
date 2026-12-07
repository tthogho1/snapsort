package com.snapsort.batch

import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.snapsort.common.AppException
import com.snapsort.common.AppLogger
import com.snapsort.common.ErrorCode
import com.snapsort.data.AppDatabase
import com.snapsort.data.BatchRunEntity
import com.snapsort.data.PhotoMeta
import com.snapsort.data.RunState
import com.snapsort.data.Settings
import com.snapsort.data.SettingsRepository
import com.snapsort.inference.Classification
import com.snapsort.inference.PhotoClassifier
import com.snapsort.pipeline.Outcome
import com.snapsort.pipeline.RunContext
import com.snapsort.pipeline.ScannedFile
import com.snapsort.testutil.PipelineFakes
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.unmockkAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/** docs/tests/unit/batch-runner.md: BatchRunner.run on an in-memory Room database with fake gateways. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class BatchRunnerSpecTest {
    private val folder = "content://tree/photos"
    private val envs = mutableListOf<Env>()

    @After
    fun tearDown() {
        envs.forEach { it.db.close() }
        unmockkAll()
    }

    private fun scanned(i: Int) = ScannedFile("d$i", Uri.parse("$folder/document/d$i"), "$i.jpg", "image/jpeg", 3L, 0L)

    private fun full() =
        Settings(
            targetFolderUri = folder,
            awsRegion = "ap-northeast-1",
            bucket = "snapsort-photos",
            basePrefix = "snapsort",
            identityPoolId = "ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef",
            confidenceThreshold = 0.5f,
        )

    private class CountingClassifier : PhotoClassifier {
        var closes = 0
        override val modelName = "yolo26n-coco@1"

        override fun classify(
            bitmap: Bitmap,
            threshold: Float,
        ): Classification = throw UnsupportedOperationException("not used: process is faked")

        override fun close() {
            closes++
        }
    }

    private inner class Env(
        var cfg: Settings = full(),
        n: Int = 0,
    ) {
        val db: AppDatabase =
            Room
                .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        val clock = PipelineFakes.FixedClock(1_000L)
        var files: List<ScannedFile> = (1..n).map(::scanned)
        var permission = true
        var scanError: Throwable? = null
        var modelError: Throwable? = null
        var processError: Exception? = null
        val classifiers = mutableListOf<CountingClassifier>()
        val outcomes = mutableMapOf<String, Outcome>()
        val processed = CopyOnWriteArrayList<String>()
        val ctxs = CopyOnWriteArrayList<RunContext>()
        var onProcess: suspend (String) -> Unit = {}
        val published = CopyOnWriteArrayList<BatchStatus>()
        val logs = CopyOnWriteArrayList<Triple<AppLogger.Level, String, Throwable?>>()
        var permissionCalls = 0
        var scanCalls = 0

        @Volatile var stopped = false

        @Volatile var bySystem = false

        init {
            envs += this
        }

        private val settings = mockk<SettingsRepository>().also { s -> coEvery { s.current() } answers { cfg } }

        val host =
            object : RunHost {
                override val isStopped get() = stopped
                override val stoppedBySystem get() = bySystem

                override suspend fun publish(status: BatchStatus) {
                    published += status
                }
            }

        val runner =
            BatchRunner(
                runs = db.batchRunDao(),
                photos = db.photoRecordDao(),
                settings = settings,
                folders =
                    object : FolderGateway {
                        override fun hasPermission(treeUri: String): Boolean {
                            permissionCalls++
                            return permission
                        }

                        override fun scan(treeUri: String): List<ScannedFile> {
                            scanCalls++
                            scanError?.let { throw it }
                            return files
                        }
                    },
                newClassifier = {
                    modelError?.let { throw it }
                    CountingClassifier().also { classifiers += it }
                },
                process = { f: ScannedFile, ctx: RunContext ->
                    ctxs += ctx
                    processed += f.documentId
                    clock.now += 1_000L
                    onProcess(f.documentId)
                    processError?.let { throw it }
                    outcomes[f.documentId] ?: Outcome.Uploaded(isUnknown = false)
                },
                clock = clock,
                logger =
                    AppLogger(
                        clock = clock,
                        sink = { level, _, message, error -> logs += Triple(level, message, error) },
                        debugEnabled = false,
                    ),
            )

        fun run(): BatchStatus = runBlocking { runner.run("run-1", host) }

        fun row(): BatchRunEntity = runBlocking { db.batchRunDao().findById("run-1") }!!

        fun closes() = classifiers.sumOf { it.closes }

        /** Seeds a photo record in [folderUri]; [uploaded] marks it UPLOADED, [failed] marks it FAILED. */
        fun seed(
            folderUri: String,
            docId: String,
            uploaded: Boolean = false,
            failed: Boolean = false,
        ) = runBlocking {
            db.batchRunDao().insertIfAbsent(BatchRunEntity("seed", RunState.SUCCEEDED, startedAt = 0))
            val r = db.photoRecordDao().upsertPending(PhotoMeta(folderUri, docId, "$docId.jpg", "image/jpeg", 3, 0), "seed", 0)
            if (uploaded) db.photoRecordDao().markUploaded(r.id, 1, 0)
            if (failed) db.photoRecordDao().markFailed(r.id, ErrorCode.UPLOAD_FORBIDDEN, "x", 1, 0)
        }
    }

    @Test
    fun `UT-RUN-001 すべての写真を処理して件数を集計し SUCCEEDED で終える`() {
        val e = Env(n = 5)
        e.outcomes["d2"] = Outcome.Uploaded(isUnknown = true)
        e.outcomes["d3"] = Outcome.Failed(ErrorCode.UPLOAD_FORBIDDEN)
        e.outcomes["d5"] = Outcome.Uploaded(isUnknown = true)
        val s = e.run()
        val row = e.row()
        for (st in listOf(s, BatchStatusMapper.fromEntity(row))) {
            assertEquals("UT-RUN-001", RunState.SUCCEEDED, st.state)
            assertEquals("UT-RUN-001 total", 5, st.total)
            assertEquals("UT-RUN-001 uploaded", 4, st.uploaded)
            assertEquals("UT-RUN-001 failed", 1, st.failed)
            assertEquals("UT-RUN-001 unknown", 2, st.unknown)
            assertEquals("UT-RUN-001 processed", 5, st.processed)
            assertNotNull("UT-RUN-001 finishedAt", st.finishedAt)
            assertNull("UT-RUN-001 errorCode", st.errorCode)
            assertTrue("UT-RUN-001 unknown within uploaded", st.unknown <= st.uploaded)
        }
        assertEquals("UT-RUN-001 order", listOf("d1", "d2", "d3", "d4", "d5"), e.processed.toList())
        assertEquals("UT-RUN-001 classifier created once", 1, e.classifiers.size)
        assertEquals("UT-RUN-001 classifier closed", 1, e.closes())
    }

    @Test
    fun `UT-RUN-002 送信済みの写真は対象から外す`() {
        val e = Env(n = 5)
        e.seed(folder, "d1", uploaded = true)
        e.seed(folder, "d2", failed = true)
        e.seed(folder, "d3")
        e.seed("content://tree/other", "d4", uploaded = true)
        val s = e.run()
        assertEquals("UT-RUN-002", listOf("d2", "d3", "d4", "d5"), e.processed.toList())
        assertEquals("UT-RUN-002 total", 4, s.total)
    }

    @Test
    fun `UT-RUN-003 対象の写真がなければ total 0 で SUCCEEDED`() {
        val empty = Env(n = 0)
        val b = Env(n = 3).also { env -> (1..3).forEach { env.seed(folder, "d$it", uploaded = true) } }
        for ((label, e) in listOf("A" to empty, "B" to b)) {
            val s = e.run()
            assertEquals("UT-RUN-003 $label", RunState.SUCCEEDED, s.state)
            assertEquals("UT-RUN-003 $label", listOf(0, 0, 0, 0), listOf(s.total, s.uploaded, s.failed, s.unknown))
            assertTrue("UT-RUN-003 $label process not called", e.processed.isEmpty())
            assertEquals("UT-RUN-003 $label created", 1, e.classifiers.size)
            assertEquals("UT-RUN-003 $label closed", 1, e.closes())
        }
    }

    @Test
    fun `UT-RUN-004 開始時にまず RUNNING を発行し total 確定後にもう一度発行する`() {
        val e = Env(n = 3)
        val uploadedInDb = mutableListOf<Int>()
        e.onProcess = { uploadedInDb += e.row().uploaded }
        val s = e.run()
        assertEquals("UT-RUN-004 states", true, e.published.all { it.state == RunState.RUNNING })
        assertEquals("UT-RUN-004 totals", listOf(0, 3, 3, 3, 3), e.published.map { it.total })
        assertEquals("UT-RUN-004 uploaded", listOf(0, 0, 1, 2, 3), e.published.map { it.uploaded })
        assertEquals("UT-RUN-004 final is not published", RunState.SUCCEEDED, s.state)
        assertEquals("UT-RUN-004 counts saved per photo", listOf(0, 1, 2), uploadedInDb)
        assertEquals("UT-RUN-004 total saved before first photo", 3, e.row().total)
    }

    @Test
    fun `UT-RUN-005 実行記録がなければ作り あれば開始時刻を保つ`() {
        val a = Env(n = 1)
        var aState: RunState? = null
        a.onProcess = { aState = a.row().state }
        val sa = a.run()
        assertEquals("UT-RUN-005 A startedAt", 1_000L, sa.startedAt)
        assertEquals("UT-RUN-005 A running", RunState.RUNNING, aState)
        assertEquals("UT-RUN-005 A", RunState.SUCCEEDED, sa.state)

        val b = Env(n = 1)
        runBlocking { b.db.batchRunDao().insert(BatchRunEntity("run-1", RunState.QUEUED, startedAt = 500)) }
        var bState: RunState? = null
        b.onProcess = { bState = b.row().state }
        val sb = b.run()
        assertEquals("UT-RUN-005 B startedAt", 500L, sb.startedAt)
        assertEquals("UT-RUN-005 B running", RunState.RUNNING, bState)
        assertEquals("UT-RUN-005 B", RunState.SUCCEEDED, sb.state)
    }

    @Test
    fun `UT-RUN-006 利用者の中断は次の写真の前で止まり CANCELLED になる`() {
        val e = Env(n = 5)
        e.onProcess = { if (it == "d3") e.stopped = true }
        val s = e.run()
        assertEquals("UT-RUN-006 process count", 3, e.processed.size)
        assertEquals("UT-RUN-006 state", RunState.CANCELLED, s.state)
        assertEquals("UT-RUN-006", listOf(5, 3, 0), listOf(s.total, s.uploaded, s.failed))
        assertNotNull("UT-RUN-006 finishedAt", s.finishedAt)
        assertNull("UT-RUN-006 errorCode", s.errorCode)
        assertEquals("UT-RUN-006 saved", 3, e.row().uploaded)
        assertEquals("UT-RUN-006 no publish after the stop", 2, e.published.last().uploaded)
        assertEquals("UT-RUN-006 closed", 1, e.closes())
    }

    @Test
    fun `UT-RUN-007 最後の 1 枚の後に取り消しが届いても SUCCEEDED`() {
        val e = Env(n = 3)
        e.onProcess = { if (it == "d3") e.stopped = true }
        val s = e.run()
        assertEquals("UT-RUN-007 process count", 3, e.processed.size)
        assertEquals("UT-RUN-007", RunState.SUCCEEDED, s.state)
        assertEquals("UT-RUN-007", s.total, s.processed)
        assertEquals("UT-RUN-007", 3, s.processed)
        assertNotNull("UT-RUN-007 finishedAt", s.finishedAt)
    }

    @Test
    fun `UT-RUN-008 最初の写真の前に取り消されていれば 0 枚処理で CANCELLED`() {
        val a = Env(n = 3).also { it.stopped = true }
        val sa = a.run()
        assertTrue("UT-RUN-008 A process", a.processed.isEmpty())
        assertEquals("UT-RUN-008 A", RunState.CANCELLED, sa.state)
        assertEquals("UT-RUN-008 A", listOf(3, 0), listOf(sa.total, sa.processed))

        val b = Env(n = 0).also { it.stopped = true }
        val sb = b.run()
        assertEquals("UT-RUN-008 B", RunState.SUCCEEDED, sb.state)
        assertEquals("UT-RUN-008 B", 0, sb.total)
    }

    @Test
    fun `UT-RUN-009 システムによる停止は実行記録を RUNNING のまま残す`() {
        val e = Env(n = 5)
        e.onProcess = {
            if (it == "d2") {
                e.stopped = true
                e.bySystem = true
            }
        }
        val s = e.run()
        assertEquals("UT-RUN-009 process count", 2, e.processed.size)
        val row = e.row()
        assertEquals("UT-RUN-009 row state", RunState.RUNNING, row.state)
        assertNull("UT-RUN-009 finishedAt", row.finishedAt)
        assertNull("UT-RUN-009 errorCode", row.errorCode)
        assertEquals("UT-RUN-009", listOf(5, 2), listOf(row.total, row.uploaded))
        assertEquals("UT-RUN-009 returned state", RunState.RUNNING, s.state)
        assertEquals("UT-RUN-009 closed", 1, e.closes())
        assertEquals(
            "UT-RUN-009 WARN",
            1,
            e.logs.count { it.first == AppLogger.Level.WARN && it.second.contains("stopped by the system") },
        )
    }

    @Test
    fun `UT-RUN-010 システムによる停止後の再実行は件数を 0 から数え直す`() {
        val e = Env(n = 5)
        e.onProcess = {
            if (it == "d2") {
                e.stopped = true
                e.bySystem = true
            }
        }
        e.run()
        runBlocking {
            e.db.batchRunDao().updateCounts("run-1", 5, 2, 1, 1)
            e.db.batchRunDao().finish("run-1", RunState.FAILED, ErrorCode.E_UNEXPECTED, 99)
        }
        e.seed(folder, "d1", uploaded = true)
        e.seed(folder, "d2", uploaded = true)

        e.stopped = false
        e.bySystem = false
        e.onProcess = {}
        e.processed.clear()
        e.published.clear()
        val s = e.run()

        assertEquals("UT-RUN-010 remaining", listOf("d3", "d4", "d5"), e.processed.toList())
        val first = e.published[0]
        assertEquals("UT-RUN-010 first publish state", RunState.RUNNING, first.state)
        assertNull("UT-RUN-010 first finishedAt", first.finishedAt)
        assertNull("UT-RUN-010 first errorCode", first.errorCode)
        val second = e.published[1]
        assertEquals("UT-RUN-010 second publish", listOf(3, 0, 0, 0), listOf(second.total, second.uploaded, second.failed, second.unknown))
        assertEquals("UT-RUN-010 final", RunState.SUCCEEDED, s.state)
        assertEquals("UT-RUN-010 final", listOf(3, 3), listOf(s.total, s.uploaded))
        assertEquals("UT-RUN-010 startedAt", 1_000L, s.startedAt)
    }

    @Test
    fun `UT-RUN-011 システムによる停止中に CancellationException が起きても記録は閉じない`() {
        val e = Env(n = 3)
        e.stopped = true
        e.bySystem = true
        e.scanError = CancellationException("stopped")
        assertThrows(CancellationException::class.java) { e.run() }
        val row = e.row()
        assertEquals("UT-RUN-011", RunState.RUNNING, row.state)
        assertNull("UT-RUN-011 finishedAt", row.finishedAt)
        assertEquals("UT-RUN-011 closed", 1, e.closes())
    }

    @Test
    fun `UT-RUN-012 利用者の中断でコルーチンがキャンセルされたら CANCELLED で確定して再送出する`() {
        val e = Env(n = 3)
        e.scanError = CancellationException("cancelled")
        assertThrows(CancellationException::class.java) { e.run() }
        val row = e.row()
        assertEquals("UT-RUN-012", RunState.CANCELLED, row.state)
        assertNotNull("UT-RUN-012 finishedAt", row.finishedAt)
        assertNull("UT-RUN-012 errorCode", row.errorCode)
    }

    @Test
    fun `UT-RUN-013 処理中の 1 枚はキャンセルされても最後まで処理して件数を保存する`() {
        val e = Env(n = 4)
        var job: Job? = null
        e.onProcess = {
            if (it == "d2") {
                job!!.cancel()
                e.stopped = true
                delay(20)
            }
        }
        runBlocking {
            job = launch { e.runner.run("run-1", e.host) }
            job!!.join()
        }
        assertEquals("UT-RUN-013 stops after the second", listOf("d1", "d2"), e.processed.toList())
        assertEquals("UT-RUN-013 second counted", 2, e.row().uploaded)
    }

    @Test
    fun `UT-RUN-014 設定が不足していれば SETTINGS_INCOMPLETE で FAILED`() {
        val base = full()
        val variants =
            listOf(
                base.copy(targetFolderUri = null),
                base.copy(awsRegion = null),
                base.copy(bucket = null),
                base.copy(basePrefix = null),
                base.copy(identityPoolId = null),
                Settings(),
            )
        for ((i, cfg) in variants.withIndex()) {
            val e = Env(cfg = cfg, n = 2)
            val s = e.run()
            assertEquals("UT-RUN-014 #$i", RunState.FAILED, s.state)
            assertEquals("UT-RUN-014 #$i", "SETTINGS_INCOMPLETE", s.errorCode)
            assertNotNull("UT-RUN-014 #$i finishedAt", s.finishedAt)
            assertEquals(
                "UT-RUN-014 #$i calls",
                listOf(0, 0, 0, 0),
                listOf(e.permissionCalls, e.classifiers.size, e.scanCalls, e.processed.size),
            )
            assertEquals("UT-RUN-014 #$i WARN", 1, e.logs.count { it.first == AppLogger.Level.WARN })
            assertEquals("UT-RUN-014 #$i no ERROR", 0, e.logs.count { it.first == AppLogger.Level.ERROR })
        }
    }

    @Test
    fun `UT-RUN-015 フォルダの権限がなければモデルを読む前に FOLDER_PERMISSION_LOST で FAILED`() {
        val e = Env(n = 2)
        e.permission = false
        val s = e.run()
        assertEquals("UT-RUN-015", RunState.FAILED, s.state)
        assertEquals("UT-RUN-015", "FOLDER_PERMISSION_LOST", s.errorCode)
        assertEquals("UT-RUN-015 calls", listOf(0, 0, 0), listOf(e.classifiers.size, e.scanCalls, e.processed.size))
        val errors = e.logs.filter { it.first == AppLogger.Level.ERROR }
        assertEquals("UT-RUN-015 ERROR log", 1, errors.size)
        assertTrue("UT-RUN-015 code in log", errors.single().second.contains("code=FOLDER_PERMISSION_LOST"))
    }

    @Test
    fun `UT-RUN-016 モデルを読み込めなければ MODEL_INVALID で FAILED`() {
        for (error in listOf(AppException(ErrorCode.MODEL_INVALID, "bad model"), AppException(ErrorCode.INFERENCE_ERROR, "x"))) {
            val e = Env(n = 2)
            e.modelError = error
            val s = e.run()
            assertEquals("UT-RUN-016 ${error.message}", RunState.FAILED, s.state)
            assertEquals("UT-RUN-016 ${error.message}", "MODEL_INVALID", s.errorCode)
            assertEquals("UT-RUN-016 calls", listOf(0, 0), listOf(e.scanCalls, e.processed.size))
            assertTrue(
                "UT-RUN-016 model message in the ERROR log",
                e.logs.any { it.first == AppLogger.Level.ERROR && it.second.contains(error.message!!) },
            )
        }
    }

    @Test
    fun `UT-RUN-017 スキャンでフォルダが読めなければそのコードで FAILED にし 分類器を閉じる`() {
        val e = Env(n = 2)
        e.scanError = AppException(ErrorCode.FOLDER_PERMISSION_LOST, "gone")
        val s = e.run()
        assertEquals("UT-RUN-017", RunState.FAILED, s.state)
        assertEquals("UT-RUN-017", "FOLDER_PERMISSION_LOST", s.errorCode)
        assertEquals("UT-RUN-017 closed once", 1, e.closes())
    }

    @Test
    fun `UT-RUN-018 想定外の例外は E_UNEXPECTED で FAILED にする`() {
        val a = Env(n = 2).also { it.modelError = RuntimeException("boom") }
        val b = Env(n = 2).also { it.scanError = IllegalStateException("scan") }
        val c = Env(n = 2).also { it.processError = RuntimeException("process") }
        for ((label, e) in listOf("A" to a, "B" to b, "C" to c)) {
            val s = e.run()
            assertEquals("UT-RUN-018 $label", RunState.FAILED, s.state)
            assertEquals("UT-RUN-018 $label", "E_UNEXPECTED", s.errorCode)
            val errors = e.logs.filter { it.first == AppLogger.Level.ERROR }
            assertEquals("UT-RUN-018 $label ERROR log", 1, errors.size)
            assertNotNull("UT-RUN-018 $label exception attached", errors.single().third)
        }
        assertEquals("UT-RUN-018 B closed", 1, b.closes())
        assertEquals("UT-RUN-018 C closed", 1, c.closes())
    }

    @Test
    fun `UT-RUN-019 1 枚の失敗では処理を止めない`() {
        val e = Env(n = 3)
        e.outcomes["d1"] = Outcome.Failed(ErrorCode.UPLOAD_FORBIDDEN)
        e.outcomes["d2"] = Outcome.Failed(ErrorCode.UPLOAD_NETWORK_ERROR)
        e.outcomes["d3"] = Outcome.Uploaded(isUnknown = true)
        val s = e.run()
        assertEquals("UT-RUN-019", RunState.SUCCEEDED, s.state)
        assertEquals("UT-RUN-019", listOf(2, 1, 1, 3), listOf(s.failed, s.uploaded, s.unknown, s.processed))
    }

    @Test
    fun `UT-RUN-020 process に渡す RunContext は実行の設定と分類器`() {
        for (threshold in listOf(0.5f, 0.1f, 0.95f)) {
            val e = Env(cfg = full().copy(confidenceThreshold = threshold), n = 3)
            e.run()
            assertEquals("UT-RUN-020 contexts", 3, e.ctxs.size)
            for (ctx in e.ctxs) {
                assertEquals("UT-RUN-020 runId", "run-1", ctx.runId)
                assertEquals("UT-RUN-020 folder", folder, ctx.folderUri)
                assertEquals("UT-RUN-020 region", "ap-northeast-1", ctx.region)
                assertEquals("UT-RUN-020 bucket", "snapsort-photos", ctx.bucket)
                assertEquals("UT-RUN-020 prefix", "snapsort", ctx.basePrefix)
                assertEquals("UT-RUN-020 threshold", threshold, ctx.threshold, 0f)
                assertSame("UT-RUN-020 same classifier", e.classifiers.single(), ctx.classifier)
            }
            assertEquals("UT-RUN-020 created once", 1, e.classifiers.size)
        }
    }

    @Test
    fun `UT-RUN-021 分類器はどの終わり方でも閉じる`() {
        val success = Env(n = 2)
        val userStop = Env(n = 3).also { env -> env.onProcess = { if (it == "d1") env.stopped = true } }
        val systemStop =
            Env(n = 3).also { env ->
                env.onProcess = {
                    env.stopped = true
                    env.bySystem = true
                }
            }
        val processFails = Env(n = 2).also { it.processError = RuntimeException("x") }
        for ((label, e) in listOf("success" to success, "user" to userStop, "system" to systemStop, "process" to processFails)) {
            e.run()
            assertEquals("UT-RUN-021 $label created", 1, e.classifiers.size)
            assertEquals("UT-RUN-021 $label closed once", 1, e.closes())
        }
        val incomplete = Env(cfg = Settings(), n = 1).also { it.run() }
        val noPermission = Env(n = 1).also { it.permission = false }.also { it.run() }
        assertEquals("UT-RUN-021 incomplete", 0, incomplete.classifiers.size)
        assertEquals("UT-RUN-021 no permission", 0, noPermission.classifiers.size)
    }

    @Test
    fun `UT-RUN-022 戻り値は確定後の実行記録と一致する`() {
        val e = Env(n = 5)
        e.outcomes["d2"] = Outcome.Uploaded(isUnknown = true)
        e.outcomes["d3"] = Outcome.Failed(ErrorCode.UPLOAD_FORBIDDEN)
        e.outcomes["d5"] = Outcome.Uploaded(isUnknown = true)
        val s = e.run()
        assertEquals("UT-RUN-022 equals the saved row", BatchStatusMapper.fromEntity(e.row()), s)
        assertEquals("UT-RUN-022 finishedAt", e.clock.now, s.finishedAt)
        val infos = e.logs.filter { it.first == AppLogger.Level.INFO }.map { it.second }
        assertTrue(
            "UT-RUN-022 INFO summary: $infos",
            infos.any { it.contains("SUCCEEDED") && it.contains("total=5 uploaded=4 failed=1 unknown=2") },
        )
    }
}
