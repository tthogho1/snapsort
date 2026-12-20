# snapsort 基本設計書

- 作成日: 2026-12-05
- 版: 0.2（2026-12-20: O-05 自動撮影を追加）
- 入力資料: `docs/specs/requirements-definition.md`（承認済み）、`docs/ideas/idea-summary.md`

## 0. システム概要

snapsort は、Android 端末内の写真を端末上の YOLO26 で分類し、分類ラベル名の S3 フォルダへ元の写真をそのまま自動送信するアプリである。

- **入口**
  - **フォルダ一括処理**: 設定で選んだフォルダ内の未処理写真を、アプリから開始してまとめて処理する。
  - **カメラ撮影**: 撮影した写真を対象フォルダに保存するだけ。分類・送信は次回の一括処理で行う。
- **分類**:
  - 推論は端末内（LiteRT）で行う。
  - 信頼度が最も高い検出のラベルを 1 つ採用する。しきい値以上の検出がなければ `unknown` とする。
- **送信**:
  - Cognito ID プールのゲストアクセスで一時認証情報を取得し、S3 に `PutObject` する。
  - 専用のバックエンドサーバーは持たない。
- **記録**: 処理状態は端末内 DB（Room）に記録し、二重送信を防ぐ。送信に失敗した写真は、次回の一括処理で再送する。

---

## 1. アーキテクチャ設計

### 1-1. システム構成

- アプリの役割分担
  - React Native（TypeScript）層は、画面・状態表示だけを担う。
  - フォルダ読み取り・推論・撮影・S3 送信・DB 記録は、すべて Kotlin ネイティブ層で行う。
  - JS ⇔ Kotlin 間は TurboModule で接続する。カメラのプレビューは、Fabric ネイティブコンポーネントとして表示する。
- 一括処理は WorkManager のワーカーとして実行する。フォアグラウンドサービスにすることで、画面を閉じても最後まで処理を続ける。
- カメラ撮影は、写真を対象フォルダに保存するだけとする。保存した写真は通常のファイルとして、次回の一括処理で処理される。分類・送信の経路は一括処理（`PhotoProcessor`）の 1 本だけになる。

```mermaid
graph TB
  subgraph Device[利用者の Android 端末]
    subgraph JS[JS スレッド（Hermes）]
      RN[React Native UI<br/>Home / Camera / Settings]
    end
    subgraph Native[Kotlin ネイティブ層]
      Mod[SnapSortModule<br/>TurboModule]
      CamView[SnapCameraView<br/>Fabric コンポーネント]
      Worker[BatchWorker<br/>WorkManager]
      Proc[PhotoProcessor<br/>分類→送信→記録]
      Cls[YoloClassifier<br/>LiteRT]
      Up[S3Uploader<br/>AWS SDK for Kotlin]
      Cred[CredentialsProvider<br/>Cognito ゲスト]
      Repo[(Room DB<br/>処理記録)]
      DS[(DataStore<br/>設定)]
      Assets[assets/models<br/>yolo26n.tflite + labels]
    end
    Folder[(対象フォルダ<br/>SAF ツリー URI)]
  end
  subgraph AWS[AWS]
    Cog[Cognito ID プール<br/>ゲストアクセス]
    S3[(S3 バケット<br/>{basePrefix}/{label}/)]
  end

  RN -->|関数呼び出し| Mod
  RN -->|props / コマンド| CamView
  Mod -->|enqueue / 進捗購読| Worker
  Mod <--> DS
  Mod <--> Repo
  Worker --> Proc
  CamView -->|撮影画像を保存| Folder
  Worker -->|一覧取得| Folder
  Proc -->|読み込み| Folder
  Proc --> Cls --> Assets
  Proc --> Up --> Cred
  Proc --> Repo
  Cred -->|HTTPS| Cog
  Up -->|HTTPS PutObject| S3
  Mod -.->|onBatchProgress / onCaptureResult（保存結果）| RN
```

### 1-2. ソフトウェア構成

| コンポーネント | 製品・技術 | バージョン | 役割 |
| --- | --- | --- | --- |
| UI フレームワーク | React Native（New Architecture） | 0.88.1 | 画面描画・状態表示 |
| JS エンジン | Hermes | RN 同梱 | JS 実行 |
| ネイティブ言語 | Kotlin | 2.4.10（RN 0.88 の既定は 2.2.0。LiteRT 2.x が Kotlin 2.4 でビルドされているため引き上げた） | ネイティブ処理全般 |
| カメラ | CameraX（core / camera2 / lifecycle / view） | 1.6.0 | プレビュー・静止画撮影（ImageCapture） |
| 推論エンジン | LiteRT（`com.google.ai.edge.litert:litert`。CPU。GPU Delegate は任意） | 2.4.1 | YOLO26n の推論（`org.tensorflow.lite.Interpreter` API を使う） |
| フォルダアクセス | Storage Access Framework（`ACTION_OPEN_DOCUMENT_TREE`、DocumentFile） | AndroidX | 選んだフォルダの永続的な読み書き権限 |
| バックグラウンド実行 | WorkManager（フォアグラウンドワーカー） | 2.9 系以降 | 一括処理 |
| 端末内 DB | Room（SQLite） | 2.6 系以降 | 処理記録 |
| 設定保存 | Jetpack DataStore（Preferences） | 1.1 系以降 | S3 設定・分類設定・対象フォルダ |
| AWS SDK | AWS SDK for Kotlin（`cognitoidentity`、`s3`） | 1.x | 一時認証情報の取得・S3 送信 |
| 画像メタ情報 | AndroidX ExifInterface | 1.3 系以降 | 撮影日時・回転情報の取得 |
| 並列実行 | Kotlin Coroutines | 1.8 系以降 | 推論・送信を UI スレッドから分離 |
| 実行環境 | Android | minSdk 26 / compileSdk 37 / targetSdk 36（RN 0.88 の雛形に合わせた） | 64bit 端末（arm64-v8a を優先） |

### 1-3. ネットワーク構成

- 通信は、端末から AWS への HTTPS（TLS 1.2 以上）だけとする。受信用のポートやサーバーは持たない。
- 通信先は次の 2 つ。
  - Cognito Identity エンドポイント（`cognito-identity.{region}.amazonaws.com`）
  - S3 エンドポイント（`{bucket}.s3.{region}.amazonaws.com`）
- 推論には通信を使わない。オフラインでも分類はでき、送信だけが失敗する。

