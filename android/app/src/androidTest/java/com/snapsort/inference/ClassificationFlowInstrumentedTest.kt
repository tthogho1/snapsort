package com.snapsort.inference

import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.snapsort.common.AppException
import com.snapsort.common.ErrorCode
import com.snapsort.testutil.TempFiles
import com.snapsort.testutil.TestSupport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import android.os.Build as OsBuild

/**
 * 結合テスト: 写真分類フロー（docs/tests/integration/classification-flow.md, IT-CLS-001..016）。
 * 実モデル・実 assets を使い、モックは使わない。関数名は API 29 以下の DEX 制約を避けるため snake_case（先頭がケース ID）。
 */
@RunWith(AndroidJUnit4::class)
class ClassificationFlowInstrumentedTest {
    private lateinit var temp: TempFiles

    @Before
    fun setUp() {
        temp = TempFiles("it-cls")
    }

    @After
    fun tearDown() {
        temp.cleanup()
    }

    /** Loads [file] via ImageLoader, classifies it and recycles the bitmap. */
    private fun classifyFile(
        classifier: YoloClassifier,
        file: File,
        threshold: Float = THRESHOLD,
        mimeType: String = "image/jpeg",
    ): Classification {
        val bitmap = TestSupport.loadImage(file, mimeType)
        try {
            return classifier.classify(bitmap, threshold)
        } finally {
            bitmap.recycle()
        }
    }

    private fun classifyOnce(
        file: File,
        threshold: Float = THRESHOLD,
        mimeType: String = "image/jpeg",
    ): Classification = TestSupport.newClassifier().use { classifyFile(it, file, threshold, mimeType) }

    private fun median(values: List<Long>): Long = values.sorted()[values.size / 2]

    // ---- IT-CLS-001..003 ----

    @Test
    fun it_cls_001_bus_is_classified_as_bus() {
        val r = classifyOnce(temp.image("bus.jpg"))
        assertEquals("IT-CLS-001 label", "bus", r.label)
        val conf = requireNotNull(r.confidence) { "IT-CLS-001 confidence is null" }
        assertTrue("IT-CLS-001 confidence range: $conf", conf >= 0.50f && conf <= 1.0f)
        assertEquals("IT-CLS-001 confidence reference", 0.925f, conf, 0.05f)
        assertEquals("IT-CLS-001 topScore == confidence", conf, r.topScore, 0f)
    }

    @Test
    fun it_cls_002_person_is_classified_as_person() {
        val r = classifyOnce(temp.image("person.jpg"))
        assertEquals("IT-CLS-002 label", "person", r.label)
        val conf = requireNotNull(r.confidence) { "IT-CLS-002 confidence is null" }
        assertTrue("IT-CLS-002 confidence >= 0.50: $conf", conf >= 0.50f)
        assertEquals("IT-CLS-002 confidence reference", 0.90f, conf, 0.05f)
    }

    @Test
    fun it_cls_003_empty_image_is_unknown() {
        val r = classifyOnce(temp.image("empty.jpg"))
        assertEquals("IT-CLS-003 label", LabelDecider.UNKNOWN_LABEL, r.label)
        assertNull("IT-CLS-003 confidence", r.confidence)
        assertTrue("IT-CLS-003 topScore range: ${r.topScore}", r.topScore >= 0f && r.topScore < THRESHOLD)
    }

    // ---- IT-CLS-004..005 ----

    @Test
    fun it_cls_004_threshold_095_turns_bus_into_unknown_and_keeps_topScore() {
        val bus = temp.image("bus.jpg")
        val base = classifyOnce(bus, 0.50f)
        val baseConf = requireNotNull(base.confidence) { "IT-CLS-004 precondition: IT-CLS-001 confidence is null" }
        assertTrue("IT-CLS-004 precondition: bus score < 0.95 ($baseConf)", baseConf < 0.95f)

        val r = classifyOnce(bus, 0.95f)
        assertEquals("IT-CLS-004 label", LabelDecider.UNKNOWN_LABEL, r.label)
        assertNull("IT-CLS-004 confidence", r.confidence)
        assertEquals("IT-CLS-004 topScore", baseConf, r.topScore, 0.005f)
    }

