# 単体テスト仕様書: ModelLoader

- 作成日: 2026-12-05
- 対象機能: 分類の中核（changes/20261205-classification-core）
- 対象: `inference/ModelLoader.kt`（`parseLabels`、`readMetadata`、`load` のテンソル検証、`LoadedModel`）
- インプット: 詳細設計書 2-4（ModelLoader）、3-2、5-1-1（NUM_THREADS=4）、5-2-3（`unknown` 禁止）、6-6（起動時の検証 3 点）

## 1. テスト方針

- `parseLabels` は Android 非依存の純粋な Kotlin のため、JUnit 5 のみで実行する（実行手段: junit）。
- `readMetadata` / `load` は `AssetManager` と `Interpreter` に依存するため、JUnit 5 + Robolectric + MockK で JVM 上で実行する（実行手段: junit）。
  - `AssetManager`: MockK で `open("models/<file>")` が `ByteArrayInputStream`（UTF-8）を返すようにする。`openFd` は、モデルのマップ用に Robolectric のテスト assets に置いた**ダミーの小ファイル**（非圧縮、数十バイト）を返すか、`IOException` を投げるようにする。
  - `Interpreter`: `mockkConstructor(Interpreter::class)` で生成を差し替え、`getInputTensor(0)` / `getOutputTensor(0)` に形状・データ型を返すモック `Tensor` を設定する。ネイティブの LiteRT ライブラリは読み込まない。
- 実モデル（`yolo26n.tflite`）を読み込んで推論する確認は、結合テスト（android-instrumented）で扱い、ここでは対象外とする。
- 失敗系の共通期待: `AppException` で `errorCode == MODEL_INVALID`（以降「MODEL_INVALID で失敗」）。

## 2. テストデータ方針

- 標準 `model.json`（model-config.md の標準 JSON と同一）を `ByteArray` として用意し、ケースごとに書き換える。
- ラベルは `"cat\ndog\nbird\n"` の 3 件を標準とする。80 クラス検査（UT-LOAD-011）のみリポジトリの `android/app/src/main/assets/models/labels.txt` を読む（読み取り専用）。
- Tensor のモック値: 標準入力 `[1,3,640,640]` FLOAT32、標準出力 `[1,300,6]` FLOAT32。
- すべてのテストで AssetManager・Interpreter のモックを新規に作る。

## 3. テストケース

### 3-1. parseLabels

## UT-LOAD-001 複数行のラベルを順序どおりに読み込む

- **ID**: UT-LOAD-001
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

1 行 1 ラベルの標準的なテキストから、行番号＝classId の順でリストが得られることを確認する。

### 前提条件

- なし

### 入力

- `"cat\ndog\nbird"`

### 期待結果

- `["cat","dog","bird"]`

## UT-LOAD-002 末尾の改行は無視する

- **ID**: UT-LOAD-002
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

ファイル末尾に改行がある（POSIX 標準の形）場合に、空ラベルが増えないことを確認する。

### 前提条件

- なし

### 入力

- `"cat\ndog\n"` / `"cat\ndog\n\n\n"` / `"cat\ndog\n   \n\t\n"`（末尾が空白のみの行）

### 期待結果

- いずれも `["cat","dog"]`

## UT-LOAD-003 CRLF 改行・前後の空白を取り除く

- **ID**: UT-LOAD-003
- **観点**: 文字コード・特殊文字
- **実行手段**: junit
- **理由**: -

### 概要

Windows 由来の `\r\n` と、行の前後の空白・タブが取り除かれることを確認する。内部の空白は保持される。

### 前提条件

- なし

### 入力

- `"cat\r\ndog\r\n"`、`"  cat \n\tdog\t\n"`、`"traffic light\nhot dog\n"`

### 期待結果

- 1・2 つ目は `["cat","dog"]`（`\r` が残らない）
- 3 つ目は `["traffic light","hot dog"]`（内部の空白は保持）

## UT-LOAD-004 空文字列は MODEL_INVALID

- **ID**: UT-LOAD-004
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

空のラベルファイルが拒否されることを確認する。

### 前提条件

- なし

### 入力

- `""`

### 期待結果

- MODEL_INVALID で失敗（メッセージに `empty` を含む）

## UT-LOAD-005 改行・空白だけのファイルは MODEL_INVALID

- **ID**: UT-LOAD-005
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

