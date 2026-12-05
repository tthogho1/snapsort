# タスクリスト: 土台と分類の中核（classification-core）

作成日: 2026-12-05  
ステータス: 完了

## 機能概要

snapsort の実装の第一歩として、次の 3 つを作る。

1. 開発環境とアプリの雛形を用意する。
   - JDK 17 と Android SDK を Homebrew で入れる（案 B）。
   - React Native（New Architecture）と Kotlin ネイティブモジュールの雛形を作る。
2. YOLO26n を LiteRT 形式で書き出し、入出力テンソルの形状を実物で確定する（U-02）。
3. 写真 1 枚を分類する中核を、詳細設計どおりに実装する。
   - 対象: `ModelConfig` / `ModelLoader` / `Letterbox` / `YoloOutputParser` / `LabelDecider` / `YoloClassifier` / `ImageLoader`
   - 範囲外: S3 送信、一括処理、本番の画面。これらは後続の機能で扱う。

## 受け入れ条件

- アプリの雛形が Android 向けにビルドでき、エミュレータで起動する（画面は仮のものでよい）。
  - 仮の画面には、`getModelInfo()` で取得したモデル名とクラス数を表示する。
- `assets/models/` に `yolo26n.tflite`・`labels.txt`・`model.json` がそろっている。
  - `model.json` の入出力の形状が、実物と一致している。
- テスト画像 3 種類を分類すると、それぞれ次の結果になる（android-instrumented）。
  - バス → `bus`（犬の画像が手元にないため、2026-12-05 に利用者の承認を得て変更した）
  - 人 → `person`
  - 何も写っていない → `unknown`
- `LabelDecider`・`YoloOutputParser`・`ModelConfig` の単体テストがすべて通る（junit）。
- 1 枚の分類にかかる時間を計測し、記録する。目標は 1 秒以内だが、エミュレータでの値は参考値とする。

## タスク

### グループ1: 環境・モデル（並行実行可能）
- [x] T1: 開発環境の導入
  - Homebrew で `openjdk@17` と `android-commandlinetools` を入れる。
  - sdkmanager で `platform-tools`、`platforms;android-35`、`build-tools;35.0.0`、`emulator`、`system-images;android-35;google_apis;arm64-v8a` を入れる。
  - AVD `snapsort_api35` を作る。
  - JAVA_HOME と ANDROID_HOME を設定する。
- [x] T2: モデルの書き出し
  - `tools/export_model.py` と `tools/pyproject.toml` を作る（uv、Python 3.12、ultralytics）。
  - `yolo26n` を `format="litert"` の FP32 で書き出す。
  - 入出力テンソルの shape・dtype・レイアウト、出力の値域を調べて記録する（U-02）。

### グループ2: 雛形（T1 完了後）
- [x] T3: React Native プロジェクトの作成
  - TypeScript、New Architecture を有効にする。パッケージ名は `com.snapsort`。
  - リポジトリのルートに統合する。
  - `src/` の構成を詳細設計 2-1 に合わせる。
- [x] T4: Android のビルド設定
  - minSdk 26 / targetSdk 35 にする。
  - 依存を追加する: LiteRT、kotlinx.serialization、ExifInterface、Coroutines、JUnit 5、Robolectric、MockK。
  - `noCompress += "tflite"` を設定する。
  - ktlint を設定する。

### グループ3: モデル資産（T2・T3 完了後）
- [x] T5: モデル資産の配置
  - `android/app/src/main/assets/models/` に `yolo26n.tflite`（Git LFS）、`labels.txt`（COCO 80 クラス）、`model.json`（T2 で確定した値）を置く。

### グループ4: 純粋な Kotlin のロジック（T4 完了後、並行実行可能）
- [x] T6: `common/ErrorCode`・`AppException`（詳細設計 5-2-2 のコード）
- [x] T7: `inference/ModelConfig`（`model.json` の解析と値の検証）
- [x] T8: `inference/YoloOutputParser`（`end2end_xyxy_conf_cls`。埋め草の行・範囲外の classId を除外する）
- [x] T9: `inference/LabelDecider`（しきい値以上で最大スコアを選ぶ。なければ `unknown`。同じスコアなら classId が小さい方。`topScore` も返す）

### グループ5: Android 依存の推論処理（T5〜T9 完了後）
- [x] T10: `inference/Letterbox`（640×640、余白 114/255、NCHW / NHWC の両方で float32 に書き込む）
- [x] T11: `inference/ModelLoader`
  - assets のメモリマップで読み込む。
  - テンソル形状・ラベル数・`unknown` の混入を検証する。不正なら `MODEL_INVALID`。
- [x] T12: `inference/YoloClassifier`（バッファを再利用する。`classify` と `close` を実装する）
- [x] T13: `pipeline/ImageLoader`（縮小デコード、EXIF 回転、撮影日時、`DECODE_ERROR`）

### グループ6: JS との接続（T11 完了後。T12・T13 とは並行可）
- [x] T14: TurboModule の最小構成
  - Codegen 仕様 `src/specs/NativeSnapSort.ts` に `getModelInfo` だけを定義する。
  - Kotlin 側に `bridge/SnapSortModule`（`getModelInfo` だけ）と `SnapSortPackage` を作る。
  - `App.tsx` を仮の画面にして、モデル情報を表示する。

### グループ7: 動作確認（T12〜T14 完了後）
- [x] T15: ビルドと起動の確認
  - `./gradlew assembleDebug` が成功すること。
  - エミュレータにインストールして起動し、モデル情報が表示されること。
  - テスト画像 3 枚を `androidTest/assets/images/` に置く（Git LFS）。

## 参照ドキュメント
- 要件定義: `docs/specs/requirements-definition.md`（F-04, F-10）
- 基本設計: `docs/specs/basic-design.md`（1-5 技術スタック、5-2 FILE-01）
- 詳細設計: `docs/specs/detailed-design.md`（2-1 構成、2-5 関数仕様、5-1 パラメータ、5-2 コード、6-6 モデル）

## 残課題（テスト）
- ST-LAUNCH-005（起動後 1 秒以内の表示）と ST-LAUNCH-006（機内モードでの起動）は、配布用ビルド（JS 同梱）を作る段階まで保留する（2026-12-05 利用者決定・案B）。デバッグビルドは JS を Metro から読むため、この 2 件はエミュレータ上では判定できない（参考値: 起動から表示まで 2.7〜3.7 秒）。
- テストで見つかり利用者の承認を得て直した実装（2026-12-05）: `ModelLoader` の Interpreter 生成失敗時のメッセージにファイル名を付けた（IT-MDL-015）。`ModelLoader` に `interpreterFactory` を追加した（JVM の単体テスト用）。`ModelConfig` は `inputSize`・`maxDetections` が文字列なら `MODEL_INVALID` にした（UT-CFG-017）。
- 手動のケース（ST-LAUNCH-002・007・008、IT-UI-010）は未実施。
