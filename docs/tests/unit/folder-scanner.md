# 単体テスト仕様書: FolderScanner

- 作成日: 2026-12-06
- 対象機能: 設定と一括処理・送信（changes/20261206-settings-batch-upload）
- 対象: `pipeline/FolderScanner.kt`（`scan`、`select`、`isSupported`、`HEIF_MIN_SDK`）
- インプット: 詳細設計書 2-4（FolderScanner: 直下ファイルを列挙して対象 MIME で絞り込み、`display_name` 順に並べる）、5-1-1（SUPPORTED_MIME: JPEG・PNG、API 28 以上は HEIC・HEIF も）、2-5（ImageLoader の HEIC は API 28 以上）

## 1. テスト方針

- 絞り込みと並べ替えは `select(files, sdkInt)`（`companion` の純粋な関数）で検証する。Android の `Uri` を使わないよう、`ScannedFile` の `documentUri` は Robolectric の `Uri.parse` か、MockK の `mockk<Uri>()` にする。そのため JUnit 5 + Robolectric で JVM 上で実行する（実行手段: junit）。
- `scan(treeUri)` は `SafFolderAccess.listChildren` の呼び出しと `select` への接続だけを確認する。`SafFolderAccess` は MockK で差し替え、`sdkInt` はコンストラクタ引数で注入する（`Build.VERSION.SDK_INT` に依存しない）。
- 直下だけを対象にする（サブフォルダは `listChildren` が除外する。`SafFolderAccess` 側の責務で、android-instrumented で確認する）。ここでは渡された一覧に対する規則だけを見る。
- 対象外: SAF への実クエリ、権限の判定、`UPLOADED` の除外（batch-runner.md）。

## 2. テストデータ方針

- `ScannedFile(documentId, documentUri, displayName, mimeType, sizeBytes, lastModified)` をテスト内で組み立てる。`documentId` はファイルごとに一意（`"doc1"`…）。
- 並べ替えの確認には、`displayName` の違う 3〜5 件を、入力順とは逆・バラバラの順で渡す。
- SDK: 26（minSdk）、27、28（境界）、35。

## 3. テストケース

## UT-SCAN-001 JPEG と PNG は常に対象

- **ID**: UT-SCAN-001
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

最小 SDK（26）でも JPEG・PNG が残ることを確認する。

### 前提条件

- なし

### 入力

- `select([a.jpg(image/jpeg), b.png(image/png)], sdkInt = 26)`

### 期待結果

- 2 件とも残る

## UT-SCAN-002 HEIC・HEIF は API 28 以上だけ対象

- **ID**: UT-SCAN-002
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

27 と 28 の境界を確認する。

### 前提条件

- なし

### 入力

- `image/heic`・`image/heif` の 2 件を、`sdkInt` = 26 / 27 / 28 / 35 で `select`（`it.each`）

### 期待結果

- 26・27: 2 件とも除外（空）
- 28・35: 2 件とも残る
- `FolderScanner.HEIF_MIN_SDK == 28`

## UT-SCAN-003 対象外の MIME は除外する

- **ID**: UT-SCAN-003
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

画像以外・非対応の画像形式が残らないことを確認する。

### 前提条件

- `sdkInt = 35`

### 入力

- `image/gif` / `image/webp` / `image/bmp` / `image/jpg`（非標準の綴り）/ `image/*` / `video/mp4` / `application/pdf` / `text/plain` / `application/octet-stream` / `""`（空）

### 期待結果

- すべて除外（空のリスト）

## UT-SCAN-004 MIME の判定は大文字小文字を区別しない

- **ID**: UT-SCAN-004
- **観点**: 文字コード・特殊文字
- **実行手段**: junit
- **理由**: -

### 概要

プロバイダーが大文字で返す MIME も対象になることを確認する。

### 前提条件

- `sdkInt = 35`

### 入力

- `IMAGE/JPEG` / `Image/Png` / `IMAGE/HEIC` / `image/HEIF`

### 期待結果

- 4 件とも残る
- 返される `ScannedFile` の `mimeType` は入力のまま（変更しない）

## UT-SCAN-005 表示名の順に並べ、同じ名前は元の順を保つ

- **ID**: UT-SCAN-005
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`display_name` の昇順になり、同名のファイルの相対順（安定ソート）が崩れないことを確認する。

### 前提条件

- なし

### 入力

- 表示名が `c.jpg` / `a.jpg` / `b.jpg` の入力
- 表示名 `x.jpg` が 3 件（`documentId` = `d1`, `d2`, `d3`）と `a.jpg` を混ぜた入力

### 期待結果

- `a.jpg, b.jpg, c.jpg`
- 同名の 3 件は `d1, d2, d3` の順のまま

## UT-SCAN-006 文字列の順序は辞書順（大文字が先・数字は文字として比較）

- **ID**: UT-SCAN-006
- **観点**: 文字コード・特殊文字
- **実行手段**: junit
- **理由**: -

### 概要

`sortedBy { displayName }` の標準的な文字列比較であることを確認する（自然順ではない）。

### 前提条件

- なし

### 入力

- `IMG_2.jpg` / `IMG_10.jpg` / `IMG_1.jpg`
- `b.jpg` / `B.jpg` / `a.jpg` / `A.jpg`
- `写真2.jpg` / `あ.jpg` / `a.jpg`

### 期待結果

- `IMG_1.jpg, IMG_10.jpg, IMG_2.jpg`
- `A.jpg, B.jpg, a.jpg, b.jpg`
- `a.jpg, あ.jpg, 写真2.jpg`（コードポイント順）

## UT-SCAN-007 絞り込みと並べ替えを同時に行う

- **ID**: UT-SCAN-007
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### 概要

対象外が混ざった一覧から、対象だけが整列されて残ることを確認する。

