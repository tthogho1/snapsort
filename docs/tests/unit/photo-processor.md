# 単体テスト仕様書: PhotoProcessor

- 作成日: 2026-12-06
- 対象機能: 設定と一括処理・送信（changes/20261206-settings-batch-upload）
- 対象: `pipeline/PhotoProcessor.kt`（`process`）、`Outcome`、`RunContext`、`PhotoSource`
- インプット: 詳細設計書 1-3（PhotoProcessor.process のシーケンス）、2-5（`classify` の topScore）、3-2（エラー処理、`CancellationException` は再送出）、3-3（ログ）、3-4（元ファイルのバイト列だけを送る）、4-1（DAO の操作）

## 1. テスト方針

- 写真 1 枚の手順（記録 → 分類 → キー → 送信 → 記録）の分岐と呼び出し順を確認する。JUnit 5 + Robolectric + MockK で JVM 上で実行する（実行手段: junit）。`Bitmap` は Robolectric の `Bitmap.createBitmap` か MockK（`recycle` の呼び出しを検証できるもの）。
- 差し替える依存: `PhotoRecordDao`（MockK。`upsertPending` はテストごとに `PhotoRecordEntity` を返す）、`PhotoSource`（`decode` は `LoadedImage(bitmap, capturedAtMillis)`、`open` は元ファイルのバイト列）、`PhotoClassifier`（`modelName` と `classify` を設定できるフェイク）、`S3Uploader`（MockK で `upload` が返す `UploadResult` と受け取った `UploadRequest` を記録する。実際の再試行は s3-uploader.md）、`Clock`（固定）、`IdGenerator`（固定。`S3KeyBuilder` の実物を使う）、`AppLogger`（記録用 `Sink`）。
- 分類済み（`label` と `s3Key` の両方がある）の記録は、推論を省いて記録済みの値を再利用する。それ以外は分類する。
- どの失敗も写真 1 枚の `Outcome.Failed` にして返し、例外は送出しない（`CancellationException` を除く）。
- 対象外: `ImageLoader` の中身（image-loader.md）、実際の S3 送信（s3-uploader.md）、DAO の SQL（Room は android-instrumented）。

## 2. テストデータ方針

- `ScannedFile`: `documentId="doc-1"`、`displayName="IMG_0001.jpg"`、`mimeType="image/jpeg"`、`sizeBytes=1234`、`lastModified=1_700_000_000_000`。
- `RunContext`: `runId="run-1"`、`folderUri="content://tree/photos"`、`region="ap-northeast-1"`、`bucket="snapsort-photos"`、`basePrefix="snapsort"`、`threshold=0.5f`、`classifier` は `modelName="yolo26n-coco@1"` のフェイク。
- 記録 `PhotoRecordEntity(id=42, …)`: 未分類（`label=null, s3Key=null`）と、分類済み（`label="dog"`, `confidence=0.9f`, `capturedAt=…`, `modelName="yolo26n-coco@1"`, `s3Key="snapsort/dog/…"`）の 2 種類。
- 撮影日時（`capturedAtMillis`）は固定値。キーの uid は固定の `IdGenerator`。
- テストごとにモックを作り直す（`unmockkAll()`）。

## 3. テストケース

## UT-PROC-001 未分類の写真を分類して送信し、送信済みにする

- **ID**: UT-PROC-001
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

標準の成功経路の呼び出し順と結果を確認する。

### 前提条件

- 未分類の記録、分類結果 `Classification("dog", 0.9f, 0.9f)`、`uploader.upload` が `Success(attempts = 1)`

### 入力

- `process(file, ctx)`

### 期待結果

- 呼び出し順: `upsertPending` → `decode` → `classify(bitmap, 0.5f)` → `bitmap.recycle()` → `saveClassification` → `upload` → `markUploaded`
- `saveClassification(42, "dog", 0.9f, capturedAt, "yolo26n-coco@1", key, now)`（`key` は `snapsort/dog/…_IMG_0001.jpg`）
- `markUploaded(42, 1, now)`
- 戻り値 `Outcome.Uploaded(isUnknown = false)`

## UT-PROC-002 処理記録にはスキャン結果と実行 ID を渡す

- **ID**: UT-PROC-002
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`upsertPending` に渡す `PhotoMeta`、実行 ID、時刻を確認する。サイズ不明は 0 に置き換える。

### 前提条件

- A: `sizeBytes = 1234`。B: `sizeBytes = null`

### 入力

- `process(file, ctx)`

### 期待結果

- `PhotoMeta(folderUri, documentId, displayName, mimeType, size, lastModified)` の `size` が A: `1234`、B: `0`
- 第 2 引数 `"run-1"`、第 3 引数が `clock.nowMillis()`

