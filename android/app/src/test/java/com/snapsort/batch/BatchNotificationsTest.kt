package com.snapsort.batch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import androidx.work.ForegroundInfo
import com.snapsort.common.AppLanguage
import io.mockk.every
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * docs/tests/unit/batch-notifications.md (UT-BN-001..014).
 * Robolectric with the real values/ and values-ja/ resources. The phone language is set per test
 * to the opposite of the language asked for.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class BatchNotificationsTest {
    @After
    fun tearDown() = unmockkAll()

    private val app: Context get() = ApplicationProvider.getApplicationContext()

    /** The real (Robolectric) manager: where the channel is read back. */
    private val real: NotificationManager get() = app.getSystemService(NotificationManager::class.java)

    private fun phone(tag: String): Context {
        val config = Configuration(app.resources.configuration)
        config.setLocale(Locale.forLanguageTag(tag))
        return app.createConfigurationContext(config)
    }

    /** A context that hands out [manager] (or nothing, when null) as the notification service. */
    private class ManagerContext(
        base: Context,
        private val manager: NotificationManager?,
    ) : ContextWrapper(base) {
        override fun getSystemService(name: String): Any? = if (name == Context.NOTIFICATION_SERVICE) manager else super.getSystemService(name)
    }

    private fun spied(phoneTag: String): Pair<Context, NotificationManager> {
        val spy = spyk(real)
        return ManagerContext(phone(phoneTag), spy) to spy
    }

    private fun ForegroundInfo.extras() = notification.extras

    private fun ForegroundInfo.title() = extras().getCharSequence(Notification.EXTRA_TITLE).toString()

    private fun ForegroundInfo.text() = extras().getCharSequence(Notification.EXTRA_TEXT).toString()

    private fun channelName(manager: NotificationManager = real): String? = manager.getNotificationChannel("batch")?.name?.toString()

    @Test
    fun `UT-BN-001 the notification text is English for EN`() {
        val info = BatchNotifications(phone("ja")).foregroundInfo(3, 10, AppLanguage.EN)
        assertEquals("UT-BN-001 title", "snapsort", info.title())
        assertEquals("UT-BN-001 text", "Classifying photos (3 / 10)", info.text())
        assertEquals("UT-BN-001 progress", 3, info.extras().getInt(Notification.EXTRA_PROGRESS))
        assertEquals("UT-BN-001 max", 10, info.extras().getInt(Notification.EXTRA_PROGRESS_MAX))
        assertFalse("UT-BN-001 indeterminate", info.extras().getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
    }

    @Test
    fun `UT-BN-002 the notification text is Japanese for JA`() {
        val info = BatchNotifications(phone("en")).foregroundInfo(3, 10, AppLanguage.JA)
        assertEquals("UT-BN-002 title", "snapsort", info.title())
        assertEquals("UT-BN-002 text", "写真を分類しています（3 / 10）", info.text())
    }

    @Test
    fun `UT-BN-003 the channel name is English for EN`() {
        assertNull("UT-BN-003 A before", real.getNotificationChannel("batch"))
        BatchNotifications(phone("ja")).foregroundInfo(0, 0, AppLanguage.EN)
        val channel = real.getNotificationChannel("batch")
        assertNotNull("UT-BN-003 A exists", channel)
        assertEquals("UT-BN-003 A id", "batch", channel.id)
        assertEquals("UT-BN-003 A importance", NotificationManager.IMPORTANCE_LOW, channel.importance)
        assertEquals("UT-BN-003 A name", "Batch progress", channel.name.toString())
    }

    @Test
    fun `UT-BN-003 the channel name is Japanese for JA`() {
        assertNull("UT-BN-003 B before", real.getNotificationChannel("batch"))
        BatchNotifications(phone("en")).foregroundInfo(0, 0, AppLanguage.JA)
        val channel = real.getNotificationChannel("batch")
        assertNotNull("UT-BN-003 B exists", channel)
        assertEquals("UT-BN-003 B id", "batch", channel.id)
        assertEquals("UT-BN-003 B importance", NotificationManager.IMPORTANCE_LOW, channel.importance)
        assertEquals("UT-BN-003 B name", "一括処理の進捗", channel.name.toString())
    }

    @Test
    fun `UT-BN-004 progress with an unknown total is indeterminate`() {
        val n = BatchNotifications(phone("fr"))

        val en = n.foregroundInfo(0, 0, AppLanguage.EN)
        assertEquals("UT-BN-004 EN text", "Classifying photos (0 / 0)", en.text())
        assertTrue("UT-BN-004 EN indeterminate", en.extras().getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))

        val ja = n.foregroundInfo(0, 0, AppLanguage.JA)
        assertEquals("UT-BN-004 JA text", "写真を分類しています（0 / 0）", ja.text())
        assertTrue("UT-BN-004 JA indeterminate", ja.extras().getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))

        val full = n.foregroundInfo(10, 10, AppLanguage.EN)
        assertEquals("UT-BN-004 full progress", 10, full.extras().getInt(Notification.EXTRA_PROGRESS))
        assertEquals("UT-BN-004 full max", 10, full.extras().getInt(Notification.EXTRA_PROGRESS_MAX))
        assertFalse("UT-BN-004 full indeterminate", full.extras().getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
    }

    @Test
    fun `UT-BN-005 the notification is ongoing, silent and low-key`() {
        val n = BatchNotifications(phone("fr"))
        for (language in listOf(AppLanguage.EN, AppLanguage.JA)) {
            val info = n.foregroundInfo(3, 10, language)
            val notification = info.notification
            assertTrue("UT-BN-005 $language ongoing", notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
            assertTrue("UT-BN-005 $language only alert once", notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
            assertEquals("UT-BN-005 $language channel", "batch", notification.channelId)
            assertEquals("UT-BN-005 $language icon", android.R.drawable.stat_sys_upload, notification.icon)
            assertEquals("UT-BN-005 $language id", 1001, info.notificationId)
            assertEquals("UT-BN-005 NOTIFICATION_ID", 1001, BatchNotifications.NOTIFICATION_ID)
            assertEquals("UT-BN-005 CHANNEL_ID", "batch", BatchNotifications.CHANNEL_ID)
        }
    }

    @Test
    @Config(sdk = [29])
    fun `UT-BN-006 the foreground service type is data sync on Android 10 and later`() {
        val info = BatchNotifications(phone("ja")).foregroundInfo(1, 2, AppLanguage.EN)
        assertEquals("UT-BN-006 A type", ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, info.foregroundServiceType)
        assertEquals("UT-BN-006 A id", 1001, info.notificationId)
    }

    @Test
    @Config(sdk = [28])
    fun `UT-BN-006 the foreground service type is none before Android 10`() {
        val info = BatchNotifications(phone("ja")).foregroundInfo(1, 2, AppLanguage.EN)
        assertEquals("UT-BN-006 B type", 0, info.foregroundServiceType)
        assertEquals("UT-BN-006 B id", 1001, info.notificationId)
    }

    @Test
    fun `UT-BN-007 the channel is created on the first call`() {
        val (ctx, spy) = spied("ja")
        BatchNotifications(ctx).foregroundInfo(0, 10, AppLanguage.EN)
        verify(exactly = 1) { spy.createNotificationChannel(match<NotificationChannel> { it.id == "batch" }) }
    }

    @Test
    fun `UT-BN-008 the channel is not created again for the same language (EN)`() {
        val (ctx, spy) = spied("ja")
        val n = BatchNotifications(ctx)
        for (i in 1..100) {
            assertEquals("UT-BN-008 A text $i", "Classifying photos ($i / 100)", n.foregroundInfo(i, 100, AppLanguage.EN).text())
        }
        verify(exactly = 1) { spy.createNotificationChannel(any<NotificationChannel>()) }
    }

    @Test
    fun `UT-BN-008 the channel is not created again for the same language (JA)`() {
        val (ctx, spy) = spied("en")
        val n = BatchNotifications(ctx)
        for (i in 1..100) {
            assertEquals("UT-BN-008 B text $i", "写真を分類しています（$i / 100）", n.foregroundInfo(i, 100, AppLanguage.JA).text())
        }
        verify(exactly = 1) { spy.createNotificationChannel(any<NotificationChannel>()) }
    }

    @Test
    fun `UT-BN-009 the channel is created again with the new name when the language changes`() {
        val (ctx, spy) = spied("fr")
        val n = BatchNotifications(ctx)

        assertEquals("UT-BN-009 text 1", "Classifying photos (1 / 10)", n.foregroundInfo(1, 10, AppLanguage.EN).text())
        assertEquals("UT-BN-009 text 2", "写真を分類しています（2 / 10）", n.foregroundInfo(2, 10, AppLanguage.JA).text())
        assertEquals("UT-BN-009 name after 2", "一括処理の進捗", channelName())
        assertEquals("UT-BN-009 text 3", "写真を分類しています（3 / 10）", n.foregroundInfo(3, 10, AppLanguage.JA).text())
        assertEquals("UT-BN-009 text 4", "Classifying photos (4 / 10)", n.foregroundInfo(4, 10, AppLanguage.EN).text())
        assertEquals("UT-BN-009 name after 4", "Batch progress", channelName())

        verify(exactly = 3) { spy.createNotificationChannel(any<NotificationChannel>()) }
        assertEquals("UT-BN-009 one channel", 1, real.notificationChannels.count { it.id == "batch" })
    }

    @Test
    fun `UT-BN-010 renameChannel updates the channel name`() {
        val n = BatchNotifications(phone("fr"))
        n.foregroundInfo(0, 0, AppLanguage.EN)

        n.renameChannel(AppLanguage.JA)
        assertEquals("UT-BN-010 after JA", "一括処理の進捗", channelName())
        assertEquals("UT-BN-010 importance JA", NotificationManager.IMPORTANCE_LOW, real.getNotificationChannel("batch").importance)

        n.renameChannel(AppLanguage.EN)
        assertEquals("UT-BN-010 after EN", "Batch progress", channelName())
        assertEquals("UT-BN-010 importance EN", NotificationManager.IMPORTANCE_LOW, real.getNotificationChannel("batch").importance)
        assertEquals("UT-BN-010 one channel", 1, real.notificationChannels.count { it.id == "batch" })
    }

    @Test
    fun `UT-BN-011 renameChannel creates the channel when it does not exist yet`() {
        assertNull("UT-BN-011 before", real.getNotificationChannel("batch"))
        BatchNotifications(phone("en")).renameChannel(AppLanguage.JA)
        assertEquals("UT-BN-011 name", "一括処理の進捗", channelName())
    }

    @Test
    fun `UT-BN-012 after renameChannel, foregroundInfo with another language still builds its own text`() {
        val n = BatchNotifications(phone("ja"))
        n.renameChannel(AppLanguage.JA)

        val info = n.foregroundInfo(1, 2, AppLanguage.EN)

        assertEquals("UT-BN-012 text", "Classifying photos (1 / 2)", info.text())
        assertEquals("UT-BN-012 name", "Batch progress", channelName())
    }

    @Test
    fun `UT-BN-013 no notification service means no failure`() {
        val n = BatchNotifications(ManagerContext(phone("ja"), null))

        val info = n.foregroundInfo(1, 2, AppLanguage.EN)
        assertEquals("UT-BN-013 text", "Classifying photos (1 / 2)", info.text())

        n.renameChannel(AppLanguage.JA)
        assertNull("UT-BN-013 no channel", real.getNotificationChannel("batch"))
    }

    @Test
    fun `UT-BN-014 the channel failing to be created propagates out of renameChannel`() {
        val (ctx, spy) = spied("ja")
        every { spy.createNotificationChannel(any<NotificationChannel>()) } throws SecurityException("denied")

        assertThrows("UT-BN-014", SecurityException::class.java) {
            BatchNotifications(ctx).renameChannel(AppLanguage.EN)
        }
    }
}
