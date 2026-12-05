# 基本設計書テンプレート

> 記入例は「Android 端末内リアルタイム物体検出アプリ（React Native + Kotlin ネイティブモジュール）」。サーバ側に業務ロジック・DB を持たず、推論はすべて利用者の Android 端末内で行う構成を想定している。サーバAPI・DB・バッチを持つシステムでは、該当セクションを通常どおり記述する。

## 1. アーキテクチャ設計

### 1-1. システム構成

利用者は Google Play（または APK 直接配布）からアプリをインストールする。アプリ本体（JS バンドル・ネイティブコード・モデル重み）はすべて APK に同梱され、以降の推論は端末内で完結するオンデバイス完結型構成。React Native（TypeScript）層は画面・状態管理・検出枠の描画のみを担い、カメラフレームの取得と推論は Kotlin ネイティブモジュール（CameraX + LiteRT / TensorFlow Lite）で実行する。JS ⇔ Kotlin 間は TurboModule（New Architecture）で接続し、カメラ映像は Fabric ネイティブコンポーネントとして表示する。

[mermaid で表現しきれない場合は draw.io 等で作成する。]

```mermaid
graph TB
  subgraph Store[配布（Google Play / APK）]
    Apk[APK / AAB\nJS バンドル・ネイティブコード・モデル重み]
  end

  subgraph Device[利用者の Android 端末]
    subgraph JS[JS スレッド（Hermes）]
      RN[React Native UI\nTypeScript]
    end
    subgraph Native[ネイティブ（Kotlin）]
      View[CameraPreviewView\nFabric コンポーネント]
      Module[DetectorModule\nTurboModule]
      Engine[YoloDetector\nLiteRT 推論・NMS]
      Cam[CameraX\nPreview / ImageAnalysis]
      Assets[assets/\nyolov8n.tflite]
    end
  end

  Apk -->|インストール| Device
  RN -->|props / コマンド| View
  RN -->|init / detectImage| Module
  Module --> Engine
  Engine -->|読み込み| Assets
  Cam -->|映像フレーム（YUV）| Engine
  Cam --> View
  Engine -->|onDetections イベント| RN
```

### 1-2. ソフトウェア構成

| コンポーネント | 製品・技術 | バージョン | 役割 |
| --- | --- | --- | --- |
| UI フレームワーク | React Native（New Architecture: Fabric / TurboModules） | 0.76.x | 画面描画・状態管理・検出枠の重畳表示 |
| JS エンジン | Hermes | RN 同梱 | JS 実行 |
| ネイティブ言語 | Kotlin | 2.0.x | カメラ制御・推論・ネイティブモジュール実装 |
| カメラ | CameraX（camera-core / camera-camera2 / camera-view） | 1.4.x | プレビュー表示・解析用フレーム取得 |
| 推論エンジン | LiteRT（TensorFlow Lite）+ GPU Delegate（任意） | 1.x | YOLOv8n の推論 |
| 並列実行 | Kotlin Coroutines / CameraX Analyzer 専用 Executor | 1.8.x | 推論を UI・JS スレッドから分離 |
| JS⇔ネイティブ ブリッジ | TurboModule（Codegen）/ RCTEventEmitter | — | 関数公開・検出結果のイベント通知 |
| ビルド | Gradle（Android Gradle Plugin）/ Metro | AGP 8.x | APK・AAB ビルド、JS バンドル |
| 実行環境 | Android | minSdk 26 / targetSdk 35 | 動作対象 OS |
| 言語（UI） | TypeScript | 5.x | React Native 側の実装 |

### 1-3. ネットワーク構成

実行時の通信は行わない（モデル重みは APK 同梱）。カメラ映像・推論結果は端末外へ送信しない。`AndroidManifest.xml` に `INTERNET` パーミッションを宣言せず、必要なパーミッションは `CAMERA` と画像選択用（Photo Picker を使う場合は不要）のみとする。

[mermaid で表現しきれない場合は draw.io 等で作成する。]

```mermaid
graph LR
  Dev[開発者] -->|AAB アップロード| Play[Google Play]
  Play -->|インストール・更新| User[利用者の Android 端末]
  User -.->|映像・推論結果は送信しない| X[外部]
```

### 1-4. アプリケーション機能構成

| ID | 機能名 | 概要 | 実装方式 |
| --- | --- | --- | --- |
| F-01 | モデル初期化 | assets からモデル重みを読み込み、推論可能な状態にする | TurboModule + Kotlin |
| F-02 | カメラリアルタイム検出 | カメラ映像のフレームごとに物体検出し、枠とラベルを重畳表示 | 画面 + CameraX + Kotlin 推論 |
| F-03 | 静止画検出 | 端末の画像を選択して物体検出を行う | 画面 + TurboModule + Kotlin 推論 |
| F-04 | 検出領域の切り出し表示 | 検出された各物体の領域を個別に切り出して表示 | 画面（RN）+ Kotlin（切り出し） |