```mermaid
graph LR
  Dev[開発者] -->|APK / AAB| Dist[配布<br/>Google Play 内部テスト or APK]
  Dist -->|インストール| User[利用者の Android 端末]
  User -->|HTTPS: GetId / GetCredentialsForIdentity| Cog[Cognito ID プール]
  User -->|HTTPS: PutObject（一時認証情報で SigV4 署名）| S3[(S3 バケット<br/>非公開・SSE-S3)]
  Admin[バケット運用者] -->|AWS コンソール / CLI| S3
  Admin --> Cog
```

### 1-4. アプリケーション機能構成

| ID | 機能名（要件 ID） | 概要 | 実装方式 |
| --- | --- | --- | --- |
| AF-01 | 対象フォルダ設定（F-01） | SAF でフォルダを選び、永続権限を取得して保存する | 設定画面 + TurboModule `pickTargetFolder` |
| AF-02 | フォルダ一括処理（F-02, F-07） | 未処理・失敗の写真を列挙し、1 枚ずつ処理する | ホーム画面 + `startBatch` + BatchWorker |
| AF-03 | カメラ撮影（F-03） | 撮影して対象フォルダに保存し、保存結果を通知する（分類・送信は AF-02 で行う） | カメラ画面 + SnapCameraView |
| AF-04 | 写真分類（F-04） | YOLO26n で推論し、ラベルを 1 つ決める | YoloClassifier |
| AF-05 | S3 自動送信（F-05） | 一時認証情報で、元の写真を PutObject する | S3Uploader + CredentialsProvider |
| AF-06 | 処理記録（F-06） | 処理状態を記録し、二重送信を防ぐ | Room（`photo_record`） |
| AF-07 | S3 設定（F-08） | 接続先を入力・検証・保存する | 設定画面 + `saveSettings` |
| AF-08 | 分類設定（F-09） | 信頼度しきい値を変更する | 設定画面 + `saveSettings` |
| AF-09 | モデル差し替え対応（F-10） | モデル・ラベル・入出力仕様を `model.json` で外出しする | assets + ModelConfig |
| AF-10 | 自動撮影（O-05） | カメラのプレビューを YOLO で監視し、選んだラベルが写ったら撮影する（保存は AF-03 と同じ） | カメラ画面 + SnapCameraView（ImageAnalysis）+ FrameAnalyzer |

※ O-01・O-03・O-04（あると望ましい機能）は MVP の対象外とする。O-05（自動撮影）は 2026-12-20 に追加した（AF-10）。ただし O-02（中断）は WorkManager の取り消しで容易に実現できるため、`cancelBatch` の口だけ設けておく。

### 1-5. 技術スタック

プロジェクト固有のツール選定の正本とする（CLAUDE.md には書かない）。

| 区分 | 採用技術 | 備考 |
| --- | --- | --- |
| 言語 | TypeScript 5 / Kotlin 2 | |
| UI | React Native（New Architecture 有効） | `newArchEnabled=true`。画面遷移は React Navigation（下部タブ） |
| ネイティブ | Kotlin + CameraX + LiteRT + SAF + WorkManager | |
| 推論モデル | YOLO26n 検出モデル（COCO 80 クラス）。LiteRT 形式・FP32（NMS 不要の出力） | Ultralytics `model.export(format="litert", nms=False)`（`tools/export_model.py`）。`nms=False` を付けないと NMS が必要な生の出力になる。ファイルを小さくしたい場合は w8a32 にする |
| 端末内データ | Room（処理記録）／DataStore（設定） | |
| クラウド | Amazon S3、Amazon Cognito ID プール（ゲストアクセス）、IAM | 専用サーバーはなし |
| AWS 構成管理 | Terraform 1.6 以上（AWS プロバイダ 6.x）。`infra/terraform/` | バケット・ID プール・ゲストロール・任意の費用アラートを作る。`terraform apply` は運用者が実行する |
| AWS 連携 | AWS SDK for Kotlin（`cognitoidentity`、`s3`） | |
| 単体テスト（ネイティブ側） | junit（JUnit 5 + Robolectric + MockK、`./gradlew testDebugUnitTest`） | 前処理・出力解析・ラベル決定・S3 キー生成・入力チェック・リトライ判定 |
| 単体・結合テスト（UI 側） | jest（Jest + React Native Testing Library 14 + test-renderer） | TurboModule はモックする |
| AWS 構成の検査 | `terraform fmt` / `validate` / `test`（AWS プロバイダをモック） | AWS に接続せずに、入力チェックとゲストの権限を確かめる |
| 結合テスト（端末上） | android-instrumented（`./gradlew connectedDebugAndroidTest`） | 実モデルでの推論、Room、SAF、WorkManager |
| 総合・画面連携テスト | Maestro | エミュレータ／実機で実行する。S3 は検証用バケットを使う |
| 型検査 / Lint / フォーマッタ | tsc / ESLint / Prettier / ktlint / Android Lint | |
| CI | GitHub Actions（ビルド・単体テスト） | 配布は手動 |

> テストレベル（単体・結合・総合）と実行ツールは 1 対 1 ではない。ツールは、各テストケースの実行手段として選ぶ。

---

## 2. 画面設計

### 2-1. 画面一覧

| ID | 画面名 | 概要 | 遷移元 | 遷移先 |
| --- | --- | --- | --- | --- |
| SCR-01 | ホーム画面（初期表示） | 一括処理の開始・進捗・結果を表示する。設定が足りない場合は設定画面へ案内する | 起動 / タブ | SCR-02, SCR-03 |
| SCR-02 | カメラ画面 | 撮影して対象フォルダに保存する。自動撮影（O-05）のオン／オフと対象ラベルを選ぶ | タブ | SCR-01, SCR-03 |
| SCR-03 | 設定画面 | 対象フォルダ・S3 設定・しきい値を設定する | タブ / SCR-01 の案内 | SCR-01, SCR-02 |

> 3 画面は下部タブ（ホーム／カメラ／設定）で切り替える。カメラはカメラ画面の表示中だけ起動する。

### 2-2. 画面遷移

```mermaid
flowchart LR
  Start((起動)) --> SCR01[SCR-01 ホーム]
  SCR01 <-->|タブ| SCR02[SCR-02 カメラ]
  SCR01 <-->|タブ / 設定不足時の案内| SCR03[SCR-03 設定]
  SCR02 <-->|タブ| SCR03
```

### 2-3. 画面仕様

