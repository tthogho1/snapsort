# 単体テスト仕様書: messages.ts

- 作成日: 2026-12-06
- 対象機能: 設定と一括処理・送信（changes/20261206-settings-batch-upload）
- 対象: `src/messages.ts`（`MSG`、`progressMessage`、`completedMessage`、`cancelledMessage`、`savedPhotoMessage`、`fieldErrorMessage`、`errorMessage`、`codeOf`、`runSummary`）
- インプット: 詳細設計書 5-3（メッセージ一覧 MSG-001〜099）、3-2（JS 側はエラーコードを `messages.ts` で表示文言に変換する）、7-2（LastRunSummary は MSG-004〜007・010〜012）

## 1. テスト方針

- 純粋な TypeScript の関数と定数。Jest（preset `react-native`）で実行する（実行手段: jest）。React のレンダリングもモックも使わない。
- 文言は詳細設計 5-3 が正本。テストでは、設計書の文言を期待値のリテラルとして書く（コードの定数を参照して比較しない。参照すると、文言が壊れても検出できない）。
- コード → 文言の対応は表駆動（`it.each`）で全件を確認する。未知のコードは MSG-099 になる。
- 対象外: 画面での表示（`LastRunSummary` / `useToast` 経由は各仕様書）、ネイティブ側のコード定義（Kotlin のテスト）。

## 2. テストデータ方針

- `BatchStatus` は `src/test/mockSnapSort.ts` の `status(partial)` で作る（`runId='run-1'`、`state='RUNNING'`、`total=10`、`startedAt='2026-12-06T10:15:30.000+09:00'` が既定）。
- 文言は設計 5-3 の表のとおり（全角の括弧・読点・半角スペースの位置まで一致させる）。

## 3. テストケース

## UT-MSG-001 MSG の定数が設計書 5-3 の文言と一致する

- **ID**: UT-MSG-001
- **観点**: 出力の正確性
- **実行手段**: jest
- **理由**: -

### 概要

固定文言の 23 件（MSG-001・002・005・007・010〜012・021・022・030〜034・040〜047・099）が設計書どおりであることを確認する。

### 前提条件

- なし

### 入力

- `MSG` の各キーと、設計書の文言の対応表（`it.each`）

### 期待結果

- 各キーの値が設計書 5-3 の「表示内容」と完全に一致する
- 例: `MSG_001 = '対象フォルダと S3 の設定を行ってください'`、`MSG_041 = 'リージョンの形式が正しくありません（例: ap-northeast-1）'`、`MSG_046 = '0.10〜0.95 の範囲で指定してください'`、`MSG_099 = '予期しないエラーが発生しました'`
- `MSG` に設計書にないキーが含まれない（キー数 = 23）

## UT-MSG-002 progressMessage は処理済みと総数を埋める

- **ID**: UT-MSG-002
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

MSG-003 の埋め込みを確認する。

### 前提条件

- なし

### 入力

- `(0, 0)` / `(0, 10)` / `(3, 10)` / `(10, 10)` / `(12345, 99999)`

### 期待結果

- `写真を分類しています（0 / 0）` / `（0 / 10）` / `（3 / 10）` / `（10 / 10）` / `（12345 / 99999）`

## UT-MSG-003 completedMessage は送信・unknown・失敗の件数を埋める

- **ID**: UT-MSG-003
- **観点**: 出力の正確性
- **実行手段**: jest
- **理由**: -

### 概要

MSG-004 の引数の順序（uploaded, unknown, failed）と値を確認する。

### 前提条件

- なし

### 入力

- `(9, 1, 1)` / `(0, 0, 0)` / `(100, 100, 0)`

### 期待結果

- `完了しました。送信 9 件（うち unknown 1 件）、失敗 1 件` / `完了しました。送信 0 件（うち unknown 0 件）、失敗 0 件` / `完了しました。送信 100 件（うち unknown 100 件）、失敗 0 件`

## UT-MSG-004 cancelledMessage は送信と失敗の件数を埋める

- **ID**: UT-MSG-004
- **観点**: 出力の正確性
- **実行手段**: jest
- **理由**: -

### 概要

MSG-006 の引数の順序（uploaded, failed）を確認する。

### 前提条件

- なし

### 入力

- `(3, 1)` / `(0, 0)`

### 期待結果

