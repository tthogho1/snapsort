# 単体テスト仕様書: BatchRunner

- 作成日: 2026-12-06
- 対象機能: 設定と一括処理・送信（changes/20261206-settings-batch-upload）
- 対象: `batch/BatchRunner.kt`（`run`）、`FolderGateway`、`RunHost`（`isStopped`・`stoppedBySystem`・`publish`）
- インプット: 詳細設計書 1-2（BatchWorker.doWork のアクティビティ図、停止の理由、取り消しが最後の 1 枚の後に届いた場合）、1-1（QUEUED を先に作る、`insertIfAbsent`・`markRunning`）、3-2（処理全体のエラー、`CancellationException` は再送出）、4-1（BatchRunDao の操作）、5-2-2（エラーコード）

## 1. テスト方針

- WorkManager に依存しない `BatchRunner` を直接実行する（`BatchWorker` との橋渡しは対象外）。JUnit 5 + Robolectric で JVM 上で実行する（実行手段: junit）。
- `BatchRunDao` / `PhotoRecordDao` は、Robolectric 上のインメモリ Room（`Room.inMemoryDatabaseBuilder`、メインスレッドのクエリ許可）の実物を使い、状態遷移（`markRunning`・`updateCounts`・`finish`）の結果を DB の行で検証する。`SettingsRepository` は一時ファイルの DataStore の実物か MockK。
- 差し替える依存: `FolderGateway`（`hasPermission` と `scan` の結果・例外を指定できるフェイク）、`RunHost`（`isStopped` / `stoppedBySystem` をテストから切り替え、`publish` された `BatchStatus` を順に記録するフェイク）、`newClassifier`（生成回数・`close` の呼び出しを記録するフェイク `PhotoClassifier`。例外を投げる版も用意）、`process`（`ScannedFile` ごとに指定した `Outcome` を返す。呼び出し内で `host` の状態を変えて「その写真の処理中に取り消された」状況を作る）、`Clock`（固定・進められる）、`AppLogger`（記録用 `Sink`）。
- `suspend` 関数は `runBlocking` または `runTest` で実行する。待機・タイミングは固定の `sleep` を使わず、フェイクの同期で制御する。
- 規約: 取り消し・停止の確認は写真 1 枚の処理の前だけ。処理中の 1 枚は `NonCancellable` で最後まで終える。件数は毎回 0 から数え直す（再開した実行も同じ）。最後の 1 枚の後の取り消しは `SUCCEEDED`。システムによる停止は実行記録を `RUNNING` のまま残す。
- 対象外: `PhotoProcessor` の中身（photo-processor.md）、`BatchWorker` の `setForeground` と通知（android-instrumented・結合）、`BatchScheduler`（batch-scheduler.md）。

## 2. テストデータ方針

- 設定（完全）: `targetFolderUri="content://tree/photos"`、`awsRegion="ap-northeast-1"`、`bucket="snapsort-photos"`、`basePrefix="snapsort"`、`identityPoolId="ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef"`、`confidenceThreshold=0.5f`。
- 写真: `ScannedFile` を `documentId = "d1"…"d5"` で作る（`displayName = "1.jpg"`…）。
- `Outcome` の列: `Uploaded(false)` / `Uploaded(true)`（unknown） / `Failed(UPLOAD_FORBIDDEN)`。
- `runId = "run-1"`。時刻は `Clock` が `1_000`、`2_000`… と進める固定値。
- 各テストで DB・設定ストアを新規に作る（順序依存なし）。

## 3. テストケース

## UT-RUN-001 すべての写真を処理して件数を集計し、SUCCEEDED で終える

- **ID**: UT-RUN-001
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

アップロード成功・unknown・失敗が混ざった 5 枚の集計と最終状態を確認する。

### 前提条件

- 5 枚。`process` の結果は順に `Uploaded(false)`, `Uploaded(true)`, `Failed`, `Uploaded(false)`, `Uploaded(true)`

### 入力

- `run("run-1", host)`

### 期待結果

- 戻り値と DB の行が `state=SUCCEEDED`、`total=5`、`uploaded=4`、`failed=1`、`unknown=2`、`processed=5`、`finishedAt` が設定済み、`errorCode=null`
- `unknown` は `uploaded` の内数（`unknown <= uploaded`）
- `process` は 5 回、写真の順（`1.jpg`→`5.jpg`）で呼ばれる
- 分類器は 1 回だけ生成され、最後に `close` されている

## UT-RUN-002 送信済みの写真は対象から外す

- **ID**: UT-RUN-002
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`UPLOADED` の写真だけが除外され、記録なし・`PENDING`・`FAILED` は対象になることを確認する。

### 前提条件

