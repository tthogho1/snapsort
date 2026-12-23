# Unit test spec: AppLanguage

- Created: 2026-12-21
- Feature: UI language, O-06 (changes/20261221-ui-language)
- Target: `common/AppLanguage.kt` (`AppLanguage.AUTO` / `JA` / `EN`, `js`, `resolve`, `localize`, `fromJs`, `of`, `device`)
- Input: detailed design 1-9 (UI language), 2-1 / 2-4 (AppLanguage, SnapSortModule), 4-2 (`app_language`), 5-3 ("Languages (O-06)" note: `values/` is English, `values-ja/` is Japanese)
- Language of this spec: English (user decision 2026-12-21). Older specs stay in Japanese.

## 1. Test policy

- Pure functions (`fromJs`, `of`, `resolve`, `js`) run with plain JUnit 5 on the JVM. Functions that need an Android `Context` (`device`, `localize`) run with JUnit 5 + Robolectric (execution method: junit for all cases). No device.
- The device language is set per test with Robolectric qualifiers (`@Config(qualifiers = "ja")`, `"en"`, `"fr"`) or by changing the configuration locales of the application context (`config.setLocales(LocaleList(...))`, then `createConfigurationContext`). The real `values/strings.xml` and `values-ja/strings.xml` are used for `localize` (resources are merged into the unit-test classpath; `isIncludeAndroidResources = true`).
- Strings used as the observable output of `localize`: `R.string.batch_progress` (`"Classifying photos (%1$d / %2$d)"` in `values/`, `"写真を分類しています（%1$d / %2$d）"` in `values-ja/`) and `R.string.batch_channel_name` (`"Batch progress"` / `"一括処理の進捗"`). Expected values are literals, not read from the resource files being tested.
- `AppLanguage.of` is the Kotlin twin of `toLanguage` (src/i18n/index.ts, see i18n.md). The locale inputs below match UT-I18N-001 to 003.
- Out of scope: notification content and channel handling (batch-notifications.md), saving (settings-repository.md), the TurboModule (snap-sort-module.md).

## 2. Test data policy

- Locales: `Locale.JAPAN`, `Locale("ja")`, `Locale.forLanguageTag("ja-Jpan-JP")`, `Locale.US`, `Locale.ENGLISH`, `Locale.FRANCE`, `Locale.CHINA`, `Locale("jv")` (Javanese, the `jav` look-alike), `Locale.ROOT`.
- Every test builds its own context. Nothing is shared and no test depends on another.

## 3. Test cases

## UT-AL-001 js holds the stored value of each language

- **ID**: UT-AL-001
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### Summary

The text saved in DataStore and sent to and from JS.

### Preconditions

- None

### Input

- `AppLanguage.entries`

### Expected result

- `AUTO.js == "auto"`, `JA.js == "ja"`, `EN.js == "en"`
- Exactly three entries, in the order AUTO, JA, EN

## UT-AL-002 fromJs returns the language for a known value

- **ID**: UT-AL-002
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### Summary

All three stored values are read back, and every value of `js` round-trips.

### Preconditions

- None

### Input

- `"auto"` / `"ja"` / `"en"` (`@ParameterizedTest`)

### Expected result

- `AUTO` / `JA` / `EN`
- `fromJs(x.js) == x` for every entry

## UT-AL-003 fromJs returns null for anything else

- **ID**: UT-AL-003
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### Summary

Unknown, differently-cased and empty values are rejected (the caller decides what to do: `saveLanguage` rejects them, the repository reads them as AUTO).

### Preconditions

- None

### Input

- `"fr"` / `"JA"` / `"Auto"` / `"ja-JP"` / `" ja"` / `""`

### Expected result

- All return `null`, no exception

## UT-AL-004 fromJs returns null for null

- **ID**: UT-AL-004
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### Summary

A missing stored value (no `app_language` key yet) is not a language.

### Preconditions

- None

### Input

- `fromJs(null)`

### Expected result

- `null`, no exception

## UT-AL-005 of returns JA for Japanese locales

- **ID**: UT-AL-005
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### Summary

The language part decides; region and script do not matter.

### Preconditions

- None

### Input

- `Locale.JAPAN` / `Locale("ja")` / `Locale.forLanguageTag("ja-Jpan-JP")` (`@ParameterizedTest`)

### Expected result

- All return `JA`

## UT-AL-006 of returns EN for every other locale

- **ID**: UT-AL-006
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### Summary

The app has only two languages: anything not Japanese is English, including a language whose code begins with "ja".

