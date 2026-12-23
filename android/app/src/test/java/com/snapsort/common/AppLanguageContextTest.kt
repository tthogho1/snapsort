package com.snapsort.common

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import com.snapsort.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * docs/tests/unit/app-language.md, the cases that need a Context (UT-AL-009..015).
 * The phone language is set by changing the locales of a configuration context of the application.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AppLanguageContextTest {
    /** An application context whose locale list is [tags] (the first one wins). */
    private fun phone(vararg tags: String): Context {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val config = Configuration(base.resources.configuration)
        config.setLocales(LocaleList(*tags.map { Locale.forLanguageTag(it) }.toTypedArray()))
        return base.createConfigurationContext(config)
    }

    @Test
    fun `UT-AL-009 device follows the app's resolved locale`() {
        val cases = listOf("ja" to AppLanguage.JA, "en" to AppLanguage.EN, "fr" to AppLanguage.EN, "ja-JP" to AppLanguage.JA, "en-US" to AppLanguage.EN)
        for ((tag, expected) in cases) {
            assertEquals("UT-AL-009 $tag", expected, AppLanguage.device(phone(tag)))
        }
    }

    @Test
    fun `UT-AL-010 device uses the first locale of the list`() {
        assertEquals("UT-AL-010 A [ja, en]", AppLanguage.JA, AppLanguage.device(phone("ja", "en")))
        assertEquals("UT-AL-010 B [en, ja]", AppLanguage.EN, AppLanguage.device(phone("en", "ja")))
    }

    @Test
    fun `UT-AL-011 localize gives English text for EN`() {
        val localized = AppLanguage.EN.localize(phone("ja"))
        assertEquals("UT-AL-011 progress", "Classifying photos (3 / 10)", localized.getString(R.string.batch_progress, 3, 10))
        assertEquals("UT-AL-011 channel", "Batch progress", localized.getString(R.string.batch_channel_name))
    }

    @Test
    fun `UT-AL-012 localize gives Japanese text for JA`() {
        val localized = AppLanguage.JA.localize(phone("en"))
        assertEquals("UT-AL-012 progress", "写真を分類しています（3 / 10）", localized.getString(R.string.batch_progress, 3, 10))
        assertEquals("UT-AL-012 channel", "一括処理の進捗", localized.getString(R.string.batch_channel_name))
    }

    @Test
    fun `UT-AL-013 localize does not change the original context`() {
        val context = phone("en")
        assertEquals("UT-AL-013 before", "en", context.resources.configuration.locales[0].language)

        val first = AppLanguage.JA.localize(context)
        val second = AppLanguage.JA.localize(context)

        assertEquals("UT-AL-013 after", "en", context.resources.configuration.locales[0].language)
        assertEquals("UT-AL-013 first", "一括処理の進捗", first.getString(R.string.batch_channel_name))
        assertEquals("UT-AL-013 second", "一括処理の進捗", second.getString(R.string.batch_channel_name))
        assertNotSame("UT-AL-013 different contexts", first, second)
        assertEquals("UT-AL-013 device(localized)", AppLanguage.JA, AppLanguage.device(first))
        assertEquals("UT-AL-013 original text unchanged", "Batch progress", context.getString(R.string.batch_channel_name))
    }

    @Test
    fun `UT-AL-014 localize with AUTO gives English`() {
        val localized = AppLanguage.AUTO.localize(phone("ja"))
        assertEquals("UT-AL-014", "Batch progress", localized.getString(R.string.batch_channel_name))
    }

    @Test
    fun `UT-AL-015 text that is not translated stays the same in both languages`() {
        val ctx = phone("en")
        for (language in listOf(AppLanguage.JA, AppLanguage.EN)) {
            val localized = language.localize(ctx)
            assertEquals("UT-AL-015 app_name $language", "SnapSort", localized.getString(R.string.app_name))
            assertEquals("UT-AL-015 batch_title $language", "snapsort", localized.getString(R.string.batch_title))
        }
    }
}
