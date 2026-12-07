# 単体テスト仕様書: S3Uploader

- 作成日: 2026-12-06
- 対象機能: 設定と一括処理・送信（changes/20261206-settings-batch-upload）
- 対象: `upload/S3Uploader.kt`（`upload`）、`UploadRequest` / `UploadTarget` / `StreamOpener` / `UploadResult`
- インプット: 詳細設計書 1-4（再試行のアクティビティ図）、5-1-1（UPLOAD_MAX_ATTEMPTS・UPLOAD_BACKOFF）、5-2-2（エラーコード）、6-3（SIZE が取れない場合の送信方法、U-04）、3-3（ログに出さないもの）

## 1. テスト方針

- AWS SDK を使わない。依存はすべてフェイクにする: `NetworkChecker`（接続の有無を切り替える）、`CredentialSource`（`current()` が返す／投げる値を指定し、呼び出し回数と `invalidate()` を記録）、`ObjectPutter`（試行ごとの結果を並べた列。成功・例外を返し、受け取った `InputStream` の内容を読み取って記録）、`RetryPolicy`（ジッター 1.0 のフェイク `Random`）、`sleep`（待ち時間を記録するだけで実際には待たない）、`AppLogger`（記録用 `Sink`）。
- `suspend` 関数は `runTest` で実行する（実行手段: junit。Android 非依存）。例外は `UploadErrorMapper` の実物を通して分類する（`ServiceException` はテスト用のサブクラス。upload-error-mapper.md の方針と同じ）。
- 試行回数: 初回 + 再試行 3 回 = 最大 4 回。待ちは 1 秒・2 秒・4 秒（ジッター 1.0 のとき）。
- 期限切れの認証情報（`ExpiredToken` など）は、再試行の回数に数えず、同じ試行番号のまま 1 回だけ破棄して取り直す。同じ試行の中で 2 回続けば `CREDENTIALS_ERROR`。
- `UploadResult.attempts` は `photo_record.attempt_count` に加算される値。ネットワークなし・サイズ取得前のファイルなしは 0。
- 対象外: `SdkObjectPutter`（SDK の PutObject。実機・結合）、`CognitoCredentialsProvider` の中身（cognito-credentials-provider.md）。

## 2. テストデータ方針

- `UploadTarget`: `region="ap-northeast-1"`、`bucket="snapsort-photos"`、`key="snapsort/dog/20261205T101530_3f9a1c2e7b4d_IMG_0001.jpg"`、`contentType="image/jpeg"`、メタデータ 5 項目（標準）。
- 本体のバイト列: 小さい列（10 バイト）と、64 KB の読み取りバッファを超える列（200,000 バイト）。
- `StreamOpener` は、呼び出しごとに新しい `ByteArrayInputStream` を返し、開いた回数と各ストリームが閉じられたかを記録する。
- 例外の例: `IOException("connection reset")`（NETWORK）、`ServiceException(code="SlowDown", 503)`（SERVER）、`ServiceException(code="AccessDenied", 403)`（FORBIDDEN）、`ServiceException(code="NoSuchBucket", 404)`（BUCKET）、`ServiceException(code="ExpiredToken", 400)`（期限切れ）、`IllegalStateException`（UNKNOWN）。

## 3. テストケース

## UT-S3UP-001 1 回目で成功する

- **ID**: UT-S3UP-001
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

最も基本の経路で、`Success(1)` を返し、必要な引数で PutObject 相当が呼ばれることを確認する。

### 前提条件

- ネットワークあり、`putter` は成功

### 入力

- `upload(UploadRequest(target, sizeBytes = 10, source))`

### 期待結果

- `UploadResult.Success(attempts = 1)`
- `putter.put` が 1 回、第 1 引数が `target`、読み取った本体が 10 バイトの元データと一致、第 3 引数（長さ）が `10`
- `credentials.current()` が 1 回、`sleep` は呼ばれない、`invalidate()` は呼ばれない

## UT-S3UP-002 ネットワークがなければ試行せずに NETWORK_UNAVAILABLE

- **ID**: UT-S3UP-002
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

接続なしの場合、認証情報の取得も送信も行わないことを確認する。

### 前提条件

- `network.isConnected() = false`

### 入力

- `upload(request)`

### 期待結果