    @Test
    fun it_cls_005_threshold_010_still_adopts_the_top_label() {
        val bus = temp.image("bus.jpg")
        val base = classifyOnce(bus, 0.50f)
        val r = classifyOnce(bus, 0.10f)
        assertEquals("IT-CLS-005 label", "bus", r.label)
        assertEquals("IT-CLS-005 confidence", requireNotNull(base.confidence), requireNotNull(r.confidence), 0.005f)
    }

    // ---- IT-CLS-006..008 ----

    @Test
    fun it_cls_006_downsampled_decode_keeps_classification() {
        val src = TestSupport.decodeTestAsset("images/bus.jpg")
        val upscaled = Bitmap.createScaledBitmap(src, src.width * 2, src.height * 2, true)
        val file = temp.file("bus_x2.jpg")
        FileOutputStream(file).use { upscaled.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        val longSide = maxOf(upscaled.width, upscaled.height)
        src.recycle()
        upscaled.recycle()
        assertTrue("IT-CLS-006 precondition: long side >= 1280 ($longSide)", longSide >= 1280)

        val full = TestSupport.loadImage(file, minLongSide = Int.MAX_VALUE) // no down-sampling
        val small = TestSupport.loadImage(file, minLongSide = 640)
        val fullLong = maxOf(full.width, full.height)
        val smallLong = maxOf(small.width, small.height)
        assertTrue("IT-CLS-006 long side >= 640: $smallLong", smallLong >= 640)
        assertTrue("IT-CLS-006 smaller than original: $smallLong < $fullLong", smallLong < fullLong)
        val ratio = Math.round(fullLong.toDouble() / smallLong).toInt()
        assertEquals("IT-CLS-006 ratio is a power of two: $ratio", 1, Integer.bitCount(ratio))
        full.recycle()

        val r = TestSupport.newClassifier().use { it.classify(small, THRESHOLD) }
        small.recycle()
        assertEquals("IT-CLS-006 label", "bus", r.label)
    }

    @Test
    fun it_cls_007_exif_rotated_image_is_corrected_and_classified() {
        val original = TestSupport.decodeTestAsset("images/person.jpg")
        // Rotate the pixels 90 degrees clockwise; Orientation 8 (rotate 270 CW) brings them back upright.
        val rotated =
            Bitmap.createBitmap(
                original,
                0,
                0,
                original.width,
                original.height,
                Matrix().apply { postRotate(90f) },
                true,
            )
        val file = temp.file("person_rot.jpg")
        FileOutputStream(file).use { rotated.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        original.recycle()
        rotated.recycle()
        ExifInterface(file.absolutePath).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_270.toString())
            saveAttributes()
        }

        val expected = TestSupport.loadImage(temp.image("person.jpg"), minLongSide = Int.MAX_VALUE)
        val loaded = TestSupport.loadImage(file, minLongSide = Int.MAX_VALUE)
        assertEquals("IT-CLS-007 width", expected.width, loaded.width)
        assertEquals("IT-CLS-007 height", expected.height, loaded.height)
        expected.recycle()

        val r = TestSupport.newClassifier().use { it.classify(loaded, THRESHOLD) }
        loaded.recycle()
        assertEquals("IT-CLS-007 label", "person", r.label)
    }

    @Test
    fun it_cls_008_png_is_classified() {
        val src = TestSupport.decodeTestAsset("images/bus.jpg")
        val file = temp.file("bus.png")
        FileOutputStream(file).use { src.compress(Bitmap.CompressFormat.PNG, 100, it) }
        src.recycle()

        val r = classifyOnce(file, mimeType = "image/png")
        assertEquals("IT-CLS-008 label", "bus", r.label)
    }

    // ---- IT-CLS-009..010 ----

