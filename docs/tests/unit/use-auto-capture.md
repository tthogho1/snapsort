# 単体テスト仕様書: useAutoCapture

- 作成日: 2026-12-20
- 対象機能: 自動撮影 O-05（changes/20261220-auto-capture）
- 対象: `src/hooks/useAutoCapture.ts`（`useAutoCapture`: `value`、`modelLabels`、`loadError`、`setEnabled`、`setLabels`）
- インプット: 詳細設計書 7-3（useAutoCapture: フォーカスのたびに `getModelLabels()` と `getAutoCaptureSettings()` を読む。読み込みの間に保存を行っていたら、読んだ値で上書きしない。`setEnabled` / `setLabels` は表示をすぐ切り替えてから保存し、保存は呼んだ順に 1 件ずつ、最新の呼び出しの結果だけ反映、失敗したら直前の保存値に戻して false を返す。`setLabels([])` は自動撮影もオフにする）、6-1（`getModelLabels` / `getAutoCaptureSettings` / `saveAutoCaptureSettings` の Codegen 仕様）、5-3（MSG-028 は画面が出す）、8（テスト方針: `useAutoCapture` の保存の順序）。コードレビュー（tasklist）: 保存を呼んだ順に 1 件ずつ行う、画面の読み込みがその間に行った保存を上書きしない

## 1. テスト方針

- React Native Testing Library（`renderHook`）+ Jest（preset `react-native`）で JS のみで実行する（実行手段: jest）。端末・エミュレータは使わない。
- TurboModule は `src/test/mockSnapSort.ts` の `createNativeMock()` を `jest.mock('../specs/NativeSnapSort', …)` で差し込む。`getModelLabels` / `getAutoCaptureSettings` / `saveAutoCaptureSettings` は `jest.fn` で、決着（resolve / reject）をテスト側の `Promise`（外から解決できるもの）で制御し、「読み込みが先 / 保存が先」「結果の返る順」を決定的に作る。
- `useFocusEffect`（`@react-navigation/native`）は `jest.mock` で差し替え、「マウント時（フォーカス）に 1 回実行し、クリーンアップを返す」素朴な実装にする。再フォーカスは、クリーンアップを呼んでから同じ効果をもう一度実行するヘルパー（`blur()` / `focus()`）で再現する。
- 状態更新は `act` で包む。`jest.useFakeTimers` は不要（時間に依存しない）。
- 画面側の表示（MSG-028 の通知、スイッチの有効・無効）は camera-screen.md。ネイティブ側の保存（一覧にないラベルを捨てる）は snap-sort-module.md。ここではフックの状態と呼び出しの順序だけを確認する。
- 対象外: ネイティブとの実通信、`LabelPicker` の操作。

## 2. テストデータ方針

- モデルのラベル一覧: `MODEL_LABELS = ['person','bicycle','car','dog','cat']`（`mockSnapSort.ts`）。
- 保存済みの設定: `OFF = { enabled: false, labels: [] }`、`ON = { enabled: true, labels: ['dog'] }`。
- 保存の結果は既定でネイティブ側の動作に合わせ、入力のラベルのうち一覧にあるものだけを返す（`mockSnapSort.ts` の既定）。
- 各テストの前に `jest.clearAllMocks()` と既定のモック実装を復元し、`unmount` する。

## 3. テストケース

### 3-1. 読み込み

## UT-UAC-001 フォーカスで、ラベル一覧と保存済みの設定を読み込む

- **ID**: UT-UAC-001
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

初期状態と、読み込み成功後の状態を確認する。

### 前提条件

- `getModelLabels` が `MODEL_LABELS` を、`getAutoCaptureSettings` が `ON` を resolve する

### 入力

- `renderHook(() => useAutoCapture())`

### 期待結果

- 読み込み前: `value = { enabled: false, labels: [] }`、`modelLabels === null`、`loadError === null`
- 読み込み後: `modelLabels` が `MODEL_LABELS`、`value` が `ON`、`loadError === null`
- `getModelLabels` と `getAutoCaptureSettings` が各 1 回

## UT-UAC-002 フォーカスが戻るたびに読み直す

- **ID**: UT-UAC-002
- **観点**: 繰り返し処理
- **実行手段**: jest
- **理由**: -

### 概要

タブを離れて戻るたびに最新の値を読むこと（設定画面などで変わりうるため）を確認する。

### 前提条件

- 1 回目の読み込みは `OFF`。2 回目の `getAutoCaptureSettings` は `ON` を返す

### 入力

- マウント → `blur()` → `focus()`

### 期待結果

- 各関数が計 2 回呼ばれる
- 再フォーカス後の `value` が `ON`

## UT-UAC-003 読み込みに失敗したら loadError を持ち、一覧は null のまま

- **ID**: UT-UAC-003
- **観点**: 例外ハンドリング
- **実行手段**: jest
- **理由**: -

