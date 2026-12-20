package com.snapsort.camera

import android.graphics.Bitmap
import androidx.camera.core.ImageInfo
import androidx.camera.core.ImageProxy
import com.snapsort.common.AppException
import com.snapsort.common.AppLogger
import com.snapsort.common.ErrorCode
import com.snapsort.inference.RawDetection
import com.snapsort.inference.TargetHit
import com.snapsort.inference.YoloDetector
import com.snapsort.testutil.LogBox
import com.snapsort.testutil.TestClock
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.atomic.AtomicReference

/**
 * docs/tests/unit/frame-analyzer.md (UT-FA-001..030). Two layers: `onFrame(detections, labels)` with
 * detections handed in directly, and `analyze(ImageProxy)` with a MockK ImageProxy and YoloDetector.
 * Time is a variable the test sets; everything runs synchronously on the calling thread.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FrameAnalyzerTest {
    @After
    fun tearDown() = unmockkAll()

    private val labels = listOf("cat", "dog", "bird")
    private val cat = listOf(RawDetection(0, 0.9f))
    private val bird = listOf(RawDetection(2, 0.9f))

    private class Img(
        val proxy: ImageProxy,
        val bitmap: Bitmap,
    )

    private fun image(
        rotation: Int = 0,
        toBitmapFails: Boolean = false,
    ): Img {
        val proxy = mockk<ImageProxy>(relaxed = true)
        val info = mockk<ImageInfo>()
        every { info.rotationDegrees } returns rotation
        every { proxy.imageInfo } returns info
        val bitmap = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        if (toBitmapFails) {
            every { proxy.toBitmap() } throws IllegalArgumentException("unsupported format")
        } else {
            every { proxy.toBitmap() } returns bitmap
        }
        return Img(proxy, bitmap)
    }

    private inner class Rig(
        val targets: AtomicReference<AutoCaptureTargets> = AtomicReference(AutoCaptureTargets(setOf("cat"), 0.5f)),
        trigger: AutoCaptureTrigger = AutoCaptureTrigger(),
    ) {
        var time = 0L
        var busy = false
        var newDetectorCalls = 0
        var detections: List<RawDetection> = emptyList()
        var detectorLabels: List<String> = labels
        var detectBehavior: (Int) -> Unit = {}
        var newDetectorFailure: Exception? = null

        val states = mutableListOf<Pair<AutoCaptureState, ErrorCode?>>()
        val fires = mutableListOf<TargetHit>()
        val order = mutableListOf<String>()
        val logs = LogBox()

        val passed = mutableListOf<Bitmap>()
        val passedSizes = mutableListOf<Pair<Int, Int>>()
        var detectCalls = 0

        val detector =
            mockk<YoloDetector>(relaxed = true).also { d ->
                every { d.labels } answers { detectorLabels }
                every { d.detect(any()) } answers {
                    val bmp = firstArg<Bitmap>()
                    passed += bmp
                    passedSizes += bmp.width to bmp.height
                    detectCalls++
                    detectBehavior(detectCalls)
                    detections
                }
            }

        val analyzer =
            FrameAnalyzer(
                newDetector = {
                    newDetectorCalls++
                    newDetectorFailure?.let { throw it }
                    detector
                },
                targets = targets,
                isBusy = { busy },
                onState = { s, e ->
                    states += s to e
                    order += "State(${s.name})"
                },
                onFire = { hit ->
                    fires += hit
                    order += "Fire(${hit.label})"
                },
                logger = logs.logger(TestClock()),
                trigger = trigger,
                now = { time },
            )

        /** `onFrame` at [t]. */
        fun frame(
            t: Long,
            det: List<RawDetection> = cat,
        ) {
            time = t
            analyzer.onFrame(det, labels)
        }

        /** `analyze` at [t] with a fresh image. */
        fun analyzeAt(
            t: Long,
            img: Img = image(),
        ): Img {
            time = t
            analyzer.analyze(img.proxy)
            return img
        }

        /** Fires with two frames (t=0, 200). */
        fun fireOnce() {
            frame(0)
            frame(200)
            assertEquals(1, fires.size)
        }

        fun stateNames() = states.map { it.first }
    }

    private fun verifyClosedOnce(
        img: Img,
        @Suppress("UNUSED_PARAMETER") label: String,
    ) {
        verify(exactly = 1) { img.proxy.close() }
    }

    // ---- 3-1. onFrame ----

    @Test
    fun `UT-FA-001 対象が 2 フレーム続けて写ると onFire を 1 回呼ぶ`() {
        val r = Rig()

        r.frame(0, listOf(RawDetection(0, 0.8f)))
        assertEquals("UT-FA-001 after first", emptyList<TargetHit>(), r.fires)
        r.frame(200, listOf(RawDetection(0, 0.9f)))

        assertEquals("UT-FA-001", listOf(TargetHit("cat", 0.9f)), r.fires)
    }

    @Test
    fun `UT-FA-002 対象がないフレームでは発火せず、WATCHING を通知する`() {
        val r = Rig()
        val frames =
            listOf(
                listOf(RawDetection(2, 0.99f)),
                listOf(RawDetection(0, 0.49f)),
                emptyList(),
                listOf(RawDetection(2, 0.9f)),
                listOf(RawDetection(0, 0.4f)),
            )
        frames.forEachIndexed { i, f -> r.frame(i * 200L, f) }

        assertEquals("UT-FA-002 fires", 0, r.fires.size)
        assertEquals("UT-FA-002 states", listOf(AutoCaptureState.WATCHING to null), r.states)
    }

    @Test
    fun `UT-FA-003 状態の通知は変化したときだけ（重複しない）`() {
        val r = Rig()
        val stateCountAfter = mutableMapOf<Long, Int>()
        var t = 0L
        val times = mutableListOf<Long>()
        for (i in 0 until 5) times += i * 200L // H x5: 0..800
        for (i in 0 until 10) times += 1000L + i * 200L // - x10: 1000..2800
        for (time in times) {
            t = time
            r.frame(t, if (t <= 800) cat else emptyList())
            stateCountAfter[t] = r.states.size
        }

        assertEquals(
            "UT-FA-003 states",
            listOf(AutoCaptureState.WATCHING, AutoCaptureState.WAITING, AutoCaptureState.WATCHING),
            r.stateNames(),
        )
        assertEquals("UT-FA-003 after t=0", 1, stateCountAfter[0])
        assertEquals("UT-FA-003 after t=200", 2, stateCountAfter[200])
        assertEquals("UT-FA-003 after t=2600", 2, stateCountAfter[2600])
        assertEquals("UT-FA-003 after t=2800", 3, stateCountAfter[2800])
        assertEquals("UT-FA-003 fires", 1, r.fires.size)
    }

    @Test
    fun `UT-FA-004 WAITING の通知は onFire より先に行う`() {
        val r = Rig()

        r.frame(0)
        r.frame(200)

        assertEquals("UT-FA-004", listOf("State(WATCHING)", "State(WAITING)", "Fire(cat)"), r.order)
    }

    @Test
    fun `UT-FA-005 保存中（busy）は発火せず、連続数も数えない`() {
        val r = Rig()
        r.busy = true
        r.frame(0)
        r.frame(200)
        r.frame(400)
        assertEquals("UT-FA-005 busy", 0, r.fires.size)

        r.busy = false
        r.frame(600)
        assertEquals("UT-FA-005 first after busy", 0, r.fires.size)
        r.frame(800)
        assertEquals("UT-FA-005 second after busy", 1, r.fires.size)
    }

    @Test
    fun `UT-FA-006 対象ラベルが差し替えられると、トリガーを最初からやり直す`() {
        // A: one frame, swap, one frame
        val a = Rig()
        a.frame(0)
        a.targets.set(AutoCaptureTargets(setOf("cat", "dog"), 0.5f))
        a.frame(200)
        assertEquals("UT-FA-006 A", 0, a.fires.size)

        // B: fired (WAITING), swap, two frames
        val b = Rig()
        b.fireOnce()
        b.targets.set(AutoCaptureTargets(setOf("cat", "dog"), 0.5f))
        b.frame(400)
        assertEquals("UT-FA-006 B swapped frame state", AutoCaptureState.WATCHING, b.states.last().first)
        assertEquals("UT-FA-006 B no fire yet", 1, b.fires.size)
        b.frame(600)
        assertEquals("UT-FA-006 B fires again", 2, b.fires.size)
    }

    @Test
    fun `UT-FA-007 内容が同じでも、別のインスタンスに差し替えたらリセットする（参照の比較）`() {
        val a = Rig()
        a.frame(0)
        a.targets.set(AutoCaptureTargets(setOf("cat"), 0.5f))
        a.frame(200)
        assertEquals("UT-FA-007 A", 0, a.fires.size)

        val b = Rig()
        b.frame(0)
        b.frame(200)
        assertEquals("UT-FA-007 B", 1, b.fires.size)
    }

    @Test
    fun `UT-FA-008 しきい値の変更が次のフレームから反映される`() {
        val r = Rig()
        r.frame(0, listOf(RawDetection(0, 0.6f)))
        r.frame(200, listOf(RawDetection(0, 0.6f)))
        assertEquals("UT-FA-008 first fire", 1, r.fires.size)

        r.targets.set(AutoCaptureTargets(setOf("cat"), 0.7f))
        var t = 400L
        repeat(3) {
            r.frame(t, listOf(RawDetection(0, 0.6f)))
            t += 200
        }
        assertEquals("UT-FA-008 below new threshold", 1, r.fires.size)

        r.frame(t, listOf(RawDetection(0, 0.7f)))
        r.frame(t + 200, listOf(RawDetection(0, 0.7f)))
        assertEquals("UT-FA-008 at new threshold", 2, r.fires.size)
    }

    @Test
    fun `UT-FA-009 対象ラベルが空のときは何も拾わない`() {
        val r = Rig(AtomicReference(AutoCaptureTargets(emptySet(), 0.5f)))

        repeat(5) { r.frame(it * 200L, listOf(RawDetection(0, 0.99f))) }

        assertEquals("UT-FA-009 fires", 0, r.fires.size)
        assertEquals("UT-FA-009 states", listOf(AutoCaptureState.WATCHING to null), r.states)
    }

    @Test
    fun `UT-FA-010 rearm() で、次のフレームから監視に戻す`() {
        val r = Rig()
        r.fireOnce()
        val before = r.states.size

        r.analyzer.rearm()
        assertEquals("UT-FA-010 rearm alone", before, r.states.size)

        r.frame(400)
        assertEquals("UT-FA-010 WATCHING reported", AutoCaptureState.WATCHING, r.states.last().first)
        assertEquals("UT-FA-010 no fire yet", 1, r.fires.size)
        r.frame(600)
        assertEquals("UT-FA-010 fires again", 2, r.fires.size)
    }

    @Test
    fun `UT-FA-011 rearm() は 1 回の要求につき 1 回だけ反映される`() {
        val a = Rig()
        a.fireOnce()
        a.analyzer.rearm()
        a.frame(400)
        a.frame(600)
        assertEquals("UT-FA-011 A re-fired", 2, a.fires.size)
        val statesAfterRefire = a.states.size
        for (i in 0 until 5) a.frame(800L + i * 200)
        assertEquals("UT-FA-011 A no more fires", 2, a.fires.size)
        assertEquals("UT-FA-011 A state unchanged", statesAfterRefire, a.states.size)
        assertEquals("UT-FA-011 A still waiting", AutoCaptureState.WAITING, a.states.last().first)

        val b = Rig()
        b.fireOnce()
        b.analyzer.rearm()
        b.analyzer.rearm()
        b.frame(400)
        assertEquals("UT-FA-011 B first", 1, b.fires.size)
        b.frame(600)
        assertEquals("UT-FA-011 B second", 2, b.fires.size)
    }

    @Test
    fun `UT-FA-012 発火前の途中でも rearm() は連続数を消す`() {
        val r = Rig()
        r.frame(0)

        r.analyzer.rearm()
        r.frame(200)

        assertEquals("UT-FA-012", 0, r.fires.size)
    }

    @Test
    fun `UT-FA-013 rearm() は別スレッドから呼んでも反映される`() {
        val r = Rig()
        r.fireOnce()

        Thread { r.analyzer.rearm() }.apply {
            start()
            join()
        }
        r.frame(400)

        assertEquals("UT-FA-013", AutoCaptureState.WATCHING, r.states.last().first)
    }

    @Test
    fun `UT-FA-014 自動撮影の状態 AutoCaptureState の JS 値`() {
        val expected =
            mapOf(
                AutoCaptureState.OFF to "off",
                AutoCaptureState.LOADING to "loading",
                AutoCaptureState.WATCHING to "watching",
                AutoCaptureState.WAITING to "waiting",
                AutoCaptureState.SAVING to "saving",
                AutoCaptureState.ERROR to "error",
            )
        assertEquals("UT-FA-014 size", 6, AutoCaptureState.values().size)
        assertEquals("UT-FA-014 values", expected, AutoCaptureState.values().associateWith { it.js })
    }

    // ---- 3-2. analyze ----

    @Test
    fun `UT-FA-015 最初のフレームでモデルを読み込み、LOADING から WATCHING を通知する`() {
        val r = Rig()

        r.analyzeAt(0)
        r.analyzeAt(200)
        r.analyzeAt(400)

        assertEquals("UT-FA-015 newDetector", 1, r.newDetectorCalls)
        assertEquals("UT-FA-015 states", listOf(AutoCaptureState.LOADING to null, AutoCaptureState.WATCHING to null), r.states)
        assertEquals("UT-FA-015 detect", 3, r.detectCalls)
    }

    @Test
    fun `UT-FA-016 モデルを読み込めなければ ERROR を通知し、以後のフレームは処理しない`() {
        val r = Rig()
        val boom = AppException(ErrorCode.MODEL_INVALID, "bad model")
        r.newDetectorFailure = boom
        val images = (0 until 5).map { r.analyzeAt(it * 200L) }

        assertEquals(
            "UT-FA-016 states",
            listOf(AutoCaptureState.LOADING to null, AutoCaptureState.ERROR to ErrorCode.MODEL_INVALID),
            r.states,
        )
        assertEquals("UT-FA-016 newDetector", 1, r.newDetectorCalls)
        assertEquals("UT-FA-016 fires", 0, r.fires.size)
        assertEquals("UT-FA-016 detect", 0, r.detectCalls)
        val errors = r.logs.at(AppLogger.Level.ERROR)
        assertEquals("UT-FA-016 one ERROR log", 1, errors.size)
        assertTrue("UT-FA-016 code in log", errors[0].message.contains("code=MODEL_INVALID"))
        assertSame("UT-FA-016 cause", boom, errors[0].error)
        images.forEach { verify(exactly = 1) { it.proxy.close() } }
    }

    @Test
    fun `UT-FA-017 読み込みの失敗のコードを引き継ぐ。想定外の RuntimeException は MODEL_INVALID にする`() {
        val a = Rig()
        a.newDetectorFailure = AppException(ErrorCode.INFERENCE_ERROR, "x")
        a.analyzeAt(0)
        assertEquals("UT-FA-017 A", AutoCaptureState.ERROR to ErrorCode.INFERENCE_ERROR, a.states[1])

        val b = Rig()
        val boom = IllegalStateException("boom")
        b.newDetectorFailure = boom
        b.analyzeAt(0)
        assertEquals("UT-FA-017 B", AutoCaptureState.ERROR to ErrorCode.MODEL_INVALID, b.states[1])
        assertSame("UT-FA-017 B log cause", boom, b.logs.at(AppLogger.Level.ERROR).single().error)
    }

    @Test
    fun `UT-FA-018 解析は最大 5 フレーム 秒に間引く（200 ms 未満のフレームは捨てる）`() {
        val r = Rig()
        val images = listOf(0L, 199L, 200L, 399L, 400L).map { r.analyzeAt(it) }

        assertEquals("UT-FA-018 detect", 3, r.detectCalls)
        images.forEach { verify(exactly = 1) { it.proxy.close() } }

        for (first in listOf(0L, -5L)) {
            val other = Rig()
            other.analyzeAt(first)
            assertEquals("UT-FA-018 first frame at $first is analyzed", 1, other.detectCalls)
        }
    }

    @Test
    fun `UT-FA-019 保存中（busy）のフレームは解析せず、間引きの基準時刻も進めない`() {
        val r = Rig()
        r.analyzeAt(0)
        r.busy = true
        val skipped = listOf(300L, 500L, 700L).map { r.analyzeAt(it) }
        r.busy = false
        val last = r.analyzeAt(720)

        assertEquals("UT-FA-019 detect", 2, r.detectCalls)
        skipped.forEach { verify(exactly = 0) { it.proxy.toBitmap() } }
        skipped.forEach { verify(exactly = 1) { it.proxy.close() } }
        verify(exactly = 1) { last.proxy.close() }
    }

    @Test
    fun `UT-FA-020 推論が失敗したフレームは捨て、次のフレームで再試行する`() {
        val r = Rig()
        r.detectBehavior = { call -> if (call == 1) throw AppException(ErrorCode.INFERENCE_ERROR, "boom") }

        r.analyzeAt(0)
        assertEquals("UT-FA-020 after first", listOf(AutoCaptureState.LOADING), r.stateNames())
        r.analyzeAt(200)
        assertEquals("UT-FA-020 after second", listOf(AutoCaptureState.LOADING, AutoCaptureState.WATCHING), r.stateNames())
        r.analyzeAt(400)

        assertEquals("UT-FA-020 detect", 3, r.detectCalls)
        assertEquals("UT-FA-020 warn", 1, r.logs.at(AppLogger.Level.WARN).size)
    }

    @Test
    fun `UT-FA-021 フレームを Bitmap にできなければ、そのフレームだけ捨てる`() {
        val r = Rig()
        val img = image(toBitmapFails = true)

        r.analyzeAt(0, img)

        assertEquals("UT-FA-021 detect", 0, r.detectCalls)
        assertEquals("UT-FA-021 warn", 1, r.logs.at(AppLogger.Level.WARN).size)
        verify(exactly = 1) { img.proxy.close() }
        assertEquals("UT-FA-021 states", listOf(AutoCaptureState.LOADING), r.stateNames())
    }

    @Test
    fun `UT-FA-022 解析した Bitmap は推論後に必ず recycle する`() {
        val a = Rig()
        a.analyzeAt(0)
        assertEquals("UT-FA-022 A passed", 1, a.passed.size)
        assertTrue("UT-FA-022 A recycled", a.passed[0].isRecycled)

        val b = Rig()
        b.detectBehavior = { throw AppException(ErrorCode.INFERENCE_ERROR, "boom") }
        b.analyzeAt(0)
        assertEquals("UT-FA-022 B passed", 1, b.passed.size)
        assertTrue("UT-FA-022 B recycled", b.passed[0].isRecycled)
    }

    @Test
    fun `UT-FA-023 フレームは rotationDegrees だけ回転して推論に渡し、元の Bitmap は解放する`() {
        val expected = mapOf(0 to (640 to 480), 90 to (480 to 640), 180 to (640 to 480), 270 to (480 to 640))
        for ((degrees, size) in expected) {
            val r = Rig()
            val img = image(rotation = degrees)

            r.analyzeAt(0, img)

            assertEquals("UT-FA-023 size $degrees", size, r.passedSizes.single())
            if (degrees == 0) {
                assertSame("UT-FA-023 same bitmap $degrees", img.bitmap, r.passed.single())
            } else {
                assertTrue("UT-FA-023 original recycled $degrees", img.bitmap.isRecycled)
            }
            assertTrue("UT-FA-023 passed recycled $degrees", r.passed.single().isRecycled)
        }
    }

    @Test
    fun `UT-FA-024 マッチングには検出器のラベル一覧を使う`() {
        val r = Rig(AtomicReference(AutoCaptureTargets(setOf("bird"), 0.5f)))
        r.detections = bird

        r.analyzeAt(0)
        r.analyzeAt(200)

        assertEquals("UT-FA-024", listOf(TargetHit("bird", 0.9f)), r.fires)
    }

    @Test
    fun `UT-FA-025 すべての経路で ImageProxy を閉じる`() {
        // normal
        run {
            val r = Rig()
            verifyClosedOnce(r.analyzeAt(0), "UT-FA-025 normal")
        }
        // throttled
        run {
            val r = Rig()
            r.analyzeAt(0)
            verifyClosedOnce(r.analyzeAt(100), "UT-FA-025 throttled")
        }
        // busy
        run {
            val r = Rig()
            r.busy = true
            verifyClosedOnce(r.analyzeAt(0), "UT-FA-025 busy")
        }
        // after a failed load
        run {
            val r = Rig()
            r.newDetectorFailure = IllegalStateException("x")
            r.analyzeAt(0)
            verifyClosedOnce(r.analyzeAt(200), "UT-FA-025 after load failure")
        }
        // after close
        run {
            val r = Rig()
            r.analyzeAt(0)
            r.analyzer.close()
            verifyClosedOnce(r.analyzeAt(200), "UT-FA-025 after close")
        }
        // inference failure
        run {
            val r = Rig()
            r.detectBehavior = { throw AppException(ErrorCode.INFERENCE_ERROR, "boom") }
            verifyClosedOnce(r.analyzeAt(0), "UT-FA-025 inference failure")
        }
        // bitmap conversion failure
        run {
            val r = Rig()
            verifyClosedOnce(r.analyzeAt(0, image(toBitmapFails = true)), "UT-FA-025 bitmap failure")
        }
    }

    @Test
    fun `UT-FA-026 読み込み後、最初の解析まで（保存中・間引き）は LOADING のまま`() {
        val r = Rig()
        r.busy = true

        r.analyzeAt(0)
        assertEquals("UT-FA-026 first states", listOf(AutoCaptureState.LOADING), r.stateNames())
        assertEquals("UT-FA-026 first newDetector", 1, r.newDetectorCalls)

        r.busy = false
        r.analyzeAt(10)
        assertEquals("UT-FA-026 second states", listOf(AutoCaptureState.LOADING, AutoCaptureState.WATCHING), r.stateNames())
        assertEquals("UT-FA-026 second newDetector", 1, r.newDetectorCalls)
    }

    @Test
    fun `UT-FA-027 close はモデルを 1 回だけ閉じ、以後のフレームは処理しない`() {
        val r = Rig()
        r.analyzeAt(0)

        r.analyzer.close()
        r.analyzer.close()
        val img = r.analyzeAt(200)

        verify(exactly = 1) { r.detector.close() }
        assertEquals("UT-FA-027 detect", 1, r.detectCalls)
        assertEquals("UT-FA-027 newDetector", 1, r.newDetectorCalls)
        verify(exactly = 1) { img.proxy.close() }
    }

    @Test
    fun `UT-FA-028 読み込み前・読み込み失敗後の close でも例外にならない`() {
        val a = Rig()
        a.analyzer.close()
        val imgA = a.analyzeAt(0)
        assertEquals("UT-FA-028 A newDetector", 0, a.newDetectorCalls)
        verify(exactly = 1) { imgA.proxy.close() }

        val b = Rig()
        b.newDetectorFailure = IllegalStateException("x")
        b.analyzeAt(0)
        b.analyzer.close()
        val imgB = b.analyzeAt(200)
        assertEquals("UT-FA-028 B newDetector", 1, b.newDetectorCalls)
        verify(exactly = 1) { imgB.proxy.close() }
    }

    @Test
    fun `UT-FA-029 停止後は通知も発火もしない`() {
        val r = Rig()
        r.detections = cat
        r.analyzeAt(0)
        val statesBefore = r.states.size

        r.analyzer.close()
        r.analyzeAt(200)

        assertEquals("UT-FA-029 fires", 0, r.fires.size)
        assertEquals("UT-FA-029 states", statesBefore, r.states.size)
        assertFalse("UT-FA-029 no fire order", r.order.any { it.startsWith("Fire") })
    }

    @Test
    fun `UT-FA-030 MIN_INTERVAL_MS は 200`() {
        assertEquals("UT-FA-030", 200L, FrameAnalyzer.MIN_INTERVAL_MS)
    }
}
