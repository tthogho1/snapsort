# 単体テスト仕様書: useToast

- 作成日: 2026-12-06
- 対象機能: 設定と一括処理・送信（changes/20261206-settings-batch-upload）
- 対象: `src/hooks/useToast.ts`（`useToast`: `toast` / `notify` / `showError` / `hide`）
- インプット: 詳細設計書 7-3（useToast: トーストの ID は連番で、同じ文言でも表示し直す。`showError` は reject の `code` を 5-3 の文言にする）、7-2（Toast は 3 秒で消える。表示は `Toast` コンポーネントの責務）、5-3（メッセージ一覧）

## 1. テスト方針

- React Native Testing Library（`renderHook`）+ Jest（preset `react-native`）で JS のみで実行する（実行手段: jest）。ネイティブ・タイマーは使わない（自動で消える処理は `Toast` コンポーネント側の責務で、このフックは持たない）。
- 文言の期待値は設計 5-3 のリテラルで書く（`messages.ts` の定数を参照しない）。
- トーストの `id` は、モジュール内の連番カウンタ（テスト間で共有される）から付く。絶対値ではなく「呼び出しごとに増える」ことで検証する。
- 対象外: 表示と 3 秒で消えること（`Toast.tsx`。画面経由で確認）、メッセージ変換そのもの（messages.md）。

## 2. テストデータ方針

- 代表的なエラー: `{ code: 'E_BATCH_RUNNING' }`、`{ code: 'E_PICK_FAILED' }`、`{ code: 'CREDENTIALS_ERROR' }`、`{ code: 'UNKNOWN_CODE' }`、`new Error('x')`。
- 通知文言: `'設定を保存しました'`、`'接続できました'`。

## 3. テストケース

## UT-UT-001 初期状態ではトーストは null

- **ID**: UT-UT-001
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

何も通知していない状態を確認する。

### 前提条件

- なし

### 入力

- `renderHook(() => useToast())`

### 期待結果

- `toast === null`

## UT-UT-002 notify は文言と種類と ID を持つトーストを設定する

- **ID**: UT-UT-002
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

既定の種類が `info` であることを含めて確認する。

### 前提条件

- なし

### 入力

- `notify('設定を保存しました')` / `notify('接続できませんでした', 'error')`

### 期待結果

- `toast` が `{ text: '設定を保存しました', kind: 'info', id: <数値> }` / `{ text: '接続できませんでした', kind: 'error', id: <数値> }`

## UT-UT-003 同じ文言でも通知のたびに ID が増える

- **ID**: UT-UT-003
- **観点**: 繰り返し処理
- **実行手段**: jest
- **理由**: -

### 概要

同じ文言の連続通知でも、表示し直せる（`id` が変わる）ことを確認する。

### 前提条件

- なし

### 入力

- `notify('A')` を 3 回続ける

### 期待結果

- 3 回の `toast.id` が互いに異なり、単調に増える
- `toast.text` はすべて `'A'`

## UT-UT-004 新しい通知は前のトーストを置き換える

- **ID**: UT-UT-004
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

トーストが常に 1 件だけであることを確認する。

### 前提条件

- `notify('A')` 済み

### 入力

- `notify('B', 'error')`

### 期待結果

- `toast` が `B`（`error`）のみ。`A` は残らない

## UT-UT-005 hide でトーストを消す

- **ID**: UT-UT-005
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

表示中・非表示中のどちらでも `hide` が安全であることを確認する。

### 前提条件

- A: `notify` 済み。B: 何も通知していない

### 入力

- `hide()`、続けてもう一度 `hide()`

### 期待結果

- A・B とも `toast === null`、例外なし

## UT-UT-006 showError は reject の code を文言にして error 種別で表示する

- **ID**: UT-UT-006
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

代表的なコードから設計 5-3 の文言への変換を確認する。

### 前提条件

- なし

### 入力

- `E_BATCH_RUNNING` / `E_PICK_FAILED` / `E_NO_ACTIVITY` / `CREDENTIALS_ERROR` / `MODEL_INVALID`（`it.each`）

### 期待結果

- すべて `kind === 'error'`
- `text` が順に次のとおり
  - `処理中は設定を変更できません`
  - `フォルダを選択できませんでした`
  - `フォルダを選択できませんでした`
  - `接続できませんでした。リージョンと ID プール ID を確認してください`
  - `分類モデルを読み込めませんでした。アプリを再インストールしてください`

## UT-UT-007 showError は code がない・未知のときは予期しないエラー

- **ID**: UT-UT-007
- **観点**: NULL/None処理
- **実行手段**: jest
- **理由**: -

### 概要

どのような値が渡されても例外にならず、MSG-099 を表示することを確認する。

### 前提条件

- なし

### 入力

- `{ code: 'UNKNOWN_CODE' }` / `{ code: '' }` / `{}` / `new Error('x')` / `null` / `undefined` / `'文字列'` / `42`（`it.each`）

### 期待結果

- すべて `{ text: '予期しないエラーが発生しました', kind: 'error' }`

## UT-UT-008 showError もトーストの ID を進める

- **ID**: UT-UT-008
- **観点**: 繰り返し処理
- **実行手段**: jest
- **理由**: -