## UT-PROC-003 unknown は topScore を confidence として保存し、isUnknown を返す

- **ID**: UT-PROC-003
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

しきい値未満で `unknown` になったとき、保存と送信に最大スコアが使われることを確認する。

### 前提条件

- 分類結果 `Classification("unknown", null, topScore = 0.31f)` / 検出なし `Classification("unknown", null, 0f)`

### 入力

- `process(file, ctx)`

### 期待結果

- `saveClassification` の label が `"unknown"`、confidence が `0.31f` / `0f`
- キーが `snapsort/unknown/…`
- アップロードのメタデータが `label=unknown`、`confidence="0.3100"` / `"0"`
- `Outcome.Uploaded(isUnknown = true)`

## UT-PROC-004 ラベルが決まったときは採用したスコアを confidence にする

- **ID**: UT-PROC-004
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`confidence` が非 null のとき、`topScore` ではなくそちらが使われることを確認する。

### 前提条件

- `Classification("cat", confidence = 0.8f, topScore = 0.95f)`（通常は同じ値だが、使い分けを確認する）

### 入力

- `process(file, ctx)`

### 期待結果

- `saveClassification` の confidence が `0.8f`
- `Outcome.Uploaded(isUnknown = false)`

## UT-PROC-005 キーは基本フォルダ・ラベル・撮影日時・元のファイル名から作る

- **ID**: UT-PROC-005
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`S3KeyBuilder.build` に渡す 4 つの値の取り違えがないことを確認する。

### 前提条件

- `basePrefix="photos/2026"`、ラベル `traffic light`、`displayName="旅行 1.JPG"`、撮影日時 `2026-12-05T10:15:30+09:00`、uid は固定（`3f9a1c2e7b4d`）

### 入力

- `process(file, ctx)`

### 期待結果

- 保存・送信されるキーが `photos/2026/traffic_light/20261205T101530_3f9a1c2e7b4d_` に続けて `___1.JPG`（日本語 2 文字と空白 1 文字がそれぞれ `_` 1 個）
- 撮影日時は `LoadedImage.capturedAtMillis`（`file.lastModified` ではない）

## UT-PROC-006 送信リクエストの内容

- **ID**: UT-PROC-006
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`uploader.upload` に渡る `UploadRequest` の各項目を確認する。

### 前提条件

- UT-PROC-001 の構成。`UploadRequest` を記録する

### 入力

- `process(file, ctx)`

### 期待結果

- `target.region/bucket` が `ctx` の値、`target.key` が保存したキー、`target.contentType == file.mimeType`
- `target.metadata` が `ObjectMetadata.build(label, confidence, modelName, capturedAt, appVersion, clock)` と等しい（5 項目）
- `sizeBytes == file.sizeBytes`（`null` なら `null` のまま）
- `source.open()` が `PhotoSource.open(file)` を呼ぶ

## UT-PROC-007 送るのは元のファイルのバイト列で、デコードした画像ではない

- **ID**: UT-PROC-007
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

禁止事項（詳細設計 3-4）の裏づけ。`StreamOpener` から読み出した内容が元ファイルと同一であることを確認する。

### 前提条件

- `PhotoSource.open` が既知のバイト列（`[1,2,3,…]`）を返す。`uploader.upload` が受け取った `source.open()` から全バイトを読む

### 入力

- `process(file, ctx)`

### 期待結果

- 読み出したバイト列が `open` のバイト列と一致する
- `PhotoSource.decode` の結果（Bitmap）はアップロードに渡されない

## UT-PROC-008 分類済みの記録は推論を省いて記録済みの値で再送する

- **ID**: UT-PROC-008
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

前回は送信だけ失敗した写真の再送で、分類をやり直さないことと、メタデータが初回と同じになることを確認する。

### 前提条件

- 分類済みの記録（`label="dog"`, `confidence=0.9f`, `capturedAt=T`, `modelName="yolo26n-coco@1"`, `s3Key=K`）。`upload` は成功
- 現在の `ctx.classifier.modelName` は別の値（`"other@2"`）にしておく

### 入力

- `process(file, ctx)`

### 期待結果

- `decode`・`classify`・`saveClassification` が呼ばれない
- `upload` のキーが `K`、メタデータの `label=dog`、`confidence="0.9000"`、`model="yolo26n-coco@1"`（記録済みの値で、`ctx` の現在のモデル名ではない）、`captured-at` が `T` 由来
- `markUploaded` が呼ばれ、`Outcome.Uploaded(isUnknown = false)`
- `upsertPending` は呼ばれる（`last_run_id` を更新するため）

## UT-PROC-009 再利用時の欠けた値は既定で補う

