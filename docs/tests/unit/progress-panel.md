# 単体テスト仕様書: ProgressPanel

- 作成日: 2026-12-06
- 対象機能: 設定と一括処理・送信（changes/20261206-settings-batch-upload）
- 対象: `src/components/ProgressPanel.tsx`（`ProgressPanel`）
- インプット: 詳細設計書 7-2（ProgressPanel: ProgressBar、件数、中断ボタン。中断ボタンは押したらその実行の間は押せなくする）、5-3（MSG-003）、6-1（`processed = uploaded + failed`、`unknown` は `uploaded` の内数）

## 1. テスト方針

- React Native Testing Library + Jest（preset `react-native`）で JS のみで実行する（実行手段: jest）。端末は使わない。
- 表示は `testID`（`progress-panel` / `progress-text` / `count-uploaded` / `count-unknown` / `count-failed` / `cancel-button`）と文言で確認する。進捗バーは `accessibilityRole="progressbar"` の要素の `accessibilityValue`（`min` / `max` / `now`）と、塗りの `width` スタイル（`%`）で確認する。
- 割合は `total > 0` のときだけ `min(1, processed / total)`（`total = 0` は 0）。`QUEUED` のときは件数の文言ではなく「開始しています…」。
- 「中断」押下後の無効化は、親（HomeScreen）が `cancelling` を渡して制御する。ここでは `cancelling` の見た目と、押したときのコールバックだけを確認する。
- 対象外: 親での `cancelRequested` の管理（App 経由の確認）、色・余白。

## 2. テストデータ方針

- `status(partial)`（`src/test/mockSnapSort.ts`）: `state='RUNNING'`、`total=10`、`processed`・`uploaded`・`failed`・`unknown` を上書きする。
- `onCancel` は `jest.fn()`。

## 3. テストケース

## UT-PRG-001 実行中は件数付きの進捗文言と 3 つの件数を表示する

- **ID**: UT-PRG-001
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

標準の実行中の表示を確認する。

### 前提条件

- `status({ state: 'RUNNING', total: 10, processed: 3, uploaded: 2, failed: 1, unknown: 1 })`、`cancelling=false`

### 入力

- `render(<ProgressPanel status onCancel cancelling />)`

### 期待結果

- `progress-panel` が存在する
- `progress-text` が `写真を分類しています（3 / 10）`
- `count-uploaded` が `2`、`count-unknown` が `1`、`count-failed` が `1`
- ラベル `送信`・`うち unknown`・`失敗` が表示される

## UT-PRG-002 待機中（QUEUED）は件数に関係なく「開始しています…」

- **ID**: UT-PRG-002
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

`QUEUED` の文言が MSG-003 にならないことを確認する。

### 前提条件

- A: `status({ state: 'QUEUED', total: 0 })`。B: `status({ state: 'QUEUED', total: 10, processed: 3 })`

### 入力

- `render`

### 期待結果

- どちらも `progress-text` が `開始しています…`

## UT-PRG-003 進捗バーの割合

- **ID**: UT-PRG-003
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

`processed / total` の割合、0 除算の回避、上限 100% を確認する。

### 前提条件

- なし

### 入力

- `(processed, total)` = `(0, 10)` / `(3, 10)` / `(10, 10)` / `(11, 10)`（想定外の超過）/ `(0, 0)` / `(5, 0)`（`it.each`）

### 期待結果

- 塗りの幅が `0%` / `30%` / `100%` / `100%` / `0%` / `0%`
- `accessibilityValue` が `{ min: 0, max: total, now: processed }`（超過の `(11, 10)` でも `now: 11`）
- 例外・`NaN%` にならない

## UT-PRG-004 件数が 0 でも表示される

- **ID**: UT-PRG-004
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

数値 0 が falsy として表示から落ちない（`&&` による描画抜け）ことを確認する。

### 前提条件

- `status({ total: 10, uploaded: 0, unknown: 0, failed: 0, processed: 0 })`

### 入力

- `render`

### 期待結果

- 3 つの件数が `0` と表示される。`写真を分類しています（0 / 10）`

## UT-PRG-005 大きな件数をそのまま表示する

- **ID**: UT-PRG-005
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

桁区切りや省略をしないことを確認する。

### 前提条件

- `status({ total: 12000, processed: 1234, uploaded: 1200, unknown: 30, failed: 34 })`

### 入力

- `render`

### 期待結果

- `写真を分類しています（1234 / 12000）`、`1200` / `30` / `34`

## UT-PRG-006 中断ボタンを押すと onCancel が 1 回呼ばれる

- **ID**: UT-PRG-006
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

通常の状態のボタンの表示と動作を確認する。

### 前提条件

- `cancelling=false`

### 入力

- `fireEvent.press(cancel-button)`

### 期待結果

- ボタンの表示が `中断`、無効ではない
- `onCancel` が 1 回

## UT-PRG-007 中断中はボタンが無効になり、押しても onCancel を呼ばない

- **ID**: UT-PRG-007
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

二重の中断要求を防ぐ見た目と動作を確認する。

### 前提条件

- `cancelling=true`

### 入力

- `fireEvent.press(cancel-button)`

### 期待結果

- ボタンの表示が `中断しています…`、`accessibilityState.disabled === true`
- `onCancel` が呼ばれない

## UT-PRG-008 status が更新されたら表示も更新される

- **ID**: UT-PRG-008
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

`QUEUED` → `RUNNING` の進行と、`cancelling` の切り替えが再描画に反映されることを確認する。

### 前提条件

- `status({ state: 'QUEUED', total: 0 })` で描画済み

### 入力

- `rerender` を `status({ state: 'RUNNING', total: 5, processed: 2, uploaded: 2 })`（`cancelling=false`）→ 同じ status で `cancelling=true`

### 期待結果

- 文言が `開始しています…` → `写真を分類しています（2 / 5）`、塗りの幅が `0%` → `40%`
- ボタンが `中断` → `中断しています…`


## 2026-12-21 additions (O-06)

- Feature: UI language (changes/20261221-ui-language)
- Target: `ProgressPanel` text from `useI18n()` (`t.progress`, `t.common.starting`, `t.progressPanel.*`)
- Input: detailed design 7-2 (ProgressPanel), 5-3 (MSG-003 in both languages)
- Language of this section: English (user decision 2026-12-21).
- Policy: same as above (Jest + RNTL, execution method jest). Existing cases render without a provider, which means Japanese, so they do not change. The English case wraps the component in `I18nContext.Provider` with the `en` table.

## UT-PRG-009 English text in an English context

- **ID**: UT-PRG-009
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### Summary

Progress text, the three labels and the cancel button in English, in each state; and the text switches when the language changes.

### Preconditions

- Wrapper with the `en` table

### Input

- A: `status({ state: 'RUNNING', total: 10, processed: 3, uploaded: 2, failed: 1, unknown: 1 })`, `cancelling=false`
- B: the same with `cancelling=true`
- C: `status({ state: 'QUEUED' })`
- D: render A with the `ja` context, then re-render with the `en` context

### Expected result

- A: `progress-text` is `Classifying photos (3 / 10)`; the labels `Sent`, `Unknown`, `Failed` are shown; the button `cancel-button` shows `Stop`; counts `2`, `1`, `1`
- B: the button shows `Stopping…` and is disabled
- C: `progress-text` is `Starting…`
- D: before: `写真を分類しています（3 / 10）`; after: `Classifying photos (3 / 10)` (no remount)
- No Japanese characters appear anywhere in the output of A to C