- `中断しました。送信 3 件、失敗 1 件` / `中断しました。送信 0 件、失敗 0 件`

## UT-MSG-005 savedPhotoMessage はファイル名をそのまま埋める

- **ID**: UT-MSG-005
- **観点**: 文字コード・特殊文字
- **実行手段**: jest
- **理由**: -

### 概要

MSG-020 のファイル名に、日本語・記号・長い名前を渡しても加工されないことを確認する。

### 前提条件

- なし

### 入力

- `SNAP_20261206_101530.jpg` / `SNAP_20261206_101530_1.jpg` / `旅行 📷<b>.jpg` / 200 文字の名前

### 期待結果

- `保存しました（次回の処理で分類・送信します）: <入力のファイル名>`（入力がそのまま末尾に入り、省略・エスケープなし）

## UT-MSG-006 fieldErrorMessage は入力エラーのコードを MSG-040〜047 に変換する

- **ID**: UT-MSG-006
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

8 つの `V_*` コードの対応を確認する。

### 前提条件

- なし

### 入力

- `V_REQUIRED` / `V_REGION_FORMAT` / `V_BUCKET_FORMAT` / `V_PREFIX_FORMAT` / `V_POOL_FORMAT` / `V_POOL_REGION_MISMATCH` / `V_THRESHOLD_RANGE` / `V_FOLDER_REQUIRED`（`it.each`）

### 期待結果

- MSG-040 / 041 / 042 / 043 / 044 / 045 / 046 / 047 の文言（設計書のリテラル）

## UT-MSG-007 fieldErrorMessage は未知のコードで MSG-099

- **ID**: UT-MSG-007
- **観点**: 異常値
- **実行手段**: jest
- **理由**: -

### 概要

対応のないコードで例外にならず、予期しないエラーの文言になることを確認する。

### 前提条件

- なし

### 入力

- `''` / `'V_UNKNOWN'` / `'v_required'`（小文字）/ `'E_UNEXPECTED'` / `'toString'`（`Object.prototype` のキー名）

### 期待結果

- すべて `予期しないエラーが発生しました`（`'toString'` で関数が返らない）

## UT-MSG-008 errorMessage はネイティブのエラーコードを文言に変換する

- **ID**: UT-MSG-008
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

対応表の全件を確認する。

### 前提条件

- なし

### 入力

- `SETTINGS_INCOMPLETE` → MSG-010、`FOLDER_PERMISSION_LOST` → MSG-011、`MODEL_INVALID` → MSG-012、`E_CAPTURE_FAILED` → MSG-021、`E_CAMERA_UNAVAILABLE` → MSG-022、`E_BATCH_RUNNING` → MSG-031、`CREDENTIALS_ERROR` → MSG-033、`E_PICK_FAILED` → MSG-034、`E_NO_ACTIVITY` → MSG-034、`E_FOLDER_NOT_SET` → MSG-002（`it.each`）

### 期待結果

- 各コードが設計書の文言（MSG-010 `設定が不足しているため、処理できませんでした` など）になる

## UT-MSG-009 errorMessage は null・空・未知のコードで MSG-099

- **ID**: UT-MSG-009
- **観点**: NULL/None処理
- **実行手段**: jest
- **理由**: -

### 概要

欠けたコードと、写真単位のコード（実行全体の失敗ではないもの）の扱いを確認する。

### 前提条件

- なし

### 入力

- `null` / `undefined` / `''` / `'E_UNEXPECTED'` / `'UPLOAD_FORBIDDEN'` / `'DECODE_ERROR'` / `'toString'`

### 期待結果

- すべて MSG-099（`予期しないエラーが発生しました`）

## UT-MSG-010 codeOf は reject されたエラーから code を取り出す

- **ID**: UT-MSG-010
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

TurboModule の reject が持つ `code` を返すことを確認する。

### 前提条件

- なし

### 入力

- `{ code: 'E_BATCH_RUNNING' }` / `{ code: 'X', message: 'm' }` / 追加のプロパティ付き `Error`（`Object.assign(new Error('x'), { code: 'MODEL_INVALID' })`）

### 期待結果

- `'E_BATCH_RUNNING'` / `'X'` / `'MODEL_INVALID'`

## UT-MSG-011 codeOf は code がない・文字列でないとき E_UNEXPECTED

