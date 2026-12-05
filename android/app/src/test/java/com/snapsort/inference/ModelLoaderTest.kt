package com.snapsort.inference

import android.content.res.AssetFileDescriptor
import android.content.res.AssetManager
import com.snapsort.common.AppException
import com.snapsort.common.ErrorCode
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.Tensor
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException

/** ModelLoader.readMetadata / load. Cases UT-LOAD-012..026 (parseLabels is in ModelLoaderParseLabelsTest). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ModelLoaderTest {
    private val labelsText = "cat\ndog\nbird\n"
    private val labels = listOf("cat", "dog", "bird")

    private fun modelJson(
        layout: String = "NCHW",
        labelsFile: String = "labels.txt",
        modelFile: String = "yolo26n.tflite",
    ) =
        """{"name":"yolo26n-coco","version":"1","modelFile":"$modelFile","labelsFile":"$labelsFile","inputSize":640,"inputLayout":"$layout","outputFormat":"end2end_xyxy_conf_cls","maxDetections":300}"""

    private lateinit var dummyModel: File
    private val opened = mutableListOf<String>()
    private lateinit var assets: AssetManager

    @Before
    fun setUp() {
        dummyModel = File.createTempFile("dummy-model", ".tflite")
        dummyModel.deleteOnExit()
        dummyModel.writeBytes(ByteArray(32) { it.toByte() })
        opened.clear()
    }

    @After
    fun tearDown() {
        unmockkAll()
        dummyModel.delete()
    }

    /**
     * Creates an AssetManager mock. [files] maps full asset path to bytes; anything else throws FileNotFoundException.
     * [openFdError] makes openFd throw; otherwise openFd returns a descriptor for a small dummy file.
     */
    private fun fakeAssets(
        files: Map<String, ByteArray>,
        openFdError: IOException? = null,
        openError: Throwable? = null,
    ): AssetManager {
        val am = mockk<AssetManager>()
        every { am.open(any<String>()) } answers {
            val name = firstArg<String>()
            opened += name
            if (openError != null) throw openError
            val bytes = files[name] ?: throw FileNotFoundException(name)
            ByteArrayInputStream(bytes)
        }
        every { am.openFd(any()) } answers {
            if (openFdError != null) throw openFdError
            val fd = mockk<AssetFileDescriptor>()
            every { fd.fileDescriptor } returns FileInputStream(dummyModel).fd
            every { fd.startOffset } returns 0L
            every { fd.declaredLength } returns dummyModel.length()
            every { fd.close() } just Runs
            fd
        }
        assets = am
        return am
    }

    private fun standardFiles(
        layout: String = "NCHW",
        labelsFile: String = "labels.txt",
        dir: String = "models",
        json: String = modelJson(layout, labelsFile),
        labelBytes: ByteArray = labelsText.toByteArray(Charsets.UTF_8),
    ): Map<String, ByteArray> =
        mapOf(
            "$dir/model.json" to json.toByteArray(Charsets.UTF_8),
            "$dir/$labelsFile" to labelBytes,
        )

    private fun tensor(
        tensorShape: IntArray,
        type: DataType,
    ): Tensor =
        mockk<Tensor>().also {
            every { it.shape() } returns tensorShape
            every { it.dataType() } returns type
        }

    private var factoryCalls = 0

    private fun stubInterpreter(
        inShape: IntArray = intArrayOf(1, 3, 640, 640),
        inType: DataType = DataType.FLOAT32,
        outShape: IntArray = intArrayOf(1, 300, 6),
        outType: DataType = DataType.FLOAT32,
    ): Interpreter {
        val ip = mockk<Interpreter>()
        every { ip.getInputTensor(0) } returns tensor(inShape, inType)
        every { ip.getOutputTensor(0) } returns tensor(outShape, outType)
        every { ip.close() } just Runs
        return ip
    }

    /** ModelLoader whose interpreter factory returns [interpreter] (or throws [factoryError]) and counts calls. */
    private fun loaderWith(
        am: AssetManager,
        interpreter: Interpreter?,
        dir: String = "models",
        factoryError: Throwable? = null,
    ): ModelLoader {
        factoryCalls = 0
        return ModelLoader(am, dir, ModelLoader.NUM_THREADS) { _, _ ->
            factoryCalls++
            if (factoryError != null) throw factoryError
            interpreter!!
        }
    }

    private fun failure(block: () -> Unit): AppException {
        try {
            block()
        } catch (e: AppException) {
            return e
        }
        throw AssertionError("expected AppException(MODEL_INVALID) but nothing was thrown")
    }

    private fun assertModelInvalid(
        id: String,
        e: AppException,
        contains: String? = null,
    ) {
        assertEquals("$id errorCode", ErrorCode.MODEL_INVALID, e.errorCode)
        if (contains != null) {
            assertTrue("$id message '${e.message}' should contain '$contains'", e.message!!.contains(contains))
        }
    }

    // ---- readMetadata ----

    @Test
    fun `UT-LOAD-012 model_json と labels を読み、設定とラベルを返す`() {
        val am = fakeAssets(standardFiles())
        val (config, readLabels) = ModelLoader(am).readMetadata()
        assertEquals("UT-LOAD-012 name", "yolo26n-coco", config.name)
        assertEquals("UT-LOAD-012 inputSize", 640, config.inputSize)
        assertEquals("UT-LOAD-012 labels", labels, readLabels)
        assertEquals("UT-LOAD-012 opened", listOf("models/model.json", "models/labels.txt"), opened.toList())
        verify(exactly = 0) { am.openFd(any()) }
    }

    @Test
    fun `UT-LOAD-013 labelsFile に指定した名前のファイルを読む`() {
        val am = fakeAssets(standardFiles(labelsFile = "my_labels.txt"))
        val (_, readLabels) = ModelLoader(am).readMetadata()
        assertEquals("UT-LOAD-013 default dir labels", labels, readLabels)
        assertEquals("UT-LOAD-013 default dir opened", listOf("models/model.json", "models/my_labels.txt"), opened.toList())

        opened.clear()
        val am2 = fakeAssets(standardFiles(labelsFile = "my_labels.txt", dir = "custom"))
        val (_, readLabels2) = ModelLoader(am2, "custom").readMetadata()
        assertEquals("UT-LOAD-013 custom dir labels", labels, readLabels2)
        assertEquals("UT-LOAD-013 custom dir opened", listOf("custom/model.json", "custom/my_labels.txt"), opened.toList())
    }

    @Test
    fun `UT-LOAD-014 model_json またはラベルファイルが存在しない場合は MODEL_INVALID`() {
        // A: model.json missing
        val a = failure { ModelLoader(fakeAssets(emptyMap())).readMetadata() }
        assertModelInvalid("UT-LOAD-014 A", a, "model.json")
        assertTrue("UT-LOAD-014 A cause", a.cause is IOException)

        // B: labels.txt missing
        val bFiles = mapOf("models/model.json" to modelJson().toByteArray())
        val b = failure { ModelLoader(fakeAssets(bFiles)).readMetadata() }
        assertModelInvalid("UT-LOAD-014 B", b, "labels.txt")
        assertTrue("UT-LOAD-014 B cause", b.cause is IOException)
    }

    @Test
    fun `UT-LOAD-015 model_json またはラベルの内容が不正な場合は MODEL_INVALID`() {
        // A: invalid JSON
        val a = failure { ModelLoader(fakeAssets(standardFiles(json = "{"))).readMetadata() }
        assertModelInvalid("UT-LOAD-015 A", a)
        // B: empty labels
        val b = failure { ModelLoader(fakeAssets(standardFiles(labelBytes = ByteArray(0)))).readMetadata() }
        assertModelInvalid("UT-LOAD-015 B", b)
        // C: reserved label
        val c = failure { ModelLoader(fakeAssets(standardFiles(labelBytes = "cat\nunknown\n".toByteArray()))).readMetadata() }
        assertModelInvalid("UT-LOAD-015 C", c)
        // D: labelsFile with path traversal -> labels asset is never opened
        val files = mapOf("models/model.json" to modelJson(labelsFile = "../x").toByteArray(), "models/../x" to labelsText.toByteArray())
        opened.clear()
        val d = failure { ModelLoader(fakeAssets(files)).readMetadata() }
        assertModelInvalid("UT-LOAD-015 D", d)
        assertEquals("UT-LOAD-015 D opened", listOf("models/model.json"), opened.toList())
    }

    @Test
    fun `UT-LOAD-016 日本語を含むラベルファイルを UTF-8 で読む`() {
        val am = fakeAssets(standardFiles(labelBytes = "ねこ\n犬\n".toByteArray(Charsets.UTF_8)))
        val (_, readLabels) = ModelLoader(am).readMetadata()
        assertEquals("UT-LOAD-016", listOf("ねこ", "犬"), readLabels)
    }

    // ---- load ----

    @Test
    fun `UT-LOAD-017 入出力テンソルが一致するモデルを LoadedModel として返す（NCHW と NHWC）`() {
        for ((layout, inShape) in listOf(
            "NCHW" to intArrayOf(1, 3, 640, 640),
            "NHWC" to intArrayOf(1, 640, 640, 3),
        )) {
            val ip = stubInterpreter(inShape = inShape)
            val model = loaderWith(fakeAssets(standardFiles(layout = layout)), ip).load()
            assertEquals("UT-LOAD-017 layout $layout", InputLayout.valueOf(layout), model.config.inputLayout)
            assertEquals("UT-LOAD-017 labels $layout", labels, model.labels)
            assertSame("UT-LOAD-017 interpreter $layout", ip, model.interpreter)
            assertEquals("UT-LOAD-017 factory calls $layout", 1, factoryCalls)
        }
    }

    @Test
    fun `UT-LOAD-018 入力テンソルの形状がレイアウトと inputSize に一致しない場合は MODEL_INVALID`() {
        val cases =
            listOf(
                "NCHW" to intArrayOf(1, 640, 640, 3),
                "NCHW" to intArrayOf(1, 3, 320, 320),
                "NCHW" to intArrayOf(1, 3, 640, 480),
                "NCHW" to intArrayOf(3, 640, 640),
                "NCHW" to intArrayOf(1, 3, 640, 640, 1),
                "NHWC" to intArrayOf(1, 3, 640, 640),
            )
        for ((layout, inShape) in cases) {
            val ip = stubInterpreter(inShape = inShape)
            val e = failure { loaderWith(fakeAssets(standardFiles(layout = layout)), ip).load() }
            val id = "UT-LOAD-018 $layout ${inShape.contentToString()}"
            assertModelInvalid(id, e, "input tensor")
            assertTrue("$id actual shape in '${e.message}'", e.message!!.contains(inShape.contentToString()))
            val expected = if (layout == "NCHW") "[1, 3, 640, 640]" else "[1, 640, 640, 3]"
            assertTrue("$id expected shape in '${e.message}'", e.message!!.contains(expected))
        }
    }

    @Test
    fun `UT-LOAD-019 入力テンソルのデータ型が FLOAT32 でない場合は MODEL_INVALID`() {
        for (type in listOf(DataType.UINT8, DataType.INT8, DataType.INT32)) {
            val ip = stubInterpreter(inType = type)
            val e = failure { loaderWith(fakeAssets(standardFiles()), ip).load() }
            assertModelInvalid("UT-LOAD-019 $type", e, type.name)
        }
    }

    @Test
    fun `UT-LOAD-020 出力テンソルの形状が 1, maxDetections, 6 でない場合は MODEL_INVALID`() {
        val shapes =
            listOf(
                intArrayOf(1, 84, 8400),
                intArrayOf(1, 300, 5),
                intArrayOf(1, 300, 7),
                intArrayOf(1, 100, 6),
                intArrayOf(300, 6),
                intArrayOf(1, 300, 6, 1),
            )
        for (outShape in shapes) {
            val ip = stubInterpreter(outShape = outShape)
            val e = failure { loaderWith(fakeAssets(standardFiles()), ip).load() }
            assertModelInvalid("UT-LOAD-020 ${outShape.contentToString()}", e, "output tensor")
        }
    }

    @Test
    fun `UT-LOAD-021 出力テンソルのデータ型が FLOAT32 でない場合は MODEL_INVALID`() {
        for (type in listOf(DataType.UINT8, DataType.INT8, DataType.INT32)) {
            val ip = stubInterpreter(outType = type)
            val e = failure { loaderWith(fakeAssets(standardFiles()), ip).load() }
            assertModelInvalid("UT-LOAD-021 $type", e)
        }
    }

    @Test
    fun `UT-LOAD-022 検証に失敗したときは Interpreter を閉じてから例外を送出する`() {
        // invalid input tensor
        val ipA = stubInterpreter(inShape = intArrayOf(1, 640, 640, 3))
        val a = failure { loaderWith(fakeAssets(standardFiles()), ipA).load() }
        assertModelInvalid("UT-LOAD-022 input", a)
        verify(exactly = 1) { ipA.close() }

        // invalid output tensor
        val ipB = stubInterpreter(outShape = intArrayOf(1, 84, 8400))
        val b = failure { loaderWith(fakeAssets(standardFiles()), ipB).load() }
        assertModelInvalid("UT-LOAD-022 output", b)
        verify(exactly = 1) { ipB.close() }
    }

    @Test
    fun `UT-LOAD-023 Interpreter を生成できない場合は MODEL_INVALID`() {
        val original = IllegalArgumentException("bad model")
        val e = failure { loaderWith(fakeAssets(standardFiles()), null, factoryError = original).load() }
        assertModelInvalid("UT-LOAD-023", e, "cannot create interpreter")
        assertSame("UT-LOAD-023 cause", original, e.cause)
        assertEquals("UT-LOAD-023 factory calls", 1, factoryCalls)
    }

    @Test
    fun `UT-LOAD-024 モデルファイルをマップできない場合は MODEL_INVALID`() {
        val ip = stubInterpreter()
        val am = fakeAssets(standardFiles(), openFdError = FileNotFoundException("compressed asset"))
        val e = failure { loaderWith(am, ip).load() }
        assertModelInvalid("UT-LOAD-024", e, "cannot map")
        assertTrue("UT-LOAD-024 file name in '${e.message}'", e.message!!.contains("yolo26n.tflite"))
        assertEquals("UT-LOAD-024 factory calls", 0, factoryCalls)
    }

    @Test
    fun `UT-LOAD-025 メタデータが不正ならモデル本体を読まない`() {
        val ip = stubInterpreter()
        val am = fakeAssets(standardFiles(json = "{"))
        val e = failure { loaderWith(am, ip).load() }
        assertModelInvalid("UT-LOAD-025", e)
        verify(exactly = 0) { am.openFd(any()) }
        assertEquals("UT-LOAD-025 factory calls", 0, factoryCalls)
    }

    @Test
    fun `UT-LOAD-026 LoadedModel_close は Interpreter を閉じ、定数が設計値どおり`() {
        val config = ModelConfig.parse(modelJson())
        val interpreter = mockk<Interpreter>(relaxed = true)
        LoadedModel(config, labels, interpreter).close()
        verify(exactly = 1) { interpreter.close() }
        assertEquals("UT-LOAD-026 NUM_THREADS", 4, ModelLoader.NUM_THREADS)
        assertEquals("UT-LOAD-026 DEFAULT_ASSET_DIR", "models", ModelLoader.DEFAULT_ASSET_DIR)
        assertEquals("UT-LOAD-026 MODEL_JSON", "model.json", ModelLoader.MODEL_JSON)
    }
}
