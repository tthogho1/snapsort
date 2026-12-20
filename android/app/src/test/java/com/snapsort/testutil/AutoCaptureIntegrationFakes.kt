package com.snapsort.testutil

import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.UseCase
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.MutableLiveData
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.JavaOnlyArray
import com.facebook.react.bridge.JavaOnlyMap
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.uimanager.ThemedReactContext
import com.facebook.react.uimanager.UIManagerHelper
import com.facebook.react.uimanager.events.Event
import com.facebook.react.uimanager.events.EventDispatcher
import com.google.common.util.concurrent.ListenableFuture
import com.snapsort.batch.FolderGateway
import com.snapsort.bridge.AutoCaptureStatusEvent
import com.snapsort.bridge.CaptureResultEvent
import com.snapsort.bridge.SnapCameraView
import com.snapsort.camera.CaptureFileNamer
import com.snapsort.camera.FrameAnalyzer
import com.snapsort.camera.PhotoCapturer
import com.snapsort.inference.RawDetection
import com.snapsort.inference.YoloDetector
import com.snapsort.pipeline.FolderScanner
import com.snapsort.pipeline.SafFolderAccess
import com.snapsort.pipeline.ScannedFile
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.io.OutputStream
import java.lang.reflect.Method
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** The short label list of the auto-capture integration tests (class id = index). */
object AutoLabels {
    val LIST = listOf("person", "bicycle", "car", "bus", "cat", "dog")

    fun det(
        label: String,
        score: Float,
    ): RawDetection = RawDetection(LIST.indexOf(label).also { require(it >= 0) { "unknown label $label" } }, score)
}

/**
 * The camera model's factory (`newDetector` of [SnapCameraView]) with a fake detector: [current] is what
 * `detect` returns for the frame being analyzed. Records on which thread the model was loaded and closed.
 */
class ScriptedDetectors {
    val created = AtomicInteger()
    val detectCalls = AtomicInteger()
    val loadThreads = CopyOnWriteArrayList<Thread>()
    val closeThreads = CopyOnWriteArrayList<Thread>()

    /** Thrown by the factory (a model that cannot be loaded). */
    @Volatile var failure: Throwable? = null

    @Volatile var current: List<RawDetection> = emptyList()

    val factory: () -> YoloDetector = {
        created.incrementAndGet()
        loadThreads += Thread.currentThread()
        failure?.let { throw it }
        mockk<YoloDetector>().also { d ->
            every { d.labels } returns AutoLabels.LIST
            every { d.detect(any()) } answers {
                detectCalls.incrementAndGet()
                current
            }
            every { d.close() } answers {
                closeThreads += Thread.currentThread()
                Unit
            }
        }
    }
}

/**
 * A real [SnapCameraView] (Robolectric, attached to a resumed Activity) over a real [PhotoCapturer],
 * [SafFolderAccess] and [TestDocumentProvider]. Only the boundaries are replaced:
 * - CameraX is not bound: the provider is a mock, and `ImageCapture.takePicture` is a mock that writes
 *   [JPEG] into the stream the view hands it (or parks the write until [releaseHeld]).
 * - The frames of `ImageAnalysis` are fed by [frame] straight into the [FrameAnalyzer] the view set, on the
 *   view's own analysis thread; the model is a [ScriptedDetectors] fake and the frame time is [clockMs].
 * - Events go to a mocked EventDispatcher and are collected in [events].
 * The analyzer samples at most every 200 ms, so frames are fed [STEP_MS] apart.
 */
