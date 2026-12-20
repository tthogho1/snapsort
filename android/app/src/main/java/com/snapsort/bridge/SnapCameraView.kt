package com.snapsort.bridge

import android.annotation.SuppressLint
import android.util.Size
import android.view.View
import android.widget.FrameLayout
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.facebook.react.uimanager.ThemedReactContext
import com.facebook.react.uimanager.UIManagerHelper
import com.facebook.react.uimanager.events.Event
import com.snapsort.camera.AutoCaptureState
import com.snapsort.camera.AutoCaptureTargets
import com.snapsort.camera.CaptureOutcome
import com.snapsort.camera.FrameAnalyzer
import com.snapsort.camera.PhotoCapturer
import com.snapsort.common.AppLogger
import com.snapsort.common.ErrorCode
import com.snapsort.common.ServiceLocator
import com.snapsort.data.Settings
import com.snapsort.inference.TargetHit
import com.snapsort.inference.YoloDetector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.OutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The camera preview and still capture (basic-design SCR-02, detailed-design 1-6, 6-5).
 * CameraX runs only while [setActive] is true; it is bound to the Activity's lifecycle, so it also
 * stops while the app is in the background.
 *
 * Auto-capture (O-05): while active, [setAutoCapture] is on and target labels are set, an
 * [ImageAnalysis] analyzer runs a separate model on the preview and takes a photo by itself.
 */
