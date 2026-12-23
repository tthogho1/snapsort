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
import com.snapsort.common.AppLanguage

/**
 * Progress notification of the foreground batch (basic-design 4-2, detailed-design 5-3):
 * title "snapsort", text MSG-003. WorkManager removes it when the run ends. The text and the
 * channel name are in the UI language (O-06): values/ is English, values-ja/ Japanese.
 */
class BatchNotifications(
    private val context: Context,
) {
    /**
     * The localized context of the last language shown. A run updates the notification once per
     * photo: the context and the channel are made again only when the language changes.
     */
    private var localized: Pair<AppLanguage, Context>? = null

    /** [language] is the resolved UI language ([AppLanguage.JA] or [AppLanguage.EN]). */
    fun foregroundInfo(
        processed: Int,
        total: Int,
        language: AppLanguage,
    ): ForegroundInfo {
        val text = localized?.takeIf { it.first == language }?.second
            ?: language.localize(context).also {
                ensureChannel(it)
                localized = language to it
            }
        val notification = build(text, processed, total)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    /** Shows the channel under its name in [language] in the system settings (O-06). */
    fun renameChannel(language: AppLanguage) = ensureChannel(language.localize(context))

    private fun build(
        text: Context,
        processed: Int,
        total: Int,
    ): Notification =
        NotificationCompat
            .Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(text.getString(R.string.batch_title))
            .setContentText(text.getString(R.string.batch_progress, processed, total))
            .setProgress(total, processed, total == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()

    /** Creates the channel, or renames it: creating an existing channel again updates only its name. */
    private fun ensureChannel(text: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, text.getString(R.string.batch_channel_name), NotificationManager.IMPORTANCE_LOW),
        )
    }

    companion object {
        /** NOTIFICATION_CHANNEL_ID (detailed-design 5-1-1). */
        const val CHANNEL_ID = "batch"
        const val NOTIFICATION_ID = 1001
    }
}
