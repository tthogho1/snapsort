# 単体テスト仕様書: SettingsRepository

- 作成日: 2026-12-06
- 対象機能: 設定と一括処理・送信（changes/20261206-settings-batch-upload）
- 対象: `data/SettingsRepository.kt`（`settings`、`current`、`saveS3`、`saveTargetFolder`、`saveCognitoIdentityId`、`clearCognitoIdentityId`）、`Settings`（`isComplete`、`DEFAULT_THRESHOLD`）、`S3Settings`
- インプット: 詳細設計書 4-2（DataStore のキーと既定値）、1-5（`cognito_identity_id` の保存）、1-7（ID プール ID が変わったらクリア）、7-3（`isComplete`）

## 1. テスト方針

- DataStore（Preferences）を実物のまま使う。`PreferenceDataStoreFactory.create` に、テストごとの一時ファイル（JUnit 5 の `@TempDir`）と `TestScope` を渡す。Android の `Context` は不要なので、素の JUnit 5 で JVM 上で実行する（実行手段: junit）。
- ネットワーク・Cognito は使わない。`CognitoCredentialsProvider` との結合は cognito-credentials-provider.md で `SettingsRepository` を MockK に差し替えて確認する。
- キー名は詳細設計 4-2 で固定されている（変えると利用者の設定が消える）ため、ファイルの中身（`Preferences` のキー名）でも確認する。
- 対象外: `Context.settingsDataStore`（`preferencesDataStore` の委譲プロパティ。端末上の実ファイルは android-instrumented 側）。

## 2. テストデータ方針

- 標準の `S3Settings`: `awsRegion="ap-northeast-1"`, `bucket="snapsort-photos"`, `basePrefix="snapsort"`, `identityPoolId="ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef"`, `confidenceThreshold=0.55f`。
- 別の ID プール: `identityPoolId="ap-northeast-1:aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"`。
- フォルダ: `uri="content://tree/photos"`, `name="photos"`。ゲスト ID: `"ap-northeast-1:guest-id-1"`。
- テストごとに新しい一時ファイルでストアを作り、順序依存をなくす。

## 3. テストケース

## UT-SET-001 何も保存していないときは既定値を返す

- **ID**: UT-SET-001
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### 概要

空のストアで、未設定の値が `null`、しきい値が既定の 0.50 になることを確認する。

### 前提条件

- 空のストア

### 入力

- `repo.current()`

### 期待結果

- フォルダ URI・フォルダ名・リージョン・バケット・ベースフォルダ・ID プール ID・ゲスト ID がすべて `null`
- `confidenceThreshold == 0.50f`（`Settings.DEFAULT_THRESHOLD`）
- `isComplete == false`

## UT-SET-002 saveS3 は S3 の 5 項目を保存する

- **ID**: UT-SET-002
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

リージョン・バケット・ベースフォルダ・ID プール ID・しきい値が読み出せることを確認する。

### 前提条件

- 空のストア

### 入力

- `saveS3(標準の S3Settings)` → `current()`

### 期待結果

- 5 項目が保存した値と等しい（しきい値は `0.55f` のまま）
- フォルダとゲスト ID は `null` のまま

## UT-SET-003 saveTargetFolder はフォルダの URI と名前だけを保存する

- **ID**: UT-SET-003
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

フォルダの保存が S3 の項目に影響しないことを確認する。

### 前提条件

- `saveS3(標準)` 済み

### 入力

- `saveTargetFolder("content://tree/photos", "photos")` → `current()`

### 期待結果

- `targetFolderUri` / `targetFolderName` が保存した値
- S3 の 5 項目とゲスト ID は変わらない

## UT-SET-004 saveS3 は対象フォルダを変更しない

- **ID**: UT-SET-004
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### 概要

`saveSettings` がフォルダを扱わない（6-1）ことの裏づけとして、`saveS3` がフォルダのキーを触らないことを確認する。

### 前提条件

- `saveTargetFolder` 済み

### 入力

- `saveS3(標準)`

### 期待結果

- `targetFolderUri` / `targetFolderName` が保存前と同じ

## UT-SET-005 isComplete は 5 項目すべてが設定されたときだけ true

- **ID**: UT-SET-005
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

対象フォルダ・リージョン・バケット・ベースフォルダ・ID プール ID のどれか 1 つが欠けると false になることを確認する。

### 前提条件

- なし

### 入力

- `Settings` を直接組み立てる（`it.each`）。全部あり / 各 1 項目を `null` にした 5 通り / しきい値・フォルダ名・ゲスト ID だけ設定