    @Test
    fun it_cls_009_corrupt_jpeg_is_decode_error_and_next_image_still_classifies() {
        val bytes = TestSupport.readTestAsset("images/bus.jpg")
        val corrupt = temp.file("corrupt.jpg").apply { writeBytes(bytes.copyOf(100)) } // header only, cut before SOF
        val person = temp.image("person.jpg")

        TestSupport.newClassifier().use { classifier ->
            val e =
                try {
                    TestSupport.loadImage(corrupt)
                    fail("IT-CLS-009 expected AppException(DECODE_ERROR)")
                    return
                } catch (e: AppException) {
                    e
                }
            assertEquals("IT-CLS-009 error code", ErrorCode.DECODE_ERROR, e.errorCode)
            val msg = (e.message ?: "").lowercase()
            assertFalse(
                "IT-CLS-009 message must not contain sensitive info: $msg",
                listOf("secret", "password", "token", "credential", "accesskey").any { msg.contains(it) },
            )

            val r = classifyFile(classifier, person)
            assertEquals("IT-CLS-009 label after failure", "person", r.label)
        }
    }

    @Test
    fun it_cls_010_empty_and_missing_files_are_decode_error() {
        val zero = temp.file("zero.jpg").apply { writeBytes(ByteArray(0)) }
        val missing = temp.file("does_not_exist.jpg")
        assertFalse(missing.exists())

        for ((name, file) in listOf("zero-byte" to zero, "missing" to missing)) {
            try {
                TestSupport.loadImage(file)
                fail("IT-CLS-010 $name: expected AppException(DECODE_ERROR)")
            } catch (e: AppException) {
                assertEquals("IT-CLS-010 $name error code", ErrorCode.DECODE_ERROR, e.errorCode)
            }
        }
    }

    // ---- IT-CLS-011..012 ----

    @Test
    fun it_cls_011_sequential_classification_has_no_state_leak() {
        val bus = temp.image("bus.jpg")
        val person = temp.image("person.jpg")
        val empty = temp.image("empty.jpg")
        val expected = listOf("bus", "unknown", "person", "unknown", "bus")
        val files = listOf(bus, empty, person, empty, bus)

        TestSupport.newClassifier().use { classifier ->
            val actual = files.map { classifyFile(classifier, it).label }
            assertEquals("IT-CLS-011 sequence", expected, actual)
        }
    }

    @Test
    fun it_cls_012_same_image_is_reproducible() {
        val bus = temp.image("bus.jpg")
        val confidences = ArrayList<Float>()
        TestSupport.newClassifier().use { classifier ->
            repeat(10) {
                val r = classifyFile(classifier, bus)
                assertEquals("IT-CLS-012 label (run ${it + 1})", "bus", r.label)
                confidences += requireNotNull(r.confidence)
            }
        }
        val fresh = classifyOnce(bus)
        assertEquals("IT-CLS-012 label (fresh classifier)", "bus", fresh.label)
        confidences += requireNotNull(fresh.confidence)

        val spread = confidences.max() - confidences.min()
        assertTrue("IT-CLS-012 confidence spread $spread > 0.001: $confidences", spread <= 0.001f)
    }

    // ---- IT-CLS-013..014 ----

    @Test
    fun it_cls_013_classification_time_is_measured_and_logged() {
        val images = listOf("bus.jpg", "person.jpg", "empty.jpg").map { temp.image(it) }
        val totals = ArrayList<Long>()
        val env =
            "emulator=$isEmulator model=${OsBuild.MODEL} api=${OsBuild.VERSION.SDK_INT} abi=${OsBuild.SUPPORTED_ABIS.joinToString()}"
        Log.i(TAG, "IT-CLS-013 environment: $env")

        TestSupport.newClassifier().use { classifier ->
            classifyFile(classifier, images[0]) // warm-up
            for (file in images) {
                val loads = ArrayList<Long>()
                val classifies = ArrayList<Long>()
                repeat(10) {
                    val t0 = System.nanoTime()
                    val bitmap = TestSupport.loadImage(file)
                    val t1 = System.nanoTime()
                    classifier.classify(bitmap, THRESHOLD)
                    val t2 = System.nanoTime()
                    bitmap.recycle()
                    loads += (t1 - t0) / 1_000_000
                    classifies += (t2 - t1) / 1_000_000
                }
                val sums = loads.zip(classifies) { a, b -> a + b }
                totals += sums
                Log.i(
                    TAG,
                    "IT-CLS-013 ${file.name}: load median=${median(loads)}ms max=${loads.max()}ms, " +
                        "classify median=${median(classifies)}ms max=${classifies.max()}ms, " +
                        "total median=${median(sums)}ms max=${sums.max()}ms ($env)",
                )
            }
        }
        Log.i(TAG, "IT-CLS-013 overall total median=${median(totals)}ms max=${totals.max()}ms ($env)")
        assertTrue("IT-CLS-013 measurements recorded", totals.size == 30)
        // Only on a physical arm64 device is the 1 s target judged (not on the emulator).
        if (!isEmulator && OsBuild.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a") {
            assertTrue("IT-CLS-013 total median ${median(totals)}ms exceeds 1000ms", median(totals) <= 1000)
        }
    }

