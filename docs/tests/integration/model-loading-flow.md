# 結合テスト仕様書: モデル読み込みフロー（APK assets → ModelLoader → 検証）

- 作成日: 2026-12-05
- 対象機能: 分類の中核（`changes/20261205-classification-core/tasklist.md` T4・T5・T11）
- 入力設計書: `docs/specs/basic-design.md`（5-2 FILE-01）、`docs/specs/detailed-design.md`（4-3、6-6）
- ケース ID 接頭辞: `IT-MDL-`

## 1. テスト方針

- 結合点: APK の assets（`models/` の 3 ファイル）→ `AssetManager` → `ModelLoader`（`model.json` 解析・ラベル解析・メモリマップ・Interpreter 生成・テンソル形状検証）。
- 正常系は実 APK・実モデルで確認する。異常系（不整合）は、`ModelLoader(assets, assetDir)` の `assetDir` を差し替えて、テスト専用の assets ディレクトリに置いた不正な一式を読ませる。
- `ModelConfig` や `parseLabels` の入力パターン網羅は単体テスト（junit）で担保済み。ここでは「実ファイル・実 APK を通したときのエラーコードの伝播（`MODEL_INVALID`）と、失敗後の回復」を確認する。
- 実行手段はすべて `android-instrumented`。

## 2. テスト対象範囲

| 区分 | 内容 |
| --- | --- |
| 対象 | `ModelLoader.readMetadata` / `load`、`ModelConfig`、APK のパッケージング設定（`noCompress`）、メモリマップ、テンソル検証 |
| 対象外（単体で担保） | `ModelConfig.parse` の値検証の全パターン、`parseLabels` の全パターン |
| 対象外（別フロー） | 画面への表示（`model-info-screen-flow.md`）、分類結果（`classification-flow.md`） |
| 持ち越し | モデル差し替え（独自モデル）の総合確認 |

## 3. テスト環境方針

- Android エミュレータ `snapsort_api35` または実機。
- 正常系はアプリ本体（debug APK）の assets をそのまま読む（`targetContext.assets`）。
- 異常系の fixture は、テスト専用の assets ディレクトリ（`androidTest` 側。例: `models-invalid-<ケース名>/`）に、テスト実行前に生成する。モデル本体（約数 MB）は、リポジトリにコミットせず、実モデルからのコピーを Gradle タスクまたはテストの準備処理で作る。生成方法は実装側に委ねる。
- ネットワーク不要。

## 4. テストデータ方針

| データ | 内容 |
| --- | --- |
| 正常一式 | `android/app/src/main/assets/models/`（`model.json`: name `yolo26n-coco`、version `1`、inputSize 640、NCHW、`end2end_xyxy_conf_cls`、maxDetections 300） |
| 不正一式 | 正常一式を元に、1 ケース 1 箇所だけ書き換えたもの（IT-MDL-006〜013 に記載） |
| 後始末 | 生成した fixture は、テスト終了時に削除する。何度実行しても同じ結果になる |

## 5. テストケース一覧

