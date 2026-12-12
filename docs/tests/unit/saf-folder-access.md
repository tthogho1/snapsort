# 単体テスト仕様書: SafFolderAccess

- 作成日: 2026-12-07
- 対象機能: カメラ撮影（changes/20261207-camera-capture）。既存の `hasPersistedPermission` / `listChildren` / `openInputStream`（設定と一括処理・送信）も、仕様書がなかったため合わせて起こす
- 対象: `pipeline/SafFolderAccess.kt`（`hasPersistedPermission`、`hasPersistedWritePermission`、`listChildren`、`openInputStream`、`createUniqueFile`、`openOutputStream`、`delete`、`CreatedFile`、`ScannedFile`）
- インプット: 詳細設計書 2-4（SafFolderAccess）、6-4（SAF の使い方）、1-6（撮影の名前決め: 一覧せず、希望の名前で作成。プロバイダーが別名にしたら消して `_1`, `_2`…、最大 `MAX_NAME_ATTEMPTS`=100）、3-4（削除してよいのは撮影に失敗した空ファイルだけ）、5-1（MAX_NAME_ATTEMPTS）、5-2（FOLDER_PERMISSION_LOST・E_CAPTURE_FAILED）

## 1. テスト方針

- `ContentResolver` は MockK、`DocumentsContract` の静的メソッド（`getTreeDocumentId` / `buildDocumentUriUsingTree` / `buildChildDocumentsUriUsingTree` / `createDocument` / `deleteDocument`）は `mockkStatic(DocumentsContract::class)` で差し替える。`Uri` は Robolectric の `Uri.parse`。JUnit 5 + Robolectric + MockK で JVM 上で実行する（実行手段: junit）。端末は使わない。
- `Cursor` は MockK（`moveToNext` / `moveToFirst` / `getString` / `isNull` / `getLong` / `close`）か `MatrixCursor` を使う。`MatrixCursor` が使えるなら優先する。
- 実際のプロバイダー（`ExternalStorageProvider` など）の同名時の動作（`name (1).jpg` への改名）は、`createDocument` が返す URI と `displayName` の問い合わせ結果の組み合わせとして再現する。実機のプロバイダー差異は android-instrumented・総合で確認する。
- 対象外: 実際のフォルダへの I/O、プロバイダーごとの違い、対象 MIME の絞り込み（folder-scanner.md）、撮影の全体の流れ（photo-capturer.md）。

## 2. テストデータ方針

- ツリー URI: `content://example/tree/primary%3APictures`。ツリーのドキュメント ID: `primary:Pictures`。フォルダのドキュメント URI: `content://example/tree/.../document/primary%3APictures`（`buildDocumentUriUsingTree` の戻り値をモックで固定）。
- 撮影のファイル: `baseName = "SNAP_20261207_140509"`、`extension = "jpg"`、`mimeType = "image/jpeg"`。希望の名前は `SNAP_20261207_140509.jpg`、2 回目以降は `SNAP_20261207_140509_1.jpg`…。
- `createDocument` が返す URI: 試行ごとに `content://example/doc/<n>`。プロバイダーが別名にした場合の表示名: `SNAP_20261207_140509 (1).jpg`。
- テストごとにモックを新規に作り、`@AfterEach` で `unmockkAll()` する。

## 3. テストケース

### 3-1. 権限の確認

## UT-SAF-001 hasPersistedPermission は読み取り権限のある同じ URI のときだけ true

- **ID**: UT-SAF-001
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`persistedUriPermissions` のうち、URI が一致し、読み取り権限があるものだけが対象になることを確認する。

### 前提条件

- `resolver.persistedUriPermissions` を次の各場合に設定する（`it.each`）

### 入力

- 一致する URI・読み取りあり / 一致する URI・書き込みだけ / 別の URI・読み取りあり / 空のリスト / 複数のうち 2 件目だけ一致

### 期待結果

- true / false / false / false / true

## UT-SAF-002 hasPersistedWritePermission は書き込み権限のある同じ URI のときだけ true

- **ID**: UT-SAF-002
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

撮影の保存に必要な書き込み権限の判定を確認する（読み取りだけでは false）。

### 前提条件

