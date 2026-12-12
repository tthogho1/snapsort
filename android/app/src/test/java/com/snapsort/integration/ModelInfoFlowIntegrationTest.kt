package com.snapsort.integration

import android.content.res.AssetManager
import com.facebook.react.bridge.JavaOnlyMap
import com.facebook.react.bridge.ReadableType
import com.snapsort.common.AppLogger
import com.snapsort.testutil.IntegrationEnv
import com.snapsort.testutil.ModuleSide
import com.snapsort.testutil.PromiseProbe
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream

/**
 * docs/tests/integration/model-info-screen-flow.md (junit cases IT-MI-008, IT-MI-009).
 * Real: SnapSortModule.getModelInfo and ModelLoader.readMetadata. IT-MI-008 reads the app's real
 * assets/models/ (model.json, labels.txt; the .tflite is not read). IT-MI-009 replaces the
 * AssetManager (the boundary) with broken files.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ModelInfoFlowIntegrationTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val closeables = mutableListOf<AutoCloseable>()

    @After
    fun tearDown() {
        closeables.reversed().forEach { runCatching { it.close() } }
        unmockkAll()
    }

    private fun newEnv() = IntegrationEnv(tmp.newFolder(), useMockScheduler = true).also { closeables += it }

    private fun side(
        env: IntegrationEnv,
        assets: AssetManager? = null,
    ) = ModuleSide(env, assets).also { closeables += it }

    private fun realText(
        env: IntegrationEnv,
        file: String,
    ): String =
        env.appContext.assets
            .open("models/$file")
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }

    /** An AssetManager serving [files] (path -> content); any other path throws [missing] or an IOException. */
    private fun assetsOf(
        files: Map<String, String>,
        failure: Exception? = null,
    ): AssetManager =
        mockk<AssetManager>().also { am ->
            every { am.open(any<String>()) } answers {
                failure?.let { throw it }
                val path = firstArg<String>()
                val content = files[path] ?: throw java.io.FileNotFoundException(path)
                ByteArrayInputStream(content.toByteArray(Charsets.UTF_8))
            }
        }

    @Test
    fun `IT-MI-008 getModelInfoが実物のassetsから名前と版とクラス数と入力サイズを返す`() {
        val env = newEnv()
        val m = side(env)
        val started = System.nanoTime()

        val p = PromiseProbe().also { m.module.getModelInfo(it.promise) }
        val r = p.awaitResolved() as JavaOnlyMap

        assertEquals("IT-MI-008 name", "yolo26n-coco", r.getString("name"))
        assertEquals("IT-MI-008 version", "1", r.getString("version"))
        assertEquals("IT-MI-008 version is a string", ReadableType.String, r.getType("version"))
        assertEquals("IT-MI-008 numClasses", 80, r.getInt("numClasses"))
        assertEquals("IT-MI-008 numClasses is a number", ReadableType.Number, r.getType("numClasses"))
        assertEquals("IT-MI-008 inputSize", 640, r.getInt("inputSize"))
        assertEquals("IT-MI-008 inputSize is a number", ReadableType.Number, r.getType("inputSize"))
        assertEquals(
            "IT-MI-008 numClasses = lines of labels.txt",
            realText(env, "labels.txt").lines().count {
                it.isNotBlank()
            },
            r.getInt("numClasses"),
        )
        assertEquals("IT-MI-008 only the four fields", setOf("name", "version", "numClasses", "inputSize"), r.toHashMap().keys)
        assertEquals("IT-MI-008 resolved once", 1, p.resolveCalls.get())
        assertTrue("IT-MI-008 returns quickly (no .tflite is read)", System.nanoTime() - started < 10_000_000_000L)
    }

    @Test
    fun `IT-MI-009 不正なassetsではMODEL_INVALIDでrejectされ原因がメッセージとログに残る`() {
        // (a) model.json without inputSize
        val envA = newEnv()
        val json = JSONObject(realText(envA, "model.json")).also { it.remove("inputSize") }.toString()
        val labels = realText(envA, "labels.txt")
        val a =
            PromiseProbe().also {
                side(envA, assetsOf(mapOf("models/model.json" to json, "models/labels.txt" to labels))).module.getModelInfo(it.promise)
            }
        val ra = a.awaitRejected()
        assertEquals("IT-MI-009 a code", "MODEL_INVALID", ra.code)
        assertTrue(
            "IT-MI-009 a message names model.json: ${ra.message}",
            ra.message!!.contains("inputSize") || ra.message!!.contains("model.json"),
        )
        assertEquals("IT-MI-009 a settled once", 1, a.rejectCalls.get())
        assertEquals("IT-MI-009 a never resolved", 0, a.resolveCalls.get())
        assertCauseLogged("a", envA, "model.json")

        // (b) empty labels.txt
        val envB = newEnv()
        val b =
            PromiseProbe().also {
                side(
                    envB,
                    assetsOf(
                        mapOf(
                            "models/model.json" to realText(envB, "model.json"),
                            "models/labels.txt" to "",
                        ),
                    ),
                ).module.getModelInfo(it.promise)
            }
        val rb = b.awaitRejected()
        assertEquals("IT-MI-009 b code", "MODEL_INVALID", rb.code)
        assertTrue("IT-MI-009 b message names the labels: ${rb.message}", rb.message!!.contains("label"))
        assertEquals("IT-MI-009 b settled once", 1, b.rejectCalls.get())
        assertCauseLogged("b", envB, "label")

        // (c) an unexpected exception
        val envC = newEnv()
        val c =
            PromiseProbe().also {
                side(
                    envC,
                    assetsOf(emptyMap(), IllegalStateException("assets closed")),
                ).module.getModelInfo(it.promise)
            }
        // an IOException is a MODEL_INVALID (cannot read); anything else is unexpected
        val rc = c.awaitRejected()
        assertEquals("IT-MI-009 c code", "E_UNEXPECTED", rc.code)
        assertNotNull("IT-MI-009 c cause", rc.error)
        assertTrue("IT-MI-009 c logged", envC.logs.at(AppLogger.Level.ERROR).any { it.message.contains("E_UNEXPECTED") })
    }

    private fun assertCauseLogged(
        tag: String,
        env: IntegrationEnv,
        needle: String,
    ) {
        val logged = env.logs.lines.filter { it.level == AppLogger.Level.WARN || it.level == AppLogger.Level.ERROR }
        assertTrue("IT-MI-009 $tag the cause is in the log: ${env.logs.text()}", logged.any { it.message.contains(needle) })
    }
}
