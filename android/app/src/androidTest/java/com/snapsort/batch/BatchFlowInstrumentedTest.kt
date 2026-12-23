package com.snapsort.batch

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import com.snapsort.MainApplication
import com.snapsort.R
import com.snapsort.common.ErrorCode
import com.snapsort.data.BatchRunEntity
import com.snapsort.data.PhotoStatus
import com.snapsort.data.RunState
import com.snapsort.pipeline.SafFolderAccess
import com.snapsort.testutil.BatchFlowEnv
import com.snapsort.testutil.SafGrants
import com.snapsort.testutil.TestDocs
import com.snapsort.testutil.TestSupport
import com.snapsort.testutil.awaitUntil
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * 結合テスト: 一括処理フロー（docs/tests/integration/batch-flow.md, android-instrumented の IT-BAT-045..050）。
 * 実 WorkManager・実 Room・実モデル・実 ContentResolver（テスト用 DocumentsProvider）を使い、S3 送信だけをフェイクにする。
 * 関数名は API 29 以下の DEX 制約を避けるため snake_case（先頭がケース ID）。
 */
@RunWith(AndroidJUnit4::class)
class BatchFlowInstrumentedTest {
    private val env = BatchFlowEnv()
    private val target get() = TestSupport.target

    @Before
    fun setUp() {
        env.setUp()
    }

    @After
    fun tearDown() {
        env.tearDown()
    }

    /** A saved, complete configuration whose folder is [root], with the folder permission taken. */
    private suspend fun prepareFolder(root: String) {
        SafGrants.stage(root)
        env.saveSettings(root)
        SafGrants.grantAndTake(root)
    }

    private suspend fun cancelAndAwait(runId: String) {
        env.scheduler.cancel()
        env.awaitTerminal(runId, CANCEL_TIMEOUT_MS)
    }

    @Test
    fun it_bat_045_real_run_goes_from_start_to_succeeded_with_real_model_and_room() {
        runBlocking {
            prepareFolder("p3")
            val recorder = env.startRecording(this)
            val runId = env.scheduler.enqueue()
            val final = env.awaitTerminal(runId)
            recorder.awaitRow("the final row in the observed values") { !it.state.isActive }
            recorder.stop()

            assertEquals(RunState.SUCCEEDED, final.state)
            assertEquals(3, final.total)
            assertEquals(3, final.uploaded)
            assertEquals(0, final.failed)
            assertEquals(1, final.unknownCount)
            assertNull(final.errorCode)
            assertNotNull(final.finishedAt)

            val folder = env.folderUri("p3")
            val expectedLabels = mapOf("bus.jpg" to "bus", "person.jpg" to "person", "empty.jpg" to "unknown")
            expectedLabels.forEach { (name, label) ->
                val record = checkNotNull(env.photos.findByDoc(folder, TestDocs.documentId("p3", name))) { "photo_record of $name" }
                assertEquals("status of $name", PhotoStatus.UPLOADED, record.status)
                assertEquals("label of $name", label, record.label)
                val key = record.s3Key.orEmpty()
                assertTrue("s3_key of $name is under the label folder: $key", key.startsWith("snapsort/$label/"))
                assertEquals("last_run_id of $name", runId, record.lastRunId)
            }
            assertEquals("PutObject calls", 3, env.putter.calls.size)
            env.putter.calls.forEach {
                assertTrue("the original bytes are sent", it.bodySize > 0 && it.bodySize == it.declaredLength)
            }

            val states = recorder.rows.map { it.state }
            assertEquals("observed from the queued record", RunState.QUEUED, states.first())
            assertTrue("RUNNING was observed: $states", RunState.RUNNING in states)
            assertEquals("observed to the end", RunState.SUCCEEDED, states.last())
            assertEquals("states only move forward: $states", states.sortedBy { it.ordinal }, states)
            val processed = recorder.rows.map { it.processed }
            assertEquals("processed never decreases: $processed", processed.sorted(), processed)
        }
    }

    @Test
    fun it_bat_046_consecutive_starts_make_one_run_in_the_real_work_manager() {
        runBlocking {
            prepareFolder("p300")
            val ids = List(3) { env.scheduler.enqueue() }
            assertEquals("the same run id every time: $ids", 1, ids.toSet().size)

            assertEquals("batch_run rows", 1, env.count("SELECT COUNT(*) FROM batch_run"))
            val jobs = WorkManager.getInstance(target).getWorkInfosForUniqueWork(BatchScheduler.UNIQUE_WORK_NAME).get()
            assertEquals("unfinished jobs: $jobs", 1, jobs.count { !it.state.isFinished })
            assertTrue("isActive", env.scheduler.isActive())

            cancelAndAwait(ids.first())
        }
    }

