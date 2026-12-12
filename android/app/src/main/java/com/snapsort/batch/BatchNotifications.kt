package com.snapsort.batch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.ForegroundInfo
import com.snapsort.R

/**
 * Progress notification of the foreground batch (basic-design 4-2, detailed-design 5-3):
 * title "snapsort", text MSG-003. WorkManager removes it when the run ends.
 */
class BatchNotifications(
    private val context: Context,
) {
    fun foregroundInfo(
        processed: Int,
        total: Int,
    ): ForegroundInfo {
        ensureChannel()
        val notification = build(processed, total)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun build(
        processed: Int,
        total: Int,
    ): Notification =
        NotificationCompat
            .Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(context.getString(R.string.batch_title))
            .setContentText(context.getString(R.string.batch_progress, processed, total))
            .setProgress(total, processed, total == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.batch_channel_name), NotificationManager.IMPORTANCE_LOW),
        )
    }

    companion object {
        /** NOTIFICATION_CHANNEL_ID (detailed-design 5-1-1). */
        const val CHANNEL_ID = "batch"
        const val NOTIFICATION_ID = 1001
    }
}
