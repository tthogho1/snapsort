package com.snapsort.testutil

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import com.facebook.react.uimanager.ThemedReactContext
import com.facebook.react.uimanager.events.BatchEventDispatchedListener
import com.facebook.react.uimanager.events.Event
import com.facebook.react.uimanager.events.EventDispatcher
import com.facebook.react.uimanager.events.EventDispatcherListener
import com.snapsort.MainActivity
import com.snapsort.bridge.SnapCameraView
import com.snapsort.camera.AutoCaptureState
import com.snapsort.camera.AutoCaptureTargets
import com.snapsort.camera.CaptureOutcome
import com.snapsort.camera.FrameAnalyzer
import com.snapsort.camera.PhotoCapturer
import com.snapsort.common.ServiceLocator
import com.snapsort.inference.RawDetection
import com.snapsort.inference.YoloDetector
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** What a [SnapCameraView] with auto-capture sent to JS, in the order it arrived. */
sealed interface AutoSignal {
    /** `onCaptureResult` with its `trigger` ("manual" / "auto") and `label`. */
    data class Result(
        val outcome: CaptureOutcome,
        val trigger: String,
        val label: String?,
    ) : AutoSignal

    /** `onAutoCaptureStatus` */
    data class Status(
        val state: String,
        val errorCode: String?,
    ) : AutoSignal

    /** `onCameraReadyChange` */
    data class Ready(
        val ready: Boolean,
    ) : AutoSignal

    /** `onCameraError` */
    data class Error(
        val code: String,
    ) : AutoSignal
}

/** Records the events of the view (see [com.snapsort.testutil.RecordingEventDispatcher], which does not know the auto-capture ones). */
class AutoEventDispatcher : EventDispatcher {
    val signals = CopyOnWriteArrayList<AutoSignal>()

    val results: List<AutoSignal.Result> get() = signals.filterIsInstance<AutoSignal.Result>()
    val statuses: List<AutoSignal.Status> get() = signals.filterIsInstance<AutoSignal.Status>()
    val readyChanges: List<AutoSignal.Ready> get() = signals.filterIsInstance<AutoSignal.Ready>()
    val errors: List<AutoSignal.Error> get() = signals.filterIsInstance<AutoSignal.Error>()

    override fun dispatchEvent(event: Event<*>) {
        // The event classes are internal to the app and their payload is private: read it by reflection.
        when (event.javaClass.simpleName) {
            "CaptureResultEvent" -> {
                val trigger = field(event, "trigger")!!
                signals +=
                    AutoSignal.Result(
                        field(event, "outcome") as CaptureOutcome,
                        field(trigger, "js") as String,
                        if (trigger.javaClass.simpleName == "Auto") field(trigger, "label") as String else null,
                    )
            }

            "AutoCaptureStatusEvent" -> signals += AutoSignal.Status(field(event, "state") as String, field(event, "errorCode") as String?)
            "CameraReadyChangeEvent" -> signals += AutoSignal.Ready(field(event, "ready") as Boolean)
            "CameraErrorEvent" -> signals += AutoSignal.Error(field(event, "code") as String)
        }
    }

    override fun dispatchAllEvents() = Unit

    override fun addListener(listener: EventDispatcherListener) = Unit

    override fun removeListener(listener: EventDispatcherListener) = Unit

    override fun addBatchEventDispatchedListener(listener: BatchEventDispatchedListener) = Unit

    override fun removeBatchEventDispatchedListener(listener: BatchEventDispatchedListener) = Unit

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onCatalystInstanceDestroyed() = Unit

    /** Reads a private field of [target] or of one of its super classes. */
    private fun field(
        target: Any,
        name: String,
    ): Any? {
        var type: Class<*>? = target.javaClass
        while (type != null) {
            val found = type.declaredFields.firstOrNull { it.name == name }
            if (found != null) return found.apply { isAccessible = true }.get(target)
            type = type.superclass
        }
        throw NoSuchFieldException("${target.javaClass.name}.$name")
    }
}

/**
 * A real [SnapCameraView] (real CameraX, real model for auto-capture) put on the screen of the app's Activity,
 * like [CameraRig], but recording the auto-capture events too and with the auto-capture props.
 */
