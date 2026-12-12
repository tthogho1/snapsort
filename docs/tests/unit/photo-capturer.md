# 単体テスト仕様書: PhotoCapturer

- 作成日: 2026-12-07
- 対象機能: カメラ撮影（changes/20261207-camera-capture）
- 対象: `camera/PhotoCapturer.kt`（`capture(writeJpeg)`、`CaptureOutcome.Saved` / `Failed`）
- インプット: 詳細設計書 1-6（撮影のシーケンス: フォルダ確認 → 一覧なしの名前決め → 取り消さない作成 → 書き込み → 失敗時の削除 → 結果は必ず 1 回）、3-1（`Dispatchers.IO`・取り消し）、3-3（ログに `captureId`）、3-4（削除してよいのは、作成した撮影の失敗ファイルだけ）、5-2（`E_CAPTURE_FAILED` の範囲）、2-4（PhotoCapturer）

## 更新履歴

| 日付 | 変更内容 | 変更理由 |
|---|---|---|
| 2026-12-12 | UT-CAP-015 を追加（`openOutputStream` の実行中に取り消されても、開いたストリームを閉じ、作ったファイルを消し、`CancellationException` を伝える） | PR #1 のレビュー指摘。`openOutputStream` を NonCancellable のブロック内で外側の変数に代入して開き、`try` の中で開いて `finally` で閉じる実装修正（PhotoCapturer.kt）に合わせて追加 |

## 1. テスト方針

- CameraX に依存しない。JPEG を書く処理は `capture` の引数 `writeJpeg: suspend (OutputStream) -> Unit` として渡されるため、テストではフェイクのラムダに置き換える。JUnit 5 + Robolectric（`Uri.parse` のため）+ MockK + kotlinx-coroutines-test（`runTest` / `runBlocking`）で JVM 上で実行する（実行手段: junit）。端末は使わない。
- `SettingsRepository`（`current().targetFolderUri`）・`SafFolderAccess`・`CaptureFileNamer`・`OutputStream` は MockK で差し替える。`AppLogger` は実物に、記録用の `Sink` を渡して、出力された行（レベル・本文）を検証する。
- `Dispatchers.IO` は本物のまま使う（`withContext(NonCancellable + Dispatchers.IO)` の挙動を変えないため）。待ち合わせは `CompletableDeferred` / `CountDownLatch` で行い、固定の `sleep` は使わない。
- 呼び出し順の確認は `coVerifyOrder` / `verifyOrder` を使う。
- 対象外: SAF の実処理・名前決めの詳細（saf-folder-access.md）、名前の書式（capture-file-namer.md）、CameraX での撮影・結果イベントへの変換（snap-camera-view.md、結合・総合）。

## 2. テストデータ方針

- 対象フォルダ: `content://example/tree/primary%3APictures`（`settings.current().targetFolderUri`）。
- 作成されるファイル: `CreatedFile(uri = content://example/doc/1, displayName = "SNAP_20261207_140509.jpg")`。`namer.baseName()` は `"SNAP_20261207_140509"` を返す。
- 権限: 既定は `saf.hasPersistedWritePermission(tree) = true`。`saf.openOutputStream(uri)` は MockK の `OutputStream`（`close` の呼び出しを記録）。`saf.delete(uri)` は既定 `true`。
- `writeJpeg` の既定は何もしないラムダ（成功）。
- テストごとにモックを新規に作る。

## 3. テストケース

## UT-CAP-001 撮影に成功すると Saved にファイル名を入れて返す

- **ID**: UT-CAP-001
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

フォルダ確認 → 作成 → ストリームを開く → 書き込み → 閉じる、の順に呼ばれ、作ったファイルの名前で `Saved` になることを確認する。

### 前提条件

- 標準のテストデータ。`writeJpeg` は渡されたストリームを記録する

### 入力

- `capturer.capture(writeJpeg)`

### 期待結果

- 戻り値が `CaptureOutcome.Saved("SNAP_20261207_140509.jpg")`
- `saf.createUniqueFile(Uri.parse(フォルダ), "SNAP_20261207_140509", "jpg", "image/jpeg")` が 1 回呼ばれる
- `saf.openOutputStream(created.uri)` の戻り値が `writeJpeg` にそのまま渡される
- 呼び出し順は `hasPersistedWritePermission` → `createUniqueFile` → `openOutputStream` → `writeJpeg` → `close`
- `saf.delete` は呼ばれない

