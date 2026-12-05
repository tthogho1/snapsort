# 単体テスト仕様書: ImageLoader

- 作成日: 2026-12-05
- 対象機能: 分類の中核（changes/20261205-classification-core）
- 対象: `pipeline/ImageLoader.kt`（`sampleSize`、`isHeif`、`load`）
- インプット: 詳細設計書 2-5（ImageLoader.load）、3-2（OutOfMemoryError は ImageLoader 内だけで捕まえる）、5-1-1（DECODE_MIN_LONG_SIDE=640）、5-2-2（DECODE_ERROR）

## 1. テスト方針

- `sampleSize` / `isHeif` は companion の純粋関数で、Android 非依存。JUnit 5 のみで実行する（実行手段: junit）。
- `load` は `ContentResolver`・`Bitmap`・`ExifInterface` を使うため、JUnit 5 + Robolectric で JVM 上で実行する（実行手段: junit）。`ContentResolver` は Robolectric の `ShadowContentResolver.registerInputStream(uri, stream)` で、テスト内で生成したバイト列を返す。失敗系（null・例外）は MockK の `ContentResolver` を使う。
- タイムゾーンは `ImageLoader(resolver, zone)` のコンストラクタ引数で固定する（`Asia/Tokyo` と `UTC`）。端末既定のタイムゾーンに依存させない。
- 対象外: HEIC/HEIF の実デコード（`ImageDecoder` は Robolectric で信頼できないため、端末での結合テスト〈android-instrumented〉に委ねる）。ここでは判定（`isHeif`）と API 28 未満の拒否のみ確認する。
- 実装の確認事項: `load` は `(uri, mimeType, lastModifiedMillis, minLongSide=640)` を取る。EXIF が読めない PNG などは回転 0 として扱われる。`minLongSide <= 0` は契約外とし、テストしない（`sampleSize` はループ内の乗算がオーバーフローしゼロ除算になりうる。レビュー事項）。

## 2. テストデータ方針

- 画像はテスト内で `Bitmap.compress` により JPEG/PNG の ByteArray を生成する（ファイルは置かない）。色は単色または 2 色。
- EXIF（`DateTimeOriginal`・`Orientation`）は、生成した JPEG を一時ファイル（JUnit の `@TempDir`）に書き、`ExifInterface.setAttribute` → `saveAttributes` で付与してから、そのバイト列を使う。
- 日時の期待値は `ZonedDateTime.of(2026,12,5,10,15,30,0, zone).toInstant().toEpochMilli()` で組み立てる。
- `lastModifiedMillis` は固定値 `1_700_000_000_000L`。
- テストごとに URI・バイト列を新規に登録し、一時ファイルは `@TempDir` で破棄する。

## 3. テストケース

### 3-1. sampleSize

## UT-IMG-001 縮小できない長辺では 1 を返す

- **ID**: UT-IMG-001
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

縮小すると長辺が `minLongSide` 未満になる場合に 1（縮小しない）になることを確認する。

### 前提条件

- なし

### 入力

- `sampleSize(longSide, 640)`: longSide = 0 / 1 / 100 / 639 / 640 / 641 / 1279

### 期待結果

- すべて 1（1279 は半分で 639 になり 640 未満のため 1）

## UT-IMG-002 縮小後の長辺がちょうど最小長辺になる境界

- **ID**: UT-IMG-002
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

`longSide / sample` がちょうど 640 になる境界で、縮小が許可される（`>=`）ことを確認する。

### 前提条件

- なし

### 入力

- `sampleSize(longSide, 640)`: 1280 / 1281 / 2559 / 2560 / 5119 / 5120

### 期待結果

- 1280 → 2、1281 → 2、2559 → 2、2560 → 4、5119 → 4、5120 → 8

## UT-IMG-003 一般的なカメラ解像度での値

- **ID**: UT-IMG-003
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

実際の写真サイズで 2 のべき乗が返り、縮小後の長辺が 640 以上であることを確認する。

### 前提条件

- なし

### 入力

- longSide = 1920 / 4000 / 4032 / 8000 / 12000 / 16000

### 期待結果

- 順に 2 / 4 / 4 / 8 / 16 / 16
- すべての結果で `longSide / sample >= 640`、かつ `sample` が 2 のべき乗

## UT-IMG-004 minLongSide を変えた場合も同じ規則で計算する

- **ID**: UT-IMG-004
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

引数 `minLongSide` が規則に反映されることを確認する。

### 前提条件

- なし

### 入力

- `sampleSize(1000, m)`: m = 100 / 500 / 501 / 1000 / 2000

### 期待結果

- 順に 8 / 2 / 1 / 1 / 1

### 3-2. isHeif

## UT-IMG-005 HEIC/HEIF の MIME を判定する（大文字小文字を区別しない）

- **ID**: UT-IMG-005
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

HEIF 系の MIME が真、その他が偽になることを確認する。

### 前提条件

- なし

### 入力

