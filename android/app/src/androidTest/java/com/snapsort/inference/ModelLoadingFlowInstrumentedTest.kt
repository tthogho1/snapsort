package com.snapsort.inference

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.snapsort.common.AppException
import com.snapsort.common.ErrorCode
import com.snapsort.testutil.TempFiles
import com.snapsort.testutil.TestSupport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.tensorflow.lite.DataType

/**
 * 結合テスト: モデル読み込みフロー（docs/tests/integration/model-loading-flow.md, IT-MDL-001..015）。
 * 正常系は本体 APK の assets、異常系はテスト APK の assets の `models-invalid-<id>/`
 * （app/build.gradle の generateModelFixtures が実モデルから生成）を ModelLoader(assets, assetDir) で読む。
 */
@RunWith(AndroidJUnit4::class)
class ModelLoadingFlowInstrumentedTest {
    private lateinit var temp: TempFiles

    @Before
    fun setUp() {
        temp = TempFiles("it-mdl")
    }

    @After
    fun tearDown() {
        temp.cleanup()
    }

    private fun invalidLoader(id: String) = ModelLoader(TestSupport.testAssets, "models-invalid-$id")

    /** Runs [block], requires AppException(MODEL_INVALID) and that no other exception type leaks. */
    private fun expectModelInvalid(
        label: String,
        block: () -> Any?,
    ): AppException {
        val result =
            try {
                block()
            } catch (e: AppException) {
                assertEquals("$label error code", ErrorCode.MODEL_INVALID, e.errorCode)
                return e
            } catch (t: Throwable) {
                fail("$label: ${t.javaClass.name} leaked instead of AppException: ${t.message}")
                return AppException(ErrorCode.E_UNEXPECTED, "unreachable")
            }
        (result as? AutoCloseable)?.close()
        fail("$label: expected AppException(MODEL_INVALID) but succeeded")
        return AppException(ErrorCode.E_UNEXPECTED, "unreachable")
    }

    private fun median(values: List<Long>): Long = values.sorted()[values.size / 2]

    // ---- IT-MDL-001..005 ----

    @Test
    fun it_mdl_001_real_assets_model_set_loads() {
        val (config, labels) = ModelLoader(TestSupport.target.assets).readMetadata()
        assertEquals("IT-MDL-001 name", "yolo26n-coco", config.name)
        assertEquals("IT-MDL-001 version", "1", config.version)
        assertEquals("IT-MDL-001 inputSize", 640, config.inputSize)
        assertEquals("IT-MDL-001 label count", 80, labels.size)

        val model = ModelLoader(TestSupport.target.assets).load()
        assertNotNull("IT-MDL-001 interpreter", model.interpreter)
        assertEquals("IT-MDL-001 config name", "yolo26n-coco", model.config.name)
        assertEquals("IT-MDL-001 labels", 80, model.labels.size)
        model.close()
    }

    @Test
    fun it_mdl_002_tensor_shapes_match_model_json() {
        TestSupport.loadRealModel().use { model ->
            val interpreter = model.interpreter
            assertEquals("IT-MDL-002 input count", 1, interpreter.inputTensorCount)
            assertEquals("IT-MDL-002 output count", 1, interpreter.outputTensorCount)
            val input = interpreter.getInputTensor(0)
            val output = interpreter.getOutputTensor(0)
            assertEquals("IT-MDL-002 input shape", listOf(1, 3, 640, 640), input.shape().toList())
            assertEquals("IT-MDL-002 input type", DataType.FLOAT32, input.dataType())
            assertEquals("IT-MDL-002 output shape", listOf(1, 300, 6), output.shape().toList())
            assertEquals("IT-MDL-002 output type", DataType.FLOAT32, output.dataType())
        }
    }

    @Test
    fun it_mdl_003_labels_are_coco_80_classes() {
        val labels = ModelLoader(TestSupport.target.assets).readMetadata().second
        assertEquals("IT-MDL-003 count", 80, labels.size)
        assertEquals("IT-MDL-003 first", "person", labels.first())
        assertEquals("IT-MDL-003 last", "toothbrush", labels.last())
        assertEquals("IT-MDL-003 id 5", "bus", labels[5])
        assertEquals("IT-MDL-003 id 2", "car", labels[2])
        assertTrue("IT-MDL-003 no blank labels", labels.none { it.isBlank() })
        assertEquals("IT-MDL-003 no duplicates", labels.size, labels.toSet().size)
        assertTrue("IT-MDL-003 no unknown", labels.none { it.equals("unknown", ignoreCase = true) })
    }

    @Test
    fun it_mdl_004_tflite_is_stored_uncompressed_and_is_not_an_lfs_pointer() {
        // openFd throws FileNotFoundException when the entry is compressed (noCompress missing).
        val length =
            TestSupport.target.assets
                .openFd("models/yolo26n.tflite")
                .use { it.declaredLength }
        assertTrue("IT-MDL-004 declaredLength=$length (< 1 MB, LFS pointer?)", length >= 1_000_000L)
    }

    @Test
    fun it_mdl_005_repeated_load_and_close_works() {
        val durations = ArrayList<Long>()
        repeat(20) {
            val t0 = System.nanoTime()
            ModelLoader(TestSupport.target.assets).load().close()
            durations += (System.nanoTime() - t0) / 1_000_000
        }
        Log.i(TAG, "IT-MDL-005 load+close median=${median(durations)}ms max=${durations.max()}ms all=$durations")
        val first = durations.take(10).average()
        val last = durations.takeLast(10).average()
        assertTrue("IT-MDL-005 last half avg ${last}ms > 3x first half avg ${first}ms", last <= first * 3)
    }

