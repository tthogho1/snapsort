# 単体テスト仕様書: SnapSortModule（getModelInfo）

- 作成日: 2026-12-05
- 対象機能: 分類の中核（changes/20261205-classification-core）
- 対象: `bridge/SnapSortModule.kt`（`getModelInfo`、`getName`、`invalidate`）。本機能では `getModelInfo` のみ実装済み
- インプット: 詳細設計書 2-4（SnapSortModule）、3-1（`Dispatchers.IO`・`invalidate()` で取り消し）、3-2（TurboModule のエラー: 想定内は `promise.reject(code, message)`、想定外は `E_UNEXPECTED`、`CancellationException` は再送出）、6-1（Codegen 仕様 ModelInfo）

## 1. テスト方針

- `ReactApplicationContext`・`Promise`・`Arguments` に依存するため、JUnit 5 + Robolectric + MockK で JVM 上で実行する（実行手段: junit）。端末・Metro は使わない。
- `ReactApplicationContext` は Robolectric のアプリケーションコンテキストから生成し、`assets` を差し替えたもの（MockK の `AssetManager` を返すサブクラス、または `spyk`）を使う。`ModelLoader` の読み込みロジック自体は model-loader.md で確認済みのため、ここでは `getModelInfo` の接続（変換・resolve/reject）に絞る。
- `Arguments.createMap()` はネイティブライブラリ（SoLoader）を必要とするため、`mockkStatic(Arguments::class)` で、`putString` / `putInt` を記録するフェイクのマップに差し替える。
- 処理は `Dispatchers.IO` 上で非同期に実行されるため、`verify(timeout = 5000)` で完了を待つ。固定の `sleep` は使わない。
- 対象外: ネイティブ側の Codegen 生成物（`NativeSnapSortSpec`）の型整合（ビルドで検証）、JS からの実呼び出し（結合・総合）、`getModelInfo` 以外のメソッド（後続機能）。

## 2. テストデータ方針

- assets のモック内容は model-loader.md の標準（標準 `model.json`＋ラベル 3 件）を使う。`numClasses=3`、`inputSize=640` 等はそこから決まる。
- 標準 `model.json` の `name="yolo26n-coco"`, `version="1"`。
- テストごとにモジュールと Promise のモックを新規に作り、`@AfterEach` で `unmockkAll()` する。

## 3. テストケース

## UT-MOD-001 getModelInfo は name・version・numClasses・inputSize を resolve する

- **ID**: UT-MOD-001
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

assets のモデル情報が、JS に渡すマップの 4 項目として resolve されることを確認する。

### 前提条件

- assets モック: 標準 `model.json`（`inputSize=640`）とラベル 3 件
- `Arguments.createMap()` を記録用のフェイクに差し替え済み

### 入力

- `module.getModelInfo(promise)`

### 期待結果

- `promise.resolve` が 1 回、引数のマップが `name="yolo26n-coco"`, `version="1"`, `numClasses=3`, `inputSize=640`
- `promise.reject` が呼ばれない
- マップのキーはこの 4 つだけ（設計書 6-1 の ModelInfo と一致）

## UT-MOD-002 numClasses はラベルの行数と一致する

- **ID**: UT-MOD-002
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

ラベルが 1 件・80 件のとき、`numClasses` がその件数になることを確認する。

### 前提条件

- assets モックのラベルを 1 件 / 80 件（`label0`〜`label79`）に差し替える

### 入力

- `getModelInfo(promise)`

### 期待結果

- `numClasses` が 1 / 80

## UT-MOD-003 モデル設定が不正な場合は MODEL_INVALID で reject する

- **ID**: UT-MOD-003
- **観点**: エラー出力
- **実行手段**: junit
- **理由**: -

### 概要

`AppException` が、そのエラーコード文字列・メッセージ・原因とともに `reject` されることを確認する。

### 前提条件

- assets モック: A: `model.json` が存在しない（`IOException`）。B: `model.json` が不正。C: ラベルが空

### 入力

- `getModelInfo(promise)`

### 期待結果

- A・B・C いずれも `promise.reject("MODEL_INVALID", <空でないメッセージ>, <AppException>)` が 1 回
- `promise.resolve` が呼ばれない

## UT-MOD-004 想定外の例外は E_UNEXPECTED で reject する

- **ID**: UT-MOD-004
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`AppException` 以外の例外（`RuntimeException` など）が握りつぶされず、`E_UNEXPECTED` で reject されることを確認する。

### 前提条件

- assets モック: `open` が `IllegalStateException("boom")` を投げる

### 入力

- `getModelInfo(promise)`

### 期待結果

- `promise.reject("E_UNEXPECTED", "boom", <IllegalStateException>)` が 1 回
- `resolve` は呼ばれない

## UT-MOD-005 resolve か reject のどちらか一方だけが 1 回呼ばれる

- **ID**: UT-MOD-005
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

成功・失敗のそれぞれで、Promise が二重に決着しないことを確認する。

### 前提条件

- UT-MOD-001（成功）と UT-MOD-003-A（失敗）の構成

### 入力

- `getModelInfo(promise)` を 1 回ずつ

### 期待結果

- 成功: `resolve` 1 回・`reject` 0 回。失敗: `resolve` 0 回・`reject` 1 回
- 完了後しばらく待っても（500 ms）追加の呼び出しがない

## UT-MOD-006 getModelInfo は呼び出しスレッドをブロックせず IO スレッドで処理する

- **ID**: UT-MOD-006
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

設計書 3-1（TurboModule の関数は `Dispatchers.IO` で処理）に従い、assets の読み込みが呼び出しスレッドとは別のスレッドで行われることを確認する。

### 前提条件

- assets モックの `open` 呼び出し時のスレッド名を記録する

### 入力

- テストスレッドから `getModelInfo(promise)`

### 期待結果

- 記録したスレッドがテストスレッドと異なり、名前が `DefaultDispatcher-worker-` で始まること（`Dispatchers.IO` のワーカー）

## UT-MOD-007 invalidate 後に getModelInfo を呼んでも Promise は決着しない

- **ID**: UT-MOD-007
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

`invalidate()` でスコープが取り消された後は、処理が実行されず、`CancellationException` が reject に変換されない（取り消しを握りつぶさない。設計書 3-2）ことを確認する。

### 前提条件

- `module.invalidate()` を先に呼ぶ

### 入力

- `getModelInfo(promise)`

### 期待結果

- 1 秒待っても `promise.resolve` / `promise.reject` が呼ばれない
- assets の `open` が呼ばれない
- 例外は送出されない

### 備考

「呼ばれないこと」の検証のため、固定時間の待機を伴う（非決定的なテストにしないよう、待機は否定の確認にのみ使う）。

## UT-MOD-008 モジュール名は SnapSort である

- **ID**: UT-MOD-008
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