### 期待結果

- 全部あり: `true`
- いずれか 1 つが `null`: `false`
- 必須 5 項目が `null` で、しきい値・フォルダ名・ゲスト ID だけ設定: `false`
- 必須 5 項目が設定済みならフォルダ名・ゲスト ID が `null` でも `true`
- 空文字は `null` ではないため設定済みとして扱う（入力チェックは `SettingsValidator` の責務）

## UT-SET-006 ID プールが変わると保存済みのゲスト ID をクリアする

- **ID**: UT-SET-006
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

古い ID プールのゲスト ID を使い続けないよう、同じ編集の中で消すことを確認する。

### 前提条件

- `saveS3(標準)` と `saveCognitoIdentityId("…guest-id-1")` 済み

### 入力

- `saveS3(標準の identityPoolId だけ別のプールに変えたもの)`

### 期待結果

- `cognitoIdentityId == null`
- 新しい ID プール ID が保存されている

## UT-SET-007 ID プールが同じならゲスト ID を残す

- **ID**: UT-SET-007
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

リージョン・バケット・しきい値だけを変えた保存では、ゲスト ID が維持されることを確認する。

### 前提条件

- UT-SET-006 と同じ

### 入力

- `saveS3(標準の bucket と threshold だけ変えたもの)`

### 期待結果

- `cognitoIdentityId == "…guest-id-1"` のまま
- 変更した項目は更新されている

## UT-SET-008 初めての saveS3 でも既存のゲスト ID はクリアされる

- **ID**: UT-SET-008
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

ID プール ID が未設定（`null`）から設定されるときも「変わった」と扱われ、残っていたゲスト ID が消えることを確認する。

### 前提条件

- ゲスト ID だけ保存済み（`saveS3` はまだ）

### 入力

- `saveS3(標準)`

### 期待結果

- `cognitoIdentityId == null`

## UT-SET-009 ゲスト ID の保存・上書き・クリア

- **ID**: UT-SET-009
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

`saveCognitoIdentityId` と `clearCognitoIdentityId` の基本動作を確認する。

### 前提条件

- 空のストア

### 入力

- `saveCognitoIdentityId("a")` → `saveCognitoIdentityId("b")` → `clearCognitoIdentityId()` → もう一度 `clearCognitoIdentityId()`

### 期待結果

- 順に `"a"`、`"b"`、`null`、`null`（クリアは冪等で例外にならない）
- ゲスト ID の保存・クリアは他の項目に影響しない

## UT-SET-010 しきい値は Float のまま往復できる

- **ID**: UT-SET-010
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

0.10・0.50・0.95 などの値が、桁落ちなく保存・復元されることを確認する。

### 前提条件

- なし

### 入力

- `confidenceThreshold = 0.10f / 0.55f / 0.95f` で `saveS3`（`it.each`）

### 期待結果

- `current().confidenceThreshold` が入力と `==` で等しい

## UT-SET-011 settings Flow は保存のたびに最新の値を流す

- **ID**: UT-SET-011
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

購読中に保存すると、新しい `Settings` が流れてくることを確認する。

### 前提条件

- `settings` を購読し、値をリストに集める（`TestScope`）

### 入力

- `saveTargetFolder` → `saveS3`

### 期待結果

- 最初に既定値の `Settings`、その後に変更後の値が順に届く
- 最後の値が `current()` と等しい

## UT-SET-012 別のインスタンスでも同じファイルから同じ値を読める

- **ID**: UT-SET-012
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

保存した設定が、リポジトリ（とストア）を作り直しても残ることを確認する。

### 前提条件

- 保存後にストアのスコープを閉じ、同じファイルで新しいストアとリポジトリを作る

### 入力

- `current()`

### 期待結果

- 保存した全項目が復元される

## UT-SET-013 キー名が詳細設計 4-2 のとおりに固定されている

- **ID**: UT-SET-013
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

キー名の変更で利用者の保存済み設定が失われないことを確認する。

### 前提条件

- 8 項目すべてを保存する（`saveS3`、`saveTargetFolder`、`saveCognitoIdentityId`）

### 入力

- `store.data.first().asMap()` のキー名と型

### 期待結果

- キー名の集合が `target_folder_uri` / `target_folder_name` / `aws_region` / `bucket` / `base_prefix` / `identity_pool_id` / `confidence_threshold`（Float）/ `cognito_identity_id` と一致する
- 余分なキーがない

