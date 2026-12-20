package com.snapsort.camera

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.snapsort.common.AppException
import com.snapsort.common.AppLogger
import com.snapsort.common.ErrorCode
import com.snapsort.inference.RawDetection
import com.snapsort.inference.TargetHit
import com.snapsort.inference.TargetMatcher
import com.snapsort.inference.YoloDetector
import java.util.concurrent.atomic.AtomicReference

/** What auto-capture looks for; replaced as a whole when the screen changes it. */
data class AutoCaptureTargets(
    val labels: Set<String>,
    val threshold: Float,
)

/**
 * Auto-capture states sent to JS as `onAutoCaptureStatus.state` (O-05). [SAVING] is set by the view
 * (an auto capture is being saved; the screen holds the shutter meanwhile), the others by the analyzer.
 */
enum class AutoCaptureState(
    val js: String,
) {
    OFF("off"),
    LOADING("loading"),
    WATCHING("watching"),
    WAITING("waiting"),
    SAVING("saving"),
    ERROR("error"),
}

/**
 * Watches camera frames for the user's target labels and says when to take a photo (O-05).
 *
 * Runs on the one analysis thread CameraX calls it on: the model is loaded there on the first frame
 * and must be closed there too ([close], queued on the same executor after the analyzer is removed).
 * CameraX drops frames that arrive while one is analyzed (`STRATEGY_KEEP_ONLY_LATEST`); on top of
 * that, at most one frame per [MIN_INTERVAL_MS] is analyzed, and none while a capture is saving: the
 * trigger needs a few frames a second, and every inference costs CPU, heat and battery (and would
 * compete with the JPEG being saved).
 *
 * @param targets read on every frame; a new value starts the trigger over.
 * @param isBusy a capture is still saving: no new auto capture is fired meanwhile.
 * @param onState state changes (called on the analysis thread).
 * @param onFire take a photo now (called on the analysis thread).
 */
class FrameAnalyzer(
    private val newDetector: () -> YoloDetector,
    private val targets: AtomicReference<AutoCaptureTargets>,
    private val isBusy: () -> Boolean,
    private val onState: (AutoCaptureState, ErrorCode?) -> Unit,
    private val onFire: (TargetHit) -> Unit,
    private val logger: AppLogger,
    private val trigger: AutoCaptureTrigger = AutoCaptureTrigger(),
    private val now: () -> Long = SystemClock::elapsedRealtime,
) : ImageAnalysis.Analyzer {
    private var detector: YoloDetector? = null
    private var failed = false
    private var closed = false
    private var lastTargets: AutoCaptureTargets? = null
    private var lastState: AutoCaptureState? = null
    private var lastAnalyzedAt = Long.MIN_VALUE

    /** Set from the main thread when a fired capture was dropped; read on the analysis thread. */
    @Volatile
    private var rearmRequested = false

    /**
     * The capture fired by [onFire] was not taken (another capture was saving, or the camera had
     * just stopped): watch again, so the target still in view gets photographed after all.
     * Thread-safe: applied on the next frame.
     */
    fun rearm() {
        rearmRequested = true
    }

    override fun analyze(image: ImageProxy) {
        image.use {
            if (closed || failed) return
            val detector = detector ?: load() ?: return
            if (isBusy()) return
            val t = now()
            if (lastAnalyzedAt != Long.MIN_VALUE && t - lastAnalyzedAt < MIN_INTERVAL_MS) return
            lastAnalyzedAt = t
            val bitmap =
                try {
                    it.toUprightBitmap()
                } catch (e: RuntimeException) {
                    logger.w("camera frame could not be read: ${e.message}")
                    return
                }
            onFrame(
                try {
                    detector.detect(bitmap)
                } catch (e: AppException) {
                    // One bad frame is not worth stopping for; the next frame gets a new try.
                    logger.w("camera frame inference failed: ${e.message}")
                    return
                } finally {
                    bitmap.recycle()
                },
                detector.labels,
            )
        }
    }

    /** One analyzed frame's detections (split out so tests need no camera). */
    internal fun onFrame(
        detections: List<RawDetection>,
        labels: List<String>,
    ) {
        val current = targets.get()
        if (current !== lastTargets || rearmRequested) {
            lastTargets = current
            rearmRequested = false
            trigger.reset()
        }
        val hit = TargetMatcher.match(detections, labels, current.labels, current.threshold)
        val fire = trigger.onFrame(hit, isBusy(), now())
        report(
            when (trigger.state) {
                AutoCaptureTrigger.State.WATCHING -> AutoCaptureState.WATCHING
                AutoCaptureTrigger.State.WAITING_FOR_ABSENCE -> AutoCaptureState.WAITING
            },
        )
        if (fire != null) onFire(fire)
    }

    /** Closes the model. Call on the analysis thread, after the analyzer was removed from CameraX. */
    fun close() {
        closed = true
        detector?.close()
        detector = null
    }

    private fun load(): YoloDetector? {
        report(AutoCaptureState.LOADING)
        return try {
            newDetector().also { detector = it }
        } catch (e: AppException) {
            fail(e.errorCode, e)
        } catch (e: RuntimeException) {
            fail(ErrorCode.MODEL_INVALID, e)
        }
    }

    private fun fail(
        code: ErrorCode,
        e: Exception,
    ): YoloDetector? {
        logger.e("auto-capture model could not be loaded", code, e)
        failed = true
        report(AutoCaptureState.ERROR, code)
        return null
    }

    private fun report(
        state: AutoCaptureState,
        error: ErrorCode? = null,
    ) {
        if (state == lastState) return
        lastState = state
        onState(state, error)
    }

    companion object {
        /** At most ~5 analyzed frames a second: enough for [AutoCaptureTrigger]'s 2-frame rule. */
        const val MIN_INTERVAL_MS = 200L
    }

    private fun ImageProxy.toUprightBitmap(): Bitmap {
        val raw = toBitmap()
        val degrees = imageInfo.rotationDegrees
        if (degrees == 0) return raw
        val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(degrees.toFloat()) }, true)
        if (rotated !== raw) raw.recycle()
        return rotated
    }
}