JS 側の `TurboModuleRegistry.getEnforcing('SnapSort')` と一致するモジュール名が固定されていることを確認する。

### 前提条件

- なし

### 入力

- `module.getName()`、`SnapSortModule.NAME`

### 期待結果

- どちらも `"SnapSort"`

## UT-MOD-009 getModelInfo を連続して呼んでも毎回独立して結果を返す

- **ID**: UT-MOD-009
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

同じモジュールで複数回呼んだとき、状態を持ち越さず、それぞれの Promise が正しく resolve されることを確認する。

### 前提条件

- UT-MOD-001 の構成。Promise を 3 つ用意

### 入力

- `getModelInfo(p1)`、`getModelInfo(p2)`、`getModelInfo(p3)` を続けて呼ぶ

### 期待結果

- 3 つとも同じ内容で resolve される（各 1 回）

## 設定・フォルダ選択・接続テスト・一括処理・進捗イベント（2026-12-06 追加）

- 対象機能: 設定と一括処理・送信（changes/20261206-settings-batch-upload）
- 対象: `bridge/SnapSortModule.kt` の `getSettings`、`saveSettings`、`pickTargetFolder`（`ActivityEventListener` を含む）、`testConnection`、`startBatch`、`cancelBatch`、`getBatchStatus`、`initialize`（進捗イベント `onBatchProgress`）、`addListener` / `removeListeners`
- インプット: 詳細設計書 1-1（進捗通知。`observeLatest`・`distinctUntilChanged`・`conflate`・送信失敗でも購読を続ける）、1-7（設定画面のシーケンス）、2-4（SnapSortModule の責務）、3-2（エラー処理）、5-2-2（`E_BATCH_RUNNING`・`E_PICK_FAILED`・`E_NO_ACTIVITY`・`E_UNEXPECTED`）、6-1（Codegen 仕様）

### 追加分の方針

- 既存分と同じく JUnit 5 + Robolectric + MockK で JVM 上で実行する（実行手段: junit）。`Arguments.createMap()` / `createArray()` は記録用のフェイクに差し替える（mappers.md と同じ。マップの組み立ては `Mappers` の責務なので、ここでは「どの `Mappers` の結果が resolve されるか」を、キーと値の抜粋で確認する）。
- 依存は `ServiceLocator`（`object`）を `mockkObject(ServiceLocator)` で差し替える: `settings`（`SettingsRepository`）、`scheduler`（`BatchScheduler`）、`credentials`（`CognitoCredentialsProvider`）、`database.batchRunDao()`（`BatchRunDao`。`observeLatest()` は `MutableSharedFlow` / `MutableStateFlow` で、`latest()` は固定値）、`logger`（記録用 `Sink` の `AppLogger`）、`clock`（`zone() = Asia/Tokyo`）。`SafFolderAccess` は `ContentResolver.persistedUriPermissions` を差し替えた Robolectric の `ContentResolver`（`shadowOf`）で確認する。
- `pickTargetFolder` は、`reactApplicationContext.currentActivity` を MockK の `Activity` に差し替え、`startActivityForResult` に渡された `Intent` と requestCode を捕捉する。結果は、登録された `ActivityEventListener`（`addActivityEventListener` で渡されたもの）の `onActivityResult(activity, requestCode, resultCode, data)` を直接呼んで再現する。フォルダの名前は `DocumentFile.fromTreeUri` を `mockkStatic` で差し替える。
- 非同期の完了は `verify(timeout = 5000)` で待つ（固定の `sleep` は使わない）。進捗イベントは `emitDeviceEvent` の呼び出しを `verify(timeout = 5000)` で確認する（`ReactApplicationContext.emitDeviceEvent` は `spyk` で記録）。
- 例外の規約: 想定内（`AppException`）は `reject(code.code, message, e)`、それ以外は `E_UNEXPECTED` で reject しログを ERROR で出す。`CancellationException` は reject に変換しない。
- 対象外: `BatchScheduler` / `SettingsValidator` / `CognitoCredentialsProvider` の中身（各仕様書）、SAF の実フォルダ選択（android-instrumented・総合）、JS 側の受け取り（jest）。

### 追加分のテストデータ方針

- 有効な `SettingsInput` マップ: `awsRegion="ap-northeast-1"`, `bucket="snapsort-photos"`, `basePrefix="snapsort"`, `identityPoolId="ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef"`, `confidenceThreshold=0.5`。
- フォルダ URI: `content://com.android.externalstorage.documents/tree/primary%3ADCIM%2FA`（新）、`…%2FB`（以前）。フォルダ名: `"A"`。
- `BatchRunEntity`: `runId="run-1"`, `state=RUNNING`, `total=10`, `uploaded=5`, `failed=2`, `unknownCount=1`, `startedAt`=固定。進捗イベントの確認用に `state` と件数を変えた行を複数用意する。

## UT-MOD-010 getSettings は保存済みの設定を JS の形で resolve する

- **ID**: UT-MOD-010
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

`SettingsRepository.current()` の結果が `Mappers.settings` を通して resolve され、ゲスト ID を含まないことを確認する。

### 前提条件

- `settings.current()` が標準の `Settings`（`cognitoIdentityId` あり）を返す

### 入力

- `module.getSettings(promise)`

### 期待結果

- `promise.resolve` が 1 回、マップに `targetFolderUri`・`awsRegion` など 7 項目があり、`cognitoIdentityId` はない
- `reject` なし

## UT-MOD-011 saveSettings は検証に通れば保存して { ok: true, errors: [] } を resolve する

- **ID**: UT-MOD-011
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

標準の保存の経路（権限あり・検証 OK・保存・INFO ログ）を確認する。

### 前提条件

- `scheduler.isActive() = false`、保存済みの `targetFolderUri` があり、そのフォルダの永続権限（読み取り）が付いている。有効な入力

### 入力

- `module.saveSettings(input, promise)`

### 期待結果

- `settings.saveS3(S3Settings(…, 0.5f))` が 1 回（値は検証済み・トリム済み）
- `resolve` のマップが `ok=true`、`errors` が空の配列
- INFO ログに「settings saved」と ID プール ID の末尾 4 文字（`…cdef`）が含まれ、ID プール ID の全体は含まれない
- `reject` なし

## UT-MOD-012 saveSettings は検証エラーを resolve で返し、保存しない

- **ID**: UT-MOD-012
- **観点**: エラー出力
- **実行手段**: junit
- **理由**: -

### 概要

入力エラーは reject ではなく `{ ok:false, errors }` の resolve であることを確認する。

### 前提条件

- 権限あり。入力の `awsRegion="tokyo"`、`bucket=""`

### 入力

- `module.saveSettings(input, promise)`

### 期待結果

