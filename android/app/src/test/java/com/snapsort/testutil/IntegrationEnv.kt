package com.snapsort.testutil

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.snapsort.batch.BatchRunner
import com.snapsort.batch.BatchScheduler
import com.snapsort.batch.BatchWorker
import com.snapsort.batch.FolderGateway
import com.snapsort.common.ServiceLocator
import com.snapsort.data.AppDatabase
import com.snapsort.data.BatchRunEntity
import com.snapsort.data.PhotoMeta
import com.snapsort.data.PhotoRecordEntity
import com.snapsort.data.RunState
import com.snapsort.data.S3Settings
import com.snapsort.data.SettingsRepository
import com.snapsort.pipeline.PhotoProcessor
import com.snapsort.pipeline.RunContext
import com.snapsort.pipeline.ScannedFile
import com.snapsort.upload.CognitoCredentialsProvider
import com.snapsort.upload.RetryPolicy
import com.snapsort.upload.S3KeyBuilder
import com.snapsort.upload.S3Uploader
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.time.Duration

/**
 * The real components of the settings / batch / upload flows wired together, with fakes only at
 * the boundaries: in-memory Room, DataStore on a temporary file, the real [SettingsRepository],
 * [CognitoCredentialsProvider], [S3Uploader], [PhotoProcessor], [BatchRunner], [BatchScheduler]
 * (on WorkManager's test driver). Needs Robolectric.
 */
