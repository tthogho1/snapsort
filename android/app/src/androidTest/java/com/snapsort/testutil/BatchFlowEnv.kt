package com.snapsort.testutil

import androidx.datastore.preferences.core.edit
import androidx.work.WorkManager
import aws.smithy.kotlin.runtime.auth.awscredentials.Credentials
import com.snapsort.BuildConfig
import com.snapsort.batch.BatchRunner
import com.snapsort.batch.BatchScheduler
import com.snapsort.common.ServiceLocator
import com.snapsort.data.AppDatabase
import com.snapsort.data.BatchRunDao
import com.snapsort.data.BatchRunEntity
import com.snapsort.data.PhotoRecordDao
import com.snapsort.data.S3Settings
import com.snapsort.data.settingsDataStore
import com.snapsort.inference.ModelLoader
import com.snapsort.inference.YoloClassifier
import com.snapsort.pipeline.FolderScanner
import com.snapsort.pipeline.ImageLoader
import com.snapsort.pipeline.PhotoProcessor
import com.snapsort.pipeline.SafFolderAccess
import com.snapsort.pipeline.SafPhotoSource
import com.snapsort.upload.CredentialSource
import com.snapsort.upload.ObjectPutter
import com.snapsort.upload.RetryPolicy
import com.snapsort.upload.S3KeyBuilder
import com.snapsort.upload.S3Uploader
import com.snapsort.upload.UploadTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.InputStream
import java.lang.reflect.Field
import java.util.concurrent.CopyOnWriteArrayList

/** Polls [cond] (no fixed sleep) until it holds, or fails the test with [what] after [timeoutMs]. */
suspend fun awaitUntil(
    what: String,
    timeoutMs: Long = 10_000,
    intervalMs: Long = 25,
    cond: () -> Boolean,
) {
    val reached =
        withTimeoutOrNull(timeoutMs) {
            while (!cond()) delay(intervalMs)
            true
        }
    if (reached != true) throw AssertionError("timeout (${timeoutMs}ms) waiting for $what")
}

/** PutObject fake for the batch tests: reads the whole body like the SDK would, and records the call. */
class RecordingPutter : ObjectPutter {
    class Call(
        val target: UploadTarget,
        val bodySize: Long,
        val declaredLength: Long,
    )

    val calls = CopyOnWriteArrayList<Call>()

    override suspend fun put(
        target: UploadTarget,
        body: InputStream,
        contentLength: Long,
    ) {
        calls += Call(target, body.readBytes().size.toLong(), contentLength)
    }
}

/** Credentials that are obviously fake. The fake uploader never talks to AWS, so they are never used. */
class FakeCredentialSource : CredentialSource {
    override suspend fun current(): Credentials =
        Credentials(accessKeyId = "AKIAFAKEFAKEFAKEFAKE", secretAccessKey = "SECRET-DO-NOT-LOG", sessionToken = "TOKEN-DO-NOT-LOG")

    override fun invalidate() = Unit
}

/**
 * [ServiceLocator] is an object whose uploader and runner are lazy values. The batch tests use the real
 * app wiring (real WorkManager, Room, SAF, model) and swap only the uploader: the lazy values are
 * overwritten through reflection and put back by [restore]. The production code is not changed.
 */
object ServiceLocatorSwap {
    private const val VALUE_FIELD = "_value"
    private val originals = LinkedHashMap<String, Any?>()

    fun install(
        uploader: S3Uploader,
        runner: BatchRunner,
    ) {
        replace("uploader", uploader)
        replace("batchRunner", runner)
    }

    fun restore() {
        originals.forEach { (name, original) ->
            val lazy = lazyOf(name)
            valueField(lazy).set(lazy, original)
        }
        originals.clear()
    }

    private fun replace(
        name: String,
        value: Any,
    ) {
        val lazy = lazyOf(name)
        val field = valueField(lazy)
        if (name !in originals) originals[name] = field.get(lazy)
        field.set(lazy, value)
    }

    private fun lazyOf(name: String): Any {
        val field = ServiceLocator::class.java.getDeclaredField("$name\$delegate")
        field.isAccessible = true
        return checkNotNull(field.get(ServiceLocator)) { "ServiceLocator.$name has no lazy delegate" }
    }

    private fun valueField(lazy: Any): Field = lazy.javaClass.getDeclaredField(VALUE_FIELD).apply { isAccessible = true }
}

/** Collects `observeLatest()` from before the run starts, as the module does for the JS events. */
class RunRecorder(
    scope: CoroutineScope,
    runs: BatchRunDao,
) {
    val rows = CopyOnWriteArrayList<BatchRunEntity>()
    private val subscribed = CompletableDeferred<Unit>()
    private val job =
        scope.launch(Dispatchers.IO) {
            runs
                .observeLatest()
                .onEach { if (!subscribed.isCompleted) subscribed.complete(Unit) }
                .filterNotNull()
                .distinctUntilChanged()
                .collect { rows += it }
        }

    suspend fun ready() {
        withTimeout(10_000) { subscribed.await() }
    }

    suspend fun awaitRow(
        what: String,
        timeoutMs: Long = 10_000,
        cond: (BatchRunEntity) -> Boolean,
    ) {
        awaitUntil(what, timeoutMs) { rows.any(cond) }
    }

    suspend fun stop() {
        job.cancelAndJoin()
    }
}

