package com.snapsort.testutil

import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import com.facebook.react.uimanager.ThemedReactContext
import com.facebook.react.uimanager.events.BatchEventDispatchedListener
import com.facebook.react.uimanager.events.Event
import com.facebook.react.uimanager.events.EventDispatcher
import com.facebook.react.uimanager.events.EventDispatcherListener
import com.snapsort.MainActivity
import com.snapsort.bridge.SnapCameraView
import com.snapsort.camera.CaptureOutcome
import com.snapsort.camera.PhotoCapturer
import com.snapsort.common.ServiceLocator
import java.util.concurrent.CopyOnWriteArrayList

/** What the view sent to JS, decoded from the React Native events. */
sealed interface CameraSignal {
    /** `onCaptureResult` */
    data class Result(
        val outcome: CaptureOutcome,
        val atNanos: Long,
    ) : CameraSignal

    /** `onCameraError` */
    data class Error(
        val code: String,
        val atNanos: Long,
    ) : CameraSignal

    /** `onCameraReadyChange` */
    data class Ready(
        val ready: Boolean,
        val atNanos: Long,
    ) : CameraSignal
}

/** Records the events the view dispatches (the real dispatcher would send them to JS). */
class RecordingEventDispatcher : EventDispatcher {
    val signals = CopyOnWriteArrayList<CameraSignal>()

    val results: List<CameraSignal.Result> get() = signals.filterIsInstance<CameraSignal.Result>()
    val errors: List<CameraSignal.Error> get() = signals.filterIsInstance<CameraSignal.Error>()

    /** Every `onCameraReadyChange`, in the order they arrived. */
    val readyChanges: List<CameraSignal.Ready> get() = signals.filterIsInstance<CameraSignal.Ready>()

    override fun dispatchEvent(event: Event<*>) {
        val now = System.nanoTime()
        // The event classes are internal to the app, and their payload is a private field: read it
        // by reflection (the data maps need React's native library, which this test does not need).
        when (event.javaClass.simpleName) {
            "CaptureResultEvent" -> signals += CameraSignal.Result(field(event, "outcome") as CaptureOutcome, now)
            "CameraErrorEvent" -> signals += CameraSignal.Error(field(event, "code") as String, now)
            "CameraReadyChangeEvent" -> signals += CameraSignal.Ready(field(event, "ready") as Boolean, now)
        }
    }

    override fun dispatchAllEvents() = Unit

    override fun addListener(listener: EventDispatcherListener) = Unit

    override fun removeListener(listener: EventDispatcherListener) = Unit

    override fun addBatchEventDispatchedListener(listener: BatchEventDispatchedListener) = Unit

    override fun removeBatchEventDispatchedListener(listener: BatchEventDispatchedListener) = Unit

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onCatalystInstanceDestroyed() = Unit

    private fun field(
        target: Any,
        name: String,
    ): Any? =
        target.javaClass
            .getDeclaredField(name)
            .apply { isAccessible = true }
            .get(target)
}

/**
 * A real [SnapCameraView] (real CameraX, real PhotoCapturer when given one) put on the screen of the app's
 * Activity, which is the LifecycleOwner CameraX binds to. React Native is not running: the view's
 * context is a [TestReactApplicationContext] whose dispatcher records the events ([dispatcher]).
 */
class CameraRig(
    capturer: PhotoCapturer,
) {
    val dispatcher = RecordingEventDispatcher()
    private val scenario = ActivityScenario.launch(MainActivity::class.java)
    private lateinit var view: SnapCameraView

    init {
        scenario.onActivity { activity ->
            val reactApp = TestReactApplicationContext(activity.applicationContext, activity, dispatcher)
            val themed = ThemedReactContext(reactApp, activity, "CameraRig", SURFACE_ID)
            view = SnapCameraView(themed, capturer, ServiceLocator.logger).apply { id = VIEW_TAG }
            activity.addContentView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    fun setActive(value: Boolean) = scenario.onActivity { view.setActive(value) }

    fun takePhoto() = scenario.onActivity { view.takePhoto() }

    /** CameraX is bound: the view has an ImageCapture to take pictures with (private field of the view). */
    fun isCameraReady(): Boolean {
        var ready = false
        scenario.onActivity {
            ready = SnapCameraView::class.java
                .getDeclaredField("imageCapture")
                .apply { isAccessible = true }
                .get(view) != null
        }
        return ready
    }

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

    private var released = false

    private companion object {
        const val SURFACE_ID = 1
        const val VIEW_TAG = 4100
    }
}