### 前提条件

- `sdkInt = 27`

### 入力

- `b.png` / `notes.txt` / `a.heic` / `c.jpg` / `d.gif`

### 期待結果

- `b.png, c.jpg`

## UT-SCAN-008 空の一覧・対象なしの一覧

- **ID**: UT-SCAN-008
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

0 件と、すべて対象外の一覧が空のリストになる（例外にならない）ことを確認する。

### 前提条件

- なし

### 入力

- 空のリスト / `video/mp4` だけの 3 件

### 期待結果

- どちらも空のリスト

## UT-SCAN-009 入力の一覧を変更しない

- **ID**: UT-SCAN-009
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

`select` が元のリストを並べ替えたり削除したりしないことを確認する。

### 前提条件

- 順不同の 3 件のリスト（コピーを保持）

### 入力

- `select(list, 35)` を 2 回

### 期待結果

- 元のリストが呼び出し前と同じ内容・順序
- 2 回の結果が等しい

## UT-SCAN-010 scan は listChildren の結果に select を適用する

- **ID**: UT-SCAN-010
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

`FolderScanner(saf, sdkInt)` の接続を確認する。

### 前提条件

- `saf.listChildren(treeUri)` が、UT-SCAN-007 の入力を返す。`sdkInt = 27`

### 入力

- `scanner.scan(treeUri)`

### 期待結果

- 戻り値が `b.png, c.jpg`
- `saf.listChildren(treeUri)` が同じ `treeUri` で 1 回だけ呼ばれる

## UT-SCAN-011 フォルダの権限エラーはそのまま伝える

- **ID**: UT-SCAN-011
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`listChildren` が `AppException(FOLDER_PERMISSION_LOST)` を投げたとき、握りつぶさず呼び出し元（`BatchRunner`）へ伝えることを確認する。

### 前提条件

- `saf.listChildren` が `AppException(FOLDER_PERMISSION_LOST, "folder not found")` を投げる

### 入力

- `scanner.scan(treeUri)`

### 期待結果

- 同じ `AppException`（`errorCode == FOLDER_PERMISSION_LOST`）が送出される

## UT-SCAN-012 サイズ不明の写真も対象から外さない

- **ID**: UT-SCAN-012
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### 概要

`sizeBytes = null`（プロバイダーが SIZE を返さない。U-04）の写真が絞り込みで落ちないことを確認する。

### 前提条件

- `sizeBytes = null`、`lastModified = 0` のファイル

### 入力

- `select([該当ファイル], 35)`

### 期待結果

- 1 件残り、`sizeBytes` は `null` のまま

## 0 バイトのファイルの除外（2026-12-07 追加）

- 対象機能: カメラ撮影（changes/20261207-camera-capture）
- インプット: 詳細設計書 5-1（0 バイトのファイルは対象外）、1-6（撮影のファイルは、作成の後、JPEG を書き終えるまで 0 バイトのため、同時に始まった一括処理が拾わない）、basic-design 4-2 BAT-01 手順 2
- 方針: 既存の方針（`select` の純粋な関数・junit）に従う。`sizeBytes` が `0`・`1`・`null` のファイルの扱いだけを見る。

## UT-SCAN-013 0 バイトのファイルは対象から除く

- **ID**: UT-SCAN-013
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

対象の MIME でも、`sizeBytes = 0` のファイルは残らないことを確認する（撮影の途中のファイルを一括処理が読まないため）。

### 前提条件

- `sdkInt = 35`

### 入力

- `empty.jpg`（`image/jpeg`、`sizeBytes = 0`）/ `empty.png`（`image/png`、`sizeBytes = 0`）/ `empty.heic`（`image/heic`、`sizeBytes = 0`）（`it.each`）

### 期待結果

- すべて除外（空のリスト）

## UT-SCAN-014 サイズが 1 バイト以上なら残し、サイズ不明（null）も残す

- **ID**: UT-SCAN-014
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

0 / 1 / 大きな値 / null の境界を、同じ一覧の中で確認する（UT-SCAN-012 は null 単独の確認。ここでは 0 バイトのファイルと混在しても、null が 0 として扱われないことを確認する）。

### 前提条件

- `sdkInt = 35`

### 入力

- `a.jpg`（`sizeBytes = 0`）/ `b.jpg`（`1`）/ `c.jpg`（`Long.MAX_VALUE`）/ `d.jpg`（`null`）/ `e.jpg`（`0`）

### 期待結果

- `b.jpg, c.jpg, d.jpg` の順（0 バイトの `a.jpg`・`e.jpg` は除外、`d.jpg` の `sizeBytes` は `null` のまま）

## UT-SCAN-015 0 バイトの除外と MIME の絞り込み・並べ替えを同時に行う

- **ID**: UT-SCAN-015
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### 概要

`scan` を通しても、0 バイトのファイルが落ち、残りが表示名の順に並ぶことを確認する。

### 前提条件

- `sdkInt = 27`。`saf.listChildren(treeUri)` が次を返す: `SNAP_20261207_140510.jpg`（`image/jpeg`、`sizeBytes = 0`。撮影中）/ `SNAP_20261207_140509.jpg`（`image/jpeg`、`sizeBytes = 2048`）/ `memo.txt`（`text/plain`、`sizeBytes = 10`）/ `a.heic`（`image/heic`、`sizeBytes = 100`）/ `IMG_1.png`（`image/png`、`sizeBytes = null`）

### 入力

- `scanner.scan(treeUri)`

### 期待結果

- `IMG_1.png, SNAP_20261207_140509.jpg`（`SNAP_…0510.jpg` は 0 バイトのため除外、`memo.txt` と `a.heic`（API 27）は MIME で除外）
- `saf.listChildren(treeUri)` が 1 回だけ呼ばれる