- `resolver.persistedUriPermissions` を次の各場合に設定する（`it.each`）

### 入力

- 一致・書き込みあり（読み取りなし） / 一致・読み取りだけ / 一致・読み書き両方 / 別の URI・書き込みあり / 空のリスト / 複数のうち 2 件目だけ一致

### 期待結果

- true / false / true / false / false / true

### 3-2. 一覧と読み取り（既存機能）

## UT-SAF-003 listChildren は直下のファイルを ScannedFile に変換する

- **ID**: UT-SAF-003
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

列の値が `ScannedFile` に対応づけられ、サブフォルダが除外されることを確認する。

### 前提条件

- `resolver.query(children, COLUMNS, null, null, null)` が 3 行のカーソルを返す: 画像 `a.jpg`（id `d1`、`image/jpeg`、size 1234、modified 1700000000000）、サブフォルダ（MIME `vnd.android.document/directory`）、`b.png`（id `d2`）

### 入力

- `saf.listChildren(tree)`

### 期待結果

- 2 件（`a.jpg`, `b.png`）。サブフォルダは含まれない
- `documentUri` は `buildDocumentUriUsingTree(tree, documentId)` の戻り値
- 問い合わせは `buildChildDocumentsUriUsingTree(tree, getTreeDocumentId(tree))` の URI に対して 1 回
- カーソルが閉じられる（`close` が呼ばれる）

## UT-SAF-004 listChildren は欠けた列を既定値で補う

- **ID**: UT-SAF-004
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### 概要

プロバイダーが値を返さない列の扱いを確認する（サイズ不明は U-04）。

### 前提条件

- カーソルの各行を次のとおり設定する: MIME が null の行 / ID が null の行 / 表示名が null の行（id `d3`）/ SIZE が null の行 / LAST_MODIFIED が null の行

### 入力

- `saf.listChildren(tree)`

### 期待結果

- MIME が null の行・ID が null の行は一覧に入らない
- 表示名が null の行は `displayName = "d3"`（ドキュメント ID）
- SIZE が null の行は `sizeBytes = null`（0 にしない）
- LAST_MODIFIED が null の行は `lastModified = 0`

## UT-SAF-005 listChildren は 0 件のフォルダで空のリスト

- **ID**: UT-SAF-005
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

行がないカーソルで例外にならないことを確認する。

### 前提条件

- 行 0 件のカーソル

### 入力

- `saf.listChildren(tree)`

### 期待結果

- 空のリスト。カーソルは閉じられる

## UT-SAF-006 listChildren は読み取れないフォルダで FOLDER_PERMISSION_LOST

- **ID**: UT-SAF-006
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

権限の取り消し・フォルダの消失・一覧できない場合を、すべて `FOLDER_PERMISSION_LOST` にすることを確認する。

### 前提条件

- `resolver.query` が次を返す／投げる（`it.each`）: `SecurityException` / `IllegalArgumentException` / `null`

### 入力

- `saf.listChildren(tree)`

### 期待結果

- いずれも `AppException`（`errorCode == FOLDER_PERMISSION_LOST`）。メッセージはそれぞれ `folder permission revoked` / `folder not found` / `folder cannot be listed`
- 例外の場合、原因（`cause`）に元の例外が入る

## UT-SAF-007 openInputStream は開けたストリームを返し、開けなければ FileNotFoundException

- **ID**: UT-SAF-007
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### 概要

`resolver.openInputStream` が null のときの扱いを確認する。

### 前提条件

- `resolver.openInputStream(uri)` が `InputStream` / `null` を返す（`it.each`）

### 入力

- `saf.openInputStream(uri)`

### 期待結果

- ストリームがそのまま返る / `FileNotFoundException`（メッセージに URI を含む）

### 3-3. 撮影用ファイルの作成（createUniqueFile）

## UT-SAF-008 createUniqueFile は希望の名前で作成し、一覧しない

- **ID**: UT-SAF-008
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

同名がなければ 1 回の作成で終わり、フォルダの一覧（`listChildren` 相当の `query`）を行わないことを確認する。

### 前提条件

