package com.snapsort.pipeline

import android.graphics.Bitmap
import android.net.Uri
import com.snapsort.common.AppException
import com.snapsort.common.AppLogger
import com.snapsort.common.Clock
import com.snapsort.common.ErrorCode
import com.snapsort.common.IdGenerator
import com.snapsort.data.PhotoMeta
import com.snapsort.data.PhotoRecordDao
import com.snapsort.data.PhotoRecordEntity
import com.snapsort.data.PhotoStatus
import com.snapsort.inference.Classification
import com.snapsort.inference.PhotoClassifier
import com.snapsort.upload.ObjectMetadata
import com.snapsort.upload.S3KeyBuilder
import com.snapsort.upload.S3Uploader
import com.snapsort.upload.UploadRequest
import com.snapsort.upload.UploadResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList

/**
 * docs/tests/unit/photo-processor.md. All collaborators are fakes or MockK mocks (no Room, no
 * Robolectric); the existing PhotoProcessorTest covers the same flow on a real in-memory database.
 */
class PhotoProcessorUnitTest {
    private val folder = "content://tree/photos"
    private val nowMs = 1_796_433_400_000L
    private val capturedAt = OffsetDateTime.parse("2026-12-05T10:15:30+09:00").toInstant().toEpochMilli()
    private val lastModified = 1_700_000_000_000L
    private val dogKey = "snapsort/dog/20261205T101530_3f9a1c2e7b4d_IMG_0001.jpg"

    private val clock =
        object : Clock {
            override fun nowMillis() = nowMs

            override fun zone(): ZoneId = ZoneOffset.ofHours(9)
        }

    private fun file(
        name: String = "IMG_0001.jpg",
        size: Long? = 1234L,
    ) = ScannedFile("doc-1", mockk<Uri>(), name, "image/jpeg", size, lastModified)

    private fun pending() =
        PhotoRecordEntity(
            id = 42,
            folderUri = folder,
            documentId = "doc-1",
            displayName = "IMG_0001.jpg",
            mimeType = "image/jpeg",
            sizeBytes = 1234,
            lastModified = lastModified,
            status = PhotoStatus.PENDING,
            createdAt = 0,
            updatedAt = 0,
        )

    private fun classifiedRecord() =
        pending().copy(
            label = "dog",
            confidence = 0.9f,
            capturedAt = capturedAt,
            modelName = "yolo26n-coco@1",
            s3Key = dogKey,
        )

    @AfterEach
    fun tearDown() = unmockkAll()

