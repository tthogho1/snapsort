package com.snapsort.batch

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.Operation
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.snapsort.common.AppLogger
import com.snapsort.common.ErrorCode
import com.snapsort.data.AppDatabase
import com.snapsort.data.BatchRunDao
import com.snapsort.data.BatchRunEntity
import com.snapsort.data.RunState
import com.snapsort.testutil.PipelineFakes
import io.mockk.coEvery
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * docs/tests/unit/batch-scheduler.md. The Room database is real (in memory). WorkManager is a
 * MockK-backed in-memory model so that every WorkInfo state can be set up and nothing runs a worker.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class BatchSchedulerTest {
    private val dbs = mutableListOf<AppDatabase>()

    @After
    fun tearDown() {
        dbs.forEach { it.close() }
        unmockkAll()
    }

    private class Work {
        val infos = CopyOnWriteArrayList<WorkInfo>()
        val enqueued = CopyOnWriteArrayList<OneTimeWorkRequest>()
        val cancelled = CopyOnWriteArrayList<UUID>()
        val wm = mockk<WorkManager>()

        fun info(
            id: UUID,
            state: WorkInfo.State,
        ): WorkInfo =
            mockk {
                every { this@mockk.id } returns id
                every { this@mockk.state } returns state
            }

        fun put(
            id: UUID,
            state: WorkInfo.State,
        ) {
            infos.removeAll { it.id == id }
            infos += info(id, state)
        }

        init {
            every { wm.getWorkInfosForUniqueWorkFlow("snapsort-batch") } answers { flowOf(infos.toList()) }
            every { wm.enqueueUniqueWork(any<String>(), any<ExistingWorkPolicy>(), any<OneTimeWorkRequest>()) } answers {
                val request = thirdArg<OneTimeWorkRequest>()
                enqueued += request
                put(request.id, WorkInfo.State.ENQUEUED)
                mockk<Operation>(relaxed = true)
            }
            every { wm.cancelWorkById(any()) } answers {
                val id = firstArg<UUID>()
                cancelled += id
                put(id, WorkInfo.State.CANCELLED)
                mockk<Operation>(relaxed = true)
            }
            every { wm.getWorkInfoByIdFlow(any()) } answers {
                val id = firstArg<UUID>()
                flowOf(infos.firstOrNull { it.id == id })
            }
        }
    }

    private inner class Env(
        val dao: BatchRunDao? = null,
    ) {
        val db: AppDatabase =
            Room
                .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
                .also { dbs += it }
        val work = Work()
        val logs = CopyOnWriteArrayList<Triple<AppLogger.Level, String, Throwable?>>()
        val runs: BatchRunDao get() = dao ?: db.batchRunDao()
        val clock = PipelineFakes.FixedClock(5_000L)
        val scheduler =
            BatchScheduler(
                work.wm,
                runs,
                clock,
                AppLogger(clock = clock, sink = {
                    level,
                    _,
                    message,
                    error,
                    ->
                    logs += Triple(level, message, error)
                }, debugEnabled = false),
            )

        fun count(): Int =
            db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM batch_run").use {
                it.moveToFirst()
                it.getInt(0)
            }

        fun row(id: String): BatchRunEntity? = runBlocking { db.batchRunDao().findById(id) }

        fun insert(
            id: UUID,
            state: RunState,
            finishedAt: Long? = null,
        ) = runBlocking { db.batchRunDao().insert(BatchRunEntity(id.toString(), state, startedAt = 1, finishedAt = finishedAt)) }
    }

    @Test
    fun `UT-SCHED-001 最初の enqueue は QUEUED の記録を作って作業を登録する`() {
        val e = Env()
        val id = runBlocking { e.scheduler.enqueue() }
        assertEquals("UT-SCHED-001 UUID", id, UUID.fromString(id).toString())
        val row = e.row(id)!!
        assertEquals("UT-SCHED-001", RunState.QUEUED, row.state)
        assertEquals("UT-SCHED-001 startedAt", 5_000L, row.startedAt)
        assertEquals("UT-SCHED-001 counts", listOf(0, 0, 0, 0), listOf(row.total, row.uploaded, row.failed, row.unknownCount))
        assertNull("UT-SCHED-001 finishedAt", row.finishedAt)
        assertEquals("UT-SCHED-001 one row", 1, e.count())
        assertEquals("UT-SCHED-001 one work", listOf(id), e.work.infos.map { it.id.toString() })
        assertEquals(
            "UT-SCHED-001 work state",
            WorkInfo.State.ENQUEUED,
            e.work.infos
                .single()
                .state,
        )
        assertEquals("UT-SCHED-001 INFO log", 1, e.logs.count { it.first == AppLogger.Level.INFO && it.second.contains("batch queued") })
    }

    @Test
    fun `UT-SCHED-002 実行記録は作業の登録より先に作る`() {
        val dao = mockk<BatchRunDao>(relaxed = true)
        val inserted = CopyOnWriteArrayList<BatchRunEntity>()
        coEvery { dao.insert(any()) } coAnswers {
            inserted += firstArg<BatchRunEntity>()
        }
        val e = Env(dao = dao)
        runBlocking { e.scheduler.enqueue() }
        coVerifyOrder {
            dao.insert(match { it.state == RunState.QUEUED })
            e.work.wm.enqueueUniqueWork("snapsort-batch", ExistingWorkPolicy.KEEP, any<OneTimeWorkRequest>())
        }
        assertEquals(
            "UT-SCHED-002 same id",
            inserted.single().runId,
            e.work.enqueued
                .single()
                .id
                .toString(),
        )
    }

    @Test
    fun `UT-SCHED-003 有効な実行があれば新しい行を作らず既存の ID を返す`() {
        val e = Env()
        val ids = runBlocking { List(3) { e.scheduler.enqueue() } }
        assertEquals("UT-SCHED-003 same id", 1, ids.toSet().size)
        assertEquals("UT-SCHED-003 rows", 1, e.count())
        assertEquals("UT-SCHED-003 works", 1, e.work.enqueued.size)
    }

    @Test
    fun `UT-SCHED-004 同時に呼んでも実行は 1 つだけ`() {
        val e = Env()
        val ids = runBlocking { (1..10).map { async(Dispatchers.Default) { e.scheduler.enqueue() } }.awaitAll() }
        assertEquals("UT-SCHED-004 same id", 1, ids.toSet().size)
        assertEquals("UT-SCHED-004 rows", 1, e.count())
        assertEquals("UT-SCHED-004 works", 1, e.work.enqueued.size)
    }

    @Test
    fun `UT-SCHED-005 実行中 待機中の作業も有効な実行として扱う`() {
        for (state in listOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED)) {
            val e = Env()
            val existing = UUID.randomUUID()
            e.work.put(existing, state)
            val id = runBlocking { e.scheduler.enqueue() }
            assertEquals("UT-SCHED-005 $state id", existing.toString(), id)
            verify(exactly = 0) { e.work.wm.enqueueUniqueWork(any<String>(), any<ExistingWorkPolicy>(), any<OneTimeWorkRequest>()) }
            assertEquals("UT-SCHED-005 $state no insert", 0, e.count())
            assertTrue("UT-SCHED-005 $state active", runBlocking { e.scheduler.isActive() })
        }
    }

    @Test
    fun `UT-SCHED-006 前の実行が終わっていれば新しい実行を作る`() {
        for (state in listOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.FAILED, WorkInfo.State.CANCELLED)) {
            val e = Env()
            val old = UUID.randomUUID()
            e.work.put(old, state)
            e.insert(old, RunState.SUCCEEDED, finishedAt = 10)
            assertFalse("UT-SCHED-006 $state before", runBlocking { e.scheduler.isActive() })
            val id = runBlocking { e.scheduler.enqueue() }
            assertNotEquals("UT-SCHED-006 $state new id", old.toString(), id)
            assertEquals("UT-SCHED-006 $state new row", RunState.QUEUED, e.row(id)!!.state)
            assertEquals("UT-SCHED-006 $state rows", 2, e.count())
        }
    }

    @Test
    fun `UT-SCHED-007 有効な実行がなければ isActive は false`() {
        assertFalse("UT-SCHED-007", runBlocking { Env().scheduler.isActive() })
    }

    @Test
    fun `UT-SCHED-008 QUEUED のままの実行を cancel すると CANCELLED で確定する`() {
        val e = Env()
        val id = runBlocking { e.scheduler.enqueue() }
        runBlocking { e.scheduler.cancel() }
        assertEquals("UT-SCHED-008 cancelWorkById", listOf(UUID.fromString(id)), e.work.cancelled.toList())
        assertEquals(
            "UT-SCHED-008 work state",
            WorkInfo.State.CANCELLED,
            e.work.infos
                .single()
                .state,
        )
        val row = e.row(id)!!
        assertEquals("UT-SCHED-008", RunState.CANCELLED, row.state)
        assertEquals("UT-SCHED-008 finishedAt", 5_000L, row.finishedAt)
        assertNull("UT-SCHED-008 errorCode", row.errorCode)
    }

    @Test
    fun `UT-SCHED-009 RUNNING の実行を cancel しても記録は触らない`() {
        val e = Env()
        val id = UUID.randomUUID()
        e.work.put(id, WorkInfo.State.RUNNING)
        e.insert(id, RunState.RUNNING)
        runBlocking { e.scheduler.cancel() }
        assertEquals("UT-SCHED-009 cancelWorkById once", 1, e.work.cancelled.size)
        val row = e.row(id.toString())!!
        assertEquals("UT-SCHED-009", RunState.RUNNING, row.state)
        assertNull("UT-SCHED-009 finishedAt", row.finishedAt)
    }

    @Test
    fun `UT-SCHED-010 BLOCKED の実行を cancel した場合も QUEUED なら確定する`() {
        val e = Env()
        val id = UUID.randomUUID()
        e.work.put(id, WorkInfo.State.BLOCKED)
        e.insert(id, RunState.QUEUED)
        runBlocking { e.scheduler.cancel() }
        assertEquals("UT-SCHED-010", RunState.CANCELLED, e.row(id.toString())!!.state)
    }

    @Test
    fun `UT-SCHED-011 ENQUEUED でも 行が QUEUED でなければ上書きしない`() {
        val withRow = Env()
        val id = UUID.randomUUID()
        withRow.work.put(id, WorkInfo.State.ENQUEUED)
        withRow.insert(id, RunState.RUNNING)
        runBlocking { withRow.scheduler.cancel() }
        assertEquals("UT-SCHED-011 cancelWorkById", 1, withRow.work.cancelled.size)
        val row = withRow.row(id.toString())!!
        assertEquals("UT-SCHED-011", RunState.RUNNING, row.state)
        assertNull("UT-SCHED-011 finishedAt", row.finishedAt)

        val noRow = Env()
        val id2 = UUID.randomUUID()
        noRow.work.put(id2, WorkInfo.State.ENQUEUED)
        runBlocking { noRow.scheduler.cancel() }
        assertEquals("UT-SCHED-011 no row cancelWorkById", 1, noRow.work.cancelled.size)
        assertNull("UT-SCHED-011 no row", noRow.row(id2.toString()))
    }

    @Test
    fun `UT-SCHED-012 有効な実行がなければ cancel は何もしない`() {
        val none = Env()
        runBlocking {
            none.scheduler.cancel()
            none.scheduler.cancel()
        }
        assertTrue("UT-SCHED-012 none", none.work.cancelled.isEmpty())

        val finished = Env()
        val id = UUID.randomUUID()
        finished.work.put(id, WorkInfo.State.SUCCEEDED)
        finished.insert(id, RunState.SUCCEEDED, finishedAt = 77)
        runBlocking {
            finished.scheduler.cancel()
            finished.scheduler.cancel()
        }
        assertTrue("UT-SCHED-012 finished", finished.work.cancelled.isEmpty())
        val row = finished.row(id.toString())!!
        assertEquals("UT-SCHED-012", RunState.SUCCEEDED, row.state)
        assertEquals("UT-SCHED-012 finishedAt", 77L, row.finishedAt)
    }

    @Test
    fun `UT-SCHED-013 reconcile 作業が存在しない QUEUED と RUNNING の行は FAILED で閉じる`() {
        val e = Env()
        val queued = UUID.randomUUID()
        val running = UUID.randomUUID()
        e.insert(queued, RunState.QUEUED)
        e.insert(running, RunState.RUNNING)
        runBlocking { e.scheduler.reconcile() }
        for (id in listOf(queued, running)) {
            val row = e.row(id.toString())!!
            assertEquals("UT-SCHED-013 state", RunState.FAILED, row.state)
            assertEquals("UT-SCHED-013 errorCode", "E_UNEXPECTED", row.errorCode)
            assertEquals("UT-SCHED-013 finishedAt", 5_000L, row.finishedAt)
        }
        val warns = e.logs.filter { it.first == AppLogger.Level.WARN }
        assertEquals("UT-SCHED-013 WARN count", 2, warns.size)
        assertTrue("UT-SCHED-013 work missing", warns.all { it.second.contains("work missing") })
        assertTrue("UT-SCHED-013 code", warns.all { it.second.contains("code=${ErrorCode.E_UNEXPECTED.code}") })
    }

    @Test
    fun `UT-SCHED-014 reconcile 作業が終了している行は閉じる`() {
        val cases =
            listOf(
                Triple(WorkInfo.State.SUCCEEDED, RunState.FAILED, "E_UNEXPECTED"),
                Triple(WorkInfo.State.FAILED, RunState.FAILED, "E_UNEXPECTED"),
                Triple(WorkInfo.State.CANCELLED, RunState.CANCELLED, null),
            )
        for ((workState, runState, code) in cases) {
            val e = Env()
            val id = UUID.randomUUID()
            e.insert(id, RunState.RUNNING)
            e.work.put(id, workState)
            runBlocking { e.scheduler.reconcile() }
            val row = e.row(id.toString())!!
            assertEquals("UT-SCHED-014 $workState", runState, row.state)
            assertEquals("UT-SCHED-014 $workState code", code, row.errorCode)
            assertEquals("UT-SCHED-014 $workState finishedAt", 5_000L, row.finishedAt)
        }
    }

    @Test
    fun `UT-SCHED-015 reconcile 作業が生きている行には触れない`() {
        for (workState in listOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED)) {
            for (runState in listOf(RunState.RUNNING, RunState.QUEUED)) {
                val e = Env()
                val id = UUID.randomUUID()
                e.insert(id, runState)
                e.work.put(id, workState)
                runBlocking { e.scheduler.reconcile() }
                val row = e.row(id.toString())!!
                assertEquals("UT-SCHED-015 $workState/$runState", runState, row.state)
                assertNull("UT-SCHED-015 $workState/$runState finishedAt", row.finishedAt)
            }
        }
    }

    @Test
    fun `UT-SCHED-016 reconcile 複数の行をそれぞれ判定し 終了済みの行は対象にしない`() {
        val e = Env()
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        val c = UUID.randomUUID()
        val d = UUID.randomUUID()
        e.insert(a, RunState.RUNNING)
        e.insert(b, RunState.RUNNING)
        e.insert(c, RunState.QUEUED)
        e.insert(d, RunState.SUCCEEDED, finishedAt = 9)
        e.work.put(b, WorkInfo.State.ENQUEUED)
        e.work.put(c, WorkInfo.State.CANCELLED)
        runBlocking { e.scheduler.reconcile() }
        assertEquals("UT-SCHED-016 A", RunState.FAILED, e.row(a.toString())!!.state)
        assertEquals("UT-SCHED-016 B", RunState.RUNNING, e.row(b.toString())!!.state)
        assertEquals("UT-SCHED-016 C", RunState.CANCELLED, e.row(c.toString())!!.state)
        val dRow = e.row(d.toString())!!
        assertEquals("UT-SCHED-016 D", RunState.SUCCEEDED, dRow.state)
        assertEquals("UT-SCHED-016 D finishedAt", 9L, dRow.finishedAt)
    }

    @Test
    fun `UT-SCHED-017 reconcile 対象がなければ何もしない`() {
        val empty = Env()
        runBlocking {
            empty.scheduler.reconcile()
            empty.scheduler.reconcile()
        }
        verify(exactly = 0) { empty.work.wm.getWorkInfoByIdFlow(any()) }

        val finished = Env()
        val id = UUID.randomUUID()
        finished.insert(id, RunState.SUCCEEDED, finishedAt = 9)
        runBlocking {
            finished.scheduler.reconcile()
            finished.scheduler.reconcile()
        }
        verify(exactly = 0) { finished.work.wm.getWorkInfoByIdFlow(any()) }
        assertEquals("UT-SCHED-017", RunState.SUCCEEDED, finished.row(id.toString())!!.state)
        assertEquals("UT-SCHED-017 finishedAt", 9L, finished.row(id.toString())!!.finishedAt)
    }

    @Test
    fun `UT-SCHED-018 一意の作業名は snapsort-batch`() {
        assertEquals("UT-SCHED-018", "snapsort-batch", BatchScheduler.UNIQUE_WORK_NAME)
    }

    @Test
    fun `UT-SCHED-019 enqueue と cancel のあとに enqueue で別の実行になる`() {
        val e = Env()
        val first = runBlocking { e.scheduler.enqueue() }
        runBlocking { e.scheduler.cancel() }
        assertEquals("UT-SCHED-019 first cancelled", RunState.CANCELLED, e.row(first)!!.state)
        assertFalse("UT-SCHED-019 inactive", runBlocking { e.scheduler.isActive() })
        val second = runBlocking { e.scheduler.enqueue() }
        assertNotEquals("UT-SCHED-019 new id", first, second)
        assertNotNull("UT-SCHED-019 new row", e.row(second))
        assertEquals("UT-SCHED-019 new row state", RunState.QUEUED, e.row(second)!!.state)
    }
}
