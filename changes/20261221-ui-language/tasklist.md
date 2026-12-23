# Task list: UI language (English / Japanese)

Created: 2026-12-21
Status: Complete (2026-12-21)

## Feature summary

The app's UI is Japanese only. Add English and let the user choose (new optional requirement **O-06**).

- Languages: Japanese and English. All user-facing text (screens, tabs, buttons, messages, errors, toasts, the label picker, the batch notification) comes from one message table per language.
- How the language is chosen: a **Language** setting in Settings — **Auto** (default) / **日本語** / **English** — saved on the device and applied at once.
  Auto follows the app's Android locale: Japanese if it is Japanese, otherwise English. That locale is the phone's language, or the per-app language from Android 13+ "App languages".
- The Android batch notification (its text and the notification channel name) follows the same language.
- YOLO labels stay as they are (already English). S3 keys, file names and logs do not change.
- Documents: the requirements, basic design, detailed design and idea summary are translated into English. Existing test specs stay Japanese; new ones for this feature are in English.

## Acceptance criteria

- On a phone whose language is not Japanese, a fresh install shows the whole UI in English. On a Japanese phone it is in Japanese.
- Choosing 日本語 or English in Settings switches every screen at once, without restarting. The choice survives a restart, and "Auto" goes back to following the phone.
- Every message (MSG-001–099, field errors, error codes) exists in both languages. A missing English text is a type error at build time, not a blank on screen.
- The batch notification is in the chosen language.
- No Japanese is left in the English UI, and no English is left in the Japanese UI, apart from proper nouns such as S3, AWS, YOLO labels and file names.
- All existing tests still pass. Existing Japanese-text tests pin the language to Japanese.

## Tasks

### Group 1: native side (parallel)
- [x] T1: `SettingsRepository`: add the `app_language` key (`auto` | `ja` | `en`, default `auto`), with a Flow, a current-value getter and save. Reject unknown values.
- [x] T2: TurboModule: add `getLanguageSettings(): {language, deviceLanguage}` and `saveLanguage(language)`.
  - `deviceLanguage` is `ja` if the app's resolved locale (`resources.configuration.locales[0]`, which includes the Android 13+ per-app language) is Japanese, otherwise `en`.
  - Update the Codegen spec, `snapSort` wrappers, Mappers and `mockSnapSort`.
- [x] T3: Android resources and notification.
  - `values/strings.xml` becomes English, the default for every non-Japanese locale. Add `values-ja/strings.xml` with the current Japanese text.
  - `BatchNotifications` builds its text from a context localised to the resolved language (setting + device), and renames the channel when the language changes.
  - Add `res/xml/locales_config.xml` (ja, en) and `android:localeConfig`, so Android 13+ lists the app under "App languages".

### Group 2: React Native (after T2)
- [x] T4: Message tables: `src/i18n/ja.ts` (the current text, unchanged) and `src/i18n/en.ts`.
  - The English table is type-checked against the Japanese one: same keys, same formatter signatures.
  - Formatters (progress, completed, saved photo, auto-saved photo…) move into the tables.
  - Error-code and field-error mapping take the table.
  - Add `resolveLanguage(setting, deviceLanguage)`.
- [x] T5: `LanguageProvider` + `useI18n()`:
  - It loads the setting on start and exposes `lang`, `t` (the current table) and `setLanguage`.
  - `setLanguage` updates the UI at once and saves; on failure it rolls back and shows an error.
  - It wraps `App`. Until loading finishes it uses the device language, so there is no flash of the wrong language.
- [x] T6: Replace every hard-coded Japanese string with `t`:
  - screens and navigation: `RootTabs`, `HomeScreen`, `CameraScreen`, `SettingsScreen`
  - components: `ThresholdSlider`, `ProgressPanel`, `LastRunSummary`, `LabelPicker`, `CameraPermissionPrompt`
  - also `useCameraPermission` and `useToast` (`showError`)
  - remove the old `MSG` constant, or keep it as `ja` only where tests need it.