## UT-SET-014 同じ内容の saveS3 を繰り返しても結果が変わらない

- **ID**: UT-SET-014
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

同じ値の保存を 2 回行っても、ゲスト ID が消えず、値が変わらないことを確認する。

### 前提条件

- `saveS3(標準)` と `saveCognitoIdentityId` 済み

### 入力

- `saveS3(標準)` をもう一度

### 期待結果

- `current()` が 1 回目の保存後と等しい（ゲスト ID も残る）

## UT-SET-015 日本語・長い文字列・特殊文字のフォルダ名を保存できる

- **ID**: UT-SET-015
- **観点**: 文字コード・特殊文字
- **実行手段**: junit
- **理由**: -

### 概要

表示名に使うフォルダ名と URI が、そのまま保存・復元されることを確認する。

### 前提条件

- なし

### 入力

- `name="旅行 2026 📷 <b>"`、`uri="content://com.android.externalstorage.documents/tree/primary%3ADCIM%2F写真"`、300 文字の名前

### 期待結果

- 読み出した値が入力と完全に一致する

## 自動撮影の設定（O-05。2026-12-20 追加）

- 対象機能: 自動撮影（changes/20261220-auto-capture）
- 対象: `data/SettingsRepository.kt` の `autoCapture`（Flow）、`currentAutoCapture`、`saveAutoCapture`、`AutoCaptureSettings`、キー `auto_capture_enabled` / `auto_capture_labels`
- インプット: 詳細設計書 4-2（`auto_capture_enabled`: Boolean、既定 false。`auto_capture_labels`: String Set、既定 空。順序は持たない）。実装コメント: 自動撮影の設定は設定画面の保存と別で、一括処理を妨げない

### 追加分の方針

- 既存分と同じく、DataStore（Preferences）を実物のまま使い、テストごとの一時ファイル（`@TempDir`）と `TestScope` を渡す。素の JUnit 5 で JVM 上で実行する（実行手段: junit）。
- `labels` は Set であり、DataStore は順序を保たない。比較は集合の等価（順序を見ない）で行う。順序が必要な表示は `SnapSortModule` の責務（snap-sort-module.md）。
- キー名は利用者の設定が消えないよう固定されている（詳細設計 4-2）ため、ファイルの中身（`Preferences` のキー名と型）でも確認する。
- 対象外: モデルにないラベルを捨てる処理（`SnapSortModule`）、JS との変換（mappers.md）。

### 追加分のテストデータ方針

- 標準の自動撮影の設定: `AutoCaptureSettings(enabled = true, labels = setOf("dog","cat"))`。
- 既存の標準 `S3Settings` / フォルダ（本書の 2 章）を、独立性の確認に使う。
- テストごとに新しい一時ファイルでストアを作り、順序依存をなくす。

## UT-SET-016 何も保存していないときは、オフ・ラベルなしを返す

- **ID**: UT-SET-016
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### 概要

空のストアと、自動撮影の設定を持たない旧バージョンのストア（S3 設定だけ保存済み）の両方で、既定値になることを確認する。

### 前提条件

- A: 空のストア
- B: `saveS3`・`saveTargetFolder` だけ保存済み

### 入力

- `repo.currentAutoCapture()` と、`repo.autoCapture.first()`

### 期待結果

- 両方で `AutoCaptureSettings(enabled = false, labels = emptySet())`

## UT-SET-017 saveAutoCapture で保存した設定を、同じ内容で読み出せる

- **ID**: UT-SET-017
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

保存と読み出しの往復を確認する。

### 前提条件

- 空のストア

### 入力

- `saveAutoCapture(AutoCaptureSettings(true, setOf("dog","cat")))` → `currentAutoCapture()`

### 期待結果

- `enabled == true`、`labels == setOf("dog","cat")`（集合として等しい）

## UT-SET-018 上書きできる（オン→オフ、ラベルの置き換え、空にする）

- **ID**: UT-SET-018
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

2 回目の保存が 1 回目を完全に置き換えること（ラベルが足されない）を確認する。

### 前提条件

- `AutoCaptureSettings(true, setOf("dog","cat"))` を保存済み

### 入力

- A: `AutoCaptureSettings(false, setOf("dog","cat"))`
- B: `AutoCaptureSettings(true, setOf("person"))`
- C: `AutoCaptureSettings(false, emptySet())`

（それぞれ独立に、保存済みの状態から保存して読み出す）

### 期待結果

