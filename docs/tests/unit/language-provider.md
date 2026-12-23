# Unit test spec: LanguageProvider and useI18n

- Created: 2026-12-21
- Feature: UI language, O-06 (changes/20261221-ui-language)
- Target: `src/i18n/LanguageProvider.tsx` (`LanguageProvider`), `src/i18n/useI18n.ts` (`useI18n`, `I18nContext`)
- Input: detailed design 7-3 (useI18n: loads once, shows nothing until loaded, `setLanguage` switches at once and saves; a failed save goes back to the last saved setting and resolves false), 1-9, 5-3 (MSG-035)
- Language of this spec: English (user decision 2026-12-21). Older specs stay in Japanese.

## 1. Test policy

- React Native Testing Library (`render`, `renderHook` with a wrapper, `act`, `waitFor`) + Jest (preset `react-native`), JS only (execution method: jest). No device.
- The native module is replaced by the mock in `src/test/mockSnapSort.ts`: `getLanguageSettings` and `saveLanguage` are `jest.fn()`. Promises that must stay pending are made by hand (a `deferred()` helper returning `{ promise, resolve, reject }`), so the order of events is fully controlled. No timers and no `sleep`.
- A small consumer component (or `renderHook(() => useI18n(), { wrapper: LanguageProvider })`) reads `lang`, `t`, `setting`, `deviceLanguage` and `setLanguage`.
- Wording is checked with a few English and Japanese literals taken from the design (for example `t.common.saving`: `'Saving…'` / `'保存中…'`; `t.tabs.settings`: `'Settings'` / `'設定'`), not with the table constants.
- The toast that shows MSG-035 on a failed save belongs to the screen (settings-screen / integration tests), not here.
- Out of scope: native saving (snap-sort-module.md), the table contents (i18n.md).

## 2. Test data policy

- `getLanguageSettings` resolves `{ language, deviceLanguage }` with values from: `{ 'auto', 'ja' }`, `{ 'auto', 'en' }`, `{ 'ja', 'en' }`, `{ 'en', 'ja' }`.
- Every test builds new mocks (`jest.clearAllMocks()` in `beforeEach`) and a new provider, so there is no order dependence.

## 3. Test cases

## UT-LPV-001 renders nothing until the settings are loaded

- **ID**: UT-LPV-001
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### Summary

Until `getLanguageSettings` resolves, the provider draws nothing, so the app never flashes in the wrong language.

### Preconditions

- `getLanguageSettings` returns a promise that stays pending (`deferred`)

### Input

- Render `<LanguageProvider><Probe /></LanguageProvider>`, then (after checking) resolve the promise with `{ language: 'auto', deviceLanguage: 'en' }`

### Expected result

- Before resolving: the rendered tree is empty (`toJSON()` is `null`); `Probe` was not rendered; `getLanguageSettings` was called exactly once
- After resolving: `Probe` is rendered

## UT-LPV-002 the language comes from the saved setting and the device language

- **ID**: UT-LPV-002
- **観点**: 組み合わせ
- **実行手段**: jest
- **理由**: -

### Summary

`lang` is the device language for `auto`, and the setting itself for `ja` and `en`. `t` is the table of `lang`.

### Preconditions

- None

### Input

- `getLanguageSettings` resolves (`it.each`): (`auto`, `ja`) / (`auto`, `en`) / (`ja`, `en`) / (`en`, `ja`)

### Expected result

- `lang` = `ja` / `en` / `ja` / `en`
- `setting` = the saved value (`auto` / `auto` / `ja` / `en`); `deviceLanguage` = the device value
- `t.tabs.settings` is `'設定'` when `lang` is `ja`, and `'Settings'` when `lang` is `en`

## UT-LPV-003 unknown values from the native side are normalised

- **ID**: UT-LPV-003
- **観点**: 異常値
- **実行手段**: jest
- **理由**: -

### Summary

A setting or device language that is not one of the known values does not break the provider.

### Preconditions

- None

### Input

- `getLanguageSettings` resolves `{ language: 'fr', deviceLanguage: 'fr-FR' }` / `{ language: '', deviceLanguage: '' }` / `{ language: 'ja-JP', deviceLanguage: 'ja-JP' }`

### Expected result

- `setting` = `auto` / `auto` / `auto` (`toSetting`)
- `deviceLanguage` = `en` / `en` / `ja` (`toLanguage`), `lang` follows from them

## UT-LPV-004 when the native call is rejected, the runtime language is used and the app still renders

- **ID**: UT-LPV-004
- **観点**: 例外ハンドリング
- **実行手段**: jest
- **理由**: -

### Summary

A failed load must not leave a blank screen forever. The provider falls back to the setting `auto` and the JS runtime locale.

