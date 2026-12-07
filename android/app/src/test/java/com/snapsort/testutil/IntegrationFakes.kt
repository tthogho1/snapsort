package com.snapsort.testutil

import android.graphics.Bitmap
import android.net.Uri
import aws.sdk.kotlin.services.s3.model.S3Exception
import aws.smithy.kotlin.runtime.InternalApi
import aws.smithy.kotlin.runtime.ServiceErrorMetadata
import aws.smithy.kotlin.runtime.auth.awscredentials.Credentials
import aws.smithy.kotlin.runtime.http.HttpStatusCode
import aws.smithy.kotlin.runtime.http.response.HttpResponse
import com.snapsort.batch.BatchStatus
import com.snapsort.batch.FolderGateway
import com.snapsort.batch.RunHost
import com.snapsort.common.AppException
import com.snapsort.common.AppLogger
import com.snapsort.common.Clock
import com.snapsort.common.ErrorCode
import com.snapsort.common.IdGenerator
import com.snapsort.inference.Classification
import com.snapsort.inference.PhotoClassifier
import com.snapsort.pipeline.LoadedImage
import com.snapsort.pipeline.PhotoSource
import com.snapsort.pipeline.ScannedFile
import com.snapsort.upload.CognitoApi
import com.snapsort.upload.CognitoIdentityNotFoundException
import com.snapsort.upload.ObjectPutter
import com.snapsort.upload.UploadTarget
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.io.InputStream
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import aws.smithy.kotlin.runtime.time.Instant as SdkInstant

/**
 * Shared constants and fakes for the integration tests (docs/tests/integration/ the .md specs, junit).
 * Fakes sit only at the boundaries named by the specs: CognitoApi, ObjectPutter, PhotoSource,
 * FolderGateway, PhotoClassifier, NetworkChecker, Clock, IdGenerator and sleep.
 */
object IntegrationKit {
    const val REGION = "ap-northeast-1"
    const val BUCKET = "snapsort-test"
    const val PREFIX = "snapsort"
    const val POOL = "ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef"
    const val POOL_B = "ap-northeast-1:abcdef01-2345-6789-abcd-ef0123456789"
    const val FOLDER = "content://test/tree/A"
    const val FOLDER_B = "content://test/tree/B"
    const val APP_VERSION = "1.0.0-test"
    const val SECRET = "SECRET-DO-NOT-LOG"
    const val TOKEN = "TOKEN-DO-NOT-LOG"
    const val ACCESS_KEY_PREFIX = "AKIAFAKE"
    const val MODEL = "yolo26n-coco@1"

    /** 2026-12-05T10:15:30+09:00 as UTC epoch millis. */
    val CAPTURED: Long = OffsetDateTime.parse("2026-12-05T10:15:30+09:00").toInstant().toEpochMilli()

    /** The fixed "now" of the tests (after [CAPTURED]). */
    val T0: Long = OffsetDateTime.parse("2026-12-06T10:00:00+09:00").toInstant().toEpochMilli()

    fun defaultBytes(name: String): ByteArray {
        val head =
            if (name.endsWith(".png", ignoreCase = true)) {
                byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
            } else {
                byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
            }
        return head + ByteArray(200) { (it * 31 + name.length).toByte() } + name.toByteArray()
    }

    /** A real SDK error as S3 would return it: error code plus HTTP status. */
    @OptIn(InternalApi::class)
    fun s3Error(
        code: String,
        status: Int,
        message: String = "$code from S3",
    ): S3Exception =
        S3Exception(message).apply {
            sdkErrorMetadata.attributes[ServiceErrorMetadata.ErrorCode] = code
            sdkErrorMetadata.attributes[ServiceErrorMetadata.ProtocolResponse] = HttpResponse(HttpStatusCode.fromValue(status))
        }

    fun scanned(
        name: String,
        bytes: ByteArray = defaultBytes(name),
        mime: String = if (name.endsWith(".png", ignoreCase = true)) "image/png" else "image/jpeg",
        sizeKnown: Boolean = true,
        lastModified: Long = CAPTURED,
        docId: String = "doc-$name",
        folder: String = FOLDER,
    ) = ScannedFile(
        documentId = docId,
        documentUri = Uri.parse("$folder/document/$docId"),
        displayName = name,
        mimeType = mime,
        sizeBytes = if (sizeKnown) bytes.size.toLong() else null,
        lastModified = lastModified,
    )
}

