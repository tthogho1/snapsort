package com.snapsort.testutil

import android.graphics.Bitmap
import android.net.Uri
import aws.smithy.kotlin.runtime.auth.awscredentials.Credentials
import com.snapsort.common.AppException
import com.snapsort.common.AppLogger
import com.snapsort.common.Clock
import com.snapsort.common.ErrorCode
import com.snapsort.inference.Classification
import com.snapsort.inference.PhotoClassifier
import com.snapsort.pipeline.LoadedImage
import com.snapsort.pipeline.PhotoSource
import com.snapsort.pipeline.ScannedFile
import com.snapsort.upload.CredentialSource
import com.snapsort.upload.ObjectPutter
import com.snapsort.upload.RetryPolicy
import com.snapsort.upload.S3Uploader
import com.snapsort.upload.UploadTarget
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.io.InputStream
import java.time.ZoneId
import java.time.ZoneOffset

/** Shared fakes for the pipeline / batch JVM tests (Robolectric). */
object PipelineFakes {
    val silentLogger = AppLogger(sink = { _, _, _, _ -> }, debugEnabled = false)

    class FixedClock(
        var now: Long = 1_796_433_330_000L,
    ) : Clock {
        override fun nowMillis() = now

        override fun zone(): ZoneId = ZoneOffset.ofHours(9)
    }

    fun scanned(
        name: String,
        size: Long? = 3L,
        mime: String = "image/jpeg",
    ) = ScannedFile(
        documentId = "doc-$name",
        documentUri = Uri.parse("content://tree/photos/document/doc-$name"),
        displayName = name,
        mimeType = mime,
        sizeBytes = size,
        lastModified = 1_000L,
    )

    /** Decodes every file to a 4x4 bitmap; files listed in [undecodable] fail, [missing] cannot be opened. */
    class FakeSource(
        val undecodable: Set<String> = emptySet(),
        val missing: Set<String> = emptySet(),
        val capturedAt: Long = 1_796_433_330_000L,
    ) : PhotoSource {
        val decoded = mutableListOf<String>()
        val bitmaps = mutableListOf<Bitmap>()

        override fun decode(file: ScannedFile): LoadedImage {
            decoded += file.displayName
            if (file.displayName in undecodable) throw AppException(ErrorCode.DECODE_ERROR, "broken")
            return LoadedImage(Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).also { bitmaps += it }, capturedAt)
        }

        override fun open(file: ScannedFile): InputStream {
            if (file.displayName in missing) throw FileNotFoundException("gone")
            return ByteArrayInputStream(byteArrayOf(1, 2, 3))
        }
    }

    /** Returns the label mapped for the photo's order of calls; throws for [failOn] call indexes. */
    class FakeClassifier(
        private val results: List<Classification>,
        private val failOn: Set<Int> = emptySet(),
    ) : PhotoClassifier {
        var calls = 0
        var closed = false
        override val modelName = "yolo26n-coco@1"

        override fun classify(
            bitmap: Bitmap,
            threshold: Float,
        ): Classification {
            val i = calls++
            if (i in failOn) throw AppException(ErrorCode.INFERENCE_ERROR, "boom")
            return results[i % results.size]
        }

        override fun close() {
            closed = true
        }
    }

    /** Uploads succeed unless the key contains one of [failKeysContaining]. Records targets. */
    class FakePutter(
        var failKeysContaining: Set<String> = emptySet(),
        var error: () -> Exception = { java.io.IOException("down") },
    ) : ObjectPutter {
        val targets = mutableListOf<UploadTarget>()

        override suspend fun put(
            target: UploadTarget,
            body: InputStream,
            contentLength: Long,
        ) {
            targets += target
            body.readBytes()
            if (failKeysContaining.any { target.key.contains(it) }) throw error()
        }
    }

    fun uploader(
        putter: ObjectPutter,
        online: () -> Boolean = { true },
    ) = S3Uploader(
        network = { online() },
        credentials =
            object : CredentialSource {
                override suspend fun current() = Credentials("A", "S", "T")

                override fun invalidate() = Unit
            },
        putter = putter,
        retry = RetryPolicy(),
        logger = silentLogger,
        sleep = {},
    )
}
