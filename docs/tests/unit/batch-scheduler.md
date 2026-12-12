# 単体テスト仕様書: BatchScheduler

- 作成日: 2026-12-06
- 対象機能: 設定と一括処理・送信（changes/20261206-settings-batch-upload）
- 対象: `batch/BatchScheduler.kt`（`enqueue`、`cancel`、`isActive`、`reconcile`、`UNIQUE_WORK_NAME`）
- インプット: 詳細設計書 1-1（開始と進捗通知。QUEUED を先に作る、二重起動の防止、`cancel`・`reconcile`）、2-4（BatchScheduler の責務）、5-1-1（UNIQUE_WORK_NAME=`snapsort-batch`、BATCH_RUN_KEEP）、4-1（BatchRunDao の操作）

## 1. テスト方針

- WorkManager のテスト用初期化（`androidx.work:work-testing` の `WorkManagerTestInitHelper.initializeTestWorkManager`、同期 Executor）と Robolectric、インメモリ Room の `BatchRunDao` の実物で実行する（実行手段: junit）。端末は使わない。`BatchWorker` は実際には実行させない（テスト用 WorkManager は制約・初期遅延を満たさない限り動かさない設定にする。必要なら `TestDriver` で状態を `RUNNING` / `SUCCEEDED` に進める）。
- WorkManager の状態を直接作りにくい観点（`BLOCKED`、`FAILED` など）は、`WorkManager` を MockK にして `getWorkInfosForUniqueWorkFlow` / `getWorkInfoByIdFlow` / `cancelWorkById` / `enqueueUniqueWork` を差し替えて検証する。
- `Clock` は固定、`AppLogger` は記録用 `Sink`。
- 規約: 「有効な実行」は、一意の作業 `snapsort-batch` の中で、`isFinished` でない（ENQUEUED / RUNNING / BLOCKED）WorkInfo。`enqueue` は `Mutex` で直列化し、有効な実行があればその ID を返す。実行記録（QUEUED）は `enqueueUniqueWork`（`KEEP`）より前に作る。
- 対象外: `BatchWorker` の動作（結合・android-instrumented）、実行記録の SQL（Room は android-instrumented）、起動時の呼び出し（`MainApplication`）。

## 2. テストデータ方針

- 実行 ID は `OneTimeWorkRequest.id`（UUID 文字列）。`reconcile` の対象行は `BatchRunEntity(runId = UUID, state = QUEUED / RUNNING)` を `runs.insert` で作る。
- 固定時刻 `Clock.nowMillis() = 5_000`（行の `startedAt`、`finishedAt` の期待値）。
- 各テストで DB・WorkManager を新規に初期化する。

## 3. テストケース

## UT-SCHED-001 最初の enqueue は QUEUED の記録を作って作業を登録する

- **ID**: UT-SCHED-001
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

有効な実行がないとき、新しい実行 ID で QUEUED の行が作られ、一意の作業として登録されることを確認する。

### 前提条件

- 作業なし・行なし

### 入力

- `enqueue()`

### 期待結果

- 戻り値の実行 ID が UUID 形式
- `batch_run` に `runId=<戻り値>`、`state=QUEUED`、`startedAt=5_000`、件数 0、`finishedAt=null` の行が 1 件
- `getWorkInfosForUniqueWork("snapsort-batch")` に ENQUEUED（または RUNNING）の WorkInfo が 1 件で、その `id` が戻り値と一致
- INFO ログ（`batch queued`）が 1 件

## UT-SCHED-002 実行記録は作業の登録より先に作る

- **ID**: UT-SCHED-002
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

`getBatchStatus` が開始直後から実行を返せるよう、`insert` → `enqueueUniqueWork` の順であることを確認する。

### 前提条件

- `WorkManager` と `BatchRunDao` を MockK にして呼び出し順を記録（`verifyOrder`）

### 入力

- `enqueue()`

### 期待結果

- `runs.insert(QUEUED の行)` の後に `workManager.enqueueUniqueWork("snapsort-batch", ExistingWorkPolicy.KEEP, request)`
- 挿入した行の `runId` とリクエストの `id` が一致

## UT-SCHED-003 有効な実行があれば新しい行を作らず既存の ID を返す

- **ID**: UT-SCHED-003
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

二重起動の防止を確認する。

### 前提条件

- 1 回目の `enqueue()` 済み（ENQUEUED）

### 入力

- `enqueue()` をもう 2 回

### 期待結果