- 真になるべき値: `image/heic`, `image/heif`, `IMAGE/HEIC`, `Image/Heif`
- 偽になるべき値: `image/jpeg`, `image/png`, `image/heic-sequence`, `image/heics`, `image/heic `（末尾空白）, `heic`, ``（空文字）, `application/octet-stream`

### 期待結果

- 真の 4 件は `true`、偽の 8 件は `false`

### 3-3. load（正常・分岐）

## UT-IMG-006 EXIF のない JPEG を読み込み、撮影日時は lastModified になる

- **ID**: UT-IMG-006
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

EXIF のない JPEG から、デコード済みビットマップと、フォールバックの撮影日時が得られることを確認する。

### 前提条件

- Robolectric、`ShadowContentResolver` に 320×240 の単色 JPEG を登録（EXIF なし）

### 入力

- `load(uri, "image/jpeg", 1_700_000_000_000L)`

### 期待結果

- `bitmap` の寸法が 320×240（拡大も縮小もされない）
- `capturedAtMillis == 1_700_000_000_000L`

## UT-IMG-007 DateTimeOriginal を端末のタイムゾーンで解釈して撮影日時にする

- **ID**: UT-IMG-007
- **観点**: 日時・タイムゾーン
- **実行手段**: junit
- **理由**: -

### 概要

`TAG_DATETIME_ORIGINAL`（`yyyy:MM:dd HH:mm:ss`）が、指定したタイムゾーンのローカル時刻として解釈されることを確認する。

### 前提条件

- EXIF `DateTimeOriginal="2026:12:05 10:15:30"` を付与した JPEG

### 入力

- zone = `Asia/Tokyo` と zone = `UTC` の 2 つの ImageLoader で `load`

### 期待結果

- Tokyo: `2026-12-05T01:15:30Z` のエポックミリ秒
- UTC: `2026-12-05T10:15:30Z` のエポックミリ秒
- 2 つの差がちょうど 9 時間（32,400,000 ms）
- `lastModifiedMillis` の値は使われない

## UT-IMG-008 不正な形式・空の DateTimeOriginal は lastModified にフォールバックする

- **ID**: UT-IMG-008
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

日時の書式が不正でも例外にならず、ファイルの更新日時が使われることを確認する。

### 前提条件

- JPEG に次の `DateTimeOriginal` を付与（パラメータ化）

### 入力

- `"2026-12-05 10:15:30"`（区切りが違う）/ `"2026:13:05 10:15:30"`（月が範囲外）/ `"2026:12:32 10:15:30"` / `"2026:12:05 25:00:00"` / `"abc"` / `""`

### 期待結果

- すべて例外なし、`capturedAtMillis == lastModifiedMillis`

## UT-IMG-009 DateTimeOriginal の前後の空白を無視する

- **ID**: UT-IMG-009
- **観点**: 文字コード・特殊文字
- **実行手段**: junit
- **理由**: -

### 概要

値の前後に空白があっても（`trim` により）解釈されることを確認する。

### 前提条件

- `DateTimeOriginal = " 2026:12:05 10:15:30 "`、zone UTC

### 入力

- `load(...)`

### 期待結果

- `capturedAtMillis` が `2026-12-05T10:15:30Z` のエポックミリ秒

## UT-IMG-010 EXIF の向きに応じて回転する（90 度・180 度・270 度）

- **ID**: UT-IMG-010
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

EXIF Orientation に応じて、縦横が入れ替わる/そのままになることを確認する。

### 前提条件

- 320×240 の JPEG に Orientation を付与（パラメータ化）。左上が赤・他が青の 2 色画像にして向きを判定できるようにする

### 入力

- Orientation = 1（正常）/ 3（180 度）/ 6（90 度）/ 8（270 度）/ タグなし

### 期待結果

- 1・3・タグなし: 寸法 320×240
- 6・8: 寸法 240×320
- 3: 赤の位置が左上から右下へ移る。6: 赤が右上に来る。8: 赤が左下に来る（`ExifInterface.rotationDegrees` どおり）

## UT-IMG-011 長辺が大きい画像は縮小デコードし、長辺は 640 以上を保つ

- **ID**: UT-IMG-011
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

`inSampleSize` により縮小デコードされ、縮小後の長辺が `minLongSide` を下回らないことを確認する。

### 前提条件

- 単色 JPEG（パラメータ化）

### 入力

- 4000×3000 / 1280×720 / 1279×720 / 640×480 / 639×479 / 100×50

### 期待結果

- 結果の寸法が順に 1000×750 / 640×360 / 1279×720 / 640×480 / 639×479 / 100×50

## UT-IMG-012 minLongSide を指定するとその値で縮小する

- **ID**: UT-IMG-012
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

引数 `minLongSide` がデコード時の縮小に使われることを確認する。

### 前提条件

- 2000×1000 の JPEG

### 入力

- `load(uri, "image/jpeg", lm, minLongSide = 200)`、`minLongSide = 640`

### 期待結果

