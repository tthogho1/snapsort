# 単体テスト仕様書: ErrorCode / AppException

- 作成日: 2026-12-05
- 対象機能: 分類の中核（changes/20261205-classification-core）
- 対象: `common/ErrorCode.kt`、`common/AppException.kt`
- インプット: 詳細設計書 2-1（`ErrorCode.code == name`）、3-2（例外の型）、5-2-2（エラーコード一覧）

## 1. テスト方針

- Android 非依存の純粋な Kotlin。JUnit 5 のみで JVM 上で実行する（実行手段: junit）。モック・スタブは使わない。
- JS 境界を越える文字列は enum 名そのものであり、JS 側 `messages.ts`・Codegen 仕様と一致する必要がある。コードの追加・削除・改名を検知するために、設計書 5-2-2 の一覧との完全一致を検証する。
- 対象外: コードごとの発生条件（各コンポーネントの仕様書で扱う）、`messages.ts` との対応（総合・結合側）。

## 2. テストデータ方針

- 期待するコード名の一覧はテスト内に定数として持つ（設計書 5-2-2 の写し）。
- 状態を持たないため順序依存・再実行の問題はない。

## 3. テストケース

## UT-ERR-001 エラーコードの一覧が設計書 5-2-2 と過不足なく一致する

- **ID**: UT-ERR-001
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`ErrorCode` の定義が設計書のエラーコード一覧（20 件）と一致し、無断の追加・欠落がないことを確認する。

### 前提条件

- なし

### 入力

- `ErrorCode.entries` の名前の集合
- 期待集合: `SETTINGS_INCOMPLETE`, `FOLDER_PERMISSION_LOST`, `MODEL_INVALID`, `DECODE_ERROR`, `INFERENCE_ERROR`, `FILE_NOT_FOUND`, `NETWORK_UNAVAILABLE`, `CREDENTIALS_ERROR`, `UPLOAD_NETWORK_ERROR`, `UPLOAD_SERVER_ERROR`, `UPLOAD_FORBIDDEN`, `UPLOAD_BUCKET_ERROR`, `UPLOAD_UNKNOWN_ERROR`, `E_BATCH_RUNNING`, `E_PICK_FAILED`, `E_NO_ACTIVITY`, `E_FOLDER_NOT_SET`, `E_CAMERA_UNAVAILABLE`, `E_CAPTURE_FAILED`, `E_UNEXPECTED`

### 期待結果

- 実際の集合が期待集合と等しいこと（過剰・不足のコード名が失敗メッセージに出ること）
- 要素数が 20 であること

## UT-ERR-002 すべてのコードで code が enum 名と同一である

- **ID**: UT-ERR-002
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

JS へ渡す文字列 `code` が、全コードで `name` と同じであることを確認する（`ErrorCode.code == name`）。

### 前提条件

- なし

### 入力

- `ErrorCode.entries` の全要素（パラメータ化）

### 期待結果

- 各要素で `code == name` であること
- 各 `code` が空文字でなく、英大文字・数字・アンダースコアのみで構成されること（`^[A-Z0-9_]+$`）

## UT-ERR-003 コード名は重複せず valueOf で往復できる

- **ID**: UT-ERR-003
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

名前の一意性と、`valueOf` による復元、未定義名での失敗を確認する。

### 前提条件

- なし

### 入力

- 全要素の `name`
- 未定義名: `"NOT_A_CODE"`、空文字、小文字 `"model_invalid"`

### 期待結果

- 名前の重複がないこと
- 全要素で `ErrorCode.valueOf(it.code) === it` であること
- 未定義名では `IllegalArgumentException` が送出されること（大文字小文字は区別される）

## UT-ERR-004 AppException が errorCode とメッセージを保持する

- **ID**: UT-ERR-004
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

cause を省略して生成した `AppException` が、コード・メッセージを保持し、cause が null であることを確認する。

### 前提条件

- なし

### 入力

- `AppException(ErrorCode.MODEL_INVALID, "bad model")`

### 期待結果

- `errorCode == MODEL_INVALID`
- `message == "bad model"`
- `cause == null`

## UT-ERR-005 AppException が cause を保持する

- **ID**: UT-ERR-005
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

原因となった例外を `cause` として保持し、スタックを辿れることを確認する。

### 前提条件

- なし

### 入力

- `cause = java.io.IOException("io")`
- `AppException(ErrorCode.DECODE_ERROR, "decode failed", cause)`

### 期待結果

- `exception.cause` が入力の `IOException` と同一インスタンスであること
- `errorCode == DECODE_ERROR`、`message == "decode failed"`

## UT-ERR-006 AppException は CancellationException ではなく通常の Exception として捕捉できる

- **ID**: UT-ERR-006
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

`AppException` が `Exception` のサブクラスであり、コルーチンの取り消し（`CancellationException`）と混同されないことを確認する。取り消しの再送出（設計書 3-2）の判定が誤動作しないための前提。

### 前提条件

- なし

### 入力

- `AppException(ErrorCode.E_UNEXPECTED, "x")` を `throw` して `catch (e: Exception)` / `catch (e: kotlinx.coroutines.CancellationException)` で受ける

### 期待結果

- `Exception` として捕捉できること
- `CancellationException` としては捕捉されない（`is CancellationException` が false）こと