有効な行が 1 つもないファイルが「空」として拒否されることを確認する。

### 前提条件

- なし

### 入力

- `"\n"` / `"\n\n\n"` / `"   "` / `" \n\t\n"` / `"\r\n"`

### 期待結果

- すべて MODEL_INVALID で失敗（メッセージに `empty` を含む）

## UT-LOAD-006 途中に空行がある場合は MODEL_INVALID

- **ID**: UT-LOAD-006
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

ラベル間の空行は、classId のずれにつながるため拒否されることを確認する（先頭・中間・空白だけの行を含む）。

### 前提条件

- なし

### 入力

- `"\ncat\ndog"`（先頭が空行）/ `"cat\n\ndog"` / `"cat\n  \ndog"` / `"cat\n\n\ndog\n"`

### 期待結果

- すべて MODEL_INVALID で失敗（メッセージに `blank line` を含む）

## UT-LOAD-007 unknown を含む場合は MODEL_INVALID（大文字小文字・空白を問わない）

- **ID**: UT-LOAD-007
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

予約語 `unknown` がラベルに含まれると拒否されることを確認する。

### 前提条件

- なし

### 入力

- `"unknown"` / `"cat\nunknown\ndog"` / `"cat\ndog\nunknown"`（最終行）/ `"unknown\ncat"`（先頭）/ `"Unknown"` / `"UNKNOWN"` / `"  unknown  "` / `"cat\nUnKnOwN\n"`

### 期待結果

- すべて MODEL_INVALID で失敗（メッセージに `reserved` を含む）

## UT-LOAD-008 unknown を部分的に含むだけのラベルは許可する

- **ID**: UT-LOAD-008
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

予約語との完全一致のみが禁止であり、似た名前が誤って拒否されないことを確認する。

### 前提条件

- なし

### 入力

- `"unknown_object\nunknowns\nnot unknown\nunknow"`

### 期待結果

- 4 件がそのまま返る

## UT-LOAD-009 日本語など非 ASCII のラベルを保持する

- **ID**: UT-LOAD-009
- **観点**: 文字コード・特殊文字
- **実行手段**: junit
- **理由**: -

### 概要

マルチバイト文字・絵文字を含むラベルが変形せずに保持されることを確認する（独自モデル差し替え時を想定）。

### 前提条件

- なし

### 入力

- `"ねこ\n犬\n🐦\n"`

### 期待結果

- `["ねこ","犬","🐦"]`

## UT-LOAD-010 1 ラベルだけのファイルも受理する

- **ID**: UT-LOAD-010
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

最小構成（1 行）が受理されることを確認する。

### 前提条件

- なし

### 入力

- `"person"` / `"person\n"`

### 期待結果

- どちらも `["person"]`

## UT-LOAD-011 同梱の labels.txt は COCO 80 クラスで unknown を含まない

- **ID**: UT-LOAD-011
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

リポジトリの同梱ファイルが `parseLabels` を通り、設計書 5-2-3 の記述どおりであることを静的に確認する。ファイルの差し替え・Git LFS ポインタ化・改行の乱れを早期に検知する。

### 前提条件

- Gradle のテスト実行時の作業ディレクトリから `src/main/assets/models/labels.txt` を読めること

### 入力

- 同梱の `labels.txt` の全文

### 期待結果

- 件数が 80、先頭が `person`、末尾が `toothbrush`
- `unknown` を含まず、空要素・重複がない

### 3-2. readMetadata

## UT-LOAD-012 model.json と labels を読み、設定とラベルを返す

- **ID**: UT-LOAD-012
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

`readMetadata()` が `models/model.json` と、その `labelsFile` を読み、設定とラベルを組にして返すことを確認する。

### 前提条件

- AssetManager モック: `models/model.json`（標準）と `models/labels.txt`（3 ラベル）

### 入力

- `ModelLoader(assets).readMetadata()`

### 期待結果

- 設定の `name`・`inputSize` などが標準 JSON と一致
- ラベルが `["cat","dog","bird"]`
- 開いたアセットが `models/model.json` と `models/labels.txt` のみ（モデル本体は開かない）

## UT-LOAD-013 labelsFile に指定した名前のファイルを読む

- **ID**: UT-LOAD-013
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`labelsFile` が `labels.txt` 以外のとき、その名前のファイルが読まれることを確認する。assetDir を変更した場合もその下を読む。

