# 単体テスト仕様書: useBatch

- 作成日: 2026-12-06
- 対象機能: 設定と一括処理・送信（changes/20261206-settings-batch-upload）
- 対象: `src/hooks/useBatch.ts`（`useBatch`、`isRunActive`）
- インプット: 詳細設計書 7-3（useBatch: 購読してから初期取得、イベント優先、`isRunning`、`start` / `cancel`）、7-2（開始前に POST_NOTIFICATIONS を要求。API 33 以上。結果に関係なく続ける）、1-1（`getBatchStatus` / `onBatchProgress`）

## 1. テスト方針

- React Native Testing Library（`renderHook`）+ Jest（preset `react-native`）で JS のみで実行する（実行手段: jest）。端末・エミュレータは使わない。
- TurboModule は `src/test/mockSnapSort.ts` の `createNativeMock()` を `jest.mock('../src/specs/NativeSnapSort', …)` で差し込む。進捗イベントは `emitProgress(status)`（`DeviceEventEmitter` 経由。`snapSort.onBatchProgress` が購読するもの）で送る。`getBatchStatus` / `startBatch` / `cancelBatch` の決着は、テスト側で作った `Promise`（`resolve` / `reject` を外から呼べるもの）で制御し、「イベントが先 / 初期取得が先」の順序を決定的に作る。
- 状態更新は `act` で包む。`Platform.OS` と `Platform.Version` は `jest.replaceProperty` で切り替え、`PermissionsAndroid.request` は `jest.spyOn` で差し替える。
- `gotEvent` の優先は、状態の最終値と `loaded` で確認する。内部の `ref` は見ない。
- 対象外: 画面での表示（App のテスト）、ネイティブ側の送信（Kotlin のテスト）。

## 2. テストデータ方針

- `status(partial)`（`mockSnapSort.ts`）: `runId='run-1'`、`state='RUNNING'`、`total=10` が既定。例: 古い `status({ processed: 1, uploaded: 1 })`、新しい `status({ processed: 5, uploaded: 5 })`。
- 各テストの前に `jest.clearAllMocks()` とモックの既定実装の復元を行い、`DeviceEventEmitter` の購読が残らないよう `unmount` する。

## 3. テストケース

## UT-UB-001 マウント時に最新の実行を取得して status と loaded を設定する

- **ID**: UT-UB-001
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

初期取得の成功経路を確認する。

### 前提条件

- `getBatchStatus` が `status({ state: 'RUNNING', processed: 3 })` で resolve する

### 入力

- `renderHook(() => useBatch())`

### 期待結果

- 取得前: `status === null`、`loaded === false`、`isRunning === false`
- 取得後: `status` が取得した値、`loaded === true`、`isRunning === true`

## UT-UB-002 実行記録がなければ status は null のまま loaded になる

- **ID**: UT-UB-002
- **観点**: NULL/None処理
- **実行手段**: jest
- **理由**: -

### 概要

初回起動で `getBatchStatus` が `null` を返す場合を確認する。

### 前提条件

- `getBatchStatus` が `null` で resolve する

### 入力

- `renderHook(() => useBatch())`

### 期待結果

- `status === null`、`loaded === true`、`isRunning === false`

## UT-UB-003 初期取得に失敗しても loaded になり、例外は出ない

- **ID**: UT-UB-003
- **観点**: 例外ハンドリング
- **実行手段**: jest
- **理由**: -

### 概要

`getBatchStatus` の reject が握られ（開始ボタンが使える状態を保ち）、未処理の Promise 拒否にならないことを確認する。

### 前提条件

- `getBatchStatus` が `{ code: 'E_UNEXPECTED' }` で reject する

### 入力

- `renderHook(() => useBatch())`

### 期待結果

- `status === null`、`loaded === true`
- 未処理の Promise 拒否・`console.error` がない

## UT-UB-004 購読してから初期取得を呼ぶ

- **ID**: UT-UB-004
- **観点**: 非同期処理
- **実行手段**: jest
- **理由**: -

### 概要

取得と購読の間にイベントを取りこぼさないよう、`onBatchProgress` の購読が `getBatchStatus` より先であることを確認する。

### 前提条件

- `DeviceEventEmitter.addListener` と `getBatchStatus` の呼び出し順を記録する

### 入力

- `renderHook(() => useBatch())`

### 期待結果

- `addListener('onBatchProgress', …)` が 1 回、その後に `getBatchStatus` が 1 回

## UT-UB-005 進捗イベントで status が更新され loaded になる

- **ID**: UT-UB-005
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