### 概要

`getModelLabels` の失敗（`{ code: 'MODEL_INVALID' }`）で `loadError` が設定され、`modelLabels` は null、`value` は初期値のままであることを確認する。

### 前提条件

- `getModelLabels` が `{ code: 'MODEL_INVALID' }` で reject する。`getAutoCaptureSettings` は成功

### 入力

- マウント

### 期待結果

- `loadError` が reject された値、`modelLabels === null`
- `value` は `OFF` のまま（2 つの読み込みは一括で扱い、片方の失敗で他方も反映しない）
- 例外が外へ出ない（未処理の rejection なし）

## UT-UAC-004 設定の読み込みだけが失敗しても、どちらも反映しない

- **ID**: UT-UAC-004
- **観点**: 組み合わせ
- **実行手段**: jest
- **理由**: -

### 概要

`getAutoCaptureSettings` だけが reject しても、`modelLabels` は設定されない（`Promise.all`）ことを確認する。

### 前提条件

- `getModelLabels` は成功、`getAutoCaptureSettings` が reject

### 入力

- マウント

### 期待結果

- `loadError` が設定され、`modelLabels === null`、`value` が `OFF`

## UT-UAC-005 失敗の後、フォーカスが戻って読み込みに成功したら loadError を消す

- **ID**: UT-UAC-005
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

一時的な失敗から復帰できること（再読み込みで `loadError = null`）を確認する。

### 前提条件

- 1 回目は reject、2 回目は成功

### 入力

- マウント → `blur()` → `focus()`

### 期待結果

- 2 回目の後、`loadError === null`、`modelLabels` が `MODEL_LABELS`、`value` が読み込んだ値

## UT-UAC-006 読み込みの間に保存を行ったら、読んだ値で上書きしない

- **ID**: UT-UAC-006
- **観点**: 非同期処理
- **実行手段**: jest
- **理由**: -

### 概要

コードレビュー [低] の修正。読み込み（`getAutoCaptureSettings`）が遅れている間に利用者がスイッチを入れたとき、後から届く古い値で画面が戻らないことを確認する。ラベル一覧は反映される。

### 前提条件

- `getAutoCaptureSettings` が未決着の Promise（`OFF` を後で resolve する）
- `getModelLabels` は即座に成功

### 入力

- マウント → `setEnabled(true)`（保存は成功）→ 保存完了 → 読み込みの Promise を `OFF` で resolve

### 期待結果

- 最終的な `value` が保存した値（`enabled: true`）のまま（`OFF` に戻らない）
- `modelLabels` は設定される
- 以降に保存が失敗した場合に戻る先（直前の保存値）も、読み込んだ古い値ではなく保存した値

## UT-UAC-007 読み込みの前に行った保存は、読み込みを妨げない

- **ID**: UT-UAC-007
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

保存が済んでから始まった読み込み（フォーカスの再実行）の結果は、通常どおり反映されることを確認する（読み込み開始時の保存番号と比べるだけで、保存したことがあるだけでは無視しない）。

### 前提条件

- `setEnabled(true)` で 1 回保存した後

### 入力

- `blur()` → `focus()`（`getAutoCaptureSettings` は `{ enabled: true, labels: ['cat'] }`）

### 期待結果

- `value` が `{ enabled: true, labels: ['cat'] }`

## UT-UAC-008 フォーカスを外した後に届いた読み込みの結果は反映しない

- **ID**: UT-UAC-008
- **観点**: 非同期処理
- **実行手段**: jest
- **理由**: -

### 概要

アンマウント（フォーカス外れ）後に読み込みが決着しても、状態を更新せず警告も出ないことを確認する。

### 前提条件

- 読み込みが未決着

### 入力

- マウント → `unmount()` → 読み込みを resolve（別ケース: reject）

### 期待結果

- 例外・`act` の警告・`console.error` がない

### 3-2. 保存

## UT-UAC-009 setEnabled は表示をすぐ切り替え、現在のラベルのまま保存する

- **ID**: UT-UAC-009
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

スイッチ操作で、ネイティブの応答を待たずに `value` が変わり、`saveAutoCaptureSettings({ enabled, labels })` が呼ばれることを確認する。

### 前提条件

- 読み込み済みの値 `{ enabled: false, labels: ['dog','cat'] }`
- `saveAutoCaptureSettings` は未決着の Promise

### 入力

- `setEnabled(true)`

### 期待結果

- 呼び出し直後（保存の決着前）に `value` が `{ enabled: true, labels: ['dog','cat'] }`
- `saveAutoCaptureSettings` が `{ enabled: true, labels: ['dog','cat'] }` で 1 回
- 決着後、戻り値の Promise が `true`、`value` はネイティブが返した値

## UT-UAC-010 setEnabled(false) も同様に保存する