class IntegrationEnv(
    private val dir: File,
    zone: ZoneId = ZoneOffset.ofHours(9),
    storeOverride: DataStore<Preferences>? = null,
    private val useMockScheduler: Boolean = false,
    retrySeed: Int = 1,
) : AutoCloseable {
    val appContext: Context = ApplicationProvider.getApplicationContext()
    val clock = TestClock(IntegrationKit.T0, zone)
    val ids = SeqIds()
    val logs = LogBox()
    val logger = logs.logger(clock)

    // ---- settings (DataStore on a temporary file) ----
    private var scope = newScope()
    private var customStore = storeOverride
    var store: DataStore<Preferences> = storeOverride ?: createStore()
        private set
    var settings = SettingsRepository(store)
        private set

    // ---- database ----
    private val dbLazy =
        lazy {
            Room
                .inMemoryDatabaseBuilder(appContext, AppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        }
    val db: AppDatabase get() = dbLazy.value

    // ---- boundaries ----
    val cognito = FakeCognito(clock)
    val putter = ScriptedPutter()
    val source = IntegrationSource()
    val classifier = ScriptedClassifier(source)
    val folders = FakeFolders()

    /** When set, the batch runner uses this instead of [folders] (e.g. a real FolderScanner over a test provider). */
    @Volatile var foldersOverride: FolderGateway? = null
    val sleeps = CopyOnWriteArrayList<Duration>()

    @Volatile var online = true

    /** Called each time the uploader checks the network (the first thing an upload does after the record is created). */
    @Volatile var onNetworkCheck: () -> Unit = {}

    @Volatile var sleepHook: suspend (Duration) -> Unit = {}

    /** Called with the request just before the scheduler hands it to WorkManager (to see what exists by then). */
    @Volatile var beforeEnqueue: (OneTimeWorkRequest) -> Unit = {}

    @Volatile var modelError: Throwable? = null
    val newClassifierCalls = AtomicInteger()

    // ---- real components ----
    val credentials: CognitoCredentialsProvider by lazy { CognitoCredentialsProvider(settings, cognito, clock, logger) }

    val uploader: S3Uploader by lazy {
        S3Uploader(
            network = {
                onNetworkCheck()
                online
            },
            credentials = credentials,
            putter = putter,
            retry = RetryPolicy(Random(retrySeed)),
            logger = logger,
            sleep = { d ->
                sleeps += d
                sleepHook(d)
            },
        )
    }

    val processor: PhotoProcessor by lazy {
        PhotoProcessor(
            dao = db.photoRecordDao(),
            source = source,
            keys = S3KeyBuilder(clock, ids),
            uploader = uploader,
            clock = clock,
            logger = logger,
            appVersion = IntegrationKit.APP_VERSION,
        )
    }

    val runner: BatchRunner by lazy {
        BatchRunner(
            runs = db.batchRunDao(),
            photos = db.photoRecordDao(),
            settings = settings,
            folders =
                object : FolderGateway {
                    override fun hasPermission(treeUri: String) = (foldersOverride ?: folders).hasPermission(treeUri)

                    override fun scan(treeUri: String) = (foldersOverride ?: folders).scan(treeUri)
                },
            newClassifier = {
                modelError?.let { throw it }
                newClassifierCalls.incrementAndGet()
                classifier
            },
            process = processor::process,
            clock = clock,
            logger = logger,
        )
    }

    // ---- WorkManager (work-testing) ----
    val realWm: WorkManager by lazy {
        WorkManagerTestInitHelper.initializeTestWorkManager(appContext)
        WorkManager.getInstance(appContext)
    }

    /**
     * The real test WorkManager, except that every request gets an unmet constraint: the job stays
     * ENQUEUED until [releaseAndAwait] tells the test driver that its constraints are met. The
     * lookups are one-shot snapshots of the real state, which is all [BatchScheduler] needs.
     */
    private val heldWm: WorkManager by lazy {
        val real = realWm
        val wm = mockk<WorkManager>()
        every { wm.enqueueUniqueWork(any<String>(), any<ExistingWorkPolicy>(), any<OneTimeWorkRequest>()) } answers {
            val request = thirdArg<OneTimeWorkRequest>()
            beforeEnqueue(request)
            hold(request)
            real.enqueueUniqueWork(firstArg<String>(), secondArg<ExistingWorkPolicy>(), request)
        }
        every { wm.cancelWorkById(any()) } answers { real.cancelWorkById(firstArg()) }
        every { wm.getWorkInfosForUniqueWorkFlow(any()) } answers {
            val name = firstArg<String>()
            flow { emit(real.getWorkInfosForUniqueWork(name).get()) }
        }
        every { wm.getWorkInfoByIdFlow(any()) } answers {
            val id = firstArg<UUID>()
            flow { emit(real.getWorkInfoById(id).get()) }
        }
        wm
    }

    /** The real scheduler over [heldWm]. */
    val scheduler: BatchScheduler by lazy { BatchScheduler(heldWm, db.batchRunDao(), clock, logger) }

    /** What the module sees as `isActive()` when [useMockScheduler] is set. */
    val schedulerActive = AtomicBoolean(false)

    private val mockScheduler: BatchScheduler by lazy {
        mockk<BatchScheduler>(relaxed = true).also { s ->
            coEvery { s.isActive() } answers { schedulerActive.get() }
        }
    }

    val moduleScheduler: BatchScheduler get() = if (useMockScheduler) mockScheduler else scheduler

    // ---- helpers ----

    fun saveCompleteSettings(
        pool: String = IntegrationKit.POOL,
        folder: String = IntegrationKit.FOLDER,
        threshold: Float = 0.5f,
    ) = runBlocking {
        settings.saveS3(S3Settings(IntegrationKit.REGION, IntegrationKit.BUCKET, IntegrationKit.PREFIX, pool, threshold))
        settings.saveTargetFolder(folder, "A")
    }

    /** Registers a photo's bytes with the source and returns its scan entry. */
    fun photo(
        name: String,
        bytes: ByteArray = IntegrationKit.defaultBytes(name),
        mime: String = if (name.endsWith(".png", ignoreCase = true)) "image/png" else "image/jpeg",
        sizeKnown: Boolean = true,
        lastModified: Long = IntegrationKit.CAPTURED,
        exif: Long? = null,
        docId: String = "doc-$name",
        folder: String = IntegrationKit.FOLDER,
    ): ScannedFile {
        source.bytes[name] = bytes
        exif?.let { source.exif[name] = it }
        return IntegrationKit.scanned(name, bytes, mime, sizeKnown, lastModified, docId, folder)
    }

    /** Registers photos and makes the folder scan return them. */
    fun scanPhotos(vararg names: String): List<ScannedFile> =
        names.map { photo(it) }.also { list ->
            folders.files.clear()
            folders.files.addAll(list)
        }

    fun insertRun(
        runId: String,
        state: RunState = RunState.RUNNING,
        startedAt: Long = clock.nowMillis(),
        finishedAt: Long? = null,
    ) = runBlocking { db.batchRunDao().insertIfAbsent(BatchRunEntity(runId, state, startedAt = startedAt, finishedAt = finishedAt)) }

    fun ctx(runId: String = "run-1") =
        RunContext(runId, IntegrationKit.FOLDER, IntegrationKit.REGION, IntegrationKit.BUCKET, IntegrationKit.PREFIX, 0.5f, classifier)

    fun process(
        file: ScannedFile,
        runId: String = "run-1",
    ) = runBlocking { processor.process(file, ctx(runId)) }

    fun record(
        file: ScannedFile,
        folder: String = IntegrationKit.FOLDER,
    ): PhotoRecordEntity? = runBlocking { db.photoRecordDao().findByDoc(folder, file.documentId) }

    fun runRow(runId: String): BatchRunEntity? = runBlocking { db.batchRunDao().findById(runId) }

    fun count(table: String): Int =
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use {
            it.moveToFirst()
            it.getInt(0)
        }

    /** Seeds an UPLOADED record as an earlier run would have left it. */
    fun seedUploaded(
        folder: String,
        docId: String,
        attempts: Int = 2,
        createdAt: Long = 500L,
        updatedAt: Long = 600L,
    ): PhotoRecordEntity =
        runBlocking {
            db.batchRunDao().insertIfAbsent(BatchRunEntity("seed-run", RunState.SUCCEEDED, startedAt = 1, finishedAt = 2))
            val r = db.photoRecordDao().upsertPending(PhotoMeta(folder, docId, "$docId.jpg", "image/jpeg", 3, 0), "seed-run", createdAt)
            db.photoRecordDao().markUploaded(r.id, attempts, updatedAt)
            checkNotNull(db.photoRecordDao().findById(r.id))
        }

    fun run(
        runId: String,
        host: TestHost = TestHost(),
    ) = runBlocking { runner.run(runId, host) }

    /** Replaces the DataStore with a new one over the same file (an app restart). */
    fun reopenStore() {
        check(customStore == null) { "a custom store cannot be reopened" }
        runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        scope = newScope()
        store = createStore()
        settings = SettingsRepository(store)
    }

    // ---- ServiceLocator ----

    /** Points [ServiceLocator] (an object) at this environment, for the module and the worker. */
    fun stubServiceLocator() {
        mockkObject(ServiceLocator)
        every { ServiceLocator.settings } answers { settings }
        every { ServiceLocator.scheduler } answers { moduleScheduler }
        every { ServiceLocator.credentials } answers { credentials }
        every { ServiceLocator.database } answers { db }
        every { ServiceLocator.clock } answers { clock }
        every { ServiceLocator.logger } answers { logger }
        every { ServiceLocator.batchRunner } answers { runner }
    }

    // ---- WorkManager helpers ----

    fun workInfos(): List<WorkInfo> = realWm.getWorkInfosForUniqueWork(BatchScheduler.UNIQUE_WORK_NAME).get()

    fun workState(runId: String): WorkInfo.State? = realWm.getWorkInfoById(UUID.fromString(runId)).get()?.state

    /** Lets the held job run (the real BatchWorker over [runner]) and waits for it to finish. */
    fun releaseAndAwait(
        runId: String,
        timeoutMs: Long = 20_000,
    ): WorkInfo.State {
        stubServiceLocator()
        val id = UUID.fromString(runId)
        checkNotNull(WorkManagerTestInitHelper.getTestDriver(appContext)).setAllConstraintsMet(id)
        var state: WorkInfo.State? = null
        Wait.until("work $runId to finish", timeoutMs) {
            state = workState(runId)
            state?.isFinished == true
        }
        return checkNotNull(state)
    }

    /** Runs one [BatchWorker] directly (no WorkManager scheduling) and returns its run ID and result. */
    fun workerResult(context: Context = appContext): Pair<String, ListenableWorker.Result> {
        stubServiceLocator()
        val worker = TestListenableWorkerBuilder<BatchWorker>(context).build()
        val result = runBlocking { worker.doWork() }
        return worker.id.toString() to result
    }

    // ---- observed run ----

    class Observed(
        val runId: String,
        val rows: CopyOnWriteArrayList<BatchRunEntity>,
        val host: TestHost,
    )

    /**
     * Enqueues a run and executes it on the real runner while collecting `observeLatest()`. Every
     * publish waits until the collector has seen that state, so no write is conflated away.
     */
    fun runObserved(host: TestHost = TestHost()): Observed =
        runBlocking {
            val rows = CopyOnWriteArrayList<BatchRunEntity>()
            val subscribed = CompletableDeferred<Unit>()
            val collector =
                launch(Dispatchers.IO) {
                    db
                        .batchRunDao()
                        .observeLatest()
                        .onEach { if (!subscribed.isCompleted) subscribed.complete(Unit) }
                        .filterNotNull()
                        .distinctUntilChanged()
                        .collect { rows += it }
                }
            withTimeout(10_000) { subscribed.await() }
            val runId = scheduler.enqueue()
            awaitRows(rows) { r -> r.state == RunState.QUEUED }
            host.onPublish = { s ->
                awaitRows(rows) { r ->
                    r.runId == s.runId && r.state == RunState.RUNNING && r.total == s.total && r.uploaded == s.uploaded &&
                        r.failed == s.failed && r.unknownCount == s.unknown
                }
            }
            runner.run(runId, host)
            awaitRows(rows) { r -> !r.state.isActive }
            collector.cancelAndJoin()
            Observed(runId, rows, host)
        }

    private suspend fun awaitRows(
        rows: List<BatchRunEntity>,
        cond: (BatchRunEntity) -> Boolean,
    ) {
        withTimeout(10_000) {
            while (rows.none(cond)) delay(5)
        }
    }

    override fun close() {
        runCatching { if (dbLazy.isInitialized()) db.close() }
        runCatching { scope.coroutineContext[Job]?.cancel() }
    }

    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun createStore(): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(scope = scope) {
            File(dir, "settings.preferences_pb")
        }

    private fun hold(request: OneTimeWorkRequest) {
        // WorkManager's test driver starts unconstrained work at once; an unmet constraint keeps it ENQUEUED.
        val spec: Any = checkNotNull(request.javaClass.getMethod("getWorkSpec").invoke(request))
        val field =
            generateSequence<Class<*>>(spec.javaClass) { it.superclass }.firstNotNullOf { c ->
                c.declaredFields.firstOrNull {
                    it.name ==
                        "constraints"
                }
            }
        field.isAccessible = true
        field.set(spec, Constraints.Builder().setRequiresCharging(true).build())
    }
}
