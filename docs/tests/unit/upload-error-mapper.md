# 単体テスト仕様書: UploadErrorMapper

- 作成日: 2026-12-06
- 対象機能: 設定と一括処理・送信（changes/20261206-settings-batch-upload）
- 対象: `upload/UploadErrorMapper.kt`（`classify`、`classifyService`）、`UploadErrorKind`（`finalCode`・`retryable`）、`CredentialsException`
- インプット: 詳細設計書 1-4（再試行のアクティビティ図、期限切れ・リージョン違いのコード、判定の 2 段構成）、5-2-2（エラーコード）、6-2（Cognito のエラー処理）

## 1. テスト方針

- 判定は 2 段。`classifyService(code, status)` は SDK に依存しない純粋な関数（表駆動で網羅する）。`classify(throwable)` は例外の型と原因の連鎖から `classifyService` などへ振り分ける。
- JUnit 5 で JVM 上で実行する（実行手段: junit）。`classifyService` と `UploadErrorKind` は素の Kotlin。`classify` の `ServiceException` は、`aws.smithy.kotlin.runtime.ServiceException` のサブクラスをテスト内で作り、`sdkErrorMetadata` の `errorCode` と `protocolResponse`（`HttpResponse` の status）を設定する（組み立てにくければ MockK で `sdkErrorMetadata` を差し替える）。実ネットワークは使わない。
- 優先順位（`classifyService`）: 期限切れのコード → バケット（コードまたは 301）→ 403 → サーバー（コード・429・500 以上）→ その他。上のものが先に当たる。
- `classify` の優先順位: `CredentialsException` → `ServiceException` → `IOException` → その他。原因の連鎖は最大 10 段まで辿る。
- 対象外: 実際の SDK が返すエラー文言の網羅（総合・実機で確認）、再試行の制御（s3-uploader.md）。

## 2. テストデータ方針

- 期限切れコード: `ExpiredToken` / `InvalidAccessKeyId` / `TokenRefreshRequired` / `RequestExpired` / `InvalidToken`。
- バケットのコード: `NoSuchBucket` / `PermanentRedirect` / `AuthorizationHeaderMalformed` / `IllegalLocationConstraintException`。
- サーバーのコード: `SlowDown` / `RequestTimeout` / `InternalError` / `ServiceUnavailable` / `Throttling` / `ThrottlingException`。
- 例外のメッセージには認証情報に見える文字列を入れない。

## 3. テストケース

## UT-ERRMAP-001 期限切れのコードは EXPIRED_CREDENTIALS

- **ID**: UT-ERRMAP-001
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

5 つの期限切れコードが、HTTP ステータスに関係なく `EXPIRED_CREDENTIALS` になることを確認する。

### 前提条件

- なし

### 入力

- `classifyService(code, status)`: 5 コード × status = `null` / `400` / `403`（`it.each`）

### 期待結果

- すべて `EXPIRED_CREDENTIALS`（403 でも `FORBIDDEN` にならない）

## UT-ERRMAP-002 バケットのコードと 301 は BUCKET

- **ID**: UT-ERRMAP-002
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

バケットなし・リージョン違いが `BUCKET` になることを確認する。

### 前提条件

- なし

### 入力

- 4 つのバケットのコード（status は `404` / `301` / `400` / `null` など任意）
- `classifyService(null, 301)`、`classifyService("SomethingElse", 301)`

### 期待結果

- すべて `BUCKET`

## UT-ERRMAP-003 AccessDenied と 403 は FORBIDDEN

- **ID**: UT-ERRMAP-003
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

IAM ポリシー・ベースフォルダの不一致を示す応答が `FORBIDDEN` になることを確認する。

### 前提条件

- なし

### 入力

- `("AccessDenied", 403)` / `("AccessDenied", null)` / `(null, 403)` / `("SignatureDoesNotMatch", 403)`

### 期待結果

- すべて `FORBIDDEN`

## UT-ERRMAP-004 スロットリング・サーバーエラーは SERVER

