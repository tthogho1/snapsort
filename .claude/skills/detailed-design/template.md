# 詳細設計書テンプレート

> 記入例は「Android 端末内リアルタイム物体検出アプリ（React Native + Kotlin ネイティブモジュール）」。サーバ・DB を持つシステムでは、API サーバ・DB を参加者に加え、4章（ストレージ物理設計）にテーブル・インデックスを記述する。

## 1. 処理シーケンス

### 1-1. 処理フロー図

機能の特性に応じてシーケンス図・アクティビティ図を使い分ける。兼用・組み合わせも可。[mermaid で表現しきれない場合は draw.io 等で作成する。]

- **シーケンス図**: RN（JS）⇔TurboModule⇔Kotlin の呼び出し・イベント通知など、複数オブジェクト間の通信が中心の機能に使う
- **アクティビティ図**: 条件分岐・ループが多い処理（前処理・後処理・フレーム解析等）に使う

#### [機能名] — 例: モデル初期化

```mermaid
sequenceDiagram
  participant App as App.tsx(useDetector)
  participant TM as DetectorModule(TurboModule)
  participant Holder as DetectorHolder
  participant Yolo as YoloDetector
  participant Assets as AssetManager

  App->>TM: init()（Promise）
  TM->>TM: Dispatchers.Default で実行
  TM->>Holder: getOrCreate(context)
  alt 既に初期化済み
    Holder-->>TM: 既存インスタンス
  else 未初期化
    Holder->>Yolo: YoloDetector(context)
    Yolo->>Assets: openFd("yolov8n.tflite") → MappedByteBuffer
    Yolo->>Yolo: Interpreter(model, options)（GPU 可なら GpuDelegate）
    alt 読み込み失敗
      Yolo-->>TM: IOException / IllegalArgumentException
      TM-->>App: promise.reject("E_MODEL_LOAD", message)
    else 成功
      Holder-->>TM: インスタンス
    end
  end
  TM-->>App: promise.resolve(null)
  App->>App: status = 'ready'
```

#### [機能名] — 例: カメラフレーム検出

```mermaid
sequenceDiagram
  participant CamX as CameraX(ImageAnalysis)
  participant Ana as FrameAnalyzer
  participant Yolo as YoloDetector
  participant View as CameraPreviewView
  participant RN as CameraScreen.tsx
  participant Ovl as BoundingBoxOverlay

  CamX->>Ana: analyze(imageProxy)（解析用 Executor、KEEP_ONLY_LATEST）
  Ana->>Ana: imageProxy.toBitmap() → 回転補正
  Ana->>Yolo: detect(bitmap)
  Yolo->>Yolo: 前処理 → interpreter.run → デコード → NMS
  Yolo-->>Ana: List<Detection>
  Ana->>Ana: imageProxy.close()（次フレームの受付を再開）
  Ana->>View: onResult(detections, w, h, ms)
  View->>RN: onDetections イベント（UI スレッド経由で dispatch）
  RN->>Ovl: setDetections(detections)
  Ovl->>Ovl: bbox × プレビューサイズで矩形を配置
```

### 1-2. アクティビティ図

制御フロー（分岐・繰り返し処理）を示す。[mermaid で表現しきれない場合は draw.io 等で作成する。]

#### [処理名] — 例: YoloDetector.detect の前処理・後処理

```mermaid
flowchart TD
  Start([detect 呼び出し]) --> Init{Interpreter 初期化済み?}
  Init -->|いいえ| ErrInit[IllegalStateException: Model not initialized]
  Init -->|はい| Size{"width > 0 かつ height > 0?"}
  Size -->|いいえ| ErrSize[IllegalArgumentException: 入力サイズ不正]
  Size -->|はい| Pre[レターボックスで 640×640 にリサイズ / RGB float32 ÷255 / NHWC]
  Pre --> Fwd["interpreter.run（出力 [1, 84, 8400]）"]
  Fwd --> Decode[候補ごとに最大クラス確率を算出]
  Decode --> Conf{"conf ≥ 0.25?"}
  Conf -->|いいえ| Drop[候補を破棄]
  Conf -->|はい| Keep[クラス別に候補を保持]
  Drop --> More{次の候補あり?}
  Keep --> More
  More -->|あり| Decode
  More -->|なし| NMS["クラス別 NMS（IoU 0.45）"]
  NMS --> Norm[レターボックスを戻し bbox を 0〜1 に正規化・ラベル付与]
  Norm --> End([List<Detection> を返す])
```