class AutoCaptureRig(
    capturer: PhotoCapturer,
) {
    val dispatcher = AutoEventDispatcher()
    private val scenario = ActivityScenario.launch(MainActivity::class.java)
    private lateinit var view: SnapCameraView
    private var released = false

    init {
        scenario.onActivity { activity ->
            val reactApp = TestReactApplicationContext(activity.applicationContext, activity, dispatcher)
            val themed = ThemedReactContext(reactApp, activity, "AutoCaptureRig", SURFACE_ID)
            view = SnapCameraView(themed, capturer, ServiceLocator.logger).apply { id = VIEW_TAG }
            activity.addContentView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    fun setActive(value: Boolean) = scenario.onActivity { view.setActive(value) }

    fun setAutoCapture(value: Boolean) = scenario.onActivity { view.setAutoCapture(value) }

    fun setTargetLabels(value: Set<String>) = scenario.onActivity { view.setTargetLabels(value) }

    fun setThreshold(value: Float) = scenario.onActivity { view.setThreshold(value) }

    fun takePhoto() = scenario.onActivity { view.takePhoto() }

    /** Takes the view off the screen and releases it (what the destruction of the view does). */
    fun destroyView() {
        scenario.onActivity {
            (view.parent as? ViewGroup)?.removeView(view)
            view.release()
        }
        released = true
    }

    fun close() {
        if (!released) runCatching { scenario.onActivity { view.release() } }
        scenario.close()
    }

    private companion object {
        const val SURFACE_ID = 1
        const val VIEW_TAG = 4200
    }
}

/**
 * Feeds test images to a real [FrameAnalyzer] as camera frames (no camera): the real [YoloDetector] detects each
 * image, and the detections go to the analyzer's `onFrame` (internal, visible to the androidTest of the same module).
 * The frame time is [clock] (100 ms a frame), so "2 seconds without the target" needs no sleep. A fire is
 * handled like the view does: a real [PhotoCapturer] saves [jpeg] into the target folder while the analyzer is busy.
 */
class AutoCaptureFrames(
    private val capturer: PhotoCapturer,
    private val jpeg: ByteArray,
    labelsOfTarget: Set<String>,
    threshold: Float,
) {
    val detector: YoloDetector = ServiceLocator.newCameraDetector()
    val clock = AtomicLong(START_MS)
    val states = CopyOnWriteArrayList<AutoCaptureState>()
    val results = CopyOnWriteArrayList<AutoSignal.Result>()
    private val busy = AtomicBoolean(false)
    private val targets = AtomicReference(AutoCaptureTargets(labelsOfTarget, threshold))
    private val detections = HashMap<String, List<RawDetection>>()

    private val analyzer =
        FrameAnalyzer(
            newDetector = { detector },
            targets = targets,
            isBusy = { busy.get() },
            onState = { state, _ -> states += state },
            onFire = { hit ->
                busy.set(true)
                try {
                    val outcome = runBlocking { capturer.capture { out -> out.write(jpeg) } }
                    results += AutoSignal.Result(outcome, "auto", hit.label)
                } finally {
                    busy.set(false)
                }
            },
            logger = ServiceLocator.logger,
            now = { clock.get() },
        )

    /** The model's labels, in class id order. */
    val labels: List<String> get() = detector.labels

    /** The real model's detections of a test asset image (detected once, then reused for every frame of it). */
    fun detect(image: String): List<RawDetection> =
        detections.getOrPut(image) {
            val bytes = TestSupport.readTestAsset("images/$image")
            val bitmap: Bitmap = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)) { "cannot decode $image" }
            try {
                detector.detect(bitmap)
            } finally {
                bitmap.recycle()
            }
        }

    /** The best score of [label] in [image], or 0 when the model does not see it. */
    fun bestScore(
        image: String,
        label: String,
    ): Float = detect(image).filter { labels.getOrNull(it.classId) == label }.maxOfOrNull { it.score } ?: 0f

    /** Sends [count] frames of [image], [FRAME_MS] apart. */
    fun feed(
        image: String,
        count: Int,
    ) {
        val found = detect(image)
        repeat(count) {
            clock.addAndGet(FRAME_MS)
            analyzer.onFrame(found, labels)
        }
    }

    fun close() {
        detector.close()
    }

    companion object {
        const val START_MS = 10_000L
        const val FRAME_MS = 100L
    }
}
