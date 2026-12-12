package com.snapsort.bridge

import android.annotation.SuppressLint
import android.view.View
import android.widget.FrameLayout
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.facebook.react.uimanager.ThemedReactContext
import com.facebook.react.uimanager.UIManagerHelper
import com.facebook.react.uimanager.events.Event
import com.snapsort.camera.CaptureOutcome
import com.snapsort.camera.PhotoCapturer
import com.snapsort.common.AppLogger
import com.snapsort.common.ErrorCode
import com.snapsort.common.ServiceLocator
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
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The camera preview and still capture (basic-design SCR-02, detailed-design 1-6, 6-5).
 * CameraX runs only while [setActive] is true; it is bound to the Activity's lifecycle, so it also
 * stops while the app is in the background.
 */
@SuppressLint("ViewConstructor")
class SnapCameraView(
    private val reactContext: ThemedReactContext,
    private val capturer: PhotoCapturer = ServiceLocator.photoCapturer,
    private val logger: AppLogger = ServiceLocator.logger,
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
    private var provider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var active = false
    private var capturing: Job? = null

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

    /**
     * `takePhoto` command. Every call gets exactly one `onCaptureResult`, so the screen can always
     * leave its saving state: a call while the previous capture is still saving fails at once.
     */
    fun takePhoto() {
        if (capturing?.isActive == true) {
            sendResult(CaptureOutcome.Failed(ErrorCode.E_CAPTURE_FAILED))
            return
        }
        val capture = imageCapture
        if (capture == null) {
            sendResult(CaptureOutcome.Failed(ErrorCode.E_CAMERA_UNAVAILABLE))
            return
        }
        previewView.display?.let { capture.targetRotation = it.rotation }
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
                    }
                sendResult(outcome)
            }
    }

    /** Called when React drops the view: stops the camera and any pending work. */
    fun release() {
        active = false
        ready = false // the view is going away: no event to send
        scope.cancel()
        unbind()
    }

    private fun sendResult(outcome: CaptureOutcome) = dispatch { surface, tag -> CaptureResultEvent(surface, tag, outcome) }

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
                cameraProvider.unbindAll()
                val camera = cameraProvider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
                provider = cameraProvider
                imageCapture = capture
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
    }
}
