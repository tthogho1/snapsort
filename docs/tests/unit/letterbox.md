# 単体テスト仕様書: Letterbox

- 作成日: 2026-12-05
- 対象機能: 分類の中核（changes/20261205-classification-core）
- 対象: `inference/Letterbox.kt`（`newBuffer`、`apply`、`LetterboxInfo`）
- インプット: 詳細設計書 2-4（Letterbox）、5-1-1（LETTERBOX_PAD=114/255）、2-5 classify 手順 1、6-6（入力 `[1,3,640,640]` float32 RGB 0〜1）

## 1. テスト方針

- `Bitmap` を使うため、JUnit 5 + Robolectric（ネイティブグラフィックスモード）で JVM 上で実行する（実行手段: junit）。端末は使わない。
- 縮尺・余白は `LetterboxInfo` で、バッファの並びは `ByteBuffer` を `FloatBuffer` として読んで検証する。
- 注記: 実装の `Letterbox` はコンストラクタで `size` を受け取り、`apply(bitmap, layout, buffer)` を呼ぶ（設計書 2-2 の `apply(bitmap, size, layout, buffer)` と引数の位置が異なる）。仕様の意味は同じ。
- 画素値を厳密に検証するため、拡縮の影響が出ない構成（単色画像、または拡縮なしの同寸画像）を使う。拡縮時の補間値そのものは検証しない（Robolectric の実装依存のため）。
- 対象外: 実画像・実モデルでの推論結果（結合）、座標の逆変換（MVP では bbox を使わない）。

## 2. テストデータ方針

- Bitmap はテスト内で `Bitmap.createBitmap(w, h, ARGB_8888)` と `eraseColor` / `setPixel` で生成する。画像ファイルは使わない。
- 小さな `size`（4・8・64）を主に使い、`size=640` は設計値の確認（001・002）に限定する。
- 基準色: R=200, G=100, B=50（`0xFFC86432`）。期待値は `200/255f`、`100/255f`、`50/255f`。余白は `114/255f`。
- 値の比較は厳密一致（同じ式 `x / 255f` で期待値を作る）。
- テストごとに Bitmap・バッファ・Letterbox を新規生成する。

## 3. テストケース

## UT-LBX-001 newBuffer は 1 テンソル分の容量のダイレクトバッファを返す

- **ID**: UT-LBX-001
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`size × size × 3 × 4` バイトの、ネイティブバイトオーダーのダイレクトバッファが得られることを確認する（LiteRT へ渡す前提）。

### 前提条件

- なし

### 入力

- `Letterbox(640).newBuffer()`、`Letterbox(8).newBuffer()`

### 期待結果

- 容量が 4,915,200（640）、768（8）であること
- `isDirect == true`、`order() == ByteOrder.nativeOrder()`

## UT-LBX-002 640×480 の画像は縦横比を保って上下に余白を付ける

- **ID**: UT-LBX-002
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

設計値 640 の入力で、横長画像の縮尺・余白が正しく算出されることを確認する。

### 前提条件

- Robolectric

### 入力

- size 640、bitmap 640×480（基準色）、layout NCHW

### 期待結果

- `scale=1.0f`、`padX=0`、`padY=80`、`scaledWidth=640`、`scaledHeight=480`

## UT-LBX-003 縦長画像は左右に余白を付ける

- **ID**: UT-LBX-003
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

縦長画像で縮尺が小さい側に合い、左右に余白が付くことを確認する。

### 前提条件

- Robolectric

### 入力

- size 64、bitmap 96×192（縦長）、layout NHWC

### 期待結果

- `scale=1/3`（`64/192`）、`scaledWidth=32`、`scaledHeight=64`、`padX=16`、`padY=0`

## UT-LBX-004 画像が大きい場合は縮小し、小さい場合は拡大する

- **ID**: UT-LBX-004
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

縮尺が 1 未満（縮小）・1 超（拡大）のどちらでも長辺が `size` に合うことを確認する。

### 前提条件

- Robolectric

### 入力

- A: size 64、bitmap 128×64
- B: size 8、bitmap 2×1

### 期待結果

- A: `scale=0.5f`、`scaledWidth=64`、`scaledHeight=32`、`padX=0`、`padY=16`
- B: `scale=4f`、`scaledWidth=8`、`scaledHeight=4`、`padX=0`、`padY=2`

## UT-LBX-005 正方形で size と同寸の画像は余白なし・拡縮なしで入力 Bitmap を壊さない

- **ID**: UT-LBX-005
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