- **ID**: UT-MSG-011
- **観点**: NULL/None処理
- **実行手段**: jest
- **理由**: -

### 概要

どのような値が reject されても例外にならず `E_UNEXPECTED` を返すことを確認する。

### 前提条件

- なし

### 入力

- `new Error('x')` / `{}` / `{ code: '' }` / `{ code: null }` / `{ code: undefined }` / `{ code: 42 }` / `{ code: {} }` / `null` / `undefined` / `'文字列'` / `42`

### 期待結果

- すべて `'E_UNEXPECTED'`

## UT-MSG-012 runSummary: 成功した実行は MSG-004 を 1 行返す

- **ID**: UT-MSG-012
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

`SUCCEEDED` かつ `total > 0`・`failed = 0` の場合を確認する。

### 前提条件

- なし

### 入力

- `status({ state: 'SUCCEEDED', total: 10, processed: 10, uploaded: 10, unknown: 2, failed: 0 })`

### 期待結果

- `['完了しました。送信 10 件（うち unknown 2 件）、失敗 0 件']`

## UT-MSG-013 runSummary: 失敗した写真があれば MSG-007 を添える

- **ID**: UT-MSG-013
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

`SUCCEEDED` と `CANCELLED` の両方で、`failed > 0` のときだけ再送の案内が付くことを確認する。

### 前提条件

- なし

### 入力

- `SUCCEEDED`（uploaded 9・unknown 1・failed 1・total 10）/ `CANCELLED`（uploaded 3・failed 1・total 10）/ `CANCELLED`（uploaded 3・failed 0）

### 期待結果

- `[MSG-004 の文言, '失敗した写真は、次回の処理で再送します']`
- `[MSG-006 の文言 '中断しました。送信 3 件、失敗 1 件', MSG-007]`
- `['中断しました。送信 3 件、失敗 0 件']`（MSG-007 なし）

## UT-MSG-014 runSummary: 対象がなかった成功は MSG-005 だけ

- **ID**: UT-MSG-014
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

`total = 0` の `SUCCEEDED` では完了メッセージ（MSG-004）を出さないことを確認する。

### 前提条件

- なし

### 入力

- `status({ state: 'SUCCEEDED', total: 0, uploaded: 0, failed: 0 })`

### 期待結果

- `['未処理の写真はありませんでした']`

## UT-MSG-015 runSummary: 取り消した実行は MSG-006

- **ID**: UT-MSG-015
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

`total = 0` の中断も含め、`CANCELLED` が MSG-005 にならないことを確認する。

### 前提条件

- なし

### 入力

- `status({ state: 'CANCELLED', total: 0, uploaded: 0, failed: 0 })`

### 期待結果

- `['中断しました。送信 0 件、失敗 0 件']`

## UT-MSG-016 runSummary: 失敗した実行はエラーコードの文言を 1 行返す

- **ID**: UT-MSG-016
- **観点**: エラー出力
- **実行手段**: jest
- **理由**: -

### 概要

`FAILED` では件数メッセージではなく `errorMessage(errorCode)` が使われることを確認する。

### 前提条件

- なし

### 入力

- `errorCode` = `SETTINGS_INCOMPLETE` / `FOLDER_PERMISSION_LOST` / `MODEL_INVALID` / `E_UNEXPECTED` / `null` / `'UNKNOWN_CODE'`（`it.each`）。件数は 5 件処理済みでも変わらない

### 期待結果

- それぞれ MSG-010 / 011 / 012 / 099 / 099 / 099 の 1 行（MSG-007 は付かない）

## UT-MSG-017 runSummary: 実行中・待機中は空

- **ID**: UT-MSG-017
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

終了していない実行には、結果の文言を返さないことを確認する。

### 前提条件

- なし

### 入力

- `state` = `QUEUED` / `RUNNING`（failed > 0 も含める）

### 期待結果

- `[]`

## UT-MSG-018 runSummary: 未知の state は空

- **ID**: UT-MSG-018
- **観点**: 異常値
- **実行手段**: jest
- **理由**: -

### 概要

型に反する `state`（将来の追加・不正な値）でも例外にならないことを確認する。

### 前提条件

- `state` を型アサーションで不正値にする

### 入力

- `'PAUSED'` / `''`

### 期待結果

- `[]`
