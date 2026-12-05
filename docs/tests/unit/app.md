# 単体テスト仕様書: App（仮画面）

- 作成日: 2026-12-05
- 対象機能: 分類の中核（changes/20261205-classification-core）
- 対象: `src/App.tsx`（`getModelInfo` の成功・失敗表示）
- インプット: 詳細設計書 6-1（ModelInfo）、3-2（JS 側はエラーコードを表示）。App は仮画面であり、`messages.ts` によるメッセージ変換・タブ構成は後続の機能で追加される（本仕様の対象外）

## 1. テスト方針

- React Native Testing Library + Jest（preset `react-native`）で JS のみで実行する（実行手段: jest）。端末・エミュレータは使わない。
- `./specs/NativeSnapSort` は `jest.mock` でモックし、`default.getModelInfo` を `jest.fn()` にする。resolve／reject のタイミングは、テスト側で作った `Promise`（`resolve` / `reject` を外から呼べるもの）で制御する。
- `react-native-safe-area-context` は `jest.setup.js` の共通モックを使う。
- 画面の確認は `testID`（`model-info` / `model-error`）と表示文言で行う。
- 対象外: ネイティブ側の実装（junit 側）、実機での表示（結合・総合）。

## 2. テストデータ方針

- 成功時のモデル情報: `{ name: 'yolo26n-coco', version: '1', numClasses: 80, inputSize: 640 }`。
- 失敗時: `{ code: 'MODEL_INVALID' }` 形式のオブジェクト（TurboModule の reject が持つ `code`）。
- 各テストの前に `jest.resetAllMocks()` でモックを初期化し、テスト間で状態を共有しない。

## 3. テストケース

## UT-APP-001 読み込み中はロード表示が出て、モデル情報・エラーは出ない

- **ID**: UT-APP-001
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

`getModelInfo` が未解決の間の表示を確認する。

### 前提条件

- `getModelInfo` が決着しない Promise を返す

### 入力

- `render(<App />)`

### 期待結果

- タイトル `snapsort` が表示される
- 「モデル情報を読み込んでいます…」が表示される
- `testID=model-info` と `testID=model-error` が存在しない

## UT-APP-002 成功するとモデル名・バージョン・クラス数・入力サイズを表示する

- **ID**: UT-APP-002
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

resolve されたモデル情報が画面に表示され、ロード表示が消えることを確認する。

### 前提条件

- `getModelInfo` が成功データで resolve する

### 入力

- `render(<App />)` → `findByTestId('model-info')`

### 期待結果

- `モデル: yolo26n-coco@1`、`クラス数: 80`、`入力サイズ: 640` が表示される
- ロード表示が消える
- `model-error` が存在しない

## UT-APP-003 失敗するとエラーコード付きのエラー表示になる

- **ID**: UT-APP-003
- **観点**: エラー出力
- **実行手段**: jest
- **理由**: -

### 概要

reject されたエラーの `code` が画面に表示され、ロード表示・モデル情報が消えることを確認する。

### 前提条件

- `getModelInfo` が `{ code: 'MODEL_INVALID' }` で reject する

### 入力

- `render(<App />)` → `findByTestId('model-error')`

### 期待結果

- `モデル情報を取得できませんでした（MODEL_INVALID）` が表示される
- ロード表示と `model-info` が存在しない

## UT-APP-004 いろいろなエラーコードをそのまま表示する

- **ID**: UT-APP-004
- **観点**: 組み合わせ
- **実行手段**: jest
- **理由**: -

### 概要

`code` の値がそのまま括弧内に出ることを確認する（パラメータ化 `it.each`）。

### 前提条件

- `getModelInfo` が各コードで reject する

### 入力

- code = `MODEL_INVALID` / `E_UNEXPECTED` / `INFERENCE_ERROR` / `X`

### 期待結果

- 各ケースで `（<code>）` を含むエラー文言が表示される

## UT-APP-005 code を持たないエラーは E_UNEXPECTED として表示する

- **ID**: UT-APP-005
- **観点**: NULL/None処理
- **実行手段**: jest
- **理由**: -

