# Integration test specification: UI language flow (App start / Settings → LanguageProvider → SnapSortModule → SettingsRepository → BatchNotifications)

- Created: 2026-12-21
- Feature: O-06 UI language (`changes/20261221-ui-language/tasklist.md` T1–T10)
- Input design documents: `docs/specs/basic-design.md` (AF-11, SCR-03 Language row and "Language change" behaviour, 3-1 `getLanguageSettings` / `saveLanguage`, 4-2 notification language, 6-3 `app_language`), `docs/specs/detailed-design.md` (1-9, 5-3 message list)
- Case ID prefix: `IT-LANG-`
- Language of this document: English (user decision, 2026-12-21). Message IDs (MSG-xxx) are used instead of quoting text where the text is not the point; the expected text of each language is in `src/i18n/ja.ts` / `src/i18n/en.ts`.

## 1. Test policy

- Integration points:
  1. `App` → `LanguageProvider` → `getLanguageSettings()` (TurboModule): the start-up contract (`{language, deviceLanguage}`), "nothing is drawn until it answers", the fallback when it fails.
  2. `SettingsScreen` language row → `useI18n().setLanguage` → `saveLanguage()`: immediate switch of every screen (RootTabs labels, Home, Camera, Settings, label picker, toasts, run summary), the save queue, the revert + MSG-035 on failure.
  3. `SnapSortModule` ⇔ `SettingsRepository` (DataStore `app_language`) ⇔ `AppLanguage.device()`: persistence, resolution of Auto, validation of the value.
  4. `SnapSortModule.saveLanguage` ⇔ `BatchNotifications.renameChannel` and `BatchWorker` ⇔ `SettingsRepository` ⇔ `BatchNotifications.foregroundInfo`: the notification text and the channel name follow the language.
- Already covered by unit tests, not repeated here: the content of each message table (key parity is a compile-time type check), `resolveLanguage` / `toLanguage` / `toSetting` truth tables, `AppLanguage.of` / `fromJs` / `resolve`. Here the focus is "does the choice reach every screen", "does the saved value reach the notification", and "is nothing half-applied when a save fails".
- Execution methods:
  - `jest`: the real `App` (`LanguageProvider` + `NavigationContainer` + `RootTabs`) with the mocked TurboModule (`src/test/mockSnapSort.ts`; defaults `language: 'auto'`, `deviceLanguage: 'ja'`). Each case sets `getLanguageSettings` explicitly.
  - `junit`: Robolectric; real `SnapSortModule`, real `SettingsRepository` on a temporary DataStore, real `BatchNotifications` with a real (Robolectric) `NotificationManager`; the system locale is set per case with Robolectric's qualifiers.
  - `android-instrumented`: a real device/emulator; a real batch run and the real notification (existing pattern: `BatchFlowInstrumentedTest`, `IT-BAT-050`).
  - `manual`: Android 13+ "App languages" and the system notification-channel settings screen.
- Out of scope (other flows): the content of the settings form, S3 sending, folder selection (`settings-flow.md`); batch progress logic (`batch-flow.md`); auto-capture (`auto-capture-flow.md`). They are touched here only to show that the language reaches them.

## 2. Scope

| Category | Content |
| --- | --- |
| In scope | Start-up resolution (setting × device language), immediate switch on every screen, radio options and checked state, Auto label, save queue and revert (MSG-035), persistence across restart, language switch while a batch is running, native error / validation error / run summary text in the current language, `getLanguageSettings` / `saveLanguage` in the module, `app_language` in DataStore, notification text and channel name |
| Out of scope (unit tests) | Message table contents, resolution helper truth tables, `AppLanguage` helpers, key names |
| Out of scope (other flows) | Settings form validation rules, batch execution, upload, camera preview |
| Carried over | Total-test (system) view of "switch language and use the whole app"; Maestro flows pin the app to Japanese (`set-app-locale.sh`) and are not language tests |

## 3. Test environment

- jest: Jest (preset `react-native`) + React Native Testing Library. The `src/native/snapSort` wrapper is mocked; `onBatchProgress` can emit events from the test. Render `App` with the real `LanguageProvider`. Waiting is `waitFor` / `findBy*`; the locale of the JS runtime (`runtimeLanguage()`) is stubbed for the fallback case. No device needed.
- junit: JUnit 5 + Robolectric + MockK. A temporary-file DataStore; `ReactApplicationContext` built from the Robolectric `Context`; Promise spy. The device language is set with the Robolectric `@Config(qualifiers = "ja")` / `"en"` / `"fr"`; the notification is read from Robolectric's `ShadowNotificationManager`. `./gradlew testDebugUnitTest`.
- android-instrumented: emulator `snapsort_api35`, the existing test model/images of `BatchFlowInstrumentedTest`; the language is saved through the real module (or the repository) before the run, and the notification is read from `NotificationManager.activeNotifications`. `./gradlew connectedDebugAndroidTest`.
- manual: debug APK on `snapsort_api35` (Android 13+ for per-app language).
- No fixed sleeps: `waitFor` in jest, Promise completion with a timeout in junit, `awaitUntil` in instrumented.

## 4. Test data

| Data | Content |
| --- | --- |
| Start-up combinations | (setting, device) = (auto, ja), (auto, en), (en, ja), (ja, en), (ja, ja), (en, en) |
| Unusual values | `deviceLanguage` other than ja/en (e.g. `fr`) → English; setting other than auto/ja/en (e.g. `xx`) → Auto; in Kotlin an unknown stored string reads as `auto`, and `saveLanguage("xx")` is rejected |
| Notification counts | `processed=3`, `total=10` (non-trivial numbers so the placeholders are visible) |
| Expected notification text | Japanese: `values-ja/strings.xml` `batch_progress` / `batch_channel_name`; English: `values/strings.xml` (never hard-coded in the case; read from the resources) |
| Clean-up | jest: reset mocks each case. junit: new temp DataStore, new `NotificationManager` state per case. instrumented: reset the saved language to `auto` and remove the notification after each case. manual: `adb shell pm clear com.snapsort`, reset the per-app language |
| Personal data | None |

