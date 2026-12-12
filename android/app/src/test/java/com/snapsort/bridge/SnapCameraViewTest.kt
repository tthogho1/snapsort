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
import androidx.camera.core.ImageCapture
import androidx.camera.core.UseCase
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.MutableLiveData
import androidx.test.core.app.ApplicationProvider
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.JavaOnlyArray
import com.facebook.react.bridge.JavaOnlyMap
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.uimanager.ThemedReactContext
import com.facebook.react.uimanager.UIManagerHelper
import com.facebook.react.uimanager.events.Event
import com.facebook.react.uimanager.events.EventDispatcher
import com.google.common.util.concurrent.ListenableFuture
import com.snapsort.camera.CaptureOutcome
import com.snapsort.camera.PhotoCapturer
import com.snapsort.common.AppLogger
import com.snapsort.common.ErrorCode
import com.snapsort.testutil.LogBox
import com.snapsort.testutil.TestClock
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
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
import java.util.concurrent.ExecutionException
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
    ) = mapOf("ok" to ok, "fileName" to fileName, "errorCode" to errorCode)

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
        val event = CaptureResultEvent(SURFACE, TAG, CaptureOutcome.Saved(SAVED))

        val d = data(event)

        assertEquals("UT-SCV-010 data", savedData(), d)
        assertEquals("UT-SCV-010 keys", setOf("ok", "fileName", "errorCode"), d.keys)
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
            val d = data(CaptureResultEvent(SURFACE, TAG, CaptureOutcome.Failed(code)))
            assertEquals("UT-SCV-011 $code", failed(code), d)
            assertEquals("UT-SCV-011 $code keys", setOf("ok", "fileName", "errorCode"), d.keys)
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
        val result = CaptureResultEvent(SURFACE, TAG, CaptureOutcome.Saved(SAVED))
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
        val names = listOf(CaptureResultEvent.NAME, CameraErrorEvent.NAME, CameraReadyChangeEvent.NAME)
        assertEquals("UT-SCV-029 distinct names", 3, names.toSet().size)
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
}