### 概要

`code` が欠けている・空・非オブジェクトの reject でも、クラッシュせず `E_UNEXPECTED` を表示することを確認する。

### 前提条件

- `getModelInfo` が次の値で reject する（`it.each`）

### 入力

- `new Error('x')`（code なし）/ `{}` / `undefined` / `null` / `'文字列'` / `{ code: undefined }`

### 期待結果

- すべて `モデル情報を取得できませんでした（E_UNEXPECTED）` が表示される
- 例外が画面外へ漏れない

## UT-APP-006 code が空文字のときは E_UNEXPECTED を表示する

- **ID**: UT-APP-006
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

`code` が空文字の場合も、code なしと同じく `E_UNEXPECTED` を表示する（2026-12-05 に利用者の承認を得て、空の括弧が出る挙動を修正した）。

### 前提条件

- `getModelInfo` が `{ code: '' }` で reject する

### 入力

- `render(<App />)`

### 期待結果

- エラー表示（`model-error`）が出る。文言は `モデル情報を取得できませんでした（E_UNEXPECTED）`

## UT-APP-007 getModelInfo はマウント時に 1 回だけ呼ばれる

- **ID**: UT-APP-007
- **観点**: 繰り返し処理
- **実行手段**: jest
- **理由**: -

### 概要

再描画（`rerender`）で再取得しないことを確認する。

### 前提条件

- `getModelInfo` が成功データで resolve する

### 入力

- `render(<App />)` → 表示完了後に `rerender(<App />)` を 2 回

### 期待結果

- `getModelInfo` の呼び出し回数が 1 回
- 表示は変わらない

## UT-APP-008 アンマウント後に決着してもエラーや警告が出ない

- **ID**: UT-APP-008
- **観点**: 非同期処理
- **実行手段**: jest
- **理由**: -

### 概要

読み込み中にアンマウントし、その後に resolve／reject されても、状態更新が行われない（`active` フラグ）ことを確認する。

### 前提条件

- 外から制御できる Promise。`console.error` を `jest.spyOn` で監視する

### 入力

- A: `render` → `unmount()` → resolve
- B: `render` → `unmount()` → reject（`{ code: 'MODEL_INVALID' }`）

### 期待結果

- A・B とも未処理の Promise 拒否が発生しない
- `console.error`（act 警告・アンマウント済み更新の警告）が呼ばれない

## UT-APP-009 成功とエラーは同時に表示されない

- **ID**: UT-APP-009
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

3 つの状態（読み込み中・成功・エラー）が排他的であることを確認する。

### 前提条件

- UT-APP-001〜003 の構成

### 入力

- 各状態の表示後に、他の 2 状態の要素を検索する

### 期待結果

- 読み込み中: 成功・エラー要素なし／成功: 読み込み文言・エラー要素なし／エラー: 読み込み文言・成功要素なし

## UT-APP-010 クラス数・入力サイズが 0 でも表示される

- **ID**: UT-APP-010
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

数値 0 が falsy として表示から落ちない（`&&` による描画抜け）ことを確認する。

### 前提条件

- `getModelInfo` が `{ name: 'm', version: '0', numClasses: 0, inputSize: 0 }` で resolve する

### 入力

- `render(<App />)`

### 期待結果

- `モデル: m@0`、`クラス数: 0`、`入力サイズ: 0` が表示される

## UT-APP-011 長いモデル名や特殊文字も表示できる

- **ID**: UT-APP-011
- **観点**: 文字コード・特殊文字
- **実行手段**: jest
- **理由**: -

### 概要

マルチバイト文字・記号・長い文字列が、加工されず文字列としてそのまま表示される（HTML 解釈されない）ことを確認する。

### 前提条件

- `getModelInfo` が成功データで resolve する

### 入力

- name = `'犬猫モデル<b>x</b>'`、version = `'1.0-β'`
- name = 200 文字の `'a'`

### 期待結果

- `モデル: 犬猫モデル<b>x</b>@1.0-β` が文字どおり表示される
- 200 文字の名前が省略・加工されず含まれる
