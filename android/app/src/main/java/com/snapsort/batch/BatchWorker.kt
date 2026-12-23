package com.snapsort.batch

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkInfo
import androidx.work.WorkerParameters
import com.snapsort.common.AppLanguage
import com.snapsort.common.ServiceLocator

/**
 * WorkManager entry of the batch (BAT-01). Runs as a dataSync foreground service so the run
 * continues when the app is left. Always returns success: the outcome lives in `batch_run.state`
 * and WorkManager must not retry by itself (detailed-design 1-2).
 */
class BatchWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    private val notifications = BatchNotifications(applicationContext)
    private val logger = ServiceLocator.logger.forRun(id.toString())

    override suspend fun getForegroundInfo(): ForegroundInfo = notifications.foregroundInfo(0, 0, language())

    /** Read once per run: a change made during the run shows from the next run. */
    private var language: AppLanguage? = null

    /** The UI language the notification is shown in (O-06). */
    private suspend fun language(): AppLanguage =
        language ?: ServiceLocator.settings
            .currentLanguage()
            .resolve(AppLanguage.device(applicationContext))
            .also { language = it }

    override suspend fun doWork(): Result {
        showForeground(0, 0)
        ServiceLocator.batchRunner.run(
            id.toString(),
            object : RunHost {
                override val isStopped: Boolean get() = this@BatchWorker.isStopped

                override val stoppedBySystem: Boolean
                    get() = this@BatchWorker.isStopped && stopReason != WorkInfo.STOP_REASON_CANCELLED_BY_APP

                override suspend fun publish(status: BatchStatus) {
                    setProgress(BatchStatusMapper.toProgress(status))
                    showForeground(status.processed, status.total)
                }
            },
        )
        return Result.success()
    }

    /**
     * Android 12+ refuses to start a foreground service from the background
     * (ForegroundServiceStartNotAllowedException, an IllegalStateException). The run then
     * continues as a normal worker, without the notification.
     */
    private suspend fun showForeground(
        processed: Int,
        total: Int,
    ) {
        try {
            setForeground(notifications.foregroundInfo(processed, total, language()))
        } catch (e: IllegalStateException) {
            logger.w("cannot show the progress notification: ${e.message}")
        }
    }
}