実行中のイベントが逐次反映され、終了状態で `isRunning` が false に戻ることを確認する。

### 前提条件

- `getBatchStatus` が `null` で resolve 済み

### 入力

- `emitProgress` を順に: `QUEUED`、`RUNNING(processed=3)`、`SUCCEEDED(processed=10, finishedAt あり)`

### 期待結果

- 各時点で `status` が直近のイベントの値
- `isRunning` が `true, true, false`

## UT-UB-006 初期取得より先にイベントを受けたら、遅れて届いた初期取得は無視する

- **ID**: UT-UB-006
- **観点**: 非同期処理
- **実行手段**: jest
- **理由**: -

### 概要

`gotEvent` の優先（詳細設計 7-3）。新しい状態を古い初期値で上書きしないことを確認する。

### 前提条件

- `getBatchStatus` が、テスト側で後から決着できる Promise（`status({ processed: 1 })` という古い値）

### 入力

- `renderHook` → `emitProgress(status({ processed: 5, uploaded: 5 }))` → その後に `getBatchStatus` を古い値で resolve

### 期待結果

- イベントの直後に `status.processed === 5`、`loaded === true`
- 初期取得の決着後も `status.processed === 5` のまま（`1` に戻らない）

## UT-UB-007 初期取得が先に届いても、後のイベントで上書きされる

- **ID**: UT-UB-007
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

通常の順序（初期取得 → イベント）で、最新のイベントが反映されることを確認する。

### 前提条件

- `getBatchStatus` が `status({ processed: 1 })` で resolve 済み

### 入力

- `emitProgress(status({ processed: 4 }))`

### 期待結果

- `status.processed === 4`

## UT-UB-008 イベントを先に受け、初期取得が失敗しても status を保つ

- **ID**: UT-UB-008
- **観点**: 組み合わせ
- **実行手段**: jest
- **理由**: -

### 概要

イベント優先と取得失敗の組み合わせを確認する。

### 前提条件

- `getBatchStatus` が後から reject できる Promise

### 入力

- `emitProgress(status({ processed: 2 }))` → `getBatchStatus` を reject

### 期待結果

- `status.processed === 2` のまま、`loaded === true`、例外なし

## UT-UB-009 isRunning は QUEUED と RUNNING のときだけ true

- **ID**: UT-UB-009
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

`isRunActive` の全状態を確認する。

### 前提条件

- なし

### 入力

- `isRunActive` に `null` / `QUEUED` / `RUNNING` / `SUCCEEDED` / `FAILED` / `CANCELLED`（`it.each`）。フック経由でも `QUEUED` と `FAILED` を 1 回ずつ確認

### 期待結果

- `false` / `true` / `true` / `false` / `false` / `false`

## UT-UB-010 アンマウント後は購読を解除し、状態を更新しない

- **ID**: UT-UB-010
- **観点**: 非同期処理
- **実行手段**: jest
- **理由**: -

### 概要

`unsubscribe` の呼び出しと、アンマウント後に決着・発火しても警告が出ないことを確認する。

### 前提条件

- `getBatchStatus` が後から決着できる Promise。`console.error` を `jest.spyOn` で監視

### 入力

- `renderHook` → `unmount()` → `getBatchStatus` を resolve → `emitProgress(status())`

### 期待結果

- `DeviceEventEmitter` のリスナーが 0 件になる（購読解除）
- `console.error`（act 警告・アンマウント済み更新の警告）が呼ばれない

## UT-UB-011 start は通知の権限を要求してから開始し、状態を取り直す

- **ID**: UT-UB-011
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

Android 13 以上での呼び出し順と、開始直後の `getBatchStatus` の再取得を確認する。

### 前提条件

- `Platform.OS = 'android'`、`Platform.Version = 33`。`PermissionsAndroid.request` が `'granted'` を返す。`startBatch` が `'run-1'`、再取得の `getBatchStatus` が `status({ state: 'QUEUED', total: 0 })`

### 入力

- `await act(() => result.current.start())`

### 期待結果

- 呼び出し順: `PermissionsAndroid.request(POST_NOTIFICATIONS)` → `startBatch` → `getBatchStatus`
- `status` が再取得した `QUEUED`、`isRunning === true`

## UT-UB-012 通知の権限は API 33 未満・Android 以外では要求しない

- **ID**: UT-UB-012
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

`Platform.Version` の境界（32 と 33）と、プラットフォームによる分岐を確認する。

### 前提条件

- `(OS, Version)` = `('android', 32)` / `('android', 33)` / `('android', 34)` / `('ios', 17)`（`it.each`）

