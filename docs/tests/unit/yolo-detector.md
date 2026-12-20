# 単体テスト仕様書: YoloDetector

- 作成日: 2026-12-20
- 対象機能: 自動撮影 O-05（changes/20261220-auto-capture）。`YoloClassifier` から「画像 → 全検出」の部分を切り出した
- 対象: `inference/YoloDetector.kt`（`detect`、`close`、`config`、`labels`）
- インプット: 詳細設計書 2-5（YoloClassifier.classify の手順 1〜3 を `YoloDetector.detect` が行う）、2-4（YoloDetector: 前処理→推論→出力解析、バッファ再利用、スレッドセーフでない）、3-2（写真 1 枚単位のエラー）、4-3（Interpreter・入出力バッファ。自動撮影用は `FrameAnalyzer` が持ち、解析スレッドで `close()`）、5-2-2（INFERENCE_ERROR）

## 1. テスト方針

- 責務は「前処理（Letterbox）→ 推論 → 出力解析（YoloOutputParser）」の接続、バッファの再利用、推論中の例外の `INFERENCE_ERROR` 化、リソースの解放。`LabelDecider` によるラベル決定は含まない（yolo-classifier.md）。Letterbox・YoloOutputParser の内部ロジックは各仕様書で扱い、ここでは接続（引数の受け渡しと戻り値）だけを確認する。
- `Bitmap` と `Letterbox` を使うため、JUnit 5 + Robolectric + MockK で JVM 上で実行する（実行手段: junit）。
- `LoadedModel` と `Interpreter` は MockK でフェイク化する。`interpreter.run(input, output)` の `answers` で、出力 `ByteBuffer`（`[maxDetections × 6]` の float）にテスト用の行を書き込む（yolo-classifier.md と同じ方法）。実モデルは使わない（実モデルでの推論は android-instrumented）。
- 既存の `yolo-classifier.md` は、`YoloDetector` を使う形になっても `classify` の挙動が変わらないことの確認に絞る。両者で同じ観点を重複して確認しない。分担は次のとおり: 全検出（しきい値でふるわない）・バッファ・例外・解放 → 本書。ラベルの決定（しきい値・同スコア・unknown・topScore）→ yolo-classifier.md / label-decider.md。
- 対象外: スレッドセーフでないこと（使う側が 1 スレッドで使う責任。FrameAnalyzer / BatchWorker）、実モデルの精度、`ModelLoader` の読み込み（model-loader.md）。

## 2. テストデータ方針

- config: `inputSize=8`、`maxDetections=4`、`outputFormat=END2END_XYXY_CONF_CLS`、`inputLayout=NCHW`（別途記載がある場合のみ変更）、name=`test-model`、version=`1`。labels: `["cat","dog","bird"]`。
- bitmap: 8×8 の単色 `Bitmap`（Robolectric で生成）。
- フェイク推論の出力行 `[x1,y1,x2,y2,score,classId]` をテスト内のヘルパーで指定する（未指定行は 0 埋め）。
- テストごとに Detector・モックを新規に作り、順序依存をなくす。

## 3. テストケース

## UT-YD-001 推論結果の全検出を返す（しきい値でふるわない）

- **ID**: UT-YD-001
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

前処理→推論→解析が接続され、score が低い検出も含めて `RawDetection` の列で返ることを確認する。しきい値による選別は呼び出し側（`LabelDecider` / `TargetMatcher`）の責務。

### 前提条件

- フェイク推論の出力: 行 0 = `(score 0.9, class 1)`、行 1 = `(score 0.05, class 2)`、行 2 = `(score 0.4, class 0)`、行 3 = 埋め草（score 0）

### 入力

- `detect(bitmap)`

### 期待結果

- 戻り値が 3 件: `RawDetection(1, 0.9f)`、`RawDetection(2, 0.05f)`、`RawDetection(0, 0.4f)`（並びは `YoloOutputParser` が返す順）
- `interpreter.run` が 1 回呼ばれる

## UT-YD-002 検出が 1 件もない出力（全行が埋め草）は空のリスト