/**
 * The real app wiring for the on-device batch tests (batch-flow IT-BAT-045..050): real WorkManager,
 * real Room database, real model, real ContentResolver on the test DocumentsProvider. Only the S3
 * upload is a fake ([putter]), so no network is needed.
 */
class BatchFlowEnv {
    val putter = RecordingPutter()
    val db: AppDatabase get() = ServiceLocator.database
    val runs: BatchRunDao get() = db.batchRunDao()
    val photos: PhotoRecordDao get() = db.photoRecordDao()
    val scheduler: BatchScheduler get() = ServiceLocator.scheduler

    fun setUp() {
        runBlocking {
            stopRuns()
            clearData()
        }
        SafGrants.releaseAll()
        install()
    }

    fun tearDown() {
        runBlocking { stopRuns() }
        ServiceLocatorSwap.restore()
        runBlocking { clearData() }
        SafGrants.releaseAll()
    }

    fun folderUri(root: String): String = TestDocs.treeUri(root).toString()

    /** A complete, valid settings set whose target folder is the test folder [root]. */
    suspend fun saveSettings(root: String) {
        ServiceLocator.settings.saveS3(S3Settings(REGION, BUCKET, PREFIX, POOL, THRESHOLD))
        ServiceLocator.settings.saveTargetFolder(folderUri(root), root)
    }

    suspend fun startRecording(scope: CoroutineScope): RunRecorder {
        val recorder = RunRecorder(scope, runs)
        recorder.ready()
        return recorder
    }

    /** Waits (observeLatest, with a timeout) until the run is in a final state. */
    suspend fun awaitTerminal(
        runId: String,
        timeoutMs: Long = 60_000,
    ): BatchRunEntity =
        withTimeout(timeoutMs) {
            runs.observeLatest().filterNotNull().first { it.runId == runId && !it.state.isActive }
        }

    /** Waits (observeLatest, with a timeout) until the run is RUNNING and at least [min] photos are processed. */
    suspend fun awaitProcessed(
        runId: String,
        min: Int,
        timeoutMs: Long = 60_000,
    ): BatchRunEntity =
        withTimeout(timeoutMs) {
            runs.observeLatest().filterNotNull().first { it.runId == runId && it.processed >= min }
        }

    /** Waits until WorkManager has no unfinished batch job (the run row can be final a moment before the job is). */
    suspend fun awaitIdle(timeoutMs: Long = 15_000) {
        val workManager = WorkManager.getInstance(ServiceLocator.context)
        awaitUntil("the batch job to finish in WorkManager", timeoutMs) {
            workManager.getWorkInfosForUniqueWork(BatchScheduler.UNIQUE_WORK_NAME).get().all { it.state.isFinished }
        }
    }

    fun count(sql: String): Int =
        db.openHelper.readableDatabase.query(sql).use {
            it.moveToFirst()
            it.getInt(0)
        }

    private fun install() {
        val ctx = ServiceLocator.context
        val clock = ServiceLocator.clock
        val logger = ServiceLocator.logger
        val uploader =
            S3Uploader(
                network = { true },
                credentials = FakeCredentialSource(),
                putter = putter,
                retry = RetryPolicy(),
                logger = logger,
            )
        val saf = SafFolderAccess(ctx.contentResolver)
        val source = SafPhotoSource(saf, ImageLoader(ctx.contentResolver), FolderScanner(saf))
        val processor =
            PhotoProcessor(
                dao = photos,
                source = source,
                keys = S3KeyBuilder(clock, ServiceLocator.ids),
                uploader = uploader,
                clock = clock,
                logger = logger,
                appVersion = BuildConfig.VERSION_NAME,
            )
        val runner =
            BatchRunner(
                runs = runs,
                photos = photos,
                settings = ServiceLocator.settings,
                folders = source,
                newClassifier = { YoloClassifier(ModelLoader(ctx.assets).load()) },
                process = processor::process,
                clock = clock,
                logger = logger,
            )
        ServiceLocatorSwap.install(uploader, runner)
    }

    /** Cancels every job and waits until no run is left open, so the next step never races a worker. */
    private suspend fun stopRuns() {
        scheduler.cancel()
        WorkManager
            .getInstance(ServiceLocator.context)
            .cancelAllWork()
            .result
            .get()
        withTimeoutOrNull(STOP_TIMEOUT_MS) {
            while (runs.findActive().isNotEmpty()) delay(50)
        }
        scheduler.reconcile()
    }

    private suspend fun clearData() {
        withContext(Dispatchers.IO) { db.clearAllTables() }
        ServiceLocator.context.settingsDataStore.edit { it.clear() }
    }

    companion object {
        const val REGION = "ap-northeast-1"
        const val BUCKET = "snapsort-test"
        const val PREFIX = "snapsort"
        const val POOL = "ap-northeast-1:00000000-0000-4000-8000-000000000000"
        const val THRESHOLD = 0.5f
        private const val STOP_TIMEOUT_MS = 15_000L
    }
}