### Preconditions

- `getLanguageSettings` rejects with `{ code: 'E_UNEXPECTED' }`
- A: `Intl.DateTimeFormat().resolvedOptions().locale` is stubbed to `'ja-JP'`. B: stubbed to `'en-US'`. C: `Intl.DateTimeFormat` throws

### Input

- Render the provider and wait for the rejection to be handled

### Expected result

- The children are rendered in all three cases (no exception, no unhandled rejection)
- `setting` = `auto`; `deviceLanguage` = `ja` / `en` / `en`; `lang` follows (`ja` / `en` / `en`)

## UT-LPV-005 setLanguage switches the text at once and resolves true when saving succeeds

- **ID**: UT-LPV-005
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### Summary

The screen changes without waiting for the save, and the result is `true` after the save succeeds.

### Preconditions

- Loaded with `{ language: 'auto', deviceLanguage: 'en' }`. `saveLanguage` returns a pending promise (`deferred`)

### Input

- `setLanguage('ja')` (not awaited yet), then resolve the save with `null`

### Expected result

- Right after the call (save still pending): `lang === 'ja'`, `setting === 'ja'`, `t.tabs.settings === '設定'`; `saveLanguage` was called once with `'ja'`
- After the save resolves: the returned promise resolves to `true`; the text stays Japanese

## UT-LPV-006 setLanguage can choose each of the three settings

- **ID**: UT-LPV-006
- **観点**: 組み合わせ
- **実行手段**: jest
- **理由**: -

### Summary

`auto` goes back to following the device language.

### Preconditions

- Loaded with `{ language: 'en', deviceLanguage: 'ja' }`. `saveLanguage` resolves `null`

### Input

- `setLanguage('auto')`, then `setLanguage('ja')`, then `setLanguage('en')`

### Expected result

- After `auto`: `setting === 'auto'`, `lang === 'ja'` (the device language)
- After `ja`: `lang === 'ja'`; after `en`: `lang === 'en'`
- `saveLanguage` was called with `'auto'`, `'ja'`, `'en'` in this order; each call resolved `true`

## UT-LPV-007 a failed save goes back to the last saved setting and resolves false

- **ID**: UT-LPV-007
- **観点**: 例外ハンドリング
- **実行手段**: jest
- **理由**: -

### Summary

If the device could not save the choice, the screen goes back to what is saved, so the screen and the device agree. The caller gets `false` and can show MSG-035.

### Preconditions

- Loaded with `{ language: 'en', deviceLanguage: 'ja' }` (last saved: `en`). `saveLanguage` returns a pending promise

### Input

- `setLanguage('ja')`; check the screen; reject the save with `{ code: 'E_UNEXPECTED' }`

### Expected result

- While pending: `lang === 'ja'` (shown at once)
- After the rejection: the returned promise resolves to `false` (it does not reject); `setting === 'en'`, `lang === 'en'`

## UT-LPV-008 after a successful save, a later failure goes back to that saved value

- **ID**: UT-LPV-008
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### Summary

"Last saved" is updated by every success, not only by the first load.

### Preconditions

- Loaded with `{ language: 'auto', deviceLanguage: 'en' }`

### Input

- `setLanguage('ja')` succeeds; then `setLanguage('en')` fails (rejected)

### Expected result

- After the first call: `setting === 'ja'`; the call resolved `true`
- After the second call: it resolved `false`; `setting === 'ja'` (not `auto`, not `en`)

## UT-LPV-009 two quick saves run in order and the last choice wins

- **ID**: UT-LPV-009
- **観点**: 非同期処理
- **実行手段**: jest
- **理由**: -

### Summary

The second save is not started until the first one has finished, so the device ends with the last choice made.

### Preconditions

- Loaded with `{ language: 'auto', deviceLanguage: 'en' }`. `saveLanguage` returns a separate pending promise for each call (`d1`, `d2`)

### Input

- `setLanguage('ja')` (A), then at once `setLanguage('en')` (B), without awaiting
- Check calls, resolve `d1`, check calls, resolve `d2`

### Expected result

- Right after both calls: `saveLanguage` was called once, with `'ja'` (B waits); the screen already shows `en` (`setting === 'en'`)
- After `d1` resolves: `saveLanguage` is called a second time, with `'en'`
- After `d2` resolves: A and B both resolved `true`; the calls were `['ja', 'en']` in this order; `setting === 'en'`

## UT-LPV-010 the first save fails and the second succeeds: no revert

- **ID**: UT-LPV-010
- **観点**: 非同期処理
- **実行手段**: jest
- **理由**: -

### Summary

An older failure must not undo a newer choice. The second save still runs after the first failed (the queue is not stopped by a failure).

### Preconditions