- 5 枚をスキャン。`photo_record` に `d1`=UPLOADED、`d2`=FAILED、`d3`=PENDING、`d4`・`d5`=記録なし。別フォルダの `d4`=UPLOADED も入れておく

### 入力

- `run("run-1", host)`

### 期待結果

- `process` が `d2, d3, d4, d5` の 4 件で呼ばれる（`d1` は呼ばれない）。別フォルダの記録は影響しない
- `total == 4`

## UT-RUN-003 対象の写真がなければ total 0 で SUCCEEDED

- **ID**: UT-RUN-003
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

0 枚（スキャン結果が空、またはすべて送信済み）の扱いを確認する。

### 前提条件

- A: スキャン結果が空。B: 全 3 枚が UPLOADED

### 入力

- `run("run-1", host)`

### 期待結果

- A・B とも `SUCCEEDED`、`total=0`、`uploaded=failed=unknown=0`
- `process` は呼ばれない。分類器は生成され `close` される

## UT-RUN-004 開始時にまず RUNNING を発行し、total 確定後にもう一度発行する

- **ID**: UT-RUN-004
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

`publish` の順序と内容を確認する（進捗通知の元）。

### 前提条件

- 3 枚、すべて `Uploaded(false)`

### 入力

- `run("run-1", host)`

### 期待結果

- `publish` された `BatchStatus` が順に: ① `RUNNING`・`total=0`、② `RUNNING`・`total=3`・`uploaded=0`、③〜⑤ 1 枚ごとに `uploaded=1,2,3`
- 最終状態（`SUCCEEDED`）は `publish` ではなく戻り値と DB で返る
- 件数は 1 枚ごとに DB へ保存される（`updateCounts` の結果を、処理の途中の `process` 内で DB から読んで確認できる）

## UT-RUN-005 実行記録がなければ作り、あれば開始時刻を保つ

- **ID**: UT-RUN-005
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

スケジューラが QUEUED を先に作った場合と、作っていない場合を確認する。

### 前提条件

- A: `batch_run` に行なし。B: スケジューラが `startedAt=500` の QUEUED 行を作成済み。`Clock.nowMillis() = 1_000`

### 入力

- `run("run-1", host)`

### 期待結果

- A: 行が作られ `startedAt == 1_000`（`insertIfAbsent`）
- B: 行は 1 件のまま、`startedAt == 500`（上書きされない）
- どちらも途中で `RUNNING` になり、終了時に `SUCCEEDED`

## UT-RUN-006 利用者の中断は次の写真の前で止まり CANCELLED になる

- **ID**: UT-RUN-006
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

3 枚目の処理中に取り消された場合、3 枚目は最後まで処理し、4 枚目以降は処理しないことを確認する。

### 前提条件

- 5 枚。`process` の 3 回目の呼び出し内で `host.isStopped = true`（`stoppedBySystem = false`）にして `Uploaded(false)` を返す

### 入力

- `run("run-1", host)`

### 期待結果

- `process` は 3 回だけ
- `state=CANCELLED`、`total=5`、`uploaded=3`、`failed=0`、`finishedAt` が設定済み、`errorCode=null`
- 3 枚目の件数は DB に保存されている
- 3 枚目の処理後の `publish` はされない（停止中は発行しない）
- 分類器は `close` されている

## UT-RUN-007 最後の 1 枚の後に取り消しが届いても SUCCEEDED

- **ID**: UT-RUN-007
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

未処理が残っていなければ「中断」ではなく成功とする規則（詳細設計 1-2）を確認する。

### 前提条件

- 3 枚。`process` の 3 回目（最後）の呼び出し内で `host.isStopped = true`（利用者の中断）

### 入力

- `run("run-1", host)`

### 期待結果

- `process` は 3 回、`state=SUCCEEDED`、`processed == total == 3`
- `finishedAt` が設定済み

## UT-RUN-008 最初の写真の前に取り消されていれば 0 枚処理で CANCELLED

- **ID**: UT-RUN-008
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

開始直後（total 確定後）の停止と、対象が 0 枚のときの停止の違いを確認する。

### 前提条件

- A: 3 枚で、開始時から `isStopped = true`（利用者）。B: 対象 0 枚で `isStopped = true`

### 入力

- `run("run-1", host)`

### 期待結果

- A: `process` は 0 回、`state=CANCELLED`、`total=3`、`processed=0`
- B: `state=SUCCEEDED`、`total=0`（未処理が残っていないため）

## UT-RUN-009 システムによる停止は実行記録を RUNNING のまま残す

- **ID**: UT-RUN-009
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

実行時間の上限・制約の変化などによる停止では、記録を確定せず WorkManager の再実行に任せることを確認する。

### 前提条件

- 5 枚。2 枚目の処理中に `host.isStopped = true`・`host.stoppedBySystem = true`

