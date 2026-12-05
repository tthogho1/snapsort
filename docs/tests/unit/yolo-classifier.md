# 単体テスト仕様書: YoloClassifier

- 作成日: 2026-12-05
- 対象機能: 分類の中核（changes/20261205-classification-core）
- 対象: `inference/YoloClassifier.kt`（`classify`、`close`、`modelName`）
- インプット: 詳細設計書 2-5（YoloClassifier.classify）、3-2（写真 1 枚単位のエラー）、4-3（バッファ再利用・close）、5-2-2（INFERENCE_ERROR）

## 1. テスト方針

- 責務は「前処理→推論→出力解析→ラベル決定」の接続、バッファの再利用、推論中の例外の `INFERENCE_ERROR` 化、リソースの解放。Letterbox・YoloOutputParser・LabelDecider の内部ロジックは各仕様書で扱い、ここでは接続（引数の受け渡しと戻り値）だけを確認する。
- `Bitmap` と `Letterbox` を使うため、JUnit 5 + Robolectric + MockK で JVM 上で実行する（実行手段: junit）。
- `LoadedModel` と `Interpreter` は MockK でフェイク化する。`interpreter.run(input, output)` の `answers` で、出力 `ByteBuffer`（`[maxDetections × 6]` の float）にテスト用の行を書き込む。実モデルは使わない（実モデルでの推論は結合テスト＝android-instrumented）。
- 注記: `classify` の戻り値は `Classification(label, confidence, topScore)`。

## 2. テストデータ方針

- config: `inputSize=8`、`maxDetections=4`、`outputFormat=END2END_XYXY_CONF_CLS`、`inputLayout=NCHW`（別途記載がある場合のみ変更）、name=`test-model`、version=`1`。labels: `["cat","dog","bird"]`。
- bitmap: 8×8 の単色 `Bitmap`（Robolectric で生成）。
- フェイク推論の出力行 `[x1,y1,x2,y2,score,classId]` をテスト内のヘルパーで指定する（未指定行は 0 埋め）。
- テストごとに Classifier・モックを新規に作る。

## 3. テストケース

## UT-CLS-001 推論結果の最大スコアのラベルを返す

- **ID**: UT-CLS-001
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

前処理→推論→解析→決定が接続され、ラベル・confidence・topScore が返ることを確認する。

### 前提条件

- フェイク推論の出力: 行 0 = `(score 0.9, class 1)`、行 1 = `(score 0.4, class 2)`

### 入力

- `classify(bitmap, 0.5f)`

### 期待結果

- `Classification("dog", 0.9f, 0.9f)`
- `interpreter.run` が 1 回呼ばれる

## UT-CLS-002 しきい値未満のときは unknown と topScore を返す

- **ID**: UT-CLS-002
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

しきい値に届かない場合、`unknown`・confidence=null・topScore=最大スコアになることを確認する。

### 前提条件

- フェイク推論の出力: 行 0 = `(0.3, 0)`、行 1 = `(0.45, 2)`

### 入力

- `classify(bitmap, 0.5f)`

### 期待結果

- `Classification("unknown", null, 0.45f)`

## UT-CLS-003 検出が 1 件もない出力（全行が埋め草）は unknown・topScore=0

- **ID**: UT-CLS-003
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

出力がすべて 0 のとき、例外にならず `unknown` になることを確認する。

### 前提条件

- フェイク推論は出力を書き換えない（0 のまま）

### 入力

- `classify(bitmap, 0.5f)`

### 期待結果

- `Classification("unknown", null, 0f)`

## UT-CLS-004 スコアがしきい値ちょうどの検出は採用される

- **ID**: UT-CLS-004
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

しきい値の境界が、Classifier を通しても保たれる（float の丸めが入らない）ことを確認する。

### 前提条件

- フェイク推論の出力: 行 0 = `(0.5f, 0)`

### 入力

- `classify(bitmap, 0.5f)` と、`threshold = Math.nextUp(0.5f)`

### 期待結果

- 1 つ目は `("cat", 0.5f, 0.5f)`、2 つ目は `("unknown", null, 0.5f)`

## UT-CLS-005 解析・決定に出力の classId 丸めとラベル範囲が使われる

- **ID**: UT-CLS-005
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### 概要

classId の丸め（float）と、ラベル数（`labels.size`）による範囲外の除外が Classifier 経由で効くことを確認する。

### 前提条件

- フェイク推論の出力: 行 0 = `(0.95, 7)`（範囲外）、行 1 = `(0.8, 1.6)`（丸めて 2）、行 2 = `(0.7, 0.4)`
- YoloOutputParser のコールバックで範囲外 classId を記録するものを注入

### 入力

- `classify(bitmap, 0.5f)`

### 期待結果

- `Classification("bird", 0.8f, 0.8f)`（範囲外の 7 は選ばれない）
- コールバックが `7` で 1 回呼ばれる

## UT-CLS-006 前処理済みの入力バッファが Interpreter に渡される

- **ID**: UT-CLS-006
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`run` に渡される入力が、`Letterbox` で書き込まれた設定どおりのバッファ（容量・位置・内容）であることを確認する。

### 前提条件

- `interpreter.run` の引数 `(input, output)` を記録する
- bitmap: 8×8 の基準色（R=200, G=100, B=50）、config の `inputLayout=NCHW`。別ケースで `NHWC`