### 前提条件

- AssetManager モック: `labelsFile="my_labels.txt"` の model.json と `models/my_labels.txt`。別ケースで `assetDir="custom"`

### 入力

- `readMetadata()`（`ModelLoader(assets)` と `ModelLoader(assets, "custom")`）

### 期待結果

- 指定した名前のラベルが返る
- 2 つ目は `custom/model.json`、`custom/my_labels.txt` を開く

## UT-LOAD-014 model.json またはラベルファイルが存在しない場合は MODEL_INVALID

- **ID**: UT-LOAD-014
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

アセットの読み込み時の `IOException` が `MODEL_INVALID` に変換され、原因が `cause` に残ることを確認する。

### 前提条件

- AssetManager モックが `open` で `FileNotFoundException`（`IOException`）を投げる

### 入力

- A: `model.json` が存在しない
- B: `model.json` は標準、`labels.txt` が存在しない

### 期待結果

- A・B とも MODEL_INVALID で失敗、`cause` が `IOException`、メッセージに該当ファイル名を含む

## UT-LOAD-015 model.json またはラベルの内容が不正な場合は MODEL_INVALID

- **ID**: UT-LOAD-015
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

`ModelConfig.parse` / `parseLabels` の失敗が、そのまま `MODEL_INVALID` として伝わることを確認する（詳細は UT-CFG・UT-LOAD-004〜007）。

### 前提条件

- AssetManager モック

### 入力

- A: `model.json` が不正（`"{"`）
- B: ラベルファイルが空
- C: ラベルに `unknown` を含む
- D: `model.json` の `labelsFile` が `"../x"`（読み込みに進まない）

### 期待結果

- すべて MODEL_INVALID で失敗
- D では `labelsFile` のアセットを開こうとしない

## UT-LOAD-016 日本語を含むラベルファイルを UTF-8 で読む

- **ID**: UT-LOAD-016
- **観点**: 文字コード・特殊文字
- **実行手段**: junit
- **理由**: -

### 概要

ラベルファイルが端末の既定の文字コードではなく UTF-8 として読まれることを確認する。

### 前提条件

- AssetManager モック: ラベルを UTF-8 バイト列（`"ねこ\n犬\n"`）で返す

### 入力

- `readMetadata()`

### 期待結果

- ラベルが `["ねこ","犬"]`

### 3-3. load（テンソル検証）

## UT-LOAD-017 入出力テンソルが一致するモデルを LoadedModel として返す（NCHW / NHWC）

- **ID**: UT-LOAD-017
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

検証に合格した場合に `LoadedModel` が返り、config・labels・interpreter を保持することを確認する。

### 前提条件

- Robolectric、`mockkConstructor(Interpreter)`、`openFd` はダミーファイルを返す（マップ可能）
- 入力テンソル: NCHW 設定は `[1,3,640,640]`、NHWC 設定は `[1,640,640,3]`（いずれも FLOAT32）。出力は `[1,300,6]` FLOAT32

### 入力

- `load()`（`inputLayout=NCHW` の model.json と、`NHWC` の model.json の 2 通り）

### 期待結果

- 例外なし。`LoadedModel.config` の `inputLayout` がそれぞれ NCHW / NHWC
- `labels` が標準ラベル、`interpreter` がモックと同一
- `Interpreter` が 1 回だけ生成される

## UT-LOAD-018 入力テンソルの形状がレイアウト・inputSize と一致しない場合は MODEL_INVALID

- **ID**: UT-LOAD-018
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

入力の形状不一致を検出することを確認する。

### 前提条件

- UT-LOAD-017 と同じ構成。出力テンソルは正常

### 入力

- config は NCHW / 640 に対し、入力テンソルが次のとき
  - `[1,640,640,3]`（レイアウト違い）
  - `[1,3,320,320]`（サイズ違い）
  - `[1,3,640,480]`（非正方形）
  - `[3,640,640]`（次元数違い）
  - `[1,3,640,640,1]`（次元数違い）
- 逆に config が NHWC に対し、入力テンソルが `[1,3,640,640]`

### 期待結果

- すべて MODEL_INVALID で失敗
- メッセージに `input tensor`、実際の形状、期待する形状を含む

## UT-LOAD-019 入力テンソルのデータ型が FLOAT32 でない場合は MODEL_INVALID

- **ID**: UT-LOAD-019
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