- Loaded with `{ language: 'auto', deviceLanguage: 'en' }` (last saved: `auto`). Separate pending promises `d1`, `d2`

### Input

- `setLanguage('ja')` (A), then `setLanguage('en')` (B); reject `d1`; then resolve `d2`

### Expected result

- A resolves `true` (a failed save already replaced by a newer choice is not reported: detailed-design 1-9); B resolves `true`
- The screen never goes back to `auto`: after `d1` is rejected `setting === 'en'`, and it is still `en` at the end
- `saveLanguage` was called twice, with `'ja'` and then `'en'`

## UT-LPV-011 the first save succeeds and the second fails: go back to the first one

- **ID**: UT-LPV-011
- **観点**: 非同期処理
- **実行手段**: jest
- **理由**: -

### Summary

A failure of the latest choice goes back to the last value that was actually saved, which here is the first choice.

### Preconditions

- Loaded with `{ language: 'auto', deviceLanguage: 'en' }`. Separate pending promises `d1`, `d2`

### Input

- `setLanguage('ja')` (A), then `setLanguage('en')` (B); resolve `d1`; reject `d2`

### Expected result

- A resolves `true`; B resolves `false`
- Final `setting === 'ja'`

## UT-LPV-012 both of two quick saves fail: go back to the loaded setting

- **ID**: UT-LPV-012
- **観点**: 例外ハンドリング
- **実行手段**: jest
- **理由**: -

### Summary

Only the latest failure reverts, and it reverts to the value from the load because nothing was saved.

### Preconditions

- Loaded with `{ language: 'en', deviceLanguage: 'ja' }`. Separate pending promises `d1`, `d2`

### Input

- `setLanguage('ja')` (A), then `setLanguage('auto')` (B); reject `d1`; reject `d2`

### Expected result

- A resolves `true` (its failure was already replaced by B: not reported, detailed-design 1-9); B resolves `false`
- Final `setting === 'en'`, `lang === 'en'`

## UT-LPV-013 setLanguage keeps the same function across renders

- **ID**: UT-LPV-013
- **観点**: 冪等性
- **実行手段**: jest
- **理由**: -

### Summary

`setLanguage` is stable (`useCallback`), so a screen can list it in an effect's dependencies without re-running the effect.

### Preconditions

- Loaded with `{ language: 'auto', deviceLanguage: 'en' }`

### Input

- Read `setLanguage`, call it once with success, read it again

### Expected result

- The two references are the same function (`toBe`)
- The context value (`t`) object is the same between renders that do not change the language (`useMemo`)

## UT-LPV-014 the provider loads the settings only once

- **ID**: UT-LPV-014
- **観点**: 繰り返し処理
- **実行手段**: jest
- **理由**: -

### Summary

Changing the language or re-rendering the parent does not read the native settings again.

### Preconditions

- Loaded

### Input

- Re-render the provider with new children; call `setLanguage('ja')`

### Expected result

- `getLanguageSettings` was called exactly once in total

## UT-LPV-015 unmounting before the load finishes does not update state

- **ID**: UT-LPV-015
- **観点**: 非同期処理
- **実行手段**: jest
- **理由**: -

### Summary

If the provider is removed while `getLanguageSettings` is pending, resolving or rejecting it later causes no state update and no React warning.

### Preconditions

- `getLanguageSettings` pending (`deferred`)

### Input

- Unmount; then resolve (case A) or reject (case B) the promise

### Expected result

- No exception, no "state update on an unmounted component" warning (`console.error` not called)

## UT-LPV-016 useI18n outside a provider returns Japanese

- **ID**: UT-LPV-016
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### Summary

Single-component tests render without a provider and see the language the app was written in (Japanese). The app itself always has a provider.

### Preconditions

- No `LanguageProvider`

### Input

- `renderHook(() => useI18n())`; then call `setLanguage('en')`

### Expected result

- `lang === 'ja'`, `setting === 'ja'`, `deviceLanguage === 'ja'`, `t.tabs.settings === '設定'`
- `setLanguage('en')` resolves `false` and does not change anything; `saveLanguage` is not called
- The native module is not loaded by `useI18n` itself (importing `useI18n` does not call `getLanguageSettings`)

## UT-LPV-017 a custom I18nContext value is passed to children

- **ID**: UT-LPV-017
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### Summary

Component tests can wrap a component in `I18nContext.Provider` with the English table, without the native module.

### Preconditions

- `I18nContext.Provider value={{ lang: 'en', t: en, setting: 'en', deviceLanguage: 'en', setLanguage }}`

### Input

- `renderHook(() => useI18n(), { wrapper })`

### Expected result

- The hook returns that value; `t.tabs.settings === 'Settings'`
- `getLanguageSettings` is not called