---

## 2. クラス設計

### 2-1. クラス図

[mermaid で表現しきれない場合は draw.io 等で作成する。]

```mermaid
classDiagram
  class App {
    -tab: 'camera' | 'image'
    +handleTabChange(next) void
  }

  class useDetector {
    +status: 'loading' | 'ready' | 'error'
    +detectImage(uri) Promise~DetectionResult~
  }

  class CameraScreen {
    -detections: Detection[]
    -active: boolean
    +onDetections(e) void
  }

  class ImageScreen {
    -imageUri: string | null
    -detections: Detection[]
    +onPick() void
  }

  class BoundingBoxOverlay {
    +detections: Detection[]
    +layout: width, height
  }

  class DetectionCrops {
    +detections: Detection[]
  }

  class DetectorModule {
    <<TurboModule>>
    +init(promise) void
    +detectImage(uri, promise) void
    +release() void
  }

  class CameraPreviewView {
    <<Fabric Component>>
    +setActive(active) void
    -bindCamera() void
    -unbindCamera() void
  }

  class FrameAnalyzer {
    <<ImageAnalysis.Analyzer>>
    +analyze(image: ImageProxy) void
  }

  class YoloDetector {
    -interpreter: Interpreter
    +detect(bitmap: Bitmap) List~Detection~
    +close() void
  }

  class ImagePreprocessor {
    +letterbox(bitmap, size) LetterboxResult
  }

  class YoloPostprocessor {
    +decode(output, conf) List~Candidate~
    +nonMaxSuppression(cands, iou) List~Candidate~
  }

  App --> CameraScreen : tab=camera
  App --> ImageScreen : tab=image
  App --> useDetector
  CameraScreen --> BoundingBoxOverlay
  ImageScreen --> BoundingBoxOverlay
  ImageScreen --> DetectionCrops
  useDetector --> DetectorModule : TurboModule 呼び出し
  CameraScreen --> CameraPreviewView : props / onDetections
  CameraPreviewView --> FrameAnalyzer
  FrameAnalyzer --> YoloDetector
  DetectorModule --> YoloDetector : DetectorHolder 経由
  YoloDetector --> ImagePreprocessor
  YoloDetector --> YoloPostprocessor
```

### 2-2. クラス一覧

| クラス名 | パッケージ / パス | 責務 | 主な依存クラス |
| --- | --- | --- | --- |
| App | src/App.tsx | タブ切替・初期化状態の表示 | CameraScreen, ImageScreen, useDetector |
| useDetector | src/hooks/useDetector.ts | `init` 呼び出し・状態管理・`detectImage` のラップ | NativeDetector |
| CameraScreen | src/screens/CameraScreen.tsx | 権限確認・プレビュー表示・検出結果の保持 | CameraPreviewView, BoundingBoxOverlay |
| ImageScreen | src/screens/ImageScreen.tsx | 画像選択・検出要求・結果表示 | useDetector, BoundingBoxOverlay, DetectionCrops |
| BoundingBoxOverlay | src/components/BoundingBoxOverlay.tsx | 正規化座標を表示サイズに換算して枠・ラベルを描画 | — |
| DetectionCrops | src/components/DetectionCrops.tsx | 切り出し画像（`cropUri`）とラベルの一覧表示 | — |
| NativeDetector（仕様） | src/specs/NativeDetector.ts | TurboModule の Codegen 仕様（関数シグネチャの正本） | — |
| CameraPreviewNativeComponent（仕様） | src/specs/CameraPreviewNativeComponent.ts | Fabric コンポーネントの Codegen 仕様（props / イベントの正本） | — |
| Detection（TS） | src/types.ts | 検出結果の型（Kotlin 側と一致させる） | — |
| DetectorPackage | android/.../detector/DetectorPackage.kt | TurboModule・ViewManager の登録 | DetectorModule, CameraPreviewViewManager |
| DetectorModule | android/.../detector/DetectorModule.kt | JS 境界（Promise 化・エラーコード化・スレッド切替） | DetectorHolder, YoloDetector |
| DetectorHolder | android/.../detector/DetectorHolder.kt | YoloDetector のシングルトン保持（モジュールとビューで共有） | YoloDetector |
| CameraPreviewViewManager / CameraPreviewView | android/.../camera/ | CameraX のバインド・Lifecycle 連動・イベント送出 | FrameAnalyzer |
| FrameAnalyzer | android/.../camera/FrameAnalyzer.kt | ImageProxy → Bitmap 変換・回転補正・推論呼び出し | YoloDetector |
| YoloDetector | android/.../inference/YoloDetector.kt | Interpreter の生成・推論の実行 | ImagePreprocessor, YoloPostprocessor |
| ImagePreprocessor | android/.../inference/ImagePreprocessor.kt | レターボックス・正規化（Bitmap 依存） | — |
| YoloPostprocessor | android/.../inference/YoloPostprocessor.kt | デコード・NMS・座標の正規化（**Android 非依存の純 Kotlin**） | CocoLabels |
| Detection / CocoLabels | android/.../inference/ | 検出結果のデータクラス・COCO-80 ラベル表 | — |