| ID | 観点 | 実行手段 | 内容 |
| --- | --- | --- | --- |
| IT-MDL-001 | 正常系シナリオ | android-instrumented | APK の assets から実モデル一式を読み込める |
| IT-MDL-002 | データ形式整合性 | android-instrumented | 実モデルのテンソル形状が `model.json` と一致する |
| IT-MDL-003 | データ形式整合性 | android-instrumented | `labels.txt` が COCO 80 クラスで妥当 |
| IT-MDL-004 | 設定値差異 | android-instrumented | `.tflite` が APK 内で非圧縮・実体あり（`noCompress`） |
| IT-MDL-005 | 再処理整合性 | android-instrumented | 読み込み・解放を繰り返せる（メモリマップ） |
| IT-MDL-006 | バリデーションエラー伝播 | android-instrumented | 入力サイズ不一致の `model.json` → `MODEL_INVALID` |
| IT-MDL-007 | バリデーションエラー伝播 | android-instrumented | `maxDetections` 不一致 → `MODEL_INVALID` |
| IT-MDL-008 | バリデーションエラー伝播 | android-instrumented | `inputLayout` 不一致（NHWC） → `MODEL_INVALID` |
| IT-MDL-009 | バリデーションエラー伝播 | android-instrumented | 未対応の `outputFormat` → `MODEL_INVALID` |
| IT-MDL-010 | バリデーションエラー伝播 | android-instrumented | ラベルに `unknown` を含む → `MODEL_INVALID` |
| IT-MDL-011 | バリデーションエラー伝播 | android-instrumented | ラベルが空・空行を含む → `MODEL_INVALID` |
| IT-MDL-012 | 設定値差異 | android-instrumented | `modelFile` が存在しない → `MODEL_INVALID` |
| IT-MDL-013 | 外部サービス障害（資産破損） | android-instrumented | `.tflite` が壊れている（Git LFS ポインタ等） → `MODEL_INVALID` |
| IT-MDL-014 | 再処理整合性 | android-instrumented | 検証失敗の後に正常一式を読み込める |
| IT-MDL-015 | ログ・監査 | android-instrumented | エラーに原因（どのファイル・どの形状か）が含まれる |

---

## IT-MDL-001 実 assets からの読み込み

- **ID**: IT-MDL-001
- **観点**: 正常系シナリオ
- **実行手段**: android-instrumented
- **理由**: -

### 概要
APK に同梱されたモデル一式を `ModelLoader` が読み込み、`ModelConfig`・ラベル・Interpreter が得られること（FILE-01、F-10）。
### 前提条件
- debug APK がエミュレータにインストールされ、assets に 3 ファイルがある。
### 入力
- 既定の `assetDir`（`models`）
### 手順
1. `ModelLoader(targetContext.assets).readMetadata()` を呼ぶ。
2. `ModelLoader(...).load()` を呼ぶ。
3. 得られた `LoadedModel` を `close()` する。
### 期待結果
- 手順 1: `name` が `yolo26n-coco`、`version` が `1`、`inputSize` が 640、ラベル数が 80。
- 手順 2: `LoadedModel`（config・labels・interpreter）が得られ、例外が発生しない。
- 手順 3: 例外が発生しない。

## IT-MDL-002 テンソル形状の整合

- **ID**: IT-MDL-002
- **観点**: データ形式整合性
- **実行手段**: android-instrumented
- **理由**: -

### 概要
実モデルの入出力テンソルが、設計（6-6）と `model.json` に一致すること。モデルの書き出し（`export_model.py`）と設定ファイルの乖離を検知する。
### 前提条件
- IT-MDL-001 と同じ。
### 入力
- 既定の一式
### 手順
1. `load()` で得た Interpreter から、入力テンソル 0 と出力テンソル 0 の形状・データ型を取得する。
### 期待結果
- 入力が `[1, 3, 640, 640]`・FLOAT32。
- 出力が `[1, 300, 6]`・FLOAT32。
- 入力が 1 本、出力が 1 本（`getInputTensorCount` / `getOutputTensorCount` が 1）。

## IT-MDL-003 ラベルファイルの整合

- **ID**: IT-MDL-003
- **観点**: データ形式整合性
- **実行手段**: android-instrumented
- **理由**: -

### 概要
APK 内の `labels.txt` が、行番号＝クラス ID の COCO 80 クラスで、`unknown` を含まないこと。
### 前提条件
- IT-MDL-001 と同じ。
### 入力
- 既定の一式
### 手順
1. `readMetadata()` でラベル一覧を取得する。
### 期待結果
- 80 件。先頭が `person`、末尾が `toothbrush`、`bus`（ID 5）、`car`（ID 2）の位置が COCO の並びと一致する。
- 空文字・重複・`unknown` がない。

## IT-MDL-004 APK 内の非圧縮と実体

- **ID**: IT-MDL-004
- **観点**: 設定値差異
- **実行手段**: android-instrumented
- **理由**: -