- `Failure(code = NETWORK_UNAVAILABLE, message = "no network", attempts = 0)`
- `credentials.current()`・`source.open()`・`putter.put`・`sleep` が呼ばれない

## UT-S3UP-003 サイズが分かるときは本体を先読みしない

- **ID**: UT-S3UP-003
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`sizeBytes` が 0 以上なら、そのまま長さとして使い、数えるためにストリームを開かないことを確認する。

### 前提条件

- `sizeBytes = 0`（空ファイル）と `sizeBytes = 10`

### 入力

- `upload(request)`

### 期待結果

- `source.open()` の回数が、1 回（送信の試行ぶんだけ）
- `putter.put` の第 3 引数が `sizeBytes` と同じ（0 のときも 0。0 は「不明」として扱わない）

## UT-S3UP-004 サイズが不明なときはストリームを一度最後まで読んで長さを数え、開き直して送る

- **ID**: UT-S3UP-004
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

U-04 の経路。`sizeBytes = null`（または負数）のとき、読み取りバッファ（64 KB）を超える長さでも正しく数えることを確認する。

### 前提条件

- 本体 200,000 バイト、`sizeBytes = null` と `sizeBytes = -1`（`it.each`）

### 入力

- `upload(request)`

### 期待結果

- `source.open()` が 2 回（数える 1 回 + 送信 1 回）、数えたストリームは閉じられる
- `putter.put` の第 3 引数が `200000`、送信されたバイト列が元データと一致
- `Success(attempts = 1)`

## UT-S3UP-005 長さを数える途中でファイルが消えていれば FILE_NOT_FOUND

- **ID**: UT-S3UP-005
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

サイズ不明のときの先読みで `FileNotFoundException` になる場合を確認する。

### 前提条件

- `sizeBytes = null`、`source.open()` が `FileNotFoundException("gone")` を投げる

### 入力

- `upload(request)`

### 期待結果

- `Failure(FILE_NOT_FOUND, message = "gone", attempts = 0)`
- `credentials.current()`・`putter.put` が呼ばれない

## UT-S3UP-006 試行の中でファイルが消えていれば再試行せず FILE_NOT_FOUND

- **ID**: UT-S3UP-006
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

`source.open()` が `FileNotFoundException` のとき、再試行せずに終えることを確認する。

### 前提条件

- `sizeBytes = 10`。A: 1 回目から `FileNotFoundException`。B: 1 回目は `IOException` で失敗し、2 回目の `open()` が `FileNotFoundException`

### 入力

- `upload(request)`

### 期待結果

- A: `Failure(FILE_NOT_FOUND, attempts = 1)`、`sleep` なし
- B: `Failure(FILE_NOT_FOUND, attempts = 2)`、`sleep` は 1 回（1 秒）

## UT-S3UP-007 試行のたびにストリームを開き直す

- **ID**: UT-S3UP-007
- **観点**: 繰り返し処理
- **実行手段**: junit
- **理由**: -

### 概要

送信済みのストリームは再送できないため、再試行ごとに新しいストリームを使うことを確認する。

### 前提条件

- `putter` は 1 回目が `IOException`（本体を途中まで読む）、2 回目が成功

### 入力

- `upload(request)`

### 期待結果

- `source.open()` が 2 回、2 回目に送信されたバイト列が先頭から全体と一致（1 回目の読み残しの影響なし）
- `Success(attempts = 2)`、`sleep` は 1 回（1000 ms）

## UT-S3UP-008 通信エラーは 4 回試行して UPLOAD_NETWORK_ERROR

- **ID**: UT-S3UP-008
- **観点**: 繰り返し処理
- **実行手段**: junit
- **理由**: -

### 概要

再試行の上限（4 回）と待ち時間の列を確認する。

### 前提条件

- `putter` が 4 回とも `IOException("connection reset")`

### 入力

- `upload(request)`

### 期待結果

- `Failure(UPLOAD_NETWORK_ERROR, message に "IOException" と "connection reset" を含む, attempts = 4)`
- `putter.put` が 4 回、`sleep` が 3 回で `[1000ms, 2000ms, 4000ms]`（4 回目の後は待たない）

## UT-S3UP-009 サーバーエラー・スロットリングは 4 回試行して UPLOAD_SERVER_ERROR

- **ID**: UT-S3UP-009
- **観点**: 繰り返し処理
- **実行手段**: junit
- **理由**: -