- **ID**: UT-UAC-010
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

オフにする経路を確認する。ラベルは保持する（オフにしても対象は消えない）。

### 前提条件

- 読み込み済みの値 `ON`

### 入力

- `setEnabled(false)`

### 期待結果

- `saveAutoCaptureSettings({ enabled: false, labels: ['dog'] })`
- `value` が `{ enabled: false, labels: ['dog'] }`

## UT-UAC-011 setLabels は有効・無効を保ったままラベルだけを保存する

- **ID**: UT-UAC-011
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

ラベルを選んだだけでは、オン・オフを変えないことを確認する（オフのときに選んでも勝手にオンにならない）。

### 前提条件

- A: 読み込み済みの値 `{ enabled: true, labels: ['dog'] }`
- B: 読み込み済みの値 `{ enabled: false, labels: [] }`

### 入力

- A: `setLabels(['dog','cat'])`
- B: `setLabels(['cat'])`

### 期待結果

- A: 保存の引数 `{ enabled: true, labels: ['dog','cat'] }`
- B: 保存の引数 `{ enabled: false, labels: ['cat'] }`

## UT-UAC-012 setLabels([]) は自動撮影もオフにする

- **ID**: UT-UAC-012
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

対象が 0 件になったら、監視する対象がないため同時にオフにすることを確認する。すでにオフの場合もオフのまま。

### 前提条件

- A: `{ enabled: true, labels: ['dog'] }`。B: `{ enabled: false, labels: ['dog'] }`

### 入力

- `setLabels([])`

### 期待結果

- A・B とも保存の引数が `{ enabled: false, labels: [] }`
- `value` が同じ値

## UT-UAC-013 ネイティブが返した値を反映する（一覧にないラベルは除かれる）

- **ID**: UT-UAC-013
- **観点**: 出力の正確性
- **実行手段**: jest
- **理由**: -

### 概要

保存後の `value` は送った値ではなく、ネイティブが保存して返した値になる（モデルにないラベルを捨てる、モデルの順に並べる）ことを確認する。

### 前提条件

- `saveAutoCaptureSettings` が `{ enabled: true, labels: ['dog'] }` を resolve する

### 入力

- `setLabels(['unknown-thing','dog'])`

### 期待結果

- 保存の引数は `['unknown-thing','dog']`
- 決着後の `value.labels` が `['dog']`

## UT-UAC-014 保存に失敗したら false を返し、直前の保存値に戻す

- **ID**: UT-UAC-014
- **観点**: 例外ハンドリング
- **実行手段**: jest
- **理由**: -

### 概要

保存の reject で、表示を直前に保存できた値に戻し、画面が MSG-028 を出せるよう false を返すことを確認する。例外は外へ出ない。

### 前提条件

- 読み込み済みの値 `OFF`。`saveAutoCaptureSettings` が reject する

### 入力

- `setEnabled(true)`

### 期待結果

- 決着前: `value.enabled === true`（すぐ切り替える）
- 決着後: `value` が `OFF` に戻る。戻り値が `false`
- `loadError` は変わらない（保存の失敗は loadError にしない）

## UT-UAC-015 戻る先は「表示していた値」ではなく「最後に保存できた値」

- **ID**: UT-UAC-015
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

保存 A が成功、保存 B が失敗したとき、B の失敗で A の値に戻る（B の直前の表示や初期値ではない）ことを確認する。

### 前提条件

- 初期 `OFF`

### 入力

- `setLabels(['dog'])`（成功。結果 `{ enabled: false, labels: ['dog'] }`）→ `setEnabled(true)`（reject）

### 期待結果

- 最終 `value` が `{ enabled: false, labels: ['dog'] }`

### 3-3. 保存の順序（コードレビュー [中]）

## UT-UAC-016 保存は呼んだ順に 1 件ずつネイティブへ送る

- **ID**: UT-UAC-016
- **観点**: 非同期処理
- **実行手段**: jest
- **理由**: -

### 概要

ネイティブ側はスレッドプールで動き、結果の順序が入れ替わりうる。1 件目の保存が終わるまで 2 件目をネイティブへ送らず、最後に保存された値が最後の呼び出しの値になることを確認する。

### 前提条件

- `saveAutoCaptureSettings` は呼び出しごとに未決着の Promise（`p1`、`p2`）を返す

### 入力

- `setEnabled(true)`（呼び出し 1）と `setLabels(['cat'])`（呼び出し 2）を続けて呼ぶ（再描画は挟まない前提でなく、2 つ目は 1 つ目の `value` 更新後に呼ぶ）

### 期待結果

- `p1` が決着するまで、`saveAutoCaptureSettings` は 1 回しか呼ばれていない
- `p1` を resolve した後で 2 回目が呼ばれる。呼び出し順が 1 → 2
- `p2` を resolve すると最終 `value` が 2 の結果