    // ---- IT-MDL-006..013 ----

    @Test
    fun it_mdl_006_input_size_mismatch_is_model_invalid() {
        val e = expectModelInvalid("IT-MDL-006") { invalidLoader("A").load() }
        val msg = e.message ?: ""
        assertTrue("IT-MDL-006 actual input shape in message: $msg", msg.contains("[1, 3, 640, 640]"))
        assertTrue("IT-MDL-006 expected input shape in message: $msg", msg.contains("[1, 3, 320, 320]"))
    }

    @Test
    fun it_mdl_007_max_detections_mismatch_is_model_invalid() {
        val e = expectModelInvalid("IT-MDL-007") { invalidLoader("B").load() }
        val msg = e.message ?: ""
        assertTrue("IT-MDL-007 actual output shape in message: $msg", msg.contains("[1, 300, 6]"))
        assertTrue("IT-MDL-007 expected output shape in message: $msg", msg.contains("[1, 100, 6]"))
    }

    @Test
    fun it_mdl_008_input_layout_mismatch_is_model_invalid() {
        expectModelInvalid("IT-MDL-008") { invalidLoader("C").load() }
    }

    @Test
    fun it_mdl_009_unsupported_output_format_is_model_invalid() {
        expectModelInvalid("IT-MDL-009 readMetadata") { invalidLoader("D").readMetadata() }
        expectModelInvalid("IT-MDL-009 load") { invalidLoader("D").load() }
    }

    @Test
    fun it_mdl_010_reserved_label_is_model_invalid() {
        val e = expectModelInvalid("IT-MDL-010") { invalidLoader("E").readMetadata() }
        val msg = e.message ?: ""
        assertTrue("IT-MDL-010 message mentions reserved unknown: $msg", msg.contains("unknown") && msg.contains("reserved"))
    }

    @Test
    fun it_mdl_011_empty_and_blank_line_labels() {
        expectModelInvalid("IT-MDL-011 F1 (empty)") { invalidLoader("F1").readMetadata() }
        expectModelInvalid("IT-MDL-011 F2 (blank line)") { invalidLoader("F2").readMetadata() }
        val (_, labels) = invalidLoader("F3").readMetadata() // trailing blank lines are allowed
        assertEquals("IT-MDL-011 F3 label count", 80, labels.size)
    }

    @Test
    fun it_mdl_012_missing_model_file_is_model_invalid() {
        val loader = invalidLoader("G")
        val (config, _) = loader.readMetadata() // the model body is not read
        assertEquals("IT-MDL-012 modelFile", "missing.tflite", config.modelFile)
        val e = expectModelInvalid("IT-MDL-012") { loader.load() }
        assertTrue("IT-MDL-012 message has file name: ${e.message}", (e.message ?: "").contains("missing.tflite"))
    }

    @Test
    fun it_mdl_013_broken_tflite_is_model_invalid() {
        for (id in listOf("H1", "H2", "H3")) {
            expectModelInvalid("IT-MDL-013 $id") { invalidLoader(id).load() }
        }
    }

    // ---- IT-MDL-014..015 ----

    @Test
    fun it_mdl_014_normal_set_loads_after_a_validation_failure() {
        expectModelInvalid("IT-MDL-014 step1") { invalidLoader("A").load() }

        val bus = temp.image("bus.jpg")
        val bitmap = TestSupport.loadImage(bus)
        val r = TestSupport.newClassifier().use { it.classify(bitmap, 0.50f) }
        bitmap.recycle()
        assertEquals("IT-MDL-014 label after failure", "bus", r.label)
    }

    @Test
    fun it_mdl_015_error_messages_identify_the_cause() {
        val a = expectModelInvalid("IT-MDL-015 A") { invalidLoader("A").load() }.message ?: ""
        assertTrue("IT-MDL-015 A shape/type: $a", a.contains("[1, 3, 640, 640]") && a.contains("FLOAT32"))

        val e = expectModelInvalid("IT-MDL-015 E") { invalidLoader("E").readMetadata() }.message ?: ""
        assertTrue("IT-MDL-015 E reason (reserved): $e", e.contains("reserved"))

        val f1 = expectModelInvalid("IT-MDL-015 F1") { invalidLoader("F1").readMetadata() }.message ?: ""
        assertTrue("IT-MDL-015 F1 reason (empty): $f1", f1.contains("empty"))

        val f2 = expectModelInvalid("IT-MDL-015 F2") { invalidLoader("F2").readMetadata() }.message ?: ""
        assertTrue("IT-MDL-015 F2 reason (blank line): $f2", f2.contains("blank"))

        val g = expectModelInvalid("IT-MDL-015 G") { invalidLoader("G").load() }.message ?: ""
        assertTrue("IT-MDL-015 G file name: $g", g.contains("missing.tflite"))

        for (id in listOf("H1", "H2", "H3")) {
            val h = expectModelInvalid("IT-MDL-015 $id") { invalidLoader(id).load() }.message ?: ""
            assertTrue("IT-MDL-015 $id file name (yolo26n.tflite): $h", h.contains("yolo26n.tflite"))
        }
    }

    companion object {
        private const val TAG = "IT-MDL"
    }
}
