# 単体テスト仕様書: LabelPicker

- 作成日: 2026-12-20
- 対象機能: 自動撮影 O-05（changes/20261220-auto-capture）
- 対象: `src/components/LabelPicker.tsx`（`LabelPicker`）
- インプット: 詳細設計書 7-2（LabelPicker: 全画面 `Modal`、上下はシステムバーの領域を空ける、絞り込みの `TextInput`、ラベルのチェックボックスの一覧、選んだ件数、「キャンセル」「決定」。開いたときだけ保存済みの選択から始め、開いている間に保存値が変わっても選択を消さない。絞り込みは大文字小文字を区別しない部分一致。「決定」はモデルの順で返す）。基本設計書 SCR-02。コードレビュー（tasklist）: ラベル選択画面は開いたときだけ選択を初期化する

## 1. テスト方針

- React Native Testing Library + Jest（preset `react-native`）で JS のみで実行する（実行手段: jest）。端末・エミュレータは使わない。
- `react-native-safe-area-context` は `jest.setup.js` の共通モック（インセットは 0）を使う。余白の確認（UT-LP-016）だけ、`useSafeAreaInsets` を `jest.spyOn` で `{ top: 24, bottom: 16, left: 0, right: 0 }` に差し替える。
- 要素は `testID` で取る: `label-picker`（Modal）、`label-filter`、`label-option-<label>`、`label-count`、`label-cancel`、`label-done`。チェック状態は `accessibilityState.checked`、役割は `accessibilityRole = 'checkbox'` で確認する。
- 引数: `visible`、`labels`、`selected`、`onDone`（`jest.fn`）、`onCancel`（`jest.fn`）。再描画（`rerender`）で `visible` と `selected` を変える。
- `FlatList` は先頭付近の行だけを描画しうるため、確認する行はテストデータを小さくして（5〜6 件）すべて描画されるようにする。
- 対象外: 保存の失敗・MSG-028（camera-screen.md）、保存の順序（use-auto-capture.md）、実機のキーボード操作、システムバーの実際の高さ。

## 2. テストデータ方針

- ラベル一覧: `LABELS = ['person','bicycle','car','dog','cat']`（モデルの順。`mockSnapSort.ts` の `MODEL_LABELS` と同じ）。
- 日本語のラベル: `['猫','犬','Bird']`（独自モデルの想定）。
- 保存済みの選択: `['dog']`、`['dog','cat']`、`[]`。
- テストごとに `jest.clearAllMocks()` し、コールバックの呼び出し記録を空にする。

## 3. テストケース

## UT-LP-001 閉じているときは何も表示しない

- **ID**: UT-LP-001
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

`visible=false` のとき、一覧・ボタンが描画されないことを確認する。

### 前提条件

- `visible=false`

### 入力

- `render(<LabelPicker visible={false} labels={LABELS} selected={[]} … />)`

### 期待結果

- `label-filter`・`label-done`・`label-option-dog` が存在しない

## UT-LP-002 開くと、タイトル・絞り込み欄・全ラベル・件数・ボタンを表示する

- **ID**: UT-LP-002
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

初期表示を確認する。

### 前提条件

- `visible=true`、`labels=LABELS`、`selected=[]`

### 入力

- `render`

### 期待結果

- 「自動撮影する対象」のタイトルがある
- `label-filter` があり、プレースホルダーが「絞り込み（例: dog）」
- 5 件すべての `label-option-…` がモデルの順に表示される
- `label-count` が「0 件選択」
- 「キャンセル」「決定」のボタンがある

## UT-LP-003 保存済みの選択が最初からチェックされ、件数に反映される

- **ID**: UT-LP-003
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

`selected` のラベルのチェックがオンで始まることを確認する。

### 前提条件

- `selected=['dog','cat']`

### 入力

- `render`（`visible=true`）

### 期待結果

- `label-option-dog`・`label-option-cat` の `accessibilityState.checked === true`
- ほかは `false`
- `label-count` が「2 件選択」
- 各行の役割が `checkbox`

## UT-LP-004 行を押すとチェックのオン・オフが切り替わり、件数が変わる

- **ID**: UT-LP-004
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

トグルの動作を確認する。1 回の `act` の中で 2 回続けて押しても、2 回目に最新の状態から切り替わる（関数形の更新）。

### 前提条件

- `selected=[]`

### 入力

- `label-option-cat` を押す → 件数を確認 → もう一度押す
- 別ケース: `act` の中で `label-option-dog` を 2 回続けて押す

### 期待結果

- 1 回目: チェックがオン、件数「1 件選択」
- 2 回目: チェックがオフ、「0 件選択」
- 別ケース: オフのまま（オン → オフ）

## UT-LP-005 「決定」は選んだラベルをモデルの順で onDone に渡す

- **ID**: UT-LP-005
- **観点**: 出力の正確性
- **実行手段**: jest
- **理由**: -