- `resolve` のマップが `ok=false`、`errors` が `[{field:"awsRegion", code:"V_REGION_FORMAT"}, {field:"bucket", code:"V_REQUIRED"}]`
- `saveS3` が呼ばれない
- `reject` なし

## UT-MOD-013 saveSettings は保存済みフォルダの永続権限の有無を hasFolder として検証に渡す

- **ID**: UT-MOD-013
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

フォルダ未設定・設定済みだが権限なし・権限ありの 3 通りで、`V_FOLDER_REQUIRED` の有無が変わることを確認する。

### 前提条件

- A: `targetFolderUri = null`。B: URI あり、`persistedUriPermissions` に含まれない。C: URI あり、読み取り権限が永続化されている。入力は有効

### 入力

- `module.saveSettings(input, promise)`（A・B・C）

### 期待結果

- A・B: `ok=false`、`errors` に `{field:"targetFolderUri", code:"V_FOLDER_REQUIRED"}` が含まれ、`saveS3` は呼ばれない
- C: `ok=true`、`saveS3` が 1 回

## UT-MOD-014 saveSettings は一括処理の実行中は E_BATCH_RUNNING で reject する

- **ID**: UT-MOD-014
- **観点**: エラー出力
- **実行手段**: junit
- **理由**: -

### 概要

実行中は設定の変更を拒否し、検証も保存も行わないことを確認する。

### 前提条件

- `scheduler.isActive() = true`。入力は有効

### 入力

- `module.saveSettings(input, promise)`

### 期待結果

- `promise.reject("E_BATCH_RUNNING", <空でないメッセージ>, <AppException>)` が 1 回
- `saveS3` が呼ばれず、`resolve` なし

## UT-MOD-015 saveSettings の保存で想定外の例外が起きたら E_UNEXPECTED で reject する

- **ID**: UT-MOD-015
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`saveS3` が `IOException` を投げた場合を確認する。

### 前提条件

- `settings.saveS3` が `IOException("disk full")`

### 入力

- `module.saveSettings(input, promise)`

### 期待結果

- `promise.reject("E_UNEXPECTED", "disk full", <IOException>)` が 1 回
- ERROR ログが 1 件（コード `E_UNEXPECTED`）

## UT-MOD-016 saveSettings は JS の入力の欠けや null を null として検証に渡す

- **ID**: UT-MOD-016
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### 概要

キーのない項目・null の項目が `V_REQUIRED` になる（例外にならない）ことを確認する。

### 前提条件

- 権限あり。入力: 空のマップ

### 入力

- `module.saveSettings(emptyMap, promise)`

### 期待結果

- `resolve` が `ok=false`、`errors` が `awsRegion`・`bucket`・`basePrefix`・`identityPoolId`・`confidenceThreshold` の 5 件すべて `V_REQUIRED`
- `reject` なし

## UT-MOD-017 pickTargetFolder は Activity がなければ E_NO_ACTIVITY で reject する

- **ID**: UT-MOD-017
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

`currentActivity = null` のとき、画面を開かずに即 reject することを確認する。

### 前提条件

- `reactApplicationContext.currentActivity = null`

### 入力

- `module.pickTargetFolder(promise)`

### 期待結果

- `promise.reject("E_NO_ACTIVITY", "no activity")` が 1 回
- `startActivityForResult` が呼ばれない

## UT-MOD-018 pickTargetFolder はフォルダ選択画面を、永続化できる権限付きで開く

- **ID**: UT-MOD-018
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`ACTION_OPEN_DOCUMENT_TREE` の Intent とフラグ、リクエストコードを確認する。

### 前提条件

- Activity あり

### 入力

- `module.pickTargetFolder(promise)`

### 期待結果

- `startActivityForResult` が 1 回、Intent の action が `Intent.ACTION_OPEN_DOCUMENT_TREE`
- フラグに `READ`・`WRITE`・`PERSISTABLE`・`PREFIX` の各 `FLAG_GRANT_*_URI_PERMISSION` が含まれる
- リクエストコードが `0x5a5a`
- この時点では `resolve` / `reject` は呼ばれない（結果待ち）

## UT-MOD-019 画面を開けなければ E_PICK_FAILED で reject し、保留を解く

- **ID**: UT-MOD-019
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`startActivityForResult` が例外を投げた場合を確認する。

### 前提条件

- `startActivityForResult` が `ActivityNotFoundException("no picker")`

### 入力

- `module.pickTargetFolder(promise)` → その後、`onActivityResult(0x5a5a, RESULT_OK, data)` を呼ぶ

### 期待結果

- `promise.reject("E_PICK_FAILED", "no picker", <例外>)` が 1 回、ERROR ログ 1 件
- 後続の `onActivityResult` で、この Promise が二重に決着しない

## UT-MOD-020 選択を取り消したら null を resolve する

- **ID**: UT-MOD-020
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`RESULT_CANCELED`、および `RESULT_OK` でも URI がない（`data = null` / `data.data = null`）場合を確認する。

### 前提条件

- `pickTargetFolder` 呼び出し済み（保留中）

### 入力

- `onActivityResult(activity, 0x5a5a, RESULT_CANCELED, null)` / `(…, RESULT_OK, null)` / `(…, RESULT_OK, Intent())`（`it.each`）

### 期待結果

- `promise.resolve(null)` が 1 回
- `takePersistableUriPermission`・`saveTargetFolder` が呼ばれない。`isActive` も問い合わせない

## UT-MOD-021 フォルダを選ぶと権限を永続化して保存し、{ uri, name } を resolve する

- **ID**: UT-MOD-021
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

標準の経路を確認する（以前のフォルダなし）。

### 前提条件

- `pickTargetFolder` 呼び出し済み。`scheduler.isActive() = false`。保存済みフォルダなし。`DocumentFile.fromTreeUri(...).name = "A"`

### 入力

- `onActivityResult(activity, 0x5a5a, RESULT_OK, Intent().setData(新 URI))`

### 期待結果

- `contentResolver.takePersistableUriPermission(新 URI, READ or WRITE)` が 1 回
- `settings.saveTargetFolder(新 URI の文字列, "A")` が 1 回
- `resolve` のマップが `uri=<新 URI の文字列>`、`name="A"`
- INFO ログ（`target folder set: A`）が 1 件

## UT-MOD-022 以前のフォルダの権限を解放するのは、別のフォルダで権限が残っているときだけ

- **ID**: UT-MOD-022
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

フォルダを選び直したときの `releasePersistableUriPermission` の呼び出し条件を確認する。

### 前提条件

- 保存済みのフォルダ（以前）。`it.each` で次の 3 通り: A: 以前 ≠ 新、以前の永続権限あり。B: 以前 == 新（同じフォルダを選び直す）。C: 以前 ≠ 新だが、以前の永続権限は既にない

### 入力

- 新しい URI を選ぶ `onActivityResult`

### 期待結果

