package com.snapsort.inference

import com.snapsort.common.AppException
import com.snapsort.common.ErrorCode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ModelConfigTest {
    /** JSON string literal (with escaping). */
    private fun q(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) {
            when (c) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\t' -> sb.append("\\t")
                '\n' -> sb.append("\\n")
                else -> sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

    private val standardValues: LinkedHashMap<String, String>
        get() =
            linkedMapOf(
                "name" to q("yolo26n-coco"),
                "version" to q("1"),
                "modelFile" to q("yolo26n.tflite"),
                "labelsFile" to q("labels.txt"),
                "inputSize" to "640",
                "inputLayout" to q("NCHW"),
                "outputFormat" to q("end2end_xyxy_conf_cls"),
                "maxDetections" to "300",
            )

    private val standardJson =
        """{"name":"yolo26n-coco","version":"1","modelFile":"yolo26n.tflite","labelsFile":"labels.txt","inputSize":640,"inputLayout":"NCHW","outputFormat":"end2end_xyxy_conf_cls","maxDetections":300}"""

    /** Builds a JSON object from the standard values; [overrides] are raw JSON values, [remove] drops keys. */
    private fun json(
        overrides: Map<String, String> = emptyMap(),
        remove: Set<String> = emptySet(),
        extra: Map<String, String> = emptyMap(),
    ): String {
        val m = standardValues
        m.putAll(overrides)
        remove.forEach { m.remove(it) }
        m.putAll(extra)
        return m.entries.joinToString(",", "{", "}") { "\"${it.key}\":${it.value}" }
    }

    private fun assertInvalid(
        id: String,
        text: String,
        messageContains: String? = null,
    ): AppException {
        val e =
            try {
                ModelConfig.parse(text)
                null
            } catch (e: AppException) {
                e
            } catch (t: Throwable) {
                throw AssertionError("$id: expected AppException but got $t for input: $text", t)
            }
        assertNotNull(e, "$id: expected MODEL_INVALID for input: $text")
        e!!
        assertEquals(ErrorCode.MODEL_INVALID, e.errorCode, "$id: $text")
        assertTrue(!e.message.isNullOrEmpty(), "$id: message empty for $text")
        if (messageContains != null) {
            assertTrue(e.message!!.contains(messageContains), "$id: message '${e.message}' should contain '$messageContains' for $text")
        }
        return e
    }

    @Test
    fun `UT-CFG-001 標準 JSON を解析して全項目を取得できる`() {
        val c = ModelConfig.parse(standardJson)
        assertEquals("yolo26n-coco", c.name, "UT-CFG-001")
        assertEquals("1", c.version, "UT-CFG-001")
        assertEquals("yolo26n.tflite", c.modelFile, "UT-CFG-001")
        assertEquals("labels.txt", c.labelsFile, "UT-CFG-001")
        assertEquals(640, c.inputSize, "UT-CFG-001")
        assertEquals(InputLayout.NCHW, c.inputLayout, "UT-CFG-001")
        assertEquals(OutputFormat.END2END_XYXY_CONF_CLS, c.outputFormat, "UT-CFG-001")
        assertEquals(300, c.maxDetections, "UT-CFG-001")
    }

    @Test
    fun `UT-CFG-002 displayName は name@version になる`() {
        assertEquals("yolo26n-coco@1", ModelConfig.parse(standardJson).displayName, "UT-CFG-002")
        val custom = ModelConfig.parse(json(mapOf("name" to q("custom"), "version" to q("2.1"))))
        assertEquals("custom@2.1", custom.displayName, "UT-CFG-002")
    }

    @Test
    fun `UT-CFG-003 inputLayout に NHWC を指定できる`() {
        val c = ModelConfig.parse(json(mapOf("inputLayout" to q("NHWC"))))
        assertEquals(InputLayout.NHWC, c.inputLayout, "UT-CFG-003")
    }

    @Test
    fun `UT-CFG-004 inputSize の下限境界（31 は不可、32 は可）`() {
        assertEquals(32, ModelConfig.parse(json(mapOf("inputSize" to "32"))).inputSize, "UT-CFG-004")
        for (v in listOf(31, 0, -1, Int.MIN_VALUE)) {
            assertInvalid("UT-CFG-004 inputSize=$v", json(mapOf("inputSize" to v.toString())), "inputSize")
        }
    }

    @Test
    fun `UT-CFG-005 inputSize の上限境界（4096 は可、4097 は不可）`() {
        assertEquals(4096, ModelConfig.parse(json(mapOf("inputSize" to "4096"))).inputSize, "UT-CFG-005")
        for (v in listOf(4097, Int.MAX_VALUE)) {
            assertInvalid("UT-CFG-005 inputSize=$v", json(mapOf("inputSize" to v.toString())), "inputSize")
        }
    }

    @Test
    fun `UT-CFG-006 maxDetections の下限境界（0 は不可、1 は可）`() {
        assertEquals(1, ModelConfig.parse(json(mapOf("maxDetections" to "1"))).maxDetections, "UT-CFG-006")
        for (v in listOf(0, -1)) {
            assertInvalid("UT-CFG-006 maxDetections=$v", json(mapOf("maxDetections" to v.toString())), "maxDetections")
        }
    }

    @Test
    fun `UT-CFG-007 maxDetections の上限境界（10000 は可、10001 は不可）`() {
        for (v in listOf(300, 10000)) {
            assertEquals(v, ModelConfig.parse(json(mapOf("maxDetections" to v.toString()))).maxDetections, "UT-CFG-007")
        }
        for (v in listOf(10001, Int.MAX_VALUE)) {
            assertInvalid("UT-CFG-007 maxDetections=$v", json(mapOf("maxDetections" to v.toString())), "maxDetections")
        }
    }

    @Test
    fun `UT-CFG-008 name が空・空白だけの場合は拒否する`() {
        for (v in listOf("", " ", "\t")) {
            assertInvalid("UT-CFG-008 name='${v.replace("\t", "\\t")}'", json(mapOf("name" to q(v))), "name")
        }
    }

    @Test
    fun `UT-CFG-009 version が空・空白だけの場合は拒否する`() {
        for (v in listOf("", " ")) {
            assertInvalid("UT-CFG-009 version='$v'", json(mapOf("version" to q(v))), "version")
        }
    }

    @Test
    fun `UT-CFG-010 modelFile にパス区切り・親ディレクトリ参照・空を含む場合は拒否する`() {
        val inputs =
            listOf(
                "..",
                "../model.tflite",
                "a/../b.tflite",
                "sub/model.tflite",
                "/model.tflite",
                "sub\\model.tflite",
                "..\\model.tflite",
                "",
                "   ",
                "model..tflite",
            )
        for (v in inputs) {
            assertInvalid("UT-CFG-010 modelFile='$v'", json(mapOf("modelFile" to q(v))), "modelFile")
        }
    }

    @Test
    fun `UT-CFG-011 labelsFile にパス区切り・親ディレクトリ参照・空を含む場合は拒否する`() {
        val inputs = listOf("..", "../labels.txt", "sub/labels.txt", "/etc/passwd", "sub\\labels.txt", "", " ")
        for (v in inputs) {
            assertInvalid("UT-CFG-011 labelsFile='$v'", json(mapOf("labelsFile" to q(v))), "labelsFile")
        }
    }

    @Test
    fun `UT-CFG-012 通常のファイル名は受理する`() {
        for (v in listOf("yolo26n.tflite", "model.v1.tflite", "model-int8_v2.tflite", ".hidden", "モデル.tflite")) {
            val c = ModelConfig.parse(json(mapOf("modelFile" to q(v))))
            assertEquals(v, c.modelFile, "UT-CFG-012 modelFile")
        }
        for (v in listOf("labels.txt", "ラベル.txt")) {
            val c = ModelConfig.parse(json(mapOf("labelsFile" to q(v))))
            assertEquals(v, c.labelsFile, "UT-CFG-012 labelsFile")
        }
    }

    @Test
    fun `UT-CFG-013 JSON の構文が壊れている場合は MODEL_INVALID にする`() {
        val inputs =
            listOf(
                "{",
                "{\"name\":",
                "not json",
                standardJson.removeSuffix("}"),
                standardJson + "garbage",
            )
        for (text in inputs) {
            val e = assertInvalid("UT-CFG-013", text)
            assertNotNull(e.cause, "UT-CFG-013 cause for $text")
            assertTrue(e.message!!.startsWith("model.json is invalid"), "UT-CFG-013 message '${e.message}'")
        }
    }

    @Test
    fun `UT-CFG-014 空文字列・空白のみ・JSON オブジェクトでない入力は拒否する`() {
        for (text in listOf("", "   ", "null", "[]", "123", "\"text\"", "{}")) {
            assertInvalid("UT-CFG-014 input='$text'", text)
        }
    }

    @Test
    fun `UT-CFG-015 必須キーが 1 つでも欠けている場合は拒否する`() {
        for (key in standardValues.keys) {
            assertInvalid("UT-CFG-015 missing=$key", json(remove = setOf(key)), key)
        }
    }

    @Test
    fun `UT-CFG-016 未知のキーが含まれる場合は拒否する`() {
        assertInvalid("UT-CFG-016 extra key", json(extra = mapOf("extra" to "1")))
        val renamed =
            json(remove = setOf("inputSize"), extra = mapOf("inputsize" to "640"))
        assertInvalid("UT-CFG-016 renamed key", renamed)
    }

    @Test
    fun `UT-CFG-017 値の型が違う場合は拒否する`() {
        val cases =
            listOf(
                mapOf("inputSize" to q("640")),
                mapOf("inputSize" to "640.5"),
                mapOf("inputSize" to "null"),
                mapOf("inputSize" to "true"),
                mapOf("maxDetections" to q("300")),
                mapOf("maxDetections" to "3.5"),
                mapOf("maxDetections" to "null"),
                mapOf("name" to "123"),
                mapOf("name" to "null"),
                mapOf("name" to "[\"a\"]"),
                mapOf("modelFile" to "null"),
            )
        for (override in cases) {
            assertInvalid("UT-CFG-017 $override", json(override))
        }
    }

    @Test
    fun `UT-CFG-018 inputLayout が未定義の値の場合は拒否する`() {
        for (v in listOf("nchw", "NCWH", "", "NCHW ", "CHW")) {
            assertInvalid("UT-CFG-018 inputLayout='$v'", json(mapOf("inputLayout" to q(v))))
        }
    }

    @Test
    fun `UT-CFG-019 outputFormat が未対応の値の場合は拒否する`() {
        for (v in listOf("raw_cxcywh_cls", "END2END_XYXY_CONF_CLS", "")) {
            assertInvalid("UT-CFG-019 outputFormat='$v'", json(mapOf("outputFormat" to q(v))))
        }
    }

    @Test
    fun `UT-CFG-020 同じ入力を繰り返し解析しても同じ結果になる`() {
        assertEquals(ModelConfig.parse(standardJson), ModelConfig.parse(standardJson), "UT-CFG-020 success")
        val bad = json(mapOf("inputSize" to "31"))
        val e1 = assertInvalid("UT-CFG-020 first", bad)
        val e2 = assertInvalid("UT-CFG-020 second", bad)
        assertEquals(e1.errorCode, e2.errorCode, "UT-CFG-020 errorCode")
        assertEquals(e1.message, e2.message, "UT-CFG-020 message")
    }
}
