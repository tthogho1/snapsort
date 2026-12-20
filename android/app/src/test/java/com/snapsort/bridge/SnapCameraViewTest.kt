package com.snapsort.bridge

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.MutableLiveData
import androidx.test.core.app.ApplicationProvider
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.JavaOnlyArray
import com.facebook.react.bridge.JavaOnlyMap
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReadableArray
import com.facebook.react.uimanager.ThemedReactContext
import com.facebook.react.uimanager.UIManagerHelper
import com.facebook.react.uimanager.annotations.ReactProp
import com.facebook.react.uimanager.events.Event
import com.facebook.react.uimanager.events.EventDispatcher
import com.google.common.util.concurrent.ListenableFuture
import com.snapsort.camera.AutoCaptureState
import com.snapsort.camera.AutoCaptureTargets
import com.snapsort.camera.CaptureOutcome
import com.snapsort.camera.FrameAnalyzer
import com.snapsort.camera.PhotoCapturer
import com.snapsort.common.AppLogger
import com.snapsort.common.ErrorCode
import com.snapsort.data.Settings
import com.snapsort.inference.TargetHit
import com.snapsort.inference.YoloDetector
import com.snapsort.testutil.AutoCaptureFakes
import com.snapsort.testutil.LogBox
import com.snapsort.testutil.TestClock
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Method
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import androidx.camera.core.CameraState.Type as T