## 5. Test case list

| ID | Viewpoint | Execution | Content |
| --- | --- | --- | --- |
| IT-LANG-001 | Normal scenario | jest | setting Auto, device en: tabs, Home, Camera and Settings all in English |
| IT-LANG-002 | Normal scenario | jest | setting Auto, device ja: tabs, Home, Camera and Settings all in Japanese |
| IT-LANG-003 | Setting difference | jest | saved `en` on a Japanese device: English; saved `ja` on an English device: Japanese |
| IT-LANG-004 | State transition | jest | nothing is drawn until `getLanguageSettings` answers (no flash of the wrong language) |
| IT-LANG-005 | External failure | jest | `getLanguageSettings` rejects: the app still starts, Auto, language taken from the JS runtime locale |
| IT-LANG-006 | Data format | jest | an unknown device language is shown as English; an unknown saved value is treated as Auto |
| IT-LANG-007 | Screen-API | jest | choosing English on a Japanese device switches the tab labels and every screen at once, and calls `saveLanguage('en')` once |
| IT-LANG-008 | Screen-API | jest | choosing 日本語 on an English device switches everything to Japanese and calls `saveLanguage('ja')` |
| IT-LANG-009 | Screen-API | jest | choosing Auto follows the device language and calls `saveLanguage('auto')` |
| IT-LANG-010 | Data format | jest | the Auto option shows "Auto (device: …)" / "自動（端末の言語: …）" with the device language written in its own language |
| IT-LANG-011 | State transition | jest | the radio options show the checked state, only one is checked, and it follows the choice |
| IT-LANG-012 | Idempotency | jest | tapping the already-selected option does not call `saveLanguage` |
| IT-LANG-013 | Screen-API | jest | the Language row is independent of the form: no Save button needed, and `saveSettings` is not called |
| IT-LANG-014 | State transition | jest | a language change keeps unsaved form input on the Settings screen |
| IT-LANG-015 | External failure | jest | a rejected `saveLanguage` reverts the choice to the last saved one and shows MSG-035 in the language shown when the option was tapped |
| IT-LANG-016 | External failure | jest | the revert goes back to the last value saved, not to the value at start-up |
| IT-LANG-017 | Exclusion | jest | quick consecutive choices are saved one after another in the order chosen |
| IT-LANG-018 | Exclusion | jest | an older save that fails does not undo a newer choice |
| IT-LANG-019 | Exclusion | jest | the language can be changed while a batch is running, and the running progress panel switches language |
| IT-LANG-020 | Multi-function | jest | validation errors of the Settings form (MSG-040…047) and the form labels appear in the current language |
| IT-LANG-021 | Multi-function | jest | native errors (MSG-031 busy, MSG-033, MSG-034, MSG-099) and toasts appear in the current language, and change when the language changes |
| IT-LANG-022 | Multi-function | jest | run results (last run summary, completed / stopped messages, processed counts) appear in the current language |
| IT-LANG-023 | Multi-function | jest | Camera screen: permission prompt, auto-capture controls, label picker and saved-photo toasts follow the language |
| IT-LANG-024 | Multi-function | jest | Home guidance (MSG-001) and the model information section follow the language |
| IT-LANG-025 | Re-processing | jest | after a restart (App re-mounted) the saved language is read again and applied |
| IT-LANG-026 | Screen-API | jest | the language switch while on another tab applies to all tabs, including those not visited yet |
| IT-LANG-027 | API-DB | junit | `saveLanguage` persists `auto` / `ja` / `en` and `getLanguageSettings` returns it |
| IT-LANG-028 | Data format | junit | `getLanguageSettings` returns the default `auto` and `deviceLanguage` from the app's Android locale (ja, en, other → en) |
| IT-LANG-029 | Re-processing | junit | the saved language survives reopening the DataStore |
| IT-LANG-030 | Validation | junit | an unknown value is rejected with `E_UNEXPECTED`; the saved language and the channel name do not change; an unknown stored value reads as `auto` |
| IT-LANG-031 | Multi-table | junit | `saveLanguage` does not change other settings (S3 settings, folder, threshold, guest ID) |
| IT-LANG-032 | Exclusion | junit | `saveLanguage` is accepted while a batch is active (no `E_BATCH_RUNNING`) |
| IT-LANG-033 | API-external service | junit | `saveLanguage` renames the notification channel to the resolved language's name (ja, en, and Auto on ja / en device) |
| IT-LANG-034 | Partial failure | junit | a failing channel rename is logged (W) and the save still succeeds |
| IT-LANG-035 | API-external service | junit | renaming keeps the channel id and importance; no duplicate channel |
| IT-LANG-036 | Failure | junit | an unexpected failure of `getLanguageSettings` / `saveLanguage` is `E_UNEXPECTED` and the Promise settles |
| IT-LANG-037 | Data format | junit | `BatchNotifications.foregroundInfo` built with ja / en gives the language's progress text with the numbers, the same title and the same progress bar |
| IT-LANG-038 | Cross-component | junit | a worker-style notification built from the saved language (ja / en / Auto on a ja / en device) shows that language |
| IT-LANG-039 | State transition | junit | the language is read once per run: a change during a run does not change that run's notification; the next run uses it |
| IT-LANG-040 | State transition | junit | when the language differs from the last one used, the localized context and channel are made again; when the same, they are reused |
| IT-LANG-041 | Cross-component | android-instrumented | with `ja` saved, a real batch run shows the Japanese progress text |
| IT-LANG-042 | Cross-component | android-instrumented | with `en` saved, a real batch run shows the English progress text |
| IT-LANG-043 | API-external service | android-instrumented | after `saveLanguage`, the real channel in the system has the name of that language |
| IT-LANG-044 | State transition | manual | Android 13+ per-app language changes Auto, and the activity is recreated |
| IT-LANG-045 | Normal scenario | manual | system notification-channel settings screen shows the channel name in the chosen language |