### 1-5. 技術スタック

プロジェクト固有のツール選定の正本。テスト／自動化ツールもここに記載する（CLAUDE.md には書かない）。

| 区分 | 採用技術 | 備考 |
| --- | --- | --- |
| 言語 | TypeScript 5 / Kotlin 2 | |
| UI | React Native 0.76（New Architecture 有効） | `newArchEnabled=true` |
| ネイティブ | Kotlin + CameraX + LiteRT | `android/app/src/main/java/.../detector/` |
| 推論モデル | YOLOv8n（TFLite 形式、float16 量子化） | `android/app/src/main/assets/yolov8n.tflite` |
| データストア | なし（モデル重みは APK 同梱） | |
| 単体テスト（実行手段・ネイティブ側） | junit（JUnit 5 + Robolectric、`./gradlew testDebugUnitTest`） | 前処理・デコード・NMS 等の Kotlin ロジック |
| 単体・結合テスト（実行手段・UI 側） | jest（Jest + React Native Testing Library） | RN コンポーネント・TurboModule はモック |
| 結合テスト（実行手段・端末上） | android-instrumented（`./gradlew connectedDebugAndroidTest`） | 実モデルでの読み込み⇔推論の連携 |
| 総合・画面連携テスト（実行手段） | Maestro | エミュレータ／実機で実行（エミュレータの仮想カメラを使用） |
| 型検査 / Lint / フォーマッタ | tsc / ESLint / Prettier / ktlint / Android Lint | 編集後フックで ktlint を検査 |
| CI / デプロイ | GitHub Actions（Gradle ビルド・テスト）→ Google Play（内部テストトラック） | |

> テストレベル（単体・結合・総合）と実行ツールは1対1ではない。ツールは各テストケースの実行手段として選ぶ（テストレベルの構成は技術スタックに依存しない）。

---

## 2. 画面設計

### 2-1. 画面一覧

| ID | 画面名 | 概要 | 遷移元 | 遷移先 |
| --- | --- | --- | --- | --- |
| SCR-01 | カメラ検出画面 | カメラ映像にリアルタイムで検出枠を重畳表示 | SCR-02 | SCR-02 |
| SCR-02 | 画像検出画面（初期表示） | 画像を選択して検出し、検出領域を切り出し表示 | — | SCR-01 |

> 2画面は下部タブ（「Live Camera」／「Upload Image」）で切り替える。切替時は検出結果と選択画像をクリアし、カメラはカメラ検出画面が非表示の間停止する。

### 2-2. 画面遷移

```mermaid
flowchart LR
  SCR-02[画像検出画面] -->|Live Camera タブ| SCR-01[カメラ検出画面]
  SCR-01 -->|Upload Image タブ| SCR-02
```

### 2-3. 画面仕様

#### SCR-01: カメラ検出画面

**表示項目**

| 項目名 | 種別 | 説明 | 入力チェック |
| --- | --- | --- | --- |
| カメラ映像 | CameraPreviewView（ネイティブ） | 背面カメラ（`CameraSelector.DEFAULT_BACK_CAMERA`）の映像 | — |
| 検出枠 | オーバーレイ（View） | 正規化座標（0〜1）をプレビューサイズに掛けて配置した矩形 | — |
| ラベル | Text | COCO クラス名と信頼度（例: `person 87%`） | — |
| 状態表示 | Text | モデル読込中／検出中／エラー | — |

**処理内容**

| アクション | トリガー | 処理内容 |
| --- | --- | --- |
| 権限確認 | 画面表示 | `CAMERA` 権限を確認し、未許可なら要求する。拒否時はエラーメッセージと設定画面への導線を表示する |
| 初期化 | アプリ起動 | `DetectorModule.init()` を呼ぶ。Promise 解決までは「モデル読込中」を表示する |
| フレーム検出 | 初期化完了かつ画面表示中 | CameraX `ImageAnalysis`（`STRATEGY_KEEP_ONLY_LATEST`、640×480）で取得したフレームを Kotlin 側で推論する。処理中のフレームは最大1枚（遅れたフレームは破棄） |
| 結果表示 | `onDetections` イベント受信 | 検出枠とラベルを再描画する |
| 停止 | 画面非表示 / アプリがバックグラウンド | カメラのバインドを解除し推論を停止する（Lifecycle 連動） |

---

#### SCR-02: 画像検出画面

**表示項目**

| 項目名 | 種別 | 説明 | 入力チェック |
| --- | --- | --- | --- |
| 画像選択 | ボタン（Photo Picker） | 検出対象の画像を選択 | 画像形式（`image/*`）のみ |
| 入力画像 | Image + オーバーレイ | 選択した画像と検出枠を表示 | — |
| 切り出し一覧 | FlatList（Image） | 検出された物体ごとの切り出し画像とラベル | — |

**処理内容**