#### SCR-01: ホーム画面

**表示項目**

| 項目名 | 種別 | 説明 | 入力チェック |
| --- | --- | --- | --- |
| 対象フォルダ名 | Text | 設定済みのフォルダ名。未設定なら「未設定」 | — |
| 設定不足の案内 | バナー + ボタン | 対象フォルダか S3 設定が未設定のとき表示し、設定画面へ移る | — |
| 処理開始ボタン | Button | 一括処理を開始する。設定不足時と処理中は押せない | — |
| 進捗 | ProgressBar + Text | `処理済み件数 / 対象件数` と、成功・失敗・unknown の件数 | — |
| 中断ボタン | Button | 処理中だけ表示する（O-02 の口） | — |
| 前回の結果 | Text | 前回の開始日時・終了状態・成功・失敗・unknown の件数 | — |

**処理内容**

| アクション | トリガー | 処理内容 |
| --- | --- | --- |
| 初期表示 | 画面表示 | `getSettings()` で設定がそろっているかを判定する。`getBatchStatus()` で、実行中の処理か前回の結果を表示する |
| 処理開始 | 処理開始ボタン | 通知権限（Android 13 以上）がなければ要求する（拒否されても処理は続ける）。そのあと `startBatch()` を呼ぶ。実行中なら既存の処理を表示する |
| 進捗更新 | `onBatchProgress` を受信 | 進捗表示を更新する。`state` が完了・失敗・中断になったら、前回の結果欄に反映する |
| エラー表示 | `startBatch()` / `cancelBatch()` の失敗 | 画面下部に数秒で消えるメッセージ（トースト）で表示する |
| 中断 | 中断ボタン | `cancelBatch()` を呼ぶ。処理中の 1 枚が終わった時点で止まる |

#### SCR-02: カメラ画面

**表示項目**

| 項目名 | 種別 | 説明 | 入力チェック |
| --- | --- | --- | --- |
| カメラプレビュー | SnapCameraView（ネイティブ） | 背面カメラの映像（前面カメラ・フラッシュ・ズームは扱わない） | — |
| 撮影ボタン | Button | 撮影する。保存中（「保存しています…」）、自動撮影の保存中、カメラが動いていないとき（カメラが開き終わるまでを含む。`onCameraReadyChange` で準備完了を受けるまで）、対象フォルダが未設定のときは押せない | — |
| 保存結果 | トースト（数秒で消える） | 「保存しました（次回の処理で分類・送信します）」と保存したファイル名。失敗時はエラー内容。プレビューの上に表示し、撮影ボタンには重ねない（続けて撮影できるようにする） | — |
| 設定不足の案内 | バナー | 対象フォルダが未設定なら、撮影ボタンを押せなくする（S3 設定は撮影には不要） | — |
| カメラの再起動 | Button | カメラを起動できなかったときだけ表示する。押すとカメラを起動し直す | — |
| 権限の案内 | 画面表示 | カメラの権限がないとき、プレビューの代わりに説明（MSG-022）と「カメラを許可する」（拒否された場合）または「設定を開く」（今後表示しないを選ばれた場合）を表示する | — |
| 自動撮影スイッチ（O-05） | Switch | 自動撮影のオン／オフ。対象フォルダが未設定、対象ラベルが 0 件、ラベル一覧の読み込み前は押せない（オフ表示） | — |
| 対象を選ぶ（O-05） | Button | ラベル選択画面（下記）を開く | — |
| 対象ラベル（O-05） | Text | 「対象: person, dog」のように、選んだラベルをモデルの順で表示する。0 件なら MSG-027 | — |
| 自動撮影の状態（O-05） | Text | 自動撮影がオンのときだけ表示する。準備中（MSG-026）、監視中（MSG-024）、保存中（MSG-029）、対象が外れるのを待つ（MSG-025）、エラー（モデルを読み込めない: MSG-012） | — |
| ラベル選択画面（O-05） | Modal | モデルのラベル一覧をチェックボックスで複数選ぶ。絞り込みの入力欄と、選んだ件数を表示する。「決定」で保存し、「キャンセル」・戻るでは変更しない | — |

**処理内容**

| アクション | トリガー | 処理内容 |
| --- | --- | --- |
| 権限確認 | 画面表示 | `CAMERA` 権限を確認し、未許可なら 1 回だけ要求する。拒否された場合は説明と、もう一度許可する導線または OS 設定画面への導線を表示する。アプリが前面に戻るたびに確認し直す（OS の設定で許可した場合に反映する） |
| 撮影 | 撮影ボタン | `SnapCameraView` の `takePhoto` コマンドを呼ぶ。ネイティブ側で、対象フォルダに `SNAP_yyyyMMdd_HHmmss.jpg`（同名があれば末尾に `_1`, `_2`…）として保存する。処理記録は作らない（次回の一括処理で未処理として見つかる） |
| 結果表示 | `onCaptureResult` を受信 | 保存結果を表示し、撮影ボタンを押せる状態に戻す。撮影 1 回につき結果は必ず 1 回届く |
| 準備完了 | `onCameraReadyChange` を受信 | `ready=true` で撮影ボタンを押せるようにする（起動に失敗していた場合は、自然に復帰したものとして再起動ボタンを消す）。`ready=false` で押せなくする |
| 起動の失敗 | `onCameraError` を受信 | エラー内容を表示し、「カメラの再起動」ボタンを出す。タブに戻ったときや、アプリが前面に戻ったときも起動し直す |
| 停止 | 画面非表示 / バックグラウンド | `active=false` にしてカメラを解放する（自動撮影の監視とモデルも解放する） |
| 自動撮影の読み込み（O-05） | 画面表示 | `getModelLabels()` と `getAutoCaptureSettings()` を読む。モデルにないラベルは除かれて返る |
| 自動撮影のオン／オフ（O-05） | スイッチ | 画面の表示をすぐ切り替え、`saveAutoCaptureSettings()` で保存する。保存は呼んだ順に 1 件ずつ行う。失敗したら直前の保存値に戻し、MSG-028 を表示する |
| 対象ラベルの選択（O-05） | ラベル選択画面の「決定」 | 選んだラベルをモデルの順で保存する。0 件にした場合は自動撮影もオフにする |
| 自動撮影（O-05） | `autoCapture=true` かつ対象ラベルあり、かつカメラが動いている | ネイティブ側でプレビューを解析し（最大 5 フレーム/秒）、対象ラベルのどれかが設定のしきい値以上で 2 フレーム続けて写ったら撮影する。撮影の方法・保存先は「撮影」と同じ。撮影後は、対象が 2 秒以上（かつ 3 フレーム以上）写らなくなるまで次を撮らない |
| 自動撮影の結果（O-05） | `onCaptureResult`（`trigger='auto'`） | 「自動で撮影しました（ラベル）: ファイル名」（MSG-023）、失敗時はエラー内容を表示する。手動撮影の「保存しています…」は解除しない |
| 自動撮影の状態（O-05） | `onAutoCaptureStatus` | 状態の表示を更新する。`saving` の間は撮影ボタンを押せなくする（同時に保存できるのは 1 枚だけのため） |

