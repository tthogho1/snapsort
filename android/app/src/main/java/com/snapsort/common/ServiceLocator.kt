package com.snapsort.common

import android.content.Context
import androidx.work.WorkManager
import com.snapsort.BuildConfig
import com.snapsort.batch.BatchRunner
import com.snapsort.batch.BatchScheduler
import com.snapsort.camera.CaptureFileNamer
import com.snapsort.camera.PhotoCapturer
import com.snapsort.data.AppDatabase
import com.snapsort.data.SettingsRepository
import com.snapsort.data.settingsDataStore
import com.snapsort.inference.ModelLoader
import com.snapsort.inference.YoloClassifier
import com.snapsort.inference.YoloDetector
import com.snapsort.pipeline.FolderScanner
import com.snapsort.pipeline.ImageLoader
import com.snapsort.pipeline.PhotoProcessor
import com.snapsort.pipeline.SafFolderAccess
import com.snapsort.pipeline.SafPhotoSource
import com.snapsort.upload.AndroidNetworkChecker
import com.snapsort.upload.CognitoCredentialsProvider
import com.snapsort.upload.RetryPolicy
import com.snapsort.upload.S3ClientFactory
import com.snapsort.upload.S3KeyBuilder
import com.snapsort.upload.S3Uploader
import com.snapsort.upload.SdkCognitoApi
import com.snapsort.upload.SdkObjectPutter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Builds the app's dependencies without a DI framework (detailed-design 2-1): lazily created,
 * Application-scoped singletons. Call [init] once from Application.onCreate; workers, the
 * TurboModule and views then read what they need from here.
 *
 * Tests replace [clock] / [ids] before first use.
 */
object ServiceLocator {
    @Volatile
    private var appContext: Context? = null

    /** Application context. Throws if [init] has not run (a wiring bug, not a runtime condition). */
    val context: Context
        get() = checkNotNull(appContext) { "ServiceLocator.init() was not called" }

    var clock: Clock = Clock.SYSTEM
    var ids: IdGenerator = IdGenerator.RANDOM

    val logger: AppLogger get() = AppLogger(clock = clock)

    val database: AppDatabase by lazy { AppDatabase.build(context) }

    val settings: SettingsRepository by lazy { SettingsRepository(context.settingsDataStore) }

    val credentials: CognitoCredentialsProvider by lazy { CognitoCredentialsProvider(settings, SdkCognitoApi(), clock, logger) }

    val uploader: S3Uploader by lazy {
        S3Uploader(AndroidNetworkChecker(context), credentials, SdkObjectPutter(S3ClientFactory(credentials)), RetryPolicy(), logger)
    }

    /** Process-wide scope for fire-and-forget housekeeping (app-start cleanup). */
    val appScope: CoroutineScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.IO) }

    private val safPhotoSource: SafPhotoSource by lazy {
        val saf = SafFolderAccess(context.contentResolver)
        SafPhotoSource(saf, ImageLoader(context.contentResolver), FolderScanner(saf))
    }

    /** Saves camera captures into the target folder (detailed-design 1-6). */
    val photoCapturer: PhotoCapturer by lazy {
        PhotoCapturer(settings, SafFolderAccess(context.contentResolver), CaptureFileNamer(clock), logger)
    }

    /**
     * Loads a separate model for the camera's auto-capture (O-05): [YoloClassifier] belongs to the
     * batch and is not thread-safe. Fewer threads than the batch, so the preview stays smooth.
     * Slow (reads the model): call off the main thread. The caller closes the detector.
     */
    fun newCameraDetector(): YoloDetector = YoloDetector(ModelLoader(context.assets, numThreads = CAMERA_MODEL_THREADS).load())

    private const val CAMERA_MODEL_THREADS = 2

    val scheduler: BatchScheduler by lazy {
        BatchScheduler(WorkManager.getInstance(context), database.batchRunDao(), clock, logger)
    }

    val batchRunner: BatchRunner by lazy {
        val processor =
            PhotoProcessor(
                dao = database.photoRecordDao(),
                source = safPhotoSource,
                keys = S3KeyBuilder(clock, ids),
                uploader = uploader,
                clock = clock,
                logger = logger,
                appVersion = BuildConfig.VERSION_NAME,
            )
        BatchRunner(
            runs = database.batchRunDao(),
            photos = database.photoRecordDao(),
            settings = settings,
            folders = safPhotoSource,
            newClassifier = { YoloClassifier(ModelLoader(context.assets).load()) },
            process = processor::process,
            clock = clock,
            logger = logger,
        )
    }

    fun init(context: Context) {
        appContext = context.applicationContext
    }
}
