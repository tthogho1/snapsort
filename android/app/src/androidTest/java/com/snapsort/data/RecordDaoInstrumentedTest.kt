package com.snapsort.data

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.snapsort.common.ErrorCode
import com.snapsort.testutil.TestSupport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Room DAOs on a real SQLite (detailed-design 4-1). In-memory database, so nothing persists between tests. */
@RunWith(AndroidJUnit4::class)
class RecordDaoInstrumentedTest {
    private lateinit var db: AppDatabase
    private lateinit var runs: BatchRunDao
    private lateinit var photos: PhotoRecordDao

    private val folder = "content://tree/photos"

    private fun meta(doc: String) = PhotoMeta(folder, doc, "$doc.jpg", "image/jpeg", 1234, 1_000)

    private fun run(
        id: String,
        startedAt: Long,
    ) = BatchRunEntity(runId = id, state = RunState.QUEUED, startedAt = startedAt)

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(TestSupport.target, AppDatabase::class.java).build()
        runs = db.batchRunDao()
        photos = db.photoRecordDao()
        runBlocking {
            runs.insert(run("run-1", 100))
            runs.insert(run("run-2", 200))
        }
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun upsertPending_creates_a_pending_record() =
        runBlocking {
            val r = photos.upsertPending(meta("doc1"), "run-1", 500)
            assertEquals(PhotoStatus.PENDING, r.status)
            assertEquals("doc1.jpg", r.displayName)
            assertEquals("run-1", r.lastRunId)
            assertEquals(500, r.createdAt)
            assertEquals(0, r.attemptCount)
            assertFalse(r.isClassified)
        }

    @Test
    fun upsertPending_reuses_a_failed_record_keeping_its_classification() =
        runBlocking {
            val first = photos.upsertPending(meta("doc1"), "run-1", 500)
            photos.saveClassification(first.id, "bus", 0.9f, 400, "yolo26n-coco@1", "snapsort/bus/k.jpg", 510)
            photos.markFailed(first.id, ErrorCode.NETWORK_UNAVAILABLE, "offline", 1, 520)

            val again = photos.upsertPending(meta("doc1"), "run-2", 900)
            assertEquals(first.id, again.id)
            assertEquals(PhotoStatus.PENDING, again.status)
            assertEquals("run-2", again.lastRunId)
            assertEquals(900, again.updatedAt)
            assertEquals(500, again.createdAt)
            assertTrue(again.isClassified)
            assertEquals("snapsort/bus/k.jpg", again.s3Key)
            assertEquals(400L, again.capturedAt)
            assertEquals(1, again.attemptCount)
        }

    @Test
    fun mark_uploaded_clears_error_and_adds_attempts() =
        runBlocking {
            val r = photos.upsertPending(meta("doc1"), "run-1", 500)
            photos.markFailed(r.id, ErrorCode.UPLOAD_SERVER_ERROR, "503", 4, 510)
            photos.markUploaded(r.id, 1, 520)

            val done = photos.findById(r.id)!!
            assertEquals(PhotoStatus.UPLOADED, done.status)
            assertNull(done.errorCode)
            assertNull(done.errorMessage)
            assertEquals(5, done.attemptCount)
            assertEquals(listOf("doc1"), photos.findUploadedDocIds(folder))
        }

    @Test
    fun mark_failed_truncates_the_message_to_500_chars() =
        runBlocking {
            val r = photos.upsertPending(meta("doc1"), "run-1", 500)
            photos.markFailed(r.id, ErrorCode.DECODE_ERROR, "x".repeat(800), 0, 510)
            val failed = photos.findById(r.id)!!
            assertEquals(PhotoStatus.FAILED, failed.status)
            assertEquals("DECODE_ERROR", failed.errorCode)
            assertEquals(500, failed.errorMessage!!.length)
        }

    @Test
    fun uploaded_ids_are_per_folder_and_exclude_other_states() =
        runBlocking {
            val a = photos.upsertPending(meta("a"), "run-1", 1)
            photos.upsertPending(meta("b"), "run-1", 1)
            val c = photos.upsertPending(meta("c").copy(folderUri = "content://tree/other"), "run-1", 1)
            photos.markUploaded(a.id, 1, 2)
            photos.markUploaded(c.id, 1, 2)
            assertEquals(listOf("a"), photos.findUploadedDocIds(folder))
        }

    @Test
    fun same_document_in_two_folders_is_two_records() =
        runBlocking {
            val a = photos.upsertPending(meta("x"), "run-1", 1)
            val b = photos.upsertPending(meta("x").copy(folderUri = "content://tree/other"), "run-1", 1)
            assertNotEquals(a.id, b.id)
        }

    @Test
    fun latest_run_and_counts() =
        runBlocking {
            assertEquals("run-2", runs.latest()!!.runId)
            runs.updateState("run-2", RunState.RUNNING)
            runs.updateCounts("run-2", total = 10, uploaded = 6, failed = 2, unknown = 1)
            runs.finish("run-2", RunState.SUCCEEDED, null, 999)

            val r = runs.findById("run-2")!!
            assertEquals(RunState.SUCCEEDED, r.state)
            assertEquals(10, r.total)
            assertEquals(8, r.processed)
            assertEquals(1, r.unknownCount)
            assertEquals(999L, r.finishedAt)
            assertNull(r.errorCode)
        }

    @Test
    fun observe_latest_emits_the_final_state_written_after_cancel() =
        runBlocking {
            val final = async(Dispatchers.IO) { runs.observeLatest().filterNotNull().first { !it.state.isActive } }
            runs.updateState("run-2", RunState.RUNNING)
            runs.updateCounts("run-2", total = 3, uploaded = 1, failed = 0, unknown = 0)
            runs.finish("run-2", RunState.CANCELLED, null, 500)

            val r = withTimeout(5_000) { final.await() }
            assertEquals("run-2", r.runId)
            assertEquals(RunState.CANCELLED, r.state)
            assertEquals(1, r.uploaded)
        }

    @Test
    fun finish_records_the_error_code() =
        runBlocking {
            runs.finish("run-1", RunState.FAILED, ErrorCode.FOLDER_PERMISSION_LOST, 300)
            assertEquals("FOLDER_PERMISSION_LOST", runs.findById("run-1")!!.errorCode)
        }

    @Test
    fun finish_rejects_an_active_state() =
        runBlocking {
            try {
                runs.finish("run-1", RunState.RUNNING, null, 300)
                fail("expected IllegalArgumentException")
            } catch (expected: IllegalArgumentException) {
            }
        }

    @Test
    fun prune_keeps_the_newest_runs_and_detaches_records() =
        runBlocking {
            runs.insert(run("run-3", 300))
            val r = photos.upsertPending(meta("doc1"), "run-1", 1)

            assertEquals(1, runs.pruneKeepingLatest(2))
            assertNull(runs.findById("run-1"))
            assertEquals("run-3", runs.latest()!!.runId)
            assertNull("photo_record.last_run_id is SET NULL", photos.findById(r.id)!!.lastRunId)
        }

    @Test
    fun record_with_unknown_run_is_rejected_by_the_foreign_key() =
        runBlocking {
            try {
                photos.upsertPending(meta("doc1"), "no-such-run", 1)
                fail("expected a foreign key violation")
            } catch (expected: SQLiteConstraintException) {
            }
        }
}