### 入力

- `run("run-1", host)`

### 期待結果

- `process` は 2 回で止まる
- DB の行が `state=RUNNING`、`finishedAt=null`、`errorCode=null`、`total=5`、`uploaded=2`（2 枚目までの件数は保存済み）
- `finish` が呼ばれていない（行の `finishedAt` が `null` であることで確認）
- 戻り値は止まった時点の `BatchStatus`（`state=RUNNING`）
- 分類器は `close` されている
- WARN ログに「stopped by the system」が 1 件

## UT-RUN-010 システムによる停止後の再実行は件数を 0 から数え直す

- **ID**: UT-RUN-010
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

同じ実行 ID で再開したとき、前回の件数を引き継がず、送信済みの写真は対象から外れることを確認する。

### 前提条件

- UT-RUN-009 の続き（同じ DB・同じ `runId`）。`photo_record` には 1・2 枚目が UPLOADED。`BatchRunEntity` には `uploaded=2, failed=1, unknown=1`、さらに `finishedAt` と `errorCode` が前回の値として残っているものとする（`markRunning` が消すことの確認）。`host` は停止なしに戻す

### 入力

- `run("run-1", host)`（2 回目）

### 期待結果

- `process` は残りの 3 枚だけ
- 再開直後の最初の `publish` が `state=RUNNING`、`finishedAt=null`、`errorCode=null`、2 回目の `publish` が `total=3`・`uploaded=0`・`failed=0`・`unknown=0`
- 最終 `state=SUCCEEDED`、`total=3`、`uploaded=3`（前回の 2 を足さない）
- `startedAt` は最初の実行のまま

## UT-RUN-011 システムによる停止中に CancellationException が起きても記録は閉じない

- **ID**: UT-RUN-011
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

コルーチンのキャンセル（WorkManager が停止させた）が `process` の外で起きた場合の扱いを確認する。

### 前提条件

- `host.stoppedBySystem = true`。分類器の生成（`newClassifier`）の後、`scan` が `CancellationException` を投げる

### 入力

- `run("run-1", host)`

### 期待結果

- `CancellationException` が呼び出し元へ再送出される
- 実行記録は `RUNNING` のまま（`finish` されない）
- 分類器は `close` されている

## UT-RUN-012 利用者の中断でコルーチンがキャンセルされたら CANCELLED で確定して再送出する

- **ID**: UT-RUN-012
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

システム停止ではないキャンセルでは、記録を `NonCancellable` で `CANCELLED` に確定したうえで、例外を握りつぶさないことを確認する。

### 前提条件

- `host.stoppedBySystem = false`。`scan` が `CancellationException` を投げる（またはジョブをキャンセルして `process` の外で例外になる）

### 入力

- `run("run-1", host)`

### 期待結果

- `CancellationException` が呼び出し元へ再送出される
- 行が `state=CANCELLED`、`finishedAt` が設定済み、`errorCode=null`

## UT-RUN-013 処理中の 1 枚はキャンセルされても最後まで処理して件数を保存する

- **ID**: UT-RUN-013
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

`process` が `NonCancellable` で実行されることを確認する。

### 前提条件

- `process` が、実行中にそのジョブをキャンセルし、その後 `yield()` / `delay` を挟んでから `Outcome.Uploaded(false)` を返す

### 入力

- `run("run-1", scope.launch { … })` のジョブ内で実行し、2 枚目の処理中にジョブをキャンセル

### 期待結果

- 2 枚目の `process` が完了まで走る（`delay` で `CancellationException` にならない）
- 2 枚目の件数（`uploaded=2`）が DB に保存されている
- 3 枚目以降は処理されない

## UT-RUN-014 設定が不足していれば SETTINGS_INCOMPLETE で FAILED

- **ID**: UT-RUN-014
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

必須設定（フォルダ・リージョン・バケット・ベースフォルダ・ID プール ID）のどれかが欠けたとき、権限確認・モデル読み込みへ進まないことを確認する。

### 前提条件

- 設定: 完全な設定から 1 項目ずつ `null` にした 5 通り、および全項目 `null`（`it.each`）

### 入力

- `run("run-1", host)`

### 期待結果

- `state=FAILED`、`errorCode="SETTINGS_INCOMPLETE"`、`finishedAt` が設定済み
- `folders.hasPermission`・`newClassifier`・`scan`・`process` が呼ばれない
- ログは WARN（ERROR ではない）

## UT-RUN-015 フォルダの権限がなければモデルを読む前に FOLDER_PERMISSION_LOST で FAILED

- **ID**: UT-RUN-015
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

権限確認がモデル読み込みより先に行われることを確認する。

### 前提条件

- `folders.hasPermission(folder) = false`