### 概要

503 `SlowDown`・500・429 が再試行対象であることを確認する。

### 前提条件

- `putter` が 4 回とも次の例外（`it.each`）: `(SlowDown, 503)` / `(InternalError, 500)` / `(null, 429)`

### 入力

- `upload(request)`

### 期待結果

- すべて `Failure(UPLOAD_SERVER_ERROR, attempts = 4)`、`put` 4 回、`sleep` 3 回

## UT-S3UP-010 途中で成功すれば成功回数が attempts になる

- **ID**: UT-S3UP-010
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

失敗 0・1・2・3 回のあとに成功する場合の `attempts` を確認する。

### 前提条件

- `putter` が 0〜3 回 `IOException` のあと成功（`it.each`）

### 入力

- `upload(request)`

### 期待結果

- `Success(attempts = 1 / 2 / 3 / 4)`
- `sleep` の回数が 0 / 1 / 2 / 3

## UT-S3UP-011 403 は再試行せず UPLOAD_FORBIDDEN

- **ID**: UT-S3UP-011
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

IAM ポリシー・ベースフォルダ不一致が、即失敗になることを確認する。

### 前提条件

- `putter` が `(AccessDenied, 403)` を投げる

### 入力

- `upload(request)`

### 期待結果

- `Failure(UPLOAD_FORBIDDEN, attempts = 1)`
- `put` は 1 回、`sleep` なし、`invalidate()` なし

## UT-S3UP-012 バケットなし・リージョン違いは再試行せず UPLOAD_BUCKET_ERROR

- **ID**: UT-S3UP-012
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`NoSuchBucket`、`301`、`AuthorizationHeaderMalformed`（400）が即失敗になることを確認する。

### 前提条件

- `putter` が上記の例外を投げる（`it.each`）

### 入力

- `upload(request)`

### 期待結果

- `Failure(UPLOAD_BUCKET_ERROR, attempts = 1)`、`put` は 1 回、`sleep` なし

## UT-S3UP-013 想定外の例外は再試行せず UPLOAD_UNKNOWN_ERROR

- **ID**: UT-S3UP-013
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

分類できない例外が握りつぶされず、1 回で失敗として返ることを確認する。

### 前提条件

- `putter` が `IllegalStateException("boom")` / `ServiceException(code="MalformedXML", 400)` を投げる

### 入力

- `upload(request)`

### 期待結果

- `Failure(UPLOAD_UNKNOWN_ERROR, message = "IllegalStateException: boom" など, attempts = 1)`、`sleep` なし
- 例外は `upload` の外へ送出されない

## UT-S3UP-014 期限切れの認証情報は同じ試行の中で 1 回だけ取り直す

- **ID**: UT-S3UP-014
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

`ExpiredToken` のあと、認証情報を破棄して待たずに再送し、試行回数が増えないことを確認する。

### 前提条件

- `putter`: 1 回目 `(ExpiredToken, 400)`、2 回目成功

### 入力

- `upload(request)`

### 期待結果

- `Success(attempts = 1)`
- `credentials.invalidate()` が 1 回、`credentials.current()` が 2 回、`put` が 2 回、`sleep` は呼ばれない
- WARN ログが 1 件（`refreshing once`）。メッセージにコード名を含む

## UT-S3UP-015 期限切れが同じ試行の中で 2 回続けば CREDENTIALS_ERROR

- **ID**: UT-S3UP-015
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

取り直しは 1 回だけで、無限に繰り返さないことを確認する。

### 前提条件

- `putter` が常に `(ExpiredToken, 400)` を投げる

### 入力

- `upload(request)`

### 期待結果

- `Failure(CREDENTIALS_ERROR, attempts = 1)`
- `invalidate()` は 1 回、`put` は 2 回、`sleep` なし

## UT-S3UP-016 期限切れの取り直しは試行が進むたびに 1 回ずつ使える

- **ID**: UT-S3UP-016
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### 概要

「同じ試行で 1 回」の記録が、再試行（待ちを挟んだ次の試行）で解除されることを確認する。

### 前提条件

- `putter`: 1 回目 `IOException`、2 回目 `(ExpiredToken, 400)`、3 回目成功

### 入力

- `upload(request)`

### 期待結果

