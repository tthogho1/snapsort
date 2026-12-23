package com.snapsort.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.util.Locale

/** docs/tests/unit/app-language.md, the pure-function cases (UT-AL-001..008). */
class AppLanguageTest {
    @Test
    fun `UT-AL-001 js holds the stored value of each language`() {
        assertEquals("auto", AppLanguage.AUTO.js, "UT-AL-001 AUTO")
        assertEquals("ja", AppLanguage.JA.js, "UT-AL-001 JA")
        assertEquals("en", AppLanguage.EN.js, "UT-AL-001 EN")
        assertEquals(
            listOf(AppLanguage.AUTO, AppLanguage.JA, AppLanguage.EN),
            AppLanguage.entries.toList(),
            "UT-AL-001 entries and order",
        )
    }

    @ParameterizedTest
    @CsvSource("auto,AUTO", "ja,JA", "en,EN")
    fun `UT-AL-002 fromJs returns the language for a known value`(
        value: String,
        expected: AppLanguage,
    ) {
        assertEquals(expected, AppLanguage.fromJs(value), "UT-AL-002 $value")
        for (x in AppLanguage.entries) {
            assertEquals(x, AppLanguage.fromJs(x.js), "UT-AL-002 round trip ${x.name}")
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["fr", "JA", "Auto", "ja-JP", " ja", ""])
    fun `UT-AL-003 fromJs returns null for anything else`(value: String) {
        assertNull(AppLanguage.fromJs(value), "UT-AL-003 '$value'")
    }

    @Test
    fun `UT-AL-004 fromJs returns null for null`() {
        assertNull(AppLanguage.fromJs(null), "UT-AL-004")
    }

    @ParameterizedTest
    @ValueSource(strings = ["ja-JP", "ja", "ja-Jpan-JP"])
    fun `UT-AL-005 of returns JA for Japanese locales`(tag: String) {
        assertEquals(AppLanguage.JA, AppLanguage.of(Locale.forLanguageTag(tag)), "UT-AL-005 $tag")
    }

    @Test
    fun `UT-AL-005 of returns JA for the Locale constants`() {
        assertEquals(AppLanguage.JA, AppLanguage.of(Locale.JAPAN), "UT-AL-005 JAPAN")
        assertEquals(AppLanguage.JA, AppLanguage.of(Locale.forLanguageTag("ja")), "UT-AL-005 ja")
    }

    @Test
    fun `UT-AL-006 of returns EN for every other locale`() {
        val locales =
            listOf(
                Locale.US,
                Locale.ENGLISH,
                Locale.FRANCE,
                Locale.CHINA,
                Locale.forLanguageTag("jv"),
                Locale.ROOT,
            )
        for (l in locales) {
            assertEquals(AppLanguage.EN, AppLanguage.of(l), "UT-AL-006 '$l'")
        }
    }

    @Test
    fun `UT-AL-007 of returns EN for null`() {
        assertEquals(AppLanguage.EN, AppLanguage.of(null), "UT-AL-007")
    }

    @ParameterizedTest
    @CsvSource("AUTO,JA,JA", "AUTO,EN,EN", "JA,JA,JA", "JA,EN,JA", "EN,JA,EN", "EN,EN,EN")
    fun `UT-AL-008 resolve returns the device language for AUTO and itself otherwise`(
        setting: AppLanguage,
        device: AppLanguage,
        expected: AppLanguage,
    ) {
        val resolved = setting.resolve(device)
        assertEquals(expected, resolved, "UT-AL-008 $setting on $device")
        assertEquals(false, resolved == AppLanguage.AUTO, "UT-AL-008 never AUTO")
    }
}