| アクション | トリガー | 処理内容 |
| --- | --- | --- |
| 画像検出 | 画像選択 | 画像の `content://` URI を `DetectorModule.detectImage(uri)` に渡し、検出結果を表示する |
| 切り出し | 検出結果受信 | Kotlin 側で各 bbox を元画像の座標に変換して切り出し、キャッシュディレクトリに保存した URI を返す |

---

## 3. API設計（ネイティブモジュール インターフェース）

本システムはサーバAPIを持たない（`docs/specs/api/openapi.yaml` は作成しない）。代わりに、React Native ⇔ Kotlin 間の TurboModule 公開関数・イベント・ネイティブコンポーネントの props をインターフェースとして定義する。正本は Codegen 用の仕様ファイル（`src/specs/NativeDetector.ts` / `src/specs/CameraPreviewNativeComponent.ts`）とする。

### 3-1. TurboModule 公開関数（DetectorModule）

| 関数 | シグネチャ（TS） | 概要 |
| --- | --- | --- |
| `init` | `init(): Promise<void>` | assets の `yolov8n.tflite` を読み込み、Interpreter を構築・保持する。二重呼び出し時は既存インスタンスを使う |
| `detectImage` | `detectImage(uri: string): Promise<DetectionResult>` | 画像 URI を推論し、検出結果と切り出し画像 URI を返す（conf 0.25 / IoU 0.45） |
| `release` | `release(): void` | Interpreter・GPU Delegate を解放する |

### 3-2. イベント・ネイティブコンポーネント

| 種別 | 名前 | ペイロード / props | 概要 |
| --- | --- | --- | --- |
| コンポーネント | `CameraPreviewView` | `active: boolean` | `true` の間カメラをバインドしプレビュー・解析を行う |
| イベント（Native → JS） | `onDetections` | `{ detections: Detection[], width: number, height: number, inferenceMs: number }` | カメラ1フレームの検出結果 |
| イベント（Native → JS） | `onError` | `{ code: string, message: string }` | カメラ・推論のエラー通知 |

**Detection 型**（Kotlin `Detection.kt` と `src/types.ts`・Codegen 仕様は必ず一致させる）

| フィールド | 型 | 説明 |
| --- | --- | --- |
| bbox | `[number, number, number, number]` | `[x1, y1, x2, y2]`、画像サイズで正規化した 0〜1 |
| label | string | COCO-80 のクラス名 |
| confidence | number | 信頼度 0.0〜1.0 |
| cropUri | string（任意） | 静止画検出時のみ。切り出し画像の `file://` URI |

---

## 4. バッチ処理設計

### 4-1. バッチ処理一覧

該当なし（サーバ側の定期・非同期処理を持たない。WorkManager によるバックグラウンド処理も行わない）。

---

## 5. 帳票・ファイル設計

### 5-1. 帳票・ファイル一覧

| ID | 名称 | 出力トリガー | フォーマット | 概要 |
| --- | --- | --- | --- | --- |
| FILE-01 | モデル重み（入力） | 初期化時に読み込み | TFLite（`.tflite`） | YOLOv8n を TFLite 形式に変換したもの。`android/app/src/main/assets/yolov8n.tflite`（Git LFS） |
| FILE-02 | 切り出し画像（出力） | 静止画検出時 | JPEG | アプリのキャッシュディレクトリに一時保存。次回検出時・アプリ終了時に削除 |

### 5-2. 帳票・ファイル仕様

#### FILE-01: モデル重み

- 入力テンソル: `[1, 640, 640, 3]`（float32、RGB、0〜1 正規化）。出力テンソル: `[1, 84, 8400]`
- `aaptOptions { noCompress "tflite" }` を指定し、APK 内で非圧縮にしてメモリマップで読み込む
- 変換元: Ultralytics YOLOv8n（`yolo export model=yolov8n.pt format=tflite half=True`）

---

## 6. ストレージ設計

### 6-1. 使用ストレージ

| ストレージ種別 | 製品・技術 | 用途 | 選定理由 |
| --- | --- | --- | --- |
| APK assets | Android AssetManager | モデル重みの同梱 | オフラインで動作させ、実行時ダウンロードを不要にするため |
| キャッシュディレクトリ | `Context.cacheDir` | 切り出し画像の一時保存 | 永続化すべき利用者データがなく、DB が不要なため |
| メモリ | JVM ヒープ / ネイティブメモリ（ByteBuffer） | 推論中のモデル・テンソル保持 | 端末内で完結させるため |

### 6-2. データモデル

永続データなし。端末内で扱う主要データ構造を示す。

```mermaid
classDiagram
  class FrameInput {
    image: ImageProxy（YUV_420_888）
    rotationDegrees: Int
    width: Int
    height: Int
  }
  class Detection {
    bbox: [x1, y1, x2, y2]
    label: String
    confidence: Float
    cropUri: String?
  }
  FrameInput ..> Detection : YoloDetector.detect()
```