- A: `enabled == false`、ラベルは維持
- B: ラベルが `{"person"}` のみ（`dog`・`cat` は残らない）
- C: `labels` が空集合（キーが空のまま読める）、`enabled == false`

## UT-SET-019 キー名と型が詳細設計 4-2 のとおりに固定されている

- **ID**: UT-SET-019
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

保存したファイルの `Preferences` に、`auto_capture_enabled`（Boolean）と `auto_capture_labels`（String Set）で入っていることを確認する。

### 前提条件

- `saveAutoCapture(AutoCaptureSettings(true, setOf("dog","cat")))` 済み

### 入力

- ストアの `data.first()`（`Preferences`）から、`booleanPreferencesKey("auto_capture_enabled")` と `stringSetPreferencesKey("auto_capture_labels")` を読む

### 期待結果

- `true` と `setOf("dog","cat")`

## UT-SET-020 自動撮影の設定は、S3 設定・フォルダ・ゲスト ID と互いに影響しない

- **ID**: UT-SET-020
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### 概要

`saveAutoCapture` が既存の設定を変えず、`saveS3`・`saveTargetFolder`・`saveCognitoIdentityId` / `clearCognitoIdentityId` が自動撮影の設定を変えないことを確認する。ID プールの変更によるゲスト ID のクリア（UT-SET-006）にも巻き込まれない。

### 前提条件

- 標準の S3 設定・フォルダ・ゲスト ID と、標準の自動撮影の設定を保存済み

### 入力

- A: `saveAutoCapture(AutoCaptureSettings(false, setOf("cat")))` の後に `current()`
- B: `saveS3(別の ID プール)`・`saveTargetFolder(…)`・`clearCognitoIdentityId()` の後に `currentAutoCapture()`

### 期待結果

- A: `current()` のフォルダ・S3 の 5 項目・ゲスト ID・しきい値が変わらない（`isComplete` も同じ）
- B: `currentAutoCapture()` が標準の自動撮影の設定のまま

## UT-SET-021 enabled と labels は 1 回の書き込みで同時に変わる

- **ID**: UT-SET-021
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

`saveAutoCapture` が 1 回の `edit` で両方を書くため、`autoCapture` の Flow が「新しい enabled と古い labels」のような中途半端な値を流さないことを確認する。

### 前提条件

- `AutoCaptureSettings(false, setOf("dog"))` を保存済み。Flow の流す値をすべて記録する

### 入力

- `saveAutoCapture(AutoCaptureSettings(true, setOf("cat")))`

### 期待結果

- 記録された値が `(false,{"dog"})` → `(true,{"cat"})` の 2 つだけ（`(true,{"dog"})` や `(false,{"cat"})` を含まない）

## UT-SET-022 autoCapture の Flow は保存のたびに最新の値を流す

- **ID**: UT-SET-022
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

購読中に保存されるたび、新しい値が流れ、続けて同じ値を保存しても結果が変わらないことを確認する。

### 前提条件

- Flow を購読して値を記録する

### 入力

- 保存 3 回: `(true,{"dog"})`、`(true,{"dog"})`（同じ）、`(false,{"dog"})`

### 期待結果

- 最後に流れた値が `(false,{"dog"})`
- 初期値（`(false,{})`）の後、`(true,{"dog"})`、`(false,{"dog"})` が流れる（同じ内容の保存では結果が変わらない）

## UT-SET-023 別のインスタンスでも同じファイルから同じ値を読める

- **ID**: UT-SET-023
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

アプリの再起動を想定し、同じファイルを開いた別の `SettingsRepository` で自動撮影の設定が復元されることを確認する（受け入れ条件: 再起動しても選んだ内容が残る）。

### 前提条件

- 1 つ目のインスタンスで標準の自動撮影の設定を保存し、ストアを閉じる

### 入力

- 同じ一時ファイルから新しいストア・`SettingsRepository` を作り、`currentAutoCapture()`

### 期待結果

- `AutoCaptureSettings(true, setOf("dog","cat"))`

## UT-SET-024 日本語・空白・記号を含むラベルと、80 件のラベルを保存できる

- **ID**: UT-SET-024
- **観点**: 文字コード・特殊文字
- **実行手段**: junit
- **理由**: -

### 概要

独自モデルのラベル名と、COCO 80 クラスすべてを選んだ場合を、欠けや文字化けなく往復できることを確認する。

### 前提条件

- A: `setOf("猫","traffic light","a,b","🐱")`
- B: `COCO 80 クラスの名前すべて（テストデータとして固定の 80 個）`

### 入力