- `DocumentsContract.createDocument(resolver, folderUri, "image/jpeg", "SNAP_20261207_140509.jpg")` が `doc/1` を返す
- `resolver.query(doc/1, [DISPLAY_NAME], …)` が `SNAP_20261207_140509.jpg` を返すカーソル

### 入力

- `saf.createUniqueFile(tree, "SNAP_20261207_140509", "jpg", "image/jpeg")`

### 期待結果

- `CreatedFile(doc/1, "SNAP_20261207_140509.jpg")`
- `createDocument` が 1 回、親は `buildDocumentUriUsingTree(tree, getTreeDocumentId(tree))`
- 子の一覧（`buildChildDocumentsUriUsingTree` の URI への `query`）が呼ばれない
- `deleteDocument` が呼ばれない
- 表示名を調べたカーソルが閉じられる

## UT-SAF-009 プロバイダーが別名にしたらそのファイルを消して _1 で作り直す

- **ID**: UT-SAF-009
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

同名のファイルがあってプロバイダーが `SNAP_… (1).jpg` に改名した場合、そのファイルを削除して次の名前を試すことを確認する。

### 前提条件

- 1 回目: `createDocument(…, "SNAP_20261207_140509.jpg")` → `doc/1`、表示名 `SNAP_20261207_140509 (1).jpg`
- 2 回目: `createDocument(…, "SNAP_20261207_140509_1.jpg")` → `doc/2`、表示名 `SNAP_20261207_140509_1.jpg`
- `deleteDocument(resolver, doc/1)` → true

### 入力

- `saf.createUniqueFile(tree, "SNAP_20261207_140509", "jpg", "image/jpeg")`

### 期待結果

- `CreatedFile(doc/2, "SNAP_20261207_140509_1.jpg")`
- `createDocument` が 2 回（名前は上記の順）。`deleteDocument` が `doc/1` に対して 1 回、`doc/2` には呼ばれない
- 呼び出し順は 作成(1) → 削除(doc/1) → 作成(2)

## UT-SAF-010 続けて名前が取られていれば _2, _3… と進む

- **ID**: UT-SAF-010
- **観点**: 繰り返し処理
- **実行手段**: junit
- **理由**: -

### 概要

2 回続けて別名にされた場合の、連番の進み方と、改名されたファイルが毎回削除されることを確認する。

### 前提条件

- 試行 1・2 は別名にされる（`doc/1`, `doc/2`）、試行 3（`_2`）で希望どおりの名前（`doc/3`）

### 入力

- `saf.createUniqueFile(tree, base, "jpg", "image/jpeg")`

### 期待結果

- `CreatedFile(doc/3, "SNAP_20261207_140509_2.jpg")`
- `createDocument` の希望の名前が `base.jpg`、`base_1.jpg`、`base_2.jpg` の順
- `deleteDocument` が `doc/1`、`doc/2` に 1 回ずつ（`doc/3` には呼ばれない）

## UT-SAF-011 最大 100 回までで諦めて E_CAPTURE_FAILED

- **ID**: UT-SAF-011
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

試行回数の上限（`MAX_NAME_ATTEMPTS = 100`）と、その境界（100 回目に成功する場合／100 回すべて別名の場合）を確認する。

### 前提条件

- 場合 A: 試行 1〜99 は別名、試行 100 回目（`_99`）で希望どおり
- 場合 B: 100 回すべて別名にされる

### 入力

- `saf.createUniqueFile(tree, base, "jpg", "image/jpeg")`

### 期待結果

- 場合 A: `CreatedFile(.., "SNAP_20261207_140509_99.jpg")`。`createDocument` は 100 回、`deleteDocument` は 99 回
- 場合 B: `AppException(E_CAPTURE_FAILED)`（メッセージに `no free file name`）。`createDocument` は 100 回（101 回目はない）、`deleteDocument` は 100 回（最後の別名のファイルも残さない）

## UT-SAF-012 表示名が取得できなければ希望の名前で成功とみなす

- **ID**: UT-SAF-012
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### 概要

表示名の問い合わせが null・空のカーソル・値が null のいずれでも、希望の名前を採用し、削除しないことを確認する。

### 前提条件

- `resolver.query(doc/1, [DISPLAY_NAME], …)` が次のとおり（`it.each`）: `null` / 0 行のカーソル（`moveToFirst = false`）/ 1 行だが `getString(0) = null`

