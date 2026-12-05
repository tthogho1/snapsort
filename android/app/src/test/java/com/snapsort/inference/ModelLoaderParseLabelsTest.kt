package com.snapsort.inference

import com.snapsort.common.AppException
import com.snapsort.common.ErrorCode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** ModelLoader.parseLabels (pure Kotlin, no Android dependency). Cases UT-LOAD-001..011. */
class ModelLoaderParseLabelsTest {
    private fun assertInvalid(
        id: String,
        text: String,
        messageContains: String,
    ) {
        val e =
            try {
                ModelLoader.parseLabels(text)
                throw AssertionError("$id: expected MODEL_INVALID for input: ${text.replace("\n", "\\n")}")
            } catch (e: AppException) {
                e
            }
        assertEquals(ErrorCode.MODEL_INVALID, e.errorCode, "$id: ${text.replace("\n", "\\n")}")
        assertTrue(
            e.message!!.contains(messageContains),
            "$id: message '${e.message}' should contain '$messageContains' for ${text.replace("\n", "\\n")}",
        )
    }

    @Test
    fun `UT-LOAD-001 複数行のラベルを順序どおりに読み込む`() {
        assertEquals(listOf("cat", "dog", "bird"), ModelLoader.parseLabels("cat\ndog\nbird"), "UT-LOAD-001")
    }

    @Test
    fun `UT-LOAD-002 末尾の改行は無視する`() {
        for (text in listOf("cat\ndog\n", "cat\ndog\n\n\n", "cat\ndog\n   \n\t\n")) {
            assertEquals(listOf("cat", "dog"), ModelLoader.parseLabels(text), "UT-LOAD-002 ${text.replace("\n", "\\n")}")
        }
    }

    @Test
    fun `UT-LOAD-003 CRLF 改行・前後の空白を取り除く`() {
        assertEquals(listOf("cat", "dog"), ModelLoader.parseLabels("cat\r\ndog\r\n"), "UT-LOAD-003 crlf")
        assertEquals(listOf("cat", "dog"), ModelLoader.parseLabels("  cat \n\tdog\t\n"), "UT-LOAD-003 spaces")
        assertEquals(
            listOf("traffic light", "hot dog"),
            ModelLoader.parseLabels("traffic light\nhot dog\n"),
            "UT-LOAD-003 inner spaces",
        )
    }

    @Test
    fun `UT-LOAD-004 空文字列は MODEL_INVALID`() {
        assertInvalid("UT-LOAD-004", "", "empty")
    }

    @Test
    fun `UT-LOAD-005 改行・空白だけのファイルは MODEL_INVALID`() {
        for (text in listOf("\n", "\n\n\n", "   ", " \n\t\n", "\r\n")) {
            assertInvalid("UT-LOAD-005", text, "empty")
        }
    }

    @Test
    fun `UT-LOAD-006 途中に空行がある場合は MODEL_INVALID`() {
        for (text in listOf("\ncat\ndog", "cat\n\ndog", "cat\n  \ndog", "cat\n\n\ndog\n")) {
            assertInvalid("UT-LOAD-006", text, "blank line")
        }
    }

    @Test
    fun `UT-LOAD-007 unknown を含む場合は MODEL_INVALID（大文字小文字・空白を問わない）`() {
        val inputs =
            listOf(
                "unknown",
                "cat\nunknown\ndog",
                "cat\ndog\nunknown",
                "unknown\ncat",
                "Unknown",
                "UNKNOWN",
                "  unknown  ",
                "cat\nUnKnOwN\n",
            )
        for (text in inputs) {
            assertInvalid("UT-LOAD-007", text, "reserved")
        }
    }

    @Test
    fun `UT-LOAD-008 unknown を部分的に含むだけのラベルは許可する`() {
        val result = ModelLoader.parseLabels("unknown_object\nunknowns\nnot unknown\nunknow")
        assertEquals(listOf("unknown_object", "unknowns", "not unknown", "unknow"), result, "UT-LOAD-008")
    }

    @Test
    fun `UT-LOAD-009 日本語など非 ASCII のラベルを保持する`() {
        assertEquals(listOf("ねこ", "犬", "🐦"), ModelLoader.parseLabels("ねこ\n犬\n🐦\n"), "UT-LOAD-009")
    }

    @Test
    fun `UT-LOAD-010 1 ラベルだけのファイルも受理する`() {
        assertEquals(listOf("person"), ModelLoader.parseLabels("person"), "UT-LOAD-010 no newline")
        assertEquals(listOf("person"), ModelLoader.parseLabels("person\n"), "UT-LOAD-010 newline")
    }

    @Test
    fun `UT-LOAD-011 同梱の labels_txt は COCO 80 クラスで unknown を含まない`() {
        val file = File("src/main/assets/models/labels.txt")
        assertTrue(file.isFile, "UT-LOAD-011 labels.txt not found at ${file.absolutePath}")
        val labels = ModelLoader.parseLabels(file.readText(Charsets.UTF_8))
        assertEquals(80, labels.size, "UT-LOAD-011 count")
        assertEquals("person", labels.first(), "UT-LOAD-011 first")
        assertEquals("toothbrush", labels.last(), "UT-LOAD-011 last")
        assertTrue(labels.none { it.equals("unknown", ignoreCase = true) }, "UT-LOAD-011 no unknown")
        assertTrue(labels.none { it.isEmpty() }, "UT-LOAD-011 no empty")
        assertEquals(labels.size, labels.toSet().size, "UT-LOAD-011 no duplicates")
    }
}