### 概要

押した順ではなく、`labels` の順（クラス ID の順）で返す（チップの並びを安定させるため）。

### 前提条件

- `selected=[]`

### 入力

- `label-option-cat` → `label-option-person` → `label-option-dog` の順に押して `label-done` を押す

### 期待結果

- `onDone` が 1 回、引数 `['person','dog','cat']`
- `onCancel` は呼ばれない

## UT-LP-006 何も選ばずに「決定」すると空の配列を渡す

- **ID**: UT-LP-006
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

選択を全部外して決定できる（自動撮影の対象を空にする）ことを確認する。

### 前提条件

- `selected=['dog']`

### 入力

- `label-option-dog` を押して外す → `label-done`

### 期待結果

- `onDone` が `[]` で 1 回

## UT-LP-007 「キャンセル」は何も渡さず onCancel を呼ぶ

- **ID**: UT-LP-007
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

選択を変えてからキャンセルしても `onDone` が呼ばれないことを確認する。

### 前提条件

- `selected=['dog']`

### 入力

- `label-option-cat` を押す → `label-cancel`

### 期待結果

- `onCancel` が 1 回、`onDone` が 0 回

## UT-LP-008 Android の戻る操作（onRequestClose）は「キャンセル」と同じ

- **ID**: UT-LP-008
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

Modal の `onRequestClose` で `onCancel` が呼ばれ、`onDone` は呼ばれないことを確認する。

### 前提条件

- `visible=true`

### 入力

- `label-picker`（Modal）の `onRequestClose` を呼ぶ

### 期待結果

- `onCancel` が 1 回、`onDone` が 0 回

## UT-LP-009 絞り込みは大文字小文字を区別しない部分一致

- **ID**: UT-LP-009
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

絞り込み欄の入力で、一覧が部分一致のラベルだけになることを確認する。

### 前提条件

- `labels=['person','bicycle','car','dog','cat','Bird']`

### 入力

- `label-filter` に `"CA"`、`"ir"`、`"dog"` と順に入力する

### 期待結果

- `"CA"`: `car`・`cat`（`bicycle` は含まない。`ca` を含むもののみ）が表示され、ほかは非表示
- `"ir"`: `Bird` のみ
- `"dog"`: `dog` のみ
- ほかの行は存在しない

## UT-LP-010 絞り込みの前後の空白は無視し、空・空白だけなら全件を表示する

- **ID**: UT-LP-010
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

`trim` されることと、空の入力で全件に戻ることを確認する。

### 前提条件

- `labels=LABELS`

### 入力

- `"  dog "`、`"   "`、`""` を順に入力する

### 期待結果

- `"  dog "`: `dog` のみ
- `"   "` と `""`: 5 件すべて

## UT-LP-011 一致するラベルがなければ一覧は空になる

- **ID**: UT-LP-011
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

どれにも一致しない入力で、行が 0 件になり、クラッシュしないことを確認する。件数と「決定」は有効なまま。

### 前提条件

- `selected=['dog']`

### 入力

- `label-filter` に `"zzz"`

### 期待結果

- `label-option-…` が 1 件も存在しない
- `label-count` は「1 件選択」のまま
- 例外なし

## UT-LP-012 絞り込みで隠れたラベルの選択も、件数と「決定」に残る

- **ID**: UT-LP-012
- **観点**: 組み合わせ
- **実行手段**: jest
- **理由**: -

### 概要

選択を変えずに絞り込みで一覧から隠れても、選択が失われないことを確認する。絞り込んだ一覧の中での操作も、全体の選択に反映される。

### 前提条件

- `selected=['dog']`

### 入力

- `label-filter` に `"cat"` → `label-option-cat` を押す → `label-done`

### 期待結果

- `onDone` が `['dog','cat']`（絞り込みで隠れた `dog` も残る。モデルの順）
- 絞り込み中の `label-count` が「2 件選択」

## UT-LP-013 日本語など、マルチバイトのラベルを絞り込み・選択できる

- **ID**: UT-LP-013
- **観点**: 文字コード・特殊文字
- **実行手段**: jest
- **理由**: -

### 概要

独自モデルのラベルが日本語でも動作することを確認する。

### 前提条件

- `labels=['猫','犬','Bird']`

### 入力

- `label-filter` に `"犬"` → `label-option-犬` を押す → `label-done`

### 期待結果

- 絞り込み後の行は `犬` のみ
- `onDone` が `['犬']`

## UT-LP-014 開き直すと、保存済みの選択から始め、絞り込みを消す

- **ID**: UT-LP-014
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

「キャンセル」等で閉じた選択が残らず、開くたびに保存済みの選択から始まることを確認する。

### 前提条件

- `visible=true`、`selected=['dog']`

### 入力

- `label-option-cat` を押し、絞り込みに `"ca"` と入力 → `visible=false` に再描画 → `visible=true` に再描画

### 期待結果