- **ID**: UT-ERRMAP-004
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

サーバーのコード、429、500 以上のステータスが `SERVER`（再試行対象）になることを確認する。

### 前提条件

- なし

### 入力

- 6 つのサーバーのコード（status は `503` / `null`）
- `(null, 429)` / `(null, 500)` / `(null, 502)` / `(null, 503)` / `(null, 504)` / `(null, 599)`

### 期待結果

- すべて `SERVER`

## UT-ERRMAP-005 ステータスの境界と判定できないものは UNKNOWN

- **ID**: UT-ERRMAP-005
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

499 と 500 の境界、4xx のその他、情報なしの扱いを確認する。

### 前提条件

- なし

### 入力

- `(null, 499)` / `(null, 500)` / `(null, 400)` / `(null, 404)` / `("MalformedXML", 400)` / `("NoSuchKey", 404)` / `(null, null)` / `("", null)` / `(null, 200)` / `(null, 0)`

### 期待結果

- 499 以下（上記の `(null, 500)` 以外）はすべて `UNKNOWN`
- `(null, 500)` は `SERVER`

## UT-ERRMAP-006 複数の条件に当たるときは優先順位に従う

- **ID**: UT-ERRMAP-006
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### 概要

期限切れ → バケット → 403 → サーバーの順に先に当たったものが採用されることを確認する。

### 前提条件

- なし

### 入力

- `("ExpiredToken", 403)` / `("ExpiredToken", 500)` / `("NoSuchBucket", 403)` / `("NoSuchBucket", 500)` / `("AccessDenied", 500)` / `("SlowDown", 403)` / `("AuthorizationHeaderMalformed", 400)`

### 期待結果

- 順に `EXPIRED_CREDENTIALS` / `EXPIRED_CREDENTIALS` / `BUCKET` / `BUCKET` / `FORBIDDEN` / `FORBIDDEN` / `BUCKET`

## UT-ERRMAP-007 UploadErrorKind の最終コードと再試行可否

- **ID**: UT-ERRMAP-007
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

8 つの種類ごとに、記録する `ErrorCode` と再試行可否が設計 5-2-2 と一致することを確認する。

### 前提条件

- なし

### 入力

- `UploadErrorKind.values()`

### 期待結果

- `EXPIRED_CREDENTIALS` → `CREDENTIALS_ERROR`・再試行しない（期限切れは別の仕組みで 1 回だけ取り直す）
- `CREDENTIALS_TRANSIENT` → `CREDENTIALS_ERROR`・再試行する
- `CREDENTIALS_PERMANENT` → `CREDENTIALS_ERROR`・しない
- `NETWORK` → `UPLOAD_NETWORK_ERROR`・する
- `SERVER` → `UPLOAD_SERVER_ERROR`・する
- `FORBIDDEN` → `UPLOAD_FORBIDDEN`・しない
- `BUCKET` → `UPLOAD_BUCKET_ERROR`・しない
- `UNKNOWN` → `UPLOAD_UNKNOWN_ERROR`・しない

## UT-ERRMAP-008 CredentialsException は一時的かどうかで分類する

- **ID**: UT-ERRMAP-008
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

Cognito の失敗が、一時的なら再試行対象、そうでなければ即失敗になることを確認する。

### 前提条件

- なし

### 入力

- `classify(CredentialsException(transient = true, "x"))` / `(transient = false, "x")`

### 期待結果

- `CREDENTIALS_TRANSIENT` / `CREDENTIALS_PERMANENT`

## UT-ERRMAP-009 原因の連鎖の中にある CredentialsException も見つける

- **ID**: UT-ERRMAP-009
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

SDK などが例外を包んでいても、認証情報の失敗として分類されることを確認する。

### 前提条件

- なし

### 入力

- `RuntimeException("wrap", CredentialsException(true, "x"))`
- `IOException("io", CredentialsException(false, "x"))`（外側が IOException でも認証情報の失敗が優先）