### 概要
`androidResources.noCompress += "tflite"` が効いており、モデルが APK 内で非圧縮（メモリマップ可能）で、Git LFS のポインタではなく実体であること。
### 前提条件
- debug APK からの assets を使う。
### 入力
- `models/yolo26n.tflite`
### 手順
1. `assets.openFd("models/yolo26n.tflite")` を呼ぶ（圧縮されていると例外になる）。
2. `declaredLength` を取得する。
### 期待結果
- `openFd` が例外なく成功する。
- `declaredLength` が 1 MB 以上（LFS ポインタ数百バイトではない）。

## IT-MDL-005 繰り返しの読み込み・解放

- **ID**: IT-MDL-005
- **観点**: 再処理整合性
- **実行手段**: android-instrumented
- **理由**: -

### 概要
一括処理ごとにモデルを読み込んで解放する運用（4-3）で、メモリマップや Interpreter の解放漏れが起きないこと。
### 前提条件
- IT-MDL-001 と同じ。
### 入力
- 既定の一式
### 手順
1. `load()` → `close()` を 20 回繰り返す。
2. 毎回の所要時間を記録する。
### 期待結果
- 20 回とも例外が発生しない。
- 所要時間（中央値・最大値）がログに記録される。後半が前半の 3 倍を超えない。

## IT-MDL-006 入力サイズの不一致

- **ID**: IT-MDL-006
- **観点**: バリデーションエラー伝播
- **実行手段**: android-instrumented
- **理由**: -

### 概要
`model.json` の `inputSize` が実モデル（640）と違うとき、`MODEL_INVALID` で止まること。
### 前提条件
- 不正一式 A: 正常一式のコピーで、`inputSize` だけ 320 にしたもの。
### 入力
- 不正一式 A の `assetDir`
### 手順
1. `ModelLoader(testAssets, assetDirA).load()` を呼ぶ。
### 期待結果
- `AppException` で、エラーコードが `MODEL_INVALID`。
- メッセージに、実モデルの入力形状と期待形状が含まれる。

## IT-MDL-007 maxDetections の不一致

- **ID**: IT-MDL-007
- **観点**: バリデーションエラー伝播
- **実行手段**: android-instrumented
- **理由**: -

### 概要
`maxDetections` が実モデルの出力（300）と違うとき、`MODEL_INVALID` になること。
### 前提条件
- 不正一式 B: `maxDetections` だけ 100 にしたもの。
### 入力
- 不正一式 B
### 手順
1. `load()` を呼ぶ。
### 期待結果
- `MODEL_INVALID`。メッセージに出力形状 `[1, 300, 6]` と期待 `[1, 100, 6]` が含まれる。

## IT-MDL-008 入力レイアウトの不一致

- **ID**: IT-MDL-008
- **観点**: バリデーションエラー伝播
- **実行手段**: android-instrumented
- **理由**: -

### 概要
`inputLayout` が NHWC と書かれているのに、実モデルが NCHW のとき、`MODEL_INVALID` になること。
### 前提条件
- 不正一式 C: `inputLayout` だけ `NHWC` にしたもの。
### 入力
- 不正一式 C
### 手順
1. `load()` を呼ぶ。
### 期待結果
- `MODEL_INVALID`。

## IT-MDL-009 未対応の出力形式

- **ID**: IT-MDL-009
- **観点**: バリデーションエラー伝播
- **実行手段**: android-instrumented
- **理由**: -

### 概要
未実装の `outputFormat`（例: `raw_cxcywh_cls`）が指定されたとき、推論に進まず `MODEL_INVALID` になること（detailed-design 2-5）。
### 前提条件
- 不正一式 D: `outputFormat` を `raw_cxcywh_cls` にしたもの。
### 入力
- 不正一式 D
### 手順
1. `readMetadata()` と `load()` を、それぞれ呼ぶ。
### 期待結果
- どちらも `MODEL_INVALID`（Interpreter が生成された場合は閉じられている）。

## IT-MDL-010 ラベルに予約語を含む

- **ID**: IT-MDL-010
- **観点**: バリデーションエラー伝播
- **実行手段**: android-instrumented
- **理由**: -