#### SCR-03: 設定画面

**表示項目**

| 項目名 | 種別 | 説明 | 入力チェック |
| --- | --- | --- | --- |
| 対象フォルダ | Text + Button | 「フォルダを選択」で SAF のフォルダ選択を開く | 選択必須 |
| AWS リージョン | TextInput | 例: `ap-northeast-1` | 必須。`^[a-z]{2}(-[a-z]+)+-\d$` |
| バケット名 | TextInput | 例: `snapsort-photos` | 必須。3〜63 文字、`^[a-z0-9][a-z0-9.-]*[a-z0-9]$`、`..` を含まない |
| ベースフォルダ | TextInput | 例: `snapsort` | 必須。1〜200 文字、`^[A-Za-z0-9!_.*'()/-]+$`。先頭・末尾の `/`、`//`、`..`、`\` は不可 |
| Cognito ID プール ID | TextInput | 例: `ap-northeast-1:xxxxxxxx-...` | 必須。`^[a-z]{2}(-[a-z]+)+-\d:[0-9a-f-]{36}$`。リージョン部分は「AWS リージョン」と一致すること |
| 信頼度しきい値 | Slider + Text | 0.10〜0.95（0.05 刻み）、初期値 0.50 | 範囲内 |
| 接続テストボタン | Button | 一時認証情報が取得できるかを確認する | — |
| 保存ボタン | Button | 入力チェックをして保存する | — |
| モデル情報 | Text | 使用中のモデル名とクラス数（読み取り専用） | — |

**処理内容**

| アクション | トリガー | 処理内容 |
| --- | --- | --- |
| 初期表示 | 画面表示 | `getSettings()` と `getModelInfo()` を表示する |
| フォルダ選択 | フォルダ選択ボタン | `pickTargetFolder()` を呼ぶ。選んだツリー URI の読み書き権限を永続化する（撮影写真の保存に書き込みも使う）。フォルダを変えた場合、以前のフォルダの権限は解放する。一括処理の実行中は選べない（実行中のフォルダの権限を解放してしまうため。ボタンも押せなくする） |
| 保存 | 保存ボタン | `saveSettings()` で、ネイティブ側の検証を正とする。エラーがあれば項目ごとに表示する。一括処理の実行中は保存できない（ボタンも押せなくする） |
| 入力中の画面移動 | タブの切り替え | 未保存の入力は保持する。保存済みの値で入力欄を埋め直すのは、未保存の変更がないときだけ |
| 接続テスト | 接続テストボタン | `testConnection()` を呼ぶ。Cognito から一時認証情報が取得できるかだけを確認する。S3 への書き込み権限は、実際の送信で確認する。保存済みの設定で確認するため、未保存の変更がある間は押せない |
| 結果の表示 | 保存・接続テスト・フォルダ選択の完了 | 画面下部に数秒で消えるメッセージ（トースト）で表示する。画面をスクロールしていても見える位置に出す |

---

## 3. API 設計（ネイティブモジュールのインターフェースと AWS API）

本システムはサーバー API を持たない（`docs/specs/api/openapi.yaml` は作成しない）。代わりに、React Native ⇔ Kotlin 間のインターフェースと、利用する AWS API を定義する。正本は Codegen の仕様ファイル（`src/specs/NativeSnapSort.ts`、`src/specs/SnapCameraViewNativeComponent.ts`）とする。

### 3-1. TurboModule 公開関数（SnapSortModule）

| 関数 | シグネチャ（TS） | 概要 |
| --- | --- | --- |
| `getSettings` | `getSettings(): Promise<Settings>` | DataStore から設定を読む。未設定の項目は `null` |
| `saveSettings` | `saveSettings(input: SettingsInput): Promise<SaveResult>` | 検証して保存する。`SaveResult = { ok: boolean, errors: FieldError[] }` |
| `pickTargetFolder` | `pickTargetFolder(): Promise<FolderInfo \| null>` | SAF でフォルダを選び、権限を永続化して保存する。キャンセル時は `null` |
| `testConnection` | `testConnection(): Promise<ConnectionResult>` | Cognito から一時認証情報が取得できるかを確認する |
| `getModelInfo` | `getModelInfo(): Promise<ModelInfo>` | `{ name, version, numClasses, inputSize }` |
| `startBatch` | `startBatch(): Promise<string>` | 一括処理を登録し、実行 ID を返す。実行中なら既存の ID を返す（重複登録しない） |
| `cancelBatch` | `cancelBatch(): Promise<void>` | 実行中の一括処理を取り消す |
| `getBatchStatus` | `getBatchStatus(): Promise<BatchStatus \| null>` | 実行中の処理か、最新の実行の状態 |
| `getModelLabels`（O-05） | `getModelLabels(): Promise<string[]>` | 同梱モデルのラベル一覧（クラス ID の順） |
| `getAutoCaptureSettings`（O-05） | `getAutoCaptureSettings(): Promise<AutoCaptureSettings>` | 保存済みの自動撮影の設定。モデルにないラベルは除き、モデルの順で返す |
| `saveAutoCaptureSettings`（O-05） | `saveAutoCaptureSettings(input: AutoCaptureSettings): Promise<AutoCaptureSettings>` | 保存する。モデルにないラベルは捨て、保存した値を返す |

### 3-2. イベント・ネイティブコンポーネント

| 種別 | 名前 | ペイロード / props | 概要 |
| --- | --- | --- | --- |
| イベント（Native → JS） | `onBatchProgress` | `BatchStatus` | 写真 1 枚の処理が終わるごとと、状態が変わったときに通知する。実行記録（`batch_run`）の最新行を監視して送るため、中断後に書かれる最終状態も必ず届く |
| コンポーネント | `SnapCameraView` | `active: boolean` | `true` の間、カメラを動かす（Preview + ImageCapture + ImageAnalysis） |
| コンポーネント（O-05） | `SnapCameraView` | `autoCapture?: boolean`（既定 false）, `targetLabels?: string[]`, `threshold?: number`（既定 0.5） | `active` かつ `autoCapture` かつ `targetLabels` が空でない間、プレビューを解析して自動撮影する。`threshold` は設定画面のしきい値 |
| コマンド | `SnapCameraView.takePhoto()` | なし | 撮影して対象フォルダに保存する |
| イベント（コンポーネント） | `onCaptureResult` | `CaptureResult` | 撮影 1 枚の保存結果 |
| イベント（コンポーネント） | `onCameraError` | `{ code: string, message: string }` | カメラのエラー |
| イベント（コンポーネント） | `onCameraReadyChange` | `{ ready: boolean }` | カメラが開いて撮影できる状態になった（`true`）／その状態でなくなった（`false`） |
| イベント（コンポーネント、O-05） | `onAutoCaptureStatus` | `{ state: 'off' \| 'loading' \| 'watching' \| 'saving' \| 'waiting' \| 'error', errorCode: string \| null }` | 自動撮影の状態が変わったときに送る。ビューの破棄時は送らない |

### 3-3. 主なデータ型

| 型 | フィールド |
| --- | --- |
| `Settings` | `targetFolderUri: string \| null`, `targetFolderName: string \| null`, `awsRegion: string \| null`, `bucket: string \| null`, `basePrefix: string \| null`, `identityPoolId: string \| null`, `confidenceThreshold: number` |
| `FieldError` | `field: string`, `code: string`, `message: string` |
| `BatchStatus` | `runId: string`, `state: 'QUEUED' \| 'RUNNING' \| 'SUCCEEDED' \| 'FAILED' \| 'CANCELLED'`, `total`, `processed`, `uploaded`, `failed`, `unknown: number`, `startedAt: string`, `finishedAt: string \| null`, `errorCode: string \| null` |
| `CaptureResult` | `ok: boolean`, `fileName: string \| null`, `errorCode: string \| null`, `trigger: 'manual' \| 'auto'`, `label: string \| null`（自動撮影のきっかけになったラベル） |
| `AutoCaptureSettings`（O-05） | `enabled: boolean`, `labels: string[]` |

- `BatchStatus.state` が `FAILED` になるのは、処理全体を続けられない場合だけである。具体的には、設定不足、フォルダの権限喪失、モデルの読み込み失敗がこれに当たる。
- 写真 1 枚ごとの失敗は `failed` 件数として数え、処理全体は続ける。

### 3-4. 利用する AWS API

| API | 呼び出し元 | 用途 |
| --- | --- | --- |
| Cognito Identity `GetId` | CredentialsProvider | ゲスト ID を取得する（初回のみ。ID は DataStore に保存して再利用する） |
| Cognito Identity `GetCredentialsForIdentity` | CredentialsProvider | 一時認証情報（有効期間 1 時間）を取得する。期限の 5 分前を過ぎたら取り直す |
| S3 `PutObject` | S3Uploader | 元の写真を送信する。`Content-Type` と、ユーザー定義メタデータ（5-2 FILE-03）を付ける |

---

## 4. バッチ処理設計

### 4-1. バッチ処理一覧

| ID | バッチ名 | 実行タイミング | 概要 |
| --- | --- | --- | --- |
| BAT-01 | フォルダ一括処理（BatchWorker） | ホーム画面の処理開始時（利用者が開始するときだけ。定期実行はしない） | 対象フォルダの未処理・失敗写真を、分類して送信する |

### 4-2. BAT-01 詳細

- **実行方式**:
  - WorkManager の `OneTimeWorkRequest`。一意名 `snapsort-batch`、`ExistingWorkPolicy.KEEP` で二重に起動しない。
  - `setForeground()` で、フォアグラウンドサービス（種別 `dataSync`）として動かし、進捗を通知に表示する。
  - ネットワークの制約は付けない（オフラインでも分類と記録を進める）。
- **入力**:
  - DataStore の設定
  - 対象フォルダの直下にあるファイル一覧（`DocumentsContract` で照会）
  - Room の処理記録
- **処理内容**:
  1. 設定と、フォルダの権限が有効かを確認する。だめなら処理全体を `FAILED` にする（errorCode: `SETTINGS_INCOMPLETE` / `FOLDER_PERMISSION_LOST`）。
  2. 対象フォルダ直下のファイルを列挙し、MIME 種別で絞り込む（`image/jpeg`、`image/png`、`image/heic`、`image/heif`）。サブフォルダは対象にしない。0 バイトのファイルも対象にしない（カメラで保存中の写真。次回の対象になる）。
  3. 各ファイルについて `(folder_uri, document_id)` で処理記録を引き、次の写真を対象にする。
     - 記録がないもの
     - 状態が `PENDING` か `FAILED` のもの
     - 状態が `UPLOADED` のものは除く。
  4. 対象件数を確定し、進捗を通知する。
  5. 1 枚ずつ `PhotoProcessor.process()` を呼ぶ（6 の流れ）。1 枚ごとに進捗を更新する。取り消されたら、その 1 枚が終わった時点で止める。
  6. 終了時に `batch_run` を更新する（`SUCCEEDED` / `CANCELLED` / `FAILED`）。
     - 取り消しが最後の 1 枚の後に届いた場合（未処理が残っていない場合）は `SUCCEEDED` とする。
     - 利用者の取り消しではなく、システムが処理を止めた場合（実行時間の上限・制約の変化など）は、`RUNNING` のまま残す。WorkManager が同じ実行を再開し、その回の件数は 0 から数え直す（送信済みの写真は対象から外れる）。
- **PhotoProcessor の流れ（1 枚分）**:
  1. 処理記録を `PENDING` で作る（すでにあれば再利用する）。
  2. 画像を読み込む。長辺が 640 以上になる範囲で縮小して読み込み、EXIF の回転を反映する。
  3. YOLO26n で推論し、ラベルを決める（`unknown` を含む）。
  4. S3 キーを生成し、元のファイルのバイト列をそのまま `PutObject` する。
  5. 成功したら `UPLOADED`、失敗したら `FAILED` として、エラーコードと試行回数を記録する。
- **出力**: S3 上の写真、処理記録・実行記録の更新、進捗イベント。
- **エラー時の挙動**:
  - **画像を読み込めない（破損・非対応）**: その写真を `FAILED`（`DECODE_ERROR`）にして次へ進む。
  - **推論に失敗した**: その写真を `FAILED`（`INFERENCE_ERROR`）にして次へ進む。
  - **送信に失敗した**:
    - ネットワークエラー・5xx・スロットリング: 最大 3 回まで再試行する（1 秒・2 秒・4 秒の待ち。ジッター付き）。
    - 認証情報の期限切れ（`ExpiredToken`）: 認証情報を取り直して 1 回だけ再試行する。
    - 403（権限なし）や設定誤り: 再試行せず `FAILED`（`UPLOAD_FORBIDDEN` など）にする。
  - **ネットワークがない**: 分類だけ行い、送信は `FAILED`（`NETWORK_UNAVAILABLE`）にする。次回の一括処理で再送する。
  - **アプリのプロセスが終了した**: `PENDING` のまま残った写真は、次回の対象になる。WorkManager が実行を再開しないまま `QUEUED` / `RUNNING` で残った実行記録は、次の起動時に閉じる（`FAILED` または `CANCELLED`）。

---

## 5. 帳票・ファイル設計

### 5-1. 帳票・ファイル一覧

| ID | 名称 | 出力トリガー | フォーマット | 概要 |
| --- | --- | --- | --- | --- |
| FILE-01 | モデル一式（入力） | 推論エンジンの初期化時 | `.tflite` + `labels.txt` + `model.json` | `assets/models/` に同梱する。差し替えの単位 |
| FILE-02 | 撮影写真（出力） | カメラで撮影したとき | JPEG | 対象フォルダに `SNAP_yyyyMMdd_HHmmss.jpg` として保存する |
| FILE-03 | S3 送信オブジェクト（出力） | 分類後 | 元の形式のまま | `{basePrefix}/{label}/{送信ファイル名}` |

### 5-2. 帳票・ファイル仕様

#### FILE-01: モデル一式

- **`yolo26n.tflite`**
  - Ultralytics の `YOLO("yolo26n.pt").export(format="litert", nms=False)` で作る（FP32。NMS 不要の出力）。手順は `tools/export_model.py` にまとめてある。
  - `nms=False` を省くと、出力が NMS 前の生の形（`[1, 84, 8400]`）になるので注意する。
  - APK 内では非圧縮にする（`androidResources.noCompress += "tflite"`）。メモリマップで読み込む。
- **`labels.txt`**: 1 行 1 クラス。行番号がクラス ID（0 始まり）に対応する。COCO 80 クラス。
- **`model.json`**: モデルの入出力仕様を外出しする。差し替え時はこれを書き換える。

  ```json
  {
    "name": "yolo26n-coco",
    "version": "1",
    "modelFile": "yolo26n.tflite",
    "labelsFile": "labels.txt",
    "inputSize": 640,
    "inputLayout": "NCHW",
    "outputFormat": "end2end_xyxy_conf_cls",
    "maxDetections": 300
  }
  ```

  - 実物で確認した値（2026-12-05）: 入力 `[1, 3, 640, 640]` float32（NCHW）、出力 `[1, 300, 6]` float32（`x1, y1, x2, y2, score, classId`）。
  - bbox はピクセル単位（0〜640）で、0〜1 に正規化された値ではない。分類には bbox を使わないため影響はない。
- **起動時の検証**: 読み込み時に、`model.json` とテンソルの形状が一致するか、ラベル一覧が妥当か（空でない・`unknown` を含まない）を検証する。問題があれば、推論を使う処理を `MODEL_INVALID` で止める。
  - NMS 不要の出力ではテンソルからクラス数を読み取れないため、ラベル数とモデルのクラス数の一致は検証しない。ラベルの範囲外のクラス ID は、推論のたびに捨てる。

#### FILE-03: S3 送信オブジェクト

- **キー**: `{basePrefix}/{label}/{capturedAt:yyyyMMdd'T'HHmmss}_{uid12}_{originalName}`
  - **`label`**: ラベルを小文字にし、空白を `_` に置き換える。英数字・`_`・`-` 以外の文字は `_` にする（例: `traffic light` → `traffic_light`）。
  - **`capturedAt`**: EXIF の `DateTimeOriginal` を使う。なければファイルの更新日時を使う（端末のタイムゾーン）。
  - **`uid12`**: UUID v4 の先頭 12 桁（16 進数）。
  - **`originalName`**: 元のファイル名。英数字・`.`・`_`・`-` 以外の文字は `_` にし、最大 100 文字とする。
  - 例: `snapsort/dog/20261205T101530_3f9a1c0b7e21_IMG_0012.jpg`
- **Content-Type**: 元のファイルの MIME 種別。
- **ユーザー定義メタデータ**

  | キー | 値の例 |
  | --- | --- |
  | `x-amz-meta-label` | `dog`（キーの `label` と同じく置き換えた値。S3 のメタデータは ASCII に限られるため） |
  | `x-amz-meta-confidence` | `0.9132`（`unknown` のときは最大の信頼度。検出がなければ `0`） |
  | `x-amz-meta-model` | `yolo26n-coco@1` |
  | `x-amz-meta-captured-at` | `2026-12-05T10:15:30+09:00` |
  | `x-amz-meta-app-version` | `1.0.0` |

---

## 6. ストレージ設計

### 6-1. 使用ストレージ

| ストレージ種別 | 製品・技術 | 用途 | 選定理由 |
| --- | --- | --- | --- |
| APK assets | AssetManager | モデル一式の同梱 | オフラインで推論でき、実行時のダウンロードが不要 |
| 端末内 DB | Room（SQLite、アプリ専用領域） | 処理記録・実行記録 | 件数が多く（最大で数千件規模）、条件で検索するため |
| 設定 | DataStore（Preferences、アプリ専用領域） | S3 設定・しきい値・対象フォルダ・ゲスト ID | キーと値の少量データで、非同期かつ安全に読み書きできる |
| 対象フォルダ | SAF ツリー URI | 写真の読み取り・撮影写真の保存 | ストレージ権限なしで、利用者が選んだフォルダだけにアクセスできる |
| クラウド | Amazon S3 | 分類済み写真の保存（共有） | 要件で指定された保存先 |

### 6-2. データモデル

```mermaid
erDiagram
  batch_run ||--o{ photo_record : "最後に処理した実行"
  batch_run {
    TEXT run_id PK
    TEXT state
    INTEGER total
    INTEGER uploaded
    INTEGER failed
    INTEGER unknown_count
    TEXT error_code
    INTEGER started_at
    INTEGER finished_at
  }
  photo_record {
    INTEGER id PK
    TEXT folder_uri
    TEXT document_id
    TEXT display_name
    TEXT mime_type
    INTEGER size_bytes
    INTEGER last_modified
    TEXT status
    TEXT label
    REAL confidence
    INTEGER captured_at
    TEXT model_name
    TEXT s3_key
    TEXT error_code
    TEXT error_message
    INTEGER attempt_count
    TEXT last_run_id FK
    INTEGER created_at
    INTEGER updated_at
  }
```

### 6-3. テーブル定義

#### photo_record（写真ごとの処理記録）

| カラム | 型 | 制約 | 説明 |
| --- | --- | --- | --- |
| id | INTEGER | PK, AUTOINCREMENT | 内部 ID |
| folder_uri | TEXT | NOT NULL | 対象フォルダのツリー URI |
| document_id | TEXT | NOT NULL | SAF のドキュメント ID（フォルダ内で一意） |
| display_name | TEXT | NOT NULL | 元のファイル名 |
| mime_type | TEXT | NOT NULL | MIME 種別 |
| size_bytes | INTEGER | NOT NULL | ファイルサイズ |
| last_modified | INTEGER | NOT NULL | 更新日時（エポックミリ秒） |
| status | TEXT | NOT NULL, `PENDING` / `UPLOADED` / `FAILED` | 処理状態 |
| label | TEXT | NULL 可 | 決定したラベル（未分類なら NULL） |
| confidence | REAL | NULL 可 | 採用した信頼度（`unknown` のときは全検出の最大スコア。検出がなければ 0） |
| captured_at | INTEGER | NULL 可 | 撮影日時（エポックミリ秒）。分類時に確定し、再送でも同じ値をメタデータに入れる |
| model_name | TEXT | NULL 可 | 例: `yolo26n-coco@1` |
| s3_key | TEXT | NULL 可 | 送信先キー（初回生成後は再送でも同じキーを使う） |
| error_code | TEXT | NULL 可 | 最後のエラーコード |
| error_message | TEXT | NULL 可 | 最後のエラー内容（認証情報は含めない） |
| attempt_count | INTEGER | NOT NULL, DEFAULT 0 | 送信を試行した通算回数 |
| last_run_id | TEXT | NULL 可, FK → batch_run.run_id | 最後に処理した一括実行 |
| created_at | INTEGER | NOT NULL | 作成日時 |
| updated_at | INTEGER | NOT NULL | 更新日時 |

- 一意制約: `(folder_uri, document_id)`
- インデックス: `(folder_uri, status)`

#### batch_run（一括処理の実行記録）

| カラム | 型 | 制約 | 説明 |
| --- | --- | --- | --- |
| run_id | TEXT | PK | WorkManager の作業 ID（UUID） |
| state | TEXT | NOT NULL, `QUEUED` / `RUNNING` / `SUCCEEDED` / `FAILED` / `CANCELLED` | 状態 |
| total | INTEGER | NOT NULL, DEFAULT 0 | 対象件数 |
| uploaded | INTEGER | NOT NULL, DEFAULT 0 | 送信成功の件数 |
| failed | INTEGER | NOT NULL, DEFAULT 0 | 失敗の件数 |
| unknown_count | INTEGER | NOT NULL, DEFAULT 0 | `unknown` に分類した件数（送信成功分） |
| error_code | TEXT | NULL 可 | 処理全体が失敗したときの理由 |
| started_at | INTEGER | NOT NULL | 開始日時 |
| finished_at | INTEGER | NULL 可 | 終了日時 |

- 保持期間: 最新 50 件を超えた古い実行記録は、起動時に削除する。

#### DataStore（設定）のキー

| キー | 型 | 既定値 | 説明 |
| --- | --- | --- | --- |
| `target_folder_uri` / `target_folder_name` | String | なし | 対象フォルダ |
| `aws_region` / `bucket` / `base_prefix` / `identity_pool_id` | String | なし | S3 設定 |
| `confidence_threshold` | Float | 0.50 | 信頼度しきい値 |
| `cognito_identity_id` | String | なし | 取得済みのゲスト ID（ID プール ID を変えたらクリアする） |
| `auto_capture_enabled` | Boolean | false | 自動撮影のオン／オフ（O-05） |
| `auto_capture_labels` | String Set | 空 | 自動撮影の対象ラベル（O-05）。順序は持たない（読むときにモデルの順に並べる） |

### 6-4. S3 側の構成

```text
s3://{bucket}/
  {basePrefix}/
    person/   20261205T101530_3f9a1c0b7e21_IMG_0012.jpg
    dog/      ...
    unknown/  ...
```

---

## 7. 非機能設計

### 7-1. 可用性

- 推論は端末内で完結し、AWS の障害時やオフライン時も分類はできる（5-1-2 に対応）。
- 送信できなかった写真は `FAILED` として記録し、次回の一括処理で再送する。
  - `PENDING` で取り残された写真（プロセス終了時など）も、次回の対象にする。
  - 送信が成功するまで、処理記録からは消さない。
- 処理記録が消えた場合は、全写真が再送される。キーに `uid12` を含むため上書きは起きず、二重保存として許容する（Q-08）。
- 独自のサーバーを持たないため、冗長化は不要。可用性は S3・Cognito に依存する。

### 7-2. 性能

| 項目 | 目標 | 設計上の手当て |
| --- | --- | --- |
| 画面表示 | 1 秒以内 | 画面は RN で描画し、重い処理はネイティブのバックグラウンドスレッドで行う |
| カメラプレビュー | 2 秒以内 | CameraX をカメラ画面の表示時だけ起動する |
| 分類 1 枚 | 1 秒以内（中程度の性能の arm64 端末） | 縮小して読み込む。Interpreter は実行ごとに 1 回だけ作って使い回す。CPU で 4 スレッド |
| 撮影から保存完了 | 2 秒以内 | ImageCapture の出力を対象フォルダの OutputStream へ直接書き込む。同名の確認のためにフォルダを一覧しない（数千枚のフォルダでも時間が延びない） |
| 自動撮影の監視（O-05） | プレビューが固まらない。撮影から保存完了 2 秒以内を保つ | 解析は専用の 1 スレッドで行い、最大 5 フレーム/秒に間引く。処理中に届いたフレームは捨てる（`STRATEGY_KEEP_ONLY_LATEST`）。写真の保存中は解析しない。モデルは自動撮影がオンでカメラが動く間だけ読み込み、CPU 2 スレッドで動かす |
| 1,000 枚の一括処理 | メモリ不足で落ちない | 1 枚ずつ読み込んで解放する（Bitmap は使い終わったら `recycle` する。再利用は、実測で目標に届かない場合に検討する）。送信はストリームで行う |

- 送信は 1 枚ずつ順に行う（並列にしない）。端末と回線の負荷を抑えるため。
- **カメラ撮影と一括処理が同時に動く場合**: 自動撮影（O-05）は一括処理とは別のモデル（Interpreter）を使うため、推論は競合しない（CPU は分け合う）。一括処理の実行中に撮影した写真は、その実行の対象一覧が確定した後であれば、次回の対象になる。撮影の保存中（作成直後の 0 バイトのファイル）に一括処理が始まった場合、そのファイルは対象にせず、次回の対象になる。

### 7-3. セキュリティ

| 観点 | 設計 |
| --- | --- |
| 認証 | Cognito ID プールのゲストアクセス（拡張フロー: `GetId` → `GetCredentialsForIdentity`）。固定のアクセスキーはアプリに入れない |
| 認可 | 未認証ロールのポリシーは、`s3:PutObject` だけを `arn:aws:s3:::{bucket}/{basePrefix}/*` に許可する（下記）。読み取り・一覧・削除・ACL 変更は許可しない |
| 端末権限 | `CAMERA`、`INTERNET`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_DATA_SYNC`、`POST_NOTIFICATIONS`（Android 13 以上）。ストレージ権限は使わず、SAF で選んだフォルダだけにアクセスする。カメラは必須の機能にしない（`uses-feature` の `required=false`。カメラのない端末でも一括処理のために入れられる） |
| 通信 | HTTPS だけを使う（`usesCleartextTraffic=false`）。バケットポリシーでも、HTTPS 以外のリクエストを拒否する |
| 保存データ | S3 は Block Public Access を有効にし、SSE-S3 で保存する。端末内の設定・記録はアプリ専用の領域に置き、自動バックアップの対象から外す（`allowBackup=false`）。一時認証情報はメモリにだけ持つ |
| ログ | 処理記録にエラー内容を残す。Logcat やリリースビルドに、認証情報や署名付きのリクエストを出力しない |
| 監査 | S3 のサーバーアクセスログか、CloudTrail のデータイベントを、運用者の判断で有効にする |
| 悪用リスク | ID プール ID は抜き取られうる前提とし、次の対策をとる。<br>・書き込みは指定フォルダへの PutObject だけに限る<br>・ライフサイクルルールを設定する<br>・AWS Budgets の費用アラートを設定する<br>運用手順書（`infra/terraform/README.md`）に記載する |
| AWS 構成 | `infra/terraform/` で作る（バケット・ID プール・ゲストロール・ロールの割り当て・任意の費用アラート）。ベースフォルダの `*` は、IAM のリソース指定ではワイルドカードになり書き込める範囲が広がるため、Terraform 側の入力チェックで拒否する（アプリの入力チェックでは許可したまま）。途中で止まったマルチパートアップロードは 1 日で削除する |
| アプリの署名 | リリースビルドは、利用者が作った署名鍵で署名する。鍵とパスワードはリポジトリに入れず、手元の `~/.gradle/gradle.properties` か環境変数（`SNAPSORT_UPLOAD_*`）から読む。設定がなければ署名なしで出力し、デバッグ用の共有鍵では署名しない |

**未認証ロールの IAM ポリシー（例）**

```json
{
  "Version": "2012-10-17",
  "Statement": [{
    "Effect": "Allow",
    "Action": "s3:PutObject",
    "Resource": "arn:aws:s3:::{bucket}/{basePrefix}/*"
  }]
}
```

信頼ポリシーには、`cognito-identity.amazonaws.com:aud = {identityPoolId}` と `cognito-identity.amazonaws.com:amr = unauthenticated` の条件を付ける。

---

## 8. 要件トレーサビリティ

| 要件 | 対応する設計 |
| --- | --- |
| F-01 対象フォルダ設定 | AF-01、SCR-03、`pickTargetFolder`、DataStore |
| F-02 フォルダ一括処理 | AF-02、SCR-01、BAT-01、`startBatch` / `onBatchProgress` |
| F-03 カメラ撮影 | AF-03、SCR-02、SnapCameraView、FILE-02（分類・送信は BAT-01） |
| F-04 写真分類 | AF-04、YoloClassifier、FILE-01 |
| F-05 S3 自動送信 | AF-05、3-4、FILE-03、7-3 |
| F-06 処理済み記録 | AF-06、`photo_record` |
| F-07 失敗分の再送 | BAT-01 の対象条件（`PENDING` / `FAILED`） |
| F-08 S3 設定画面 | AF-07、SCR-03、`saveSettings` / `testConnection` |
| F-09 分類設定 | AF-08、SCR-03 |
| F-10 モデル差し替え対応 | AF-09、FILE-01（`model.json`） |
| O-02 処理の中断 | `cancelBatch`（口だけ） |
| O-05 自動撮影 | AF-10、SCR-02、SnapCameraView（`autoCapture` / `onAutoCaptureStatus`）、`getModelLabels` / `getAutoCaptureSettings` / `saveAutoCaptureSettings`、DataStore（`auto_capture_*`） |
| 非機能 5-1 / 5-2 / 5-3 | 7-1 / 7-2 / 7-3 |
| Q-01〜Q-08（仮の決め） | 本書では要件定義書の案どおりに設計した |

## 9. 詳細設計で確定する事項

- YOLO26n を書き出した実ファイルの、入出力テンソルの形状・データ型・座標系（`model.json` の確定値）。
- 前処理の詳細（レターボックスかリサイズか、正規化）と、出力の解析手順。
- Kotlin のパッケージ構成とクラス設計（`PhotoProcessor`、`YoloClassifier`、`S3Uploader`、`CredentialsProvider`、`BatchWorker`、Repository）。
- AWS SDK for Kotlin を Android で使うための Gradle 設定（依存の除外、minSdk、R8 ルール）。
- エラーコードの一覧と、画面に表示する文言。
- AWS 側リソースの構築手順（S3・ID プール・IAM ロール）。→ 確定: Terraform（`infra/terraform/`。手順は同ディレクトリの README）。