- **ID**: UT-PROC-009
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### 概要

`confidence`・`capturedAt`・`modelName` が `null` の分類済み記録の既定値を確認する。

### 前提条件

- 分類済み（`label` と `s3Key` あり）で `confidence=null`、`capturedAt=null`、`modelName=null`、`lastModified=1_700_000_000_000`

### 入力

- `process(file, ctx)`

### 期待結果

- メタデータの `confidence == "0"`、`model == ""`、`captured-at` が `lastModified` 由来
- 例外にならず送信される

## UT-PROC-010 label だけ、または s3Key だけの記録は未分類として扱う

- **ID**: UT-PROC-010
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

`isClassified`（`label != null && s3Key != null`）の境界を確認する。

### 前提条件

- A: `label="dog"`・`s3Key=null`。B: `label=null`・`s3Key="k"`

### 入力

- `process(file, ctx)`

### 期待結果

- A・B とも `decode`・`classify`・`saveClassification` が呼ばれる（分類し直す）

## UT-PROC-011 画像を読み込めなければ DECODE_ERROR で失敗にして送信しない

- **ID**: UT-PROC-011
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`decode` が `AppException(DECODE_ERROR)` を投げた場合を確認する。

### 前提条件

- `decode` が `AppException(DECODE_ERROR, "corrupt")` を投げる

### 入力

- `process(file, ctx)`

### 期待結果

- `markFailed(42, DECODE_ERROR, "corrupt", attempts = 0, now)`
- `Outcome.Failed(DECODE_ERROR)`
- `classify`・`saveClassification`・`upload` が呼ばれない
- WARN ログ 1 件（コード `DECODE_ERROR` 付き、`[run=… rec=42]`）

## UT-PROC-012 推論が失敗したら INFERENCE_ERROR で失敗にし、Bitmap は解放する

- **ID**: UT-PROC-012
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

分類器の例外でも `recycle()` が呼ばれること、分類結果が保存されないことを確認する。

### 前提条件

- `classify` が `AppException(INFERENCE_ERROR, "boom")` を投げる

### 入力

- `process(file, ctx)`

### 期待結果

- `markFailed(42, INFERENCE_ERROR, "boom", 0, now)`、`Outcome.Failed(INFERENCE_ERROR)`
- `bitmap.recycle()` が 1 回呼ばれる
- `saveClassification`・`upload` が呼ばれない

## UT-PROC-013 Bitmap は推論の直後に必ず解放する

- **ID**: UT-PROC-013
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

成功時も `recycle()` が 1 回だけ、送信より前に呼ばれることを確認する。

### 前提条件

- UT-PROC-001 の構成

### 入力

- `process(file, ctx)`

### 期待結果

- `bitmap.recycle()` が 1 回で、`uploader.upload` より前

## UT-PROC-014 送信が失敗しても分類結果は保存済みで、失敗コードと試行回数を記録する

- **ID**: UT-PROC-014
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

`UploadResult.Failure` のとき、`markFailed` に結果のコード・メッセージ・試行回数が渡され、次回は分類を省けることを確認する。

### 前提条件

- 未分類の記録。`upload` が `Failure(UPLOAD_FORBIDDEN, "AccessDenied", attempts = 1)`

### 入力

- `process(file, ctx)`

### 期待結果

- `saveClassification` は `upload` より前に呼ばれている
- `markFailed(42, UPLOAD_FORBIDDEN, "AccessDenied", 1, now)`、`markUploaded` は呼ばれない
- `Outcome.Failed(UPLOAD_FORBIDDEN)`

## UT-PROC-015 送信の失敗コードはそのまま返す

- **ID**: UT-PROC-015
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### 概要

`UploadResult.Failure` の各コードと試行回数が `Outcome` と `markFailed` に取り違えなく渡ることを確認する。

### 前提条件

- `upload` の結果（`it.each`）: `(NETWORK_UNAVAILABLE, 0)` / `(FILE_NOT_FOUND, 1)` / `(CREDENTIALS_ERROR, 4)` / `(UPLOAD_NETWORK_ERROR, 4)` / `(UPLOAD_SERVER_ERROR, 4)` / `(UPLOAD_BUCKET_ERROR, 1)` / `(UPLOAD_UNKNOWN_ERROR, 1)`、`message = null` も 1 件

### 入力

- `process(file, ctx)`

### 期待結果

- `Outcome.Failed(<同じコード>)`、`markFailed(id, <コード>, <message>, <attempts>, now)`
- `message = null` でも例外にならない

## UT-PROC-016 markUploaded には成功した試行を含む試行回数を渡す

- **ID**: UT-PROC-016
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