量子化モデル（INT8 / UINT8）などの型違いを検出することを確認する。

### 前提条件

- 入力形状は正常、出力は正常

### 入力

- 入力テンソルの dataType = `UINT8` / `INT8` / `FLOAT16`

### 期待結果

- すべて MODEL_INVALID で失敗（メッセージに型名を含む）

## UT-LOAD-020 出力テンソルの形状が [1, maxDetections, 6] でない場合は MODEL_INVALID

- **ID**: UT-LOAD-020
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

`nms=False` 忘れ（`[1,84,8400]`）、列数違い、maxDetections 違いを検出することを確認する。

### 前提条件

- 入力は正常。config の `maxDetections=300`

### 入力

- 出力テンソル = `[1,84,8400]` / `[1,300,5]` / `[1,300,7]` / `[1,100,6]` / `[300,6]` / `[1,300,6,1]`

### 期待結果

- すべて MODEL_INVALID で失敗（メッセージに `output tensor` を含む）

## UT-LOAD-021 出力テンソルのデータ型が FLOAT32 でない場合は MODEL_INVALID

- **ID**: UT-LOAD-021
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

出力が FLOAT32 以外のとき検出することを確認する。

### 前提条件

- 入力・出力の形状は正常

### 入力

- 出力 dataType = `UINT8` / `INT8` / `FLOAT16`

### 期待結果

- すべて MODEL_INVALID で失敗

## UT-LOAD-022 検証に失敗したときは Interpreter を閉じてから例外を送出する

- **ID**: UT-LOAD-022
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

不合格モデルのためにネイティブ資源（Interpreter）が漏れないことを確認する。

### 前提条件

- 入力テンソルが不正になるモック（UT-LOAD-018 の 1 件）と、出力テンソルが不正になるモック（UT-LOAD-020 の 1 件）

### 入力

- `load()`

### 期待結果

- `interpreter.close()` がそれぞれ 1 回呼ばれる
- MODEL_INVALID の `AppException` が送出される

## UT-LOAD-023 Interpreter を生成できない場合は MODEL_INVALID

- **ID**: UT-LOAD-023
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

モデルのバイト列が壊れている場合などの `IllegalArgumentException` が `MODEL_INVALID` になることを確認する。

### 前提条件

- `mockkConstructor(Interpreter)` が生成時に `IllegalArgumentException("bad model")` を投げる

### 入力

- `load()`

### 期待結果

- MODEL_INVALID で失敗、メッセージに `cannot create interpreter` を含み、`cause` が元の例外

## UT-LOAD-024 モデルファイルをマップできない場合は MODEL_INVALID

- **ID**: UT-LOAD-024
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

モデルが assets に存在しない・圧縮されている・Git LFS のポインタのまま、などで `openFd` が `IOException` を投げたとき、`MODEL_INVALID` になることを確認する。

### 前提条件

- AssetManager モック: `openFd` が `FileNotFoundException`（圧縮アセット相当）を投げる

### 入力

- `load()`

### 期待結果

- MODEL_INVALID で失敗、メッセージに `cannot map` とファイル名を含む
- `Interpreter` は生成されない

## UT-LOAD-025 メタデータが不正ならモデル本体を読まない

- **ID**: UT-LOAD-025
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`model.json` やラベルが不正なとき、重いモデルのマップ・Interpreter 生成に進まないことを確認する。

### 前提条件

- AssetManager モック: `model.json` が不正

### 入力

- `load()`

### 期待結果

- MODEL_INVALID で失敗
- `openFd` が呼ばれず、`Interpreter` が生成されない

## UT-LOAD-026 LoadedModel.close は Interpreter を閉じ、定数が設計値どおり

- **ID**: UT-LOAD-026
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`LoadedModel.close()` が interpreter を 1 回閉じること、および設計書 5-1-1 の定数（NUM_THREADS=4）・既定のアセット位置が固定されていることを確認する。

### 前提条件

- MockK の Interpreter

### 入力

- `LoadedModel(config, labels, interpreter).close()`
- `ModelLoader.NUM_THREADS`、`DEFAULT_ASSET_DIR`、`MODEL_JSON`

### 期待結果

- `interpreter.close()` が 1 回
- `NUM_THREADS == 4`、`DEFAULT_ASSET_DIR == "models"`、`MODEL_JSON == "model.json"`