---

## IT-LANG-001 Start with Auto on an English device

- **ID**: IT-LANG-001
- **観点**: Normal scenario
- **実行手段**: jest
- **理由**: -

### 概要
With the setting Auto, the whole UI is in the device language (English).
### 前提条件
- `getLanguageSettings` resolves `{language: 'auto', deviceLanguage: 'en'}`. Settings saved and complete.
### 入力
- Start the app; visit the Home, Camera and Settings tabs.
### 手順
1. Render `App` and wait for the first screen.
2. Read the tab labels and the Home screen.
3. Open the Camera tab, then the Settings tab.
### 期待結果
- Tab labels are English (Home / Camera / Settings).
- Home shows English text (target folder label, start button); Camera shows English controls; Settings shows English section titles and button labels.
- No Japanese text is on any screen (apart from the option name 日本語 in the language row).

## IT-LANG-002 Start with Auto on a Japanese device

- **ID**: IT-LANG-002
- **観点**: Normal scenario
- **実行手段**: jest
- **理由**: -

### 概要
Same as IT-LANG-001 for a Japanese device.
### 前提条件
- `getLanguageSettings` resolves `{language: 'auto', deviceLanguage: 'ja'}` (the mock default).
### 入力
- Start the app; visit all three tabs.
### 手順
1. Render `App`; read tab labels, Home, Camera, Settings.
### 期待結果
- Tab labels ホーム / カメラ / 設定; screens in Japanese.
- No English UI text is left (apart from proper nouns such as S3, AWS, the option name "English", YOLO labels).

## IT-LANG-003 Saved language wins over the device language

- **ID**: IT-LANG-003
- **観点**: Setting difference
- **実行手段**: jest
- **理由**: -

### 概要
An explicit setting is used whatever the device language is.
### 前提条件
- (a) `{language: 'en', deviceLanguage: 'ja'}`; (b) `{language: 'ja', deviceLanguage: 'en'}`.
### 入力
- Start the app twice (one per condition).
### 手順
1. Render with (a); read tab labels and Home.
2. Unmount; render with (b); read them again.
### 期待結果
- (a) English everywhere. (b) Japanese everywhere.
- On the Settings screen the chosen option is checked, and the Auto option still names the device language (Japanese in (a), English in (b)).

## IT-LANG-004 No flash of the wrong language

- **ID**: IT-LANG-004
- **観点**: State transition
- **実行手段**: jest
- **理由**: -

### 概要
`LanguageProvider` draws nothing until the language is known (detailed-design 1-9).
### 前提条件
- `getLanguageSettings` returns a Promise that the test resolves later with `{language: 'en', deviceLanguage: 'ja'}`.
### 入力
- Start the app, then resolve.
### 手順
1. Render `App`; do not resolve; query for any tab label.
2. Resolve the Promise; wait.
### 期待結果
- Before the answer: no tab label and no screen text of either language is rendered; `getLanguageSettings` is called exactly once.
- After: the first thing drawn is in English; Japanese text was never rendered.

## IT-LANG-005 `getLanguageSettings` fails

- **ID**: IT-LANG-005
- **観点**: External failure
- **実行手段**: jest
- **理由**: -

### 概要
A failed start-up read must not leave a blank app.
### 前提条件
- `getLanguageSettings` rejects (`E_UNEXPECTED`). The JS runtime locale is stubbed to (a) ja-JP, (b) en-US.
### 入力
- Start the app under (a) and (b).
### 手順
1. Render `App` under each stub; wait for the first screen.
2. Open Settings.
### 期待結果
- The app is drawn (not blank); (a) is Japanese, (b) is English.
- The Language row shows Auto checked. No unhandled exception, no `console.error`.

## IT-LANG-006 Unknown values from the native side

- **ID**: IT-LANG-006
- **観点**: Data format
- **実行手段**: jest
- **理由**: -

### 概要
Values outside the contract are mapped safely (ja/en only; anything else is English; unknown setting is Auto).
### 前提条件
- (a) `{language: 'auto', deviceLanguage: 'fr'}`; (b) `{language: 'xx', deviceLanguage: 'ja'}`.
### 入力
- Start the app under each.
### 手順
1. Render under (a), read Home. Render under (b), read Home and the Language row.
### 期待結果
- (a) English. (b) Japanese (Auto → device) with Auto checked.

## IT-LANG-007 Choose English on a Japanese device

- **ID**: IT-LANG-007
- **観点**: Screen-API
- **実行手段**: jest
- **理由**: -

### 概要
The main acceptance case: the choice applies at once to every screen and is saved.
### 前提条件
- `{language: 'auto', deviceLanguage: 'ja'}`; `saveLanguage` resolves.
### 入力
- Settings tab → tap the "English" option.
### 手順
1. Open the Settings tab (Japanese). Tap English.
2. Without any restart or reload, read the tab labels, the Settings screen, then visit Home and Camera.
### 期待結果
- Right after the tap, tab labels and the Settings screen are English; Home and Camera are English when visited.
- `saveLanguage` is called once with `'en'`. The `getLanguageSettings` call count is still 1 (no re-read).
- English is checked in the radio group.