class AutoCaptureRig(
    dir: File,
    zone: ZoneId = TOKYO,
    withTarget: Boolean = true,
    val detectors: ScriptedDetectors = ScriptedDetectors(),
    private val labels: Set<String> = setOf("bus"),
    private val threshold: Float = 0.5f,
) : AutoCloseable {
    class Pending(
        val out: OutputStream,
        val callback: ImageCapture.OnImageSavedCallback,
    )

    val env = IntegrationEnv(dir, zone)
    val docs = TestDocumentProvider()
    val saf = SafFolderAccess(docs.resolver)
    val capturer = PhotoCapturer(env.settings, saf, CaptureFileNamer(env.clock), env.logger)
    val tree: Uri get() = docs.tree("A")
    val events = CopyOnWriteArrayList<Event<*>>()

    /** `takePicture` calls whose write is parked (see [holdWrites]). */
    val pending = CopyOnWriteArrayList<Pending>()
    val takePictureCalls = AtomicInteger()

    /** While true, `takePicture` parks the write; [releaseHeld] completes it. */
    @Volatile var holdWrites = false

    /** While true, `takePicture` fails with a file I/O error instead of writing. */
    @Volatile var writeFails = false

    @Volatile var clockMs = 100_000L

    private val dispatcher = mockk<EventDispatcher>(relaxed = true)
    private val reactApp = mockk<ReactApplicationContext>(relaxed = true)
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
    private val owner: ComponentActivity = controller.get()
    val view: SnapCameraView
    private val imageCapture = mockk<ImageCapture>(relaxed = true)
    private val clockFn: () -> Long = { clockMs }

    init {
        env.clock.now = NOW
        docs.addFolder("A")
        if (withTarget) {
            docs.grant("A")
            runBlocking { env.settings.saveTargetFolder(tree.toString(), "A") }
        }
        mockkStatic(Arguments::class)
        every { Arguments.createMap() } answers { JavaOnlyMap() }
        every { Arguments.createArray() } answers { JavaOnlyArray() }
        mockkStatic(UIManagerHelper::class)
        every { UIManagerHelper.getEventDispatcherForReactTag(any(), any()) } returns dispatcher
        every { UIManagerHelper.getSurfaceId(any<View>()) } returns SURFACE
        every { dispatcher.dispatchEvent(any()) } answers {
            events.add(firstArg())
            Unit
        }
        every { reactApp.currentActivity } returns owner
        val context = ThemedReactContext(reactApp, env.appContext)
        view = SnapCameraView(context, capturer, env.logger, detectors.factory).apply { id = TAG }
        every { imageCapture.takePicture(any<ImageCapture.OutputFileOptions>(), any<Executor>(), any<ImageCapture.OnImageSavedCallback>()) } answers {
            takePictureCalls.incrementAndGet()
            val p = Pending(outputStreamOf(firstArg()), thirdArg())
            if (holdWrites) pending += p else finish(p)
            Unit
        }
        owner.addContentView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        controller.start().postCreate(null).resume().visible()
        idle()
        check(view.isAttachedToWindow) { "the view must be attached so that post() reaches the main looper" }
    }

    // ---- camera ----

    /** Sets the props and starts the camera (the provider and CameraX use cases are mocked or unbound). */
    fun start() {
        val future = mockk<ListenableFuture<ProcessCameraProvider>>(relaxed = true)
        val provider = mockk<ProcessCameraProvider>(relaxed = true)
        val camera = mockk<Camera>()
        val info = mockk<CameraInfo>()
        every { camera.cameraInfo } returns info
        every { info.cameraState } returns MutableLiveData<CameraState>()
        every { future.get() } returns provider
        every { future.addListener(any(), any()) } answers { firstArg<Runnable>().run() }
        every { provider.bindToLifecycle(any<LifecycleOwner>(), any<CameraSelector>(), *anyVararg<UseCase>()) } returns camera
        mockkObject(ProcessCameraProvider.Companion)
        every { ProcessCameraProvider.getInstance(any()) } returns future

        view.setTargetLabels(labels)
        view.setThreshold(threshold)
        view.setAutoCapture(true)
        view.setActive(true)
        // The bind created a real (unbound) ImageCapture; the shutter works on the mock from here on.
        setField("imageCapture", imageCapture)
        idle()
    }

    // ---- frames ----

    /** Feeds one frame [stepMs] after the previous one, on the analysis thread, and (by default) lets the main thread settle. */
    fun frame(
        detections: List<RawDetection>,
        quiesce: Boolean = true,
        stepMs: Long = STEP_MS,
    ) {
        clockMs += stepMs
        val analyzer = checkNotNull(analyzer()) { "no analyzer is set on the view" }
        useClock(analyzer)
        detectors.current = detections
        analyzeOnAnalysisThread(analyzer)
        if (quiesce) quiesce()
    }

    fun frames(
        count: Int,
        detections: List<RawDetection>,
    ) = repeat(count) { frame(detections) }

    /** The analyzer the view has set on CameraX (null while auto-capture is not running). */
    fun analyzer(): FrameAnalyzer? = getField("analyzer")

    /** Runs [FrameAnalyzer.analyze] of [analyzer] on the view's analysis thread and waits for it. */
    fun analyzeOnAnalysisThread(analyzer: FrameAnalyzer) {
        analysisExecutor().submit(Callable { analyzer.analyze(frameProxy()) }).get(TIMEOUT_S, TimeUnit.SECONDS)
    }

    /** Waits until the analysis thread has run everything queued before (e.g. the model's close). */
    fun drainAnalysis() {
        analysisExecutor().submit(Callable { Unit }).get(TIMEOUT_S, TimeUnit.SECONDS)
    }

    private fun analysisExecutor(): ThreadPoolExecutor = getField("analysisExecutor")

    private fun useClock(analyzer: FrameAnalyzer) {
        val f = FrameAnalyzer::class.java.getDeclaredField("now")
        f.isAccessible = true
        f.set(analyzer, clockFn)
    }

    private fun frameProxy(): ImageProxy =
        mockk<ImageProxy>(relaxed = true).also { p ->
            every { p.toBitmap() } returns Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
            every { p.imageInfo.rotationDegrees } returns 0
        }

    // ---- main thread ----

    fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun captureJob(): Job? = getField("capturing")

    /**
     * Runs the main looper until nothing is left to do: every posted notification handled, and no capture
     * in progress except one parked by [holdWrites].
     */
    fun quiesce(timeoutMs: Long = 10_000) {
        val end = System.nanoTime() + timeoutMs * 1_000_000
        var calm = 0
        while (calm < 3) {
            idle()
            if (captureJob()?.isActive != true || pending.isNotEmpty()) {
                calm++
            } else {
                calm = 0
                Thread.sleep(2)
            }
            if (System.nanoTime() > end) throw AssertionError("timeout waiting for the camera view to settle")
        }
    }

    /** Stops parking and completes the parked writes. */
    fun releaseHeld() {
        holdWrites = false
        val parked = pending.toList()
        pending.clear()
        parked.forEach { finish(it) }
        quiesce()
    }

    private fun finish(p: Pending) {
        if (writeFails) {
            p.callback.onError(ImageCaptureException(ImageCapture.ERROR_FILE_IO, "disk full", null))
        } else {
            p.out.write(JPEG)
            p.callback.onImageSaved(mockk(relaxed = true))
        }
    }

    // ---- events ----

    private fun method(
        target: Any,
        name: String,
    ): Method {
        var c: Class<*>? = target.javaClass
        while (c != null) {
            c.declaredMethods.firstOrNull { it.name == name && it.parameterCount == 0 }?.let { return it.apply { isAccessible = true } }
            c = c.superclass
        }
        error("no method $name on ${target.javaClass}")
    }

    private fun data(event: Event<*>): Map<String, Any?> = (method(event, "getEventData").invoke(event) as JavaOnlyMap).toHashMap()

    private fun name(event: Event<*>): String = method(event, "getEventName").invoke(event) as String

    /** `state` of every onAutoCaptureStatus event, in order. */
    fun states(): List<String> = statuses().map { it["state"] as String }

    /** `{state, errorCode}` of every onAutoCaptureStatus event. */
    fun statuses(): List<Map<String, Any?>> = events.filter { name(it) == AutoCaptureStatusEvent.NAME }.map { data(it) }

    /** Every onCaptureResult event's data. */
    fun results(): List<Map<String, Any?>> = events.filter { name(it) == CaptureResultEvent.NAME }.map { data(it) }

    fun autoResults() = results().filter { it["trigger"] == "auto" }

    fun manualResults() = results().filter { it["trigger"] == "manual" }

    // ---- files, batch ----

    fun names(): List<String> = docs.names("A")

    fun scan(): List<ScannedFile> = FolderScanner(saf, sdkInt = 34).scan(tree)

    /** Settings complete for a batch run, and the batch runner scanning the provider with the real scanner. */
    fun readyForBatch() {
        env.saveCompleteSettings(folder = tree.toString())
        env.foldersOverride =
            object : FolderGateway {
                override fun hasPermission(treeUri: String) = saf.hasPersistedPermission(Uri.parse(treeUri))

                override fun scan(treeUri: String): List<ScannedFile> = FolderScanner(saf, sdkInt = 34).scan(Uri.parse(treeUri))
            }
    }

    // ---- reflection into the view ----

    @Suppress("UNCHECKED_CAST")
    private fun <T> getField(name: String): T {
        val f = SnapCameraView::class.java.getDeclaredField(name)
        f.isAccessible = true
        return f.get(view) as T
    }

    private fun setField(
        name: String,
        value: Any?,
    ) {
        val f = SnapCameraView::class.java.getDeclaredField(name)
        f.isAccessible = true
        f.set(view, value)
    }

    private fun outputStreamOf(options: ImageCapture.OutputFileOptions): OutputStream {
        val getter = options.javaClass.declaredMethods.firstOrNull { it.name == "getOutputStream" && it.parameterCount == 0 }
        if (getter != null) {
            getter.isAccessible = true
            return getter.invoke(options) as OutputStream
        }
        val field = options.javaClass.declaredFields.first { it.name == "mOutputStream" }
        field.isAccessible = true
        return field.get(options) as OutputStream
    }

    override fun close() {
        runCatching { view.release() }
        runCatching { idle() }
        runCatching { controller.pause().stop().destroy() }
        runCatching { docs.close() }
        runCatching { env.close() }
    }

    companion object {
        const val SURFACE = 1
        const val TAG = 42
        const val STEP_MS = 200L
        const val TIMEOUT_S = 10L
        const val NAME = "SNAP_20261220_103015.jpg"
        val TOKYO: ZoneId = ZoneOffset.ofHours(9)
        val NOW: Long = OffsetDateTime.parse("2026-12-20T10:30:15+09:00").toInstant().toEpochMilli()
        val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)
    }
}