    @Test
    fun it_bat_047_cancel_during_a_run_is_observed_as_cancelled_within_five_seconds() {
        runBlocking {
            prepareFolder("p300")
            val recorder = env.startRecording(this)
            val runId = env.scheduler.enqueue()
            env.awaitProcessed(runId, min = 1)

            val startedNs = System.nanoTime()
            env.scheduler.cancel()
            val final = env.awaitTerminal(runId, CANCEL_TIMEOUT_MS)
            val elapsedMs = (System.nanoTime() - startedNs) / NANOS_PER_MILLI
            recorder.awaitRow("the final row in the observed values") { !it.state.isActive }
            recorder.stop()

            assertEquals(RunState.CANCELLED, final.state)
            assertTrue("CANCELLED observed ${elapsedMs}ms after cancel()", elapsedMs <= CANCEL_WITHIN_MS)
            assertTrue("processed ${final.processed} < total ${final.total}", final.processed < final.total)
            assertNull(final.errorCode)

            assertEquals("no photo is left PENDING", 0, env.count("SELECT COUNT(*) FROM photo_record WHERE status = 'PENDING'"))
            assertEquals(
                "every processed photo has a finished record",
                final.processed,
                env.count("SELECT COUNT(*) FROM photo_record WHERE status IN ('UPLOADED', 'FAILED')"),
            )

            val afterEnd = recorder.rows.dropWhile { it.state.isActive }
            assertEquals("the value does not change after the end: $afterEnd", 1, afterEnd.distinct().size)
            assertEquals("the stored row is final", final, env.runs.findById(runId))
        }
    }

    @Test
    fun it_bat_048_app_start_cleanup_closes_a_run_left_running() {
        runBlocking {
            val staleId = UUID.randomUUID().toString()
            env.runs.insert(BatchRunEntity(runId = staleId, state = RunState.RUNNING, startedAt = System.currentTimeMillis()))

            // MainApplication.cleanUpRuns (private) is what Application.onCreate runs: reconcile, then prune to 50.
            val app = target.applicationContext
            assertTrue("the app under test is MainApplication", app is MainApplication)
            app.javaClass
                .getDeclaredMethod("cleanUpRuns")
                .apply { isAccessible = true }
                .invoke(app)
            val closed = env.awaitTerminal(staleId, CLEANUP_TIMEOUT_MS)

            assertEquals(RunState.FAILED, closed.state)
            assertEquals(ErrorCode.E_UNEXPECTED.code, closed.errorCode)
            assertNotNull(closed.finishedAt)

            // After the cleanup, a new start makes a new run.
            val newId = env.scheduler.enqueue()
            assertFalse("a new run, not the stale one", newId == staleId)
            assertNotNull(env.runs.findById(newId))
            env.awaitTerminal(newId)
        }
    }

    @Test
    fun it_bat_049_released_folder_permission_fails_the_next_run_and_regained_permission_succeeds() {
        runBlocking {
            prepareFolder("p3")
            val saf = SafFolderAccess(target.contentResolver)
            SafGrants.release("p3")
            assertFalse("the permission is gone", saf.hasPersistedPermission(TestDocs.treeUri("p3")))

            val failedId = env.scheduler.enqueue()
            val failed = env.awaitTerminal(failedId)
            assertEquals(RunState.FAILED, failed.state)
            assertEquals(ErrorCode.FOLDER_PERMISSION_LOST.code, failed.errorCode)
            assertNotNull(failed.finishedAt)
            assertEquals("no photo_record is created", 0, env.count("SELECT COUNT(*) FROM photo_record"))

            // The job must be finished in WorkManager too, or enqueue() would return the run that is still closing.
            env.awaitIdle()
            SafGrants.grantAndTake("p3")
            val okId = env.scheduler.enqueue()
            assertFalse("a new run", okId == failedId)
            val ok = env.awaitTerminal(okId)
            assertEquals(RunState.SUCCEEDED, ok.state)
            assertEquals(3, ok.uploaded)
            assertEquals(3, env.count("SELECT COUNT(*) FROM photo_record WHERE status = 'UPLOADED'"))
        }
    }

    @Test
    fun it_bat_050_foreground_notification_appears_while_running_and_disappears_after() {
        runBlocking {
            allowNotifications()
            val manager = target.getSystemService(NotificationManager::class.java)
            assertTrue("notifications are enabled for the app (E if not)", manager.areNotificationsEnabled())
            prepareFolder("p300")
            val runId = env.scheduler.enqueue()
            env.awaitProcessed(runId, min = 1)

            awaitUntil("the notification of channel ${BatchNotifications.CHANNEL_ID}", NOTIFICATION_TIMEOUT_MS) {
                batchNotifications(manager).isNotEmpty()
            }
            val shown = batchNotifications(manager)
            assertEquals("notifications in the channel", 1, shown.size)
            val text =
                shown
                    .single()
                    .extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            // The text up to the counts, in whichever language the device shows (O-06).
            val progressHead = target.getString(R.string.batch_progress, 0, 0).substringBefore("0")
            assertTrue("the text is the progress message (MSG-003): $text", text.startsWith(progressHead))

            cancelAndAwait(runId)
            awaitUntil("the notification to be removed", NOTIFICATION_TIMEOUT_MS) { batchNotifications(manager).isEmpty() }
        }
    }

    private fun batchNotifications(manager: NotificationManager): List<Notification> =
        manager.activeNotifications
            .filter { it.notification.channelId == BatchNotifications.CHANNEL_ID }
            .map { it.notification }

    /** Android 13+ asks for the notification permission at run time; the test grants it like `pm grant`. */
    private fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry
                .getInstrumentation()
                .uiAutomation
                .grantRuntimePermission(target.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private companion object {
        const val CANCEL_TIMEOUT_MS = 30_000L
        const val CANCEL_WITHIN_MS = 5_000L
        const val CLEANUP_TIMEOUT_MS = 15_000L
        const val NOTIFICATION_TIMEOUT_MS = 15_000L
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