- `Success(attempts = 2)`（期限切れの取り直しは 2 回目の試行の中で行われ、回数は増えない）
- `sleep` は 1 回（1 秒）、`invalidate()` は 1 回、`put` は 3 回

## UT-S3UP-017 Cognito の一時的な失敗は再試行し、使い切れば CREDENTIALS_ERROR

- **ID**: UT-S3UP-017
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`credentials.current()` が `CredentialsException(transient = true)` を投げ続ける場合を確認する。

### 前提条件

- `credentials.current()` が常に `CredentialsException(true, "throttled")`

### 入力

- `upload(request)`

### 期待結果

- `Failure(CREDENTIALS_ERROR, attempts = 4)`
- `sleep` が 3 回（1 秒・2 秒・4 秒）、`put` は 1 回も呼ばれない
- 一度でも成功すれば（3 回目で成功）`Success(attempts = 3)`

## UT-S3UP-018 Cognito の拒否は再試行せず CREDENTIALS_ERROR

- **ID**: UT-S3UP-018
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

ID プールの誤り・ゲスト無効・設定不足（非一時的）が即失敗になることを確認する。

### 前提条件

- `credentials.current()` が `CredentialsException(false, "refused")`

### 入力

- `upload(request)`

### 期待結果

- `Failure(CREDENTIALS_ERROR, attempts = 1)`、`sleep` なし、`put` なし

## UT-S3UP-019 認証情報の取得は試行ごとに送信の前に行う

- **ID**: UT-S3UP-019
- **観点**: 繰り返し処理
- **実行手段**: junit
- **理由**: -

### 概要

呼び出し順（`current()` → `open()` → `put`）を試行ごとに確認する。

### 前提条件

- `putter`: 2 回失敗（`IOException`）、3 回目成功。全フェイクが呼び出し順を共通のリストに記録する

### 入力

- `upload(request)`

### 期待結果

- 記録が `current, open, put, sleep, current, open, put, sleep, current, open, put` の順

## UT-S3UP-020 ストリームは成功・失敗にかかわらず閉じる

- **ID**: UT-S3UP-020
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

リソースリークがないことを確認する。

### 前提条件

- A: 成功。B: `IOException` ×4 の失敗。C: サイズ不明（先読みのストリームも対象）

### 入力

- `upload(request)`

### 期待結果

- 開いたすべてのストリームが `close` されている（先読み用を含む）

## UT-S3UP-021 キャンセルは握りつぶさず、再試行・失敗への変換もしない

- **ID**: UT-S3UP-021
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

`CancellationException` が `Failure` に化けないこと、待機中のキャンセルが止まることを確認する。

### 前提条件

- A: `putter` が `CancellationException` を投げる。B: `sleep` で待機中にジョブをキャンセルする

### 入力

- `upload(request)`

### 期待結果

- A・B とも `CancellationException` が呼び出し元へ送出される
- A: `put` は 1 回だけ。`sleep` なし。`Failure` は返らない

## UT-S3UP-022 失敗メッセージは例外名とメッセージだけで、認証情報を含まない

- **ID**: UT-S3UP-022
- **観点**: センシティブデータ
- **実行手段**: junit
- **理由**: -

### 概要

`photo_record.error_message` に入る `message` と、WARN ログの内容を確認する。

### 前提条件

- `CredentialSource` のフェイクが `AKIATEST` / `SECRET-TEST` / `TOKEN-TEST` を持つ。`putter` は `IOException("connection reset")` を投げる

### 入力

- `upload(request)`、ログを `Sink` に集める

### 期待結果

- `Failure.message == "IOException: connection reset"`
- 全ログ行・`message` に目印の文字列が含まれない
- 再試行時の WARN ログに試行番号・待ち時間・エラーコード（`UPLOAD_NETWORK_ERROR`）が含まれる

## UT-S3UP-023 同じインスタンスで続けて呼んでも状態を持ち越さない

- **ID**: UT-S3UP-023
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

1 回目の失敗（試行回数・期限切れ取り直しの記録）が 2 回目に影響しないことを確認する。

### 前提条件

- 1 回目: `(ExpiredToken, 400)` を 2 回続けて失敗。2 回目: 成功

### 入力

- `upload(request)` を 2 回続けて呼ぶ

### 期待結果

- 1 回目: `Failure(CREDENTIALS_ERROR, 1)`、2 回目: `Success(1)`
