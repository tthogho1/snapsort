# Unit test spec: BatchNotifications

- Created: 2026-12-21
- Feature: UI language, O-06 (changes/20261221-ui-language)
- Target: `batch/BatchNotifications.kt` (`foregroundInfo(processed, total, language)`, `renameChannel(language)`, `CHANNEL_ID`, `NOTIFICATION_ID`)
- Input: detailed design 5-1-1 (notification channel `batch`), 5-3 (MSG-003 and the "Languages (O-06)" note), 2-1 (BatchNotifications, BatchWorker reads the language once per run)
- Language of this spec: English (user decision 2026-12-21). Older specs stay in Japanese. No spec for this class existed before.

## 1. Test policy

- JUnit 5 + Robolectric (the class needs a `Context`, `NotificationManager`, `NotificationCompat`) (execution method: junit for all cases). No device. Use the real `values/` and `values-ja/` resources.
- The notification is inspected through `ForegroundInfo.notification.extras` (`EXTRA_TITLE`, `EXTRA_TEXT`, `EXTRA_PROGRESS`, `EXTRA_PROGRESS_MAX`, `EXTRA_PROGRESS_INDETERMINATE`) and the channel through `NotificationManager.getNotificationChannel("batch")` (Robolectric's shadow keeps channels).
- "Created again or not" is counted with a context wrapper (`ContextWrapper`) that returns a MockK `spyk` of the real `NotificationManager` from `getSystemService`; `createNotificationChannel` calls are counted with `verify(exactly = n)`.
- The phone language is set to a language different from the one being tested (for example the phone is English while `JA` is asked for), so a test cannot pass by accident.
- Expected texts are literals: English `Classifying photos (3 / 10)` and `Batch progress`; Japanese `写真を分類しています（3 / 10）` and `一括処理の進捗`; title `snapsort` in both.
- Out of scope: how `BatchWorker` reads the language (batch-runner.md / worker tests), localisation helpers (app-language.md).

## 2. Test data policy

- A new `BatchNotifications` instance (and so a new cache) and a new context for each test. No shared state.
- Counts: `(3, 10)`, `(0, 0)`, `(10, 10)`.

## 3. Test cases

## UT-BN-001 the notification text is English for EN

- **ID**: UT-BN-001
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### Summary

Title and progress text in English, on a Japanese phone.

### Preconditions

- Context with qualifier `ja`

### Input

- `foregroundInfo(3, 10, AppLanguage.EN)`

### Expected result

- Title `snapsort`; text `Classifying photos (3 / 10)`
- `EXTRA_PROGRESS = 3`, `EXTRA_PROGRESS_MAX = 10`, not indeterminate

## UT-BN-002 the notification text is Japanese for JA

- **ID**: UT-BN-002
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### Summary

Title and progress text in Japanese, on an English phone.

### Preconditions

- Context with qualifier `en`

### Input

- `foregroundInfo(3, 10, AppLanguage.JA)`

### Expected result

- Title `snapsort`; text `写真を分類しています（3 / 10）`

## UT-BN-003 the channel name is English or Japanese by language

- **ID**: UT-BN-003
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### Summary

The channel `batch` is created with the name of the language of the first call, with low importance.

### Preconditions

- New instance, no channel yet (`getNotificationChannel("batch")` is `null`)

### Input

- Case A: `foregroundInfo(0, 0, EN)`. Case B: `foregroundInfo(0, 0, JA)` (separate tests)

### Expected result

- The channel exists after the call; `id == "batch"`, `importance == IMPORTANCE_LOW`
- A: name `Batch progress`. B: name `一括処理の進捗`

## UT-BN-004 progress with an unknown total is indeterminate

- **ID**: UT-BN-004
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### Summary

`total == 0` (the first notification, before the target count is known) shows an indeterminate bar, in both languages.

### Preconditions

- None

### Input

- `foregroundInfo(0, 0, EN)`, `foregroundInfo(0, 0, JA)`, `foregroundInfo(10, 10, EN)`

### Expected result

- The first two: text `Classifying photos (0 / 0)` / `写真を分類しています（0 / 0）`, `EXTRA_PROGRESS_INDETERMINATE = true`
- The third: `EXTRA_PROGRESS = 10`, `EXTRA_PROGRESS_MAX = 10`, not indeterminate

## UT-BN-005 the notification is ongoing, silent and low-key

- **ID**: UT-BN-005
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### Summary

Language support did not change the notification's behaviour.

### Preconditions

- None

### Input

- `foregroundInfo(3, 10, EN)` and `foregroundInfo(3, 10, JA)`

### Expected result

- Both: `FLAG_ONGOING_EVENT` set; channel id `batch`; small icon `android.R.drawable.stat_sys_upload`; `NOTIFICATION_ID == 1001` in the `ForegroundInfo`

## UT-BN-006 the foreground service type is data sync on Android 10 and later

- **ID**: UT-BN-006
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### Summary

Both branches of the SDK check.

### Preconditions

- A: `@Config(sdk = [29])` (or later). B: `@Config(sdk = [28])`

### Input

- `foregroundInfo(1, 2, EN)`

### Expected result

- A: `foregroundServiceType == ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC`
- B: `foregroundServiceType == 0`; `notificationId == 1001` in both

## UT-BN-007 the channel is created on the first call

- **ID**: UT-BN-007
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### Summary

The first `foregroundInfo` creates the channel exactly once.

### Preconditions

- New instance; the manager is spied

### Input

- `foregroundInfo(0, 10, EN)`

### Expected result

- `createNotificationChannel` was called exactly once, with a channel whose id is `batch`

## UT-BN-008 the channel is not created again for the same language

- **ID**: UT-BN-008
- **観点**: 繰り返し処理
- **実行手段**: junit
- **理由**: -

### Summary

A run updates the notification once per photo, so repeated calls with the same language must not touch the channel (performance review fix).

### Preconditions

- New instance; the manager is spied

### Input

- `foregroundInfo(1, 100, EN)` called 100 times with growing counts (A); the same with `JA` (B)

### Expected result

- `createNotificationChannel` was called exactly once in total (A and B separately)
- Each call returns text with its own counts (`Classifying photos (n / 100)`), so the cached context does not freeze the text

## UT-BN-009 the channel is created again with the new name when the language changes

- **ID**: UT-BN-009
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### Summary

A language change during the life of the object renames the channel and the text follows.

### Preconditions

- New instance (real Robolectric manager for the name check; the spied manager for the count)

### Input

- `foregroundInfo(1, 10, EN)`, then `foregroundInfo(2, 10, JA)`, then `foregroundInfo(3, 10, JA)`, then `foregroundInfo(4, 10, EN)`

### Expected result

- Texts: `Classifying photos (1 / 10)`, `写真を分類しています（2 / 10）`, `写真を分類しています（3 / 10）`, `Classifying photos (4 / 10)`
- `createNotificationChannel` calls: 3 in total (first EN, change to JA, change back to EN; the third call does not add one)
- The channel name after the second call is `一括処理の進捗`, after the fourth `Batch progress`; there is still exactly one channel `batch`

## UT-BN-010 renameChannel updates the channel name

- **ID**: UT-BN-010
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### Summary

`renameChannel` is used by `saveLanguage` so that the system settings show the channel in the chosen language.

### Preconditions

- The channel was created in English by `foregroundInfo(0, 0, EN)`

### Input

- `renameChannel(JA)`, then `renameChannel(EN)`

### Expected result

- After the first: name `一括処理の進捗`; after the second: name `Batch progress`
- Importance stays `IMPORTANCE_LOW`; one channel only

## UT-BN-011 renameChannel creates the channel when it does not exist yet

- **ID**: UT-BN-011
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### Summary

Saving the language before any batch has run still leaves a correct channel.

### Preconditions

- New instance, no channel

### Input

- `renameChannel(JA)`

### Expected result

- The channel `batch` exists with the name `一括処理の進捗`

## UT-BN-012 after renameChannel, foregroundInfo with another language still builds its own text

- **ID**: UT-BN-012
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### Summary

`renameChannel` does not fill the per-instance cache, so a later `foregroundInfo` makes its context and applies its own language.

### Preconditions

- `renameChannel(JA)` done

### Input

- `foregroundInfo(1, 2, EN)`

### Expected result

- Text `Classifying photos (1 / 2)`; the channel name is now `Batch progress` (the last call decides)

## UT-BN-013 no notification service means no failure

- **ID**: UT-BN-013
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### Summary

If `getSystemService(NotificationManager)` returns null, the notification is still built and `renameChannel` does nothing.

### Preconditions

- A context wrapper whose `getSystemService(NotificationManager::class.java)` returns `null`

### Input

- `foregroundInfo(1, 2, EN)`; `renameChannel(JA)`

### Expected result

- `foregroundInfo` returns a `ForegroundInfo` with the English text; `renameChannel` returns without an exception

## UT-BN-014 the channel failing to be created propagates out of renameChannel

- **ID**: UT-BN-014
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### Summary

`renameChannel` does not catch errors: the caller (`SnapSortModule.saveLanguage`) logs them and still succeeds (see snap-sort-module.md). This pins that division of work.

### Preconditions

- The spied manager's `createNotificationChannel` throws `SecurityException`

### Input

- `renameChannel(EN)`

### Expected result

- `SecurityException` is thrown to the caller