### 入力

- `run("run-1", host)`

### 期待結果

- `state=FAILED`、`errorCode="FOLDER_PERMISSION_LOST"`
- `newClassifier`・`scan`・`process` が呼ばれない
- ERROR ログが 1 件（コード付き）

## UT-RUN-016 モデルを読み込めなければ MODEL_INVALID で FAILED

- **ID**: UT-RUN-016
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

`newClassifier` が `AppException` を投げたとき、元のコードに関係なく `MODEL_INVALID` で失敗することを確認する。

### 前提条件

- `newClassifier` が `AppException(MODEL_INVALID, "bad model")` / `AppException(INFERENCE_ERROR, "x")` を投げる

### 入力

- `run("run-1", host)`

### 期待結果

- どちらも `state=FAILED`、`errorCode="MODEL_INVALID"`
- `scan`・`process` が呼ばれない
- ERROR ログにモデルのエラーメッセージが含まれる

## UT-RUN-017 スキャンでフォルダが読めなければそのコードで FAILED にし、分類器を閉じる

- **ID**: UT-RUN-017
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`scan` が `AppException(FOLDER_PERMISSION_LOST)` を投げたとき、リソースが解放されることを確認する。

### 前提条件

- `hasPermission = true`、`scan` が `AppException(FOLDER_PERMISSION_LOST, "gone")`

### 入力

- `run("run-1", host)`

### 期待結果

- `state=FAILED`、`errorCode="FOLDER_PERMISSION_LOST"`
- 分類器の `close` が 1 回呼ばれている

## UT-RUN-018 想定外の例外は E_UNEXPECTED で FAILED にする

- **ID**: UT-RUN-018
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`AppException` 以外が、握りつぶされず、実行全体の失敗として記録され、呼び出し元へ投げ戻されないことを確認する。

### 前提条件

- A: `newClassifier` が `RuntimeException("boom")`。B: `scan` が `IllegalStateException`。C: `process` が `RuntimeException`

### 入力

- `run("run-1", host)`

### 期待結果

- すべて `state=FAILED`、`errorCode="E_UNEXPECTED"`、例外は送出されない
- B・C では分類器が `close` されている
- ERROR ログが 1 件（例外付き）

## UT-RUN-019 1 枚の失敗では処理を止めない

- **ID**: UT-RUN-019
- **観点**: 繰り返し処理
- **実行手段**: junit
- **理由**: -

### 概要

`Outcome.Failed` が `failed` を加算するだけで、`uploaded`・`unknown` に影響せず、次の写真へ進むことを確認する。

### 前提条件

- 3 枚。結果は `Failed`, `Failed`, `Uploaded(true)`

### 入力

- `run("run-1", host)`

### 期待結果

- `state=SUCCEEDED`、`failed=2`、`uploaded=1`、`unknown=1`、`processed=3`

## UT-RUN-020 process に渡す RunContext は実行の設定と分類器

- **ID**: UT-RUN-020
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`RunContext` の各項目が設定から取り違えなく作られ、全写真で同じ分類器の同じインスタンスが使われることを確認する。

### 前提条件

- UT-RUN-001 の構成。`process` が受け取った `RunContext` を記録する

### 入力

- `run("run-1", host)`

### 期待結果

- `runId="run-1"`、`folderUri`・`region`・`bucket`・`basePrefix`・`threshold` が設定どおり（`threshold == 0.5f` ほか、設定を `0.1f`/`0.95f` に変えた場合も追従）
- 全呼び出しで `classifier` が同じインスタンス（`newClassifier` は 1 回だけ）

## UT-RUN-021 分類器はどの終わり方でも閉じる

- **ID**: UT-RUN-021
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

成功・利用者の中断・システム停止・`process` の例外のすべてで、`close()` がちょうど 1 回呼ばれることを確認する。

### 前提条件

- 4 つの構成（`it.each`）

### 入力

- `run("run-1", host)`

### 期待結果

- すべて `close()` が 1 回。設定不足・権限なしで分類器を作る前に失敗する場合は、生成も `close` もされない

## UT-RUN-022 戻り値は確定後の実行記録と一致する

- **ID**: UT-RUN-022
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`run` が返す `BatchStatus` が、DB に保存された最終行（`BatchStatusMapper.fromEntity`）と同じで、終了時刻が `Clock` の値であることを確認する。

### 前提条件

- UT-RUN-001 の構成

### 入力

- `run("run-1", host)`

### 期待結果

- 戻り値 == `BatchStatusMapper.fromEntity(runs.findById("run-1"))`
- `finishedAt == clock.nowMillis()` の値
- INFO ログに `SUCCEEDED` と件数（`total=… uploaded=… failed=… unknown=…`）が出る
