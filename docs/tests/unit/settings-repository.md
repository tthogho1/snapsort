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