## UT-CAP-002 対象フォルダが未設定なら E_FOLDER_NOT_SET

- **ID**: UT-CAP-002
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`targetFolderUri == null` のとき、何も作らず失敗にすることを確認する。

### 前提条件

- `settings.current().targetFolderUri` が `null`

### 入力

- `capturer.capture(writeJpeg)`

### 期待結果

- 戻り値が `Failed(E_FOLDER_NOT_SET)`（例外は送出されない）
- `saf` のメソッド（`hasPersistedWritePermission` / `createUniqueFile` / `openOutputStream` / `delete`）が 1 つも呼ばれない
- `writeJpeg` が呼ばれない
- WARN ログが 1 行（本文に `no target folder`、`code=E_FOLDER_NOT_SET`）

## UT-CAP-003 書き込み権限がなければ FOLDER_PERMISSION_LOST

- **ID**: UT-CAP-003
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

読み取りだけの権限、または権限なしのとき、ファイルを作らずに失敗にすることを確認する。

### 前提条件

- `saf.hasPersistedWritePermission(tree) = false`

### 入力

- `capturer.capture(writeJpeg)`

### 期待結果

- 戻り値が `Failed(FOLDER_PERMISSION_LOST)`
- `saf.createUniqueFile` / `openOutputStream` / `delete` が呼ばれない（まだ何も作っていない）
- `writeJpeg` が呼ばれない
- WARN ログに `code=FOLDER_PERMISSION_LOST`

## UT-CAP-004 createUniqueFile が AppException を投げたらそのコードで失敗にする

- **ID**: UT-CAP-004
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

`AppException` の `errorCode` が `Failed` にそのまま入り、作っていないファイルを消そうとしないことを確認する。

### 前提条件

- `saf.createUniqueFile` が `AppException(E_CAPTURE_FAILED, "no free file name")` を投げる
- 別ケースで `AppException(FOLDER_PERMISSION_LOST, "folder not writable")` を投げる（`it.each`）

### 入力

- `capturer.capture(writeJpeg)`

### 期待結果

- 戻り値が `Failed(E_CAPTURE_FAILED)` / `Failed(FOLDER_PERMISSION_LOST)`
- `saf.openOutputStream` / `saf.delete` が呼ばれない（作成に失敗したので消す対象がない）
- `writeJpeg` が呼ばれない
- WARN ログにそのコード

## UT-CAP-005 openOutputStream が失敗したら作ったファイルを消して E_CAPTURE_FAILED

- **ID**: UT-CAP-005
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

ファイル作成後・書き込み前の失敗でも、空のファイルが残らないことを確認する。

### 前提条件

- `saf.openOutputStream` が `FileNotFoundException("cannot open")` を投げる

### 入力

- `capturer.capture(writeJpeg)`

### 期待結果

- 戻り値が `Failed(E_CAPTURE_FAILED)`
- `saf.delete(created.uri)` が 1 回呼ばれる
- `writeJpeg` が呼ばれない
- ERROR ログに `code=E_CAPTURE_FAILED`（例外付き）

## UT-CAP-006 writeJpeg が失敗したらストリームを閉じ、作ったファイルを消す

- **ID**: UT-CAP-006
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

CameraX の保存失敗に相当する例外で、空（または途中まで）のファイルが残らないことを確認する。

### 前提条件

- `writeJpeg` が例外を投げる（`IOException("disk full")`、`IllegalStateException("camera closed")` の 2 種。`it.each`）

### 入力

- `capturer.capture(writeJpeg)`

### 期待結果

- 戻り値が `Failed(E_CAPTURE_FAILED)`（例外は送出されない）
- `out.close()` が 1 回呼ばれる（成功時と同様に閉じる）
- `saf.delete(created.uri)` が 1 回呼ばれる
- `close` は `delete` より前に呼ばれる
- ERROR ログに `code=E_CAPTURE_FAILED`

## UT-CAP-007 writeJpeg が AppException を投げたらそのコードを返し、ファイルを消す

- **ID**: UT-CAP-007
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`AppException` と一般の例外で、返すコードが変わる分岐を確認する。

### 前提条件