- 200 のとき 250×125（sample 8）、640 のとき 1000×500（sample 2）

## UT-IMG-013 PNG（EXIF なし）を読み込める

- **ID**: UT-IMG-013
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

EXIF を持たない形式でも、EXIF の読み取り失敗が処理を止めず、回転 0・lastModified フォールバックになることを確認する。

### 前提条件

- 100×50 の PNG

### 入力

- `load(uri, "image/png", 1_700_000_000_000L)`

### 期待結果

- 寸法 100×50
- `capturedAtMillis == 1_700_000_000_000L`

## UT-IMG-014 HEIF 以外の MIME は通常のデコード経路を通る

- **ID**: UT-IMG-014
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

HEIF 以外の MIME は、MIME の値に関わらず BitmapFactory 経路でデコードされることを確認する。

### 前提条件

- JPEG のバイト列

### 入力

- mimeType = `image/jpeg` / `IMAGE/JPEG` / `application/octet-stream`

### 期待結果

- すべて正常にデコードされる

## UT-IMG-015 HEIF は API 28 未満では DECODE_ERROR になる

- **ID**: UT-IMG-015
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

API 28 未満では HEIF を扱わない（一覧から除外済み。設計書 2-5）ため、到達した場合は明確に失敗することを確認する。

### 前提条件

- `@Config(sdk = [27])` の Robolectric。任意のバイト列を登録

### 入力

- `load(uri, "image/heic", lm)`

### 期待結果

- `AppException` で `errorCode == DECODE_ERROR`、メッセージに `API 28` を含む

### 3-4. load（失敗系）

## UT-IMG-016 画像でないバイト列は DECODE_ERROR

- **ID**: UT-IMG-016
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

破損・非画像のデータで例外にならず、`DECODE_ERROR` に統一されることを確認する。

### 前提条件

- 次のバイト列を登録（パラメータ化）

### 入力

- 空のバイト列 / テキスト `"not an image"` / JPEG の先頭 2 バイト（`FF D8`）だけ / ランダム 1KB

### 期待結果

- すべて `AppException(DECODE_ERROR)`

## UT-IMG-017 ストリームを開けない場合は DECODE_ERROR

- **ID**: UT-IMG-017
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

`openInputStream` が null を返す、または `FileNotFoundException` を投げた場合に `DECODE_ERROR`（原因保持）になることを確認する。

### 前提条件

- MockK の `ContentResolver`

### 入力

- `openInputStream` が null を返す / `FileNotFoundException("gone")` を投げる

### 期待結果

- どちらも `AppException(DECODE_ERROR)`、メッセージに `cannot read image` を含む
- 後者は `cause` が元の `IOException`

## UT-IMG-018 読み取り権限がない場合は DECODE_ERROR

- **ID**: UT-IMG-018
- **観点**: 認証・アクセス制御
- **実行手段**: junit
- **理由**: -

### 概要

SAF の権限を失った URI（`SecurityException`）で、処理全体を落とさず `DECODE_ERROR` になることを確認する。

### 前提条件

- MockK の `ContentResolver`: `openInputStream` が `SecurityException("denied")` を投げる

### 入力

- `load(uri, "image/jpeg", lm)`

### 期待結果

- `AppException(DECODE_ERROR)`、`cause` が `SecurityException`、メッセージに `no permission` を含む

## UT-IMG-019 デコード中の OutOfMemoryError は DECODE_ERROR になる

- **ID**: UT-IMG-019
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

巨大な画像 1 枚で処理全体を止めないよう、`OutOfMemoryError` が `DECODE_ERROR` に変換されることを確認する（設計書 3-2）。

### 前提条件

- MockK の `ContentResolver`: 本デコードの `openInputStream` で `OutOfMemoryError` を投げる。それ以前の呼び出しは正常な JPEG を返す

### 入力

- `load(uri, "image/jpeg", lm)`

### 期待結果

- `AppException(DECODE_ERROR)`、`cause` が `OutOfMemoryError`、メッセージに `out of memory` を含む

## UT-IMG-020 内部で発生した AppException は包み直さずそのまま送出する

- **ID**: UT-IMG-020
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

デコード内部で発生した `AppException`（非画像）が、別のコードや別メッセージで包み直されないことを確認する。

### 前提条件

- 非画像のバイト列（UT-IMG-016 の 1 件）

### 入力

- `load(...)`

### 期待結果

- 送出された `AppException` の `cause` が null、`errorCode == DECODE_ERROR`、メッセージが `not a decodable image`

## UT-IMG-021 同じ入力で繰り返し読み込んでも同じ結果になる

- **ID**: UT-IMG-021
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

`load` が状態を持たず、同じ入力で同じ寸法・撮影日時を返すことを確認する。

### 前提条件

- 800×600 の JPEG（EXIF の日時付き）。呼び出しごとにストリームを生成できるよう登録する

### 入力

- 同じ ImageLoader で 2 回 `load`

### 期待結果

- 寸法と `capturedAtMillis` が 2 回で同じ