- 3 回とも同じ実行 ID
- `batch_run` は 1 行のまま、作業も 1 件のまま

## UT-SCHED-004 同時に呼んでも実行は 1 つだけ

- **ID**: UT-SCHED-004
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

`Mutex` による直列化を確認する（有効な実行の確認から登録までを他の呼び出しが割り込まない）。

### 前提条件

- なし

### 入力

- 10 個のコルーチンから同時に `enqueue()`

### 期待結果

- 10 個の戻り値がすべて同じ
- `batch_run` が 1 行、作業が 1 件

## UT-SCHED-005 実行中・待機中の作業も有効な実行として扱う

- **ID**: UT-SCHED-005
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

ENQUEUED・RUNNING・BLOCKED の WorkInfo があるとき `enqueue()` が新規登録せず、`isActive()` が true になることを確認する。

### 前提条件

- `getWorkInfosForUniqueWorkFlow` が、状態 ENQUEUED / RUNNING / BLOCKED の WorkInfo を 1 件返す（`it.each`）

### 入力

- `enqueue()`、`isActive()`

### 期待結果

- `enqueue()` は、その WorkInfo の ID を返し、`insert`・`enqueueUniqueWork` を呼ばない
- `isActive() == true`

## UT-SCHED-006 前の実行が終わっていれば新しい実行を作る

- **ID**: UT-SCHED-006
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

SUCCEEDED / FAILED / CANCELLED の WorkInfo は有効でないため、新しい実行が登録されることを確認する。

### 前提条件

- 終了状態の WorkInfo が 1 件ある（`it.each`）。古い行も `SUCCEEDED` で残っている

### 入力

- `enqueue()`、`isActive()`（enqueue の前）

### 期待結果

- 事前の `isActive() == false`
- 新しい実行 ID（古い ID と異なる）で、新しい QUEUED 行が追加される（行は合計 2 件）

## UT-SCHED-007 有効な実行がなければ isActive は false

- **ID**: UT-SCHED-007
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

作業が 1 件もない（空のリスト）場合を確認する。

### 前提条件

- 作業なし

### 入力

- `isActive()`

### 期待結果

- `false`

## UT-SCHED-008 QUEUED のままの実行を cancel すると CANCELLED で確定する

- **ID**: UT-SCHED-008
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

ワーカーが動かない（ENQUEUED）実行の中断を、スケジューラが記録に反映することを確認する。

### 前提条件

- `enqueue()` 済み（WorkInfo ENQUEUED、行 QUEUED）

### 入力

- `cancel()`

### 期待結果

- `cancelWorkById(<id>)` が呼ばれ、WorkInfo が CANCELLED になる
- 行が `state=CANCELLED`、`finishedAt=5_000`、`errorCode=null`

## UT-SCHED-009 RUNNING の実行を cancel しても記録は触らない

- **ID**: UT-SCHED-009
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

実行中の作業はワーカーが 1 枚の処理後に確定するため、スケジューラは取り消しだけ依頼することを確認する。

### 前提条件

- `getWorkInfosForUniqueWorkFlow` が RUNNING の WorkInfo を返す。行は `RUNNING`

### 入力

- `cancel()`

### 期待結果

- `cancelWorkById` が 1 回
- `runs.finish` が呼ばれず、行は `RUNNING`・`finishedAt=null` のまま

## UT-SCHED-010 BLOCKED の実行を cancel した場合も QUEUED なら確定する

- **ID**: UT-SCHED-010
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`ENQUEUED` と `BLOCKED` の両方が、ワーカー未開始として扱われることを確認する。

### 前提条件

- WorkInfo が BLOCKED。行は `QUEUED`

### 入力

- `cancel()`

### 期待結果

- 行が `CANCELLED` で確定する

## UT-SCHED-011 ENQUEUED でも、行が QUEUED でなければ上書きしない

- **ID**: UT-SCHED-011
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

システム停止後の再実行待ち（WorkInfo は ENQUEUED、行は RUNNING）のような状態で、`cancel` が行を誤って確定しないことを確認する。

### 前提条件

- WorkInfo が ENQUEUED。行は `RUNNING`（または行なし）

### 入力

- `cancel()`

### 期待結果

- `cancelWorkById` は呼ばれる
- 行は `RUNNING` のまま（`finish` が呼ばれない）。行がなくても例外にならない

## UT-SCHED-012 有効な実行がなければ cancel は何もしない

- **ID**: UT-SCHED-012
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

終了済み・作業なしのとき、`cancel` が例外なく何も変えないことを確認する。