---

## 3. 実装方針

命名規則・インデント・フォーマットは lint / フォーマッタ（ktlint / Android Lint / ESLint / Prettier / tsc 等）に委ねる。ここではツールで強制できない判断基準を定義する。

### 3-1. プロジェクト構成

```
project-root/
├── src/                                # React Native（TypeScript）
│   ├── App.tsx
│   ├── hooks/useDetector.ts
│   ├── screens/CameraScreen.tsx / ImageScreen.tsx
│   ├── components/BoundingBoxOverlay.tsx / DetectionCrops.tsx
│   ├── specs/NativeDetector.ts / CameraPreviewNativeComponent.ts   # Codegen 仕様
│   ├── types.ts                        # Detection 型
│   └── **/__tests__/*.test.tsx         # jest
├── android/
│   ├── gradle.properties               # newArchEnabled=true
│   └── app/
│       ├── build.gradle                # noCompress "tflite"、LiteRT・CameraX 依存
│       └── src/
│           ├── main/
│           │   ├── AndroidManifest.xml # CAMERA のみ（INTERNET なし）
│           │   ├── assets/yolov8n.tflite        # Git LFS
│           │   └── java/com/snapsort/
│           │       ├── detector/       # DetectorPackage / DetectorModule / DetectorHolder
│           │       ├── camera/         # CameraPreviewView(Manager) / FrameAnalyzer
│           │       └── inference/      # YoloDetector / ImagePreprocessor / YoloPostprocessor / CocoLabels
│           ├── test/java/com/snapsort/          # junit（JVM 上）
│           └── androidTest/java/com/snapsort/   # android-instrumented（端末上）
├── .maestro/                           # Maestro フロー（総合テスト）
├── package.json / metro.config.js / tsconfig.json
└── .github/workflows/android.yml
```

**レイヤー分割の方針**

- React Native コンポーネント: 画面状態の保持と結果の描画のみ。推論ロジック・画像処理は書かない
- `DetectorModule` / `CameraPreviewView`: JS 境界（型変換・Promise 化・エラーコード化・スレッド切替）に限定する
- `YoloDetector` / `ImagePreprocessor`: Android API（Bitmap・AssetManager・Interpreter）を扱う推論本体
- `YoloPostprocessor` / `CocoLabels`: Android・React Native に依存させない純 Kotlin。JVM 上の JUnit で検証できるようにする
- JS ⇔ Kotlin のインターフェースは Codegen 仕様（`src/specs/`）を正本とし、手書きの `ReactMethod` を追加しない

### 3-2. エラー処理・ログ出力

**エラー処理方針**

| エラー種別 | 発生箇所 | 対応方針 |
| --- | --- | --- |
| モデル読み込み失敗（ファイルなし・LFS ポインタ・形式不正） | `DetectorModule.init` | `promise.reject("E_MODEL_LOAD", message)`。画面は MSG-002 を表示する |
| 未初期化での検出 | `YoloDetector.detect` | `IllegalStateException`。`detectImage` は `E_NOT_READY` で reject、カメラは `status === 'ready'` まで `active=false` |
| 画像の読み込み失敗（URI 不正・非画像） | `DetectorModule.detectImage` | `promise.reject("E_IMAGE_DECODE", message)`。画面は MSG-004 を表示する |
| カメラ権限拒否 | `CameraScreen` | MSG-003 と設定画面への導線（`Linking.openSettings()`）を表示する |
| カメラのバインド失敗（未搭載・他アプリ使用中） | `CameraPreviewView` | `onError` イベント（`E_CAMERA`）を送出し、MSG-003 を表示する |
| GPU Delegate 初期化失敗 | `YoloDetector` | CPU（XNNPACK）にフォールバックし、warn ログを出す |
| 想定外の例外 | 解析スレッド全体 | `FrameAnalyzer` で catch し `onError` を送出。`imageProxy.close()` は `finally` で必ず呼ぶ |