- [x] T7: Settings screen: a Language row (Auto / 日本語 / English). Each option is shown in its own language, and Auto also shows what it resolves to. It saves immediately and does not need the Save button.
- [x] T8: English texts: write all ~80 strings in plain, consistent English. Keep the message IDs unchanged.

### Group 3: tests and test environment (after Group 2)
- [x] T9: Update the existing Jest and JUnit tests for the new API (the language is pinned to `ja` in the mock), and keep everything green.
  - Done: Jest 640/640, JUnit 921/921. `BatchFlowInstrumentedTest` now cuts the progress text at the counts, not at `（`, so it works in both languages (compiles; runs in Phase 6).
- [x] T10: Maestro: the runners (`run-case.sh`, `auto-run-case.sh`) pin the app to Japanese with `adb shell cmd locale set-app-locales com.snapsort --locales ja-JP` before each case, so the existing Japanese flows keep working on the English emulator. Check this command on API 35.
  - Done: `.maestro/scripts/set-app-locale.sh` (`APP_LOCALE`, default `ja-JP`), called by both runners. The on-device check runs with the Maestro tests in Phase 6.

### Group 4: documents (phase 5, after the code review)
- [x] T11: Add O-06 and the language setting to the requirements, basic design and detailed design:
  - the message list in both languages
  - the new key and functions
  - the i18n structure
- [x] T12: Translate into English `docs/ideas/idea-summary.md` and `docs/specs/*.md` (about 2,400 lines). Message IDs, case IDs and code identifiers stay as they are. The existing test specs stay Japanese (user decision 2026-12-21); this feature's new test specs are written in English.

## References
- Requirements: `docs/specs/requirements-definition.md`
- Basic design: `docs/specs/basic-design.md`
- Detailed design: `docs/specs/detailed-design.md` (5-3 message list, 7 screens)

## Code review (Phase 4)

Round 1, run in parallel: security 0 findings; correctness 1 medium, 3 low; performance 1 medium; maintainability 2 low. Result: APPROVE, with no critical or high findings. The user chose to fix all of them except the tests, which come in Phase 6:
- Performance (medium): the worker reads the language once per run. The notification reuses the localized context and re-creates the channel only when the language changes.
- `saveLanguage`: a failed channel rename is logged and no longer fails the save.
- `set-app-locale.sh`: on a device older than API 33 it warns and skips instead of stopping the run.
- `SettingsRepository.kt`: import order fixed.
- `AppLanguage.of` and `toLanguage` point at each other, so the two are kept in step.
- `LanguageProvider`: comments on `seq` and `saved`.
- Correctness (medium, missing tests for the O-06 logic): covered by the Phase 6 test specs.

After the fixes: tsc and eslint clean, Jest 640/640, JUnit 921/921.

## Tests (Phase 6)

- Specs, all in English: 161 cases (unit 93, integration 45, system 23).
  - New spec files: unit `i18n.md`, `language-provider.md`, `app-language.md`, `batch-notifications.md`; integration `ui-language-flow.md`; system `ui-language.md`.
  - "2026-12-21 additions (O-06)" sections in 9 existing unit specs.
