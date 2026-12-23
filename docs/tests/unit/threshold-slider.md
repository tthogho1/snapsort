# 単体テスト仕様書: ThresholdSlider

- 作成日: 2026-12-06
- 対象機能: 設定と一括処理・送信（changes/20261206-settings-batch-upload）
- 対象: `src/components/ThresholdSlider.tsx`（`ThresholdSlider`、`snapThreshold`）、定数 `THRESHOLD_MIN` / `THRESHOLD_MAX` / `THRESHOLD_STEP`（`src/constants.ts`）
- インプット: 詳細設計書 5-1-2（しきい値 0.10〜0.95）、7-2（SettingsScreen の `ThresholdSlider`）、basic-design の F-09 / SCR-03

## 1. テスト方針

- React Native Testing Library + Jest（preset `react-native`）で JS のみで実行する（実行手段: jest）。`@react-native-community/slider` はネイティブビューなので、`jest.mock` で `testID` / `value` / `min`・`max`・`step` / `disabled` / `onValueChange` をそのまま受け取る単純なホストコンポーネント（`View`）に差し替える。スライダーの操作は `fireEvent(slider, 'valueChange', v)` で `onValueChange` を呼んで再現する。
- 丸め: `snapThreshold(v) = Math.round(v / 0.05) * 0.05`（浮動小数の誤差が残りうる）。コンポーネントはそれを `Number(…toFixed(2))` で 2 桁にして `onChange` へ渡す。確認は、`snapThreshold` は `toBeCloseTo`、`onChange` は `toBe`（厳密な等価）で行う。
- スライダーの範囲外の値のクランプはスライダー（ネイティブ）の責務で、`snapThreshold` は行わない。
- 対象外: 実際のドラッグ操作・見た目（総合テスト・実機）、保存時の検証（SettingsValidator）。

## 2. テストデータ方針

- 刻み: 0.05。範囲: 0.10〜0.95 の 18 段階（0.10, 0.15, …, 0.95）。
- `onChange` は `jest.fn()`。`render` のたびに新しく作る。

## 3. テストケース

## UT-SLD-001 snapThreshold は 0.05 刻みの最寄りの値に丸める

- **ID**: UT-SLD-001
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

途中の値が最寄りの刻みに丸められることを確認する。

### 前提条件

- なし

### 入力

- `0.10` / `0.12` / `0.13` / `0.5` / `0.52` / `0.53` / `0.94` / `0.95`（`it.each`）

### 期待結果

- `toBeCloseTo` で `0.10` / `0.10` / `0.15` / `0.50` / `0.50` / `0.55` / `0.95` / `0.95`

## UT-SLD-002 snapThreshold は範囲外をクランプしない

- **ID**: UT-SLD-002
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

範囲の制限はスライダーの責務で、関数は丸めだけを行うことを確認する。

### 前提条件

- なし

### 入力

- `0` / `0.02` / `0.98` / `1.0` / `-0.2`

### 期待結果

- `0` / `0` / `1.0`（`0.98 / 0.05 = 19.6` → 20 → 1.0）/ `1.0` / `-0.2`（`toBeCloseTo`）
- 例外にならない

## UT-SLD-003 全 18 段階で onChange には 2 桁の正確な値が渡る

- **ID**: UT-SLD-003
- **観点**: 繰り返し処理
- **実行手段**: jest
- **理由**: -

### 概要

`0.1 + 0.05 × n` の累積誤差（`0.15000000000000002` など）が `onChange` に漏れないことを確認する。

### 前提条件

- なし

### 入力

- `n = 0…17` について、`value = 0.1 + 0.05 * n`（誤差を含んだままの浮動小数）で `valueChange` を発火する

### 期待結果

- `onChange` が 1 回ずつ呼ばれ、引数が `0.10, 0.15, 0.20, …, 0.95`（`Number((0.1 + 0.05 * n).toFixed(2)` ではなく、期待値は 2 桁のリテラル）と `toBe` で一致する
- 引数の小数部が 2 桁以内（`String(arg)` に 3 桁以上の小数がない）

## UT-SLD-004 ドラッグ途中の中間値は最寄りの刻みにして渡す

- **ID**: UT-SLD-004
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

刻みの中間（切り上げ・切り捨ての境界）の扱いを確認する。

### 前提条件

- なし

### 入力

- `valueChange` に `0.524` / `0.526` / `0.499` / `0.501` / `0.374` / `0.376`