`Success(attempts = n)` の `n` が `attempt_count` に加算される値になることを確認する。

### 前提条件

- `upload` が `Success(attempts = 3)`

### 入力

- `process(file, ctx)`

### 期待結果

- `markUploaded(42, 3, now)`

## UT-PROC-017 想定外の例外は E_UNEXPECTED で失敗にし、処理全体は続ける

- **ID**: UT-PROC-017
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`AppException` 以外の例外が、握りつぶされず・伝播せず・失敗として記録されることを確認する。

### 前提条件

- A: `decode` が `IllegalStateException("boom")`。B: `saveClassification` が `RuntimeException("db")`。C: `uploader.upload` が `RuntimeException("x")`

### 入力

- `process(file, ctx)`

### 期待結果

- 例外は送出されない
- `markFailed(42, E_UNEXPECTED, "IllegalStateException: boom", 0, now)`（B・C も `<クラス名>: <メッセージ>`）、`Outcome.Failed(E_UNEXPECTED)`
- ERROR ログ 1 件（コード `E_UNEXPECTED` と例外付き）

## UT-PROC-018 CancellationException は握りつぶさずに再送出する

- **ID**: UT-PROC-018
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

取り消しが失敗として記録されないことを確認する。

### 前提条件

- A: `classify` が `CancellationException`。B: `uploader.upload` が `CancellationException`

### 入力

- `process(file, ctx)`

### 期待結果

- `CancellationException` が呼び出し元へ送出される
- `markFailed`・`markUploaded` が呼ばれない
- `Outcome` は返らない

## UT-PROC-019 ログに run ID・record ID を付け、成功は INFO・失敗は WARN で出す

- **ID**: UT-PROC-019
- **観点**: ログの正確性
- **実行手段**: junit
- **理由**: -

### 概要

追跡用の ID とレベルを確認する。

### 前提条件

- 記録用 `Sink`。成功と失敗の 2 つの構成

### 入力

- `process(file, ctx)`

### 期待結果

- 成功: INFO が 1 件で `[run=run-1 rec=42]` と `uploaded key=<キー>` を含む
- 失敗（UPLOAD_FORBIDDEN）: WARN が 1 件で `IMG_0001.jpg` と `code=UPLOAD_FORBIDDEN` を含む
- 画像データ・認証情報はログに含まれない

## UT-PROC-020 推論と読み込みは UI スレッドの外で行う

- **ID**: UT-PROC-020
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

`decode`・`classify`・`upload` が呼び出しスレッドとは別のワーカースレッドで実行されることを確認する。

### 前提条件

- 各フェイクが呼び出し時のスレッド名を記録する。テストは `runBlocking` のスレッドで `process` を呼ぶ

### 入力

- `process(file, ctx)`

### 期待結果

- `decode`・`classify`・`upload` のスレッド名が `DefaultDispatcher-worker-` で始まり、呼び出しスレッドと異なる

## UT-PROC-021 同じ写真を続けて処理しても二重に壊れない

- **ID**: UT-PROC-021
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

同じ `file` で `process` を 2 回呼んだとき、2 回目は DAO が返す記録（分類済み）に従って分類を省くことを確認する。

### 前提条件

- `upsertPending` が 1 回目は未分類、2 回目は分類済み（1 回目の保存内容）の記録を返す。`upload` は 1 回目失敗、2 回目成功

### 入力

- `process(file, ctx)` を 2 回

### 期待結果

- 1 回目: `Outcome.Failed`、2 回目: `Outcome.Uploaded`
- `classify` は合計 1 回、2 回目の送信キーは 1 回目に保存したキーと同じ

## UT-PROC-022 基本フォルダが変わった分類済みの記録は、新しい基本フォルダでキーを作り直して送る

- **ID**: UT-PROC-022
- **観点**: 異常からの回復
- **実行手段**: junit
- **理由**: -

### 概要

基本フォルダの誤り（ゲストが書き込めない場所）で送信に失敗した写真を、設定を直したあとに再送すると、記録済みのキーではなく新しい基本フォルダのキーで送ることを確認する（総合テスト ST-BATCH-014 で見つかった不具合の再発防止）。

### 前提条件

- `upsertPending` が分類済みの記録を返す（`s3Key` = `snapsort/dog/...`）
- 実行時の基本フォルダは `fixed/photos`

### 入力

- `process(file, ctx)`

### 期待結果

- 推論は行わない（`decode`・`classify` を呼ばない）
- 送信キーが `fixed/photos/dog/` で始まる
- 新しいキーを、送信の前に `saveClassification`（記録済みのラベル・信頼度・撮影日時・モデル名）で保存する
- `Outcome.Uploaded(isUnknown = false)`