### 期待結果

- `CREDENTIALS_TRANSIENT` / `CREDENTIALS_PERMANENT`

## UT-ERRMAP-010 ServiceException はコードと HTTP ステータスで分類する

- **ID**: UT-ERRMAP-010
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

SDK の例外から `errorCode` と HTTP ステータスを読み出して `classifyService` に渡すことを確認する。

### 前提条件

- `ServiceException` のテスト用サブクラス

### 入力

- `errorCode="ExpiredToken"`・status 400 / `errorCode="NoSuchBucket"`・404 / `errorCode="AccessDenied"`・403 / `errorCode="SlowDown"`・503 / `errorCode=null`・status 301 / `errorCode="Foo"`・status 418

### 期待結果

- `EXPIRED_CREDENTIALS` / `BUCKET` / `FORBIDDEN` / `SERVER` / `BUCKET` / `UNKNOWN`

## UT-ERRMAP-011 HTTP 応答を持たない ServiceException はコードだけで判定する

- **ID**: UT-ERRMAP-011
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### 概要

`protocolResponse` が `HttpResponse` でない・`null` のとき、ステータスは `null` として扱われることを確認する。

### 前提条件

- `protocolResponse = null` の `ServiceException`

### 入力

- `errorCode="SlowDown"` / `errorCode="AccessDenied"` / `errorCode=null`

### 期待結果

- `SERVER` / `FORBIDDEN` / `UNKNOWN`（例外は送出されない）

## UT-ERRMAP-012 IOException は NETWORK（サブクラス・原因の中も含む）

- **ID**: UT-ERRMAP-012
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

通信エラー・タイムアウトが `NETWORK`（再試行対象）になることを確認する。

### 前提条件

- なし

### 入力

- `IOException("x")` / `SocketTimeoutException` / `UnknownHostException` / `ConnectException` / `SSLException`
- `RuntimeException("wrap", IOException("x"))`

### 期待結果

- すべて `NETWORK`

## UT-ERRMAP-013 想定外の例外は UNKNOWN

- **ID**: UT-ERRMAP-013
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

どの規則にも当たらない例外が `UNKNOWN`（再試行しない）になることを確認する。

### 前提条件

- なし

### 入力

- `IllegalStateException` / `RuntimeException("x")` / `NullPointerException` / `Exception()`（原因なし）/ `OutOfMemoryError`（Throwable）

### 期待結果

- すべて `UNKNOWN`

## UT-ERRMAP-014 例外の種類が混在するときの優先順位

- **ID**: UT-ERRMAP-014
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### 概要

`CredentialsException` → `ServiceException` → `IOException` の順に優先されることを確認する。

### 前提条件

- なし

### 入力

- A: 外側 `ServiceException(code=AccessDenied, 403)`、原因 `IOException`
- B: 外側 `IOException`、原因 `ServiceException(code=SlowDown, 503)`
- C: 外側 `ServiceException`、原因 `CredentialsException(transient=true)`

### 期待結果

- A: `FORBIDDEN`（IOException より ServiceException が優先）
- B: `SERVER`（連鎖の中の ServiceException が IOException より優先）
- C: `CREDENTIALS_TRANSIENT`（CredentialsException が最優先）

## UT-ERRMAP-015 原因の連鎖は 10 段までしか辿らない

- **ID**: UT-ERRMAP-015
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

深い連鎖でも打ち切られ、循環した連鎖でも止まらないことを確認する。

### 前提条件

- `RuntimeException` を連ねて、末端に `IOException` を置く

### 入力

- A: 末端の `IOException` が先頭から 10 番目（9 個の包み）
- B: 末端の `IOException` が先頭から 11 番目（10 個の包み）
- C: `a.initCause(b)`、`b.initCause(a)` の循環した連鎖（どちらも `RuntimeException`）

### 期待結果

- A: `NETWORK`（辿れる）
- B: `UNKNOWN`（打ち切られる）
- C: ハングせず `UNKNOWN`
