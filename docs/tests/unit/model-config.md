# 単体テスト仕様書: ModelConfig

- 作成日: 2026-12-05
- 対象機能: 分類の中核（changes/20261205-classification-core）
- 対象: `inference/ModelConfig.kt`（`ModelConfig.parse`、`displayName`、検証ロジック）
- インプット: 詳細設計書 2-4（ModelConfig）、5-1、6-6、3-2。基本設計書 5-2 FILE-01（model.json）

## 1. テスト方針

- Android 非依存の純粋な Kotlin（kotlinx.serialization のみ）。JUnit 5 で JVM 上で実行する（実行手段: junit）。モック不要。
- 確認する責務: JSON の解析、値の範囲検証、ファイル名検証（ディレクトリトラバーサル防止）、不正入力を必ず `AppException(MODEL_INVALID)` に変換すること。
- 実装上の境界値（実装コードで確認済み）: `inputSize` は 32〜4096、`maxDetections` は 1〜10000、ファイル名は空白のみ・`..` を含む・`/`・`\` を含むものを拒否する。設計書に数値の記載がないため、これらは実装を正本とし、設計書への追記を推奨する（レビュー事項）。
- 対象外: assets からの読み込み（ModelLoader 側）、実物 `model.json` の内容検査（結合側）。

## 2. テストデータ方針

- 標準 JSON（以降「標準 JSON」）をテスト内の定数として持ち、ケースごとに 1 項目だけ書き換える。
  ```json
  {"name":"yolo26n-coco","version":"1","modelFile":"yolo26n.tflite","labelsFile":"labels.txt","inputSize":640,"inputLayout":"NCHW","outputFormat":"end2end_xyxy_conf_cls","maxDetections":300}
  ```
- 失敗系の共通期待: 送出されるのは `AppException` で `errorCode == MODEL_INVALID`、メッセージが空でないこと（以降「MODEL_INVALID で失敗」と書く）。
- 個人情報・本番データは使わない。

## 3. テストケース

## UT-CFG-001 標準 JSON を解析して全項目を取得できる

- **ID**: UT-CFG-001
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

標準 JSON が `ModelConfig` に正しく変換されることを確認する。

### 前提条件

- なし

### 入力

- 標準 JSON

### 期待結果

- `name="yolo26n-coco"`, `version="1"`, `modelFile="yolo26n.tflite"`, `labelsFile="labels.txt"`, `inputSize=640`, `inputLayout=NCHW`, `outputFormat=END2END_XYXY_CONF_CLS`, `maxDetections=300`

## UT-CFG-002 displayName は name@version になる

- **ID**: UT-CFG-002
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

処理記録・S3 メタデータに保存する識別子 `name@version` が生成されることを確認する。

### 前提条件

- なし

### 入力

- 標準 JSON、および `name="custom"`, `version="2.1"` に変えた JSON

### 期待結果

- `displayName` が `"yolo26n-coco@1"`、`"custom@2.1"` であること

## UT-CFG-003 inputLayout に NHWC を指定できる

- **ID**: UT-CFG-003
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`inputLayout` の両方の値（NCHW / NHWC）が受理されることを確認する。

### 前提条件

- なし

### 入力

- 標準 JSON の `inputLayout` を `"NHWC"` に変更

### 期待結果

- `inputLayout == InputLayout.NHWC`

## UT-CFG-004 inputSize の下限境界（31 は不可、32 は可）

- **ID**: UT-CFG-004
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

`inputSize` の下限 32 ちょうどが受理され、その直下と不正値が拒否されることを確認する。

### 前提条件

- なし

### 入力

- `inputSize` = 32 / 31 / 0 / -1 / `Int.MIN_VALUE`

### 期待結果

- 32 は解析に成功し `inputSize == 32`
- 31・0・-1・`Int.MIN_VALUE` は MODEL_INVALID で失敗（メッセージに `inputSize` を含む）

## UT-CFG-005 inputSize の上限境界（4096 は可、4097 は不可）

- **ID**: UT-CFG-005
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

`inputSize` の上限 4096 ちょうどが受理され、超過が拒否されることを確認する。

### 前提条件

- なし

### 入力

- `inputSize` = 4096 / 4097 / `Int.MAX_VALUE`

### 期待結果

- 4096 は成功
- 4097・`Int.MAX_VALUE` は MODEL_INVALID で失敗

## UT-CFG-006 maxDetections の下限境界（0 は不可、1 は可）

- **ID**: UT-CFG-006
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

`maxDetections` の下限 1 が受理され、0 以下が拒否されることを確認する。

### 前提条件

- なし

### 入力

- `maxDetections` = 1 / 0 / -1

### 期待結果

- 1 は成功
- 0・-1 は MODEL_INVALID で失敗（メッセージに `maxDetections` を含む）

## UT-CFG-007 maxDetections の上限境界（10000 は可、10001 は不可）

- **ID**: UT-CFG-007
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

`maxDetections` の上限 10000 が受理され、超過が拒否されることを確認する。標準値 300 も受理されること。

### 前提条件

- なし

### 入力

- `maxDetections` = 300 / 10000 / 10001 / `Int.MAX_VALUE`

### 期待結果

- 300・10000 は成功
- 10001・`Int.MAX_VALUE` は MODEL_INVALID で失敗

## UT-CFG-008 name が空・空白だけの場合は拒否する

- **ID**: UT-CFG-008
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

`name` が空文字・空白のみのとき MODEL_INVALID になることを確認する。

### 前提条件

- なし

### 入力

- `name` = `""` / `" "` / `"\t"`

### 期待結果

- すべて MODEL_INVALID で失敗（メッセージに `name` を含む）

## UT-CFG-009 version が空・空白だけの場合は拒否する

- **ID**: UT-CFG-009
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

`version` が空文字・空白のみのとき MODEL_INVALID になることを確認する。

### 前提条件

- なし

### 入力

- `version` = `""` / `" "`

### 期待結果

- すべて MODEL_INVALID で失敗（メッセージに `version` を含む）

## UT-CFG-010 modelFile にパス区切り・親ディレクトリ参照・空を含む場合は拒否する

- **ID**: UT-CFG-010
- **観点**: ディレクトリトラバーサル防止
- **実行手段**: junit
- **理由**: -

### 概要

`modelFile` が assets ディレクトリ直下のファイル名であることを強制し、パス操作を拒否することを確認する。

### 前提条件

- なし

### 入力

- `modelFile` = `".."` / `"../model.tflite"` / `"a/../b.tflite"` / `"sub/model.tflite"` / `"/model.tflite"` / `"sub\\model.tflite"`（JSON 上は `\\\\`）/ `"..\\model.tflite"` / `""` / `"   "` / `"model..tflite"`

### 期待結果

- すべて MODEL_INVALID で失敗（メッセージに `modelFile` を含む）
- 備考: `"model..tflite"` も `..` を含むため拒否される（現行仕様。誤検出を許容する保守的な検証）

## UT-CFG-011 labelsFile にパス区切り・親ディレクトリ参照・空を含む場合は拒否する

- **ID**: UT-CFG-011
- **観点**: ディレクトリトラバーサル防止
- **実行手段**: junit
- **理由**: -

### 概要

`labelsFile` にも UT-CFG-010 と同じ検証が適用されることを確認する（modelFile とは独立に検証される）。

### 前提条件

- なし

### 入力

- `labelsFile` = `".."` / `"../labels.txt"` / `"sub/labels.txt"` / `"/etc/passwd"` / `"sub\\labels.txt"` / `""` / `" "`（`modelFile` は正常値のまま）

### 期待結果

- すべて MODEL_INVALID で失敗（メッセージに `labelsFile` を含む）

## UT-CFG-012 通常のファイル名は受理する

- **ID**: UT-CFG-012
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

ドット・ハイフン・非 ASCII を含む通常のファイル名が誤って拒否されないことを確認する。

### 前提条件

- なし

### 入力

- `modelFile` = `"yolo26n.tflite"` / `"model.v1.tflite"` / `"model-int8_v2.tflite"` / `".hidden"` / `"モデル.tflite"`
- `labelsFile` = `"labels.txt"` / `"ラベル.txt"`

### 期待結果

- すべて解析に成功し、入力と同じ文字列が保持されること

## UT-CFG-013 JSON の構文が壊れている場合は MODEL_INVALID にする

- **ID**: UT-CFG-013
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

構文エラーの JSON が、例外を素通りさせず `AppException(MODEL_INVALID)` に変換され、原因（cause）が残ることを確認する。

### 前提条件

- なし

### 入力

- `"{"` / `"{\"name\":"` / `"not json"` / 標準 JSON の末尾の `}` を欠いたもの / 標準 JSON の後ろにゴミ文字列を付けたもの

### 期待結果

- すべて MODEL_INVALID で失敗
- `cause` が null でない（kotlinx.serialization の例外）こと
- メッセージが `model.json is invalid` で始まること

## UT-CFG-014 空文字列・空白のみ・JSON オブジェクトでない入力は拒否する

- **ID**: UT-CFG-014
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

ファイルが空、または最上位がオブジェクトでない場合に MODEL_INVALID になることを確認する。

### 前提条件

- なし

### 入力

- `""` / `"   "` / `"null"` / `"[]"` / `"123"` / `"\"text\""` / `"{}"`

### 期待結果

- すべて MODEL_INVALID で失敗（`{}` は必須キー欠落）

## UT-CFG-015 必須キーが 1 つでも欠けている場合は拒否する

- **ID**: UT-CFG-015
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### 概要

8 つの必須キーそれぞれを 1 つずつ欠落させ、すべて拒否されること（既定値で補われないこと）を確認する。

### 前提条件

- なし

### 入力

- 標準 JSON から次のキーを 1 つずつ除いた 8 通り（パラメータ化）: `name`, `version`, `modelFile`, `labelsFile`, `inputSize`, `inputLayout`, `outputFormat`, `maxDetections`

### 期待結果

- 8 通りすべてで MODEL_INVALID で失敗（メッセージに欠落キー名を含む）

## UT-CFG-016 未知のキーが含まれる場合は拒否する

- **ID**: UT-CFG-016
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

`ignoreUnknownKeys=false` により、キー名の打ち間違い（例: `inputsize`）が黙って無視されず検出されることを確認する。

### 前提条件

- なし

### 入力

- 標準 JSON に `"extra": 1` を追加
- 標準 JSON の `inputSize` を `inputsize`（小文字）に変更

### 期待結果

- どちらも MODEL_INVALID で失敗

## UT-CFG-017 値の型が違う場合は拒否する

- **ID**: UT-CFG-017
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

文字列・数値・null の型不一致が MODEL_INVALID になることを確認する。

### 前提条件

- なし

### 入力

- `inputSize` = `"640"`（文字列）/ `640.5` / `null` / `true`
- `maxDetections` = `"300"` / `3.5` / `null`
- `name` = `123` / `null` / `["a"]`
- `modelFile` = `null`

### 期待結果

- すべて MODEL_INVALID で失敗

## UT-CFG-018 inputLayout が未定義の値の場合は拒否する

- **ID**: UT-CFG-018
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

`inputLayout` の列挙値は大文字・小文字を含め厳密一致であることを確認する。

### 前提条件

- なし

### 入力

- `inputLayout` = `"nchw"` / `"NCWH"` / `""` / `"NCHW "` / `"CHW"`

### 期待結果

- すべて MODEL_INVALID で失敗

## UT-CFG-019 outputFormat が未対応の値の場合は拒否する

- **ID**: UT-CFG-019
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

MVP で未実装の出力形式（設計書 2-5: `raw_cxcywh_cls`）が MODEL_INVALID になることを確認する。

### 前提条件

- なし

### 入力

- `outputFormat` = `"raw_cxcywh_cls"` / `"END2END_XYXY_CONF_CLS"`（enum 名ではなくシリアル名が正）/ `""`

### 期待結果

- すべて MODEL_INVALID で失敗

## UT-CFG-020 同じ入力を繰り返し解析しても同じ結果になる

- **ID**: UT-CFG-020
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

`parse` が状態を持たず、同じ入力から等価な値を返す（成功・失敗とも）ことを確認する。

### 前提条件

- なし

### 入力

- 標準 JSON を 2 回、不正 JSON（`inputSize=31`）を 2 回

### 期待結果

- 標準 JSON の結果が `equals`（data class）で等しいこと
- 不正 JSON は 2 回とも同じ `errorCode` と同じメッセージで失敗すること