- Decision: a failed save that a newer choice already replaced is not reported (`setLanguage` resolves true). Recorded in detailed design 1-9, UT-LPV-010/012 and IT-LANG-018.
- Jest round 1:
  - IT-LANG-017/018 hung (T). The Language option's handler returned the save promise, which Testing Library 14 waits for. The handler no longer returns it.
  - IT-LANG-014/020(b) failed (I, fixed with the user's approval). Field errors were kept as text and stayed in the old language. SettingsScreen now keeps the codes and translates them when drawing.
  - Also fixed: a `t` shadowing lint warning in CameraScreen.
- Results: Jest 852/852, JUnit 1005/1005. Next: android-instrumented (3) and Maestro (18) on the API 35 emulator. The 7 manual cases are left to a person.
- Maestro round 1: ST-LANG ja-JP runs showed English (T). `launchApp clearState` (pm clear) wiped the per-app locale. The runners now reset the app themselves (`reset-app.sh`: pm clear, then set-app-locale), and `clearState` was removed from the flows. ST-LANG-016 was split into two parts with a reset between them. ST-LANG-015 failed on a black camera preview (E); fixed by a cold boot.
- Maestro round 2: 9 cases pass. ST-LANG-011 failed (T: keyboard and autocorrect). ST-SET-001 and ST-LAUNCH-001 broke because the Language card at the top pushed the form down.
  - User decision (2026-12-22): move the Language section to below the Save / Test connection buttons, above Model information. Basic design SCR-03, detailed design 7-2 and ST-LANG-005 updated. Jest 852/852 after the move.
- User approval (2026-12-22): ST-LANG-016/017 may upload to the S3 test bucket under `snapsort/st-lang-20261221`; that prefix is deleted afterwards.
- Maestro round 3: 12 cases pass. Test fixes: lang-choose re-scrolls, lang-see-down uses an edge swipe, a close-keyboard step was added to ST-SET-006/011/017 and ST-BATCH-014, and lang-configure-valid verifies each typed value.
  - Japanese Gboard turned typed AWS values into kana or added suggested words, so ST-LANG-016/017 failed before any upload (the S3 prefix was confirmed empty).
  - User decision (2026-12-22): the four S3 FieldInputs use `keyboardType="visible-password"` (plain Latin keyboard, no suggestions). Detailed design 7-2 updated. Jest 852/852.
- Maestro round 4: ST-LANG-011, ST-LANG-004 and ST-SET-006 pass. The Latin keyboard was confirmed for a ja-JP app (no suggestions, no kana).
  - Failed (T): ST-LANG-006 (goto-settings center scroll), ST-SET-011 / ST-SET-017 / ST-LANG-016 (the open keyboard blocks the scroll-to swipe, which starts at 80% height), and ST-LANG-017 (the 60-photo batch probably finished before the Settings check).
  - S3: ST-LANG-017 uploaded 60 objects under `snapsort/st-lang-20261221/`. Deleted; the prefix is confirmed empty (0 objects).
  - The T send-back limit (3 rounds) has been reached, so this goes to the user.
- Maestro round 5: ST-LANG-006 and ST-LANG-016 (both parts) pass.
  - ST-SET-011/017 failed (T): set-field's second tap misses `input-pool` after the keyboard moves the screen.
  - ST-LANG-017 failed (T, timing): the 60-photo batch takes about 15 s, while reaching the Settings save-blocked check takes about 35 s.
  - S3: 180 objects under `snapsort/st-lang-20261221/` deleted; the prefix is confirmed empty.
- Maestro round 6 plus full regression (87 flows): 81 pass, 6 fail.
  - ST-SET-011/017 now pass.
  - Failing: ST-LANG-017 (batch still ends first), ST-BATCH-017 (same race), ST-AUTO-003 (Japanese keyboard turns "cat" into kana), ST-LANG-005 ja (layout shift), ST-SET-002 (centre swipe does not scroll), ST-CAM-022 (extra photo from a shutter tap while shown disabled; possible app bug).
  - S3 prefix `snapsort/st-lang-20261221/` deleted and confirmed empty.
- Maestro round 7: ST-LANG-017, ST-LANG-005 (both locales) and ST-SET-002 pass.
  - ST-BATCH-017 still fails (T): its 3 down-swipes do not reach save-blocked at the bottom of Settings.
  - ST-AUTO-003 not run: the emulator has only Gboard, so no Latin keyboard can be selected; an app-side fix is proposed.
  - S3 prefix deleted and confirmed empty.
- Round 8: the label filter now uses `keyboardType="visible-password"`, an app change approved by the user and noted in detailed design 7-2. Jest passes 852/852.
  - ST-AUTO-003 passes.
  - ST-BATCH-017 still fails (T, race): the 60-photo batch ends about 25 s after start, before the save-blocked check.
  - S3 prefix deleted and confirmed empty.
- Round 9: ST-BATCH-017 moved to 300 photos (user approved; spec, flow and prepare-case updated) and passes.
  - Final Maestro status: 86/87 pass. ST-CAM-022 is left for a person to check (a possible pre-existing camera bug where the shutter saves while shown disabled during start-up). Manual cases (7) are also left to a person.
  - S3 prefix deleted and confirmed empty.