@SuppressLint("ViewConstructor")
class SnapCameraView(
    private val reactContext: ThemedReactContext,
    private val capturer: PhotoCapturer = ServiceLocator.photoCapturer,
    private val logger: AppLogger = ServiceLocator.logger,
    private val newDetector: () -> YoloDetector = ServiceLocator::newCameraDetector,
) : FrameLayout(reactContext) {
    private val previewView =
        PreviewView(reactContext).apply {
            // TextureView-based, so the preview stays inside the React layout (no SurfaceView z-order issues).
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    private val scope: CoroutineScope = MainScope()

    /**
     * Capture callbacks and JPEG encoding run here, never on the UI thread (detailed-design 3-3).
     * Its one thread ends by itself when idle, so it is never shut down: CameraX may still deliver
     * the callback of a capture that was pending when the view was released.
     */
    private val captureExecutor =
        ThreadPoolExecutor(1, 1, EXECUTOR_KEEP_ALIVE_S, TimeUnit.SECONDS, LinkedBlockingQueue()).apply {
            allowCoreThreadTimeOut(true)
        }
    /**
     * Auto-capture analysis runs here, one frame at a time. The analyzer's model is loaded and closed
     * on this thread; like [captureExecutor], it ends by itself when idle and is never shut down.
     */
    private val analysisExecutor =
        ThreadPoolExecutor(1, 1, EXECUTOR_KEEP_ALIVE_S, TimeUnit.SECONDS, LinkedBlockingQueue()).apply {
            allowCoreThreadTimeOut(true)
        }
    private var provider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var imageAnalysis: ImageAnalysis? = null
    private var active = false
    private var capturing: Job? = null

    /** A capture is saving; read by the analysis thread. */
    @Volatile
    private var busy = false

    private var autoCapture = false
    private val targets = AtomicReference(AutoCaptureTargets(emptySet(), Settings.DEFAULT_THRESHOLD))

    /** The analyzer set on [imageAnalysis], if auto-capture runs. Main thread only. */
    private var analyzer: FrameAnalyzer? = null
    private var autoState = AutoCaptureState.OFF

    /** Whether the bound camera is open; reported to JS through `onCameraReadyChange`. */
    private var ready = false
    private var cameraState: LiveData<CameraState>? = null
    private val cameraStateObserver =
        Observer<CameraState> {
            // observe() hands over the last state at once. After a rebind that is the previous
            // session's OPEN, before the camera has actually reopened: only later changes count.
            if (!subscribing) setReady(it.type == CameraState.Type.OPEN)
        }
    private var subscribing = false

    /** Bumped by every bind and unbind: only the latest bind's provider callback may bind the camera. */
    private var bindGeneration = 0

    init {
        addView(previewView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun setActive(value: Boolean) {
        if (value == active) return
        active = value
        if (value) bind() else unbind()
    }

    fun setAutoCapture(value: Boolean) {
        if (value == autoCapture) return
        autoCapture = value
        updateAnalyzer()
    }

    fun setTargetLabels(value: Set<String>) {
        val current = targets.get()
        if (value == current.labels) return
        targets.set(current.copy(labels = value))
        updateAnalyzer()
    }

    fun setThreshold(value: Float) {
        val current = targets.get()
        if (value == current.threshold) return
        targets.set(current.copy(threshold = value))
    }

    /**
     * `takePhoto` command. Every call gets exactly one `onCaptureResult`, so the screen can always
     * leave its saving state: a call while the previous capture is still saving fails at once.
     */
    fun takePhoto() {
        capture(CaptureTrigger.Manual)
    }

    /**
     * Starts a capture. A manual one that cannot start answers with a failure; an auto one is dropped
     * silently (the user did not ask for it) and false is returned, so the analyzer can watch again.
     */
    private fun capture(trigger: CaptureTrigger): Boolean {
        val failure =
            when {
                capturing?.isActive == true -> ErrorCode.E_CAPTURE_FAILED
                imageCapture == null -> ErrorCode.E_CAMERA_UNAVAILABLE
                else -> null
            }
        if (failure != null) {
            if (trigger is CaptureTrigger.Manual) sendResult(CaptureOutcome.Failed(failure), trigger)
            return false
        }
        val capture = imageCapture!!
        previewView.display?.let { capture.targetRotation = it.rotation }
        busy = true
        capturing =
            scope.launch {
                val outcome =
                    try {
                        capturer.capture { out -> capture.takePictureInto(out) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // PhotoCapturer reports failures itself; this only guards the main thread.
                        logger.e("capture crashed", ErrorCode.E_CAPTURE_FAILED, e)
                        CaptureOutcome.Failed(ErrorCode.E_CAPTURE_FAILED)
                    } finally {
                        busy = false
                    }
                sendResult(outcome, trigger)
                // The analyzer reported WAITING when it fired; the screen showed SAVING meanwhile.
                if (trigger is CaptureTrigger.Auto && autoState == AutoCaptureState.SAVING) {
                    setAutoState(AutoCaptureState.WAITING, null)
                }
            }
        return true
    }

    /** Called when React drops the view: stops the camera and any pending work. */
    fun release() {
        active = false
        ready = false // the view is going away: no event to send
        autoState = AutoCaptureState.OFF // likewise
        scope.cancel()
        unbind()
    }

    private fun sendResult(
        outcome: CaptureOutcome,
        trigger: CaptureTrigger,
    ) = dispatch { surface, tag -> CaptureResultEvent(surface, tag, outcome, trigger) }

    /**
     * Starts or stops the analyzer to match the props and the bound camera. Stopping removes it from
     * CameraX and closes its model on the analysis thread, after any frame still being analyzed.
     */
    private fun updateAnalyzer() {
        val analysis = imageAnalysis
        val wanted = active && autoCapture && targets.get().labels.isNotEmpty() && analysis != null
        if (wanted == (analyzer != null)) return
        if (wanted) {
            // Callbacks come from the analysis thread; a stopped analyzer's late ones are ignored.
            lateinit var next: FrameAnalyzer
            next =
                FrameAnalyzer(
                    newDetector = newDetector,
                    targets = targets,
                    isBusy = { busy },
                    onState = { state, error -> post { if (analyzer === next) setAutoState(state, error) } },
                    onFire = { hit -> post { if (analyzer === next) fire(next, hit) } },
                    logger = logger,
                )
            analyzer = next
            analysis!!.setAnalyzer(analysisExecutor, next)
        } else {
            val old = analyzer!!
            analyzer = null
            imageAnalysis?.clearAnalyzer()
            analysisExecutor.execute { old.close() }
            setAutoState(AutoCaptureState.OFF, null)
        }
    }

    private fun fire(
        from: FrameAnalyzer,
        hit: TargetHit,
    ) {
        logger.i("auto-capture: ${hit.label} (${"%.2f".format(hit.score)})")
        if (capture(CaptureTrigger.Auto(hit.label))) {
            setAutoState(AutoCaptureState.SAVING, null)
        } else {
            from.rearm()
        }
    }

    private fun setAutoState(
        state: AutoCaptureState,
        error: ErrorCode?,
    ) {
        if (state == autoState && state != AutoCaptureState.ERROR) return
        autoState = state
        dispatch { surface, tag -> AutoCaptureStatusEvent(surface, tag, state.js, error?.code) }
    }

    private fun bind() {
        val generation = ++bindGeneration
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            // The tab may have been left while the provider was starting, or left and shown again:
            // then a newer bind owns the camera and this callback must not bind it a second time.
            if (!active || generation != bindGeneration) return@addListener
            try {
                val cameraProvider = future.get()
                val owner =
                    reactContext.currentActivity as? LifecycleOwner
                        ?: error("no Activity to bind the camera to")
                val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
                val capture =
                    ImageCapture
                        .Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .build()
                // Bound always, so switching auto-capture on or off never rebinds (no preview flicker);
                // frames are only converted and delivered while an analyzer is set.
                val analysis =
                    ImageAnalysis
                        .Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .setResolutionSelector(
                            ResolutionSelector
                                .Builder()
                                .setResolutionStrategy(
                                    ResolutionStrategy(ANALYSIS_SIZE, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
                                ).build(),
                        ).build()
                cameraProvider.unbindAll()
                val camera = cameraProvider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture, analysis)
                provider = cameraProvider
                imageCapture = capture
                imageAnalysis = analysis
                updateAnalyzer()
                // Binding returns before the camera is open: the shutter waits for the OPEN state.
                cameraState =
                    camera.cameraInfo.cameraState.also {
                        subscribing = true
                        try {
                            it.observe(owner, cameraStateObserver)
                        } finally {
                            subscribing = false
                        }
                    }
            } catch (e: Exception) {
                logger.e("camera could not be started", ErrorCode.E_CAMERA_UNAVAILABLE, e)
                imageCapture = null
                imageAnalysis = null
                val message = e.message ?: e::class.java.simpleName
                dispatch { surface, tag -> CameraErrorEvent(surface, tag, ErrorCode.E_CAMERA_UNAVAILABLE.code, message) }
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun unbind() {
        bindGeneration++
        cameraState?.removeObserver(cameraStateObserver)
        cameraState = null
        setReady(false)
        imageCapture = null
        updateAnalyzer() // active is false here (or the view is released): stops the analyzer
        imageAnalysis = null
        provider?.unbindAll()
        provider = null
    }

    private fun setReady(value: Boolean) {
        if (value == ready) return
        ready = value
        dispatch { surface, tag -> CameraReadyChangeEvent(surface, tag, value) }
    }

    private suspend fun ImageCapture.takePictureInto(out: OutputStream) =
        suspendCancellableCoroutine { cont ->
            takePicture(
                ImageCapture.OutputFileOptions.Builder(out).build(),
                captureExecutor,
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(output: ImageCapture.OutputFileResults) = cont.resume(Unit)

                    override fun onError(exception: ImageCaptureException) = cont.resumeWithException(exception)
                },
            )
        }

    private fun dispatch(build: (surfaceId: Int, viewTag: Int) -> Event<*>) {
        val dispatcher = UIManagerHelper.getEventDispatcherForReactTag(reactContext, id) ?: return
        dispatcher.dispatchEvent(build(UIManagerHelper.getSurfaceId(this), id))
    }

    // React lays out this view but not the children we add, so lay out the preview ourselves.
    private val measureAndLayout =
        Runnable {
            measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
            )
            layout(left, top, right, bottom)
        }

    override fun requestLayout() {
        super.requestLayout()
        post(measureAndLayout)
    }

    private companion object {
        const val EXECUTOR_KEEP_ALIVE_S = 5L

        /** Analysis frames near the model's 640 input; letterboxing scales them anyway. */
        val ANALYSIS_SIZE = Size(640, 480)
    }
}