/** Clock whose time and zone the test controls. */
class TestClock(
    @Volatile var now: Long = IntegrationKit.T0,
    @Volatile var zoneId: ZoneId = ZoneOffset.ofHours(9),
) : Clock {
    override fun nowMillis(): Long = now

    override fun zone(): ZoneId = zoneId

    fun advance(millis: Long) {
        now += millis
    }
}

/** Distinct, well-formed UUIDs (the key builder uses the first 12 hex digits); or one fixed value. */
class SeqIds : IdGenerator {
    private val n = AtomicInteger()

    @Volatile var fixed: String? = null

    val calls: Int get() = n.get()

    override fun uuid(): String = fixed ?: String.format(Locale.ROOT, "%08x-0000-4000-8000-000000000000", n.incrementAndGet()).also { }
}

/** Collects every log line of the app logger. */
class LogBox {
    data class Line(
        val level: AppLogger.Level,
        val message: String,
        val error: Throwable?,
    )

    val lines = CopyOnWriteArrayList<Line>()

    fun logger(clock: Clock) =
        AppLogger(clock = clock, sink = { level, _, message, error -> lines += Line(level, message, error) }, debugEnabled = false)

    fun at(level: AppLogger.Level) = lines.filter { it.level == level }

    fun text(): String = lines.joinToString("\n") { it.message }
}

/** Fake of the Cognito identity calls. Records every call; failures can be queued or permanent. */
class FakeCognito(
    private val clock: Clock,
) : CognitoApi {
    val calls = CopyOnWriteArrayList<String>()
    val idCalls = AtomicInteger()
    val credCalls = AtomicInteger()

    @Volatile var nextIdentity = 1

    /** Lifetime of issued credentials; null = no expiration. */
    @Volatile var validMillis: Long? = 60 * 60 * 1000L
    val idFailures = ArrayDeque<Exception>()
    val credFailures = ArrayDeque<Exception>()

    @Volatile var idFailureAlways: Exception? = null

    @Volatile var credFailureAlways: Exception? = null
    val notFound: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @Volatile var notFoundAlways = false
    val issued = CopyOnWriteArrayList<Credentials>()

    override suspend fun getId(
        region: String,
        identityPoolId: String,
    ): String {
        idCalls.incrementAndGet()
        calls += "GetId($region,$identityPoolId)"
        synchronized(idFailures) { idFailures.removeFirstOrNull() }?.let { throw it }
        idFailureAlways?.let { throw it }
        return "$region:identity-${nextIdentity++}"
    }

    override suspend fun getCredentials(
        region: String,
        identityId: String,
    ): Credentials {
        val n = credCalls.incrementAndGet()
        calls += "GetCredentials($region,$identityId)"
        synchronized(credFailures) { credFailures.removeFirstOrNull() }?.let { throw it }
        credFailureAlways?.let { throw it }
        if (notFoundAlways || identityId in notFound) throw CognitoIdentityNotFoundException()
        val expiration =
            validMillis?.let { ms ->
                val at = clock.nowMillis() + ms
                SdkInstant.fromEpochSeconds(at / 1000, ((at % 1000) * 1_000_000).toInt())
            }
        return Credentials(
            accessKeyId = "${IntegrationKit.ACCESS_KEY_PREFIX}$n",
            secretAccessKey = IntegrationKit.SECRET,
            sessionToken = IntegrationKit.TOKEN,
            expiration = expiration,
        ).also { issued += it }
    }
}

/**
 * Fake PutObject. Records the target, the bytes received and the declared length of each call.
 * [behavior] decides, per call (1-based), whether it fails; it runs before the body is read, so it
 * can also act as a hook ("while the 2nd photo is being sent ...").
 */
class ScriptedPutter : ObjectPutter {
    class Call(
        val target: UploadTarget,
        val body: ByteArray,
        val length: Long,
    )

    val calls = CopyOnWriteArrayList<Call>()
    private val counter = AtomicInteger()

    @Volatile var behavior: (Int, UploadTarget) -> Throwable? = { _, _ -> null }