### 入力

- `saf.createUniqueFile(tree, base, "jpg", "image/jpeg")`

### 期待結果

- 3 つとも `CreatedFile(doc/1, "SNAP_20261207_140509.jpg")`
- `deleteDocument` が呼ばれない。`createDocument` は 1 回

## UT-SAF-013 プロバイダーがファイルを作らなければ E_CAPTURE_FAILED

- **ID**: UT-SAF-013
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

`createDocument` が null を返したとき、他の名前を試さず失敗にすることを確認する。

### 前提条件

- `createDocument` が null を返す

### 入力

- `saf.createUniqueFile(tree, base, "jpg", "image/jpeg")`

### 期待結果

- `AppException(E_CAPTURE_FAILED)`（メッセージ `provider created no file`）
- `createDocument` は 1 回だけ。`deleteDocument` は呼ばれない

## UT-SAF-014 書き込めない・見つからないフォルダは FOLDER_PERMISSION_LOST

- **ID**: UT-SAF-014
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

`createDocument` の `SecurityException` / `FileNotFoundException` が、原因付きの `FOLDER_PERMISSION_LOST` になることを確認する。2 回目以降の試行で投げられた場合も同じであることを確認する。

### 前提条件

- 場合: 1 回目の `createDocument` が `SecurityException` / 1 回目が `FileNotFoundException` / 1 回目は別名にされ、2 回目が `SecurityException`（`it.each`）

### 入力

- `saf.createUniqueFile(tree, base, "jpg", "image/jpeg")`

### 期待結果

- いずれも `AppException(errorCode == FOLDER_PERMISSION_LOST)`。`cause` に元の例外（メッセージはそれぞれ `folder not writable` / `folder not found`）
- 3 つ目の場合、1 回目に別名で作ったファイルは `deleteDocument` で削除済み

## UT-SAF-015 別名のファイルの削除に失敗しても次の名前を試す

- **ID**: UT-SAF-015
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`delete` が false を返しても（または例外を吸収して false でも）、処理が止まらず次の名前に進むことを確認する。

### 前提条件

- 試行 1 は別名（`doc/1`）で、`deleteDocument(doc/1)` が `SecurityException` を投げる（`delete` が false を返す）。試行 2 で希望どおり

### 入力

- `saf.createUniqueFile(tree, base, "jpg", "image/jpeg")`

### 期待結果

- `CreatedFile(doc/2, "SNAP_20261207_140509_1.jpg")`（例外が呼び出し元に出ない）

### 3-4. 書き込みと削除

## UT-SAF-016 openOutputStream は書き込みモード "w" で開く

- **ID**: UT-SAF-016
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

追記ではなく上書き（"w"）で開くことと、開けなかったときの扱いを確認する。

### 前提条件

- `resolver.openOutputStream(uri, "w")` が `OutputStream` / `null` を返す（`it.each`）

### 入力

- `saf.openOutputStream(uri)`

### 期待結果

- ストリームがそのまま返る（モードは `"w"`。他のモードで呼ばれない）
- `null` のとき `FileNotFoundException`（メッセージに URI を含む）

## UT-SAF-017 delete は結果を真偽で返し、失敗を例外にしない

- **ID**: UT-SAF-017
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`DocumentsContract.deleteDocument` の結果・例外の扱いを確認する。

### 前提条件

- `deleteDocument` が次を返す／投げる（`it.each`）: `true` / `false` / `FileNotFoundException` / `SecurityException`

### 入力

- `saf.delete(uri)`

### 期待結果

- `true` / `false` / `false` / `false`（例外は出ない）

## UT-SAF-018 delete は想定外の例外を握りつぶさない

- **ID**: UT-SAF-018
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

`FileNotFoundException` と `SecurityException` 以外の例外は呼び出し元（`PhotoCapturer`）に伝わることを確認する（そちらで `E_CAPTURE_FAILED` にする）。

### 前提条件

- `deleteDocument` が `IllegalArgumentException` を投げる

### 入力

- `saf.delete(uri)`

### 期待結果

- `IllegalArgumentException` が送出される
