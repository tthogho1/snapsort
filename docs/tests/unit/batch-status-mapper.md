# 単体テスト仕様書: BatchStatusMapper

- 作成日: 2026-12-06
- 対象機能: 設定と一括処理・送信（changes/20261206-settings-batch-upload）
- 対象: `batch/BatchStatus.kt`（`BatchStatus.processed`、`BatchStatusMapper.fromEntity` / `toProgress` / `fromProgress`）
- インプット: 詳細設計書 2-4（BatchStatus / BatchStatusMapper）、6-1（`processed = uploaded + failed`、`unknown` は `uploaded` の内数）、1-2（WorkManager の進捗データ）

## 1. テスト方針

- `androidx.work.Data`（`workDataOf`）を使うため、JUnit 5 + Robolectric で JVM 上で実行する（実行手段: junit）。モックは使わず、`BatchRunEntity` と `Data` の実物を扱う。
- 時刻はエポックミリ秒（`Long`）のまま扱う。ISO 8601 への変換は bridge の `Mappers` の責務（mappers.md）。
- `fromProgress` は WorkManager の進捗には `finishedAt`・`errorCode` が入らないため、常に `null` にする。`runId` は呼び出し側が渡す。
- 対象外: WorkManager 本体、Room の保存。

## 2. テストデータ方針

- 標準の `BatchRunEntity`: `runId="run-1"`, `state=RUNNING`, `total=10`, `uploaded=5`, `failed=2`, `unknownCount=1`, `errorCode=null`, `startedAt=1_700_000_000_000`, `finishedAt=null`。
- 標準の `BatchStatus`: 上と同じ内容（`unknown=1`）。
- `RunState` は 5 値（`QUEUED` / `RUNNING` / `SUCCEEDED` / `FAILED` / `CANCELLED`）。

## 3. テストケース

## UT-BSM-001 fromEntity は実行記録の全項目を写す

- **ID**: UT-BSM-001
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`unknownCount` が `unknown` に写るなど、項目の取り違えがないことを確認する。

### 前提条件

- 各項目が異なる値の `BatchRunEntity`（終了済み: `state=FAILED`, `errorCode="MODEL_INVALID"`, `finishedAt=1_700_000_100_000`）

### 入力

- `fromEntity(entity)`

### 期待結果

- `runId`・`state`・`total`・`uploaded`・`failed`・`unknown(=unknownCount)`・`startedAt`・`finishedAt`・`errorCode` がすべて元の値と一致

## UT-BSM-002 fromEntity は未終了の行で finishedAt・errorCode を null のまま写す

- **ID**: UT-BSM-002
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### 概要

`null` の項目が保たれることを確認する。

### 前提条件

- 標準の `BatchRunEntity`（`finishedAt = null`、`errorCode = null`）

### 入力

- `fromEntity(entity)`

### 期待結果

- `finishedAt == null`、`errorCode == null`

## UT-BSM-003 processed は uploaded + failed で、unknown は含めない

- **ID**: UT-BSM-003
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

`unknown` が `uploaded` の内数であり、二重に数えないことを確認する。

### 前提条件

- なし

### 入力

- `(uploaded, failed, unknown)` = `(0,0,0)` / `(5,2,1)` / `(3,0,3)` / `(0,4,0)` / `(Int 大きめ: 1_000_000, 2_000_000, 500_000)`（`it.each`）

### 期待結果

- `processed` が `0` / `7` / `3` / `4` / `3_000_000`

## UT-BSM-004 toProgress は状態と件数と開始時刻を Data に入れる

- **ID**: UT-BSM-004
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

進捗に載せる項目と、載せない項目を確認する。

### 前提条件

- 標準の `BatchStatus`

### 入力

- `toProgress(status)`

### 期待結果

- `Data` のキーが `state`（`"RUNNING"`）・`total`（10）・`uploaded`（5）・`failed`（2）・`unknown`（1）・`startedAt`（Long）の 6 つ
- `finishedAt`・`errorCode`・`runId` は入らない

## UT-BSM-005 toProgress と fromProgress で往復できる

- **ID**: UT-BSM-005
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### 概要

進捗データを読み戻すと、実行 ID（引数）以外が元と一致し、終了系の項目が `null` になることを確認する。

### 前提条件

- 5 つの `RunState` ごとに、標準の `BatchStatus` の `state` を変える（`it.each`）

### 入力

- `fromProgress("run-9", toProgress(status))`

### 期待結果

- `runId == "run-9"`（引数）、`state`・`total`・`uploaded`・`failed`・`unknown`・`startedAt` が元と同じ、`processed` が同じ
- `finishedAt == null`、`errorCode == null`

## UT-BSM-006 進捗がまだなければ fromProgress は null

- **ID**: UT-BSM-006
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### 概要

ワーカーが進捗を発行する前の空の `Data`（`Data.EMPTY`）で `null` を返すことを確認する。

### 前提条件

- なし

### 入力

- `fromProgress("run-1", Data.EMPTY)`、`state` を含まない `Data`

### 期待結果

- `null`

## UT-BSM-007 件数や開始時刻が欠けていれば 0 で補う

- **ID**: UT-BSM-007
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

`state` だけがある `Data` の既定値を確認する。

### 前提条件

- `workDataOf("state" to "QUEUED")`

### 入力

- `fromProgress("run-1", data)`

### 期待結果

- `state=QUEUED`、`total=uploaded=failed=unknown=0`、`startedAt=0`

## UT-BSM-008 Long の開始時刻と大きな件数を損なわない

- **ID**: UT-BSM-008
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

`Int` に収まらない開始時刻が往復で壊れないことを確認する。

### 前提条件

- `startedAt = 4_102_444_800_000`（2100 年）、`total = Int.MAX_VALUE`

### 入力

- `fromProgress("run-1", toProgress(status))`

### 期待結果

- `startedAt` と `total` が元の値と完全に一致

## UT-BSM-009 不明な state 文字列は例外になる

- **ID**: UT-BSM-009
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

`RunState` にない文字列を持つ `Data` を読むと、`IllegalArgumentException` になる現在の挙動を確認する（呼び出し側 `BatchWorker` は自分が作った進捗だけを読むため、通常は起きない）。

### 前提条件

- `workDataOf("state" to "PAUSED")`

### 入力

- `fromProgress("run-1", data)`

### 期待結果

- `IllegalArgumentException`

## UT-BSM-010 同じ入力に対して毎回同じ結果を返す

- **ID**: UT-BSM-010
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

`fromEntity` と `toProgress` が副作用を持たないことを確認する。

### 前提条件

- 標準の `BatchRunEntity`

### 入力

- `fromEntity` と `toProgress` をそれぞれ 2 回

### 期待結果

- 2 回の結果が等しい（`BatchStatus` は `==`、`Data` は `==`）
