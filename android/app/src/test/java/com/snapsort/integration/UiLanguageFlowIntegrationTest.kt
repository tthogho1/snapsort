package com.snapsort.integration

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import androidx.work.ForegroundInfo
import androidx.work.ForegroundUpdater
import androidx.work.testing.TestListenableWorkerBuilder
import com.facebook.react.bridge.JavaOnlyMap
import com.google.common.util.concurrent.ListenableFuture
import com.snapsort.batch.BatchNotifications
import com.snapsort.batch.BatchRunner
import com.snapsort.batch.BatchStatus
import com.snapsort.batch.BatchWorker
import com.snapsort.batch.RunHost
import com.snapsort.common.AppLanguage
import com.snapsort.common.AppLogger
import com.snapsort.common.ServiceLocator
import com.snapsort.data.RunState
import com.snapsort.testutil.IntegrationEnv
import com.snapsort.testutil.IntegrationKit.BUCKET
import com.snapsort.testutil.IntegrationKit.FOLDER
import com.snapsort.testutil.IntegrationKit.POOL
import com.snapsort.testutil.IntegrationKit.PREFIX
import com.snapsort.testutil.IntegrationKit.REGION
import com.snapsort.testutil.ModuleSide
import com.snapsort.testutil.PromiseProbe
import com.snapsort.testutil.asStore
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * docs/tests/integration/ui-language-flow.md (junit cases IT-LANG-027..040).
 * Real: SnapSortModule, SettingsRepository on a temporary DataStore, BatchNotifications, BatchWorker,
 * a Robolectric NotificationManager and the real values/ and values-ja/ resources.
 * Fakes: BatchScheduler.isActive, the BatchRunner (it only publishes progress), the React context.
 * The phone language is a configuration context of the application.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class UiLanguageFlowIntegrationTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val closeables = mutableListOf<AutoCloseable>()

    @After
    fun tearDown() {
        closeables.reversed().forEach { runCatching { it.close() } }
        unmockkAll()
    }

    private val ja = "一括処理の進捗"
    private val en = "Batch progress"
    private val languageKey = stringPreferencesKey("app_language")

    private val app: Context get() = ApplicationProvider.getApplicationContext()
    private val realManager: NotificationManager get() = app.getSystemService(NotificationManager::class.java)

    private fun phone(tag: String): Context {
        val config = Configuration(app.resources.configuration)
        config.setLocale(Locale.forLanguageTag(tag))
        return app.createConfigurationContext(config)
    }

    private fun newEnv(store: DataStore<Preferences>? = null) = IntegrationEnv(tmp.newFolder(), useMockScheduler = true, storeOverride = store).also { closeables += it }

    /** The module over [env], whose React context reads the phone language and notification service of this test. */
    private fun side(
        env: IntegrationEnv,
        phone: Context,
        manager: NotificationManager = realManager,
    ): ModuleSide {
        val side = ModuleSide(env).also { closeables += it }
        every { side.ctx.resources } returns phone.resources
        every { side.ctx.createConfigurationContext(any()) } answers { phone.createConfigurationContext(firstArg()) }
        every { side.ctx.getSystemService(NotificationManager::class.java) } returns manager
        return side
    }

    private fun save(
        side: ModuleSide,
        language: String,
    ): PromiseProbe = PromiseProbe().also { side.module.saveLanguage(language, it.promise) }

    private fun languageSettings(side: ModuleSide): Map<String, Any?> {
        val p = PromiseProbe()
        side.module.getLanguageSettings(p.promise)
        return p.awaitResolved().asStore()
    }

    private fun storedLanguage(env: IntegrationEnv): String? = runBlocking { env.store.data.first() }[languageKey]

    private fun channelName(manager: NotificationManager = realManager): String? = manager.getNotificationChannel("batch")?.name?.toString()

    private fun ForegroundInfo.text() = notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()

    private fun ForegroundInfo.title() = notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()

    private fun settingsInput() =
        JavaOnlyMap.of("awsRegion", REGION, "bucket", BUCKET, "basePrefix", PREFIX, "identityPoolId", POOL, "confidenceThreshold", 0.5)

    // ---- SnapSortModule + SettingsRepository -------------------------------------------------

    @Test
    fun `IT-LANG-027 saveLanguage persists auto, ja and en and getLanguageSettings returns it`() {
        val env = newEnv()
        val side = side(env, phone("ja"))
        for (x in listOf("en", "ja", "auto")) {
            assertEquals("IT-LANG-027 save $x", null, save(side, x).awaitResolved())
            assertEquals("IT-LANG-027 read $x", x, languageSettings(side)["language"])
            assertEquals("IT-LANG-027 key $x", x, storedLanguage(env))
        }
    }

    @Test
    fun `IT-LANG-028 defaults and device language`() {
        for ((tag, expected) in listOf("ja" to "ja", "en" to "en", "fr" to "en", "ja-JP" to "ja")) {
            val env = newEnv()
            val side = side(env, phone(tag))
            val map = languageSettings(side)
            assertEquals("IT-LANG-028 $tag language", "auto", map["language"])
            assertEquals("IT-LANG-028 $tag deviceLanguage", expected, map["deviceLanguage"])
            assertEquals("IT-LANG-028 $tag keys", setOf("language", "deviceLanguage"), map.keys)
        }
    }

    @Test
    fun `IT-LANG-029 the saved language survives reopening the DataStore`() {
        val env = newEnv()
        val side = side(env, phone("en"))
        save(side, "ja").awaitResolved()

        env.reopenStore()

        assertEquals("IT-LANG-029", "ja", languageSettings(side)["language"])
    }

    @Test
    fun `IT-LANG-030 an unknown value is rejected and nothing changes`() {
        val env = newEnv()
        val side = side(env, phone("ja"))
        save(side, "en").awaitResolved()
        assertEquals("IT-LANG-030 channel before", en, channelName())

        for (bad in listOf("xx", "", "EN")) {
            val rejection = save(side, bad).awaitRejected()
            assertEquals("IT-LANG-030 '$bad' code", "E_UNEXPECTED", rejection.code)
            assertEquals("IT-LANG-030 '$bad' language", "en", languageSettings(side)["language"])
            assertEquals("IT-LANG-030 '$bad' channel", en, channelName())
        }
        assertTrue("IT-LANG-030 error log lines", env.logs.at(AppLogger.Level.ERROR).size >= 3)

        // a stored value that the repository would never write reads as auto
        val env2 = newEnv()
        runBlocking { env2.store.edit { it[languageKey] = "xx" } }
        val side2 = side(env2, phone("ja"))
        assertEquals("IT-LANG-030 stored xx", "auto", languageSettings(side2)["language"])
    }

    @Test
    fun `IT-LANG-031 other settings are untouched`() {
        val env = newEnv()
        val side = side(env, phone("en"))
        env.saveCompleteSettings()
        runBlocking { env.settings.saveCognitoIdentityId("ap-northeast-1:guest-1") }
        side.grant(Uri.parse(FOLDER))
        val before = runBlocking { env.settings.current() }

        save(side, "en").awaitResolved()

        assertEquals("IT-LANG-031 step 1", before, runBlocking { env.settings.current() })
        assertEquals("IT-LANG-031 guest", "ap-northeast-1:guest-1", runBlocking { env.settings.current().cognitoIdentityId })

        val saved = PromiseProbe().also { side.module.saveSettings(settingsInput(), it.promise) }
        assertEquals("IT-LANG-031 saveSettings ok", true, saved.awaitResolved().asStore()["ok"])
        assertEquals("IT-LANG-031 language kept", "en", storedLanguage(env))
        assertEquals("IT-LANG-031 guest kept", "ap-northeast-1:guest-1", runBlocking { env.settings.current().cognitoIdentityId })
    }

    @Test
    fun `IT-LANG-032 saveLanguage is accepted while a batch is active`() {
        val env = newEnv()
        val side = side(env, phone("en"))
        env.saveCompleteSettings()
        side.grant(Uri.parse(FOLDER))
        env.schedulerActive.set(true)

        assertEquals("IT-LANG-032 saveLanguage", null, save(side, "ja").awaitResolved())
        assertEquals("IT-LANG-032 saved", "ja", languageSettings(side)["language"])

        val contrast = PromiseProbe().also { side.module.saveSettings(settingsInput(), it.promise) }
        assertEquals("IT-LANG-032 saveSettings", "E_BATCH_RUNNING", contrast.awaitRejected().code)
    }

    // ---- SnapSortModule + BatchNotifications --------------------------------------------------

    @Test
    fun `IT-LANG-033 the channel is renamed to the resolved language`() {
        val cases =
            listOf(
                Triple("ja", "ja", ja),
                Triple("ja", "en", en),
                Triple("ja", "auto", ja),
                Triple("en", "ja", ja),
                Triple("en", "en", en),
                Triple("en", "auto", en),
            )
        for ((device, input, expected) in cases) {
            realManager.deleteNotificationChannel("batch")
            val side = side(newEnv(), phone(device))

            save(side, input).awaitResolved()

            assertEquals("IT-LANG-033 device $device, $input", expected, channelName())
        }
    }

    @Test
    fun `IT-LANG-034 a failing rename is logged and the save still succeeds`() {
        val env = newEnv()
        val spy = spyk(realManager)
        every { spy.createNotificationChannel(any<NotificationChannel>()) } throws SecurityException("denied")
        val side = side(env, phone("en"), spy)

        assertEquals("IT-LANG-034 resolved", null, save(side, "ja").awaitResolved())

        assertEquals("IT-LANG-034 saved", "ja", languageSettings(side)["language"])
        val warnings = env.logs.at(AppLogger.Level.WARN).filter { it.message.contains("could not rename the notification channel") }
        assertEquals("IT-LANG-034 warning", 1, warnings.size)
    }

    @Test
    fun `IT-LANG-035 renaming keeps one channel with the same id and importance`() {
        val side = side(newEnv(), phone("en"))
        for ((input, expected) in listOf("ja" to ja, "en" to en, "ja" to ja)) {
            save(side, input).awaitResolved()
            val channels = realManager.notificationChannels.filter { it.id == "batch" }
            assertEquals("IT-LANG-035 $input count", 1, channels.size)
            assertEquals("IT-LANG-035 $input importance", NotificationManager.IMPORTANCE_LOW, channels[0].importance)
            assertEquals("IT-LANG-035 $input name", expected, channels[0].name.toString())
        }
    }

    @Test
    fun `IT-LANG-036 an unexpected storage failure is E_UNEXPECTED and the Promise settles`() {
        val broken =
            object : DataStore<Preferences> {
                override val data: Flow<Preferences> = flow { throw IOException("broken") }

                override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = throw IOException("broken")
            }
        val env = newEnv(broken)
        val side = side(env, phone("en"))

        val read = PromiseProbe().also { side.module.getLanguageSettings(it.promise) }
        assertEquals("IT-LANG-036 read", "E_UNEXPECTED", read.awaitRejected().code)
        val write = save(side, "en")
        assertEquals("IT-LANG-036 write", "E_UNEXPECTED", write.awaitRejected().code)

        assertEquals("IT-LANG-036 read settled once", 1, read.rejectCalls.get())
        assertEquals("IT-LANG-036 write settled once", 1, write.rejectCalls.get())
        assertEquals("IT-LANG-036 nothing resolved", 0, read.resolveCalls.get() + write.resolveCalls.get())
        assertTrue("IT-LANG-036 error log names the exception", env.logs.at(AppLogger.Level.ERROR).count { it.error is IOException } >= 2)
    }

    // ---- BatchNotifications and BatchWorker ----------------------------------------------------

    @Test
    fun `IT-LANG-037 the notification text follows the language, whatever the device language`() {
        for (device in listOf("en", "ja")) {
            val n = BatchNotifications(phone(device))

            val jaInfo = n.foregroundInfo(3, 10, AppLanguage.JA)
            val enInfo = n.foregroundInfo(3, 10, AppLanguage.EN)
            assertEquals("IT-LANG-037 $device JA text", "写真を分類しています（3 / 10）", jaInfo.text())
            assertEquals("IT-LANG-037 $device EN text", "Classifying photos (3 / 10)", enInfo.text())
            assertEquals("IT-LANG-037 $device JA title", "snapsort", jaInfo.title())
            assertEquals("IT-LANG-037 $device EN title", "snapsort", enInfo.title())
            for (info in listOf(jaInfo, enInfo)) {
                assertEquals("IT-LANG-037 $device progress", 3, info.notification.extras.getInt(Notification.EXTRA_PROGRESS))
                assertEquals("IT-LANG-037 $device max", 10, info.notification.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
                assertFalse("IT-LANG-037 $device determinate", info.notification.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
                assertTrue("IT-LANG-037 $device ongoing", info.notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
                assertTrue("IT-LANG-037 $device only alert once", info.notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
            }

            val unknownTotal = n.foregroundInfo(0, 0, AppLanguage.JA)
            assertTrue("IT-LANG-037 $device indeterminate", unknownTotal.notification.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        }
    }

    /** A ForegroundUpdater that records what the worker shows (the test driver would drop it). */
    private class RecordingUpdater(
        val shown: MutableList<ForegroundInfo>,
    ) : ForegroundUpdater {
        override fun setForegroundAsync(
            context: Context,
            id: UUID,
            foregroundInfo: ForegroundInfo,
        ): ListenableFuture<Void?> {
            shown += foregroundInfo
            return DoneFuture
        }
    }

    private object DoneFuture : ListenableFuture<Void?> {
        override fun addListener(
            listener: Runnable,
            executor: Executor,
        ) = executor.execute(listener)

        override fun cancel(mayInterruptIfRunning: Boolean) = false

        override fun isCancelled() = false

        override fun isDone() = true

        override fun get(): Void? = null

        override fun get(
            timeout: Long,
            unit: TimeUnit,
        ): Void? = null
    }

    private fun status(
        uploaded: Int,
        total: Int,
    ) = BatchStatus("run", RunState.RUNNING, total, uploaded, 0, 0, 0L, null, null)

    /** Replaces the batch runner of the (already stubbed) ServiceLocator with one that only runs [script]. */
    private fun scriptedRunner(script: suspend (RunHost) -> Unit) {
        val runner = mockk<BatchRunner>()
        coEvery { runner.run(any(), any()) } coAnswers {
            script(secondArg())
            status(0, 0)
        }
        every { ServiceLocator.batchRunner } returns runner
    }

    private fun runWorker(
        phone: Context,
        shown: MutableList<ForegroundInfo>,
    ) {
        val worker =
            TestListenableWorkerBuilder<BatchWorker>(phone)
                .setForegroundUpdater(RecordingUpdater(shown))
                .build()
        runBlocking { worker.doWork() }
    }

    @Test
    fun `IT-LANG-038 the notification follows the saved language`() {
        val cases =
            listOf<Triple<String?, String, AppLanguage>>(
                Triple("ja", "en", AppLanguage.JA),
                Triple("en", "ja", AppLanguage.EN),
                Triple("auto", "ja", AppLanguage.JA),
                Triple("auto", "en", AppLanguage.EN),
                Triple(null, "ja", AppLanguage.JA),
            )
        for ((saved, device, language) in cases) {
            val env = newEnv()
            val side = side(env, phone(device))
            if (saved != null) save(side, saved).awaitResolved()
            scriptedRunner { host -> host.publish(status(1, 2)) }
            val shown = CopyOnWriteArrayList<ForegroundInfo>()

            runWorker(phone(device), shown)

            // the first notification of the run, then the progress update: both in the same language
            val progress = if (language == AppLanguage.JA) "写真を分類しています（%d / %d）" else "Classifying photos (%d / %d)"
            assertEquals(
                "IT-LANG-038 saved=$saved device=$device",
                listOf(progress.format(0, 0), progress.format(1, 2)),
                shown.map { it.text() },
            )
        }
    }

    @Test
    fun `IT-LANG-039 the language is read once per run, the next run uses the change`() {
        val env = newEnv()
        val device = phone("en")
        val side = side(env, device)
        save(side, "ja").awaitResolved()

        // run 1: the language is changed in the middle of the run
        scriptedRunner { host ->
            host.publish(status(1, 3))
            save(side, "en").awaitResolved()
            host.publish(status(2, 3))
        }
        val run1 = CopyOnWriteArrayList<ForegroundInfo>()
        runWorker(device, run1)

        val jaTexts = listOf("写真を分類しています（0 / 0）", "写真を分類しています（1 / 3）", "写真を分類しています（2 / 3）")
        assertEquals("IT-LANG-039 run 1 stays Japanese", jaTexts, run1.map { it.text() })
        assertEquals("IT-LANG-039 channel renamed by saveLanguage", en, channelName())

        // run 2: a new worker reads the new language
        scriptedRunner { host -> host.publish(status(1, 3)) }
        val run2 = CopyOnWriteArrayList<ForegroundInfo>()
        runWorker(device, run2)

        assertEquals(
            "IT-LANG-039 run 2 is English",
            listOf("Classifying photos (0 / 0)", "Classifying photos (1 / 3)"),
            run2.map { it.text() },
        )
    }

    @Test
    fun `IT-LANG-040 the channel is created again only when the language changes`() {
        val spy = spyk(realManager)
        val ctx = object : android.content.ContextWrapper(phone("fr")) {
            override fun getSystemService(name: String): Any? = if (name == Context.NOTIFICATION_SERVICE) spy else super.getSystemService(name)
        }
        val n = BatchNotifications(ctx)
        val expected = mapOf(AppLanguage.JA to "写真を分類しています（%d / 9）", AppLanguage.EN to "Classifying photos (%d / 9)")

        val sequence = listOf(AppLanguage.JA, AppLanguage.JA, AppLanguage.JA, AppLanguage.EN, AppLanguage.EN, AppLanguage.JA)
        sequence.forEachIndexed { i, language ->
            assertEquals("IT-LANG-040 call $i", expected.getValue(language).format(i + 1), n.foregroundInfo(i + 1, 9, language).text())
        }

        verify(exactly = 3) { spy.createNotificationChannel(any<NotificationChannel>()) }
    }
}