### 入力

- `start()`

### 期待結果

- `PermissionsAndroid.request` の呼び出しが 0 / 1 / 1 / 0 回
- どの場合も `startBatch` は 1 回呼ばれる

## UT-UB-013 通知の権限を拒否・失敗しても開始する

- **ID**: UT-UB-013
- **観点**: 例外ハンドリング
- **実行手段**: jest
- **理由**: -

### 概要

結果に関係なく処理を続ける（通知が出ないだけ）ことを確認する。

### 前提条件

- Android 33。`PermissionsAndroid.request` が `'denied'` / `'never_ask_again'` で resolve、または例外で reject（`it.each`）

### 入力

- `start()`

### 期待結果

- `start()` が resolve し、`startBatch` が 1 回呼ばれる
- 例外が伝わらない

## UT-UB-014 startBatch が失敗したら start も失敗し、状態は変えない

- **ID**: UT-UB-014
- **観点**: エラー出力
- **実行手段**: jest
- **理由**: -

### 概要

`E_UNEXPECTED` などの reject が呼び出し元（HomeScreen のトースト表示）へ伝わることを確認する。

### 前提条件

- `startBatch` が `{ code: 'E_UNEXPECTED' }` で reject。`status` は `RUNNING` ではなく `SUCCEEDED` の値で初期化済み

### 入力

- `start()`

### 期待結果

- `start()` が `{ code: 'E_UNEXPECTED' }` で reject される
- `getBatchStatus` の再取得は行われず、`status` は変わらない

## UT-UB-015 開始直後の取り直しが、すでに届いた新しい進捗を上書きしない

- **ID**: UT-UB-015
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

`prev.runId === s.runId && prev.processed > s.processed` のとき `prev` を保つ規則を確認する。

### 前提条件

- `status` は `status({ runId: 'run-1', processed: 5 })`（イベントで設定済み）
- 再取得の `getBatchStatus` の結果（`it.each`）: A: `processed: 3`（同じ `runId`・古い）、B: `processed: 5`（同じ値）、C: `processed: 8`、D: `runId: 'run-2'`・`processed: 0`

### 入力

- `start()`

### 期待結果

- A: `status.processed === 5`（古い取り直しは無視）
- B: 再取得の値（等しいので上書き）
- C: `processed === 8`
- D: `runId === 'run-2'`（別の実行は上書き）

## UT-UB-016 開始直後の取り直しで null が返る場合

- **ID**: UT-UB-016
- **観点**: NULL/None処理
- **実行手段**: jest
- **理由**: -

### 概要

再取得の結果が `null` のときの現在の挙動を確認する（`prev` があっても `s` が `null` なら `null` になる）。

### 前提条件

- `status` に値あり、再取得の `getBatchStatus` が `null`

### 入力

- `start()`

### 期待結果

- `status === null`（現在の実装の挙動。実運用では `startBatch` が行を作るため `null` にはならない）

## UT-UB-017 cancel は cancelBatch を呼び、結果を伝える

- **ID**: UT-UB-017
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

中断の呼び出しと、reject の伝播を確認する。

### 前提条件

- A: `cancelBatch` が成功。B: `cancelBatch` が `{ code: 'E_UNEXPECTED' }` で reject

### 入力

- `cancel()`

### 期待結果

- A: `cancelBatch` が 1 回、`cancel()` が resolve
- B: `cancel()` が同じ値で reject される（呼び出し側がトースト表示する）
- どちらも `status` は変わらない（状態の更新はイベントで届く）

## UT-UB-018 start と cancel は再描画しても同じ関数

- **ID**: UT-UB-018
- **観点**: 冪等性
- **実行手段**: jest
- **理由**: -

### 概要

`useCallback` により関数の同一性が保たれ、子コンポーネントが不要に再描画されないことを確認する。

### 前提条件

- なし

### 入力

- `rerender` と、イベントによる状態更新の前後で `result.current.start` / `cancel` を比較

### 期待結果

- 同一の関数オブジェクト（`toBe`）

## UT-UB-019 getBatchStatus はマウント時に 1 回だけ呼ばれる

- **ID**: UT-UB-019
- **観点**: 繰り返し処理
- **実行手段**: jest
- **理由**: -

### 概要

再描画・イベントで再取得しないことを確認する（`start` による再取得は別）。

### 前提条件

- なし

### 入力

- `rerender` を 2 回、`emitProgress` を 2 回

### 期待結果

- `getBatchStatus` が合計 1 回
- `addListener` の登録が 1 回
