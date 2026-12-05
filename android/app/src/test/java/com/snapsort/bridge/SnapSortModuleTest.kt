package com.snapsort.bridge

import android.content.res.AssetManager
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.JavaOnlyMap
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.WritableMap
import com.snapsort.common.AppException
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SnapSortModuleTest {
    private val modelJson =
        """{"name":"yolo26n-coco","version":"1","modelFile":"yolo26n.tflite","labelsFile":"labels.txt","inputSize":640,"inputLayout":"NCHW","outputFormat":"end2end_xyxy_conf_cls","maxDetections":300}"""

    /** WritableMap that does not touch native code (JavaOnlyMap) instead of WritableNativeMap. */
    private class FakeMap {
        val map: WritableMap = JavaOnlyMap()
        val store: Map<String, Any?> get() = (map as JavaOnlyMap).toHashMap()
    }

    private val createdMaps = CopyOnWriteArrayList<FakeMap>()
    private val openedAssets = CopyOnWriteArrayList<String>()
    private val openThreads = CopyOnWriteArrayList<Thread>()

    @Before
    fun setUp() {
        createdMaps.clear()
        openedAssets.clear()
        openThreads.clear()
        // Arguments.createMap() would create a native-backed WritableNativeMap; return a JavaOnlyMap instead.
        mockkStatic(Arguments::class)
        every { Arguments.createMap() } answers { FakeMap().also { createdMaps += it }.map }
    }

    @After
    fun tearDown() = unmockkAll()

    private fun labelsOf(n: Int): ByteArray = (0 until n).joinToString("\n", postfix = "\n") { "label$it" }.toByteArray()

    private fun context(
        files: Map<String, ByteArray> = defaultFiles(),
        openError: Throwable? = null,
    ): ReactApplicationContext {
        val am = mockk<AssetManager>()
        every { am.open(any<String>()) } answers {
            val name = firstArg<String>()
            openedAssets += name
            openThreads += Thread.currentThread()
            if (openError != null) throw openError
            ByteArrayInputStream(files[name] ?: throw FileNotFoundException(name))
        }
        val ctx = mockk<ReactApplicationContext>(relaxed = true)
        every { ctx.assets } returns am
        return ctx
    }

    private fun defaultFiles(labels: ByteArray = labelsOf(3)): Map<String, ByteArray> =
        mapOf(
            "models/model.json" to modelJson.toByteArray(),
            "models/labels.txt" to labels,
        )

    private fun storeOf(resolved: Any?): Map<String, Any?> {
        val found = createdMaps.firstOrNull { it.map === resolved }
        assertTrue("resolved value must be a map created by Arguments.createMap()", found != null)
        return found!!.store
    }

    private fun expectResolved(promise: Promise): Map<String, Any?> {
        val arg = slot<Any>()
        verify(exactly = 1, timeout = 5000) { promise.resolve(capture(arg)) }
        return storeOf(arg.captured)
    }

    private fun expectRejected(
        id: String,
        promise: Promise,
        code: String,
    ): Pair<String, Throwable> {
        val msg = slot<String>()
        val ex = slot<Throwable>()
        verify(exactly = 1, timeout = 5000) { promise.reject(code, capture(msg), capture(ex)) }
        verify(exactly = 0) { promise.resolve(any()) }
        assertTrue("$id message should not be empty", msg.captured.isNotEmpty())
        return msg.captured to ex.captured
    }

    @Test
    fun `UT-MOD-001 getModelInfo は name と version と numClasses と inputSize を resolve する`() {
        val promise = mockk<Promise>(relaxed = true)
        SnapSortModule(context()).getModelInfo(promise)

        val values = expectResolved(promise)
        assertEquals("UT-MOD-001 name", "yolo26n-coco", values["name"])
        assertEquals("UT-MOD-001 version", "1", values["version"])
        assertEquals("UT-MOD-001 numClasses", 3, (values["numClasses"] as Number).toInt())
        assertEquals("UT-MOD-001 inputSize", 640, (values["inputSize"] as Number).toInt())
        assertEquals("UT-MOD-001 keys", setOf("name", "version", "numClasses", "inputSize"), values.keys)
        verify(exactly = 0) { promise.reject(any<String>(), any<String>(), any<Throwable>()) }
    }

    @Test
    fun `UT-MOD-002 numClasses はラベルの行数と一致する`() {
        for (n in listOf(1, 80)) {
            val promise = mockk<Promise>(relaxed = true)
            SnapSortModule(context(defaultFiles(labelsOf(n)))).getModelInfo(promise)
            assertEquals("UT-MOD-002 n=$n", n, (expectResolved(promise)["numClasses"] as Number).toInt())
        }
    }

    @Test
    fun `UT-MOD-003 モデル設定が不正な場合は MODEL_INVALID で reject する`() {
        val cases =
            mapOf(
                "A model.json missing" to emptyMap<String, ByteArray>(),
                "B model.json invalid" to mapOf("models/model.json" to "{".toByteArray(), "models/labels.txt" to labelsOf(3)),
                "C labels empty" to defaultFiles(ByteArray(0)),
            )
        for ((name, files) in cases) {
            val promise = mockk<Promise>(relaxed = true)
            SnapSortModule(context(files)).getModelInfo(promise)
            val (_, ex) = expectRejected("UT-MOD-003 $name", promise, "MODEL_INVALID")
            assertTrue("UT-MOD-003 $name throwable is AppException", ex is AppException)
        }
    }

    @Test
    fun `UT-MOD-004 想定外の例外は E_UNEXPECTED で reject する`() {
        val boom = IllegalStateException("boom")
        val promise = mockk<Promise>(relaxed = true)
        SnapSortModule(context(openError = boom)).getModelInfo(promise)

        val msg = slot<String>()
        val ex = slot<Throwable>()
        verify(exactly = 1, timeout = 5000) { promise.reject("E_UNEXPECTED", capture(msg), capture(ex)) }
        assertEquals("UT-MOD-004 message", "boom", msg.captured)
        assertTrue("UT-MOD-004 throwable", ex.captured === boom)
        verify(exactly = 0) { promise.resolve(any()) }
    }

    @Test
    fun `UT-MOD-005 resolve か reject のどちらか一方だけが 1 回呼ばれる`() {
        // success
        val ok = mockk<Promise>(relaxed = true)
        SnapSortModule(context()).getModelInfo(ok)
        verify(exactly = 1, timeout = 5000) { ok.resolve(any()) }
        // failure (model.json missing)
        val ng = mockk<Promise>(relaxed = true)
        SnapSortModule(context(emptyMap())).getModelInfo(ng)
        verify(exactly = 1, timeout = 5000) { ng.reject(any<String>(), any<String>(), any<Throwable>()) }

        Thread.sleep(500)
        verify(exactly = 1) { ok.resolve(any()) }
        verify(exactly = 0) { ok.reject(any<String>(), any<String>(), any<Throwable>()) }
        verify(exactly = 0) { ng.resolve(any()) }
        verify(exactly = 1) { ng.reject(any<String>(), any<String>(), any<Throwable>()) }
    }

    @Test
    fun `UT-MOD-006 getModelInfo は呼び出しスレッドをブロックせず IO スレッドで処理する`() {
        val testThread = Thread.currentThread()
        val promise = mockk<Promise>(relaxed = true)
        SnapSortModule(context()).getModelInfo(promise)
        verify(exactly = 1, timeout = 5000) { promise.resolve(any()) }

        assertTrue("UT-MOD-006 assets were opened", openThreads.isNotEmpty())
        for (t in openThreads) {
            assertNotEquals("UT-MOD-006 thread differs from caller", testThread, t)
            assertTrue("UT-MOD-006 thread name '${t.name}'", t.name.startsWith("DefaultDispatcher-worker-"))
        }
    }

    @Test
    fun `UT-MOD-007 invalidate 後に getModelInfo を呼んでも Promise は決着しない`() {
        val module = SnapSortModule(context())
        val promise = mockk<Promise>(relaxed = true)
        module.invalidate()
        module.getModelInfo(promise)

        Thread.sleep(1000) // waiting is used only to confirm that nothing happens
        verify(exactly = 0) { promise.resolve(any()) }
        verify(exactly = 0) { promise.reject(any<String>(), any<String>(), any<Throwable>()) }
        assertEquals("UT-MOD-007 assets opened", 0, openedAssets.size)
    }

    @Test
    fun `UT-MOD-008 モジュール名は SnapSort である`() {
        assertEquals("UT-MOD-008 getName", "SnapSort", SnapSortModule(context()).getName())
        assertEquals("UT-MOD-008 NAME", "SnapSort", SnapSortModule.NAME)
    }

    @Test
    fun `UT-MOD-009 getModelInfo を連続して呼んでも毎回独立して結果を返す`() {
        val module = SnapSortModule(context())
        val promises = List(3) { mockk<Promise>(relaxed = true) }
        promises.forEach { module.getModelInfo(it) }
        val results = promises.map { expectResolved(it) }
        for ((i, values) in results.withIndex()) {
            assertEquals("UT-MOD-009 name #$i", "yolo26n-coco", values["name"])
            assertEquals("UT-MOD-009 version #$i", "1", values["version"])
            assertEquals("UT-MOD-009 numClasses #$i", 3, (values["numClasses"] as Number).toInt())
            assertEquals("UT-MOD-009 inputSize #$i", 640, (values["inputSize"] as Number).toInt())
        }
    }
}