- **ID**: UT-YD-002
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

全行 score 0 のとき、例外にならず空リストが返ることを確認する。

### 前提条件

- フェイク推論の出力はすべて 0

### 入力

- `detect(bitmap)`

### 期待結果

- 空のリスト
- 例外なし

## UT-YD-003 classId は丸められ、ラベル範囲外の行は捨てられる

- **ID**: UT-YD-003
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

パーサに `labels.size` が渡され、範囲外の classId の行が結果に含まれないことと、classId が `Math.round` で整数になることを確認する。

### 前提条件

- labels 3 件。フェイク推論の出力: 行 0 = `(score 0.9, class 5)`（範囲外）、行 1 = `(score 0.8, class 1.6)`（丸めて 2）、行 2 = `(score 0.7, class -1)`

### 入力

- `detect(bitmap)`

### 期待結果

- `[RawDetection(2, 0.8f)]` のみ

## UT-YD-004 前処理済みの入力バッファが Interpreter に渡される

- **ID**: UT-YD-004
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`Letterbox` で作った入力バッファが `interpreter.run` の第 1 引数に渡ることを、入力レイアウト（NCHW / NHWC）ごとに確認する。

### 前提条件

- bitmap は単色（例: 赤 255,0,0）
- config.inputLayout = NCHW / NHWC（`it.each` 相当）

### 入力

- `detect(bitmap)`（`interpreter.run` に渡された入力バッファを捕捉する）

### 期待結果

- 入力バッファの容量が `3 × inputSize × inputSize × 4` バイト
- NCHW: R チャネルの領域（先頭の `inputSize²` 個）が 1.0（余白の 114/255 以外）、G・B の領域が 0.0。NHWC: 先頭の画素が `[1.0, 0.0, 0.0]`
- 余白（レターボックス）の値は 114/255（Letterbox の仕様。詳細は letterbox.md）

## UT-YD-005 出力バッファは maxDetections × 6 の float 分で、先頭から読まれる

- **ID**: UT-YD-005
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

出力バッファの容量が `maxDetections × 6 × 4` バイトで、巻き戻した先頭から読まれる（前回の読み位置が残らない）ことを確認する。

### 前提条件

- `maxDetections = 4`

### 入力

- `detect(bitmap)` を 2 回（`interpreter.run` に渡された出力バッファを捕捉する）

### 期待結果

- 出力バッファの容量が `4 × 6 × 4 = 96` バイト
- 2 回とも先頭の行から解析される（1 行目の検出が毎回結果の先頭に入る）

## UT-YD-006 バッファを再利用し、2 回目の検出が 1 回目の影響を受けない

- **ID**: UT-YD-006
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

入力・出力バッファを検出ごとに確保し直さず（同じインスタンスを再利用）、前回の検出結果の行が次回に残らないことを確認する。

### 前提条件

- 1 回目の出力: 3 行に検出あり。2 回目の出力: 1 行目だけに検出あり（残りは 0 埋め）

### 入力

- `detect(bitmap)` を 2 回

### 期待結果

- 1 回目が 3 件、2 回目が 1 件（1 回目の行が残らない）
- 2 回の `interpreter.run` で、入力バッファ・出力バッファが同じインスタンス
- 戻り値のリストは呼び出しごとに別のインスタンスで、2 回目の呼び出しで 1 回目の戻り値の内容が書き換わらない

## UT-YD-007 推論中の RuntimeException は INFERENCE_ERROR になる

- **ID**: UT-YD-007
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

`interpreter.run` が `RuntimeException`（`IllegalStateException` / `IllegalArgumentException` など）を投げたとき、`AppException(INFERENCE_ERROR)` になり、元の例外が cause に残ることを確認する。

### 前提条件

- `interpreter.run` が `IllegalStateException("interpreter closed")` を投げる

### 入力

- `detect(bitmap)`

### 期待結果

- `AppException` で `errorCode == ErrorCode.INFERENCE_ERROR`
- メッセージに元のメッセージ（`interpreter closed`）を含む
- `cause` が元の例外