拡縮が不要な場合に、入力 Bitmap が recycle されないこと（呼び出し側のものであるため）と、余白がないことを確認する。

### 前提条件

- Robolectric

### 入力

- size 8、bitmap 8×8（基準色）

### 期待結果

- `scale=1f`、`padX=0`、`padY=0`、`scaledWidth=8`、`scaledHeight=8`
- 入力 bitmap の `isRecycled == false`
- バッファの全 64 画素が基準色（余白なし）

## UT-LBX-006 余白の幅が奇数のとき上側が小さく下側が大きくなる

- **ID**: UT-LBX-006
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

余白合計が奇数の場合の配分（`pad = (size - scaled) / 2` の切り捨て）を確認する。

### 前提条件

- Robolectric

### 入力

- size 8、bitmap 8×3（縮尺 1、余白合計 5）、layout NHWC

### 期待結果

- `padY=2`、`scaledHeight=3`
- 余白画素の行は 0〜1 行（上 2 行）と 5〜7 行（下 3 行）、画像は 2〜4 行目

## UT-LBX-007 極端な縦横比でも短辺は最小 1 画素になる

- **ID**: UT-LBX-007
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

縮小後の短辺が 0 に丸まる場合に `coerceIn(1, size)` で 1 になり、例外にならないことを確認する。

### 前提条件

- Robolectric

### 入力

- size 64、bitmap 1000×1（基準色）

### 期待結果

- `scaledWidth=64`、`scaledHeight=1`、`padX=0`、`padY=31`
- 例外なし
- 縦長（1×1000）では `scaledWidth=1`、`scaledHeight=64`、`padX=31`、`padY=0`

## UT-LBX-008 NHWC：余白は 114/255 で、画像領域は基準色になる

- **ID**: UT-LBX-008
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

余白の位置（画像の外側）と余白値、画像領域の値が NHWC で正しいことを確認する。

### 前提条件

- Robolectric

### 入力

- size 8、bitmap 8×4（基準色）、layout NHWC（`padY=2`、画像は 2〜5 行目）

### 期待結果

- 行 0・1・6・7 の全画素・全チャンネルが `114/255f`
- 行 2〜5 の全画素で R=`200/255f`、G=`100/255f`、B=`50/255f`
- 画像領域と余白の境界（行 1 と行 2、行 5 と行 6）で値が切り替わる

## UT-LBX-009 NCHW：余白は 114/255 で、画像領域は基準色になる

- **ID**: UT-LBX-009
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

UT-LBX-008 と同じ入力を NCHW で書き込んだときの余白位置・値を確認する。縦長（左右余白）も含める。

### 前提条件

- Robolectric

### 入力

- A: size 8、bitmap 8×4、layout NCHW
- B: size 8、bitmap 4×8、layout NCHW（`padX=2`）

### 期待結果

- A: 各チャンネル平面（R=先頭 64 要素、G=次の 64、B=最後の 64）で、行 0・1・6・7 が `114/255f`、行 2〜5 が R=`200/255f` / G=`100/255f` / B=`50/255f`
- B: 各平面で列 0・1・6・7 が `114/255f`、列 2〜5 が基準色

## UT-LBX-010 NHWC の並びは画素ごとに R, G, B が連続する

- **ID**: UT-LBX-010
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

画素の位置とバッファのインデックスの対応（`[(y*size+x)*3 + c]`）を、画素ごとに異なる色で確認する。

### 前提条件

- Robolectric

### 入力

- size 2、bitmap 2×2（拡縮なし）: (0,0)=`(255,0,0)`、(1,0)=`(0,255,0)`、(0,1)=`(0,0,255)`、(1,1)=`(10,20,30)`
- layout NHWC

### 期待結果

- float 配列（長さ 12）が `[1,0,0, 0,1,0, 0,0,1, 10/255,20/255,30/255]`（厳密一致）

## UT-LBX-011 NCHW の並びは R 平面・G 平面・B 平面の順になる

- **ID**: UT-LBX-011
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

UT-LBX-010 と同じ入力で、NCHW では平面（チャンネル）ごとに並ぶこと（`[c*area + y*size + x]`）を確認する。

### 前提条件

- Robolectric

### 入力

- UT-LBX-010 と同じ bitmap、layout NCHW

### 期待結果

- float 配列（長さ 12）が `[1,0,0,10/255,  0,1,0,20/255,  0,0,1,30/255]`（R 平面・G 平面・B 平面の順）

## UT-LBX-012 値域は 0〜1 で、0 は 0f、255 は 1f になる