- 開き直した後の `label-option-dog` がオン、`label-option-cat` がオフ
- `label-count` が「1 件選択」
- 絞り込み欄が空で、5 件すべてが表示される

## UT-LP-015 開いている間に保存値（selected）が変わっても、選択と絞り込みを消さない

- **ID**: UT-LP-015
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

コードレビュー [低] の修正。開いている間に新しい `selected`（新しい配列。保存の応答や再読み込みで起こりうる）が渡されても、利用者が付けたチェックと絞り込みが失われないことを確認する。閉じている間に変わった値は、次に開いたときに反映される。

### 前提条件

- `visible=true`、`selected=['dog']`

### 入力

- A: `label-option-cat` を押し、絞り込みに `"c"` → `selected` を `['dog']` の新しい配列（内容は同じ）で再描画 → さらに `['person']` で再描画
- B: `visible=false` の間に `selected` を `['person']` に変え、`visible=true` で再描画

### 期待結果

- A: どちらの再描画後も、`label-option-cat` と `dog` がオンのまま（`dog` は絞り込みで隠れていても件数「2 件選択」）、絞り込み欄は `"c"` のまま
- B: 開いた時点で `person` だけがオン、件数「1 件選択」

## UT-LP-016 上下の余白はシステムバーの領域を空ける

- **ID**: UT-LP-016
- **観点**: 出力の正確性
- **実行手段**: jest
- **理由**: -

### 概要

全画面の Modal で、タイトルとボタンがシステムバーに隠れないよう、上下の余白が `インセット + space.l` になることを確認する（見た目そのものは総合テストで確認する）。

### 前提条件

- `useSafeAreaInsets` が `{ top: 24, bottom: 16, … }` を返す

### 入力

- `render`（`visible=true`）

### 期待結果

- 画面のコンテナのスタイルが `paddingTop = 24 + space.l`、`paddingBottom = 16 + space.l`

## UT-LP-017 保存済みの選択に、一覧にないラベルがあっても落ちない

- **ID**: UT-LP-017
- **観点**: 異常値
- **実行手段**: jest
- **理由**: -

### 概要

モデルを差し替えた（F-10）後に、一覧にないラベルが `selected` に残っていても、例外にならず、「決定」では一覧にあるラベルだけが返ることを確認する。（通常はネイティブが一覧にないラベルを除いて返す。防御的ケース）

### 前提条件

- `labels=LABELS`、`selected=['giraffe','dog']`

### 入力

- `label-done` を押す

### 期待結果

- 例外なし
- `onDone` が `['dog']`（`giraffe` は含まない）
- `label-count` は選択集合の大きさ（「2 件選択」）。一覧にないラベルを数えることが実装の現状（実装者は表示と返り値の差に注意）

## UT-LP-018 ラベル一覧が空（未読み込み）でも落ちず、「決定」は空の配列を渡す

- **ID**: UT-LP-018
- **観点**: NULL/None処理
- **実行手段**: jest
- **理由**: -

### 概要

画面は読み込み前に「対象を選ぶ」を押せなくするが、コンポーネント単体としては `labels=[]` でも安全であることを確認する。

### 前提条件

- `labels=[]`、`selected=['dog']`

### 入力

- `render`（`visible=true`）→ `label-done`

### 期待結果

- 行が 0 件。例外なし
- `onDone` が `[]`


## 2026-12-21 additions (O-06)

- Feature: UI language (changes/20261221-ui-language)
- Target: `LabelPicker` text from `useI18n()` (`t.labelPicker.title`, `filter`, `selected`, `cancel`, `done`)
- Input: detailed design 7-2 (LabelPicker), 5-3
- Language of this section: English (user decision 2026-12-21).
- Policy: same as above (Jest + RNTL, execution method jest). Existing cases run without a provider (Japanese) and do not change. The English case wraps the component in `I18nContext.Provider` with the `en` table.

## UT-LP-019 English title, filter hint, count and buttons in an English context

- **ID**: UT-LP-019
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### Summary

All texts of the open picker in English. Label names (YOLO classes) are shown as they are, and the buttons still do the same thing.

### Preconditions

- Wrapper with the `en` table; the same props as UT-LP-003 (labels `['person', 'cat', 'dog']`, saved selection `['cat']`, picker open)

### Input

- `render(<LabelPicker ... />)`; press `dog` (now `cat` and `dog` are checked); press the done button; in a second render press the cancel button

### Expected result

- Title `What to auto-capture`; the filter field's placeholder `Filter (e.g. dog)`
- Count `1 selected` at first, `2 selected` after pressing `dog`
- Button texts `Cancel` and `Done`
- Label rows show `person`, `cat`, `dog` unchanged
- Done calls `onDone(['cat', 'dog'])` (model order); Cancel calls `onCancel` once and not `onDone` (same behaviour as UT-LP-005 and UT-LP-007)
- No Japanese characters appear in the rendered text