## IT-LANG-008 Choose 日本語 on an English device

- **ID**: IT-LANG-008
- **観点**: Screen-API
- **実行手段**: jest
- **理由**: -

### 概要
The reverse direction.
### 前提条件
- `{language: 'auto', deviceLanguage: 'en'}`.
### 入力
- Tap "日本語".
### 手順
1. Open Settings; tap 日本語; read the tab labels, Settings, Home, Camera.
### 期待結果
- Everything is Japanese at once; `saveLanguage('ja')` is called once; 日本語 is checked.

## IT-LANG-009 Choose Auto

- **ID**: IT-LANG-009
- **観点**: Screen-API
- **実行手段**: jest
- **理由**: -

### 概要
Going back to Auto follows the device language again.
### 前提条件
- `{language: 'en', deviceLanguage: 'ja'}`.
### 入力
- Tap the Auto option.
### 手順
1. Open Settings (English). Tap "Auto (device: 日本語)".
### 期待結果
- The UI switches to Japanese (the device language). `saveLanguage('auto')` is called once. Auto is checked.
- With device `en` (repeat): the UI stays English and Auto is checked; `saveLanguage('auto')` is still called.

## IT-LANG-010 Auto label

- **ID**: IT-LANG-010
- **観点**: Data format
- **実行手段**: jest
- **理由**: -

### 概要
The Auto option names what it resolves to; every language name is written in its own language.
### 前提条件
- Four combinations of (UI language ja / en) × (device ja / en), e.g. setting `ja` or `en` explicitly.
### 入力
- Open Settings.
### 手順
1. Read the three option labels in each combination.
### 期待結果
- Options are "日本語" and "English" in every UI language.
- The Auto label is `Auto (device: 日本語)` / `Auto (device: English)` in English UI, and `自動（端末の言語: 日本語）` / `自動（端末の言語: English）` in Japanese UI.

## IT-LANG-011 Radio options and checked state

- **ID**: IT-LANG-011
- **観点**: State transition
- **実行手段**: jest
- **理由**: -

### 概要
The three options are a radio group and expose which one is chosen.
### 前提条件
- `{language: 'auto', deviceLanguage: 'ja'}`.
### 入力
- Tap each option in turn.
### 手順
1. Read the radio group and the checked state of the three options.
2. Tap English, then 日本語, then Auto; read the state after each.
### 期待結果
- The group has three radio options; exactly one is checked at any time.
- Initially Auto; after each tap, the tapped one is checked and the others are not.

## IT-LANG-012 Selected option tapped again

- **ID**: IT-LANG-012
- **観点**: Idempotency
- **実行手段**: jest
- **理由**: -

### 概要
Tapping the current choice is a no-op.
### 前提条件
- `{language: 'en', deviceLanguage: 'ja'}`.
### 入力
- Tap English.
### 手順
1. Open Settings; tap the checked option twice.
### 期待結果
- `saveLanguage` is not called; no toast; the screen does not change.

## IT-LANG-013 Independent of the form Save

- **ID**: IT-LANG-013
- **観点**: Screen-API
- **実行手段**: jest
- **理由**: -

### 概要
The language is applied and saved by the tap alone; Save belongs to the S3 / folder / threshold form.
### 前提条件
- Saved settings; `saveSettings` and `saveLanguage` are call-recording mocks.
### 入力
- Tap a language option; then press Save.
### 手順
1. Tap English. Check the calls.
2. Press Save. Check the calls.
### 期待結果
- After step 1: `saveLanguage('en')` called once; `saveSettings` not called; no "Settings saved" toast.
- After step 2: `saveSettings` is called without any language field; `saveLanguage` is not called again.

## IT-LANG-014 Unsaved form input survives a language change

- **ID**: IT-LANG-014
- **観点**: State transition
- **実行手段**: jest
- **理由**: -

### 概要
Switching the language re-draws text only; edits in progress stay.
### 前提条件
- Saved settings (bucket `snapsort-test`).
### 入力
- Edit the bucket to `edited-bucket` and the threshold; then change the language; show a field error first (Save with an invalid value).
### 手順
1. Edit the fields; cause one field error.
2. Tap another language.
### 期待結果
- Field values stay as edited; the field error is still shown, now in the new language; "test connection" stays disabled for unsaved edits (note in the new language).

## IT-LANG-015 Save rejected: revert and MSG-035

- **ID**: IT-LANG-015
- **観点**: External failure
- **実行手段**: jest
- **理由**: -

### 概要
If the device cannot save, the screen goes back to the last saved choice and says so.
### 前提条件
- `{language: 'ja', deviceLanguage: 'ja'}`; `saveLanguage` rejects.
### 入力
- Tap English.
### 手順
1. Open Settings (Japanese). Tap English.
2. Wait for the rejection to be handled.
### 期待結果
- The screen goes back to Japanese and 日本語 is checked.
- An error toast with MSG-035 is shown in the language that was shown when the option was tapped (Japanese: 表示言語を保存できませんでした).
- Repeat starting from English tapping 日本語: the toast is the English MSG-035 ("Could not save the language").
- The app does not crash and the options can be tapped again.

## IT-LANG-016 Revert goes to the last saved value

- **ID**: IT-LANG-016
- **観点**: External failure
- **実行手段**: jest
- **理由**: -