    /** One processor with its fakes. [events] records the order of calls across all of them. */
    private inner class H(
        var record: PhotoRecordEntity = pending(),
        var classification: Classification = Classification("dog", 0.9f, 0.9f),
        currentModel: String = "yolo26n-coco@1",
        basePrefix: String = "snapsort",
    ) {
        val events = CopyOnWriteArrayList<String>()
        val threads = java.util.concurrent.ConcurrentHashMap<String, String>()
        val logs = CopyOnWriteArrayList<Triple<AppLogger.Level, String, Throwable?>>()
        val requests = mutableListOf<UploadRequest>()
        val sourceBytes = ByteArray(300) { it.toByte() }

        var decodeError: Exception? = null
        var classifyError: Throwable? = null
        var saveError: Throwable? = null
        var uploadError: Throwable? = null
        var uploadResult: UploadResult = UploadResult.Success(1)

        val bitmap = mockk<Bitmap>(relaxed = true).also { b -> every { b.recycle() } answers { events += "recycle" } }
        val dao = mockk<PhotoRecordDao>(relaxed = true)
        val uploader = mockk<S3Uploader>()

        val source =
            object : PhotoSource {
                override fun decode(file: ScannedFile): LoadedImage {
                    events += "decode"
                    threads["decode"] = Thread.currentThread().name
                    decodeError?.let { throw it }
                    return LoadedImage(bitmap, capturedAt)
                }

                override fun open(file: ScannedFile): InputStream {
                    events += "open"
                    return ByteArrayInputStream(sourceBytes)
                }
            }

        val classifier =
            object : PhotoClassifier {
                override val modelName = currentModel

                override fun classify(
                    bitmap: Bitmap,
                    threshold: Float,
                ): Classification {
                    events += "classify"
                    threads["classify"] = Thread.currentThread().name
                    classifyError?.let { throw it }
                    return classification
                }

                override fun close() = Unit
            }

        val ctx = RunContext("run-1", folder, "ap-northeast-1", "snapsort-photos", basePrefix, 0.5f, classifier)

        private val logger =
            AppLogger(clock = clock, sink = { level, _, message, error -> logs += Triple(level, message, error) }, debugEnabled = false)

        val processor =
            PhotoProcessor(
                dao = dao,
                source = source,
                keys = S3KeyBuilder(clock, IdGenerator { "3f9a1c2e-7b4d-4e6a-9c1f-0123456789ab" }),
                uploader = uploader,
                clock = clock,
                logger = logger,
                appVersion = "1.0.0",
            )

        init {
            coEvery { dao.upsertPending(any(), any(), any()) } coAnswers {
                events += "upsertPending"
                record
            }
            coEvery { dao.saveClassification(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                events += "saveClassification"
                saveError?.let { throw it }
            }
            coEvery { dao.markUploaded(any(), any(), any()) } coAnswers { events += "markUploaded" }
            coEvery { dao.markFailed(any(), any(), any(), any(), any()) } coAnswers { events += "markFailed" }
            coEvery { uploader.upload(any()) } coAnswers {
                events += "upload"
                threads["upload"] = Thread.currentThread().name
                requests += firstArg<UploadRequest>()
                uploadError?.let { throw it }
                uploadResult
            }
        }

        fun run(f: ScannedFile = file()): Outcome = runBlocking { processor.process(f, ctx) }

        fun metadata() = requests.last().target.metadata
    }

    @Test
    fun `UT-PROC-001 未分類の写真を分類して送信し 送信済みにする`() {
        val h = H()
        val outcome = h.run()
        assertEquals(
            listOf("upsertPending", "decode", "classify", "recycle", "saveClassification", "upload", "markUploaded"),
            h.events.toList(),
            "UT-PROC-001 order",
        )
        coVerify { h.dao.saveClassification(42, "dog", 0.9f, capturedAt, "yolo26n-coco@1", dogKey, nowMs) }
        coVerify { h.dao.markUploaded(42, 1, nowMs) }
        assertEquals(Outcome.Uploaded(isUnknown = false), outcome, "UT-PROC-001")
    }

    @Test
    fun `UT-PROC-002 処理記録にはスキャン結果と実行 ID を渡す`() {
        for ((size, expected) in listOf<Pair<Long?, Long>>(1234L to 1234L, null to 0L)) {
            val h = H()
            h.run(file(size = size))
            coVerify {
                h.dao.upsertPending(PhotoMeta(folder, "doc-1", "IMG_0001.jpg", "image/jpeg", expected, lastModified), "run-1", nowMs)
            }
        }
    }

    @Test
    fun `UT-PROC-003 unknown は topScore を confidence として保存し isUnknown を返す`() {
        for ((top, text) in listOf(0.31f to "0.3100", 0f to "0")) {
            val h = H(classification = Classification("unknown", null, top))
            val outcome = h.run()
            coVerify { h.dao.saveClassification(42, "unknown", top, capturedAt, "yolo26n-coco@1", any(), nowMs) }
            val request = h.requests.single()
            assertTrue(request.target.key.startsWith("snapsort/unknown/"), "UT-PROC-003 key ${request.target.key}")
            assertEquals("unknown", h.metadata()["label"], "UT-PROC-003")
            assertEquals(text, h.metadata()["confidence"], "UT-PROC-003 top=$top")
            assertEquals(Outcome.Uploaded(isUnknown = true), outcome, "UT-PROC-003")
        }
    }

    @Test
    fun `UT-PROC-004 ラベルが決まったときは採用したスコアを confidence にする`() {
        val h = H(classification = Classification("cat", 0.8f, 0.95f))
        val outcome = h.run()
        coVerify { h.dao.saveClassification(42, "cat", 0.8f, capturedAt, "yolo26n-coco@1", any(), nowMs) }
        assertEquals(Outcome.Uploaded(isUnknown = false), outcome, "UT-PROC-004")
    }

    @Test
    fun `UT-PROC-005 キーは基本フォルダ ラベル 撮影日時 元のファイル名から作る`() {
        val h = H(classification = Classification("traffic light", 0.9f, 0.9f), basePrefix = "photos/2026")
        h.run(file(name = "旅行 1.JPG"))
        val expected = "photos/2026/traffic_light/20261205T101530_3f9a1c2e7b4d____1.JPG"
        coVerify { h.dao.saveClassification(42, "traffic light", 0.9f, capturedAt, "yolo26n-coco@1", expected, nowMs) }
        assertEquals(
            expected,
            h.requests
                .single()
                .target.key,
            "UT-PROC-005",
        )
    }

    @Test
    fun `UT-PROC-006 送信リクエストの内容`() {
        for (size in listOf<Long?>(1234L, null)) {
            val h = H()
            h.run(file(size = size))
            val r = h.requests.single()
            assertEquals("ap-northeast-1", r.target.region, "UT-PROC-006")
            assertEquals("snapsort-photos", r.target.bucket, "UT-PROC-006")
            assertEquals(dogKey, r.target.key, "UT-PROC-006")
            assertEquals("image/jpeg", r.target.contentType, "UT-PROC-006")
            assertEquals(
                ObjectMetadata.build("dog", 0.9f, "yolo26n-coco@1", capturedAt, "1.0.0", clock),
                r.target.metadata,
                "UT-PROC-006",
            )
            assertEquals(5, r.target.metadata.size, "UT-PROC-006")
            assertEquals(size, r.sizeBytes, "UT-PROC-006")
            r.source.open().close()
            assertTrue("open" in h.events, "UT-PROC-006 source.open delegates to PhotoSource.open")
        }
    }

    @Test
    fun `UT-PROC-007 送るのは元のファイルのバイト列で デコードした画像ではない`() {
        val h = H()
        h.run()
        val read =
            h.requests
                .single()
                .source
                .open()
                .readBytes()
        assertTrue(h.sourceBytes.contentEquals(read), "UT-PROC-007")
    }

    @Test
    fun `UT-PROC-008 分類済みの記録は推論を省いて記録済みの値で再送する`() {
        val h = H(record = classifiedRecord(), currentModel = "other@2")
        val outcome = h.run()
        assertTrue(h.events.none { it == "decode" || it == "classify" || it == "saveClassification" }, "UT-PROC-008 ${h.events}")
        assertTrue("upsertPending" in h.events, "UT-PROC-008")
        assertEquals(
            dogKey,
            h.requests
                .single()
                .target.key,
            "UT-PROC-008",
        )
        assertEquals("dog", h.metadata()["label"], "UT-PROC-008")
        assertEquals("0.9000", h.metadata()["confidence"], "UT-PROC-008")
        assertEquals("yolo26n-coco@1", h.metadata()["model"], "UT-PROC-008")
        assertEquals("2026-12-05T10:15:30+09:00", h.metadata()["captured-at"], "UT-PROC-008")
        coVerify { h.dao.markUploaded(42, 1, nowMs) }
        assertEquals(Outcome.Uploaded(isUnknown = false), outcome, "UT-PROC-008")
    }

    @Test
    fun `UT-PROC-022 基本フォルダが変わった分類済みの記録は 新しい基本フォルダでキーを作り直して送る`() {
        // The first try used a base folder the guest could not write to; the user then fixed it.
        val h = H(record = classifiedRecord(), basePrefix = "fixed/photos")
        val outcome = h.run()
        assertTrue(h.events.none { it == "decode" || it == "classify" }, "UT-PROC-022 no re-classification ${h.events}")
        val key =
            h.requests
                .single()
                .target.key
        assertTrue(key.startsWith("fixed/photos/dog/"), "UT-PROC-022 key under the new base folder: $key")
        coVerify { h.dao.saveClassification(42, "dog", 0.9f, capturedAt, "yolo26n-coco@1", key, nowMs) }
        assertTrue(h.events.indexOf("saveClassification") < h.events.indexOf("upload"), "UT-PROC-022 saved before upload")
        assertEquals("dog", h.metadata()["label"], "UT-PROC-022")
        assertEquals(Outcome.Uploaded(isUnknown = false), outcome, "UT-PROC-022")
    }

    @Test
    fun `UT-PROC-009 再利用時の欠けた値は既定で補う`() {
        val h = H(record = classifiedRecord().copy(confidence = null, capturedAt = null, modelName = null))
        h.run()
        assertEquals("0", h.metadata()["confidence"], "UT-PROC-009")
        assertEquals("", h.metadata()["model"], "UT-PROC-009")
        assertEquals("2023-11-15T07:13:20+09:00", h.metadata()["captured-at"], "UT-PROC-009")
        assertEquals(1, h.requests.size, "UT-PROC-009 uploaded")
    }

    @Test
    fun `UT-PROC-010 label だけ または s3Key だけの記録は未分類として扱う`() {
        for (r in listOf(pending().copy(label = "dog"), pending().copy(s3Key = "k"))) {
            val h = H(record = r)
            h.run()
            for (call in listOf("decode", "classify", "saveClassification")) {
                assertTrue(call in h.events, "UT-PROC-010 $call for label=${r.label} key=${r.s3Key}")
            }
        }
    }

    @Test
    fun `UT-PROC-011 画像を読み込めなければ DECODE_ERROR で失敗にして送信しない`() {
        val h = H()
        h.decodeError = AppException(ErrorCode.DECODE_ERROR, "corrupt")
        val outcome = h.run()
        coVerify { h.dao.markFailed(42, ErrorCode.DECODE_ERROR, "corrupt", 0, nowMs) }
        assertEquals(Outcome.Failed(ErrorCode.DECODE_ERROR), outcome, "UT-PROC-011")
        assertTrue(h.events.none { it == "classify" || it == "saveClassification" || it == "upload" }, "UT-PROC-011")
        val warns = h.logs.filter { it.first == AppLogger.Level.WARN }
        assertEquals(1, warns.size, "UT-PROC-011")
        assertTrue(warns.single().second.contains("code=DECODE_ERROR"), "UT-PROC-011 ${warns.single().second}")
        assertTrue(warns.single().second.contains("[run=run-1 rec=42]"), "UT-PROC-011 ${warns.single().second}")
    }

    @Test
    fun `UT-PROC-012 推論が失敗したら INFERENCE_ERROR で失敗にし Bitmap は解放する`() {
        val h = H()
        h.classifyError = AppException(ErrorCode.INFERENCE_ERROR, "boom")
        val outcome = h.run()
        coVerify { h.dao.markFailed(42, ErrorCode.INFERENCE_ERROR, "boom", 0, nowMs) }
        assertEquals(Outcome.Failed(ErrorCode.INFERENCE_ERROR), outcome, "UT-PROC-012")
        assertEquals(1, h.events.count { it == "recycle" }, "UT-PROC-012")
        assertTrue(h.events.none { it == "saveClassification" || it == "upload" }, "UT-PROC-012")
    }

    @Test
    fun `UT-PROC-013 Bitmap は推論の直後に必ず解放する`() {
        val h = H()
        h.run()
        assertEquals(1, h.events.count { it == "recycle" }, "UT-PROC-013")
        assertTrue(h.events.indexOf("recycle") < h.events.indexOf("upload"), "UT-PROC-013")
    }

    @Test
    fun `UT-PROC-014 送信が失敗しても分類結果は保存済みで 失敗コードと試行回数を記録する`() {
        val h = H()
        h.uploadResult = UploadResult.Failure(ErrorCode.UPLOAD_FORBIDDEN, "AccessDenied", 1)
        val outcome = h.run()
        assertTrue(h.events.indexOf("saveClassification") in 0 until h.events.indexOf("upload"), "UT-PROC-014")
        coVerify { h.dao.markFailed(42, ErrorCode.UPLOAD_FORBIDDEN, "AccessDenied", 1, nowMs) }
        assertTrue("markUploaded" !in h.events, "UT-PROC-014")
        assertEquals(Outcome.Failed(ErrorCode.UPLOAD_FORBIDDEN), outcome, "UT-PROC-014")
    }

    @Test
    fun `UT-PROC-015 送信の失敗コードはそのまま返す`() {
        val cases =
            listOf<Triple<ErrorCode, String?, Int>>(
                Triple(ErrorCode.NETWORK_UNAVAILABLE, "no network", 0),
                Triple(ErrorCode.FILE_NOT_FOUND, "gone", 1),
                Triple(ErrorCode.CREDENTIALS_ERROR, "c", 4),
                Triple(ErrorCode.UPLOAD_NETWORK_ERROR, "n", 4),
                Triple(ErrorCode.UPLOAD_SERVER_ERROR, "s", 4),
                Triple(ErrorCode.UPLOAD_BUCKET_ERROR, "b", 1),
                Triple(ErrorCode.UPLOAD_UNKNOWN_ERROR, "u", 1),
                Triple(ErrorCode.UPLOAD_UNKNOWN_ERROR, null, 1),
            )
        for ((code, message, attempts) in cases) {
            val h = H()
            h.uploadResult = UploadResult.Failure(code, message, attempts)
            val outcome = h.run()
            assertEquals(Outcome.Failed(code), outcome, "UT-PROC-015 $code")
            coVerify { h.dao.markFailed(42, code, message, attempts, nowMs) }
        }
    }

    @Test
    fun `UT-PROC-016 markUploaded には成功した試行を含む試行回数を渡す`() {
        val h = H()
        h.uploadResult = UploadResult.Success(3)
        h.run()
        coVerify { h.dao.markUploaded(42, 3, nowMs) }
    }

    @Test
    fun `UT-PROC-017 想定外の例外は E_UNEXPECTED で失敗にし 処理全体は続ける`() {
        val setups: List<Pair<String, (H) -> Unit>> =
            listOf(
                "IllegalStateException: boom" to { h: H -> h.decodeError = IllegalStateException("boom") },
                "RuntimeException: db" to { h: H -> h.saveError = RuntimeException("db") },
                "RuntimeException: x" to { h: H -> h.uploadError = RuntimeException("x") },
            )
        for ((message, setup) in setups) {
            val h = H()
            setup(h)
            val outcome = h.run()
            assertEquals(Outcome.Failed(ErrorCode.E_UNEXPECTED), outcome, "UT-PROC-017 $message")
            coVerify { h.dao.markFailed(42, ErrorCode.E_UNEXPECTED, message, 0, nowMs) }
            val errors = h.logs.filter { it.first == AppLogger.Level.ERROR }
            assertEquals(1, errors.size, "UT-PROC-017 $message")
            assertTrue(errors.single().second.contains("code=E_UNEXPECTED"), "UT-PROC-017 $message")
            assertTrue(errors.single().third != null, "UT-PROC-017 exception passed to log")
        }
    }

    @Test
    fun `UT-PROC-018 CancellationException は握りつぶさずに再送出する`() {
        val setups: List<(H) -> Unit> =
            listOf(
                { h -> h.classifyError = CancellationException("cancelled") },
                { h -> h.uploadError = CancellationException("cancelled") },
            )
        for ((i, setup) in setups.withIndex()) {
            val h = H()
            setup(h)
            assertThrows<CancellationException>("UT-PROC-018 #$i") { h.run() }
            assertTrue("markFailed" !in h.events && "markUploaded" !in h.events, "UT-PROC-018 #$i ${h.events}")
        }
    }

    @Test
    fun `UT-PROC-019 ログに run ID と record ID を付け 成功は INFO 失敗は WARN で出す`() {
        val ok = H()
        ok.run()
        val infos = ok.logs.filter { it.first == AppLogger.Level.INFO }
        assertEquals(1, infos.size, "UT-PROC-019 INFO")
        assertTrue(infos.single().second.contains("[run=run-1 rec=42]"), "UT-PROC-019 ${infos.single().second}")
        assertTrue(infos.single().second.contains("uploaded key=$dogKey"), "UT-PROC-019 ${infos.single().second}")

        val ng = H()
        ng.uploadResult = UploadResult.Failure(ErrorCode.UPLOAD_FORBIDDEN, "AccessDenied", 1)
        ng.run()
        val warns = ng.logs.filter { it.first == AppLogger.Level.WARN }
        assertEquals(1, warns.size, "UT-PROC-019 WARN")
        assertTrue(warns.single().second.contains("IMG_0001.jpg"), "UT-PROC-019 ${warns.single().second}")
        assertTrue(warns.single().second.contains("code=UPLOAD_FORBIDDEN"), "UT-PROC-019 ${warns.single().second}")
    }

    @Test
    fun `UT-PROC-020 推論と読み込みは UI スレッドの外で行う`() {
        val h = H()
        val caller = Thread.currentThread().name
        h.run()
        for (name in listOf("decode", "classify", "upload")) {
            val thread = h.threads.getValue(name)
            assertTrue(thread.startsWith("DefaultDispatcher-worker-"), "UT-PROC-020 $name ran on $thread")
            assertNotEquals(caller, thread, "UT-PROC-020 $name")
        }
    }

    @Test
    fun `UT-PROC-021 同じ写真を続けて処理しても二重に壊れない`() {
        val h = H()
        h.uploadResult = UploadResult.Failure(ErrorCode.UPLOAD_NETWORK_ERROR, "down", 4)
        val first = h.run()
        val savedKey =
            h.requests
                .single()
                .target.key

        h.record = classifiedRecord().copy(s3Key = savedKey)
        h.uploadResult = UploadResult.Success(1)
        val second = h.run()

        assertTrue(first is Outcome.Failed, "UT-PROC-021 first")
        assertEquals(Outcome.Uploaded(isUnknown = false), second, "UT-PROC-021 second")
        assertEquals(1, h.events.count { it == "classify" }, "UT-PROC-021 classify once")
        assertEquals(
            savedKey,
            h.requests
                .last()
                .target.key,
            "UT-PROC-021 same key",
        )
    }
}