/**
 * docs/tests/unit/snap-camera-view.md (UT-SCV-001..031). CameraX is never bound: "ready to capture" is
 * made by setting the private `imageCapture` field, and the provider start-up is a ListenableFuture
 * whose listener the test runs by hand. Events are collected from a mocked EventDispatcher.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SnapCameraViewTest {
    private companion object {
        const val SURFACE = 1
        const val TAG = 42
        const val SAVED = "SNAP_20261207_140509.jpg"
    }

    private val main = StandardTestDispatcher()
    private val events = CopyOnWriteArrayList<Event<*>>()
    private val dispatcher = mockk<EventDispatcher>(relaxed = true)

    @Before
    fun setUp() {
        Dispatchers.setMain(main)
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
    }

    @After
    fun tearDown() {
        unmockkAll()
        Dispatchers.resetMain()
    }

    // ---- helpers ----

    private inner class Rig {
        val capturer = mockk<PhotoCapturer>()
        val logs = LogBox()
        val reactApp = mockk<ReactApplicationContext>(relaxed = true)
        val context = ThemedReactContext(reactApp, ApplicationProvider.getApplicationContext<Context>())
        val view = SnapCameraView(context, capturer, logs.logger(TestClock())).apply { id = TAG }

        /** The camera is "bound": the view can capture. */
        fun ready() = setImageCapture(view, mockk<ImageCapture>(relaxed = true))
    }

    private fun setImageCapture(
        view: SnapCameraView,
        value: ImageCapture?,
    ) = SnapCameraView::class.java
        .getDeclaredField("imageCapture")
        .apply { isAccessible = true }
        .set(view, value)

    private fun imageCapture(view: SnapCameraView): Any? =
        SnapCameraView::class.java
            .getDeclaredField("imageCapture")
            .apply { isAccessible = true }
            .get(view)

    private fun advance() = main.scheduler.advanceUntilIdle()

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

    /** `getEventData()` is protected in React's Event, so it is called by reflection. */
    private fun data(event: Event<*>): Map<String, Any?> = (method(event, "getEventData").invoke(event) as JavaOnlyMap).toHashMap()

    private fun eventName(event: Event<*>): String = method(event, "getEventName").invoke(event) as String

    private fun intOf(
        event: Event<*>,
        getter: String,
    ): Int = method(event, getter).invoke(event) as Int

    private fun result(
        ok: Boolean,
        fileName: String?,
        errorCode: String?,
    ) = mapOf("ok" to ok, "fileName" to fileName, "errorCode" to errorCode, "trigger" to "manual", "label" to null)

    private fun failed(code: ErrorCode) = result(false, null, code.code)

    private fun savedData(name: String = SAVED) = result(true, name, null)

    private fun eventData() = events.map { data(it) }

    /** A provider start-up that never finishes by itself: the test runs the listener. */
    private class Startup {
        val future = mockk<ListenableFuture<ProcessCameraProvider>>(relaxed = true)
        val listener = slot<Runnable>()

        init {
            mockkObject(ProcessCameraProvider.Companion)
            every { ProcessCameraProvider.getInstance(any()) } returns future
            every { future.addListener(capture(listener), any()) } just Runs
        }

        fun runListener() = listener.captured.run()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /**
     * A provider whose bind returns a mock Camera with a MutableLiveData `cameraState` (UT-SCV-017..029).
     * The Activity is a real, resumed ComponentActivity, so LiveData observers are active (STARTED+).
     * Values are pushed on the main thread (Robolectric's test thread) and then the main looper is idled.
     */
    private inner class CamRig {
        val rig = Rig()
        val startup = Startup()
        val provider = mockk<ProcessCameraProvider>(relaxed = true)
        val camera = mockk<Camera>()
        val info = mockk<CameraInfo>()
        val live = MutableLiveData<CameraState>()
        val owner: ComponentActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val view get() = rig.view

        init {
            every { camera.cameraInfo } returns info
            every { info.cameraState } returns live
            every { startup.future.get() } returns provider
            every {
                provider.bindToLifecycle(any<LifecycleOwner>(), any<CameraSelector>(), *anyVararg<UseCase>())
            } returns camera
            every { rig.reactApp.currentActivity } returns owner
        }

        /** setActive(true) and run the provider listener: bound, state not yet pushed. */
        fun start() {
            view.setActive(true)
            startup.runListener()
            idle()
        }

        fun push(type: CameraState.Type) {
            live.value = CameraState.create(type)
            idle()
        }
    }

    /** `ready` values of the onCameraReadyChange events only (other events are ignored). */
    private fun readyValues(): List<Any?> = events.filter { eventName(it) == CameraReadyChangeEvent.NAME }.map { data(it)["ready"] }

    private fun cameraErrorCount() = events.count { eventName(it) == CameraErrorEvent.NAME }

    private fun resultEvents() = events.filter { eventName(it) == CaptureResultEvent.NAME }

    // ---- 3-1. takePhoto ----

    @Test
    fun `UT-SCV-001 カメラが未起動なら E_CAMERA_UNAVAILABLE を 1 回返す`() {
        val rig = Rig()

        rig.view.takePhoto()

        assertEquals("UT-SCV-001 events", listOf(failed(ErrorCode.E_CAMERA_UNAVAILABLE)), eventData())
        coVerify(exactly = 0) { rig.capturer.capture(any()) }
    }

    @Test
    fun `UT-SCV-002 保存中に takePhoto を呼ぶと E_CAPTURE_FAILED を返し、保存は続く`() {
        val rig = Rig().also { it.ready() }
        val gate = CompletableDeferred<CaptureOutcome>()
        coEvery { rig.capturer.capture(any()) } coAnswers { gate.await() }

        rig.view.takePhoto()
        advance()
        rig.view.takePhoto()

        assertEquals("UT-SCV-002 second call fails at once", listOf(failed(ErrorCode.E_CAPTURE_FAILED)), eventData())
        coVerify(exactly = 1) { rig.capturer.capture(any()) }

        gate.complete(CaptureOutcome.Saved(SAVED))
        advance()

        assertEquals("UT-SCV-002 events", listOf(failed(ErrorCode.E_CAPTURE_FAILED), savedData()), eventData())
        coVerify(exactly = 1) { rig.capturer.capture(any()) }
    }

    @Test
    fun `UT-SCV-003 撮影が終わると次の takePhoto を受け付ける`() {
        val rig = Rig().also { it.ready() }
        coEvery { rig.capturer.capture(any()) } returnsMany
            listOf(CaptureOutcome.Failed(ErrorCode.E_CAPTURE_FAILED), CaptureOutcome.Saved(SAVED))

        rig.view.takePhoto()
        advance()
        rig.view.takePhoto()
        advance()

        coVerify(exactly = 2) { rig.capturer.capture(any()) }
        assertEquals("UT-SCV-003 events", listOf(failed(ErrorCode.E_CAPTURE_FAILED), savedData()), eventData())
    }

    @Test
    fun `UT-SCV-004 PhotoCapturer の結果をそのままイベントにする`() {
        val cases =
            listOf(
                CaptureOutcome.Saved(SAVED) to savedData(),
                CaptureOutcome.Saved("SNAP_20261207_140509_1.jpg") to savedData("SNAP_20261207_140509_1.jpg"),
                CaptureOutcome.Failed(ErrorCode.E_FOLDER_NOT_SET) to failed(ErrorCode.E_FOLDER_NOT_SET),
                CaptureOutcome.Failed(ErrorCode.FOLDER_PERMISSION_LOST) to failed(ErrorCode.FOLDER_PERMISSION_LOST),
                CaptureOutcome.Failed(ErrorCode.E_CAPTURE_FAILED) to failed(ErrorCode.E_CAPTURE_FAILED),
            )
        for ((outcome, expected) in cases) {
            events.clear()
            val rig = Rig().also { it.ready() }
            coEvery { rig.capturer.capture(any()) } returns outcome

            rig.view.takePhoto()
            advance()

            assertEquals("UT-SCV-004 $outcome", listOf(expected), eventData())
            assertEquals("UT-SCV-004 $outcome surfaceId", SURFACE, intOf(events.single(), "getSurfaceId"))
            assertEquals("UT-SCV-004 $outcome viewTag", TAG, intOf(events.single(), "getViewTag"))
            verify { UIManagerHelper.getEventDispatcherForReactTag(rig.context, TAG) }
        }
    }

    @Test
    fun `UT-SCV-005 想定外の例外でも E_CAPTURE_FAILED の結果を返し、ログを残す`() {
        val rig = Rig().also { it.ready() }
        val boom = IllegalStateException("boom")
        coEvery { rig.capturer.capture(any()) } throws boom andThen CaptureOutcome.Saved(SAVED)

        rig.view.takePhoto()
        advance()

        assertEquals("UT-SCV-005 first", listOf(failed(ErrorCode.E_CAPTURE_FAILED)), eventData())
        val errors = rig.logs.at(AppLogger.Level.ERROR)
        assertEquals("UT-SCV-005 one ERROR", 1, errors.size)
        assertTrue("UT-SCV-005 message", errors[0].message.contains("capture crashed"))
        assertTrue("UT-SCV-005 code", errors[0].message.contains("code=E_CAPTURE_FAILED"))
        assertSame("UT-SCV-005 exception attached", boom, errors[0].error)

        rig.view.takePhoto()
        advance()

        coVerify(exactly = 2) { rig.capturer.capture(any()) }
        assertEquals("UT-SCV-005 second is accepted", savedData(), eventData().last())
    }

    @Test
    fun `UT-SCV-006 release 後は結果を返さず、撮影を取り消す`() {
        val rig = Rig().also { it.ready() }
        val gate = CompletableDeferred<CaptureOutcome>()
        var cancelled = false
        coEvery { rig.capturer.capture(any()) } coAnswers {
            try {
                gate.await()
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            }
        }

        rig.view.takePhoto()
        advance()
        rig.view.release()
        advance()

        assertTrue("UT-SCV-006 capture was cancelled", cancelled)
        assertTrue("UT-SCV-006 no event", events.isEmpty())

        rig.view.takePhoto()
        assertEquals("UT-SCV-006 after release", listOf(failed(ErrorCode.E_CAMERA_UNAVAILABLE)), eventData())
    }

    // ---- 3-2. setActive ----

    @Test
    fun `UT-SCV-007 setActive は同じ値の繰り返しでは何もしない`() {
        val rig = Rig()
        val startup = Startup()

        rig.view.setActive(false)
        rig.view.setActive(true)
        rig.view.setActive(true)
        rig.ready()
        rig.view.setActive(false)
        rig.view.setActive(false)

        verify(exactly = 1) { ProcessCameraProvider.getInstance(any()) }
        verify(exactly = 1) { startup.future.addListener(any(), any()) }
        assertNull("UT-SCV-007 imageCapture is back to null", imageCapture(rig.view))
    }

    @Test
    fun `UT-SCV-008 起動中に active が false に戻ったらカメラをバインドしない`() {
        val rig = Rig()
        val startup = Startup()

        rig.view.setActive(true)
        rig.view.setActive(false)
        startup.runListener()

        verify(exactly = 0) { startup.future.get() }
        assertTrue("UT-SCV-008 no onCameraError", events.isEmpty())
        assertNull("UT-SCV-008 imageCapture stays null", imageCapture(rig.view))
    }

    private fun startFailure(
        label: String,
        prepare: (Startup) -> Unit,
        expectedMessage: String,
        contains: Boolean,
    ) {
        val rig = Rig()
        val startup = Startup()
        prepare(startup)

        rig.view.setActive(true)
        startup.runListener()

        assertEquals("UT-SCV-009 $label events", 1, events.size)
        val e = events.single()
        assertEquals("UT-SCV-009 $label name", CameraErrorEvent.NAME, eventName(e))
        val d = data(e)
        assertEquals("UT-SCV-009 $label code", "E_CAMERA_UNAVAILABLE", d["code"])
        val message = d["message"] as String
        if (contains) {
            assertTrue("UT-SCV-009 $label message: $message", message.contains(expectedMessage))
        } else {
            assertEquals("UT-SCV-009 $label message", expectedMessage, message)
        }
        val errors = rig.logs.at(AppLogger.Level.ERROR)
        assertTrue("UT-SCV-009 $label ERROR log", errors.any { it.message.contains("camera could not be started") })
        assertTrue("UT-SCV-009 $label ERROR code", errors.any { it.message.contains("code=E_CAMERA_UNAVAILABLE") })
        assertNotNull("UT-SCV-009 $label ERROR carries the exception", errors.first().error)
        assertNull("UT-SCV-009 $label imageCapture", imageCapture(rig.view))
        events.clear()
        rig.view.takePhoto()
        assertEquals("UT-SCV-009 $label takePhoto", listOf(failed(ErrorCode.E_CAMERA_UNAVAILABLE)), eventData())
    }

    @Test
    fun `UT-SCV-009 プロバイダーの取得失敗は onCameraError に理由を入れる`() =
        startFailure(
            "provider failure",
            { s -> every { s.future.get() } throws ExecutionException(RuntimeException("no camera")) },
            "no camera",
            contains = true,
        )

    @Test
    fun `UT-SCV-009 例外のメッセージが null なら例外のクラス名を入れる`() =
        startFailure(
            "null message",
            { s -> every { s.future.get() } throws IllegalStateException() },
            "IllegalStateException",
            contains = false,
        )

    @Test
    fun `UT-SCV-009 Activity が LifecycleOwner でなければ no Activity のエラー`() =
        startFailure(
            "no activity",
            { s -> every { s.future.get() } returns mockk<ProcessCameraProvider>(relaxed = true) },
            "no Activity to bind the camera to",
            contains = false,
        )

    // ---- 3-3. events ----

    @Test
    fun `UT-SCV-010 CaptureResultEvent は保存できた結果のデータ`() {
        val event = CaptureResultEvent(SURFACE, TAG, CaptureOutcome.Saved(SAVED), CaptureTrigger.Manual)

        val d = data(event)

        assertEquals("UT-SCV-010 data", savedData(), d)
        assertEquals("UT-SCV-010 keys", setOf("ok", "fileName", "errorCode", "trigger", "label"), d.keys)
    }

    @Test
    fun `UT-SCV-011 CaptureResultEvent は失敗した結果のデータ（コードごと）`() {
        val codes =
            listOf(
                ErrorCode.E_CAPTURE_FAILED,
                ErrorCode.E_CAMERA_UNAVAILABLE,
                ErrorCode.E_FOLDER_NOT_SET,
                ErrorCode.FOLDER_PERMISSION_LOST,
            )
        for (code in codes) {
            val d = data(CaptureResultEvent(SURFACE, TAG, CaptureOutcome.Failed(code), CaptureTrigger.Manual))
            assertEquals("UT-SCV-011 $code", failed(code), d)
            assertEquals("UT-SCV-011 $code keys", setOf("ok", "fileName", "errorCode", "trigger", "label"), d.keys)
            assertEquals("UT-SCV-011 $code string", code.name, d["errorCode"])
        }
    }

    @Test
    fun `UT-SCV-012 CameraErrorEvent のデータと、イベント名`() {
        val messages = listOf("no camera", "", "カメラを起動できません", "x".repeat(2000))
        for (message in messages) {
            val event = CameraErrorEvent(SURFACE, TAG, "E_CAMERA_UNAVAILABLE", message)
            val d = data(event)
            assertEquals("UT-SCV-012 data", mapOf("code" to "E_CAMERA_UNAVAILABLE", "message" to message), d)
            assertEquals("UT-SCV-012 name", CameraErrorEvent.NAME, eventName(event))
            assertEquals("UT-SCV-012 surfaceId", SURFACE, intOf(event, "getSurfaceId"))
            assertEquals("UT-SCV-012 viewTag", TAG, intOf(event, "getViewTag"))
        }
        assertEquals("UT-SCV-012 NAME", "topCameraError", CameraErrorEvent.NAME)
        assertEquals("UT-SCV-012 result NAME", "topCaptureResult", CaptureResultEvent.NAME)
        val result = CaptureResultEvent(SURFACE, TAG, CaptureOutcome.Saved(SAVED), CaptureTrigger.Manual)
        assertEquals("UT-SCV-012 result name", CaptureResultEvent.NAME, eventName(result))
        assertEquals("UT-SCV-012 result surfaceId", SURFACE, intOf(result, "getSurfaceId"))
        assertEquals("UT-SCV-012 result viewTag", TAG, intOf(result, "getViewTag"))
    }

    // ---- 3-4. manager and package ----

    @Test
    fun `UT-SCV-013 SnapCameraViewManager の名前と登録イベント`() {
        val manager = SnapCameraViewManager()

        assertEquals("UT-SCV-013 getName", "SnapCameraView", manager.getName())
        assertEquals("UT-SCV-013 NAME", "SnapCameraView", SnapCameraViewManager.NAME)
        val registered = manager.getExportedCustomDirectEventTypeConstants()
        assertEquals(
            "UT-SCV-013 events",
            mapOf(
                "topCaptureResult" to mapOf("registrationName" to "onCaptureResult"),
                "topCameraError" to mapOf("registrationName" to "onCameraError"),
                "topCameraReadyChange" to mapOf("registrationName" to "onCameraReadyChange"),
                "topAutoCaptureStatus" to mapOf("registrationName" to "onAutoCaptureStatus"),
            ),
            registered,
        )
        // getDelegate() is protected in the manager, so it is called by reflection.
        val getDelegate = method(manager, "getDelegate")
        val delegate = getDelegate.invoke(manager)
        assertNotNull("UT-SCV-013 delegate", delegate)
        assertSame("UT-SCV-013 same delegate", delegate, getDelegate.invoke(manager))
    }

    @Test
    fun `UT-SCV-014 Manager の setActive・takePhoto はビューに委譲する`() {
        val manager = SnapCameraViewManager()
        val view = mockk<SnapCameraView>(relaxed = true)

        manager.setActive(view, true)
        manager.setActive(view, false)
        manager.takePhoto(view)

        verify(exactly = 1) { view.setActive(true) }
        verify(exactly = 1) { view.setActive(false) }
        verify(exactly = 1) { view.takePhoto() }
    }

    @Test
    fun `UT-SCV-015 ビューを破棄するときに release を呼ぶ`() {
        val manager = SnapCameraViewManager()
        val view = mockk<SnapCameraView>(relaxed = true)

        manager.onDropViewInstance(view)

        verify(exactly = 1) { view.release() }
    }

    @Test
    fun `UT-SCV-016 SnapSortPackage は SnapCameraViewManager を返す`() {
        val pkg = SnapSortPackage()
        val context = mockk<ReactApplicationContext>(relaxed = true)

        val first = pkg.createViewManagers(context)
        val second = pkg.createViewManagers(context)

        assertEquals("UT-SCV-016 size", 1, first.size)
        assertTrue("UT-SCV-016 type", first[0] is SnapCameraViewManager)
        assertEquals("UT-SCV-016 name", "SnapCameraView", first[0].getName())
        assertNotSame("UT-SCV-016 new instance per call", first[0], second[0])
    }

    // ---- 3-5. camera ready notification (2026-12-11) ----

    @Test
    fun `UT-SCV-017 状態が OPEN になったら ready=true を 1 回だけ送る`() {
        val c = CamRig()

        c.start()
        assertEquals("UT-SCV-017 right after bind", emptyList<Any?>(), readyValues())
        c.push(CameraState.Type.OPENING)
        assertEquals("UT-SCV-017 OPENING", emptyList<Any?>(), readyValues())
        c.push(CameraState.Type.OPEN)

        assertEquals("UT-SCV-017 OPEN", listOf<Any?>(true), readyValues())
        verify(exactly = 1) {
            c.provider.bindToLifecycle(any<LifecycleOwner>(), any<CameraSelector>(), *anyVararg<UseCase>())
        }
    }

    @Test
    fun `UT-SCV-018 同じ状態の繰り返しではイベントを送らない`() {
        val cases =
            listOf(
                listOf(T.CLOSED, T.PENDING_OPEN, T.OPENING) to emptyList<Any?>(),
                listOf(T.OPEN, T.OPEN, T.OPEN) to listOf<Any?>(true),
                listOf(T.OPEN, T.OPEN, T.OPENING, T.CLOSING, T.CLOSED) to listOf<Any?>(true, false),
            )
        for ((states, expected) in cases) {
            events.clear()
            val c = CamRig()
            c.start()

            states.forEach { c.push(it) }

            assertEquals("UT-SCV-018 $states", expected, readyValues())
        }
    }

    @Test
    fun `UT-SCV-019 OPEN 以外へ変わったら ready=false を送る`() {
        for (next in listOf(T.PENDING_OPEN, T.OPENING, T.CLOSING, T.CLOSED)) {
            events.clear()
            val c = CamRig()
            c.start()
            c.push(T.OPEN)
            val before = imageCapture(c.view)

            c.push(next)

            assertEquals("UT-SCV-019 $next", listOf<Any?>(true, false), readyValues())
            assertSame("UT-SCV-019 $next imageCapture unchanged", before, imageCapture(c.view))
        }
    }

    @Test
    fun `UT-SCV-020 OPEN に戻れば再び ready=true を送る`() {
        val c = CamRig()
        c.start()

        listOf(T.OPEN, T.CLOSED, T.OPEN, T.CLOSED, T.OPEN).forEach { c.push(it) }

        assertEquals("UT-SCV-020", listOf<Any?>(true, false, true, false, true), readyValues())
    }

    @Test
    fun `UT-SCV-021 active=false で監視を外し、ready だったなら ready=false を送る`() {
        val c = CamRig()
        c.start()
        c.push(T.OPEN)
        assertTrue("UT-SCV-021 observed", c.live.hasObservers())

        c.view.setActive(false)
        idle()

        assertEquals("UT-SCV-021 false is sent", listOf<Any?>(true, false), readyValues())
        // once in bind() (before binding) and once in unbind()
        verify(exactly = 2) { c.provider.unbindAll() }
        assertFalse("UT-SCV-021 no observers", c.live.hasObservers())
        c.push(T.CLOSED)
        c.push(T.OPEN)
        assertEquals("UT-SCV-021 no reaction after unbind", listOf<Any?>(true, false), readyValues())
        assertNull("UT-SCV-021 imageCapture", imageCapture(c.view))
    }

    @Test
    fun `UT-SCV-022 ready でなかったときの unbind では ready=false を送らない`() {
        val cases =
            listOf<Pair<List<CameraState.Type>, List<Any?>>>(
                emptyList<CameraState.Type>() to emptyList(),
                listOf(T.OPENING) to emptyList(),
                listOf(T.OPEN, T.CLOSED) to listOf(true, false),
            )
        for ((states, expected) in cases) {
            events.clear()
            val c = CamRig()
            c.start()
            states.forEach { c.push(it) }

            c.view.setActive(false)
            idle()

            assertEquals("UT-SCV-022 $states", expected, readyValues())
            assertFalse("UT-SCV-022 $states no observers", c.live.hasObservers())
        }
    }

    @Test
    fun `UT-SCV-023 再度 active=true にしたら、OPEN で改めて ready=true を送る`() {
        val c = CamRig()
        c.start()
        c.push(T.OPEN)
        c.view.setActive(false)
        idle()
        assertEquals("UT-SCV-023 precondition", listOf<Any?>(true, false), readyValues())
        // the same LiveData is reused for the re-bind, so put it back to CLOSED first
        c.live.value = CameraState.create(T.CLOSED)
        idle()

        c.start()
        c.push(T.OPEN)

        assertEquals("UT-SCV-023", listOf<Any?>(true, false, true), readyValues())
        assertTrue("UT-SCV-023 observed", c.live.hasObservers())
    }

    @Test
    fun `UT-SCV-024 release（ビュー破棄）では ready=false を送らず、監視を外す`() {
        val c = CamRig()
        c.start()
        c.push(T.OPEN)

        c.view.release()
        idle()
        assertEquals("UT-SCV-024 after release", listOf<Any?>(true), readyValues())
        c.push(T.CLOSED)

        assertEquals("UT-SCV-024 after CLOSED", listOf<Any?>(true), readyValues())
        assertFalse("UT-SCV-024 no observers", c.live.hasObservers())
        events.clear()
        c.view.takePhoto()
        assertEquals("UT-SCV-024 takePhoto", listOf(failed(ErrorCode.E_CAMERA_UNAVAILABLE)), eventData())
    }

    @Test
    fun `UT-SCV-025 バインドに失敗したときは ready を送らない`() {
        val labels = listOf("bind throws", "provider future fails", "no LifecycleOwner", "deactivated before listener")
        for ((index, label) in labels.withIndex()) {
            events.clear()
            val c = CamRig()
            when (index) {
                0 -> {
                    every {
                        c.provider.bindToLifecycle(any<LifecycleOwner>(), any<CameraSelector>(), *anyVararg<UseCase>())
                    } throws IllegalArgumentException("no camera")
                }

                1 -> {
                    every { c.startup.future.get() } throws ExecutionException(RuntimeException("no camera"))
                }

                2 -> {
                    every { c.rig.reactApp.currentActivity } returns mockk<Activity>(relaxed = true)
                }
            }

            c.view.setActive(true)
            if (index == 3) c.view.setActive(false)
            c.startup.runListener()
            idle()

            assertEquals("UT-SCV-025 $label ready events", emptyList<Any?>(), readyValues())
            assertEquals("UT-SCV-025 $label onCameraError", if (index == 3) 0 else 1, cameraErrorCount())
            assertFalse("UT-SCV-025 $label no observers", c.live.hasObservers())
            assertNull("UT-SCV-025 $label imageCapture", imageCapture(c.view))
        }
    }

    @Test
    fun `UT-SCV-026 CameraReadyChangeEvent のデータと、イベント名`() {
        for (ready in listOf(true, false)) {
            val event = CameraReadyChangeEvent(SURFACE, TAG, ready)

            val d = data(event)

            assertEquals("UT-SCV-026 data $ready", mapOf<String, Any?>("ready" to ready), d)
            assertEquals("UT-SCV-026 keys $ready", setOf("ready"), d.keys)
            assertEquals("UT-SCV-026 name $ready", CameraReadyChangeEvent.NAME, eventName(event))
            assertEquals("UT-SCV-026 surfaceId $ready", SURFACE, intOf(event, "getSurfaceId"))
            assertEquals("UT-SCV-026 viewTag $ready", TAG, intOf(event, "getViewTag"))
        }
        assertEquals("UT-SCV-026 NAME", "topCameraReadyChange", CameraReadyChangeEvent.NAME)
    }

    @Test
    fun `UT-SCV-027 ready のイベントの発行先は、ビューの dispatcher・surfaceId・viewTag`() {
        val c = CamRig()
        c.start()

        c.push(CameraState.Type.OPEN)

        val event = events.single { eventName(it) == CameraReadyChangeEvent.NAME }
        assertTrue("UT-SCV-027 type", event is CameraReadyChangeEvent)
        assertEquals("UT-SCV-027 surfaceId", SURFACE, intOf(event, "getSurfaceId"))
        assertEquals("UT-SCV-027 viewTag", TAG, intOf(event, "getViewTag"))
        assertEquals("UT-SCV-027 data", mapOf<String, Any?>("ready" to true), data(event))
        verify { UIManagerHelper.getEventDispatcherForReactTag(c.rig.context, TAG) }
        verify { dispatcher.dispatchEvent(event) }
    }

    @Test
    fun `UT-SCV-028 ready の通知は撮影の結果・エラーのイベントと独立している`() {
        val c = CamRig()
        coEvery { c.rig.capturer.capture(any()) } returns CaptureOutcome.Saved(SAVED)
        c.start()
        c.push(T.OPEN)

        c.view.takePhoto()
        c.push(T.CLOSED)
        c.push(T.OPEN)
        advance()
        idle()

        assertEquals("UT-SCV-028 results", listOf(savedData()), resultEvents().map { data(it) })
        assertEquals("UT-SCV-028 ready", listOf<Any?>(true, false, true), readyValues())
        coVerify(exactly = 1) { c.rig.capturer.capture(any()) }
    }

    // ---- 3-7. manager registration ----

    @Test
    fun `UT-SCV-029 Manager の登録イベントに onCameraReadyChange が含まれ、既存の 2 件と衝突しない`() {
        val registered = SnapCameraViewManager().getExportedCustomDirectEventTypeConstants()

        assertEquals(
            "UT-SCV-029 ready registration",
            mapOf("registrationName" to "onCameraReadyChange"),
            registered[CameraReadyChangeEvent.NAME],
        )
        val names = listOf(CaptureResultEvent.NAME, CameraErrorEvent.NAME, CameraReadyChangeEvent.NAME, AutoCaptureStatusEvent.NAME)
        assertEquals("UT-SCV-029 distinct names", 4, names.toSet().size)
        assertEquals("UT-SCV-029 keys", names.toSet(), registered.keys)
        assertEquals("UT-SCV-029 NAME", "topCameraReadyChange", CameraReadyChangeEvent.NAME)
    }

    // ---- 3-8. value handed over when observing starts (2026-12-11) ----

    @Test
    fun `UT-SCV-030 監視開始時に LiveData が渡す直前の値では ready を送らず、以後の変化だけで判定する`() {
        // A: the previous session's OPEN is still held. B: a non-OPEN value is held.
        val cases =
            listOf(
                "A OPEN" to T.OPEN,
                "B CLOSED" to T.CLOSED,
                "B PENDING_OPEN" to T.PENDING_OPEN,
                "B OPENING" to T.OPENING,
                "B CLOSING" to T.CLOSING,
            )
        for ((label, initial) in cases) {
            events.clear()
            val c = CamRig()
            // the value exists before observing starts, so observe() delivers it inside the call
            c.live.value = CameraState.create(initial)

            c.start()

            assertEquals("UT-SCV-030 $label right after bind", emptyList<Any?>(), readyValues())
            assertTrue("UT-SCV-030 $label observed", c.live.hasObservers())

            c.push(T.OPENING)
            assertEquals("UT-SCV-030 $label OPENING", emptyList<Any?>(), readyValues())

            c.push(T.OPEN)
            assertEquals("UT-SCV-030 $label OPEN", listOf<Any?>(true), readyValues())
            assertTrue("UT-SCV-030 $label still observed", c.live.hasObservers())
            verify(exactly = 1) {
                c.provider.bindToLifecycle(any<LifecycleOwner>(), any<CameraSelector>(), *anyVararg<UseCase>())
            }
        }
    }

    // ---- 3-9. stale provider listeners (2026-12-12) ----

    @Test
    fun `UT-SCV-031 タブを離れてすぐ戻ったとき、古い世代のリスナーは何もせず、最新のリスナーだけがバインドする`() {
        // A: the older listener runs last. B: the older listener runs first (after the second bind).
        for (olderRunsLast in listOf(true, false)) {
            val label = if (olderRunsLast) "A" else "B"
            events.clear()
            val c = CamRig()
            val future1 = mockk<ListenableFuture<ProcessCameraProvider>>(relaxed = true)
            val future2 = mockk<ListenableFuture<ProcessCameraProvider>>(relaxed = true)
            val listener1 = slot<Runnable>()
            val listener2 = slot<Runnable>()
            every { future1.get() } returns c.provider
            every { future2.get() } returns c.provider
            every { future1.addListener(capture(listener1), any()) } just Runs
            every { future2.addListener(capture(listener2), any()) } just Runs
            every { ProcessCameraProvider.getInstance(any()) } returnsMany listOf(future1, future2)

            c.view.setActive(true)
            c.view.setActive(false)
            c.view.setActive(true)
            verify(exactly = 2) { ProcessCameraProvider.getInstance(any()) }

            if (olderRunsLast) {
                listener2.captured.run()
                idle()
                listener1.captured.run()
                idle()
            } else {
                listener1.captured.run()
                idle()
                assertNull("UT-SCV-031 $label imageCapture after the stale listener", imageCapture(c.view))
                verify(exactly = 0) { c.provider.unbindAll() }
                verify(exactly = 0) {
                    c.provider.bindToLifecycle(any<LifecycleOwner>(), any<CameraSelector>(), *anyVararg<UseCase>())
                }
                listener2.captured.run()
                idle()
            }
            c.push(T.OPEN)

            verify(exactly = 0) { future1.get() }
            verify(exactly = 1) { future2.get() }
            verify(exactly = 1) { c.provider.unbindAll() }
            verify(exactly = 1) {
                c.provider.bindToLifecycle(any<LifecycleOwner>(), any<CameraSelector>(), *anyVararg<UseCase>())
            }
            assertEquals("UT-SCV-031 $label no onCameraError", 0, cameraErrorCount())
            assertTrue("UT-SCV-031 $label observed", c.live.hasObservers())
            assertEquals("UT-SCV-031 $label ready", listOf<Any?>(true), readyValues())
            assertNotNull("UT-SCV-031 $label imageCapture", imageCapture(c.view))
        }
    }

    // ======================================================================================
    // Auto-capture (O-05, 2026-12-20): UT-SCV-032..055
    //
    // - `active` and `imageAnalysis` (and `provider`) are set by reflection, like `imageCapture`.
    // - FrameAnalyzer is the real class. Its callbacks (`onState`, `onFire`) and `isBusy` are read from its
    //   private constructor fields and called by the test, as if the analysis thread called them.
    // - The analyzer's posts need an attached view, so the view is added to a resumed Activity;
    //   `idle()` then runs them. The coroutine side (capture) is advanced with `advance()`.
    // - `rearm()` is checked through FrameAnalyzer's private `rearmRequested` flag (true until the next frame).
    // ======================================================================================

    @Suppress("UNCHECKED_CAST")
    private fun <T> readField(
        target: Any,
        name: String,
    ): T {
        var c: Class<*>? = target.javaClass
        while (c != null) {
            try {
                return c.getDeclaredField(name).apply { isAccessible = true }.get(target) as T
            } catch (e: NoSuchFieldException) {
                c = c.superclass
            }
        }
        error("no field $name on ${target.javaClass}")
    }

    private fun writeField(
        target: Any,
        name: String,
        value: Any?,
    ) {
        var c: Class<*>? = target.javaClass
        while (c != null) {
            try {
                c.getDeclaredField(name).apply { isAccessible = true }.set(target, value)
                return
            } catch (e: NoSuchFieldException) {
                c = c.superclass
            }
        }
        error("no field $name on ${target.javaClass}")
    }

    private val catHit = TargetHit("cat", 0.9f)
    private val savedAuto = "SNAP_20261220_101500.jpg"

    private fun FrameAnalyzer.fire(hit: TargetHit = catHit) = readField<(TargetHit) -> Unit>(this, "onFire")(hit)

    private fun FrameAnalyzer.state(
        state: AutoCaptureState,
        error: ErrorCode? = null,
    ) = readField<(AutoCaptureState, ErrorCode?) -> Unit>(this, "onState")(state, error)

    private fun FrameAnalyzer.busyNow(): Boolean = readField<() -> Boolean>(this, "isBusy")()

    private fun FrameAnalyzer.rearmPending(): Boolean = readField(this, "rearmRequested")

    private fun statusEvents() = events.filter { eventName(it) == AutoCaptureStatusEvent.NAME }.map { data(it) }

    private fun statusStates() = statusEvents().map { it["state"] }

    private fun trace(): List<String> =
        events.map {
            when (eventName(it)) {
                AutoCaptureStatusEvent.NAME -> "status:" + data(it)["state"]
                CaptureResultEvent.NAME -> "result"
                else -> eventName(it)
            }
        }

    private fun autoResult(
        ok: Boolean,
        fileName: String?,
        errorCode: String?,
        trigger: String,
        label: String?,
    ) = mapOf("ok" to ok, "fileName" to fileName, "errorCode" to errorCode, "trigger" to trigger, "label" to label)

    /** A view with the auto-capture pieces injected: a mock ImageAnalysis, a counting detector factory. */
    private inner class AutoRig(
        active: Boolean = true,
        bound: Boolean = true,
    ) {
        val capturer = mockk<PhotoCapturer>()
        val logs = LogBox()
        val reactApp = mockk<ReactApplicationContext>(relaxed = true)
        val context = ThemedReactContext(reactApp, ApplicationProvider.getApplicationContext<Context>())
        val newDetectorCalls = AtomicInteger()
        val detectors = CopyOnWriteArrayList<YoloDetector>()
        val closeThreads = CopyOnWriteArrayList<Thread>()
        val view =
            SnapCameraView(
                context,
                capturer,
                logs.logger(TestClock()),
                newDetector = {
                    newDetectorCalls.incrementAndGet()
                    AutoCaptureFakes
                        .detector()
                        .also { d ->
                            every { d.close() } answers { closeThreads += Thread.currentThread() }
                            detectors += d
                        }
                },
            ).apply { id = TAG }
        val analysis = mockk<ImageAnalysis>(relaxed = true)
        val analyzers = CopyOnWriteArrayList<FrameAnalyzer>()
        val executors = CopyOnWriteArrayList<Executor>()
        val provider = mockk<ProcessCameraProvider>(relaxed = true)

        init {
            every { analysis.setAnalyzer(any(), any()) } answers {
                executors += firstArg<Executor>()
                analyzers += secondArg<ImageAnalysis.Analyzer>() as FrameAnalyzer
            }
            // Posts from the analysis thread need an attached view.
            Robolectric.buildActivity(ComponentActivity::class.java).setup().get().setContentView(view)
            writeField(view, "active", active)
            writeField(view, "provider", provider)
            if (bound) writeField(view, "imageAnalysis", analysis)
        }

        val analyzer: FrameAnalyzer get() = analyzers.last()
        val executor: ThreadPoolExecutor get() = readField(view, "analysisExecutor")
        val targets: AtomicReference<AutoCaptureTargets> get() = readField(view, "targets")

        fun ready() = setImageCapture(view, mockk<ImageCapture>(relaxed = true))

        fun start(labels: Set<String> = setOf("cat", "dog")) {
            view.setAutoCapture(true)
            view.setTargetLabels(labels)
        }

        /** One frame through the real analyzer on this thread: loads the model, reports LOADING/WATCHING. */
        fun analyzeFrame(on: FrameAnalyzer = analyzer) = on.analyze(AutoCaptureFakes.imageProxy())

        /** The model is loaded and the screen was told (autoState is no longer OFF). */
        fun startLoaded() {
            start()
            analyzeFrame()
            idle()
        }

        fun clearEvents() = events.clear()
    }

    // ---- 3-10. analyzer start and stop ----

    @Test
    fun `UT-SCV-032 analyzer は 4 つの条件がすべてそろったときだけ開始する`() {
        data class Case(
            val name: String,
            val active: Boolean,
            val bound: Boolean,
            val autoCapture: Boolean,
            val labels: Set<String>,
            val expectStart: Boolean,
        )
        val cases =
            listOf(
                Case("A inactive", active = false, bound = true, autoCapture = true, labels = setOf("cat"), expectStart = false),
                Case("B autoCapture off", active = true, bound = true, autoCapture = false, labels = setOf("cat"), expectStart = false),
                Case("C no labels", active = true, bound = true, autoCapture = true, labels = emptySet(), expectStart = false),
                Case("D not bound", active = true, bound = false, autoCapture = true, labels = setOf("cat"), expectStart = false),
                Case("E all met", active = true, bound = true, autoCapture = true, labels = setOf("cat"), expectStart = true),
            )
        for (c in cases) {
            events.clear()
            val rig = AutoRig(active = c.active, bound = c.bound)

            if (c.autoCapture) rig.view.setAutoCapture(true)
            rig.view.setTargetLabels(c.labels)
            idle()

            val count = if (c.expectStart) 1 else 0
            verify(exactly = count) { rig.analysis.setAnalyzer(any(), any()) }
            if (c.expectStart) {
                assertSame("UT-SCV-032 ${c.name} executor", rig.executor, rig.executors.single())
            } else {
                assertTrue("UT-SCV-032 ${c.name} no status events", statusEvents().isEmpty())
            }
        }
    }

    @Test
    fun `UT-SCV-033 props を設定する順序に関係なく開始し、同じ値の再設定では二重に開始しない`() {
        val a = AutoRig()
        a.view.setAutoCapture(true)
        a.view.setTargetLabels(setOf("cat"))
        a.view.setAutoCapture(true)
        a.view.setTargetLabels(setOf("cat"))
        verify(exactly = 1) { a.analysis.setAnalyzer(any(), any()) }
        verify(exactly = 0) { a.analysis.clearAnalyzer() }

        val b = AutoRig()
        b.view.setTargetLabels(setOf("cat"))
        b.view.setAutoCapture(true)
        verify(exactly = 1) { b.analysis.setAnalyzer(any(), any()) }
        verify(exactly = 0) { b.analysis.clearAnalyzer() }
    }

    @Test
    fun `UT-SCV-034 autoCapture を false にすると停止し、モデルを解析スレッドで閉じ、off を通知する`() {
        val rig = AutoRig()
        rig.startLoaded()
        val detector = rig.detectors.single()
        events.clear()
        val release = CountDownLatch(1)
        rig.executor.execute { release.await(5, TimeUnit.SECONDS) }

        rig.view.setAutoCapture(false)
        idle()

        verify(exactly = 1) { rig.analysis.clearAnalyzer() }
        verify(exactly = 0) { detector.close() }

        release.countDown()
        verify(exactly = 1, timeout = 5000) { detector.close() }
        assertFalse("UT-SCV-034 closed on the analysis thread", rig.closeThreads.single() === Thread.currentThread())
        val off = statusEvents().filter { it["state"] == "off" }
        assertEquals("UT-SCV-034 off count", 1, off.size)
        assertNull("UT-SCV-034 off errorCode", off[0]["errorCode"])
    }

    @Test
    fun `UT-SCV-035 ラベルが空になる、active が false になる場合も同様に停止する`() {
        // A: the labels become empty
        val a = AutoRig()
        a.startLoaded()
        events.clear()
        a.view.setTargetLabels(emptySet())
        idle()
        verify(exactly = 1) { a.analysis.clearAnalyzer() }
        verify(exactly = 1, timeout = 5000) { a.detectors.single().close() }
        assertEquals("UT-SCV-035 A off", 1, statusStates().count { it == "off" })

        // B: the tab is left (setActive(false) -> unbind)
        events.clear()
        val b = AutoRig()
        b.startLoaded()
        events.clear()
        b.view.setActive(false)
        idle()
        verify(exactly = 1) { b.analysis.clearAnalyzer() }
        verify(exactly = 1, timeout = 5000) { b.detectors.single().close() }
        assertEquals("UT-SCV-035 B off", 1, statusStates().count { it == "off" })
        verify(exactly = 1) { b.provider.unbindAll() }
    }

    @Test
    fun `UT-SCV-036 停止後に再開すると、新しい analyzer とモデルを使う`() {
        val rig = AutoRig()
        rig.startLoaded()
        val first = rig.analyzer
        rig.view.setAutoCapture(false)
        idle()

        rig.view.setAutoCapture(true)
        rig.analyzeFrame()

        verify(exactly = 2) { rig.analysis.setAnalyzer(any(), any()) }
        assertEquals("UT-SCV-036 analyzers", 2, rig.analyzers.size)
        assertNotSame("UT-SCV-036 new instance", first, rig.analyzers[1])
        assertEquals("UT-SCV-036 newDetector", 2, rig.newDetectorCalls.get())
    }

    @Test
    fun `UT-SCV-037 release（ビューの破棄）は停止するが、off を通知しない`() {
        val rig = AutoRig()
        rig.startLoaded()
        events.clear()

        rig.view.release()
        idle()

        verify(exactly = 1) { rig.analysis.clearAnalyzer() }
        verify(exactly = 1, timeout = 5000) { rig.detectors.single().close() }
        assertTrue("UT-SCV-037 no status events: ${statusStates()}", statusEvents().isEmpty())
    }

    @Test
    fun `UT-SCV-038 対象ラベル・しきい値の変更は、analyzer を作り直さずに共有の値を差し替える`() {
        // A: same set in another order -> not replaced
        val a = AutoRig()
        a.start(setOf("cat", "dog"))
        val a0 = a.targets.get()
        a.view.setTargetLabels(linkedSetOf("dog", "cat"))
        assertSame("UT-SCV-038 A", a0, a.targets.get())
        verify(exactly = 1) { a.analysis.setAnalyzer(any(), any()) }
        verify(exactly = 0) { a.analysis.clearAnalyzer() }

        // B: other labels -> replaced as a whole, threshold kept
        val b = AutoRig()
        b.start(setOf("cat", "dog"))
        val b0 = b.targets.get()
        b.view.setTargetLabels(setOf("cat"))
        assertNotSame("UT-SCV-038 B instance", b0, b.targets.get())
        assertEquals("UT-SCV-038 B labels", setOf("cat"), b.targets.get().labels)
        assertEquals("UT-SCV-038 B threshold", b0.threshold, b.targets.get().threshold, 0f)
        verify(exactly = 1) { b.analysis.setAnalyzer(any(), any()) }
        verify(exactly = 0) { b.analysis.clearAnalyzer() }

        // C: the same threshold -> not replaced; a new one -> replaced, labels kept
        val c = AutoRig()
        c.start(setOf("cat", "dog"))
        val c0 = c.targets.get()
        c.view.setThreshold(0.5f)
        assertSame("UT-SCV-038 C same", c0, c.targets.get())
        c.view.setThreshold(0.7f)
        assertNotSame("UT-SCV-038 C instance", c0, c.targets.get())
        assertEquals("UT-SCV-038 C threshold", 0.7f, c.targets.get().threshold, 0f)
        assertEquals("UT-SCV-038 C labels", setOf("cat", "dog"), c.targets.get().labels)
        verify(exactly = 1) { c.analysis.setAnalyzer(any(), any()) }
        verify(exactly = 0) { c.analysis.clearAnalyzer() }

        // D: the initial value
        val d = AutoRig()
        assertEquals("UT-SCV-038 D labels", emptySet<String>(), d.targets.get().labels)
        assertEquals("UT-SCV-038 D threshold", Settings.DEFAULT_THRESHOLD, d.targets.get().threshold, 0f)
    }

    @Test
    fun `UT-SCV-039 しきい値の変更だけでは analyzer を開始・停止しない`() {
        val a = AutoRig()
        a.view.setThreshold(0.8f)
        verify(exactly = 0) { a.analysis.setAnalyzer(any(), any()) }

        val b = AutoRig()
        b.start()
        b.view.setThreshold(0.8f)
        verify(exactly = 0) { b.analysis.clearAnalyzer() }
    }

    // ---- 3-11. notifications from the analysis thread ----

    @Test
    fun `UT-SCV-040 止めた analyzer の遅れた通知（状態・発火）は無視する`() {
        // A: notifications are posted, then the analyzer is stopped before the main looper runs them
        val a = AutoRig().also { it.ready() }
        coEvery { a.capturer.capture(any()) } returns CaptureOutcome.Saved(savedAuto)
        a.start()
        a.analyzer.state(AutoCaptureState.LOADING)
        idle()
        events.clear()
        val first = a.analyzer
        first.state(AutoCaptureState.WATCHING)
        first.fire()

        a.view.setAutoCapture(false)
        idle()
        advance()

        assertEquals("UT-SCV-040 A statuses", listOf<Any?>("off"), statusStates())
        coVerify(exactly = 0) { a.capturer.capture(any()) }
        assertTrue("UT-SCV-040 A no result", resultEvents().isEmpty())

        // B: the old analyzer's fire arrives while a new analyzer runs
        events.clear()
        val b = AutoRig().also { it.ready() }
        coEvery { b.capturer.capture(any()) } returns CaptureOutcome.Saved(savedAuto)
        b.start()
        val old = b.analyzer
        b.view.setAutoCapture(false)
        b.view.setAutoCapture(true)
        assertNotSame("UT-SCV-040 B new analyzer", old, b.analyzer)
        events.clear()

        old.fire()
        idle()
        advance()

        coVerify(exactly = 0) { b.capturer.capture(any()) }
        assertTrue("UT-SCV-040 B no events: ${trace()}", events.isEmpty())
    }

    @Test
    fun `UT-SCV-041 analyzer の状態通知を onAutoCaptureStatus に変換し、同じ状態を繰り返し送らない`() {
        val rig = AutoRig()
        rig.start()
        val sequence =
            listOf<Pair<AutoCaptureState, ErrorCode?>>(
                AutoCaptureState.LOADING to null,
                AutoCaptureState.WATCHING to null,
                AutoCaptureState.WATCHING to null,
                AutoCaptureState.WAITING to null,
                AutoCaptureState.ERROR to ErrorCode.MODEL_INVALID,
                AutoCaptureState.ERROR to ErrorCode.MODEL_INVALID,
            )
        for ((state, error) in sequence) rig.analyzer.state(state, error)
        idle()

        assertEquals(
            "UT-SCV-041 events",
            listOf(
                mapOf("state" to "loading", "errorCode" to null),
                mapOf("state" to "watching", "errorCode" to null),
                mapOf("state" to "waiting", "errorCode" to null),
                mapOf("state" to "error", "errorCode" to "MODEL_INVALID"),
                mapOf("state" to "error", "errorCode" to "MODEL_INVALID"),
            ),
            statusEvents(),
        )
    }

    @Test
    fun `UT-SCV-042 発火すると自動撮影を始め、saving と結果と waiting の順にイベントを送る`() {
        val rig = AutoRig().also { it.ready() }
        val gate = CompletableDeferred<CaptureOutcome>()
        coEvery { rig.capturer.capture(any()) } coAnswers { gate.await() }
        rig.start()

        rig.analyzer.state(AutoCaptureState.WAITING)
        rig.analyzer.fire(TargetHit("cat", 0.9f))
        idle()
        advance()

        coVerify(exactly = 1) { rig.capturer.capture(any()) }
        assertEquals("UT-SCV-042 before save finishes", listOf("status:waiting", "status:saving"), trace())

        gate.complete(CaptureOutcome.Saved(savedAuto))
        advance()

        assertEquals("UT-SCV-042 trace", listOf("status:waiting", "status:saving", "result", "status:waiting"), trace())
        assertEquals("UT-SCV-042 result", listOf(autoResult(true, savedAuto, null, "auto", "cat")), resultEvents().map { data(it) })
    }

    @Test
    fun `UT-SCV-043 自動撮影の保存に失敗しても、結果を送り、待機に戻して再撮影しない`() {
        val rig = AutoRig().also { it.ready() }
        coEvery { rig.capturer.capture(any()) } returns CaptureOutcome.Failed(ErrorCode.E_CAPTURE_FAILED)
        rig.start()

        rig.analyzer.fire()
        idle()
        advance()

        assertEquals(
            "UT-SCV-043 result",
            listOf(autoResult(false, null, "E_CAPTURE_FAILED", "auto", "cat")),
            resultEvents().map { data(it) },
        )
        assertEquals("UT-SCV-043 last status", "waiting", statusStates().last())
        assertFalse("UT-SCV-043 no rearm", rig.analyzer.rearmPending())
        coVerify(exactly = 1) { rig.capturer.capture(any()) }
    }

    @Test
    fun `UT-SCV-044 撮影を始められない発火は結果を送らず、rearm() で監視に戻す`() {
        // A: a manual capture is saving
        val a = AutoRig().also { it.ready() }
        val gate = CompletableDeferred<CaptureOutcome>()
        coEvery { a.capturer.capture(any()) } coAnswers { gate.await() }
        a.start()
        a.view.takePhoto()
        advance()
        a.analyzer.fire()
        idle()
        advance()

        coVerify(exactly = 1) { a.capturer.capture(any()) }
        assertTrue("UT-SCV-044 A rearm", a.analyzer.rearmPending())
        assertTrue("UT-SCV-044 A no saving event", statusEvents().isEmpty())
        assertTrue("UT-SCV-044 A no result yet", resultEvents().isEmpty())
        gate.complete(CaptureOutcome.Saved(savedAuto))
        advance()
        assertEquals("UT-SCV-044 A manual result", listOf(autoResult(true, savedAuto, null, "manual", null)), resultEvents().map { data(it) })

        // B: the camera has just stopped (no ImageCapture)
        events.clear()
        val b = AutoRig()
        coEvery { b.capturer.capture(any()) } returns CaptureOutcome.Saved(savedAuto)
        b.start()
        b.analyzer.fire()
        idle()
        advance()

        coVerify(exactly = 0) { b.capturer.capture(any()) }
        assertTrue("UT-SCV-044 B rearm", b.analyzer.rearmPending())
        assertTrue("UT-SCV-044 B no events: ${trace()}", events.isEmpty())
    }

    @Test
    fun `UT-SCV-045 自動撮影の保存中に手動撮影を押すと、手動の失敗として結果を返す`() {
        val rig = AutoRig().also { it.ready() }
        val gate = CompletableDeferred<CaptureOutcome>()
        coEvery { rig.capturer.capture(any()) } coAnswers { gate.await() }
        rig.start()
        rig.analyzer.fire()
        idle()
        advance()

        rig.view.takePhoto()

        assertEquals(
            "UT-SCV-045 manual failure",
            listOf(autoResult(false, null, "E_CAPTURE_FAILED", "manual", null)),
            resultEvents().map { data(it) },
        )
        coVerify(exactly = 1) { rig.capturer.capture(any()) }

        gate.complete(CaptureOutcome.Saved(savedAuto))
        advance()
        assertEquals(
            "UT-SCV-045 auto result follows",
            listOf(
                autoResult(false, null, "E_CAPTURE_FAILED", "manual", null),
                autoResult(true, savedAuto, null, "auto", "cat"),
            ),
            resultEvents().map { data(it) },
        )
    }

    @Test
    fun `UT-SCV-046 保存中は analyzer が busy を見る（保存の完了・失敗・取り消しで解除）`() {
        val rig = AutoRig().also { it.ready() }
        rig.start()
        val busy: () -> Boolean = { rig.analyzer.busyNow() }
        assertFalse("UT-SCV-046 before any save", busy())

        // manual, saved (held open to look inside)
        val gate = CompletableDeferred<CaptureOutcome>()
        coEvery { rig.capturer.capture(any()) } coAnswers { gate.await() }
        rig.view.takePhoto()
        advance()
        assertTrue("UT-SCV-046 manual saving", busy())
        gate.complete(CaptureOutcome.Saved(savedAuto))
        advance()
        assertFalse("UT-SCV-046 manual done", busy())

        // manual, failed
        val seen = CopyOnWriteArrayList<Boolean>()
        coEvery { rig.capturer.capture(any()) } coAnswers {
            seen += busy()
            CaptureOutcome.Failed(ErrorCode.E_CAPTURE_FAILED)
        }
        rig.view.takePhoto()
        advance()
        assertEquals("UT-SCV-046 busy while failing", listOf(true), seen.toList())
        assertFalse("UT-SCV-046 manual failed", busy())

        // an unexpected exception
        seen.clear()
        coEvery { rig.capturer.capture(any()) } coAnswers {
            seen += busy()
            throw IllegalStateException("boom")
        }
        rig.view.takePhoto()
        advance()
        assertEquals("UT-SCV-046 busy while crashing", listOf(true), seen.toList())
        assertFalse("UT-SCV-046 crashed", busy())

        // auto, saved
        seen.clear()
        coEvery { rig.capturer.capture(any()) } coAnswers {
            seen += busy()
            CaptureOutcome.Saved(savedAuto)
        }
        rig.analyzer.fire()
        idle()
        advance()
        assertEquals("UT-SCV-046 busy while auto saving", listOf(true), seen.toList())
        assertFalse("UT-SCV-046 auto done", busy())
    }

    @Test
    fun `UT-SCV-047 release 後は自動撮影の結果・状態イベントを送らない`() {
        val rig = AutoRig().also { it.ready() }
        val gate = CompletableDeferred<CaptureOutcome>()
        coEvery { rig.capturer.capture(any()) } coAnswers { gate.await() }
        rig.start()
        rig.analyzer.fire()
        idle()
        advance()
        events.clear()

        rig.view.release()
        gate.complete(CaptureOutcome.Saved(savedAuto))
        advance()
        idle()

        assertTrue("UT-SCV-047 no events: ${trace()}", events.isEmpty())
    }

    // ---- 3-12. binding ImageAnalysis ----

    /** A [CamRig]-like rig whose view takes an injected detector factory, with ImageAnalysis.Builder().build() mocked. */
    private inner class AutoCamRig(
        vararg analyses: ImageAnalysis,
    ) {
        val reactApp = mockk<ReactApplicationContext>(relaxed = true)
        val capturer = mockk<PhotoCapturer>()
        val logs = LogBox()
        val context = ThemedReactContext(reactApp, ApplicationProvider.getApplicationContext<Context>())
        val detectors = CopyOnWriteArrayList<YoloDetector>()
        val view =
            SnapCameraView(
                context,
                capturer,
                logs.logger(TestClock()),
                newDetector = { AutoCaptureFakes.detector().also { detectors += it } },
            ).apply { id = TAG }
        val startup = Startup()
        val provider = mockk<ProcessCameraProvider>(relaxed = true)
        val camera = mockk<Camera>()
        val info = mockk<CameraInfo>()
        val live = MutableLiveData<CameraState>()
        val owner: ComponentActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val bound = CopyOnWriteArrayList<List<UseCase>>()
        val analyzersByAnalysis = HashMap<ImageAnalysis, MutableList<FrameAnalyzer>>()

        init {
            owner.setContentView(view)
            every { camera.cameraInfo } returns info
            every { info.cameraState } returns live
            every { startup.future.get() } returns provider
            every {
                provider.bindToLifecycle(any<LifecycleOwner>(), any<CameraSelector>(), *anyVararg<UseCase>())
            } answers {
                bound += args.drop(2).flatMap { (it as? Array<*>)?.toList() ?: listOf(it) }.filterIsInstance<UseCase>()
                camera
            }
            every { reactApp.currentActivity } returns owner
            mockkConstructor(ImageAnalysis.Builder::class)
            every { anyConstructed<ImageAnalysis.Builder>().build() } returnsMany analyses.toList()
            for (analysis in analyses) {
                val list = mutableListOf<FrameAnalyzer>()
                analyzersByAnalysis[analysis] = list
                every { analysis.setAnalyzer(any(), any()) } answers { list += secondArg<ImageAnalysis.Analyzer>() as FrameAnalyzer }
            }
        }

        fun start() {
            view.setActive(true)
            startup.runListener()
            idle()
        }
    }

    @Test
    fun `UT-SCV-048 バインド時に Preview・ImageCapture・ImageAnalysis を一緒にバインドし、条件がそろっていれば analyzer を開始する`() {
        // A: auto-capture and labels were set before the bind
        val analysisA = mockk<ImageAnalysis>(relaxed = true)
        val a = AutoCamRig(analysisA)
        a.view.setAutoCapture(true)
        a.view.setTargetLabels(setOf("cat"))
        verify(exactly = 0) { analysisA.setAnalyzer(any(), any()) }

        a.start()

        assertEquals("UT-SCV-048 A bindToLifecycle", 1, a.bound.size)
        assertEquals("UT-SCV-048 A use cases", 3, a.bound.single().size)
        assertTrue("UT-SCV-048 A Preview", a.bound.single().any { it is Preview })
        assertTrue("UT-SCV-048 A ImageCapture", a.bound.single().any { it is ImageCapture })
        assertTrue("UT-SCV-048 A ImageAnalysis", a.bound.single().any { it === analysisA })
        verify(exactly = 1) { analysisA.setAnalyzer(any(), any()) }

        // B: nothing set before the bind -> no analyzer until the props arrive; no rebind either way
        val analysisB = mockk<ImageAnalysis>(relaxed = true)
        val b = AutoCamRig(analysisB)
        b.start()
        assertEquals("UT-SCV-048 B bound", 1, b.bound.size)
        assertTrue("UT-SCV-048 B ImageAnalysis", b.bound.single().any { it === analysisB })
        verify(exactly = 0) { analysisB.setAnalyzer(any(), any()) }
        val unbindsBefore = 1 // bind() calls unbindAll() once before binding
        verify(exactly = unbindsBefore) { b.provider.unbindAll() }

        b.view.setAutoCapture(true)
        b.view.setTargetLabels(setOf("cat"))
        verify(exactly = 1) { analysisB.setAnalyzer(any(), any()) }
        b.view.setAutoCapture(false)
        b.view.setAutoCapture(true)

        assertEquals("UT-SCV-048 B still one bind", 1, b.bound.size)
        verify(exactly = unbindsBefore) { b.provider.unbindAll() }
    }

    @Test
    fun `UT-SCV-049 バインドに失敗したときは analyzer を開始しない`() {
        val analysis = mockk<ImageAnalysis>(relaxed = true)
        val c = AutoCamRig(analysis)
        every {
            c.provider.bindToLifecycle(any<LifecycleOwner>(), any<CameraSelector>(), *anyVararg<UseCase>())
        } throws IllegalArgumentException("no camera")

        c.view.setActive(true)
        c.startup.runListener()
        idle()
        c.view.setAutoCapture(true)
        c.view.setTargetLabels(setOf("cat"))
        idle()

        assertEquals("UT-SCV-049 onCameraError", 1, cameraErrorCount())
        verify(exactly = 0) { analysis.setAnalyzer(any(), any()) }
        assertTrue("UT-SCV-049 no status events", statusEvents().isEmpty())
    }

    @Test
    fun `UT-SCV-050 再バインドでは、古い ImageAnalysis から外し、新しい ImageAnalysis に新しい analyzer を設定する`() {
        val first = mockk<ImageAnalysis>(relaxed = true)
        val second = mockk<ImageAnalysis>(relaxed = true)
        val c = AutoCamRig(first, second)
        c.view.setAutoCapture(true)
        c.view.setTargetLabels(setOf("cat"))
        c.start()
        val analyzer1 = c.analyzersByAnalysis.getValue(first).single()
        analyzer1.analyze(AutoCaptureFakes.imageProxy())
        idle()
        val detector1 = c.detectors.single()
        events.clear()

        c.view.setActive(false)
        idle()
        c.live.value = CameraState.create(T.CLOSED)
        idle()
        c.view.setActive(true)
        c.startup.runListener()
        idle()

        verify(exactly = 1) { first.clearAnalyzer() }
        verify(exactly = 1, timeout = 5000) { detector1.close() }
        verify(exactly = 1) { second.setAnalyzer(any(), any()) }
        val analyzer2 = c.analyzersByAnalysis.getValue(second).single()
        assertNotSame("UT-SCV-050 new analyzer", analyzer1, analyzer2)
        assertEquals("UT-SCV-050 off", 1, statusStates().count { it == "off" })

        analyzer2.state(AutoCaptureState.LOADING)
        idle()
        assertEquals("UT-SCV-050 loading after restart", "loading", statusStates().last())
    }

    // ---- 3-13. event data and Manager ----

    @Test
    fun `UT-SCV-051 CaptureResultEvent は trigger と label を持つ`() {
        val saved = CaptureOutcome.Saved(savedAuto)
        val cases =
            listOf(
                Triple(saved, CaptureTrigger.Manual, autoResult(true, savedAuto, null, "manual", null)),
                Triple(
                    CaptureOutcome.Failed(ErrorCode.E_CAPTURE_FAILED),
                    CaptureTrigger.Manual,
                    autoResult(false, null, "E_CAPTURE_FAILED", "manual", null),
                ),
                Triple(saved, CaptureTrigger.Auto("cat"), autoResult(true, savedAuto, null, "auto", "cat")),
                Triple(
                    CaptureOutcome.Failed(ErrorCode.FOLDER_PERMISSION_LOST),
                    CaptureTrigger.Auto("日本語 ラベル"),
                    autoResult(false, null, "FOLDER_PERMISSION_LOST", "auto", "日本語 ラベル"),
                ),
            )
        for ((index, case) in cases.withIndex()) {
            val (outcome, trigger, expected) = case
            val event = CaptureResultEvent(SURFACE, TAG, outcome, trigger)
            val d = data(event)
            assertEquals("UT-SCV-051 #$index data", expected, d)
            assertEquals("UT-SCV-051 #$index keys", setOf("ok", "fileName", "errorCode", "trigger", "label"), d.keys)
            assertEquals("UT-SCV-051 #$index name", "topCaptureResult", eventName(event))
        }
    }

    @Test
    fun `UT-SCV-052 AutoCaptureStatusEvent のデータと、イベント名`() {
        val cases =
            listOf(
                "off" to null,
                "loading" to null,
                "watching" to null,
                "waiting" to null,
                "saving" to null,
                "error" to "MODEL_INVALID",
            )
        for ((state, code) in cases) {
            val event = AutoCaptureStatusEvent(SURFACE, TAG, state, code)
            val d = data(event)
            assertEquals("UT-SCV-052 $state data", mapOf<String, Any?>("state" to state, "errorCode" to code), d)
            assertEquals("UT-SCV-052 $state keys", setOf("state", "errorCode"), d.keys)
            assertEquals("UT-SCV-052 $state name", "topAutoCaptureStatus", eventName(event))
            assertEquals("UT-SCV-052 $state surfaceId", SURFACE, intOf(event, "getSurfaceId"))
            assertEquals("UT-SCV-052 $state viewTag", TAG, intOf(event, "getViewTag"))
        }
        assertEquals("UT-SCV-052 NAME", "topAutoCaptureStatus", AutoCaptureStatusEvent.NAME)
    }

    @Test
    fun `UT-SCV-053 Manager の登録イベントに onAutoCaptureStatus が含まれる`() {
        val registered = SnapCameraViewManager().getExportedCustomDirectEventTypeConstants()

        assertEquals(
            "UT-SCV-053",
            mapOf(
                "topCaptureResult" to mapOf("registrationName" to "onCaptureResult"),
                "topCameraError" to mapOf("registrationName" to "onCameraError"),
                "topCameraReadyChange" to mapOf("registrationName" to "onCameraReadyChange"),
                "topAutoCaptureStatus" to mapOf("registrationName" to "onAutoCaptureStatus"),
            ),
            registered,
        )
        assertEquals("UT-SCV-053 size", 4, registered.size)
        assertEquals("UT-SCV-053 NAME", "topAutoCaptureStatus", AutoCaptureStatusEvent.NAME)
    }

    @Test
    fun `UT-SCV-054 Manager の autoCapture・threshold の props はビューに委譲し、既定値を持つ`() {
        val manager = SnapCameraViewManager()
        val view = mockk<SnapCameraView>(relaxed = true)

        manager.setAutoCapture(view, true)
        manager.setThreshold(view, 0.7f)

        verify(exactly = 1) { view.setAutoCapture(true) }
        verify(exactly = 1) { view.setThreshold(0.7f) }

        val autoCapture =
            SnapCameraViewManager::class.java
                .getMethod("setAutoCapture", SnapCameraView::class.java, Boolean::class.javaPrimitiveType)
                .getAnnotation(ReactProp::class.java)
        assertEquals("UT-SCV-054 autoCapture name", "autoCapture", autoCapture.name)
        assertFalse("UT-SCV-054 autoCapture default", autoCapture.defaultBoolean)

        val threshold =
            SnapCameraViewManager::class.java
                .getMethod("setThreshold", SnapCameraView::class.java, Float::class.javaPrimitiveType)
                .getAnnotation(ReactProp::class.java)
        assertEquals("UT-SCV-054 threshold name", "threshold", threshold.name)
        assertEquals("UT-SCV-054 threshold default", 0.5f, threshold.defaultFloat, 0f)

        val labels =
            SnapCameraViewManager::class.java
                .getMethod("setTargetLabels", SnapCameraView::class.java, ReadableArray::class.java)
                .getAnnotation(ReactProp::class.java)
        assertEquals("UT-SCV-054 targetLabels name", "targetLabels", labels.name)
    }

    @Test
    fun `UT-SCV-055 Manager の targetLabels は文字列だけを集合にしてビューに渡す`() {
        val cases =
            listOf<Triple<String, ReadableArray?, List<String>>>(
                Triple("A", JavaOnlyArray.of("cat", "dog"), listOf("cat", "dog")),
                Triple("B", JavaOnlyArray.of("cat", 1, null, true, "dog"), listOf("cat", "dog")),
                Triple("C", JavaOnlyArray.of("cat", "cat"), listOf("cat")),
                Triple("D", JavaOnlyArray.of(), emptyList()),
                Triple("E", null, emptyList()),
                Triple("F", JavaOnlyArray.of("猫", ""), listOf("猫", "")),
            )
        for ((name, input, expected) in cases) {
            val manager = SnapCameraViewManager()
            val view = mockk<SnapCameraView>(relaxed = true)
            val passed = slot<Set<String>>()
            every { view.setTargetLabels(capture(passed)) } returns Unit

            manager.setTargetLabels(view, input)

            verify(exactly = 1) { view.setTargetLabels(any()) }
            assertEquals("UT-SCV-055 $name set", expected.toSet(), passed.captured)
            assertEquals("UT-SCV-055 $name order", expected, passed.captured.toList())
        }
    }
}