### 概要
After one successful change, a later failure goes back to that value, not to the start-up value.
### 前提条件
- Start `{language: 'ja', deviceLanguage: 'ja'}`; the first `saveLanguage` resolves, the second rejects.
### 入力
- Tap English (saved), then Auto (fails).
### 手順
1. Tap English; wait. Tap Auto; wait.
### 期待結果
- After the failure: English (the last saved) is shown and checked, not Japanese. MSG-035 is shown in English.

## IT-LANG-017 Saves keep the order chosen

- **ID**: IT-LANG-017
- **観点**: Exclusion
- **実行手段**: jest
- **理由**: -

### 概要
Quick choices are not saved out of order (detailed-design 1-9).
### 前提条件
- `saveLanguage` returns externally controlled Promises, recording the call order.
### 入力
- Tap English, then 日本語 before the first save finishes.
### 手順
1. Tap English; tap 日本語.
2. Check which calls were made. Resolve the first Promise; check again; resolve the second.
### 期待結果
- The screen shows Japanese immediately after the second tap.
- `saveLanguage('ja')` is called only after the first save has finished; calls are in the order `'en'`, `'ja'`.
- The final screen is Japanese; no revert.

## IT-LANG-018 An older failure does not undo a newer choice

- **ID**: IT-LANG-018
- **観点**: Exclusion
- **実行手段**: jest
- **理由**: -

### 概要
Only the latest choice's failure reverts the screen.
### 前提条件
- Start `ja`; first `saveLanguage('en')` rejects (late), second `saveLanguage('auto')` resolves.
### 入力
- Tap English, then Auto, then let the first save fail.
### 手順
1. Tap English, tap Auto (both before any save ends).
2. Reject the first; resolve the second.
### 期待結果
- The screen stays on Auto (the newer choice) and Auto is checked. No revert to the first choice or to the start-up value.
- No MSG-035 toast is shown for the first failure: a save already replaced by a newer choice is not reported (`setLanguage` resolves `true` for it; detailed-design 1-9).

## IT-LANG-019 Language change during a running batch

- **ID**: IT-LANG-019
- **観点**: Exclusion
- **実行手段**: jest
- **理由**: -

### 概要
The language is only a display setting, so it is allowed while the batch runs, unlike the S3 form.
### 前提条件
- `getBatchStatus` returns RUNNING with progress 3 / 10 (or `onBatchProgress` emits it). Start in Japanese.
### 入力
- Settings tab → tap English; go to Home.
### 手順
1. Open Settings while RUNNING: Save and folder buttons are disabled, language options are enabled.
2. Tap English. Go to Home. Emit another progress event.
### 期待結果
- Language options are enabled; `saveLanguage('en')` is accepted (no MSG-031).
- Save / folder remain disabled and the busy note changes to English.
- Home progress panel is in English (progress text, Sent / Unknown / Failed, Stop button) and continues to update with the next event. The run is not interrupted (`cancelBatch` is not called).

## IT-LANG-020 Validation errors in the current language

- **ID**: IT-LANG-020
- **観点**: Multi-function
- **実行手段**: jest
- **理由**: -
### 概要
Field errors from `saveSettings` are shown through the language table.
### 前提条件
- English UI. `saveSettings` returns `{ok:false, errors}` with `V_REQUIRED` (all fields), `V_REGION_FORMAT`, `V_POOL_REGION_MISMATCH`, `V_THRESHOLD_RANGE`, `V_FOLDER_REQUIRED`, and an unknown code.
### 入力
- Press Save in English; change to Japanese; press Save again.
### 手順
1. Save with the invalid input in English; read the field errors.
2. Switch to 日本語; read the same errors; press Save again.
### 期待結果
- English: MSG-040 "Required", MSG-041, MSG-045, MSG-046 "Enter a value from 0.10 to 0.95", MSG-047, unknown code → MSG-099 in English.
- After switching, the existing errors and the new errors are the Japanese MSG-0xx text. No English field error remains in the Japanese UI.
- Form labels and the threshold hint are in the same language as the errors.

## IT-LANG-021 Native errors and toasts in the current language

- **ID**: IT-LANG-021
- **観点**: Multi-function
- **実行手段**: jest
- **理由**: -
### 概要
Error codes from the native side (`E_BATCH_RUNNING`, `CREDENTIALS_ERROR`, `E_PICK_FAILED`, unexpected errors) become text of the current language.
### 前提条件
- English UI, then Japanese UI. `saveSettings` rejects `E_BATCH_RUNNING`; `testConnection` returns `{ok:false}`; `pickTargetFolder` rejects `E_PICK_FAILED`; `startBatch` rejects with an unexpected error.
### 入力
- Trigger each action.
### 手順
1. In English: trigger each action; read the toast.
2. Switch to Japanese: trigger each action; read the toast.
### 期待結果
- English: MSG-031, MSG-033, MSG-034, MSG-099 in English. Japanese: the same IDs in Japanese.
- Each toast has the language that is shown when it is raised. (A toast already on screen when the language changes is not required to be re-translated.)

## IT-LANG-022 Run results in the current language

- **ID**: IT-LANG-022
- **観点**: Multi-function
- **実行手段**: jest
- **理由**: -
### 概要
Run summaries and counters use the table's formatters, including numbers.
### 前提条件
- Batch events: progress 3 / 10, then SUCCEEDED (uploaded 7, unknown 2, failed 1); another run CANCELLED (uploaded 4, failed 1).
### 入力
- Run in English and in Japanese.
### 手順
1. Emit progress, then completion; read the progress text, summary, last-run block (with started time).
2. Switch the language; read them again.
### 期待結果
- English: "Classifying photos (3 / 10)", "Done. Sent 7 (2 unknown), failed 1", "Stopped. Sent 4, failed 1"; last-run heading in English.
- Japanese: the Japanese formatter outputs with the same numbers.
- Numbers are the same in both languages; the summary shown before the switch is re-drawn in the new language.