    /** When a call fails, read only this many bytes of the body first (a broken connection). */
    @Volatile var partialBytesBeforeFailure = 0

    override suspend fun put(
        target: UploadTarget,
        body: InputStream,
        contentLength: Long,
    ) {
        val n = counter.incrementAndGet()
        val failure = behavior(n, target)
        val data =
            if (failure != null && partialBytesBeforeFailure > 0) {
                val buffer = ByteArray(partialBytesBeforeFailure)
                buffer.copyOf(body.read(buffer).coerceAtLeast(0))
            } else {
                body.readBytes()
            }
        calls += Call(target, data, contentLength)
        if (failure != null) throw failure
    }
}

/** Photo source over in-memory bytes: counts decodes and opens, and can fail them per file name. */
class IntegrationSource : PhotoSource {
    val bytes = ConcurrentHashMap<String, ByteArray>()
    val missing: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val undecodable: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Capture time from EXIF per file name; absent = the file's last-modified time (as ImageLoader does). */
    val exif = ConcurrentHashMap<String, Long>()
    val decoded = CopyOnWriteArrayList<String>()
    val opened = CopyOnWriteArrayList<String>()

    @Volatile var lastDecoded: String? = null

    @Volatile var onDecode: (String) -> Unit = {}

    override fun decode(file: ScannedFile): LoadedImage {
        decoded += file.displayName
        lastDecoded = file.displayName
        onDecode(file.displayName)
        if (file.displayName in undecodable) throw AppException(ErrorCode.DECODE_ERROR, "broken")
        return LoadedImage(Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888), exif[file.displayName] ?: file.lastModified)
    }

    override fun open(file: ScannedFile): InputStream {
        opened += file.displayName
        if (file.displayName in missing) throw FileNotFoundException("gone")
        return ByteArrayInputStream(bytes[file.displayName] ?: IntegrationKit.defaultBytes(file.displayName))
    }
}

/** Classifier whose answer depends on the file decoded just before (decode and classify run in sequence). */
class ScriptedClassifier(
    private val source: IntegrationSource,
) : PhotoClassifier {
    val byName = ConcurrentHashMap<String, Classification>()
    val failures = ConcurrentHashMap<String, Throwable>()

    @Volatile var default = Classification("bus", 0.92f, 0.92f)
    val callCount = AtomicInteger()
    val closeCount = AtomicInteger()
    override val modelName = IntegrationKit.MODEL

    override fun classify(
        bitmap: Bitmap,
        threshold: Float,
    ): Classification {
        callCount.incrementAndGet()
        val name = source.lastDecoded
        failures[name]?.let { throw it }
        return byName[name] ?: default
    }

    override fun close() {
        closeCount.incrementAndGet()
    }
}

/** The target folder as the batch runner sees it. */
class FakeFolders : FolderGateway {
    @Volatile var permission = true

    @Volatile var scanError: Throwable? = null
    val files = CopyOnWriteArrayList<ScannedFile>()
    val permissionCalls = AtomicInteger()
    val scanCalls = AtomicInteger()

    override fun hasPermission(treeUri: String): Boolean {
        permissionCalls.incrementAndGet()
        return permission
    }

    override fun scan(treeUri: String): List<ScannedFile> {
        scanCalls.incrementAndGet()
        scanError?.let { throw it }
        return files.toList()
    }
}

/** What the batch runner needs from the worker. [onPublish] lets a test pace the run. */
class TestHost : RunHost {
    @Volatile var stopped = false

    @Volatile var bySystem = false
    val published = CopyOnWriteArrayList<BatchStatus>()

    @Volatile var onPublish: suspend (BatchStatus) -> Unit = {}
    override val isStopped: Boolean get() = stopped
    override val stoppedBySystem: Boolean get() = bySystem

    override suspend fun publish(status: BatchStatus) {
        published += status
        onPublish(status)
    }
}

/** Polling wait for conditions that become true on another thread (no fixed sleeps). */
object Wait {
    fun until(
        what: String,
        timeoutMs: Long = 10_000,
        cond: () -> Boolean,
    ) {
        val end = System.nanoTime() + timeoutMs * 1_000_000
        while (!cond()) {
            if (System.nanoTime() > end) throw AssertionError("timeout waiting for $what")
            Thread.sleep(10)
        }
    }
}
