package com.snapsort.batch

import android.Manifest
import android.app.LocaleManager
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import android.os.LocaleList
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.snapsort.R
import com.snapsort.common.AppLanguage
import com.snapsort.common.ServiceLocator
import com.snapsort.testutil.BatchFlowEnv
import com.snapsort.testutil.SafGrants
import com.snapsort.testutil.TestSupport
import com.snapsort.testutil.awaitUntil
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 結合テスト: UI 言語フロー（docs/tests/integration/ui-language-flow.md の android-instrumented: IT-LANG-041..043）。
 * 実 WorkManager・実 Room・実モデル・実 NotificationManager を使い、S3 送信だけをフェイクにする（BatchFlowEnv）。
 * 保存言語は実 SettingsRepository（ServiceLocator.settings）に保存する。
 * 関数名は API 29 以下の DEX 制約を避けるため snake_case（先頭がケース ID）。
 */
@RunWith(AndroidJUnit4::class)
class UiLanguageFlowInstrumentedTest {
    private val env = BatchFlowEnv()
    private val target get() = TestSupport.target

    /** The per-app language before the test, put back by [tearDown] (only set when the test changed it). */
    private var savedAppLocales: LocaleList? = null

    @Before
    fun setUp() {
        env.setUp() // also clears the settings, so the saved language is back to auto
    }

    @After
    fun tearDown() {
        try {
            savedAppLocales?.let { localeManager().applicationLocales = it }
            savedAppLocales = null
            runBlocking { ServiceLocator.settings.saveLanguage(AppLanguage.AUTO) }
        } finally {
            env.tearDown()
        }
    }

    // ---- helpers ----

    private suspend fun prepareFolder(root: String) {
        SafGrants.stage(root)
        env.saveSettings(root)
        SafGrants.grantAndTake(root)
    }

    private fun localeManager(): LocaleManager = target.getSystemService(LocaleManager::class.java)

    /** Android 13+ per-app language (the same thing as `cmd locale set-app-locales`). */
    private fun setAppLocale(tag: String) {
        val manager = localeManager()
        if (savedAppLocales == null) savedAppLocales = manager.applicationLocales
        manager.applicationLocales = LocaleList.forLanguageTags(tag)
        assertEquals("the app locale is $tag", "ja", manager.applicationLocales[0].language)
    }

    private fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry
                .getInstrumentation()
                .uiAutomation
                .grantRuntimePermission(target.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun batchNotifications(manager: NotificationManager): List<Notification> =
        manager.activeNotifications
            .filter { it.notification.channelId == BatchNotifications.CHANNEL_ID }
            .map { it.notification }

    /**
     * The same steps as `SnapSortModule.saveLanguage` (the module needs a React context; its Promise
     * result needs React's native library): save the value, then rename the real channel.
     */
    private suspend fun saveLanguage(language: AppLanguage) {
        ServiceLocator.settings.saveLanguage(language)
        BatchNotifications(target).renameChannel(language.resolve(AppLanguage.device(target)))
    }

    /** Starts a real batch run, waits for its notification and returns (title, text); the run is cancelled and the notification removed. */
    private suspend fun runAndReadNotification(): Pair<String, String> {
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
        val extras = shown.single().extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()

        env.scheduler.cancel()
        env.awaitTerminal(runId, CANCEL_TIMEOUT_MS)
        awaitUntil("the notification to be removed", NOTIFICATION_TIMEOUT_MS) { batchNotifications(manager).isEmpty() }
        return title to text
    }

    // ---- IT-LANG-041 ----

    @Test
    fun it_lang_041_real_run_with_ja_saved_shows_the_japanese_progress_text() {
        runBlocking {
            saveLanguage(AppLanguage.JA)
            val (title, text) = runAndReadNotification()

            assertTrue("the text is the Japanese progress message: $text", text.startsWith("写真を分類しています（"))
            assertEquals("the title is not translated", AppLanguage.JA.localize(target).getString(R.string.batch_title), title)
        }
    }

    // ---- IT-LANG-042 ----

    @Test
    fun it_lang_042_real_run_with_en_saved_shows_the_english_text_even_when_the_app_locale_is_japanese() {
        assumeTrue("per-app language needs Android 13 (API 33)", Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        runBlocking {
            setAppLocale("ja-JP")
            saveLanguage(AppLanguage.EN)
            val (_, text) = runAndReadNotification()

            assertTrue("the text is the English progress message: $text", text.startsWith("Classifying photos ("))
            assertFalse("the text is not Japanese: $text", text.startsWith("写真を分類しています"))
        }
    }

    // ---- IT-LANG-043 ----

    @Test
    fun it_lang_043_real_channel_has_the_name_of_the_saved_language() {
        runBlocking {
            val manager = target.getSystemService(NotificationManager::class.java)
            fun channelName(): String {
                val channel = manager.getNotificationChannel(BatchNotifications.CHANNEL_ID)
                assertNotNull("the channel ${BatchNotifications.CHANNEL_ID} exists", channel)
                assertEquals(
                    "one channel only",
                    1,
                    manager.notificationChannels.count { it.id == BatchNotifications.CHANNEL_ID },
                )
                return channel.name.toString()
            }

            saveLanguage(AppLanguage.JA)
            assertEquals("after ja", "一括処理の進捗", channelName())

            saveLanguage(AppLanguage.EN)
            assertEquals("after en", "Batch progress", channelName())
        }
    }

    private companion object {
        const val CANCEL_TIMEOUT_MS = 30_000L
        const val NOTIFICATION_TIMEOUT_MS = 15_000L
    }
}