    @Test
    fun it_cls_014_hundred_consecutive_classifications_do_not_degrade() {
        val cases = listOf("bus.jpg" to "bus", "person.jpg" to "person", "empty.jpg" to "unknown")
        val files = cases.associate { (name, _) -> name to temp.image(name) }
        val durations = ArrayList<Long>()

        TestSupport.newClassifier().use { classifier ->
            System.gc()
            val heapStart = usedHeap()
            try {
                repeat(100) { i ->
                    val (name, expected) = cases[i % cases.size]
                    val t0 = System.nanoTime()
                    val bitmap = TestSupport.loadImage(files.getValue(name))
                    val r = classifier.classify(bitmap, THRESHOLD)
                    bitmap.recycle()
                    durations += System.nanoTime() - t0
                    assertEquals("IT-CLS-014 label (iteration ${i + 1}, $name)", expected, r.label)
                }
            } catch (e: OutOfMemoryError) {
                fail("IT-CLS-014 OutOfMemoryError: $e")
            }
            System.gc()
            val heapEnd = usedHeap()
            Log.i(TAG, "IT-CLS-014 heap start=${heapStart / 1024}KB end=${heapEnd / 1024}KB")
            assertTrue("IT-CLS-014 heap grew: start=$heapStart end=$heapEnd", heapEnd <= heapStart * 2)
        }

        val first = durations.take(10).average()
        val last = durations.takeLast(10).average()
        Log.i(TAG, "IT-CLS-014 avg first10=${first / 1e6}ms last10=${last / 1e6}ms")
        assertTrue("IT-CLS-014 last10 avg ${last / 1e6}ms > 2x first10 avg ${first / 1e6}ms", last <= first * 2)
    }

    // ---- IT-CLS-015..016 ----

    @Test
    fun it_cls_015_classifier_can_be_recreated_after_close() {
        val bus = temp.image("bus.jpg")
        repeat(5) { i ->
            val classifier = TestSupport.newClassifier()
            val r =
                try {
                    classifyFile(classifier, bus)
                } finally {
                    classifier.close()
                }
            assertEquals("IT-CLS-015 label (round ${i + 1})", "bus", r.label)
        }
    }

    @Test
    fun it_cls_016_real_model_output_has_no_out_of_range_class_ids() {
        // The parser reports dropped rows through its callback (the WARN log is wired to this callback).
        val outOfRange = ArrayList<Int>()
        val parser = YoloOutputParser { outOfRange += it }
        val expected = listOf("bus.jpg" to "bus", "person.jpg" to "person", "empty.jpg" to "unknown")

        TestSupport.newClassifier(parser).use { classifier ->
            for ((name, label) in expected) {
                assertEquals("IT-CLS-016 label ($name)", label, classifyFile(classifier, temp.image(name)).label)
            }
        }
        assertTrue("IT-CLS-016 out-of-range class ids: $outOfRange", outOfRange.isEmpty())
    }

    private fun usedHeap(): Long = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }

    private val isEmulator: Boolean
        get() =
            OsBuild.HARDWARE in listOf("goldfish", "ranchu") ||
                OsBuild.FINGERPRINT.startsWith("generic") ||
                OsBuild.MODEL.contains("Emulator", ignoreCase = true) ||
                OsBuild.MODEL.contains("sdk_gphone", ignoreCase = true)

    companion object {
        private const val THRESHOLD = 0.50f
        private const val TAG = "IT-CLS"
    }
}