## IT-LANG-023 Camera screen in the current language

- **ID**: IT-LANG-023
- **観点**: Multi-function
- **実行手段**: jest
- **理由**: -
### 概要
Camera permission prompt, auto-capture controls, label picker and saved-photo toasts.
### 前提条件
- Camera permission (a) not granted, (b) granted; auto-capture available; label list from the model; `capturePhoto` and the auto-capture save mocked.
### 入力
- English UI, then Japanese UI.
### 手順
1. Open Camera without permission: read the prompt and button.
2. With permission: read the controls; open the label picker (title, filter placeholder, selected count, Cancel / Done); take a photo; trigger an auto-capture.
3. Switch the language; read again.
### 期待結果
- Every label, count text ("N selected") and toast (saved photo, auto-saved photo with the label name and file name) is in the current language.
- YOLO labels and file names are unchanged by the language.
- The camera-unavailable message (MSG-022) and MSG-021 follow the language as well.

## IT-LANG-024 Home guidance and model section

- **ID**: IT-LANG-024
- **観点**: Multi-function
- **実行手段**: jest
- **理由**: -
### 概要
Home guidance (MSG-001 with the "Open Settings" link, MSG-005 / MSG-007 notes) and the model section of Settings.
### 前提条件
- Incomplete settings (folder missing); model info available (`name@version (N classes)`, license).
### 入力
- English UI, then Japanese UI.
### 手順
1. Read Home (guidance, start button disabled) and the Settings model section.
2. Switch the language; read again; press the guidance link.
### 期待結果
- Guidance, link, model line ("name@version (N classes)" / Japanese) and "License: …" are in the current language, with the model name/version/license unchanged.
- The link still opens Settings.

## IT-LANG-025 Persisted across restart

- **ID**: IT-LANG-025
- **観点**: Re-processing
- **実行手段**: jest
- **理由**: -
### 概要
A restart is modelled by unmounting and mounting `App` again; the native mock keeps the saved value.
### 前提条件
- The mock keeps state: `saveLanguage(x)` makes the next `getLanguageSettings` return `language: x`. Start with Auto on a Japanese device.
### 入力
- Choose English; restart; choose Auto; restart.
### 手順
1. Choose English. Unmount and mount `App`.
2. Choose Auto. Unmount and mount `App`.
### 期待結果
- After step 1: the app starts in English with English checked.
- After step 2: the app starts in Japanese (device) with Auto checked.
- `getLanguageSettings` is called once per mount.

## IT-LANG-026 All tabs follow at once

- **ID**: IT-LANG-026
- **観点**: Screen-API
- **実行手段**: jest
- **理由**: -
### 概要
Tabs that are already mounted or not yet visited all show the new language (one shared provider).
### 前提条件
- Start in Japanese. Home was visited; Camera has not been visited.
### 入力
- Switch to English on Settings; go to Home, then Camera for the first time.
### 手順
1. Visit Home. Switch to English. Return to Home; open Camera for the first time.
### 期待結果
- Home (already mounted) and Camera (first visit) are both in English; the tab bar was English right after the tap.

## IT-LANG-027 Save and read back

- **ID**: IT-LANG-027
- **観点**: API-DB
- **実行手段**: junit
- **理由**: -
### 概要
`saveLanguage` → `SettingsRepository` → DataStore `app_language`, read back by `getLanguageSettings`.
### 前提条件
- Real `SnapSortModule` with a real `SettingsRepository` on a temporary DataStore. Device locale ja.
### 入力
- `saveLanguage("en")`, `("ja")`, `("auto")` in turn.
### 手順
1. Call `saveLanguage(x)`; wait for the Promise.
2. Call `getLanguageSettings`; read the map.
### 期待結果
- Each `saveLanguage` resolves. `getLanguageSettings.language` equals `x` each time.
- The DataStore key `app_language` holds `"en"` / `"ja"` / `"auto"`.

## IT-LANG-028 Defaults and device language

- **ID**: IT-LANG-028
- **観点**: Data format
- **実行手段**: junit
- **理由**: -
### 概要
Fresh install: `language = "auto"`; `deviceLanguage` comes from the app's Android locale.
### 前提条件
- Empty DataStore; Robolectric qualifiers (a) `ja`, (b) `en`, (c) `fr`, (d) `ja-rJP`.
### 入力
- `getLanguageSettings` under each.
### 手順
1. Call `getLanguageSettings` under each qualifier.
### 期待結果
- `language` is `"auto"` in all. `deviceLanguage` is `"ja"` for (a) and (d), `"en"` for (b) and (c).
- The map has exactly the keys `language` and `deviceLanguage`.

## IT-LANG-029 Survives reopening

- **ID**: IT-LANG-029
- **観点**: Re-processing
- **実行手段**: junit
- **理由**: -
### 概要
The language is on disk, not only in memory.
### 前提条件
- Temporary DataStore file.
### 入力
- Save `ja`.
### 手順
1. `saveLanguage("ja")`.
2. Discard the repository and the DataStore; create new ones on the same file; `getLanguageSettings`.
### 期待結果
- `language` is `"ja"` after reopening.

## IT-LANG-030 Invalid values