### 前提条件

- 作業なし / 終了済みの WorkInfo のみ。行は `SUCCEEDED`

### 入力

- `cancel()` を 2 回

### 期待結果

- `cancelWorkById` が呼ばれない
- 行は変わらない

## UT-SCHED-013 reconcile: 作業が存在しない QUEUED / RUNNING の行は FAILED(E_UNEXPECTED) で閉じる

- **ID**: UT-SCHED-013
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

プロセス強制終了・アプリ更新で作業ごと消えた実行が、「実行中」のまま残らないことを確認する。

### 前提条件

- QUEUED の行と RUNNING の行（それぞれ UUID）。WorkManager には対応する WorkInfo がない（`getWorkInfoByIdFlow` が `null` を流す）

### 入力

- `reconcile()`

### 期待結果

- 2 行とも `state=FAILED`、`errorCode="E_UNEXPECTED"`、`finishedAt=5_000`
- WARN ログが 2 件（`work missing`、コード `E_UNEXPECTED`）

## UT-SCHED-014 reconcile: 作業が終了している行は閉じる

- **ID**: UT-SCHED-014
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

WorkInfo の終了状態ごとに、行の確定状態が決まることを確認する。

### 前提条件

- 行 `RUNNING` と、WorkInfo の状態（`it.each`）: `SUCCEEDED` / `FAILED` / `CANCELLED`

### 入力

- `reconcile()`

### 期待結果

- `SUCCEEDED` → `FAILED`・`E_UNEXPECTED`（記録が終了していないのに作業が成功した異常）
- `FAILED` → `FAILED`・`E_UNEXPECTED`
- `CANCELLED` → `CANCELLED`・`errorCode=null`
- いずれも `finishedAt=5_000`

## UT-SCHED-015 reconcile: 作業が生きている行には触れない

- **ID**: UT-SCHED-015
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

ENQUEUED・RUNNING・BLOCKED の作業に対応する行（再開待ちを含む）は、そのまま残すことを確認する。

### 前提条件

- 行 `RUNNING` / `QUEUED` と、WorkInfo の状態（`it.each`）: `ENQUEUED` / `RUNNING` / `BLOCKED`

### 入力

- `reconcile()`

### 期待結果

- `runs.finish` が呼ばれない。行は変わらない

## UT-SCHED-016 reconcile: 複数の行をそれぞれ判定し、終了済みの行は対象にしない

- **ID**: UT-SCHED-016
- **観点**: 繰り返し処理
- **実行手段**: junit
- **理由**: -

### 概要

`findActive()` の結果（QUEUED / RUNNING）だけを、1 件ずつ独立に処理することを確認する。

### 前提条件

- 行 A（RUNNING・作業なし）、行 B（RUNNING・作業 ENQUEUED）、行 C（QUEUED・作業 CANCELLED）、行 D（SUCCEEDED・作業なし）

### 入力

- `reconcile()`

### 期待結果

- A: `FAILED`、B: 変更なし、C: `CANCELLED`、D: 変更なし（`SUCCEEDED` のまま）

## UT-SCHED-017 reconcile: 対象がなければ何もしない

- **ID**: UT-SCHED-017
- **観点**: 繰り返し処理
- **実行手段**: junit
- **理由**: -

### 概要

0 件のとき、WorkManager への問い合わせも書き込みも行わないことを確認する。

### 前提条件

- `batch_run` が空、または全行が終了状態

### 入力

- `reconcile()` を 2 回

### 期待結果

- 例外なし。`getWorkInfoByIdFlow` が呼ばれない。行は変わらない（2 回目も同じ）

## UT-SCHED-018 一意の作業名は snapsort-batch

- **ID**: UT-SCHED-018
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

詳細設計 5-1-1 の固定値であることを確認する。

### 前提条件

- なし

### 入力

- `BatchScheduler.UNIQUE_WORK_NAME`

### 期待結果

- `"snapsort-batch"`

## UT-SCHED-019 enqueue → cancel → enqueue で別の実行になる

- **ID**: UT-SCHED-019
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

QUEUED のまま中断した後に、もう一度開始できる（有効な実行ではなくなる）ことを確認する。

### 前提条件

- なし

### 入力

- `enqueue()` → `cancel()` → `isActive()` → `enqueue()`

### 期待結果

- 1 つ目の実行は `CANCELLED`、`isActive() == false`
- 2 つ目の `enqueue()` は 1 つ目と異なる ID で新しい QUEUED 行を作る