- A: `releasePersistableUriPermission(以前, READ or WRITE)` が 1 回
- B・C: 呼ばれない
- A・B・C とも、新フォルダの `takePersistableUriPermission` が呼ばれ、`saveTargetFolder` が 1 回、`resolve` される

## UT-MOD-023 フォルダ名は DocumentFile の名前、なければ URI の末尾、なければ URI 全体

- **ID**: UT-MOD-023
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

名前の決定の 3 段のフォールバックを確認する。

### 前提条件

- A: `DocumentFile.fromTreeUri(...)?.name = "A"`。B: `fromTreeUri` が `null`。C: `fromTreeUri` が `null` かつ URI の `lastPathSegment` が `null`（`content://x` のような URI）

### 入力

- 新しい URI を選ぶ `onActivityResult`

### 期待結果

- A: `"A"`。B: `uri.lastPathSegment`（例: `primary:DCIM/A`）。C: `uri.toString()`
- いずれも `saveTargetFolder` と resolve の名前が一致する

## UT-MOD-024 一括処理の実行中にフォルダを選ばれたら E_BATCH_RUNNING で reject し、権限に触れない

- **ID**: UT-MOD-024
- **観点**: エラー出力
- **実行手段**: junit
- **理由**: -

### 概要

実行中のフォルダの権限を解放してしまわないことを確認する（詳細設計 1-7）。

### 前提条件

- `pickTargetFolder` 呼び出し済み。選択画面から結果が返る時点で `scheduler.isActive() = true`。保存済みの以前のフォルダあり

### 入力

- 新しい URI を選ぶ `onActivityResult`

### 期待結果

- `promise.reject("E_BATCH_RUNNING", …)` が 1 回
- `takePersistableUriPermission`・`releasePersistableUriPermission`・`saveTargetFolder` のいずれも呼ばれない
- 保存済みのフォルダの設定は変わらない

## UT-MOD-025 権限を永続化できなければ E_PICK_FAILED で reject し、保存しない

- **ID**: UT-MOD-025
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`takePersistableUriPermission` の `SecurityException` を確認する。

### 前提条件

- `takePersistableUriPermission` が `SecurityException`

### 入力

- 新しい URI を選ぶ `onActivityResult`

### 期待結果

- `promise.reject("E_PICK_FAILED", "cannot keep access to the folder", <AppException>)` が 1 回（原因に `SecurityException`）
- `saveTargetFolder` が呼ばれず、以前のフォルダの権限も解放されない

## UT-MOD-026 以前のフォルダの権限の解放に失敗しても選択自体は成功させる

- **ID**: UT-MOD-026
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`releasePersistableUriPermission` の `SecurityException` が WARN ログになり、保存・resolve が続くことを確認する。

### 前提条件

- UT-MOD-022-A の構成で、`releasePersistableUriPermission` が `SecurityException("gone")`

### 入力

- 新しい URI を選ぶ `onActivityResult`

### 期待結果

- WARN ログが 1 件（`could not release the previous folder: gone`）
- `saveTargetFolder` が 1 回、`resolve` が 1 回、`reject` なし

## UT-MOD-027 別のリクエストコード、または保留がないときの結果は無視する

- **ID**: UT-MOD-027
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

他の Activity 結果や、二重の結果を処理しないことを確認する。

### 前提条件

- A: 保留中で、リクエストコードが `0x5a5a` 以外。B: `pickTargetFolder` を呼ばずに `0x5a5a` の結果が来る。C: 結果を 1 回処理した後に、もう一度同じ結果が来る

### 入力

- `onActivityResult(activity, requestCode, RESULT_OK, data)`

### 期待結果

- A: Promise は決着しない（その後、正しいコードで決着できる）
- B: 何も起きず、例外にもならない
- C: 2 回目は何もしない（`resolve` は合計 1 回、`saveTargetFolder` も 1 回）

## UT-MOD-028 選択中にもう一度 pickTargetFolder を呼ぶと、前の Promise を reject する

- **ID**: UT-MOD-028
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

保留できるフォルダ選択は 1 つだけで、後の呼び出しが優先されることを確認する。

### 前提条件

- Promise p1 で 1 回目を呼び出し済み（保留中）

### 入力

- Promise p2 で `pickTargetFolder` → `onActivityResult(RESULT_OK, 新 URI)`

### 期待結果

- p1: `reject("E_PICK_FAILED", "another folder pick started")` が 1 回
- p2: 結果で resolve される（p1 は resolve されない）

## UT-MOD-029 invalidate でリスナーと保留中の選択を片付ける

- **ID**: UT-MOD-029
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

`invalidate()` 後に、リスナーが解除され、保留中の結果が処理されないことを確認する。

### 前提条件

- `pickTargetFolder` 呼び出し済み（保留中）

### 入力

- `module.invalidate()` → 登録済みリスナーの `onActivityResult(0x5a5a, RESULT_OK, 新 URI)`

### 期待結果

- `removeActivityEventListener(<登録時と同じリスナー>)` が 1 回
- その後の結果で `resolve` / `reject` も `saveTargetFolder` も呼ばれない

## UT-MOD-030 testConnection は保存済みの設定でキャッシュを使わずに取得して { ok: true } を resolve する

- **ID**: UT-MOD-030
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

接続テストが `fresh()`（キャッシュ無視）を使い、成否だけを返すことを確認する。

### 前提条件

- `credentials.fresh()` が成功（認証情報を返す）

### 入力

- `module.testConnection(promise)`

### 期待結果

- `credentials.fresh()` が 1 回（`current()` は呼ばれない）
- `resolve` のマップが `ok=true`、`errorCode=null`
- 認証情報の内容は `resolve` にもログにも含まれない

## UT-MOD-031 認証情報を取得できなければ reject ではなく { ok: false, errorCode } を resolve する

- **ID**: UT-MOD-031
- **観点**: エラー出力
- **実行手段**: junit
- **理由**: -

### 概要

`CredentialsException`（一時的・非一時的のどちらも）が、`CREDENTIALS_ERROR` の結果になることを確認する。

### 前提条件

- `credentials.fresh()` が `CredentialsException(transient = false / true, "refused")`（`it.each`）

### 入力

- `module.testConnection(promise)`

### 期待結果

- `resolve` のマップが `ok=false`、`errorCode="CREDENTIALS_ERROR"`
- WARN ログが 1 件（`connection test failed: refused`、コード `CREDENTIALS_ERROR`）
- `reject` なし

## UT-MOD-032 testConnection の想定外の例外は E_UNEXPECTED で reject する

- **ID**: UT-MOD-032
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`CredentialsException` 以外（例: `IllegalStateException`）は接続失敗ではなく不具合として扱うことを確認する。

### 前提条件

- `credentials.fresh()` が `IllegalStateException("bug")`

### 入力

- `module.testConnection(promise)`

### 期待結果

