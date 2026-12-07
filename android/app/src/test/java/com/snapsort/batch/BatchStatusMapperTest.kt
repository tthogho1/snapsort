package com.snapsort.batch

import androidx.work.Data
import androidx.work.workDataOf
import com.snapsort.data.BatchRunEntity
import com.snapsort.data.RunState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** docs/tests/unit/batch-status-mapper.md */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class BatchStatusMapperTest {
    private fun entity() =
        BatchRunEntity(
            runId = "run-1",
            state = RunState.RUNNING,
            total = 10,
            uploaded = 5,
            failed = 2,
            unknownCount = 1,
            errorCode = null,
            startedAt = 1_700_000_000_000L,
            finishedAt = null,
        )

    private fun status(state: RunState = RunState.RUNNING) = BatchStatus("run-1", state, 10, 5, 2, 1, 1_700_000_000_000L, null, null)

    @Test
    fun `UT-BSM-001 fromEntity は実行記録の全項目を写す`() {
        val e =
            BatchRunEntity(
                runId = "run-7",
                state = RunState.FAILED,
                total = 11,
                uploaded = 6,
                failed = 3,
                unknownCount = 2,
                errorCode = "MODEL_INVALID",
                startedAt = 1_700_000_000_000L,
                finishedAt = 1_700_000_100_000L,
            )
        val s = BatchStatusMapper.fromEntity(e)
        assertEquals("UT-BSM-001 runId", "run-7", s.runId)
        assertEquals("UT-BSM-001 state", RunState.FAILED, s.state)
        assertEquals("UT-BSM-001 total", 11, s.total)
        assertEquals("UT-BSM-001 uploaded", 6, s.uploaded)
        assertEquals("UT-BSM-001 failed", 3, s.failed)
        assertEquals("UT-BSM-001 unknown", 2, s.unknown)
        assertEquals("UT-BSM-001 startedAt", 1_700_000_000_000L, s.startedAt)
        assertEquals("UT-BSM-001 finishedAt", 1_700_000_100_000L, s.finishedAt)
        assertEquals("UT-BSM-001 errorCode", "MODEL_INVALID", s.errorCode)
    }

    @Test
    fun `UT-BSM-002 fromEntity は未終了の行で finishedAt と errorCode を null のまま写す`() {
        val s = BatchStatusMapper.fromEntity(entity())
        assertNull("UT-BSM-002 finishedAt", s.finishedAt)
        assertNull("UT-BSM-002 errorCode", s.errorCode)
    }

    @Test
    fun `UT-BSM-003 processed は uploaded + failed で unknown は含めない`() {
        val cases =
            listOf(
                Triple(0, 0, 0) to 0,
                Triple(5, 2, 1) to 7,
                Triple(3, 0, 3) to 3,
                Triple(0, 4, 0) to 4,
                Triple(1_000_000, 2_000_000, 500_000) to 3_000_000,
            )
        for ((counts, expected) in cases) {
            val s = BatchStatus("r", RunState.RUNNING, 0, counts.first, counts.second, counts.third, 0, null, null)
            assertEquals("UT-BSM-003 $counts", expected, s.processed)
        }
    }

    @Test
    fun `UT-BSM-004 toProgress は状態と件数と開始時刻を Data に入れる`() {
        val data = BatchStatusMapper.toProgress(status())
        assertEquals("UT-BSM-004 keys", setOf("state", "total", "uploaded", "failed", "unknown", "startedAt"), data.keyValueMap.keys)
        assertEquals("UT-BSM-004 state", "RUNNING", data.getString("state"))
        assertEquals("UT-BSM-004 total", 10, data.getInt("total", -1))
        assertEquals("UT-BSM-004 uploaded", 5, data.getInt("uploaded", -1))
        assertEquals("UT-BSM-004 failed", 2, data.getInt("failed", -1))
        assertEquals("UT-BSM-004 unknown", 1, data.getInt("unknown", -1))
        assertEquals("UT-BSM-004 startedAt", 1_700_000_000_000L, data.getLong("startedAt", -1L))
        for (absent in listOf("finishedAt", "errorCode", "runId")) {
            assertTrue("UT-BSM-004 no $absent", !data.keyValueMap.containsKey(absent))
        }
    }

    @Test
    fun `UT-BSM-005 toProgress と fromProgress で往復できる`() {
        for (state in RunState.values()) {
            val original = status(state)
            val back = BatchStatusMapper.fromProgress("run-9", BatchStatusMapper.toProgress(original))!!
            assertEquals("UT-BSM-005 $state runId", "run-9", back.runId)
            assertEquals("UT-BSM-005 $state", original.copy(runId = "run-9"), back)
            assertEquals("UT-BSM-005 $state processed", original.processed, back.processed)
            assertNull("UT-BSM-005 $state finishedAt", back.finishedAt)
            assertNull("UT-BSM-005 $state errorCode", back.errorCode)
        }
    }

    @Test
    fun `UT-BSM-006 進捗がまだなければ fromProgress は null`() {
        assertNull("UT-BSM-006 EMPTY", BatchStatusMapper.fromProgress("run-1", Data.EMPTY))
        assertNull("UT-BSM-006 no state", BatchStatusMapper.fromProgress("run-1", workDataOf("total" to 3)))
    }

    @Test
    fun `UT-BSM-007 件数や開始時刻が欠けていれば 0 で補う`() {
        val s = BatchStatusMapper.fromProgress("run-1", workDataOf("state" to "QUEUED"))!!
        assertEquals("UT-BSM-007 state", RunState.QUEUED, s.state)
        assertEquals("UT-BSM-007 counts", listOf(0, 0, 0, 0), listOf(s.total, s.uploaded, s.failed, s.unknown))
        assertEquals("UT-BSM-007 startedAt", 0L, s.startedAt)
    }

    @Test
    fun `UT-BSM-008 Long の開始時刻と大きな件数を損なわない`() {
        val original = status().copy(startedAt = 4_102_444_800_000L, total = Int.MAX_VALUE)
        val back = BatchStatusMapper.fromProgress("run-1", BatchStatusMapper.toProgress(original))!!
        assertEquals("UT-BSM-008 startedAt", 4_102_444_800_000L, back.startedAt)
        assertEquals("UT-BSM-008 total", Int.MAX_VALUE, back.total)
    }

    @Test
    fun `UT-BSM-009 不明な state 文字列は例外になる`() {
        assertThrows(IllegalArgumentException::class.java) {
            BatchStatusMapper.fromProgress("run-1", workDataOf("state" to "PAUSED"))
        }
    }

    @Test
    fun `UT-BSM-010 同じ入力に対して毎回同じ結果を返す`() {
        val e = entity()
        assertEquals("UT-BSM-010 fromEntity", BatchStatusMapper.fromEntity(e), BatchStatusMapper.fromEntity(e))
        val s = status()
        assertEquals("UT-BSM-010 toProgress", BatchStatusMapper.toProgress(s), BatchStatusMapper.toProgress(s))
    }
}