**ログ出力**

サーバログは持たない。Logcat（Kotlin）と Metro / Logcat の `ReactNativeJS` タグ（JS）へ出力する。

| レベル | 出力先 | 用途 | 出力例 |
| --- | --- | --- | --- |
| debug | `Log.d("Detector", …)` / `console.log` | 初期化の進行状況・推論時間（開発時のみ） | `[init] Model loaded (GPU=false) in 412ms` |
| warn | `Log.w` / `console.warn` | 継続可能な異常 | GPU Delegate 不可で CPU にフォールバック、フレームスキップ |
| error | `Log.e` / `console.error` | 機能が停止する異常 | モデル読み込み失敗、カメラバインド失敗 |

- 1フレームごとのログ出力は禁止（性能劣化の原因になる）。推論時間は `onDetections` の `inferenceMs` で返す
- ログには画像データ・カメラ映像・画像 URI を含めない
- リリースビルドでは debug ログを出力しない（`BuildConfig.DEBUG` で分岐）

### 3-3. 禁止事項

- UI スレッド・JS スレッドでの推論実行禁止（解析用 Executor / `Dispatchers.Default` で行う）
- カメラフレームを JS へ渡すこと禁止（JS に渡すのは検出結果のみ）
- `imageProxy.close()` の呼び忘れ禁止（`finally` で必ず閉じる。閉じないと次フレームが届かない）
- `!!` や握りつぶしの `catch` による異常の隠蔽禁止（エラーコード付きで JS に返す）
- `Detection` 型を Kotlin / TypeScript / Codegen 仕様のいずれか片側だけ変更することの禁止
- `INTERNET` パーミッションの追加、カメラ映像・画像の外部送信禁止

---

## 4. ストレージ物理設計

永続ストレージを持たないため、同梱ファイル・一時ファイルとメモリ上の配置を定義する。

### 4-1. 同梱・一時ファイル

| ファイル | 配置 | サイズ目安 | 管理方針 |
| --- | --- | --- | --- |
| yolov8n.tflite | `android/app/src/main/assets/`（APK 内・非圧縮） | 約 6 MB（float16） | メモリマップで読み込む。更新はアプリ更新で行う |
| 切り出し画像 | `cacheDir/crops/{timestamp}_{index}.jpg` | 1枚 数十 KB | 次の `detectImage` 開始時にディレクトリごと削除する |

### 4-2. メモリ上の状態

| 状態 | 保持場所 | ライフサイクル |
| --- | --- | --- |
| モデル（Interpreter） | `DetectorHolder`（プロセス内シングルトン） | `init` 成功時に生成、`release` またはプロセス終了で解放 |
| 入出力バッファ | `YoloDetector` 内で再利用する `ByteBuffer` / `FloatArray` | Interpreter と同じ（フレームごとに確保しない） |
| フレーム（ImageProxy / Bitmap） | `FrameAnalyzer` のローカル変数 | 1フレームの `analyze` 完了で解放 |
| 検出結果 | React の state（`CameraScreen` / `ImageScreen`） | 次の結果受信・タブ切替で置き換え／クリア |

---

## 5. 各種一覧

### 5-1. パラメータ一覧

| パラメータ名 | 説明 | 値 | 定義箇所 |
| --- | --- | --- | --- |
| MODEL_ASSET | モデルファイル名 | `yolov8n.tflite` | YoloDetector.kt |
| ANALYSIS_SIZE | 解析用フレームの解像度 | 640×480 | CameraPreviewView.kt |
| INPUT_SIZE | モデル入力サイズ | 640×640 | YoloDetector.kt |
| CONF_THRESHOLD | 信頼度しきい値 | 0.25 | YoloPostprocessor.kt |
| IOU_THRESHOLD | NMS の IoU しきい値 | 0.45 | YoloPostprocessor.kt |
| NUM_THREADS | CPU 推論スレッド数 | 4 | YoloDetector.kt |
| USE_GPU | GPU Delegate を試行するか | true（不可なら CPU） | YoloDetector.kt |