- `promise.reject("E_UNEXPECTED", "bug", <例外>)` が 1 回、ERROR ログ 1 件

## UT-MOD-033 startBatch は enqueue の実行 ID を resolve する

- **ID**: UT-MOD-033
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

`scheduler.enqueue()` の戻り値がそのまま文字列として resolve されることを確認する。

### 前提条件

- `scheduler.enqueue()` が `"run-1"` を返す（2 回目の呼び出しも同じ ID を返す。二重起動の防止は batch-scheduler.md）

### 入力

- `module.startBatch(p1)`、`module.startBatch(p2)`

### 期待結果

- p1・p2 とも `resolve("run-1")` が 1 回
- `reject` なし

## UT-MOD-034 startBatch の失敗は E_UNEXPECTED で reject する

- **ID**: UT-MOD-034
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`enqueue()` が例外を投げた場合を確認する。

### 前提条件

- `scheduler.enqueue()` が `IllegalStateException("no work manager")`

### 入力

- `module.startBatch(promise)`

### 期待結果

- `promise.reject("E_UNEXPECTED", "no work manager", <例外>)` が 1 回

## UT-MOD-035 cancelBatch は取り消しを依頼して null を resolve する

- **ID**: UT-MOD-035
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

`scheduler.cancel()` の呼び出しと、戻り値が `Promise<void>`（`null`）であることを確認する。

### 前提条件

- `scheduler.cancel()` が正常終了

### 入力

- `module.cancelBatch(promise)`（有効な実行がない場合も同様）

### 期待結果

- `scheduler.cancel()` が 1 回、`promise.resolve(null)` が 1 回

## UT-MOD-036 cancelBatch の失敗は E_UNEXPECTED で reject する

- **ID**: UT-MOD-036
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`cancel()` が例外を投げた場合を確認する。

### 前提条件

- `scheduler.cancel()` が `RuntimeException("x")`

### 入力

- `module.cancelBatch(promise)`

### 期待結果

- `promise.reject("E_UNEXPECTED", "x", <例外>)` が 1 回

## UT-MOD-037 getBatchStatus は実行記録がなければ null を resolve する

- **ID**: UT-MOD-037
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### 概要

`batch_run` が空のとき（初回起動）を確認する。

### 前提条件

- `batchRunDao.latest()` が `null`

### 入力

- `module.getBatchStatus(promise)`

### 期待結果

- `promise.resolve(null)` が 1 回

## UT-MOD-038 getBatchStatus は最新の実行を JS の BatchStatus の形で resolve する

- **ID**: UT-MOD-038
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

最新の行の件数・`processed`・ISO 8601 の時刻が正しく渡ることを確認する。

### 前提条件

- `latest()` が標準の `BatchRunEntity`（`RUNNING`、`finishedAt=null`）。`clock.zone() = Asia/Tokyo`

### 入力

- `module.getBatchStatus(promise)`

### 期待結果

- `resolve` のマップが `runId="run-1"`、`state="RUNNING"`、`total=10`、`processed=7`、`uploaded=5`、`failed=2`、`unknown=1`、`startedAt` が `+09:00` の ISO 8601、`finishedAt=null`、`errorCode=null`

## UT-MOD-039 getBatchStatus の DB エラーは E_UNEXPECTED で reject する

- **ID**: UT-MOD-039
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

DAO が例外を投げた場合を確認する。

### 前提条件

- `latest()` が `IllegalStateException("db closed")`

### 入力

- `module.getBatchStatus(promise)`

### 期待結果

- `promise.reject("E_UNEXPECTED", "db closed", <例外>)` が 1 回

## UT-MOD-040 initialize 後、最新の実行記録が変わるたびに onBatchProgress を送る

- **ID**: UT-MOD-040
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

`observeLatest()` の各値が、イベント名 `onBatchProgress` と JS の `BatchStatus` の形で送られることを確認する。

### 前提条件

- `observeLatest()` が `MutableSharedFlow`。`module.initialize()` 済み

### 入力

- QUEUED（件数 0）→ RUNNING（total=10）→ RUNNING（uploaded=1）→ SUCCEEDED（uploaded=10、finishedAt あり）の順に `emit`

### 期待結果

- `emitDeviceEvent("onBatchProgress", <マップ>)` が 4 回、順序どおり
- マップの `state` が `QUEUED, RUNNING, RUNNING, SUCCEEDED`、`processed` が 0, 0, 1, 10、最後に `finishedAt` が ISO 8601
- `SnapSortModule.EVENT_BATCH_PROGRESS == "onBatchProgress"`

## UT-MOD-041 実行記録がない（null）ときはイベントを送らない

- **ID**: UT-MOD-041
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### 概要

`filterNotNull` の効果を確認する。

### 前提条件

- `observeLatest()` が先に `null` を流し、その後に RUNNING の行を流す

### 入力

- `initialize()` 後に上記を `emit`

### 期待結果

- `emitDeviceEvent` は RUNNING の 1 回だけ（`null` に対して 0 回）

## UT-MOD-042 同じ内容の再通知は省く

- **ID**: UT-MOD-042
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

`distinctUntilChanged` により、同じ行（`==`）が続けて流れても 1 回しか送らないことを確認する。

### 前提条件

- `observeLatest()` が同じ内容の行を 3 回、その後に `uploaded` だけ 1 増えた行を流す

### 入力

- `initialize()` 後に `emit`

### 期待結果

- `emitDeviceEvent` が 2 回（最初の 1 回と、変化後の 1 回）

## UT-MOD-043 JS が遅くても最新の状態、特に終了状態は必ず届く

- **ID**: UT-MOD-043
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

`conflate` により、送信が詰まっている間の中間状態は捨てられても、最後の状態（中断後の `CANCELLED` を含む）が届くことを確認する。

### 前提条件

- `emitDeviceEvent` の 1 回目をラッチで止める（送信が遅いと見なす）

### 入力

- 行 `RUNNING(uploaded=1)` を流し、送信が止まっている間に `RUNNING(uploaded=2)`、`RUNNING(uploaded=3)`、`CANCELLED(uploaded=3、finishedAt あり)` を流してからラッチを開く

### 期待結果

- 1 回目のイベントは `uploaded=1`
- 最後に届くイベントが `state="CANCELLED"`（`uploaded=3`、`finishedAt` あり）
- 中間の `uploaded=2` は送られなくてもよい（送られても順序は保たれる）。イベントの総数は 4 以下

## UT-MOD-044 1 件の送信に失敗しても購読を続ける

- **ID**: UT-MOD-044
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`emitDeviceEvent` が例外を投げても、次の更新が送られることを確認する。

### 前提条件

- `emitDeviceEvent` が 1 回目だけ `RuntimeException("js gone")`、以降は成功

### 入力

- 行を 2 つ（内容が異なる）続けて流す

