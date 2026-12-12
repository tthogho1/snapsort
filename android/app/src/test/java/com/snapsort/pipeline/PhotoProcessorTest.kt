package com.snapsort.pipeline

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.snapsort.common.ErrorCode
import com.snapsort.common.IdGenerator
import com.snapsort.data.AppDatabase
import com.snapsort.data.BatchRunEntity
import com.snapsort.data.PhotoStatus
import com.snapsort.data.RunState
import com.snapsort.inference.Classification
import com.snapsort.testutil.PipelineFakes
import com.snapsort.testutil.PipelineFakes.FakeClassifier
import com.snapsort.testutil.PipelineFakes.FakePutter
import com.snapsort.testutil.PipelineFakes.FakeSource
import com.snapsort.upload.S3KeyBuilder
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** PhotoProcessor.process (detailed-design 1-3) on an in-memory Room database. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PhotoProcessorTest {
    private lateinit var db: AppDatabase
    private val clock = PipelineFakes.FixedClock()
    private val putter = FakePutter()
    private var online = true
    private val folder = "content://tree/photos"

    private val bus = Classification("bus", 0.925f, 0.925f)
    private val nothing = Classification("unknown", null, 0.12f)

    @Before
    fun setUp() {
        db =
            Room
                .inMemoryDatabaseBuilder(
                    ApplicationProvider.getApplicationContext(),
                    AppDatabase::class.java,
                ).allowMainThreadQueries()
                .build()
        runBlocking {
            db.batchRunDao().insert(BatchRunEntity("run-1", RunState.RUNNING, startedAt = 0))
            db.batchRunDao().insert(BatchRunEntity("run-2", RunState.RUNNING, startedAt = 1))
        }
    }

    @After
    fun tearDown() = db.close()

    private fun processor(source: FakeSource = FakeSource()) =
        PhotoProcessor(
            dao = db.photoRecordDao(),
            source = source,
            keys = S3KeyBuilder(clock, IdGenerator { "3f9a1c0b-7e21-4d00-9b00-123456789abc" }),
            uploader = PipelineFakes.uploader(putter) { online },
            clock = clock,
            logger = PipelineFakes.silentLogger,
            appVersion = "1.0",
        )

    private fun ctx(
        classifier: FakeClassifier,
        runId: String = "run-1",
    ) = RunContext(runId, folder, "ap-northeast-1", "bucket", "snapsort", 0.5f, classifier)

    private fun record(name: String) = runBlocking { db.photoRecordDao().findByDoc(folder, "doc-$name")!! }

    @Test
    fun `classifies, uploads the original and records UPLOADED`() =
        runBlocking {
            val source = FakeSource()
            val outcome = processor(source).process(PipelineFakes.scanned("IMG 1.jpg"), ctx(FakeClassifier(listOf(bus))))

            assertEquals(Outcome.Uploaded(isUnknown = false), outcome)
            val t = putter.targets.single()
            assertEquals("snapsort/bus/20261205T101530_3f9a1c0b7e21_IMG_1.jpg", t.key)
            assertEquals("image/jpeg", t.contentType)
            assertEquals("bus", t.metadata["label"])
            assertEquals("0.9250", t.metadata["confidence"])
            assertEquals("yolo26n-coco@1", t.metadata["model"])
            assertEquals("2026-12-05T10:15:30+09:00", t.metadata["captured-at"])

            val r = record("IMG 1.jpg")
            assertEquals(PhotoStatus.UPLOADED, r.status)
            assertEquals("bus", r.label)
            assertEquals(t.key, r.s3Key)
            assertEquals(1, r.attemptCount)
            assertTrue("bitmap is released after inference", source.bitmaps.single().isRecycled)
        }

    @Test
    fun `unknown is uploaded under unknown with the top score as confidence`() =
        runBlocking {
            val outcome = processor().process(PipelineFakes.scanned("a.jpg"), ctx(FakeClassifier(listOf(nothing))))
            assertEquals(Outcome.Uploaded(isUnknown = true), outcome)
            assertTrue(
                putter.targets
                    .single()
                    .key
                    .startsWith("snapsort/unknown/"),
            )
            assertEquals("0.1200", putter.targets.single().metadata["confidence"])
        }

    @Test
    fun `decode failure is recorded and nothing is uploaded`() =
        runBlocking {
            val outcome =
                processor(
                    FakeSource(undecodable = setOf("bad.jpg")),
                ).process(PipelineFakes.scanned("bad.jpg"), ctx(FakeClassifier(listOf(bus))))
            assertEquals(Outcome.Failed(ErrorCode.DECODE_ERROR), outcome)
            val r = record("bad.jpg")
            assertEquals(PhotoStatus.FAILED, r.status)
            assertEquals("DECODE_ERROR", r.errorCode)
            assertNull(r.label)
            assertTrue(putter.targets.isEmpty())
        }

    @Test
    fun `inference failure is recorded and the bitmap is still released`() =
        runBlocking {
            val source = FakeSource()
            val outcome = processor(source).process(PipelineFakes.scanned("a.jpg"), ctx(FakeClassifier(listOf(bus), failOn = setOf(0))))
            assertEquals(Outcome.Failed(ErrorCode.INFERENCE_ERROR), outcome)
            assertEquals("INFERENCE_ERROR", record("a.jpg").errorCode)
            assertTrue(source.bitmaps.single().isRecycled)
        }

    @Test
    fun `offline keeps the classification for the next run`() =
        runBlocking {
            online = false
            val outcome = processor().process(PipelineFakes.scanned("a.jpg"), ctx(FakeClassifier(listOf(bus))))
            assertEquals(Outcome.Failed(ErrorCode.NETWORK_UNAVAILABLE), outcome)
            val r = record("a.jpg")
            assertEquals(PhotoStatus.FAILED, r.status)
            assertEquals("bus", r.label)
            assertEquals(0, r.attemptCount)
        }

    @Test
    fun `resend of a classified photo skips inference and reuses key and metadata`() =
        runBlocking {
            online = false
            processor().process(PipelineFakes.scanned("a.jpg"), ctx(FakeClassifier(listOf(bus))))
            val firstKey = record("a.jpg").s3Key

            online = true
            clock.now += 86_400_000L
            val source = FakeSource(capturedAt = 0L) // would give another time if decoded again
            val classifier = FakeClassifier(listOf(nothing))
            val outcome = processor(source).process(PipelineFakes.scanned("a.jpg"), ctx(classifier, runId = "run-2"))

            assertEquals(Outcome.Uploaded(isUnknown = false), outcome)
            assertEquals(0, classifier.calls)
            assertTrue(source.decoded.isEmpty())
            val t = putter.targets.single()
            assertEquals(firstKey, t.key)
            assertEquals("2026-12-05T10:15:30+09:00", t.metadata["captured-at"])
            assertEquals("0.9250", t.metadata["confidence"])
            val r = record("a.jpg")
            assertEquals(PhotoStatus.UPLOADED, r.status)
            assertEquals("run-2", r.lastRunId)
        }

    @Test
    fun `upload failure after retries is recorded with its attempts`() =
        runBlocking {
            putter.failKeysContaining = setOf("bus")
            val outcome = processor().process(PipelineFakes.scanned("a.jpg"), ctx(FakeClassifier(listOf(bus))))
            assertEquals(Outcome.Failed(ErrorCode.UPLOAD_NETWORK_ERROR), outcome)
            val r = record("a.jpg")
            assertEquals(4, r.attemptCount)
            assertTrue(r.errorMessage!!.contains("IOException"))
        }

    @Test
    fun `file removed after the scan is FILE_NOT_FOUND`() =
        runBlocking {
            val outcome =
                processor(FakeSource(missing = setOf("a.jpg"))).process(PipelineFakes.scanned("a.jpg"), ctx(FakeClassifier(listOf(bus))))
            assertEquals(Outcome.Failed(ErrorCode.FILE_NOT_FOUND), outcome)
        }

    @Test
    fun `unknown size is stored as 0 and still uploaded`() =
        runBlocking {
            val outcome = processor().process(PipelineFakes.scanned("a.jpg", size = null), ctx(FakeClassifier(listOf(bus))))
            assertEquals(Outcome.Uploaded(isUnknown = false), outcome)
            assertEquals(0L, record("a.jpg").sizeBytes)
        }
}
