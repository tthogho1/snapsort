package com.snapsort.batch

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.snapsort.common.AppException
import com.snapsort.common.ErrorCode
import com.snapsort.data.AppDatabase
import com.snapsort.data.PhotoMeta
import com.snapsort.data.RunState
import com.snapsort.data.S3Settings
import com.snapsort.data.SettingsRepository
import com.snapsort.pipeline.Outcome
import com.snapsort.pipeline.RunContext
import com.snapsort.pipeline.ScannedFile
import com.snapsort.testutil.PipelineFakes
import com.snapsort.testutil.PipelineFakes.FakeClassifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** BatchRunner.run (basic-design 4-2, detailed-design 1-2). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class BatchRunnerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var settings: SettingsRepository
    private val clock = PipelineFakes.FixedClock()
    private val folder = "content://tree/photos"

    private var files: List<ScannedFile> = emptyList()
    private var permission = true
    private var scanError: AppException? = null
    private var modelError: AppException? = null
    private val classifier = FakeClassifier(emptyList())

    /** Outcome per display name; default Uploaded(false). Records the order of processing. */
    private val outcomes = mutableMapOf<String, Outcome>()
    private val processed = mutableListOf<String>()
    private var onProcess: (String) -> Unit = {}

    private val published = mutableListOf<BatchStatus>()
    private var stopped = false
    private var bySystem = false
    private val host =
        object : RunHost {
            override val isStopped get() = stopped
            override val stoppedBySystem get() = stopped && bySystem

            override suspend fun publish(status: BatchStatus) {
                published += status
            }
        }

    @Before
    fun setUp() {
        db =
            Room
                .inMemoryDatabaseBuilder(
                    ApplicationProvider.getApplicationContext(),
                    AppDatabase::class.java,
                ).allowMainThreadQueries()
                .build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        settings =
            SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("s.preferences_pb").also { it.delete() } })
        runBlocking {
            settings.saveS3(S3Settings("ap-northeast-1", "bucket", "snapsort", "ap-northeast-1:pool", 0.4f))
            settings.saveTargetFolder(folder, "photos")
        }
    }

    @After
    fun tearDown() {
        db.close()
        scope.cancel()
    }

    private fun runner() =
        BatchRunner(
            runs = db.batchRunDao(),
            photos = db.photoRecordDao(),
            settings = settings,
            folders =
                object : FolderGateway {
                    override fun hasPermission(treeUri: String) = permission

                    override fun scan(treeUri: String): List<ScannedFile> {
                        scanError?.let { throw it }
                        return files
                    }
                },
            newClassifier = {
                modelError?.let { throw it }
                classifier
            },
            process = { file: ScannedFile, ctx: RunContext ->
                assertEquals(0.4f, ctx.threshold)
                assertEquals(folder, ctx.folderUri)
                processed += file.displayName
                onProcess(file.displayName)
                outcomes[file.displayName] ?: Outcome.Uploaded(isUnknown = false)
            },
            clock = clock,
            logger = PipelineFakes.silentLogger,
        )

    private fun run() = runBlocking { runner().run("run-1", host) }

    @Test
    fun `processes every photo and counts the outcomes`() {
        files = listOf("a.jpg", "b.jpg", "c.jpg", "d.jpg").map { PipelineFakes.scanned(it) }
        outcomes["b.jpg"] = Outcome.Uploaded(isUnknown = true)
        outcomes["c.jpg"] = Outcome.Failed(ErrorCode.UPLOAD_FORBIDDEN)

        val s = run()

        assertEquals(listOf("a.jpg", "b.jpg", "c.jpg", "d.jpg"), processed)
        assertEquals(RunState.SUCCEEDED, s.state)
        assertEquals(listOf(4, 3, 1, 1), listOf(s.total, s.uploaded, s.failed, s.unknown))
        assertEquals(4, s.processed)
        assertEquals(clock.now, s.finishedAt)
        assertNull(s.errorCode)
        assertTrue("the classifier is closed at the end", classifier.closed)
        // RUNNING with 0 total, then total known, then one per photo
        assertEquals(listOf(0, 0, 1, 2, 3, 4), published.map { it.processed })
        assertEquals(4, published.last().total)
        assertTrue(published.all { it.state == RunState.RUNNING })
    }

    @Test
    fun `already uploaded photos are skipped`() {
        files = listOf("a.jpg", "b.jpg").map { PipelineFakes.scanned(it) }
        runBlocking {
            db.batchRunDao().insert(com.snapsort.data.BatchRunEntity("old", RunState.SUCCEEDED, startedAt = 0))
            val r = db.photoRecordDao().upsertPending(PhotoMeta(folder, "doc-a.jpg", "a.jpg", "image/jpeg", 3, 0), "old", 0)
            db.photoRecordDao().markUploaded(r.id, 1, 0)
        }
        val s = run()
        assertEquals(listOf("b.jpg"), processed)
        assertEquals(1, s.total)
    }

    @Test
    fun `no photos to process is a success with total 0`() {
        val s = run()
        assertEquals(RunState.SUCCEEDED, s.state)
        assertEquals(0, s.total)
    }

    @Test
    fun `cancel stops before the next photo and keeps counts`() {
        files = listOf("a.jpg", "b.jpg", "c.jpg").map { PipelineFakes.scanned(it) }
        onProcess = { if (it == "a.jpg") stopped = true }
        val s = run()
        assertEquals(listOf("a.jpg"), processed)
        assertEquals(RunState.CANCELLED, s.state)
        assertEquals(1, s.uploaded)
        assertEquals(3, s.total)
    }

    @Test
    fun `incomplete settings fail the run`() {
        val empty =
            SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("e.preferences_pb").also { it.delete() } })
        settings = empty
        val s = run()
        assertEquals(RunState.FAILED, s.state)
        assertEquals("SETTINGS_INCOMPLETE", s.errorCode)
        assertTrue(processed.isEmpty())
    }

    @Test
    fun `lost folder permission fails the run before loading the model`() {
        permission = false
        modelError = AppException(ErrorCode.MODEL_INVALID, "should not be loaded")
        val s = run()
        assertEquals("FOLDER_PERMISSION_LOST", s.errorCode)
    }

    @Test
    fun `model failure fails the run as MODEL_INVALID`() {
        modelError = AppException(ErrorCode.MODEL_INVALID, "bad model")
        val s = run()
        assertEquals(RunState.FAILED, s.state)
        assertEquals("MODEL_INVALID", s.errorCode)
    }

    @Test
    fun `folder gone during the scan fails the run and closes the classifier`() {
        scanError = AppException(ErrorCode.FOLDER_PERMISSION_LOST, "gone")
        val s = run()
        assertEquals("FOLDER_PERMISSION_LOST", s.errorCode)
        assertTrue(classifier.closed)
    }

    @Test
    fun `run record is created if the scheduler has not written it`() {
        val s = run()
        assertEquals("run-1", s.runId)
        assertEquals(RunState.SUCCEEDED, runBlocking { db.batchRunDao().findById("run-1") }!!.state)
    }

    @Test
    fun `run started by the scheduler keeps its start time`() {
        runBlocking { db.batchRunDao().insert(com.snapsort.data.BatchRunEntity("run-1", RunState.QUEUED, startedAt = 42)) }
        assertEquals(42L, run().startedAt)
    }

    @Test
    fun `cancel after the last photo is still a success`() {
        files = listOf("a.jpg", "b.jpg").map { PipelineFakes.scanned(it) }
        onProcess = { if (it == "b.jpg") stopped = true }
        val s = run()
        assertEquals(RunState.SUCCEEDED, s.state)
        assertEquals(2, s.uploaded)
    }

    @Test
    fun `a system stop leaves the run open for WorkManager to resume`() {
        files = listOf("a.jpg", "b.jpg", "c.jpg").map { PipelineFakes.scanned(it) }
        bySystem = true
        onProcess = { if (it == "a.jpg") stopped = true }
        run()
        val row = runBlocking { db.batchRunDao().findById("run-1") }!!
        assertEquals(RunState.RUNNING, row.state)
        assertNull(row.finishedAt)
        assertEquals(1, row.uploaded)
    }

    @Test
    fun `a resumed run counts this attempt from zero and reopens the row`() {
        // An earlier attempt uploaded 6 of 10 and was closed (finished_at set) before the rerun.
        val dao = db.batchRunDao()
        runBlocking {
            dao.insert(com.snapsort.data.BatchRunEntity("run-1", RunState.QUEUED, startedAt = 42))
            dao.updateCounts("run-1", total = 10, uploaded = 6, failed = 0, unknown = 1)
            dao.finish("run-1", RunState.CANCELLED, null, 99)
        }
        files = listOf("g.jpg", "h.jpg", "i.jpg", "j.jpg").map { PipelineFakes.scanned(it) }
        var seenDuringRun: com.snapsort.data.BatchRunEntity? = null
        onProcess = { if (seenDuringRun == null) seenDuringRun = runBlocking { dao.findById("run-1") } }

        val s = run()

        assertEquals(RunState.RUNNING, seenDuringRun!!.state)
        assertNull(seenDuringRun!!.finishedAt)
        assertEquals(RunState.SUCCEEDED, s.state)
        assertEquals(4, s.total)
        assertEquals(4, s.uploaded)
        assertEquals(0, s.unknown)
        assertEquals(42L, s.startedAt)
    }
}
