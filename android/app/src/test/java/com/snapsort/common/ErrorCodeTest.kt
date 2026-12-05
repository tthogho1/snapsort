package com.snapsort.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ErrorCodeTest {
    private val expectedNames =
        setOf(
            "SETTINGS_INCOMPLETE",
            "FOLDER_PERMISSION_LOST",
            "MODEL_INVALID",
            "DECODE_ERROR",
            "INFERENCE_ERROR",
            "FILE_NOT_FOUND",
            "NETWORK_UNAVAILABLE",
            "CREDENTIALS_ERROR",
            "UPLOAD_NETWORK_ERROR",
            "UPLOAD_SERVER_ERROR",
            "UPLOAD_FORBIDDEN",
            "UPLOAD_BUCKET_ERROR",
            "UPLOAD_UNKNOWN_ERROR",
            "E_BATCH_RUNNING",
            "E_PICK_FAILED",
            "E_NO_ACTIVITY",
            "E_FOLDER_NOT_SET",
            "E_CAMERA_UNAVAILABLE",
            "E_CAPTURE_FAILED",
            "E_UNEXPECTED",
        )

    @Test
    fun `UT-ERR-001 エラーコードの一覧が設計書 5-2-2 と過不足なく一致する`() {
        val actual = ErrorCode.entries.map { it.name }.toSet()
        val excess = actual - expectedNames
        val missing = expectedNames - actual
        assertEquals(expectedNames, actual, "UT-ERR-001 excess=$excess missing=$missing")
        assertEquals(20, ErrorCode.entries.size, "UT-ERR-001")
    }

    @Test
    fun `UT-ERR-002 すべてのコードで code が enum 名と同一である`() {
        val pattern = Regex("^[A-Z0-9_]+$")
        for (entry in ErrorCode.entries) {
            assertEquals(entry.name, entry.code, "UT-ERR-002 ${entry.name}")
            assertTrue(entry.code.isNotEmpty(), "UT-ERR-002 ${entry.name} empty")
            assertTrue(pattern.matches(entry.code), "UT-ERR-002 ${entry.name} pattern")
        }
    }

    @Test
    fun `UT-ERR-003 コード名は重複せず valueOf で往復できる`() {
        val names = ErrorCode.entries.map { it.name }
        assertEquals(names.size, names.toSet().size, "UT-ERR-003 duplicated names")
        for (entry in ErrorCode.entries) {
            assertSame(entry, ErrorCode.valueOf(entry.code), "UT-ERR-003 ${entry.name}")
        }
        for (bad in listOf("NOT_A_CODE", "", "model_invalid")) {
            assertThrows<IllegalArgumentException>("UT-ERR-003 valueOf('$bad')") { ErrorCode.valueOf(bad) }
        }
        assertNotEquals(ErrorCode.MODEL_INVALID.name, "model_invalid", "UT-ERR-003 case sensitive")
    }
}
