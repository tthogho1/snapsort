package com.snapsort.common

import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

class AppExceptionTest {
    @Test
    fun `UT-ERR-004 AppException が errorCode とメッセージを保持する`() {
        val e = AppException(ErrorCode.MODEL_INVALID, "bad model")
        assertEquals(ErrorCode.MODEL_INVALID, e.errorCode, "UT-ERR-004")
        assertEquals("bad model", e.message, "UT-ERR-004")
        assertNull(e.cause, "UT-ERR-004")
    }

    @Test
    fun `UT-ERR-005 AppException が cause を保持する`() {
        val cause = IOException("io")
        val e = AppException(ErrorCode.DECODE_ERROR, "decode failed", cause)
        assertSame(cause, e.cause, "UT-ERR-005")
        assertEquals(ErrorCode.DECODE_ERROR, e.errorCode, "UT-ERR-005")
        assertEquals("decode failed", e.message, "UT-ERR-005")
    }

    @Test
    fun `UT-ERR-006 AppException は CancellationException ではなく通常の Exception として捕捉できる`() {
        var caughtAsException = false
        var caughtAsCancellation = false
        try {
            try {
                throw AppException(ErrorCode.E_UNEXPECTED, "x")
            } catch (e: CancellationException) {
                caughtAsCancellation = true
            }
        } catch (e: Exception) {
            caughtAsException = true
            assertFalse(e is CancellationException, "UT-ERR-006 is CancellationException")
        }
        assertTrue(caughtAsException, "UT-ERR-006 Exception として捕捉")
        assertFalse(caughtAsCancellation, "UT-ERR-006 CancellationException として捕捉されない")
    }
}