- **ID**: IT-LANG-030
- **観点**: Validation
- **実行手段**: junit
- **理由**: -
### 概要
Only `auto` / `ja` / `en` can be saved; a bad stored value is read as Auto.
### 前提条件
- DataStore with `en` saved and the channel named in English. A second DataStore with `app_language = "xx"` written directly.
### 入力
- `saveLanguage("xx")`, `("")`, `("EN")`; `getLanguageSettings` on the second store.
### 手順
1. Call `saveLanguage` with each bad value; check the Promise, the store and the channel name.
2. Call `getLanguageSettings` on the store with `"xx"`.
### 期待結果
- Each bad value rejects with `E_UNEXPECTED`; the saved language is still `en`; the channel is not renamed.
- The stored `"xx"` is returned as `language: "auto"`.
- An error log line is written for the rejection.

## IT-LANG-031 Other settings untouched

- **ID**: IT-LANG-031
- **観点**: Multi-table
- **実行手段**: junit
- **理由**: -
### 概要
`app_language` is separate from S3 settings, the folder, the threshold and the guest ID.
### 前提条件
- A full valid settings state is saved, including the guest ID.
### 入力
- `saveLanguage("en")`, then `saveSettings` with the same values.
### 手順
1. Save the language; read all settings and the guest ID.
2. `saveSettings`; read the language.
### 期待結果
- Step 1: settings, folder, threshold and guest ID unchanged. Step 2: language unchanged (`en`), guest ID kept when the pool is the same.

## IT-LANG-032 Accepted while a batch is active

- **ID**: IT-LANG-032
- **観点**: Exclusion
- **実行手段**: junit
- **理由**: -
### 概要
Unlike `saveSettings`, `saveLanguage` is not blocked by `scheduler.isActive()`.
### 前提条件
- `scheduler.isActive()` returns true.
### 入力
- `saveLanguage("ja")`; `saveSettings` (for contrast).
### 手順
1. Call both while active.
### 期待結果
- `saveLanguage` resolves and the language is saved. `saveSettings` rejects with `E_BATCH_RUNNING`.

## IT-LANG-033 Channel renamed to the resolved language

- **ID**: IT-LANG-033
- **観点**: API-external service
- **実行手段**: junit
- **理由**: -
### 概要
`saveLanguage` renames the channel `batch` to the name in the resolved language (the choice, or the device language for Auto).
### 前提条件
- Real `BatchNotifications`; Robolectric `NotificationManager`. Cases: (device ja: `ja`, `en`, `auto`), (device en: `ja`, `en`, `auto`).
### 入力
- `saveLanguage(x)` under each case.
### 手順
1. Call `saveLanguage(x)`.
2. Read the channel `batch` from the manager.
### 期待結果
- The channel name equals `batch_channel_name` of the resolved language read from `values-ja` or `values` (e.g. Japanese 一括処理の進捗 for ja).
- `ja` on an English device gives the Japanese name; `auto` on a Japanese device gives Japanese; `auto` on an English device gives English.

## IT-LANG-034 Rename fails: save still succeeds

- **ID**: IT-LANG-034
- **観点**: Partial failure
- **実行手段**: junit
- **理由**: -
### 概要
The rename is cosmetic; the saved language is what counts (detailed-design 1-9).
### 前提条件
- `NotificationManager.createNotificationChannel` throws (spy/replacement).
### 入力
- `saveLanguage("ja")`.
### 手順
1. Call `saveLanguage("ja")`; check the Promise, the store and the log.
### 期待結果
- The Promise resolves; `getLanguageSettings.language` is `"ja"`.
- A warning (W) log line is written; no error toast cause (no reject).

## IT-LANG-035 Rename keeps the channel

- **ID**: IT-LANG-035
- **観点**: API-external service
- **実行手段**: junit
- **理由**: -
### 概要
Renaming updates the one channel; it does not add a second one or change its importance.
### 前提条件
- The channel exists (created by a first run or a first `saveLanguage`).
### 入力
- `saveLanguage("ja")`, `("en")`, `("ja")`.
### 手順
1. After each call, list the channels.
### 期待結果
- Exactly one channel with id `batch` and `IMPORTANCE_LOW`; its name changes each time.

## IT-LANG-036 Unexpected failure

- **ID**: IT-LANG-036
- **観点**: Failure
- **実行手段**: junit
- **理由**: -
### 概要
Storage failures end as `E_UNEXPECTED`, not a hung Promise.
### 前提条件
- DataStore read / write throws (broken file fake).
### 入力
- `getLanguageSettings`; `saveLanguage("en")`.
### 手順
1. Call both.
### 期待結果
- Both reject with `E_UNEXPECTED`; no Promise is left pending; the error log names the exception type.

## IT-LANG-037 Notification text per language

- **ID**: IT-LANG-037
- **観点**: Data format
- **実行手段**: junit
- **理由**: -
### 概要
`foregroundInfo(processed, total, language)` builds text from the language's resources.
### 前提条件
- Real `BatchNotifications`, device locale en and (separately) ja, so the result cannot come from the device language by accident.
### 入力
- `foregroundInfo(3, 10, JA)` and `foregroundInfo(3, 10, EN)`; also `(0, 0, …)`.
### 手順
1. Build each; read title, text and progress from the notification.
### 期待結果
- Text equals `batch_progress` of the language with 3 and 10 filled in (Japanese: 写真を分類しています（3 / 10）; English: from `values/`), whatever the device locale.
- The title is the same in both languages (`batch_title` is not translated).
- The progress bar is 3 of 10; for `(0, 0)` it is indeterminate. The notification is ongoing and silent.

## IT-LANG-038 Notification follows the saved language