### 期待結果

- `emitDeviceEvent` が 2 回呼ばれる
- WARN ログが 1 件（`could not send a progress event: js gone`、コード `E_UNEXPECTED`）
- アプリは落ちない

## UT-MOD-045 上流のフローが失敗しても落ちずにログを残す

- **ID**: UT-MOD-045
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`observeLatest()` が例外で終わった場合の扱いを確認する（再購読はしない。詳細設計の持ち越し事項）。

### 前提条件

- `observeLatest()` が `IllegalStateException("db closed")` で失敗するフロー

### 入力

- `module.initialize()`

### 期待結果

- ERROR ログが 1 件（`progress events stopped`、コード `E_UNEXPECTED`、例外付き）
- 例外が呼び出し元・他のコルーチンへ伝わらない。`emitDeviceEvent` は呼ばれない

## UT-MOD-046 invalidate 後は進捗イベントを送らない

- **ID**: UT-MOD-046
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

スコープの取り消しで、購読が止まることを確認する。

### 前提条件

- `initialize()` 済みで、1 件目は送信済み

### 入力

- `module.invalidate()` → 新しい行を `emit`

### 期待結果

- 2 件目の `emitDeviceEvent` は呼ばれない（1 秒待っても 0 回。否定の確認にだけ待機を使う）
- 例外は送出されない

## UT-MOD-047 addListener と removeListeners は何もしない

- **ID**: UT-MOD-047
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

NativeEventEmitter の要求に応えるだけで、購読の有無にかかわらず送信されることを確認する。

### 前提条件

- なし

### 入力

- `addListener("onBatchProgress")`、`removeListeners(1.0)`、その後に UT-MOD-040 の送信

### 期待結果

- 例外にならず、状態も変わらない
- `removeListeners` の後でもイベントは送られる

## UT-MOD-048 ある呼び出しの失敗が他の呼び出しに影響しない

- **ID**: UT-MOD-048
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

`SupervisorJob` により、1 つの Promise の処理で例外になっても、同じモジュールの他の呼び出しや進捗イベントが動き続けることを確認する。

### 前提条件

- `getBatchStatus` は例外、`startBatch` は成功する構成。`initialize()` 済み

### 入力

- `getBatchStatus(p1)`（失敗）→ `startBatch(p2)`（成功）→ 行を `emit`

### 期待結果

- p1 は `E_UNEXPECTED` で reject、p2 は `resolve("run-1")`、イベントも送られる

## 自動撮影の設定とラベル一覧（O-05。2026-12-20 追加）

- 対象機能: 自動撮影（changes/20261220-auto-capture）
- 対象: `bridge/SnapSortModule.kt` の `getModelLabels`、`getAutoCaptureSettings`、`saveAutoCaptureSettings`、private の `modelLabels()` と `AutoCaptureSettings.onlyKnown(known)`
- インプット: 詳細設計書 6-1（`getModelLabels(): Promise<string[]>` はクラス ID の順、`getAutoCaptureSettings` はモデルにないラベルを除く、`saveAutoCaptureSettings` は保存した値を返す）、4-2（DataStore: `auto_capture_labels` は順序を持たないため、読み出し時にモデルの順に並べ、モデルにないラベルを除く）、2-4（SnapSortModule の責務）、3-2（想定内は `reject(code, message)`、想定外は `E_UNEXPECTED`）、8（テスト方針: `onlyKnown` の順序と除外）。コードレビュー（tasklist）: 対象ラベルは常にモデルの順で返す

### 追加分の方針

- 既存分と同じく JUnit 5 + Robolectric + MockK で JVM 上で実行する（実行手段: junit）。`Arguments.createMap()` に加え、`Arguments.fromList(list)` も記録用のフェイク（`WritableArray` に相当する、要素を保持する `ArrayList`）に差し替える。
- 依存: `ServiceLocator.settings`（`SettingsRepository`。`currentAutoCapture()`・`saveAutoCapture()` を MockK）。モデルのラベルは assets のモック（`model.json` と `labels.txt`）から `ModelLoader.readMetadata()` で読む。ラベル一覧の既定は `["person","bicycle","car","dog","cat"]`（5 件）。
- 入力 `ReadableMap` は、`enabled`（Boolean）と `labels`（`ReadableArray`）を持つフェイク（`JavaOnlyMap` / `JavaOnlyArray` が使えればそれでよい）。マップの組み立ては `Mappers` の責務（mappers.md）のため、ここでは resolve された `enabled` と `labels` の値で確認する。
- 非同期の完了は `verify(timeout = 5000)` で待つ（固定の `sleep` は使わない）。resolve / reject のどちらか一方が 1 回だけ呼ばれること（UT-MOD-005 と同じ）を、各ケースで合わせて確認する。
- 対象外: `SettingsRepository` の永続化の詳細（settings-repository.md）、`ModelLoader` の読み込み（model-loader.md）、JS 側の呼び出しの順序（use-auto-capture.md）。

### 追加分のテストデータ方針

- モデルのラベル（assets のモック）: `person`, `bicycle`, `car`, `dog`, `cat`（この順＝クラス ID の順）。
- 保存済みの設定: `AutoCaptureSettings(true, setOf("cat","dog"))`（保存の順は cat → dog。モデルの順は dog → cat）。
- テストごとにモジュールと Promise のモックを新規に作り、`@AfterEach` で `unmockkAll()`。

## UT-MOD-049 getModelLabels はモデルのラベルをクラス ID の順に resolve する

- **ID**: UT-MOD-049
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

assets の `labels.txt` の内容が、順序を保ったまま文字列の配列として resolve されることを確認する。

### 前提条件

- assets モック: 標準の `model.json` と、ラベル 5 件

### 入力

- `module.getModelLabels(promise)`

### 期待結果

- `promise.resolve` が 1 回、引数が `["person","bicycle","car","dog","cat"]`（この順）
- `promise.reject` が呼ばれない

## UT-MOD-050 getModelLabels はモデルが不正なら MODEL_INVALID で reject する

- **ID**: UT-MOD-050
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

`model.json` やラベルの不整合（`AppException(MODEL_INVALID)`）が、そのコードで reject されることを確認する。想定外の例外は `E_UNEXPECTED`。

### 前提条件

- A: `labels.txt` が空（または `unknown` を含む）で `ModelLoader` が `AppException(MODEL_INVALID)` を投げる
- B: assets の読み込みが `RuntimeException` を投げる

### 入力

- `module.getModelLabels(promise)`

### 期待結果

- A: `promise.reject("MODEL_INVALID", …)` が 1 回、`resolve` なし
- B: `promise.reject("E_UNEXPECTED", …)` が 1 回

## UT-MOD-051 getAutoCaptureSettings は保存済みの設定を、ラベルをモデルの順にして resolve する

- **ID**: UT-MOD-051
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