## UT-UAC-017 最新の呼び出しの結果だけを画面に反映する

- **ID**: UT-UAC-017
- **観点**: 非同期処理
- **実行手段**: jest
- **理由**: -

### 概要

素早いスイッチ操作（オン → オフ）で、先の保存の応答が画面を上書きして戻さないことを確認する。両方の戻り値は true になる。

### 前提条件

- 初期 `OFF`。保存は呼び出しごとに未決着の Promise

### 入力

- `setEnabled(true)` → `setEnabled(false)` → 1 つ目を `{ enabled: true, labels: [] }` で resolve → 2 つ目を `{ enabled: false, labels: [] }` で resolve

### 期待結果

- 1 つ目の resolve の後の `value.enabled` は false のまま（呼び出し 2 の表示）
- 2 つ目の resolve の後の `value` が `{ enabled: false, labels: [] }`
- 2 つの Promise とも `true` で決着

## UT-UAC-018 先の保存が失敗しても、後の保存は実行される

- **ID**: UT-UAC-018
- **観点**: 例外ハンドリング
- **実行手段**: jest
- **理由**: -

### 概要

キューが 1 件の失敗で詰まらないこと（`queue` に `catch` が付く）を確認する。先の保存が失敗しても後の保存は送られ、後の結果が反映される。先の失敗では、最新でないので値を戻さない。

### 前提条件

- 1 回目の保存が reject、2 回目が成功

### 入力

- `setEnabled(true)`（1）→ `setLabels(['dog'])`（2）→ 1 を reject → 2 を resolve

### 期待結果

- 2 回目の `saveAutoCaptureSettings` が呼ばれる
- 1 の戻り値が `false`、2 の戻り値が `true`
- 1 の失敗で `value` が戻らず、最終 `value` が 2 の結果

## UT-UAC-019 最新の保存が失敗したら、最後に成功した保存の値に戻す

- **ID**: UT-UAC-019
- **観点**: 例外ハンドリング
- **実行手段**: jest
- **理由**: -

### 概要

先の保存（成功）と後の保存（失敗）が重なっても、失敗の戻り先が先の保存の結果になることを確認する。

### 前提条件

- 初期 `OFF`

### 入力

- `setLabels(['dog'])`（1）→ `setLabels(['dog','cat'])`（2）→ 1 を `{ enabled: false, labels: ['dog'] }` で resolve → 2 を reject

### 期待結果

- 最終 `value` が `{ enabled: false, labels: ['dog'] }`
- 2 の戻り値が `false`

## UT-UAC-020 読み込み前でも保存できる

- **ID**: UT-UAC-020
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

読み込みが未完了（`modelLabels === null`）の間に `setEnabled` が呼ばれても、初期値をもとに保存し、例外にならないことを確認する（画面側はスイッチを無効にするが、フックとしては安全であること）。

### 前提条件

- 読み込みは未決着

### 入力

- `setEnabled(true)`

### 期待結果

- 保存の引数 `{ enabled: true, labels: [] }`
- 例外なし

## UT-UAC-021 アンマウント後に保存が決着しても警告が出ない

- **ID**: UT-UAC-021
- **観点**: 非同期処理
- **実行手段**: jest
- **理由**: -

### 概要

保存中に画面を離れて、後から保存が成功・失敗しても、例外・警告がなく、戻り値が返ることを確認する。

### 前提条件

- 保存が未決着

### 入力

- `setEnabled(true)` → `unmount()` → 保存を resolve（別ケース: reject）

### 期待結果

- `console.error`・`act` の警告がない
- Promise が決着する（resolve → `true`、reject → `false`）

## UT-UAC-022 再描画を挟まずに続けて呼んでも、前の変更を消さない

- **ID**: UT-UAC-022
- **観点**: 状態の整合（2026-12-20 修正の確認）
- **実行手段**: jest
- **理由**: -

### 概要

`setEnabled` と `setLabels` は、最後の描画の値ではなく、直前の変更を含む最新の値をもとに保存する。同じ `act` の中で続けて呼んでも、2 つ目の保存が 1 つ目の変更を打ち消さないことを確認する。

### 前提条件

- 読み込み済みで、保存値は `{ enabled: false, labels: ['cat'] }`
- `saveAutoCaptureSettings` は渡された値をそのまま resolve する

### 入力

- 1 つの `act` の中で、同じ描画の `result.current` から `setLabels(['cat', 'dog'])` と `setEnabled(true)` を続けて呼ぶ（別ケース: `setEnabled(true)` → `setLabels([])`）

### 期待結果

- `saveAutoCaptureSettings` の 2 回目の引数が `{ enabled: true, labels: ['cat', 'dog'] }`（別ケース: `{ enabled: false, labels: [] }`）
- 保存の決着後の `value` も同じ値