### 概要

同じエラーを 2 回続けて表示しても、表示し直せることを確認する。

### 前提条件

- なし

### 入力

- `showError({ code: 'E_BATCH_RUNNING' })` を 2 回

### 期待結果

- 2 回の `toast.id` が異なる

## UT-UT-009 関数は状態が変わっても同じ参照

- **ID**: UT-UT-009
- **観点**: 冪等性
- **実行手段**: jest
- **理由**: -

### 概要

`notify` / `showError` / `hide` が `useCallback` で安定していることを確認する（画面の効果の依存配列に入れても再実行されない）。

### 前提条件

- なし

### 入力

- `notify` を呼んで再描画させる前後で、3 つの関数を比較

### 期待結果

- 3 つとも同一の関数オブジェクト（`toBe`）

## UT-UT-010 複数のフックは状態を共有せず、ID は共通の連番

- **ID**: UT-UT-010
- **観点**: 組み合わせ
- **実行手段**: jest
- **理由**: -

### 概要

画面ごとのトースト（HomeScreen と SettingsScreen）が独立していることを確認する。

### 前提条件

- 2 つの `renderHook(() => useToast())`（a・b）

### 入力

- `a.notify('A')`、続けて `b.notify('B')`

### 期待結果

- a の `toast.text === 'A'`、b の `toast.text === 'B'`（互いに影響しない）
- b の `id` が a の `id` より大きい（連番はモジュール共通）

## UT-UT-011 日本語・長い文言・特殊文字をそのまま保持する

- **ID**: UT-UT-011
- **観点**: 文字コード・特殊文字
- **実行手段**: jest
- **理由**: -

### 概要

`notify` が文言を加工しないことを確認する。

### 前提条件

- なし

### 入力

- `'保存しました（次回の処理で分類・送信します）: 旅行 📷<b>.jpg'` / 500 文字の文字列 / `''`（空文字）

### 期待結果

- `toast.text` が入力と完全に一致する（空文字でも `toast` は `null` にならない）


## 2026-12-21 additions (O-06)

- Feature: UI language (changes/20261221-ui-language)
- Target: `src/hooks/useToast.ts` (`showError` now builds its text from the table of the language shown, read with `useI18n()`)
- Input: detailed design 7-3 (useToast, useI18n), 5-3 (message list in both languages)
- Language of this section: English (user decision 2026-12-21).

### Policy of the added cases

- Same as above: `renderHook` + Jest, execution method jest. The language is given with a wrapper `I18nContext.Provider` whose value is `{ lang, t: en | ja, setting, deviceLanguage, setLanguage }` (no native module).
- Existing cases UT-UT-001 to 011 run without a provider, which means Japanese (see language-provider.md UT-LPV-016), so their Japanese expectations do not change.

## UT-UT-012 showError uses the English table in an English context

- **ID**: UT-UT-012
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### Summary

The same codes as UT-UT-006, shown in English.

### Preconditions

- Wrapper with the `en` table

### Input

- `showError` with `E_BATCH_RUNNING` / `E_PICK_FAILED` / `E_NO_ACTIVITY` / `CREDENTIALS_ERROR` / `MODEL_INVALID` (`it.each`)

### Expected result

- All `kind === 'error'`; `text` in order: `Settings cannot be changed while photos are being processed` / `Could not select the folder` / `Could not select the folder` / `Could not connect. Check the region and the identity pool ID` / `Could not load the classification model. Please reinstall the app`

## UT-UT-013 showError falls back to the English MSG-099 for unknown input

- **ID**: UT-UT-013
- **観点**: NULL/None処理
- **実行手段**: jest
- **理由**: -

### Summary

The fallback follows the language as well.

### Preconditions

- Wrapper with the `en` table

### Input

- `{ code: 'UNKNOWN_CODE' }` / `{}` / `new Error('x')` / `null` / `undefined` / `42`

### Expected result

- All `{ text: 'An unexpected error occurred', kind: 'error' }`

## UT-UT-014 showError follows a language change of the context

- **ID**: UT-UT-014
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### Summary

When the language changes while the screen is shown, the next error is in the new language, and `notify` and `hide` are not recreated.

### Preconditions

- `renderHook` with a wrapper whose context value is taken from a variable, starting with `ja`

### Input

- `showError({ code: 'E_BATCH_RUNNING' })`; change the context to `en` and re-render; `showError({ code: 'E_BATCH_RUNNING' })` again

### Expected result

- First text `処理中は設定を変更できません`; second text `Settings cannot be changed while photos are being processed`
- `notify` and `hide` are the same function objects before and after the change (`toBe`); `showError` is a new function after the change (it depends on the table)
- With no language change, `showError` stays the same reference across renders

## UT-UT-015 notify shows text as given, whatever the language

- **ID**: UT-UT-015
- **観点**: 出力の正確性
- **実行手段**: jest
- **理由**: -

### Summary

`notify` does not translate: the caller passes text that is already in the right language.

### Preconditions

- Wrapper with the `en` table, then with `ja`

### Input

- `notify('設定を保存しました')` in the English context; `notify('Settings saved')` in the Japanese context

### Expected result

- `toast.text` equals the input in both cases