DataStore の Set は順序を保たないため、読み出し時にモデルの順（dog → cat）に並べ直されることを確認する（コードレビュー [低]）。

### 前提条件

- `currentAutoCapture()` が `AutoCaptureSettings(true, linkedSetOf("cat","dog"))`（保存の順は cat → dog）を返す

### 入力

- `module.getAutoCaptureSettings(promise)`

### 期待結果

- `promise.resolve` が 1 回、`enabled = true`、`labels = ["dog","cat"]`（モデルの順）

## UT-MOD-052 getAutoCaptureSettings はモデルにないラベルを除く（保存し直しはしない）

- **ID**: UT-MOD-052
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

モデルを差し替えた（F-10）あと、保存済みの対象にモデルにないラベルが残っていても、結果から除くこと、読み出しの時点では保存内容を書き換えないことを確認する。`enabled` はそのまま返す。

### 前提条件

- A: 保存済み `AutoCaptureSettings(true, setOf("giraffe","dog"))`
- B: 保存済み `AutoCaptureSettings(true, setOf("giraffe"))`（すべてモデルにない）

### 入力

- `module.getAutoCaptureSettings(promise)`

### 期待結果

- A: `labels = ["dog"]`、`enabled = true`
- B: `labels = []`、`enabled = true`（`enabled` は labels に連動して変えない。画面側が「ラベルなし」でオンにしない）
- いずれも `saveAutoCapture` が呼ばれない

## UT-MOD-053 何も保存していないときは { enabled: false, labels: [] } を resolve する

- **ID**: UT-MOD-053
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### 概要

初回起動（DataStore が空）での戻り値を確認する。

### 前提条件

- `currentAutoCapture()` が `AutoCaptureSettings()`（既定）を返す

### 入力

- `module.getAutoCaptureSettings(promise)`

### 期待結果

- `enabled = false`、`labels = []`

## UT-MOD-054 getAutoCaptureSettings の失敗は reject する

- **ID**: UT-MOD-054
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

DataStore の読み出しの失敗（`IOException`）は `E_UNEXPECTED`、モデルの不整合は `MODEL_INVALID` で reject されることを確認する。

### 前提条件

- A: `currentAutoCapture()` が `IOException` を投げる
- B: `ModelLoader` が `AppException(MODEL_INVALID)` を投げる

### 入力

- `module.getAutoCaptureSettings(promise)`

### 期待結果

- A: `reject("E_UNEXPECTED", …)` が 1 回。B: `reject("MODEL_INVALID", …)` が 1 回
- どちらも `resolve` なし

## UT-MOD-055 saveAutoCaptureSettings は保存して、保存した値を resolve する

- **ID**: UT-MOD-055
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

保存と戻り値の接続を確認する。

### 前提条件

- 入力: `enabled = true`、`labels = ["dog","cat"]`

### 入力

- `module.saveAutoCaptureSettings(input, promise)`

### 期待結果

- `settings.saveAutoCapture(AutoCaptureSettings(true, {"dog","cat"}))` が 1 回
- `promise.resolve` が 1 回、`enabled = true`、`labels = ["dog","cat"]`

## UT-MOD-056 saveAutoCaptureSettings はモデルにないラベルを捨て、モデルの順にして保存・返却する

- **ID**: UT-MOD-056
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

保存時に一覧にないラベルを捨てること、入力の順に関係なくモデルの順で保存し返すこと、重複が 1 つになることを確認する（保存する値と返す値が同じ）。

### 前提条件

- なし

### 入力

- A: `labels = ["cat","giraffe","dog","dog"]`
- B: `labels = ["Cat","DOG"]`（大文字小文字違い）
- C: `labels = ["giraffe","zebra"]`、`enabled = true`
- D: `labels = []`、`enabled = false`

### 期待結果

- A: 保存・返却とも `labels = ["dog","cat"]`
- B: 完全一致のみ有効なので `labels = []`
- C: `labels = []`。`enabled = true` はそのまま（保存・返却とも）。`enabled` を勝手に false にしない（フックの `setLabels([])` が false を送る前提）
- D: `labels = []`、`enabled = false`

## UT-MOD-057 saveAutoCaptureSettings は入力の欠け・null を「オフ・ラベルなし」として扱う

- **ID**: UT-MOD-057
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### 概要

`enabled` や `labels` のキーがない、または null の入力でも例外にならず、既定値（オフ・空）で保存されることを確認する。

### 前提条件

- なし

### 入力

- A: 空のマップ。B: `enabled = null`、`labels = null`。C: `labels` に文字列以外が混ざる（`["dog", 1, null]`）

### 期待結果

- A・B: `AutoCaptureSettings(false, {})` を保存し、`{ enabled: false, labels: [] }` を resolve
- C: `labels = ["dog"]`

## UT-MOD-058 saveAutoCaptureSettings の保存失敗は E_UNEXPECTED で reject し、成功を返さない

- **ID**: UT-MOD-058
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

DataStore への書き込みが失敗したとき（`IOException`）、`E_UNEXPECTED` で reject され、保存した値を resolve しないことを確認する（フックが直前の値に戻す。use-auto-capture.md）。モデルが読めない場合は保存せず `MODEL_INVALID`。

### 前提条件

- A: `saveAutoCapture` が `IOException` を投げる
- B: `ModelLoader` が `AppException(MODEL_INVALID)` を投げる

### 入力

- `module.saveAutoCaptureSettings(input, promise)`

### 期待結果

- A: `reject("E_UNEXPECTED", …)` が 1 回。`resolve` なし
- B: `reject("MODEL_INVALID", …)` が 1 回。`saveAutoCapture` が呼ばれない

## UT-MOD-059 一括処理の実行中でも自動撮影の設定は保存できる

- **ID**: UT-MOD-059
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`saveSettings` は一括処理中に `E_BATCH_RUNNING` で拒否される（UT-MOD-014）が、自動撮影の設定は設定画面の保存と別物で、一括処理を妨げない・妨げられないことを確認する。

### 前提条件

- 最新の実行記録が `RUNNING`（`BatchRunDao.latest()`）

### 入力

- `module.saveAutoCaptureSettings(input, promise)` と `module.getAutoCaptureSettings(promise)`

### 期待結果

- どちらも通常どおり resolve する（`E_BATCH_RUNNING` で reject しない）
- `BatchScheduler` / `BatchRunDao` に触れない

## UT-MOD-060 続けて呼んでも、それぞれ独立して 1 回ずつ決着する

- **ID**: UT-MOD-060
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

保存を連続して呼んだとき、各 Promise が互いに影響せず 1 回ずつ決着することを確認する。呼ぶ順序の保証は JS 側（use-auto-capture.md）の責務で、ここでは保証しない。

### 前提条件

- なし

### 入力