- `saveAutoCapture(AutoCaptureSettings(true, labels))` → `currentAutoCapture()`

### 期待結果

- A・B とも、読み出した `labels` が保存した集合と等しい（B は 80 件）


## 2026-12-21 additions (O-06)

- Feature: UI language (changes/20261221-ui-language)
- Target: `data/SettingsRepository.kt` (`language` Flow, `currentLanguage()`, `saveLanguage(AppLanguage)`, the `app_language` key)
- Input: detailed design 4-2 (`app_language`: string `auto` / `ja` / `en`, default `auto`), 1-9
- Language of this section: English (user decision 2026-12-21).

### Policy of the added cases

- Same as above: real DataStore (Preferences) on a temporary file per test, plain JUnit 5 on the JVM (execution method: junit).
- To write a value the repository would never write (an unknown stored value), the test writes directly to the same DataStore with `store.edit { it[stringPreferencesKey("app_language")] = "fr" }`.

## UT-SET-025 nothing saved: the language is AUTO

- **ID**: UT-SET-025
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### Summary

A fresh install follows the phone's language.

### Preconditions

- A new empty store

### Input

- `currentLanguage()` and the first value of the `language` Flow

### Expected result

- Both are `AppLanguage.AUTO`

## UT-SET-026 a saved language is read back (ja, en, auto)

- **ID**: UT-SET-026
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### Summary

Round trip of all three values, with overwrite in any order.

### Preconditions

- A new empty store

### Input

- `saveLanguage(JA)` then read; `saveLanguage(EN)` then read; `saveLanguage(AUTO)` then read (`@ParameterizedTest` for the single saves, one sequence test for the overwrites)

### Expected result

- `currentLanguage()` returns the saved value each time
- The sequence `JA → EN → AUTO → JA` ends with `JA`; `AUTO` after `EN` goes back to `AUTO` (it is stored, not removed)

## UT-SET-027 an unknown stored value is read as AUTO

- **ID**: UT-SET-027
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### Summary

A damaged or future value must not break the app or force a language.

### Preconditions

- The key `app_language` is written directly with the value

### Input

- `"fr"` / `"JA"` / `"ja-JP"` / `""` (`@ParameterizedTest`)

### Expected result

- `currentLanguage()` is `AUTO`, and the Flow emits `AUTO`, no exception

## UT-SET-028 the key name and type are fixed as in design 4-2

- **ID**: UT-SET-028
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### Summary

The key is `app_language` and holds the plain string of `AppLanguage.js` (changing it would reset every user's choice).

### Preconditions

- None

### Input

- `saveLanguage(JA)`, then read the raw Preferences

### Expected result

- The raw Preferences contain a string key named `app_language` with the value `"ja"`; with `saveLanguage(EN)` the value is `"en"`, with `AUTO` it is `"auto"`

## UT-SET-029 the language is independent from the other settings

- **ID**: UT-SET-029
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### Summary

Saving the language does not change S3, folder, guest ID or auto-capture settings, and saving those does not change the language.

### Preconditions

- The standard S3 settings, folder, guest ID and `AutoCaptureSettings(true, setOf("dog"))` saved, and the language `EN`

### Input

- `saveLanguage(JA)`; then (in a second case) `saveS3`, `saveTargetFolder`, `saveCognitoIdentityId`, `saveAutoCapture` with new values

### Expected result

- After `saveLanguage(JA)`: all other values are unchanged and the Cognito guest ID is not cleared
- After the other saves: `currentLanguage()` is still `EN`

## UT-SET-030 the language Flow emits after every save

- **ID**: UT-SET-030
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### Summary

A subscriber sees every change; the same value saved twice does not break the Flow.

### Preconditions

- A collector on `language` started on `TestScope`

### Input

- `saveLanguage(JA)`, `saveLanguage(EN)`, `saveLanguage(EN)`, `saveLanguage(AUTO)`

### Expected result

- The collected values, after removing the repeated value that the Flow itself may drop, start with `AUTO` (the initial value) and end with `AUTO`, and contain `JA` and `EN` in this order
- `currentLanguage()` equals the last collected value

## UT-SET-031 another instance reads the same language from the same file

- **ID**: UT-SET-031
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### Summary

The value is persisted in the file, not held in the repository object (the batch worker, a separate object, reads it once per run).

### Preconditions

- Two repositories over stores created for the same file (the first store is closed before the second is opened, as in UT-SET-012)

### Input

- `saveLanguage(JA)` on the first; `currentLanguage()` on the second

### Expected result

- `JA`