- **ID**: UT-LBX-012
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

画素値 0 / 255 の端が 0f / 1f になり、全要素が 0〜1 に収まることを確認する。アルファ値は結果に影響しない。

### 前提条件

- Robolectric

### 入力

- size 2、bitmap 2×2: 黒 `0xFF000000`、白 `0xFFFFFFFF`、`(0,0,0)` アルファ 128、`(255,255,255)` アルファ 128

### 期待結果

- 黒は R=G=B=0f、白は 1f
- アルファ付きの 2 画素も色成分のみで 0f / 1f になる（アルファで割り引かれない）
- 全要素が `0f..1f`

## UT-LBX-013 PAD_VALUE と余白の実値は 114 / 114/255 である

- **ID**: UT-LBX-013
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

設計書 5-1-1 の定数（114）が固定されていることを確認する。

### 前提条件

- なし

### 入力

- `Letterbox.PAD_VALUE`、UT-LBX-008 の余白の 1 要素

### 期待結果

- `PAD_VALUE == 114`
- 余白要素が `114/255f`（約 0.447）と厳密に等しい

## UT-LBX-014 apply 後のバッファ位置は 0 に戻る

- **ID**: UT-LBX-014
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`Interpreter.run` が先頭から読めるよう、書き込み後に `position=0` になることを確認する。

### 前提条件

- Robolectric

### 入力

- size 8、bitmap 8×4、NHWC / NCHW それぞれ

### 期待結果

- `buffer.position() == 0`
- `buffer.limit() == buffer.capacity()`（768 バイト）

## UT-LBX-015 バッファを再利用しても前回の画像が残らない

- **ID**: UT-LBX-015
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

同じ `Letterbox` とバッファで 2 枚続けて処理したとき、2 枚目で前回の画素・余白が残らないことを確認する（バッファは写真ごとに確保しない設計）。

### 前提条件

- Robolectric

### 入力

- size 8。1 枚目: 8×8 の白。2 枚目: 8×4 の黒。layout NHWC

### 期待結果

- 2 枚目の結果で、行 0・1・6・7 が `114/255f`、行 2〜5 が 0f（白 1f が残っていない）
- 2 枚目単独で新しいバッファに処理した結果と全要素が一致

## UT-LBX-016 同じ入力から同じ出力が得られる

- **ID**: UT-LBX-016
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

同じ画像を繰り返し処理しても結果が変わらないことを確認する（決定性）。

### 前提条件

- Robolectric

### 入力

- size 64、bitmap 128×64（グラデーション）、NHWC / NCHW それぞれ 2 回

### 期待結果

- 2 回の `LetterboxInfo` とバッファの内容が同一

## UT-LBX-017 縮小して処理しても入力 Bitmap は変更されず recycle されない

- **ID**: UT-LBX-017
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

拡縮が発生する場合、内部で作る縮小 Bitmap のみが解放され、呼び出し側の Bitmap は変更・解放されないことを確認する（呼び出し側が後で `recycle` する前提）。

### 前提条件

- Robolectric

### 入力

- size 8、bitmap 16×8（拡縮あり）。処理前の全画素を保持

### 期待結果

- `bitmap.isRecycled == false`、寸法 16×8 のまま
- 処理後の全画素が処理前と同一

## UT-LBX-018 容量が不足するバッファは IllegalArgumentException

- **ID**: UT-LBX-018
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

必要容量（`size×size×3×4`）に 1 バイトでも足りないバッファを拒否し、ちょうどは許容することを確認する。

### 前提条件

- Robolectric

### 入力

- size 8: `ByteBuffer.allocateDirect(767)` / `allocateDirect(768)` / `allocateDirect(1024)`（容量が大きい）

### 期待結果

- 767 は `IllegalArgumentException`（メッセージ `buffer too small`）
- 768・1024 は成功

## UT-LBX-019 幅または高さが 0 の Bitmap は IllegalArgumentException

- **ID**: UT-LBX-019
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

空の Bitmap（寸法が 0）が与えられても、ゼロ除算等にならず明確に拒否されることを確認する。

### 前提条件

- MockK で `Bitmap` をモックし、`width=0`（および `height=0`）を返す（`Bitmap.createBitmap` は 0 寸法を作れないため）

### 入力

- width=0/height=10、width=10/height=0、width=0/height=0

### 期待結果

- すべて `IllegalArgumentException`（メッセージ `empty bitmap`）
- バッファは書き換えられない（事前に埋めた値が残る）