- 異なる入力で `saveAutoCaptureSettings` を 2 回、続けて呼ぶ（Promise は別々）

### 期待結果

- それぞれの Promise に、それぞれの入力から決まる値が resolve される
- どちらも reject されない


## 2026-12-21 additions (O-06)

- Feature: UI language (changes/20261221-ui-language)
- Target: `bridge/SnapSortModule.kt` (`getLanguageSettings`, `saveLanguage`)
- Input: detailed design 2-4 (SnapSortModule), 3-2 (error handling: expected errors `promise.reject(code, message)`, unexpected `E_UNEXPECTED`), 4-2 (`app_language`), 6-1 (Codegen spec: `getLanguageSettings(): { language, deviceLanguage }`, `saveLanguage(language: string): null`), 1-9
- Language of this section: English (user decision 2026-12-21).

### Policy of the added cases

- Same as above: JUnit 5 + Robolectric + MockK, `Arguments.createMap()` replaced by the recording fake map, completion awaited with `verify(timeout = 5000)`, execution method junit.
- `sl.settings` is a MockK `SettingsRepository` (`currentLanguage()`, `saveLanguage(...)`). The device language is controlled with the Robolectric qualifier (`ja` / `en`) of `reactApplicationContext`.
- The channel rename is observed through a MockK construction mock of `BatchNotifications` (`mockkConstructor(BatchNotifications::class)`, `every { anyConstructed<BatchNotifications>().renameChannel(any()) }`), and the log through the MockK logger `sl.logger` (`w(...)`).

## UT-MOD-061 getLanguageSettings resolves the saved setting and the device language

- **ID**: UT-MOD-061
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### Summary

The map has exactly two string fields: the saved setting and what `auto` resolves to.

### Preconditions

- `currentLanguage()` returns `JA` / `EN` / `AUTO`; the phone is `en` / `ja` / `ja` (`@ParameterizedTest`)

### Input

- `getLanguageSettings(promise)`

### Expected result

- The promise is resolved once with a map: `{ language: "ja", deviceLanguage: "en" }` / `{ "en", "ja" }` / `{ "auto", "ja" }`
- `deviceLanguage` is never `"auto"`; the map has no other key; nothing is rejected

## UT-MOD-062 getLanguageSettings with nothing saved gives auto

- **ID**: UT-MOD-062
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### Summary

A fresh install (repository default) and a phone language that is neither Japanese nor English.

### Preconditions

- `currentLanguage()` returns `AUTO` (the repository default); the phone is `fr`

### Input

- `getLanguageSettings(promise)`

### Expected result

- `{ language: "auto", deviceLanguage: "en" }`

## UT-MOD-063 getLanguageSettings rejects with E_UNEXPECTED when reading fails

- **ID**: UT-MOD-063
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### Summary

A failure to read the setting rejects; it does not leave the promise pending.

### Preconditions

- `currentLanguage()` throws `IOException`

### Input

- `getLanguageSettings(promise)`

### Expected result

- The promise is rejected once with code `E_UNEXPECTED`; `resolve` is not called

## UT-MOD-064 saveLanguage saves a valid value and resolves null

- **ID**: UT-MOD-064
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### Summary

The three accepted values reach the repository as the matching `AppLanguage`.

### Preconditions

- `saveLanguage` of the repository succeeds; `renameChannel` is mocked

### Input

- `saveLanguage("auto")` / `saveLanguage("ja")` / `saveLanguage("en")` (`@ParameterizedTest`)

### Expected result

- `settings.saveLanguage` is called once with `AUTO` / `JA` / `EN`
- The promise is resolved once with `null`; not rejected

## UT-MOD-065 saveLanguage renames the notification channel to the resolved language

- **ID**: UT-MOD-065
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### Summary

The channel follows the language that will be shown: the setting, or the phone's language for `auto`.

### Preconditions

- Phone language and input (`@ParameterizedTest`): (`ja`, `"auto"`) / (`en`, `"auto"`) / (`en`, `"ja"`) / (`ja`, `"en"`)

### Input

- `saveLanguage(input)`

### Expected result

- `renameChannel` is called once with `JA` / `EN` / `JA` / `EN`
- It is called after the repository save (the language is stored first); the promise resolves `null`

## UT-MOD-066 saveLanguage rejects an invalid value with E_UNEXPECTED and saves nothing

- **ID**: UT-MOD-066
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### Summary

An unknown language must never be stored or change the channel.

### Preconditions

- None

### Input

- `"fr"` / `"JA"` / `"ja-JP"` / `""` / `" ja"` (`@ParameterizedTest`)

### Expected result

- The promise is rejected once with code `E_UNEXPECTED`; the message mentions the unknown language
- `settings.saveLanguage` is never called; `renameChannel` is never called; `resolve` is not called

## UT-MOD-067 saveLanguage still succeeds when the channel rename fails

- **ID**: UT-MOD-067
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### Summary

The rename is cosmetic. The language is already saved, so a failure is logged and the call still succeeds (code review fix).

### Preconditions

- `renameChannel` throws `RuntimeException("boom")` (also tested with `SecurityException`)

### Input

- `saveLanguage("en")`

### Expected result

- `settings.saveLanguage(EN)` was called once
- `sl.logger.w` is called once with a message containing `could not rename the notification channel` and `boom`
- The promise is resolved once with `null`; not rejected

## UT-MOD-068 saveLanguage rejects with E_UNEXPECTED when saving fails

- **ID**: UT-MOD-068
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### Summary

If the repository cannot write, the JS side must hear about it (it reverts the screen and shows MSG-035).

### Preconditions

- `settings.saveLanguage` throws `IOException`

### Input

- `saveLanguage("ja")`

### Expected result

- The promise is rejected once with `E_UNEXPECTED`; `renameChannel` is not called; `resolve` is not called

## UT-MOD-069 the language can be saved while a batch is running

- **ID**: UT-MOD-069
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### Summary

Unlike S3 settings (UT-MOD-014), the language is not locked by a running batch (like the auto-capture settings, UT-MOD-059).

### Preconditions

- A batch is running (the state that makes `saveSettings` reject with `E_BATCH_RUNNING`)

### Input

- `saveLanguage("ja")`

### Expected result

- The promise is resolved with `null`; `E_BATCH_RUNNING` is not used; `BatchScheduler` / `BatchRunDao` are not touched

## UT-MOD-070 repeated language calls settle independently

- **ID**: UT-MOD-070
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### Summary

A failed call does not affect the next one, and each promise settles exactly once. The order of calls is the JS side's job (language-provider.md UT-LPV-009).

### Preconditions

- None

### Input

- `saveLanguage("fr")` (invalid), then `saveLanguage("ja")`, then `getLanguageSettings()` (separate promises)

### Expected result

- First rejected `E_UNEXPECTED`; second resolved `null`; third resolved with a map; each promise settled once