- `writeJpeg` が `AppException(FOLDER_PERMISSION_LOST, "revoked")` を投げる

### 入力

- `capturer.capture(writeJpeg)`

### 期待結果

- 戻り値が `Failed(FOLDER_PERMISSION_LOST)`
- `saf.delete(created.uri)` が呼ばれる
- WARN ログ（ERROR ではない）に `code=FOLDER_PERMISSION_LOST`

## UT-CAP-008 想定外の例外は E_CAPTURE_FAILED にして投げ直さない

- **ID**: UT-CAP-008
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

どの段階の想定外の例外（実行時例外）でも、アプリを落とさず `Failed(E_CAPTURE_FAILED)` になることを確認する。

### 前提条件

- 次の各場合（`it.each`）
  - `settings.current()` が `IllegalStateException` を投げる（ファイル作成前）
  - `saf.hasPersistedWritePermission` が `RuntimeException` を投げる
  - `saf.createUniqueFile` が `IllegalArgumentException` を投げる
  - `out.close()` が `IOException` を投げる（`writeJpeg` は成功）

### 入力

- `capturer.capture(writeJpeg)`

### 期待結果

- すべて `Failed(E_CAPTURE_FAILED)`。例外は呼び出し元に出ない
- ファイル作成前の失敗（先頭 3 件）では `saf.delete` が呼ばれない
- `close` が失敗した場合は作成済みなので `saf.delete(created.uri)` が呼ばれる（`Saved` にはならない）
- ERROR ログが出る

## UT-CAP-009 取り消されたら作ったファイルを消して CancellationException を再送出する

- **ID**: UT-CAP-009
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

書き込みの途中で呼び出し側のジョブが取り消されたとき、`Failed` を返さず、取り消しを伝え、空のファイルを消すことを確認する。

### 前提条件

- `writeJpeg` が `CompletableDeferred` で止まる（開始したことを別の `CompletableDeferred` で通知する）
- `val job = launch { capturer.capture(writeJpeg) }`

### 入力

- `writeJpeg` の開始を待ってから `job.cancel()`、`job.join()`

### 期待結果

- ジョブが取り消し状態で終わる（`job.isCancelled`）。`Failed` / `Saved` は返らない（`CancellationException` が伝わる）
- `out.close()` が 1 回呼ばれる
- `saf.delete(created.uri)` が 1 回呼ばれる（取り消し中でも削除が実行される）

## UT-CAP-010 ファイル作成の最中に取り消されても、作成は取り消されず、作られたファイルが消える

- **ID**: UT-CAP-010
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

`createUniqueFile` の実行中に画面が破棄されても、作成処理は中断されず、完了した後で空のファイルが消えることを確認する（取り消さない作成。詳細設計 1-6）。

### 前提条件

- `saf.createUniqueFile` が `CountDownLatch` で止まり、解放されると `CreatedFile` を返す（開始を通知する）
- `val job = launch { capturer.capture(writeJpeg) }`

### 入力

- `createUniqueFile` の開始を待つ → `job.cancel()` → ラッチを解放 → `job.join()`

### 期待結果

- `createUniqueFile` が最後まで実行される（`CancellationException` で中断されない）
- ジョブは取り消し状態で終わる
- `saf.openOutputStream` が呼ばれない（作成後に取り消しを確認して止まる）
- `writeJpeg` が呼ばれない
- `saf.delete(created.uri)` が 1 回呼ばれる

## UT-CAP-011 削除に失敗したらログを残し、元の失敗を返す

- **ID**: UT-CAP-011
- **観点**: ログの正確性
- **実行手段**: junit
- **理由**: -

### 概要

`saf.delete` が `false` のとき、警告ログを出しつつ、結果は元の失敗のままであることを確認する。成功時（`true`）にはこの警告が出ないことも合わせて確認する。

### 前提条件

- `writeJpeg` が例外を投げる。`saf.delete` が `false`（別ケースで `true`）

### 入力

- `capturer.capture(writeJpeg)`

### 期待結果

- `false` のとき: 戻り値は `Failed(E_CAPTURE_FAILED)`。WARN ログに `could not remove SNAP_20261207_140509.jpg of a failed capture` と `code=E_CAPTURE_FAILED`
- `true` のとき: 上記の WARN ログが出ない
- どちらの場合も例外は出ない