### 期待結果

- `onChange` の引数が `0.5` / `0.55` / `0.5` / `0.5` / `0.35` / `0.4`

## UT-SLD-005 現在値を 2 桁の小数で表示する

- **ID**: UT-SLD-005
- **観点**: 出力の正確性
- **実行手段**: jest
- **理由**: -

### 概要

`testID=threshold-value` の表示を確認する。

### 前提条件

- なし

### 入力

- `value` = `0.5` / `0.1` / `0.95` / `0.55` / `0.1 + 0.05 * 3`

### 期待結果

- `0.50` / `0.10` / `0.95` / `0.55` / `0.25`

## UT-SLD-006 スライダーに範囲・刻み・現在値・ラベルを渡す

- **ID**: UT-SLD-006
- **観点**: 出力の正確性
- **実行手段**: jest
- **理由**: -

### 概要

`testID=threshold-slider` のプロパティを確認する。

### 前提条件

- なし

### 入力

- `render(<ThresholdSlider value={0.5} onChange={fn} />)`

### 期待結果

- `minimumValue=0.1`、`maximumValue=0.95`、`step=0.05`、`value=0.5`
- `accessibilityLabel` が `信頼度しきい値`、`disabled` が `false`（既定）

## UT-SLD-007 disabled を渡すとスライダーが無効になる

- **ID**: UT-SLD-007
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

`disabled` の伝播を確認する（保存中・実行中に操作させないための土台）。

### 前提条件

- なし

### 入力

- `disabled={true}` / `disabled={false}` / 指定なし

### 期待結果

- スライダーの `disabled` が `true` / `false` / `false`

## UT-SLD-008 error があれば表示し、なければ表示しない

- **ID**: UT-SLD-008
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

`testID=threshold-error` の出し分けを確認する。

### 前提条件

- なし

### 入力

- `error='0.10〜0.95 の範囲で指定してください'` / `error=''` / `error={null}` / `error` なし

### 期待結果

- 1 つ目だけ `threshold-error` があり、その文言が入力と同じ
- 残りの 3 つは存在しない

## UT-SLD-009 ラベルと説明文を表示する

- **ID**: UT-SLD-009
- **観点**: 出力の正確性
- **実行手段**: jest
- **理由**: -

### 概要

固定の文言を確認する。

### 前提条件

- なし

### 入力

- `render`

### 期待結果

- `信頼度しきい値` と `この値より信頼度が低い検出だけのときは unknown に分類します` が表示される

## UT-SLD-010 描画しただけでは onChange を呼ばない

- **ID**: UT-SLD-010
- **観点**: 冪等性
- **実行手段**: jest
- **理由**: -

### 概要

初期表示・再描画・`value` の変更で `onChange` が呼ばれず、保存済みの値を勝手に書き換えないことを確認する。

### 前提条件

- なし

### 入力

- `render` → `rerender`（`value` を 0.5 → 0.7 に変更）

### 期待結果

- `onChange` の呼び出し回数が 0
- 表示が `0.70` に変わる


## 2026-12-21 additions (O-06)

- Feature: UI language (changes/20261221-ui-language)
- Target: `ThresholdSlider` text from `useI18n()` (`t.settings.threshold`, `t.settings.thresholdHint`)
- Input: detailed design 7-2 (ThresholdSlider, SettingsScreen), 5-3
- Language of this section: English (user decision 2026-12-21).
- Policy: same as above (Jest + RNTL, execution method jest). Existing cases run without a provider (Japanese) and do not change. The English case wraps the component in `I18nContext.Provider` with the `en` table.

## UT-SLD-011 English label, hint and accessibility label in an English context

- **ID**: UT-SLD-011
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### Summary

The label, the explanation and the slider's accessibility label are English, and the numbers and behaviour do not change with the language.

### Preconditions

- Wrapper with the `en` table; the same props as UT-SLD-009 (value `0.55`, no error)

### Input

- `render(<ThresholdSlider ... />)`; move the slider to `0.60`

### Expected result

- The text `Confidence threshold` is shown, and the slider's `accessibilityLabel` is `Confidence threshold`
- The hint `Photos whose detections are all below this confidence are classified as unknown` is shown
- The value is shown as `0.55` (two decimals, as in UT-SLD-005); `onChange` is called with `0.6` (UT-SLD-004 is unchanged)
- No Japanese characters appear in the rendered text