## UT-YD-008 前処理の失敗（空の Bitmap）も INFERENCE_ERROR になる

- **ID**: UT-YD-008
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

`Letterbox.apply` が投げる `RuntimeException`（幅・高さが 0 の Bitmap、回収済みの Bitmap）も、画像 1 枚の失敗として `INFERENCE_ERROR` になることを確認する。

### 前提条件

- A: `isRecycled == true` の Bitmap。B: 幅 0 の Bitmap を返すモック

### 入力

- `detect(bitmap)`

### 期待結果

- `AppException(INFERENCE_ERROR)`
- `interpreter.run` が呼ばれない

## UT-YD-009 RuntimeException 以外（OutOfMemoryError など）は変換せず伝播する

- **ID**: UT-YD-009
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

`Error` 系は「画像 1 枚の失敗」に丸めず、そのまま呼び出し元へ伝播することを確認する（設計の既存方針。yolo-classifier.md UT-CLS-011 と同じ）。

### 前提条件

- `interpreter.run` が `OutOfMemoryError` を投げる

### 入力

- `detect(bitmap)`

### 期待結果

- `OutOfMemoryError` がそのまま投げられる（`AppException` ではない）

## UT-YD-010 推論に失敗した後も、同じ Detector で次の画像を検出できる

- **ID**: UT-YD-010
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

1 フレームの失敗が Detector の状態を壊さないこと（自動撮影は失敗したフレームを捨てて続ける）を確認する。

### 前提条件

- `interpreter.run` が 1 回目だけ例外を投げ、2 回目は検出 1 件を書き込む

### 入力

- `detect(bitmap)` を 2 回

### 期待結果

- 1 回目は `AppException(INFERENCE_ERROR)`
- 2 回目は `[RawDetection(…)]` 1 件（1 回目の失敗の影響を受けない）

## UT-YD-011 呼び出し元の Bitmap を変更・解放しない

- **ID**: UT-YD-011
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`detect` は渡された Bitmap の所有権を取らない（解放は呼び出し側。`FrameAnalyzer` が `recycle()` する）ことを確認する。

### 前提条件

- 8×8 の単色 Bitmap（画素を保持しておく）

### 入力

- `detect(bitmap)` の前後

### 期待結果

- `bitmap.isRecycled == false`
- 画素が呼び出し前と同じ

## UT-YD-012 close は Interpreter を閉じる

- **ID**: UT-YD-012
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`close()` が `LoadedModel.close()`（Interpreter の解放）に委譲されることを確認する。自動撮影ではカメラ停止時に解析スレッドから呼ばれる。

### 前提条件

- `LoadedModel`（MockK）。`close` の呼び出しを記録

### 入力

- `detector.close()`

### 期待結果

- `model.close()` が 1 回
- `AutoCloseable` として `use { }` でも閉じられる

## UT-YD-013 config と labels は読み込んだモデルのものを返す

- **ID**: UT-YD-013
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`FrameAnalyzer` / `YoloClassifier` が使う `config`・`labels` が、渡した `LoadedModel` のものであることを確認する。

### 前提条件

- name=`test-model`、version=`1`、labels 3 件の `LoadedModel`

### 入力

- `detector.config`、`detector.labels`

### 期待結果

- `config.displayName`（`test-model@1`）と `labels == ["cat","dog","bird"]`（モデルと同じインスタンスまたは同じ内容）

## UT-YD-014 パーサに設定の形式・最大検出数・ラベル数が渡される

- **ID**: UT-YD-014
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

差し替えたパーサ（MockK）に、`parse(output, outputFormat, maxDetections, labels.size)` の引数が正しく渡ることを確認する。

### 前提条件

- パーサを MockK にする（`parse` は固定のリストを返す）。config: `maxDetections=4`、`outputFormat=END2END_XYXY_CONF_CLS`、labels 3 件

### 入力

- `detect(bitmap)`

### 期待結果

- `parse` が 1 回、第 2 引数が `END2END_XYXY_CONF_CLS`、第 3 引数が `4`、第 4 引数が `3`
- 戻り値がパーサの返したリストと同じ内容