### 概要
`labels.txt` に `unknown`（大文字小文字を問わない）が含まれるとき、`MODEL_INVALID` になること。
### 前提条件
- 不正一式 E: ラベルの 1 行を `Unknown` にしたもの。
### 入力
- 不正一式 E
### 手順
1. `readMetadata()` を呼ぶ。
### 期待結果
- `MODEL_INVALID`（メッセージに `unknown` が予約語であることが含まれる）。

## IT-MDL-011 ラベルファイルが空・空行を含む

- **ID**: IT-MDL-011
- **観点**: バリデーションエラー伝播
- **実行手段**: android-instrumented
- **理由**: -

### 概要
ラベルが 0 件、または途中に空行があるとき、`MODEL_INVALID` になること（行番号＝クラス ID がずれるため）。末尾の空行だけは許容する。
### 前提条件
- 不正一式 F1: 空ファイル。F2: 途中に空行あり。F3: 末尾に空行のみ追加（正常）。
### 入力
- F1、F2、F3
### 手順
1. それぞれで `readMetadata()` を呼ぶ。
### 期待結果
- F1・F2 は `MODEL_INVALID`。
- F3 は成功し、ラベル数が 80 のまま。

## IT-MDL-012 モデルファイルが存在しない

- **ID**: IT-MDL-012
- **観点**: 設定値差異
- **実行手段**: android-instrumented
- **理由**: -

### 概要
`model.json` の `modelFile` が assets に存在しないとき、ファイルが見つからない例外ではなく `MODEL_INVALID` になること。
### 前提条件
- 不正一式 G: `modelFile` を存在しない名前にしたもの。
### 入力
- 不正一式 G
### 手順
1. `readMetadata()` と `load()` を呼ぶ。
### 期待結果
- `readMetadata()` は成功する（モデル本体は読まない）。
- `load()` は `MODEL_INVALID`（メッセージに対象のファイル名）。

## IT-MDL-013 モデルファイルの破損

- **ID**: IT-MDL-013
- **観点**: 外部サービス障害（資産破損）
- **実行手段**: android-instrumented
- **理由**: -

### 概要
`.tflite` が Git LFS のポインタ（テキスト数行）や 0 バイト・途中切れのとき、Interpreter の生成失敗が `MODEL_INVALID` に変換されること。
### 前提条件
- 不正一式 H1: `.tflite` が LFS ポインタ形式のテキスト。H2: 0 バイト。H3: 実モデルの先頭 1 KB だけ。
### 入力
- H1、H2、H3
### 手順
1. それぞれで `load()` を呼ぶ。
### 期待結果
- すべて `AppException`（`MODEL_INVALID`）。`IllegalArgumentException` や `BufferUnderflowException` が漏れない。

## IT-MDL-014 失敗後の回復

- **ID**: IT-MDL-014
- **観点**: 再処理整合性
- **実行手段**: android-instrumented
- **理由**: -

### 概要
検証に失敗した後でも、同じプロセスで正常一式を読み込めること（モデルの不備が直ったあとの再実行）。
### 前提条件
- 不正一式 A（IT-MDL-006）と正常一式。
### 入力
- 不正一式 A、続いて正常一式
### 手順
1. 不正一式 A で `load()` を呼び、失敗させる。
2. 正常一式で `load()` を呼び、`IT-CLS-001` と同じ画像を 1 枚分類する。
### 期待結果
- 手順 1 は `MODEL_INVALID`。
- 手順 2 は成功し、`bus` になる（前回の失敗がネイティブ資源に影響しない）。

## IT-MDL-015 エラー内容の追跡性

- **ID**: IT-MDL-015
- **観点**: ログ・監査
- **実行手段**: android-instrumented
- **理由**: -

### 概要
`MODEL_INVALID` の原因が、メッセージから特定できること（運用者・開発者が原因を追える）。
### 前提条件
- IT-MDL-006、010、012、013 の不正一式。
### 入力
- 各不正一式
### 手順
1. 各ケースで投げられた `AppException` のメッセージを収集する。
### 期待結果
- 形状不一致ではテンソルの形状・型、ラベル不正では理由（空・空行・予約語）、ファイル欠落・破損では対象ファイル名がメッセージに含まれる。
- いずれもコードは `MODEL_INVALID`。