### 5-2. コード一覧

#### エラーコード（Promise reject / onError の code）

| コード値 | 発生箇所 | 説明 |
| --- | --- | --- |
| E_MODEL_LOAD | init | モデル読み込み失敗 |
| E_NOT_READY | detectImage | 未初期化での検出要求 |
| E_IMAGE_DECODE | detectImage | 画像の読み込み・デコード失敗 |
| E_CAMERA | CameraPreviewView | カメラのバインド失敗 |
| E_INFERENCE | 全体 | 推論中の想定外の例外 |

#### 検出ラベル（Detection.label）

COCO-80 クラス名（`person`, `bicycle`, `car`, … `toothbrush`）。正本は `inference/CocoLabels.kt` のラベル表。

### 5-3. メッセージ一覧

| メッセージID | 種別 | 表示内容 | 表示タイミング |
| --- | --- | --- | --- |
| MSG-001 | 情報 | モデルを読み込んでいます… | `init` 呼び出し〜解決まで |
| MSG-002 | エラー | モデルの読み込みに失敗しました。アプリを再起動してください | `E_MODEL_LOAD` 受信時 |
| MSG-003 | エラー | カメラにアクセスできません。設定でカメラの権限を許可してください | 権限拒否・`E_CAMERA` 受信時 |
| MSG-004 | エラー | 画像を読み込めませんでした。別の画像を選択してください | `E_IMAGE_DECODE` 受信時 |
| MSG-005 | 情報 | 物体は検出されませんでした | 画像検出で結果が0件のとき |

---

## 6. 外部インターフェース設計

外部システムとの連携がない場合はこのセクションを削除する。

### 6-1. [外部システム名] — 例: Android カメラ（CameraX）

**接続先・操作方法**

| 項目 | 内容 |
| --- | --- |
| 接続先 | 端末の背面カメラ（`CameraSelector.DEFAULT_BACK_CAMERA`） |
| ユースケース | `Preview`（`PreviewView` に表示）+ `ImageAnalysis`（`setTargetResolution(640×480)`、`STRATEGY_KEEP_ONLY_LATEST`、`OUTPUT_IMAGE_FORMAT_RGBA_8888`） |
| 前提 | `CAMERA` 実行時権限が許可されていること。ライフサイクルは Activity に連動 |

**エラー・例外処理**

| エラー種別 | 対応方針 |
| --- | --- |
| 権限拒否（`PermissionsAndroid.RESULTS.DENIED` / `NEVER_ASK_AGAIN`） | MSG-003 を表示し、設定画面への導線と画像タブを案内する |
| カメラなし・他アプリ使用中（`CameraUnavailableException` 等） | `onError(E_CAMERA)` を送出し MSG-003 を表示する |
| 解析解像度が指定と異なる | 実解像度でそのまま推論する（bbox は正規化座標のため表示に影響しない） |

### 6-2. [外部システム名] — 例: Android Photo Picker

| 項目 | 内容 |
| --- | --- |
| 接続先 | システムの写真選択（`ActivityResultContracts.PickVisualMedia`、Android 13 未満は Google Play 開発者サービス経由のバックポート） |
| 受け取る値 | 画像の `content://` URI（読み取り権限は一時付与） |
| 権限 | 不要（`READ_MEDIA_IMAGES` を要求しない） |
| キャンセル時 | 何もしない（直前の表示を維持する） |

### 6-3. [外部システム名] — 例: モデル重みの取得元（Ultralytics）

| 項目 | 内容 |
| --- | --- |
| 取得方法 | `yolo export model=yolov8n.pt format=tflite half=True` で変換し、`assets/` に Git LFS で格納 |
| 利用タイミング | 開発時・モデル更新時のみ（実行時はアプリ同梱ファイルを使う） |
| ライセンス | AGPL-3.0（配布形態に応じて確認する） |
| 障害時 | Git LFS（`git lfs pull`）で取得したファイルを使う |