### Preconditions

- None

### Input

- `Locale.US` / `Locale.ENGLISH` / `Locale.FRANCE` / `Locale.CHINA` / `Locale("jv")` / `Locale.ROOT`

### Expected result

- All return `EN` (never `AUTO`)

## UT-AL-007 of returns EN for null

- **ID**: UT-AL-007
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### Summary

A missing locale falls back to English, the same as `toLanguage(null)`.

### Preconditions

- None

### Input

- `AppLanguage.of(null)`

### Expected result

- `EN`, no exception

## UT-AL-008 resolve returns the device language for AUTO and itself otherwise

- **ID**: UT-AL-008
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### Summary

The six combinations of setting and device language (the same table as UT-I18N-005).

### Preconditions

- None

### Input

- (`AUTO`, `JA`) / (`AUTO`, `EN`) / (`JA`, `JA`) / (`JA`, `EN`) / (`EN`, `JA`) / (`EN`, `EN`) (`@ParameterizedTest`)

### Expected result

- `JA` / `EN` / `JA` / `JA` / `EN` / `EN`
- The result is never `AUTO` when the device language is `JA` or `EN`

## UT-AL-009 device follows the app's resolved locale

- **ID**: UT-AL-009
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### Summary

`device(context)` reads `resources.configuration.locales[0]`, which already includes the Android 13+ per-app language.

### Preconditions

- Robolectric application context with qualifiers `ja`, `en`, `fr`, `ja-rJP`, `en-rUS` (each case separately)

### Input

- `AppLanguage.device(context)`

### Expected result

- `JA` / `EN` / `EN` / `JA` / `EN`

## UT-AL-010 device uses the first locale of the list

- **ID**: UT-AL-010
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### Summary

When the configuration has several locales (a per-app language placed before the phone languages), only the first one decides.

### Preconditions

- A configuration context whose locale list is: A: `[ja, en]`; B: `[en, ja]`

### Input

- `AppLanguage.device(contextA)` / `AppLanguage.device(contextB)`

### Expected result

- A: `JA`; B: `EN`

## UT-AL-011 localize gives English text for EN

- **ID**: UT-AL-011
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### Summary

The localized context reads `values/strings.xml` even when the phone is Japanese.

### Preconditions

- Application context with qualifier `ja` (the phone is Japanese)

### Input

- `EN.localize(context).getString(R.string.batch_progress, 3, 10)` and `.getString(R.string.batch_channel_name)`

### Expected result

- `"Classifying photos (3 / 10)"` and `"Batch progress"`

## UT-AL-012 localize gives Japanese text for JA

- **ID**: UT-AL-012
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### Summary

The localized context reads `values-ja/strings.xml` even when the phone is English.

### Preconditions

- Application context with qualifier `en` (the phone is English)

### Input

- `JA.localize(context).getString(R.string.batch_progress, 3, 10)` and `.getString(R.string.batch_channel_name)`

### Expected result

- `"写真を分類しています（3 / 10）"` and `"一括処理の進捗"`

## UT-AL-013 localize does not change the original context

- **ID**: UT-AL-013
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### Summary

`localize` copies the configuration. The app's own context stays in the phone language, so the screens are not affected and a second call gives the same result.

### Preconditions

- Application context with qualifier `en`

### Input

- `JA.localize(context)` twice

### Expected result

- `context.resources.configuration.locales[0].language == "en"` before and after
- Both localized contexts return the same Japanese `batch_channel_name`; they are different `Context` objects, and `AppLanguage.device(localized)` is `JA`

## UT-AL-014 localize with AUTO gives English

- **ID**: UT-AL-014
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### Summary

`AUTO` is not a language to show: callers pass the resolved language. If `AUTO` is passed by mistake, only `JA` is Japanese, so the text is English (no exception).

### Preconditions

- Application context with qualifier `ja`

### Input

- `AUTO.localize(context).getString(R.string.batch_channel_name)`

### Expected result

- `"Batch progress"`, no exception

## UT-AL-015 text that is not translated stays the same in both languages

- **ID**: UT-AL-015
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### Summary

`app_name` and `batch_title` are the same in both languages (`values-ja/` does not translate them), and `values-ja/` defines only what is translated, so Japanese does not fall back to blank text.

### Preconditions

- None

### Input

- `JA.localize(ctx)` and `EN.localize(ctx)`: `getString(R.string.app_name)` and `getString(R.string.batch_title)`

### Expected result

- `"SnapSort"` and `"snapsort"` for both languages
