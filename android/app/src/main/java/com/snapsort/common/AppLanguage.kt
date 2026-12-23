package com.snapsort.common

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * The UI language setting (O-06). [AUTO] follows the app's Android locale: the phone's language,
 * or the per-app language chosen in Android 13+ "App languages".
 */
enum class AppLanguage(
    val js: String,
) {
    AUTO("auto"),
    JA("ja"),
    EN("en"),
    ;

    /** The language the UI is shown in: [JA] or [EN], never [AUTO]. */
    fun resolve(device: AppLanguage): AppLanguage = if (this == AUTO) device else this

    /** A context whose resources are in this language (for text built outside the screens). */
    fun localize(context: Context): Context {
        val config = Configuration(context.resources.configuration)
        config.setLocale(Locale.forLanguageTag(if (this == JA) "ja" else "en"))
        return context.createConfigurationContext(config)
    }

    companion object {
        /** The value saved in DataStore and sent by JS; null for anything else. */
        fun fromJs(value: String?): AppLanguage? = entries.firstOrNull { it.js == value }

        /**
         * [JA] if the locale is Japanese, otherwise [EN] (the app has only these two languages).
         * Same rule as `toLanguage` in src/i18n/index.ts: keep the two in step.
         */
        fun of(locale: Locale?): AppLanguage = if (locale?.language == "ja") JA else EN

        /** The language AUTO resolves to: the app's resolved locale, which includes the per-app language. */
        fun device(context: Context): AppLanguage = of(context.resources.configuration.locales[0])
    }
}