### 入力

- `classify(bitmap, 0.5f)`

### 期待結果

- 入力は直接バッファで、容量が `8*8*3*4=768`、`position == 0`
- NCHW: 先頭 64 要素が `200/255f`、次の 64 が `100/255f`、最後の 64 が `50/255f`
- NHWC: 先頭 3 要素が `[200/255f, 100/255f, 50/255f]`

## UT-CLS-007 出力バッファは maxDetections × 6 の float 分で、先頭から読まれる

- **ID**: UT-CLS-007
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

`run` に渡される出力バッファの容量と位置が設計どおり（`maxDetections × 6 × 4` バイト、先頭）であり、最終行まで解析されることを確認する。

### 前提条件

- `maxDetections=4`。フェイク推論は**最後の行（行 3）だけ** `(0.9, 2)` を書く

### 入力

- `classify(bitmap, 0.5f)`

### 期待結果

- `run` の出力引数の容量が `4*6*4=96`、`position == 0`、直接バッファ
- 結果が `("bird", 0.9f, 0.9f)`（最終行が読み取られる）

## UT-CLS-008 バッファを再利用し、2 回目の分類が 1 回目の影響を受けない

- **ID**: UT-CLS-008
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

写真ごとにバッファを確保し直さない設計であり、2 回目の `classify` で入力・出力が正しく更新されることを確認する。

### 前提条件

- フェイク推論は、呼び出しごとに出力を全行上書きする（1 回目は行 0=`(0.9,0)`、2 回目は行 0=`(0.8,2)` のみで他の行は 0）
- 1 回目は白い bitmap、2 回目は黒い bitmap

### 入力

- `classify(white, 0.5f)` の後に `classify(black, 0.5f)`

### 期待結果

- 結果が順に `("cat", 0.9f, 0.9f)`、`("bird", 0.8f, 0.8f)`
- `run` に渡された入力バッファのインスタンスが 2 回で同一、出力バッファのインスタンスも同一
- 2 回目の入力バッファの先頭値が黒（余白でない位置で 0f）になっている

## UT-CLS-009 推論中の RuntimeException は INFERENCE_ERROR になる

- **ID**: UT-CLS-009
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

`interpreter.run` が投げる各種の `RuntimeException` が、写真 1 枚の失敗を表す `AppException(INFERENCE_ERROR)` に変換され、原因が保持されることを確認する。

### 前提条件

- `interpreter.run` が例外を投げるように設定する（パラメータ化）

### 入力

- `IllegalArgumentException("shape")` / `IllegalStateException("closed")` / `java.nio.BufferOverflowException()` / `RuntimeException("x")`

### 期待結果

- すべて `AppException` で `errorCode == INFERENCE_ERROR`
- `cause` が元の例外と同一
- メッセージに `inference failed` を含む

## UT-CLS-010 前処理の失敗（空の Bitmap）も INFERENCE_ERROR になる

- **ID**: UT-CLS-010
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`Letterbox.apply` の `IllegalArgumentException`（空 Bitmap）が、同じく `INFERENCE_ERROR` に変換され、`interpreter.run` が呼ばれないことを確認する。

### 前提条件

- MockK の `Bitmap`（`width=0`）

### 入力

- `classify(emptyBitmap, 0.5f)`

### 期待結果

- `AppException(INFERENCE_ERROR)`
- `interpreter.run` が呼ばれない

## UT-CLS-011 RuntimeException 以外（OutOfMemoryError など）は変換せず伝播する

- **ID**: UT-CLS-011
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`OutOfMemoryError` を捕まえるのは `ImageLoader` だけ（設計書 3-2）であり、Classifier では握りつぶさないことを確認する。

### 前提条件

- `interpreter.run` が `OutOfMemoryError` を投げる

### 入力

- `classify(bitmap, 0.5f)`

### 期待結果

- `OutOfMemoryError` がそのまま送出される（`AppException` に変換されない）

## UT-CLS-012 推論に失敗した後も、同じ Classifier で次の写真を分類できる

- **ID**: UT-CLS-012
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

1 枚の失敗が後続の写真に影響しない（処理全体は続ける。設計書 3-2）ことを確認する。

### 前提条件

- `interpreter.run` が 1 回目だけ例外、2 回目は正常な出力を書く

### 入力

- `classify(bitmap, 0.5f)` を 2 回

### 期待結果

- 1 回目は `INFERENCE_ERROR`
- 2 回目は正常な `Classification` が返る

## UT-CLS-013 close は Interpreter を閉じる

- **ID**: UT-CLS-013
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

`close()` が `LoadedModel`（＝Interpreter）を閉じる（設計書 4-3）ことを確認する。

### 前提条件

- MockK の `LoadedModel`（`close` を verify できる）

### 入力

- `YoloClassifier(model).close()`、および `use { }` ブロックの終了

### 期待結果

- `model.close()`（`interpreter.close()`）が各 1 回呼ばれる

## UT-CLS-014 modelName は設定の name@version を返す

- **ID**: UT-CLS-014
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

処理記録に残るモデル識別子が `ModelConfig.displayName` と一致することを確認する。

### 前提条件

- config: `name="test-model"`, `version="2"`

### 入力

- `classifier.modelName`

### 期待結果

- `"test-model@2"`