- **ID**: IT-LANG-038
- **観点**: Cross-component
- **実行手段**: junit
- **理由**: -
### 概要
The worker's path: saved setting + device language → resolved language → notification (`BatchWorker.getForegroundInfo` / progress updates).
### 前提条件
- DataStore with the language saved; worker (test worker builder) with the real repository; device locale set per case.
### 入力
- (saved, device) = (ja, en), (en, ja), (auto, ja), (auto, en), and unsaved (default auto) on ja.
### 手順
1. Save the language through `saveLanguage` (or the repository).
2. Run the worker's `getForegroundInfo` and one progress update.
3. Read the notification text.
### 期待結果
- ja on en device: Japanese; en on ja device: English; auto follows the device; default follows the device.
- Both the first notification and the progress update use the same language.

## IT-LANG-039 Read once per run

- **ID**: IT-LANG-039
- **観点**: State transition
- **実行手段**: junit
- **理由**: -
### 概要
A language change in the middle of a run does not change that run's notification; the next run uses it.
### 前提条件
- `ja` saved. Worker run 1 started (first notification built).
### 入力
- `saveLanguage("en")` in the middle of run 1; then run 2.
### 手順
1. Start run 1; update progress once.
2. `saveLanguage("en")`; update progress again.
3. Finish; start run 2; update progress.
### 期待結果
- Run 1: both notifications in Japanese. Run 2: English.
- The channel name changed to English at step 2 (by `saveLanguage`), independent of the run's text.

## IT-LANG-040 Context and channel reuse

- **ID**: IT-LANG-040
- **観点**: State transition
- **実行手段**: junit
- **理由**: -
### 概要
The per-photo update does not re-create the channel; a changed language does.
### 前提条件
- A counting `NotificationManager` (spy on `createNotificationChannel`).
### 入力
- `foregroundInfo` ×3 with JA, then ×2 with EN, then ×1 with JA.
### 手順
1. Call in the order above; count channel creations.
### 期待結果
- The channel is created once for the first JA call, not for the next two; once when switching to EN; once when going back to JA (3 in total). Texts are correct in each call.

## IT-LANG-041 Real run, Japanese

- **ID**: IT-LANG-041
- **観点**: Cross-component
- **実行手段**: android-instrumented
- **理由**: -
### 概要
A real batch run on a device shows the Japanese progress text when `ja` is saved, even when the device is English.
### 前提条件
- Same set-up as `IT-BAT-050` in `BatchFlowInstrumentedTest` (notification permission granted, test images, real model). Device (emulator) language en-US. `saveLanguage("ja")` through the real module/repository.
### 入力
- Start a batch.
### 手順
1. Save `ja`. Start the batch.
2. Wait for the notification of channel `batch`.
3. Read the text and the title.
4. Wait for the notification to disappear. Reset the language to `auto`.
### 期待結果
- The text starts with the Japanese `batch_progress` up to the first count (read from `values-ja`, not hard-coded), e.g. 写真を分類しています…
- Exactly one notification in the channel; it disappears after the run.

## IT-LANG-042 Real run, English

- **ID**: IT-LANG-042
- **観点**: Cross-component
- **実行手段**: android-instrumented
- **理由**: -
### 概要
The same with `en` saved and a device whose app language is Japanese (set the app locale `ja-JP` before the run).
### 前提条件
- As `IT-LANG-041`; app locale ja-JP (`set-app-locales`) on API 33+.
### 入力
- Start a batch.
### 手順
1. Save `en`. Start the batch; wait for the notification.
2. Read the text; wait for it to disappear; reset the language to `auto`.
### 期待結果
- The text starts with the English `batch_progress` up to the first count (from `values/`). It is not Japanese.

## IT-LANG-043 Real channel name

- **ID**: IT-LANG-043
- **観点**: API-external service
- **実行手段**: android-instrumented
- **理由**: -
### 概要
The channel in the real system has the language's name after `saveLanguage`.
### 前提条件
- Real `NotificationManager`; the channel exists.
### 入力
- `saveLanguage("ja")`, then `("en")`.
### 手順
1. After each save, read `getNotificationChannel("batch").name`.
### 期待結果
- The names equal the `batch_channel_name` of `values-ja` and `values`; one channel only.

## IT-LANG-044 Per-app language on a real device

- **ID**: IT-LANG-044
- **観点**: State transition
- **実行手段**: manual
- **理由**: the system "App languages" screen and the activity recreation cannot be driven by the test frameworks reliably

### 概要
With Auto, the app follows the language set for the app in Android 13+ settings, not only the phone's language.
### 前提条件
- Debug APK on `snapsort_api35` (phone language English); language setting Auto.
### 入力
- Settings → System → Languages → App languages → snapsort → 日本語 (or `adb shell cmd locale set-app-locales com.snapsort --locales ja-JP`).
### 手順
1. Confirm the app is listed under App languages (English and 日本語 only).
2. Switch the app language to 日本語 while the app is open; return to the app.
3. Open Settings and read the Auto label. Switch back to English.
### 期待結果
- The app shows in Japanese after returning (the activity was recreated; no crash); the Auto label says `自動（端末の言語: 日本語）`.
- Choosing English in the app overrides the system setting; Auto follows it again.

## IT-LANG-045 System notification settings

- **ID**: IT-LANG-045
- **観点**: Normal scenario
- **実行手段**: manual
- **理由**: the system settings screen is not accessible to the test frameworks

### 概要
The channel name seen by the user in the system's app notification settings follows the language.
### 前提条件
- Debug APK installed; one batch run has been made (the channel exists).
### 入力
- Choose English, then 日本語 in the app.
### 手順
1. Choose English in the app. Open system Settings → Apps → snapsort → Notifications; read the channel name.
2. Choose 日本語; read again.
### 期待結果
- English: the English channel name; 日本語: 一括処理の進捗. A batch run in each language shows the progress text in that language.