## UT-CAP-012 取り消し時の削除失敗でも CancellationException が優先して伝わる

- **ID**: UT-CAP-012
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

取り消し中に `saf.delete` が `false` でも、取り消しが握りつぶされず、警告ログが出ることを確認する。

### 前提条件

- UT-CAP-009 と同じ構成。`saf.delete` が `false`

### 入力

- `job.cancel()` → `job.join()`

### 期待結果

- ジョブは取り消し状態で終わる
- WARN ログ（`could not remove …`）が 1 行

## UT-CAP-013 ログの各行に同じ captureId が付き、撮影ごとに変わる

- **ID**: UT-CAP-013
- **観点**: ログの正確性
- **実行手段**: junit
- **理由**: -

### 概要

1 回の撮影のログ（成功・警告・エラー）が `[cap=…]` で束ねられ、別の撮影とは区別できることを確認する。

### 前提条件

- 記録用 `Sink` の `AppLogger`。`Clock` は固定

### 入力

- 成功する撮影を 2 回、失敗する撮影を 1 回（`capture` を 3 回、順に呼ぶ）

### 期待結果

- 各撮影のログ行に `[cap=<8 文字>]` が含まれる（`AppLogger` の表示桁数）
- 同じ撮影の行（例: 失敗の WARN と削除失敗の WARN）の `cap=` の値は同一
- 3 回の撮影の `cap=` の値はすべて異なる
- 成功時は INFO ログ `saved SNAP_20261207_140509.jpg`（`cap=` 付き）
- ログにフォルダの URI や画像データが含まれない（本文に `content://` を含まない）

## UT-CAP-014 失敗の後でも次の撮影が成功する

- **ID**: UT-CAP-014
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

`capture` が状態を持たず、前回の失敗（作成済みのファイル・ストリーム）が次回に影響しないことを確認する。

### 前提条件

- 1 回目は `writeJpeg` が例外、2 回目は成功。`createUniqueFile` は 1 回目 `doc/1`、2 回目 `doc/2` を返す

### 入力

- `capture` を 2 回順に呼ぶ

### 期待結果

- 1 回目: `Failed(E_CAPTURE_FAILED)`、`delete(doc/1)` が呼ばれる
- 2 回目: `Saved(...)`、`delete(doc/2)` は呼ばれない
- 同じ `PhotoCapturer` のインスタンスで両方が実行できる

## ストリームを開く最中の取り消し（PR #1 レビュー指摘、2026-12-12 追加）

## UT-CAP-015 openOutputStream の最中に取り消されても、開いたストリームを閉じ、作ったファイルを消す

- **ID**: UT-CAP-015
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

`openOutputStream` は取り消されないブロック（NonCancellable）の中で、外側の変数に代入して開く。呼び出し側が取り消されても、開いたストリームの参照が失われず、`finally` で（NonCancellable + IO で）必ず 1 回閉じられることを確認する。あわせて、作ったファイルが削除され、`CancellationException` が伝わり（`Failed` にならない）、取り消し後に `writeJpeg` が呼ばれないことを確認する（UT-CAP-010 の「作成の最中」、UT-CAP-009 の「書き込みの最中」の間の段階）。

### 前提条件

- `saf.openOutputStream` が `CountDownLatch` で止まり、解放されると `out`（MockK の `OutputStream`）を返す（呼び出しの開始を `CompletableDeferred` で通知する）。UT-CAP-010 と同じ方法
- `saf.createUniqueFile` は標準のテストデータ（`doc/1`）を即座に返す。`saf.delete` は `true`
- `val job = launch { capturer.capture(writeJpeg) }`

### 入力

- `openOutputStream` の開始を待つ → `job.cancel()` → ラッチを解放 → `job.join()`

### 期待結果

- `openOutputStream` が最後まで実行される（`CancellationException` で中断されない）
- ジョブは取り消し状態で終わる（`job.isCancelled`）。`Failed` / `Saved` は返らず、`CancellationException` が伝わる
- `out.close()` が 1 回呼ばれる（開いたストリームを閉じ忘れず、二重に閉じない）
- `saf.delete(created.uri)` が 1 回呼ばれる
- `close` は `delete` より前に呼ばれる
- `writeJpeg` が呼ばれない（開いた後に取り消しを確認して止まる）
- `Saved` のログ（`saved …`）が出ない
