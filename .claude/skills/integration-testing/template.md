# 結合テスト仕様書

各テストケースは「メタブロック（固定フィールド）＋詳細セクション」のブロック形式で記述する。

- メタフィールドは値を固定し、後段の自動抽出（実行手段ごとのグループ化・手動ケースの抽出など）を安定させる。
  - `実行手段` は `jest` / `junit` / `android-instrumented` / `maestro` 等のツール名、または `manual` のいずれか（自由文禁止）。`manual` が旧 `自動化: manual` を兼ねる。
  - 結合テストは同一レベル内で `jest`（画面⇔フック⇔TurboModule モックの連携）・`junit`（ネイティブモジュール⇔推論クラスの連携を JVM 上で）・`android-instrumented`（端末上での実モデル読み込み⇔推論⇔JS 境界の連携）・`maestro`（実アプリでの RN⇔Kotlin 連携）が混在しうるので、ケースごとに明示する。
  - `実行手段: manual` の場合は `理由` を必須とする（なぜ自動化できないかを1行で）。
- `ID` は見出しとフィールドの両方に持たせ、テストコード・CIレポート・実行管理を貫通するキーとする。
- 合否などの実行結果はここに書かない（仕様書は仕様の正本であり、結果は CI / 実行管理側で持つ）。

## IT-NATIVE-001 実モデルの読み込みから検出結果の返却まで

- **ID**: IT-NATIVE-001
- **観点**: ネイティブモジュール⇔推論エンジン連携
- **実行手段**: android-instrumented
- **理由**: -

### 概要

端末（エミュレータ）上で `DetectorModule.init` が assets の実モデルを読み込み、`detectImage` に画像を渡すと `Detection` の配列が返ることを確認する。

### 前提条件

- `android/app/src/main/assets/yolov8n.tflite` が実ファイル（LFS ポインタでない）であること
- テスト画像が `androidTest/assets/fixtures/person.jpg` にあること
- API 26 以上のエミュレータまたは実機が `adb devices` に表示されていること

### 入力

- テスト画像: 人物が1名写った 640×480 の画像（`fixtures/person.jpg`）

### 手順

1. `init` を呼び、Promise の解決を待つ
2. テスト画像を端末のキャッシュに書き出し、その `file://` URI で `detectImage` を呼ぶ
3. Promise の解決を待つ

### 期待結果

- `init` が resolve されること
- 結果に `label: "person"` の要素が1件以上含まれること
- 各 bbox が `0 ≤ x1 < x2 ≤ 1`、`0 ≤ y1 < y2 ≤ 1` を満たすこと
- 各要素の `cropUri` が存在するファイルを指すこと

### 備考

GPU Delegate の有無で結果が変わらないことを確認するため、CPU 固定でも1回実施する。

## IT-SCREEN-001 初期化完了まではカメラを起動しない

- **ID**: IT-SCREEN-001
- **観点**: 画面⇔フック⇔TurboModule 連携
- **実行手段**: jest
- **理由**: -

### 概要

`useDetector` の `init` が解決するまで `CameraPreviewView` の `active` が `false` のままで、解決後に `true` になることを確認する。

### 前提条件

- `NativeDetector`（TurboModule）をモックし、`init` の Promise を手動で解決できること
- `CameraPreviewNativeComponent` をモックし、受け取った props を記録できること
- `PermissionsAndroid.request` を `GRANTED` を返すようにモックすること

### 入力

- なし

### 手順

1. `App` を描画し、カメラタブに切り替える
2. `init` を解決しないまま描画を確認する
3. `init` を解決する

### 期待結果

- 手順2の時点で `active` が `false`、MSG-001 が表示されていること
- 手順3の後に `active` が `true` になり、MSG-001 が消えること
- `init` の呼び出しは1回だけであること

### 備考

タブを往復しても `init` が再度呼ばれないことを IT-SCREEN-002 で確認する。

## IT-MODEL-001 モデルファイルが読み込めない場合

- **ID**: IT-MODEL-001
- **観点**: 外部リソース障害
- **実行手段**: manual
- **理由**: モデル欠落・LFS ポインタ同梱という配備状態のビルドを自動環境で作るのが不安定なため（android-instrumented で別アセット名を指定して代替できるか再評価）

### 概要

モデルファイルが欠落、または LFS ポインタ（テキスト）のまま同梱された場合に、画面がエラー状態を示し、クラッシュしないことを確認する。

### 前提条件

- `assets/yolov8n.tflite` を削除、または LFS ポインタに置き換えてデバッグビルドしていること

### 入力

- なし

### 手順

1. アプリを起動する
2. 画面表示と Logcat（`adb logcat -s Detector ReactNativeJS`）を確認する
3. タブを切り替える

### 期待結果

- `init` が `E_MODEL_LOAD` で reject され、画面に MSG-002 が表示されること
- Logcat にモデル読み込み失敗のエラーが出力されること
- アプリがクラッシュ・ANR にならないこと

### 備考

LFS ポインタの場合、TFLite の FlatBuffer 検証エラーになることもあわせて確認する。
