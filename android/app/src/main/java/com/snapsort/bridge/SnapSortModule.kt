package com.snapsort.bridge

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.BaseActivityEventListener
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.module.annotations.ReactModule
import com.snapsort.batch.BatchNotifications
import com.snapsort.batch.BatchStatusMapper
import com.snapsort.common.AppException
import com.snapsort.common.AppLanguage
import com.snapsort.common.AppLogger
import com.snapsort.common.ErrorCode
import com.snapsort.common.ServiceLocator
import com.snapsort.data.AutoCaptureSettings
import com.snapsort.inference.ModelLoader
import com.snapsort.pipeline.SafFolderAccess
import com.snapsort.settings.SettingsValidator
import com.snapsort.upload.CredentialsException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/**
 * JS boundary of the native layer (detailed-design 2-4, 6-1). Only converts types, switches
 * threads and maps errors to codes; the logic lives in the classes it calls.
 * Work runs on [Dispatchers.IO]; results go back through Promises.
 */
@ReactModule(name = SnapSortModule.NAME)
class SnapSortModule(
    reactContext: ReactApplicationContext,
) : NativeSnapSortSpec(reactContext) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sl = ServiceLocator
    private val saf by lazy { SafFolderAccess(reactApplicationContext.contentResolver) }

    /** The pending folder pick; only one picker is open at a time. */
    @Volatile
    private var pickPromise: Promise? = null

    private val activityListener =
        object : BaseActivityEventListener() {
            override fun onActivityResult(
                activity: Activity,
                requestCode: Int,
                resultCode: Int,
                data: Intent?,
            ) {
                if (requestCode != PICK_FOLDER_REQUEST) return
                val promise = pickPromise ?: return
                pickPromise = null
                val uri = data?.data
                if (resultCode != Activity.RESULT_OK || uri == null) {
                    promise.resolve(null)
                    return
                }
                scope.launch { promise.settle { saveFolder(uri) } }
            }
        }

    init {
        reactContext.addActivityEventListener(activityListener)
    }

    override fun getName(): String = NAME

    /**
     * Starts forwarding batch progress to JS as `onBatchProgress` (detailed-design 1-1). Follows the
     * latest `batch_run` row, so the final state is sent too (a cancelled run is finalized after
     * WorkManager already reports CANCELLED). Conflated: a slow JS side gets the newest state.
     */
    override fun initialize() {
        super.initialize()
        scope.launch {
            sl.database
                .batchRunDao()
                .observeLatest()
                .filterNotNull()
                .distinctUntilChanged()
                .conflate()
                .catch { e -> sl.logger.e("progress events stopped", ErrorCode.E_UNEXPECTED, e) }
                .collect { run ->
                    try {
                        reactApplicationContext.emitDeviceEvent(
                            EVENT_BATCH_PROGRESS,
                            Mappers.batchStatus(BatchStatusMapper.fromEntity(run), sl.clock.zone()),
                        )
                    } catch (e: Exception) {
                        // One failed event must not end the stream.
                        sl.logger.w("could not send a progress event: ${e.message}", ErrorCode.E_UNEXPECTED)
                    }
                }
        }
    }

    override fun getSettings(promise: Promise) {
        scope.launch { promise.settle { Mappers.settings(sl.settings.current()) } }
    }

    override fun saveSettings(
        input: ReadableMap,
        promise: Promise,
    ) {
        val parsed = Mappers.settingsInput(input)
        scope.launch {
            promise.settle {
                if (sl.scheduler.isActive()) throw AppException(ErrorCode.E_BATCH_RUNNING, "a batch is running")
                val folder = sl.settings.current().targetFolderUri
                val hasFolder = folder != null && saf.hasPersistedPermission(Uri.parse(folder))
                val result = SettingsValidator.validate(parsed, hasFolder)
                result.value?.let {
                    sl.settings.saveS3(it)
                    sl.logger.i("settings saved (pool ${AppLogger.maskPoolId(it.identityPoolId)})")
                }
                Mappers.saveResult(result.errors)
            }
        }
    }

    override fun pickTargetFolder(promise: Promise) {
        val activity = reactApplicationContext.currentActivity
        if (activity == null) {
            promise.reject(ErrorCode.E_NO_ACTIVITY.code, "no activity")
            return
        }
        pickPromise?.reject(ErrorCode.E_PICK_FAILED.code, "another folder pick started")
        pickPromise = promise
        val intent =
            Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
            )
        try {
            activity.startActivityForResult(intent, PICK_FOLDER_REQUEST)
        } catch (e: Exception) {
            pickPromise = null
            sl.logger.e("cannot open the folder picker", ErrorCode.E_PICK_FAILED, e)
            promise.reject(ErrorCode.E_PICK_FAILED.code, e.message, e)
        }
    }

    /**
     * Persists read/write access to the picked folder (write is for camera captures), releases
     * the previous folder's access, and saves it (detailed-design 1-7). Refused while a batch runs.
     */
    private suspend fun saveFolder(uri: Uri): Any {
        // Changing folders releases the old one's access, which a running batch still reads.
        if (sl.scheduler.isActive()) throw AppException(ErrorCode.E_BATCH_RUNNING, "a batch is running")
        val resolver = reactApplicationContext.contentResolver
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            resolver.takePersistableUriPermission(uri, flags)
        } catch (e: SecurityException) {
            throw AppException(ErrorCode.E_PICK_FAILED, "cannot keep access to the folder", e)
        }
        val previous =
            sl.settings
                .current()
                .targetFolderUri
                ?.let(Uri::parse)
        if (previous != null && previous != uri && saf.hasPersistedPermission(previous)) {
            try {
                resolver.releasePersistableUriPermission(previous, flags)
            } catch (e: SecurityException) {
                sl.logger.w("could not release the previous folder: ${e.message}")
            }
        }
        val name = DocumentFile.fromTreeUri(reactApplicationContext, uri)?.name ?: uri.lastPathSegment ?: uri.toString()
        sl.settings.saveTargetFolder(uri.toString(), name)
        sl.logger.i("target folder set: $name")
        return Mappers.folder(uri.toString(), name)
    }

    override fun testConnection(promise: Promise) {
        scope.launch {
            promise.settle {
                try {
                    sl.credentials.fresh()
                    Mappers.connection(null)
                } catch (e: CredentialsException) {
                    sl.logger.w("connection test failed: ${e.message}", ErrorCode.CREDENTIALS_ERROR)
                    Mappers.connection(ErrorCode.CREDENTIALS_ERROR.code)
                }
            }
        }
    }

    override fun getModelInfo(promise: Promise) {
        scope.launch {
            promise.settle {
                val (config, labels) = ModelLoader(reactApplicationContext.assets).readMetadata()
                Arguments.createMap().apply {
                    putString("name", config.name)
                    putString("version", config.version)
                    putInt("numClasses", labels.size)
                    putInt("inputSize", config.inputSize)
                }
            }
        }
    }

    override fun getModelLabels(promise: Promise) {
        scope.launch { promise.settle { Arguments.fromList(modelLabels()) } }
    }

    override fun getAutoCaptureSettings(promise: Promise) {
        scope.launch {
            promise.settle {
                Mappers.autoCapture(sl.settings.currentAutoCapture().onlyKnown(modelLabels()))
            }
        }
    }

    override fun saveAutoCaptureSettings(
        input: ReadableMap,
        promise: Promise,
    ) {
        scope.launch {
            promise.settle {
                val value = Mappers.autoCaptureInput(input).onlyKnown(modelLabels())
                sl.settings.saveAutoCapture(value)
                Mappers.autoCapture(value)
            }
        }
    }

    override fun getLanguageSettings(promise: Promise) {
        scope.launch {
            promise.settle {
                Arguments.createMap().apply {
                    putString("language", sl.settings.currentLanguage().js)
                    putString("deviceLanguage", AppLanguage.device(reactApplicationContext).js)
                }
            }
        }
    }

    override fun saveLanguage(
        language: String,
        promise: Promise,
    ) {
        scope.launch {
            promise.settle {
                val value = requireNotNull(AppLanguage.fromJs(language)) { "unknown language: $language" }
                sl.settings.saveLanguage(value)
                // The batch notification follows the language too (its channel name is shown in system
                // settings). Only cosmetic: the language is saved, so a failure here does not fail the call.
                try {
                    BatchNotifications(reactApplicationContext)
                        .renameChannel(value.resolve(AppLanguage.device(reactApplicationContext)))
                } catch (e: RuntimeException) {
                    sl.logger.w("could not rename the notification channel: ${e.message}")
                }
                null
            }
        }
    }

    private fun modelLabels(): List<String> = ModelLoader(reactApplicationContext.assets).readMetadata().second

    /**
     * Drops labels the current model does not have (the model may have been replaced, F-10) and puts
     * the rest in the model's order: DataStore keeps a set, whose order is not stable.
     */
    private fun AutoCaptureSettings.onlyKnown(known: List<String>) = copy(labels = known.filterTo(LinkedHashSet()) { it in labels })

    override fun startBatch(promise: Promise) {
        scope.launch { promise.settle { sl.scheduler.enqueue() } }
    }

    override fun cancelBatch(promise: Promise) {
        scope.launch {
            promise.settle {
                sl.scheduler.cancel()
                null
            }
        }
    }

    override fun getBatchStatus(promise: Promise) {
        scope.launch {
            promise.settle {
                sl.database
                    .batchRunDao()
                    .latest()
                    ?.let { Mappers.batchStatus(BatchStatusMapper.fromEntity(it), sl.clock.zone()) }
            }
        }
    }

    // Required by NativeEventEmitter; events are sent whether or not JS listens.
    override fun addListener(eventName: String) = Unit

    override fun removeListeners(count: Double) = Unit

    override fun invalidate() {
        reactApplicationContext.removeActivityEventListener(activityListener)
        pickPromise = null
        scope.cancel()
        super.invalidate()
    }

    /** Resolves with [block]'s result; anticipated errors reject with their code, others with E_UNEXPECTED. */
    private suspend fun Promise.settle(block: suspend () -> Any?) {
        try {
            resolve(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppException) {
            // Anticipated, but the cause (e.g. which model file is broken) belongs in the log too.
            sl.logger.w("call rejected: ${e.message}", e.errorCode)
            reject(e.errorCode.code, e.message, e)
        } catch (e: Exception) {
            sl.logger.e("unexpected error in the native module", ErrorCode.E_UNEXPECTED, e)
            reject(ErrorCode.E_UNEXPECTED.code, e.message, e)
        }
    }

    companion object {
        const val NAME = "SnapSort"
        const val EVENT_BATCH_PROGRESS = "onBatchProgress"
        private const val PICK_FOLDER_REQUEST = 0x5a5a
    }
}
