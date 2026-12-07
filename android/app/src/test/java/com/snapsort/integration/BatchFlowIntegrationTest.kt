package com.snapsort.integration

import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.work.Constraints
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import com.snapsort.batch.BatchWorker
import com.snapsort.common.AppException
import com.snapsort.common.AppLogger
import com.snapsort.common.ErrorCode
import com.snapsort.data.PhotoMeta
import com.snapsort.data.PhotoStatus
import com.snapsort.data.RunState
import com.snapsort.inference.Classification
import com.snapsort.testutil.IntegrationEnv
import com.snapsort.testutil.IntegrationKit
import com.snapsort.testutil.IntegrationKit.ACCESS_KEY_PREFIX
import com.snapsort.testutil.IntegrationKit.FOLDER
import com.snapsort.testutil.IntegrationKit.FOLDER_B
import com.snapsort.testutil.IntegrationKit.POOL
import com.snapsort.testutil.IntegrationKit.PREFIX
import com.snapsort.testutil.IntegrationKit.REGION
import com.snapsort.testutil.IntegrationKit.SECRET
import com.snapsort.testutil.IntegrationKit.TOKEN
import com.snapsort.testutil.IntegrationKit.s3Error
import com.snapsort.testutil.ModuleSide
import com.snapsort.testutil.PromiseProbe
import com.snapsort.testutil.TestHost
import com.snapsort.testutil.Wait
import com.snapsort.testutil.asStore
import io.mockk.unmockkAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * docs/tests/integration/batch-flow.md (junit cases IT-BAT-017..044).
 * Real: BatchScheduler on WorkManager's test driver, BatchWorker, BatchRunner, PhotoProcessor,
 * S3Uploader, CognitoCredentialsProvider, Room (in memory), SettingsRepository (temporary DataStore),
 * SnapSortModule. Fakes: PhotoSource, FolderGateway, PhotoClassifier, CognitoApi, ObjectPutter,
 * NetworkChecker, Clock, sleep.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class BatchFlowIntegrationTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val closeables = mutableListOf<AutoCloseable>()

    @After
    fun tearDown() {
        closeables.reversed().forEach { runCatching { it.close() } }
        unmockkAll()
    }

    private fun newEnv() = IntegrationEnv(tmp.newFolder()).also { closeables += it }

    private fun side(env: IntegrationEnv) = ModuleSide(env).also { closeables += it }

    /** Valid settings and a folder that lists [names]. */
    private fun ready(
        env: IntegrationEnv,
        vararg names: String,
    ) = env.also {
        it.saveCompleteSettings()
        it.scanPhotos(*names)
    }

    private fun enqueue(env: IntegrationEnv): String = runBlocking { env.scheduler.enqueue() }

    /** A held BatchWorker job (and its run row) outside the scheduler's unique name. */
    private fun enqueueHeldAlone(env: IntegrationEnv): String {
        val request =
            OneTimeWorkRequestBuilder<BatchWorker>()
                .setConstraints(Constraints.Builder().setRequiresCharging(true).build())
                .build()
        env.realWm
            .enqueue(request)
            .result
            .get()
        val id = request.id.toString()
        env.insertRun(id, RunState.QUEUED)
        return id
    }

    private fun isActive(env: IntegrationEnv): Boolean = runBlocking { env.scheduler.isActive() }

    private fun rec(
        env: IntegrationEnv,
        name: String,
        folder: String = FOLDER,
    ) = checkNotNull(runBlocking { env.db.photoRecordDao().findByDoc(folder, "doc-$name") }) { "no photo_record for $name" }

    private fun noRec(
        env: IntegrationEnv,
        name: String,
    ) = runBlocking { env.db.photoRecordDao().findByDoc(FOLDER, "doc-$name") }

    private fun row(
        env: IntegrationEnv,
        runId: String = "run-1",
    ) = checkNotNull(env.runRow(runId)) { "no batch_run $runId" }

    private fun uuid(n: Int) = UUID(0L, n.toLong()).toString()

    private fun rank(s: RunState) =
        when (s) {
            RunState.QUEUED -> 0
            RunState.RUNNING -> 1
            else -> 2
        }

    private fun num(
        m: Map<String, Any?>?,
        key: String,
    ): Int? = (m?.get(key) as? Number)?.toInt()

    // ------------------------------------------------------------------------------------------

    @Test
    fun `IT-BAT-017 enqueueはジョブ登録より前にQUEUEDの記録を作り一意名のジョブを1件登録する`() {
        val env = newEnv()
        var seenBeforeEnqueue: com.snapsort.data.BatchRunEntity? = null
        env.beforeEnqueue = { seenBeforeEnqueue = env.runRow(it.id.toString()) }

        val id = enqueue(env)

        assertEquals("IT-BAT-017 the record existed before the job", id, seenBeforeEnqueue?.runId)
        assertEquals("IT-BAT-017 QUEUED at that time", RunState.QUEUED, seenBeforeEnqueue?.state)
        val r = row(env, id)
        assertEquals("IT-BAT-017 state", RunState.QUEUED, r.state)
        assertEquals("IT-BAT-017 started_at", env.clock.now, r.startedAt)
        assertEquals("IT-BAT-017 counts", listOf(0, 0, 0, 0), listOf(r.total, r.uploaded, r.failed, r.unknownCount))
        assertNull("IT-BAT-017 finished_at", r.finishedAt)
        val infos = env.workInfos()
        assertEquals("IT-BAT-017 one job", 1, infos.size)
        assertEquals("IT-BAT-017 ENQUEUED", WorkInfo.State.ENQUEUED, infos[0].state)
        assertEquals("IT-BAT-017 job id = run id", id, infos[0].id.toString())
        assertEquals("IT-BAT-017 latest", id, runBlocking { env.db.batchRunDao().latest() }?.runId)
    }

    @Test
    fun `IT-BAT-018 実行中の再開始は同じ実行IDを返し記録もジョブも増えない`() {
        // (a) sequential
        val a = newEnv()
        val first = enqueue(a)
        val second = enqueue(a)
        assertEquals("IT-BAT-018 a same run id", first, second)
        assertEquals("IT-BAT-018 a one row", 1, a.count("batch_run"))
        assertEquals("IT-BAT-018 a one job", 1, a.workInfos().size)
        assertTrue("IT-BAT-018 a active", isActive(a))

        // (b) concurrent
        val b = newEnv()
        val ids =
            runBlocking {
                (1..5).map { async(Dispatchers.IO) { b.scheduler.enqueue() } }.awaitAll()
            }
        assertEquals("IT-BAT-018 b one run id", 1, ids.toSet().size)
        assertEquals("IT-BAT-018 b one row", 1, b.count("batch_run"))
        assertEquals("IT-BAT-018 b one job", 1, b.workInfos().size)
        assertTrue("IT-BAT-018 b active", isActive(b))
    }

    @Test
    fun `IT-BAT-019 終了後の開始は新しい実行になる`() {
        val env = ready(newEnv())
        val id1 = enqueue(env)
        assertEquals("IT-BAT-019 first run", WorkInfo.State.SUCCEEDED, env.releaseAndAwait(id1))
        assertEquals("IT-BAT-019 first state", RunState.SUCCEEDED, row(env, id1).state)
        assertFalse("IT-BAT-019 not active", isActive(env))

        env.clock.advance(1_000)
        val id2 = enqueue(env)

        assertNotEquals("IT-BAT-019 new run id", id1, id2)
        assertEquals("IT-BAT-019 two rows", 2, env.count("batch_run"))
        assertEquals("IT-BAT-019 the new one is the latest", id2, runBlocking { env.db.batchRunDao().latest() }?.runId)
    }

    @Test
    fun `IT-BAT-020 待機中の実行の中断で記録がすぐCANCELLEDになる`() {
        val env = newEnv()
        val id = enqueue(env)

        runBlocking { env.scheduler.cancel() }

        val r = row(env, id)
        assertEquals("IT-BAT-020 state", RunState.CANCELLED, r.state)
        assertNotNull("IT-BAT-020 finished_at", r.finishedAt)
        assertNull("IT-BAT-020 error_code", r.errorCode)
        assertEquals("IT-BAT-020 job", WorkInfo.State.CANCELLED, env.workState(id))
        assertFalse("IT-BAT-020 not active", isActive(env))
    }

    @Test
    fun `IT-BAT-021 実行がないときや終了済みのときの中断は何も起こさない`() {
        // no run
        val a = newEnv()
        runBlocking {
            a.scheduler.cancel()
            a.scheduler.cancel()
        }
        assertEquals("IT-BAT-021 a nothing created", 0, a.count("batch_run"))

        // only a finished run
        val b = newEnv()
        b.insertRun("done", RunState.SUCCEEDED, startedAt = 10, finishedAt = 20)
        val before = row(b, "done")
        runBlocking {
            b.scheduler.cancel()
            b.scheduler.cancel()
        }
        assertEquals("IT-BAT-021 b unchanged", before, row(b, "done"))
        assertEquals("IT-BAT-021 b one row", 1, b.count("batch_run"))
    }

    @Test
    fun `IT-BAT-022 起動時のreconcileが取り残された実行を正しい終了状態にする`() {
        val env = ready(newEnv())
        val dao = env.db.batchRunDao()
        val a = uuid(1)
        val e = uuid(5)

        // (a) RUNNING, no job
        env.insertRun(a, RunState.RUNNING)
        // (b) RUNNING, job CANCELLED
        // b and c are enqueued without the unique name, so enqueueing d later does not prune them.
        val b = enqueueHeldAlone(env)
        runBlocking { dao.markRunning(b) }
        env.realWm
            .cancelWorkById(UUID.fromString(b))
            .result
            .get()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("IT-BAT-022 b job", WorkInfo.State.CANCELLED, env.workState(b))
        // (c) RUNNING, job SUCCEEDED
        val c = enqueueHeldAlone(env)
        assertEquals("IT-BAT-022 c job", WorkInfo.State.SUCCEEDED, env.releaseAndAwait(c))
        shadowOf(Looper.getMainLooper()).idle()
        runBlocking { dao.markRunning(c) }
        // (d) RUNNING, job alive
        val d = enqueue(env)
        runBlocking { dao.markRunning(d) }
        // (e) already SUCCEEDED
        env.insertRun(e, RunState.SUCCEEDED, startedAt = 1, finishedAt = 2)
        val dBefore = row(env, d)
        val eBefore = row(env, e)

        runBlocking { env.scheduler.reconcile() }

        listOf(a, c).forEach {
            val r = row(env, it)
            assertEquals("IT-BAT-022 $it state", RunState.FAILED, r.state)
            assertEquals("IT-BAT-022 $it code", "E_UNEXPECTED", r.errorCode)
            assertNotNull("IT-BAT-022 $it finished_at", r.finishedAt)
        }
        val rb = row(env, b)
        assertEquals("IT-BAT-022 b state", RunState.CANCELLED, rb.state)
        assertNull("IT-BAT-022 b code", rb.errorCode)
        assertNotNull("IT-BAT-022 b finished_at", rb.finishedAt)
        assertEquals("IT-BAT-022 d unchanged", dBefore, row(env, d))
        assertEquals("IT-BAT-022 e unchanged", eBefore, row(env, e))
        val warns = env.logs.at(AppLogger.Level.WARN).filter { it.message.contains("closing stale run") }
        assertEquals("IT-BAT-022 warnings for a, b, c", 3, warns.size)

        // nothing to close
        val empty = newEnv()
        runBlocking { empty.scheduler.reconcile() }
        assertEquals("IT-BAT-022 no runs", 0, empty.count("batch_run"))
        assertTrue("IT-BAT-022 no warnings", empty.logs.at(AppLogger.Level.WARN).isEmpty())
    }

    @Test
    fun `IT-BAT-023 最新50件だけ残り写真の記録は残って参照が外れる`() {
        val env = newEnv()
        (1..55).forEach { env.insertRun("run-$it", RunState.SUCCEEDED, startedAt = it.toLong(), finishedAt = it + 1L) }
        val dao = env.db.photoRecordDao()

        fun photo(
            doc: String,
            run: String,
        ) = runBlocking { dao.upsertPending(PhotoMeta(FOLDER, doc, "$doc.jpg", "image/jpeg", 3, 0), run, 100) }
        photo("old-1", "run-1")
        photo("old-2", "run-3")
        photo("new-1", "run-55")

        val deleted = runBlocking { env.db.batchRunDao().pruneKeepingLatest(50) }

        assertEquals("IT-BAT-023 deleted", 5, deleted)
        assertEquals("IT-BAT-023 kept", 50, env.count("batch_run"))
        (1..5).forEach { assertNull("IT-BAT-023 run-$it deleted", env.runRow("run-$it")) }
        (6..55).forEach { assertNotNull("IT-BAT-023 run-$it kept", env.runRow("run-$it")) }
        assertEquals("IT-BAT-023 photos kept", 3, env.count("photo_record"))
        val find = { doc: String -> runBlocking { dao.findByDoc(FOLDER, doc) } }
        assertNull("IT-BAT-023 reference removed (1)", find("old-1")!!.lastRunId)
        assertNull("IT-BAT-023 reference removed (2)", find("old-2")!!.lastRunId)
        assertEquals("IT-BAT-023 reference kept", "run-55", find("new-1")!!.lastRunId)
        env.db.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use {
            assertEquals("IT-BAT-023 no foreign key violation", 0, it.count)
        }
    }

    @Test
    fun `IT-BAT-024 通常の一括処理で写真の記録と実行の集計が一致する`() {
        val env = ready(newEnv(), "a.jpg", "b.jpg", "c.jpg", "d.png")
        env.classifier.byName["c.jpg"] = Classification("unknown", null, 0.31f)
        val id = enqueue(env)

        assertEquals("IT-BAT-024 job", WorkInfo.State.SUCCEEDED, env.releaseAndAwait(id))

        val r = row(env, id)
        assertEquals("IT-BAT-024 state", RunState.SUCCEEDED, r.state)
        assertEquals("IT-BAT-024 counts", listOf(4, 4, 0, 1), listOf(r.total, r.uploaded, r.failed, r.unknownCount))
        assertNotNull("IT-BAT-024 finished_at", r.finishedAt)
        assertNull("IT-BAT-024 error_code", r.errorCode)
        listOf("a.jpg" to "bus", "b.jpg" to "bus", "c.jpg" to "unknown", "d.png" to "bus").forEach { (name, label) ->
            val p = rec(env, name)
            assertEquals("IT-BAT-024 $name status", PhotoStatus.UPLOADED, p.status)
            assertEquals("IT-BAT-024 $name label", label, p.label)
            assertTrue("IT-BAT-024 $name key ${p.s3Key}", p.s3Key!!.startsWith("$PREFIX/$label/"))
            assertEquals("IT-BAT-024 $name last_run_id", id, p.lastRunId)
            assertEquals("IT-BAT-024 $name attempts", 1, p.attemptCount)
            assertNull("IT-BAT-024 $name error_code", p.errorCode)
            assertNull("IT-BAT-024 $name error_message", p.errorMessage)
        }
        assertEquals("IT-BAT-024 PutObject", 4, env.putter.calls.size)
    }

    @Test
    fun `IT-BAT-025 進捗が写真ごとに公開されobserveLatestが書き込みごとに発火する`() {
        val env = ready(newEnv(), "a.jpg", "b.jpg", "c.jpg", "d.png")
        env.classifier.byName["c.jpg"] = Classification("unknown", null, 0.31f)

        val observed = env.runObserved()

        val published = observed.host.published
        assertEquals("IT-BAT-025 publish count", 6, published.size)
        assertEquals("IT-BAT-025 publish totals", listOf(0, 4, 4, 4, 4, 4), published.map { it.total })
        assertEquals("IT-BAT-025 publish processed", listOf(0, 0, 1, 2, 3, 4), published.map { it.processed })

        val rows = observed.rows.toList()
        assertEquals("IT-BAT-025 first", RunState.QUEUED, rows.first().state)
        assertEquals("IT-BAT-025 last", RunState.SUCCEEDED, rows.last().state)
        assertEquals("IT-BAT-025 states never go back", rows.map { rank(it.state) }.sorted(), rows.map { rank(it.state) })
        assertEquals("IT-BAT-025 processed never decreases", rows.map { it.processed }.sorted(), rows.map { it.processed })
        assertTrue("IT-BAT-025 RUNNING with total 0", rows.any { it.state == RunState.RUNNING && it.total == 0 })
        assertTrue("IT-BAT-025 total fixed", rows.any { it.state == RunState.RUNNING && it.total == 4 && it.processed == 0 })
        (1..4).forEach { n -> assertTrue("IT-BAT-025 processed $n", rows.any { it.state == RunState.RUNNING && it.processed == n }) }
        rows.zipWithNext().forEach { (x, y) -> assertNotEquals("IT-BAT-025 no repeated value", x, y) }
    }

    @Test
    fun `IT-BAT-026 送信済みの写真はフォルダ単位で対象から除かれる`() {
        val env = ready(newEnv(), "a.jpg", "b.jpg")
        env.seedUploaded(FOLDER, "doc-a.jpg", attempts = 2, createdAt = 500, updatedAt = 600)
        env.seedUploaded(FOLDER_B, "doc-a.jpg", attempts = 2, createdAt = 500, updatedAt = 600)
        val aBefore = rec(env, "a.jpg")
        val bFolderBefore = rec(env, "a.jpg", FOLDER_B)

        env.run("run-1")

        assertEquals("IT-BAT-026 total", 1, row(env).total)
        assertEquals("IT-BAT-026 only b was classified", 1, env.classifier.callCount.get())
        assertEquals("IT-BAT-026 only b was decoded", listOf("b.jpg"), env.source.decoded.toList())
        assertEquals("IT-BAT-026 only b was sent", 1, env.putter.calls.size)
        assertEquals("IT-BAT-026 a is unchanged", aBefore, rec(env, "a.jpg"))
        assertEquals("IT-BAT-026 folder B is unchanged", bFolderBefore, rec(env, "a.jpg", FOLDER_B))

        // an UPLOADED record of another folder alone does not exclude the photo
        val other = ready(newEnv(), "a.jpg", "b.jpg")
        other.seedUploaded(FOLDER_B, "doc-a.jpg")
        other.run("run-1")
        assertEquals("IT-BAT-026 other folder does not matter", 2, row(other).total)
        assertEquals("IT-BAT-026 both sent", 2, other.putter.calls.size)
    }

    @Test
    fun `IT-BAT-027 失敗した写真は次回に分類を再利用して同じキーで再送される`() {
        val env = ready(newEnv(), "a.jpg", "b.jpg")
        env.online = false
        env.run("run-1")
        val first = row(env, "run-1")
        assertEquals("IT-BAT-027 run1 state", RunState.SUCCEEDED, first.state)
        assertEquals("IT-BAT-027 run1 counts", listOf(2, 0, 2), listOf(first.total, first.uploaded, first.failed))
        val firstRecords = listOf("a.jpg", "b.jpg").associateWith { rec(env, it) }
        firstRecords.forEach { (name, p) ->
            assertEquals("IT-BAT-027 $name status", PhotoStatus.FAILED, p.status)
            assertEquals("IT-BAT-027 $name code", "NETWORK_UNAVAILABLE", p.errorCode)
            assertNotNull("IT-BAT-027 $name label", p.label)
            assertNotNull("IT-BAT-027 $name confidence", p.confidence)
            assertNotNull("IT-BAT-027 $name captured_at", p.capturedAt)
            assertNotNull("IT-BAT-027 $name key", p.s3Key)
            assertEquals("IT-BAT-027 $name attempts", 0, p.attemptCount)
        }
        val classifications = env.classifier.callCount.get()

        env.online = true
        env.run("run-2")

        assertEquals("IT-BAT-027 no inference in run 2", classifications, env.classifier.callCount.get())
        assertEquals("IT-BAT-027 PutObject", 2, env.putter.calls.size)
        firstRecords.forEach { (name, before) ->
            val call = env.putter.calls.single { it.target.key == before.s3Key }
            assertEquals("IT-BAT-027 $name label", before.label, call.target.metadata["label"])
            assertEquals(
                "IT-BAT-027 $name confidence",
                String.format(java.util.Locale.ROOT, "%.4f", before.confidence),
                call.target.metadata["confidence"],
            )
            assertEquals("IT-BAT-027 $name captured-at", "2026-12-05T10:15:30+09:00", call.target.metadata["captured-at"])
            assertEquals("IT-BAT-027 $name captured_at kept", before.capturedAt, rec(env, name).capturedAt)
            val after = rec(env, name)
            assertEquals("IT-BAT-027 $name status after", PhotoStatus.UPLOADED, after.status)
            assertNull("IT-BAT-027 $name error_code", after.errorCode)
            assertNull("IT-BAT-027 $name error_message", after.errorMessage)
            assertEquals("IT-BAT-027 $name attempts after", 1, after.attemptCount)
        }
        val second = row(env, "run-2")
        assertEquals("IT-BAT-027 run2 counts", listOf(2, 2), listOf(second.total, second.uploaded))
    }

    @Test
    fun `IT-BAT-028 unknownの写真は再送でもメタデータが初回と同じになる`() {
        val env = ready(newEnv(), "u.jpg")
        env.classifier.byName["u.jpg"] = Classification("unknown", null, 0.31f)
        env.putter.behavior = { _, _ -> s3Error("SlowDown", 503) }

        env.run("run-1")

        val first = rec(env, "u.jpg")
        assertEquals("IT-BAT-028 label", "unknown", first.label)
        assertEquals("IT-BAT-028 confidence", 0.31f, first.confidence!!, 1e-6f)
        assertTrue("IT-BAT-028 key", first.s3Key!!.startsWith("$PREFIX/unknown/"))
        assertEquals("IT-BAT-028 attempts", 4, first.attemptCount)
        assertEquals("IT-BAT-028 run1 unknown", 0, row(env, "run-1").unknownCount)
        val firstMeta =
            env.putter.calls
                .first()
                .target.metadata

        env.putter.behavior = { _, _ -> null }
        env.run("run-2")

        val meta =
            env.putter.calls
                .last()
                .target.metadata
        assertEquals("IT-BAT-028 confidence meta", "0.3100", meta["confidence"])
        assertEquals("IT-BAT-028 label meta", "unknown", meta["label"])
        assertEquals("IT-BAT-028 captured-at same as the first run", firstMeta["captured-at"], meta["captured-at"])
        val second = rec(env, "u.jpg")
        assertEquals("IT-BAT-028 attempts accumulate", 5, second.attemptCount)
        assertEquals("IT-BAT-028 status", PhotoStatus.UPLOADED, second.status)
        assertEquals("IT-BAT-028 unknown count", 1, row(env, "run-2").unknownCount)
    }

    @Test
    fun `IT-BAT-029 1枚の失敗で全体が止まらず失敗が記録と集計に残る`() {
        // decode failure on the 2nd photo
        val a = ready(newEnv(), "a.jpg", "b.jpg", "c.jpg", "d.jpg")
        a.source.undecodable += "b.jpg"
        a.run("run-1")
        val b = rec(a, "b.jpg")
        assertEquals("IT-BAT-029 a status", PhotoStatus.FAILED, b.status)
        assertEquals("IT-BAT-029 a code", "DECODE_ERROR", b.errorCode)
        assertEquals("IT-BAT-029 a attempts", 0, b.attemptCount)
        listOf("a.jpg", "c.jpg", "d.jpg").forEach { assertEquals("IT-BAT-029 a $it", PhotoStatus.UPLOADED, rec(a, it).status) }
        val ra = row(a)
        assertEquals("IT-BAT-029 a run", RunState.SUCCEEDED, ra.state)
        assertEquals("IT-BAT-029 a counts", listOf(4, 3, 1), listOf(ra.total, ra.uploaded, ra.failed))

        // unexpected exception on the 3rd photo
        val e = ready(newEnv(), "a.jpg", "b.jpg", "c.jpg", "d.jpg")
        e.classifier.failures["c.jpg"] = IllegalStateException("boom")
        e.run("run-1")
        val c = rec(e, "c.jpg")
        assertEquals("IT-BAT-029 e status", PhotoStatus.FAILED, c.status)
        assertEquals("IT-BAT-029 e code", "E_UNEXPECTED", c.errorCode)
        assertTrue("IT-BAT-029 e message names the exception", c.errorMessage!!.contains("IllegalStateException"))
        assertEquals("IT-BAT-029 e d is processed", PhotoStatus.UPLOADED, rec(e, "d.jpg").status)
        val re = row(e)
        assertEquals("IT-BAT-029 e counts", listOf(RunState.SUCCEEDED, 3, 1), listOf(re.state, re.uploaded, re.failed))

        // the failed photo is a target again next time
        e.classifier.failures.clear()
        e.run("run-2")
        assertEquals("IT-BAT-029 e next run total", 1, row(e, "run-2").total)
        assertEquals("IT-BAT-029 e c is sent", PhotoStatus.UPLOADED, rec(e, "c.jpg").status)
    }

    @Test
    fun `IT-BAT-030 未処理の写真がないときは0件で正常終了する`() {
        // (a) empty scan
        val a = ready(newEnv())
        a.run("run-1")
        val ra = row(a)
        assertEquals("IT-BAT-030 a state", RunState.SUCCEEDED, ra.state)
        assertEquals("IT-BAT-030 a total", 0, ra.total)
        assertNotNull("IT-BAT-030 a finished_at", ra.finishedAt)
        assertEquals("IT-BAT-030 a classified", 0, a.classifier.callCount.get())
        assertEquals("IT-BAT-030 a sent", 0, a.putter.calls.size)
        assertEquals("IT-BAT-030 a records", 0, a.count("photo_record"))

        // (b) everything already UPLOADED
        val b = ready(newEnv(), "a.jpg")
        val seeded = b.seedUploaded(FOLDER, "doc-a.jpg")
        b.run("run-1")
        assertEquals("IT-BAT-030 b state", RunState.SUCCEEDED, row(b).state)
        assertEquals("IT-BAT-030 b total", 0, row(b).total)
        assertEquals("IT-BAT-030 b classified", 0, b.classifier.callCount.get())
        assertEquals("IT-BAT-030 b sent", 0, b.putter.calls.size)
        assertEquals("IT-BAT-030 b record unchanged", seeded, rec(b, "a.jpg"))
        assertEquals("IT-BAT-030 b records", 1, b.count("photo_record"))
    }

    @Test
    fun `IT-BAT-031 設定不足はSETTINGS_INCOMPLETEで終わり何も処理されずワーカーはsuccessを返す`() {
        // (a) empty DataStore
        val a = newEnv()
        a.scanPhotos("a.jpg")
        val (idA, resultA) = a.workerResult()
        assertEquals("IT-BAT-031 a worker", ListenableWorker.Result.success(), resultA)
        assertSettingsIncomplete("a", a, idA)

        // (b) only the bucket is missing
        val b = newEnv()
        runBlocking {
            b.store.edit {
                it[stringPreferencesKey("aws_region")] = REGION
                it[stringPreferencesKey("base_prefix")] = PREFIX
                it[stringPreferencesKey("identity_pool_id")] = POOL
                it[stringPreferencesKey("target_folder_uri")] = FOLDER
                it[stringPreferencesKey("target_folder_name")] = "A"
                it[floatPreferencesKey("confidence_threshold")] = 0.5f
            }
        }
        b.scanPhotos("a.jpg")
        val id = enqueue(b)
        assertEquals("IT-BAT-031 b job", WorkInfo.State.SUCCEEDED, b.releaseAndAwait(id))
        assertSettingsIncomplete("b", b, id)
    }

    private fun assertSettingsIncomplete(
        tag: String,
        env: IntegrationEnv,
        runId: String,
    ) {
        val r = row(env, runId)
        assertEquals("IT-BAT-031 $tag state", RunState.FAILED, r.state)
        assertEquals("IT-BAT-031 $tag code", "SETTINGS_INCOMPLETE", r.errorCode)
        assertNotNull("IT-BAT-031 $tag finished_at", r.finishedAt)
        assertEquals("IT-BAT-031 $tag scan", 0, env.folders.scanCalls.get())
        assertEquals("IT-BAT-031 $tag classifier created", 0, env.newClassifierCalls.get())
        assertEquals("IT-BAT-031 $tag classified", 0, env.classifier.callCount.get())
        assertEquals("IT-BAT-031 $tag PutObject", 0, env.putter.calls.size)
        assertEquals("IT-BAT-031 $tag photo_record", 0, env.count("photo_record"))
        assertTrue("IT-BAT-031 $tag warning", env.logs.at(AppLogger.Level.WARN).any { it.message.contains("SETTINGS_INCOMPLETE") })
        assertTrue("IT-BAT-031 $tag no error level", env.logs.at(AppLogger.Level.ERROR).isEmpty())
    }

    @Test
    fun `IT-BAT-032 フォルダ権限の喪失はFOLDER_PERMISSION_LOSTで終わる`() {
        // (a) no permission at the start
        val a = ready(newEnv(), "a.jpg")
        a.folders.permission = false
        a.run("run-1")
        assertPermissionLost("a", a)
        assertEquals("IT-BAT-032 a no classifier", 0, a.newClassifierCalls.get())

        // (b) permission, but the listing fails
        val b = ready(newEnv(), "a.jpg")
        b.folders.scanError = AppException(ErrorCode.FOLDER_PERMISSION_LOST, "tree is gone")
        b.run("run-1")
        assertPermissionLost("b", b)
        assertEquals("IT-BAT-032 b scanned", 1, b.folders.scanCalls.get())
    }

    private fun assertPermissionLost(
        tag: String,
        env: IntegrationEnv,
    ) {
        val r = row(env)
        assertEquals("IT-BAT-032 $tag state", RunState.FAILED, r.state)
        assertEquals("IT-BAT-032 $tag code", "FOLDER_PERMISSION_LOST", r.errorCode)
        assertEquals("IT-BAT-032 $tag photo_record", 0, env.count("photo_record"))
        assertTrue(
            "IT-BAT-032 $tag error log with the run id",
            env.logs.at(AppLogger.Level.ERROR).any { it.message.contains("run=run-1") && it.message.contains("FOLDER_PERMISSION_LOST") },
        )
    }

    @Test
    fun `IT-BAT-033 モデルが不正だとMODEL_INVALIDで終わり写真の記録は作られない`() {
        val env = ready(newEnv(), "a.jpg")
        env.modelError = AppException(ErrorCode.MODEL_INVALID, "bad model file")

        env.run("run-1")

        val r = row(env)
        assertEquals("IT-BAT-033 state", RunState.FAILED, r.state)
        assertEquals("IT-BAT-033 code", "MODEL_INVALID", r.errorCode)
        assertEquals("IT-BAT-033 scan", 0, env.folders.scanCalls.get())
        assertEquals("IT-BAT-033 photo_record", 0, env.count("photo_record"))
        val errors = env.logs.at(AppLogger.Level.ERROR)
        assertTrue("IT-BAT-033 cause in the error log", errors.any { it.message.contains("bad model file") })
    }

    @Test
    fun `IT-BAT-034 想定外の例外でもE_UNEXPECTEDで確定しワーカーはsuccessを返す`() {
        val env = ready(newEnv(), "a.jpg")
        env.folders.scanError = IllegalStateException("scan broke")

        val (id, result) = env.workerResult()

        assertEquals("IT-BAT-034 worker", ListenableWorker.Result.success(), result)
        val r = row(env, id)
        assertEquals("IT-BAT-034 state", RunState.FAILED, r.state)
        assertEquals("IT-BAT-034 code", "E_UNEXPECTED", r.errorCode)
        assertNotNull("IT-BAT-034 finished_at", r.finishedAt)
        assertTrue("IT-BAT-034 error log keeps the exception", env.logs.at(AppLogger.Level.ERROR).any { it.error is IllegalStateException })
    }

    @Test
    fun `IT-BAT-035 中断は写真の間で効き処理中の1枚は最後まで終わる`() {
        val env = ready(newEnv(), "p1.jpg", "p2.jpg", "p3.jpg", "p4.jpg", "p5.jpg")
        val host = TestHost()
        env.putter.behavior = { n, _ ->
            if (n == 2) host.stopped = true
            null
        }

        env.run("run-1", host)

        assertEquals("IT-BAT-035 p1", PhotoStatus.UPLOADED, rec(env, "p1.jpg").status)
        assertEquals("IT-BAT-035 p2 completed", PhotoStatus.UPLOADED, rec(env, "p2.jpg").status)
        listOf("p3.jpg", "p4.jpg", "p5.jpg").forEach { assertNull("IT-BAT-035 $it has no record", noRec(env, it)) }
        val r = row(env)
        assertEquals("IT-BAT-035 state", RunState.CANCELLED, r.state)
        assertEquals("IT-BAT-035 counts", listOf(5, 2, 0), listOf(r.total, r.uploaded, r.failed))
        assertNotNull("IT-BAT-035 finished_at", r.finishedAt)
        assertNull("IT-BAT-035 error_code", r.errorCode)
    }

    @Test
    fun `IT-BAT-036 最後の写真の後に中断が来てもSUCCEEDEDになる`() {
        val env = ready(newEnv(), "p1.jpg", "p2.jpg", "p3.jpg")
        val host = TestHost()
        env.putter.behavior = { n, _ ->
            if (n == 3) host.stopped = true
            null
        }

        env.run("run-1", host)

        val r = row(env)
        assertEquals("IT-BAT-036 state", RunState.SUCCEEDED, r.state)
        assertEquals("IT-BAT-036 uploaded", 3, r.uploaded)
    }

    @Test
    fun `IT-BAT-037 中断後に書かれる最終状態もJSのイベントとして送られる`() {
        val env = newEnv()
        val m = side(env)
        m.module.initialize()
        val id = enqueue(env)
        val dao = env.db.batchRunDao()
        runBlocking { dao.markRunning(id) }
        Wait.until("the RUNNING event") { m.events.lastOrNull()?.get("state") == "RUNNING" }

        runBlocking { env.scheduler.cancel() }
        runBlocking { dao.finish(id, RunState.CANCELLED, null, env.clock.nowMillis()) }

        Wait.until("the CANCELLED event") { m.events.lastOrNull()?.get("state") == "CANCELLED" }
        val last = m.events.last()
        assertEquals("IT-BAT-037 run id", id, last["runId"])
        assertNotNull("IT-BAT-037 finishedAt", last["finishedAt"])
        val states = m.events.map { it["state"] }
        assertEquals(
            "IT-BAT-037 no RUNNING after CANCELLED",
            emptyList<Any?>(),
            states.drop(states.indexOf("CANCELLED")).filter {
                it ==
                    "RUNNING"
            },
        )
    }

    @Test
    fun `IT-BAT-038 システムによる停止では実行がRUNNINGのまま残り再開で今回分を0から数える`() {
        val env = ready(newEnv(), "p1.jpg", "p2.jpg", "p3.jpg", "p4.jpg", "p5.jpg")
        val first = TestHost()
        env.putter.behavior = { n, _ ->
            if (n == 2) {
                first.stopped = true
                first.bySystem = true
            }
            null
        }

        env.run("run-1", first)

        val mid = row(env)
        assertEquals("IT-BAT-038 state after the stop", RunState.RUNNING, mid.state)
        assertNull("IT-BAT-038 finished_at", mid.finishedAt)
        assertEquals("IT-BAT-038 two photos were sent", 2, env.putter.calls.size)

        env.run("run-1", TestHost())

        val r = row(env)
        assertEquals("IT-BAT-038 state", RunState.SUCCEEDED, r.state)
        assertEquals("IT-BAT-038 counts", listOf(3, 3, 0), listOf(r.total, r.uploaded, r.failed))
        assertNotNull("IT-BAT-038 finished_at", r.finishedAt)
        assertNull("IT-BAT-038 error_code", r.errorCode)
        listOf("p3.jpg", "p4.jpg", "p5.jpg").forEach { assertEquals("IT-BAT-038 $it", PhotoStatus.UPLOADED, rec(env, it).status) }
        assertEquals("IT-BAT-038 nothing was sent twice", 5, env.putter.calls.size)
    }

    @Test
    fun `IT-BAT-039 getBatchStatusは履歴なしでnull ありで最新の実行をJSの形で返す`() {
        val env = newEnv()
        val m = side(env)

        // (a) no history
        assertNull("IT-BAT-039 a", PromiseProbe().also { m.module.getBatchStatus(it.promise) }.awaitResolved())

        // (b) the newest row failed
        val dao = env.db.batchRunDao()
        val t0 = env.clock.now
        runBlocking {
            dao.insert(
                com.snapsort.data.BatchRunEntity(
                    "r-old",
                    RunState.SUCCEEDED,
                    total = 2,
                    uploaded = 2,
                    startedAt = t0 - 5_000,
                    finishedAt =
                        t0 - 4_000,
                ),
            )
            dao.insert(
                com.snapsort.data.BatchRunEntity(
                    "r-new",
                    RunState.FAILED,
                    errorCode = "MODEL_INVALID",
                    startedAt = t0,
                    finishedAt =
                        t0 + 2_000,
                ),
            )
        }
        val b = PromiseProbe().also { m.module.getBatchStatus(it.promise) }.awaitResolved().asStore()
        assertEquals("IT-BAT-039 b run", "r-new", b["runId"])
        assertEquals("IT-BAT-039 b state", "FAILED", b["state"])
        assertEquals("IT-BAT-039 b errorCode", "MODEL_INVALID", b["errorCode"])
        assertEquals("IT-BAT-039 b startedAt", "2026-12-06T10:00:00+09:00", b["startedAt"])
        assertEquals("IT-BAT-039 b finishedAt", "2026-12-06T10:00:02+09:00", b["finishedAt"])
        assertEquals(
            "IT-BAT-039 b keys",
            setOf("runId", "state", "total", "processed", "uploaded", "failed", "unknown", "startedAt", "finishedAt", "errorCode"),
            b.keys,
        )

        // (c) a newer, still running row: counts and a null finishedAt
        runBlocking {
            dao.insert(
                com.snapsort.data.BatchRunEntity(
                    "r-run",
                    RunState.RUNNING,
                    total = 4,
                    uploaded = 2,
                    failed = 1,
                    unknownCount = 1,
                    startedAt =
                        t0 + 10_000,
                ),
            )
        }
        val c = PromiseProbe().also { m.module.getBatchStatus(it.promise) }.awaitResolved().asStore()
        assertEquals("IT-BAT-039 c run", "r-run", c["runId"])
        assertEquals(
            "IT-BAT-039 c counts",
            listOf(4, 3, 2, 1, 1),
            listOf("total", "processed", "uploaded", "failed", "unknown").map {
                (c[it] as Number).toInt()
            },
        )
        assertTrue("IT-BAT-039 c finishedAt is a key", c.containsKey("finishedAt"))
        assertNull("IT-BAT-039 c finishedAt", c["finishedAt"])
        assertNull("IT-BAT-039 c errorCode", c["errorCode"])
    }

    @Test
    fun `IT-BAT-040 進捗イベントはgetBatchStatusと同じ形で1件の失敗で購読が止まらない`() {
        val env = newEnv()
        val m = side(env)
        m.failEmitsUntil = 1
        m.module.initialize()
        // no row: nothing is sent (the round trip makes sure the collector had its chance)
        PromiseProbe().also { m.module.getBatchStatus(it.promise) }.awaitResolved()
        Thread.sleep(300)
        assertEquals("IT-BAT-040 nothing sent without a row", 0, m.emitAttempts.get())

        val dao = env.db.batchRunDao()
        env.insertRun("r-1", RunState.RUNNING)
        Wait.until("the failed first emit") { m.emitAttempts.get() >= 1 }
        runBlocking { dao.updateCounts("r-1", 3, 0, 0, 0) }
        Wait.until("the second event") { num(m.events.lastOrNull(), "total") == 3 }
        runBlocking { dao.updateCounts("r-1", 3, 1, 0, 0) }
        Wait.until("the third event") { num(m.events.lastOrNull(), "uploaded") == 1 }

        val warns = env.logs.at(AppLogger.Level.WARN).filter { it.message.contains("could not send a progress event") }
        assertEquals("IT-BAT-040 one warning", 1, warns.size)
        assertTrue("IT-BAT-040 warning code", warns[0].message.contains("E_UNEXPECTED"))
        val fromStatus = PromiseProbe().also { m.module.getBatchStatus(it.promise) }.awaitResolved().asStore()
        assertEquals("IT-BAT-040 same shape and values as getBatchStatus", fromStatus, m.events.last())
        assertEquals("IT-BAT-040 processed", 1, (m.events.last()["processed"] as Number).toInt())
    }

    @Test
    fun `IT-BAT-041 startBatchは同じ実行IDで解決しcancelBatchはnullで解決する`() {
        val env = newEnv()
        val m = side(env)

        val s1 = PromiseProbe().also { m.module.startBatch(it.promise) }.awaitResolved()
        val s2 = PromiseProbe().also { m.module.startBatch(it.promise) }.awaitResolved()
        val c = PromiseProbe().also { m.module.cancelBatch(it.promise) }

        assertTrue("IT-BAT-041 id is a String", s1 is String)
        assertEquals("IT-BAT-041 same id", s1, s2)
        assertNull("IT-BAT-041 cancel resolves null", c.awaitResolved())
        assertEquals("IT-BAT-041 one run", 1, env.count("batch_run"))
        val latest = runBlocking { env.db.batchRunDao().latest() }
        assertEquals("IT-BAT-041 latest", s1, latest?.runId)
        assertEquals("IT-BAT-041 CANCELLED", RunState.CANCELLED, latest?.state)
    }

    @Test
    fun `IT-BAT-042 BatchWorkerは結果にかかわらずsuccessを返し通知の開始失敗でも続行する`() {
        // (a) every photo succeeds
        val a = ready(newEnv(), "a.jpg", "b.jpg")
        val (idA, resultA) = a.workerResult()
        assertEquals("IT-BAT-042 a result", ListenableWorker.Result.success(), resultA)
        assertEquals("IT-BAT-042 a run", RunState.SUCCEEDED, row(a, idA).state)

        // (b) the run fails (settings missing)
        val b = newEnv()
        val (idB, resultB) = b.workerResult()
        assertEquals("IT-BAT-042 b result", ListenableWorker.Result.success(), resultB)
        assertEquals("IT-BAT-042 b run", RunState.FAILED, row(b, idB).state)

        // (c) the foreground service cannot be started
        val c = ready(newEnv(), "a.jpg", "b.jpg")
        val (idC, resultC) = c.workerResult(NoNotificationContext(c.appContext))
        assertEquals("IT-BAT-042 c result", ListenableWorker.Result.success(), resultC)
        assertTrue(
            "IT-BAT-042 c warning",
            c.logs.at(AppLogger.Level.WARN).any { it.message.contains("cannot show the progress notification") },
        )
        assertEquals("IT-BAT-042 c photos were processed", 2, c.putter.calls.size)
        val rc = row(c, idC)
        assertEquals("IT-BAT-042 c run", listOf(RunState.SUCCEEDED, 2), listOf(rc.state, rc.uploaded))
    }

    /** A context whose notification service cannot be used (Android 12+ refuses a foreground start from the background). */
    private class NoNotificationContext(
        base: Context,
    ) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun getSystemService(name: String): Any? =
            if (name ==
                Context.NOTIFICATION_SERVICE
            ) {
                throw IllegalStateException("not allowed")
            } else {
                super.getSystemService(name)
            }
        // getSystemService(Class) is final in Context and delegates to the name-based lookup above.
    }

    @Test
    fun `IT-BAT-043 実行の状態はQUEUED RUNNING 終端の順にしか進まず終端にQUEUEDやRUNNINGは指定できない`() {
        val env = ready(newEnv(), "a.jpg", "b.jpg")
        val observed = env.runObserved()

        val order =
            observed.rows.map { it.state }.fold(mutableListOf<RunState>()) { acc, s ->
                acc.also {
                    if (it.lastOrNull() !=
                        s
                    ) {
                        it += s
                    }
                }
            }
        assertEquals("IT-BAT-043 states", listOf(RunState.QUEUED, RunState.RUNNING, RunState.SUCCEEDED), order)

        val before = row(env, observed.runId)
        listOf(RunState.RUNNING, RunState.QUEUED).forEach { bad ->
            assertThrows("IT-BAT-043 finish($bad)", IllegalArgumentException::class.java) {
                runBlocking { env.db.batchRunDao().finish(observed.runId, bad, null, env.clock.nowMillis()) }
            }
        }
        assertEquals("IT-BAT-043 unchanged", before, row(env, observed.runId))
    }

    @Test
    fun `IT-BAT-044 ログに実行IDが付き全体失敗の理由が適切なレベルで残り機密を含まない`() {
        // IT-BAT-024 condition
        val ok = ready(newEnv(), "a.jpg", "b.jpg", "c.jpg", "d.png")
        ok.classifier.byName["c.jpg"] = Classification("unknown", null, 0.31f)
        ok.run("run-1")
        assertAllWithRunId("a", ok)
        assertTrue(
            "IT-BAT-044 a photo logs carry the record id",
            ok.logs.lines
                .filter {
                    it.message.contains("uploaded key=")
                }.all { it.message.contains("rec=") },
        )
        assertTrue(
            "IT-BAT-044 a final line",
            ok.logs.lines.any { it.message.contains("run SUCCEEDED: total=4 uploaded=4 failed=0 unknown=1") },
        )
        assertClean("a", ok)

        // IT-BAT-029 condition: a failed photo
        val part = ready(newEnv(), "a.jpg", "b.jpg")
        part.source.undecodable += "b.jpg"
        part.run("run-1")
        assertAllWithRunId("b", part)
        assertTrue(
            "IT-BAT-044 b photo failure has the record id",
            part.logs.lines.any {
                it.message.contains("b.jpg") &&
                    it.message.contains("rec=")
            },
        )
        assertTrue("IT-BAT-044 b final line", part.logs.lines.any { it.message.contains("run SUCCEEDED: total=2 uploaded=1 failed=1") })

        // IT-BAT-031 condition: settings incomplete -> warning
        val noSettings = newEnv()
        noSettings.run("run-1")
        assertAllWithRunId("c", noSettings)
        assertTrue("IT-BAT-044 c warning", noSettings.logs.at(AppLogger.Level.WARN).any { it.message.contains("SETTINGS_INCOMPLETE") })
        assertTrue("IT-BAT-044 c no error", noSettings.logs.at(AppLogger.Level.ERROR).isEmpty())
        assertTrue("IT-BAT-044 c final line", noSettings.logs.lines.any { it.message.contains("run FAILED") })

        // IT-BAT-032 condition: folder permission lost -> error
        val lost = ready(newEnv(), "a.jpg")
        lost.folders.permission = false
        lost.run("run-1")
        assertAllWithRunId("d", lost)
        assertTrue("IT-BAT-044 d error", lost.logs.at(AppLogger.Level.ERROR).any { it.message.contains("FOLDER_PERMISSION_LOST") })
        assertTrue("IT-BAT-044 d final line", lost.logs.lines.any { it.message.contains("run FAILED") })

        // model invalid and unexpected -> error
        val model = ready(newEnv(), "a.jpg")
        model.modelError = AppException(ErrorCode.MODEL_INVALID, "bad model file")
        model.run("run-1")
        assertTrue("IT-BAT-044 e error", model.logs.at(AppLogger.Level.ERROR).any { it.message.contains("run=run-1") })
        val unexpected = ready(newEnv(), "a.jpg")
        unexpected.folders.scanError = IllegalStateException("scan broke")
        unexpected.run("run-1")
        assertTrue(
            "IT-BAT-044 f error",
            unexpected.logs.at(AppLogger.Level.ERROR).any {
                it.message.contains("E_UNEXPECTED") &&
                    it.message.contains("run=run-1")
            },
        )
        listOf(lost, model, unexpected).forEach { assertClean("failure", it) }
    }

    private fun assertAllWithRunId(
        tag: String,
        env: IntegrationEnv,
    ) {
        assertTrue("IT-BAT-044 $tag has logs", env.logs.lines.isNotEmpty())
        env.logs.lines.forEach { assertTrue("IT-BAT-044 $tag run id missing in: ${it.message}", it.message.contains("[run=run-1")) }
    }

    private fun assertClean(
        tag: String,
        env: IntegrationEnv,
    ) {
        val text = env.logs.text()
        listOf(SECRET, TOKEN, ACCESS_KEY_PREFIX, "identity-", POOL, IntegrationKit.POOL_B).forEach {
            assertFalse("IT-BAT-044 $tag log leaks $it", text.contains(it))
        }
    }
}
