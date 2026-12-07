# タスクリスト: 設定・一括処理・S3 送信（settings-batch-upload）

作成日: 2026-12-06  
ステータス: 完了

## 機能概要

仮の画面（モデル情報の表示だけ）を、詳細設計どおりのアプリに置き換える。2 つの機能に分けた 1 つ目で、カメラ（SCR-02）は次の機能（`camera-capture`）で扱う（2026-12-06 利用者決定）。

1. 下部タブ（ホーム／カメラ／設定）の画面遷移。カメラタブは次の機能までは「準備中」の仮画面にする。
2. 設定画面（SCR-03）: 対象フォルダの選択（SAF）、S3 設定（リージョン・バケット・ベースフォルダ・ID プール ID）、しきい値、接続テスト、保存。
3. ホーム画面（SCR-01）: 設定不足の案内、一括処理の開始・進捗・中断、前回の結果。
4. ネイティブ側: 設定の保存（DataStore）、処理記録（Room）、一括処理（WorkManager の BatchWorker → PhotoProcessor）、Cognito ゲストの一時認証情報、S3 への PutObject（再試行付き）。

AWS のリソースはまだない（2026-12-06 利用者回答）。送信はモックを使った単体テストで確かめ、AWS の構成を Terraform で用意する（apply は利用者が行う）。実際の送信の確認は、リソースを用意した後に行う。

## 受け入れ条件

- アプリを起動すると、下部タブ（ホーム／カメラ／設定）が表示され、ホームが初期表示になる。
- 設定画面
  - 「フォルダを選択」で SAF のフォルダ選択が開き、選んだフォルダ名が表示される。アプリを再起動しても残る。
  - 入力チェック（詳細設計 5-1-2）に違反した項目の下に、MSG-040〜047 が表示される。正しければ MSG-030 が出て保存される。
  - しきい値を 0.10〜0.95（0.05 刻み）で変更でき、モデル情報・ライセンス（AGPL-3.0）・ソースコードの URL が表示される。
  - 接続テストの成否が MSG-032 / MSG-033 で表示される。
  - 一括処理中は保存できない。
- ホーム画面
  - 設定が足りないときは MSG-001 の案内が出て、開始ボタンを押せない。案内から設定画面へ移れる。
  - 開始すると、進捗（処理済み／対象、成功・失敗・unknown の件数）が更新され、中断ボタンで止められる。
  - 終了すると、前回の結果欄に MSG-004〜007・010〜012 のいずれかが表示される。画面を開き直しても前回の結果が残る。
  - 処理中は通知（フォアグラウンドサービス）が表示される。
- 一括処理
  - 対象フォルダ直下の JPEG / PNG（API 28 以上は HEIC / HEIF も）のうち、送信済み以外の写真が対象になる。
  - オフライン（または AWS 未構築）でも分類は行われ、送信は `FAILED` として記録される。次回の処理で再び対象になり、分類済みの写真は推論を省く。
  - 1 枚の失敗で処理全体は止まらない。
- 送信: S3 キー・メタデータ・再試行・エラーの分類が設計どおりであることを、単体テストで確かめる。
- `./gradlew testDebugUnitTest`、`npm test`、`npm run typecheck`、`npm run lint` がすべて通る。

## タスク

### グループ1: 依存・設定・共通（並行実行可能）
- [x] T1: AWS SDK for Kotlin の検証（U-03）
  - `aws.sdk.kotlin:s3` と `cognitoidentity` を追加し、minSdk 26 でビルド・起動できるか、APK サイズの増加を確かめる。
  - 問題があれば作業を止めて利用者に報告する（代案: OkHttp + 自前の SigV4）。
  - 結果（2026-12-06）: **採用する**。`aws.sdk.kotlin:s3` / `cognitoidentity` 1.9.53 を追加した。
    - ビルド: 重複クラスなし。debug APK は 156.55 MB → 161.10 MB（+4.55 MB、4 ABI 分）。
    - エミュレータ（API 35）で使い捨ての検証テストを実行した（検証後に削除）。
      - Cognito `GetId`（存在しない ID プール）→ `ResourceNotFoundException`。認証情報プロバイダーは呼ばれなかった（GetId は署名なしで送られる。詳細設計 6-2 の確認事項）。
      - S3 `PutObject`（偽のキー、`maxAttempts = 1`、メタデータ付き）→ `S3Exception`（AccessKeyId が存在しない）。署名とストリーム送信が動く。
    - 未確認: API 26 の実機・エミュレータでの実行（AVD は API 35 だけ）。
- [x] T2: Gradle の依存追加: Room（KSP）、DataStore、WorkManager、DocumentFile、Coroutines。JS 側: React Navigation（bottom-tabs）、`react-native-screens`、Slider（`@react-native-community/slider`）。
  - 結果（2026-12-06）: Room 2.8.5（KSP 2.3.15、スキーマは `android/app/schemas/` に書き出す）、DataStore 1.3.0、WorkManager 2.12.0（テスト用に work-testing）、DocumentFile 1.1.0。JS: `@react-navigation/native` 7.5.2、`@react-navigation/bottom-tabs` 7.22.0、`react-native-screens` 4.31.0、`@react-native-community/slider` 5.2.2（`npm audit --omit=dev` は 0 件）。
  - KSP が Gradle デーモンのメタスペース不足（OOM）で落ちたため、`gradle.properties` を `-Xmx4096m -XX:MaxMetaspaceSize=1024m` に上げた。
- [x] T3: AndroidManifest に権限を追加する（`ACCESS_NETWORK_STATE`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_DATA_SYNC`、`POST_NOTIFICATIONS`、`SystemForegroundService` の `dataSync`）。リリースでは `usesCleartextTraffic=false`。
  - 結果: 権限 4 件と `SystemForegroundService`（dataSync）を追加した。`CAMERA` は `camera-capture` で追加する。`usesCleartextTraffic` は RN の Gradle プラグインが debug=true（Metro 用）・release=false に設定済みのため、変更不要だった。
- [x] T4: `common/` に `AppLogger`、`Clock`、`IdGenerator`、`ServiceLocator` を追加し、`ErrorCode` に不足しているコード（5-2-2）を足す。
  - 結果: `ErrorCode` は 5-2-2 のコードがすべてそろっていたため、変更なし（入力チェックの `V_*` は `SettingsValidator`（T7）で扱う）。`AppLogger`（Sink を差し替え可能、`maskPoolId`）、`Clock`、`IdGenerator`、`ServiceLocator`（`MainApplication.onCreate` で初期化）を追加した。`AppLoggerTest` 6 件を追加した。

### グループ2: データ層（T2 完了後、並行実行可能）
- [x] T5: `data/` Room: `AppDatabase`（`snapsort.db` v1、スキーマを書き出す）、`PhotoRecordEntity` / `PhotoRecordDao`、`BatchRunEntity` / `BatchRunDao`、`PhotoStatus` / `RunState` の TypeConverter（詳細設計 4-1）。
  - 結果（2026-12-06）: `data/Statuses.kt`（`PhotoStatus`・`RunState`・TypeConverter）、`data/BatchRun.kt`（Entity + DAO）、`data/PhotoRecord.kt`（Entity + DAO、`PhotoMeta`）、`data/AppDatabase.kt`。スキーマは `android/app/schemas/com.snapsort.data.AppDatabase/1.json`。
  - 設計からの補足（フェーズ5で設計書に反映する）: `markUploaded` に成功時の試行回数 `attempts` を追加した（`attempt_count` は送信の通算試行回数のため、成功した試行も数える）。`BatchRunDao` に `findById`・`updateState` を追加した。`finish` は QUEUED / RUNNING を受け付けない。
  - テスト: `RecordDaoInstrumentedTest` 11 件（エミュレータで全件成功）。
- [x] T6: `data/SettingsRepository` と `Settings`（DataStore、4-2 のキー。ID プール ID が変わったら `cognito_identity_id` をクリア）。
  - 結果: `data/SettingsRepository.kt`（`Settings`・`S3Settings`、`saveS3`・`saveTargetFolder`・`saveCognitoIdentityId`・`clearCognitoIdentityId`）。ID プール ID の変更時は同じ edit 内でゲスト ID を消す。`ServiceLocator` に `database`・`settings` を追加した。
  - テスト: `SettingsRepositoryTest` 6 件（JVM、一時ファイルの DataStore）。
- [x] T7: `settings/SettingsValidator`（5-1-2 の全ルール。純粋な Kotlin）。
  - 結果: `settings/SettingsValidator.kt`（`SettingsInput`・`ValidationCode`・`FieldError`・`ValidationResult`）。
  - 設計からの補足（フェーズ5で設計書に反映する）: 前後の空白は、ベースフォルダだけでなく全テキスト項目で除去する（貼り付けた値の空白で保存できない事態を防ぐ）。対象フォルダの有無は呼び出し側（`saveSettings`）が `hasFolder` で渡す。1 項目につきエラーは 1 件。リージョン自体が不正なときは、ID プールのリージョン不一致を出さない。`..` の判定は「区間が `..`」（`a..b` は可、`a/../b` は不可）。
  - テスト: `SettingsValidatorTest` 59 件（JVM）。

### グループ3: 送信（T1・T4 完了後、並行実行可能）
- [x] T8: `upload/S3KeyBuilder`（2-5 のアルゴリズム。純粋な Kotlin）
  - 結果（2026-12-06）: `upload/S3KeyBuilder.kt`、`upload/ObjectMetadata.kt`（FILE-03 のメタデータ。T13 で使う）。テスト: `S3KeyBuilderTest`。
  - 設計からの補足（フェーズ5で反映）: メタデータの `label` は、キーのフォルダと同じく置き換え後の値にした（S3 のメタデータは ASCII に限られ、差し替えたモデルのラベルが日本語の場合に送信できなくなるため）。100 文字超の切り詰めでは、`.` の後ろが 10 文字以内のときだけ拡張子として残す。
- [x] T9: `upload/RetryPolicy` と `upload/UploadErrorMapper`（純粋な Kotlin）
  - 結果: `upload/RetryPolicy.kt`（`canRetry`・`delayFor`、乱数は差し替え可能）、`upload/UploadErrorMapper.kt`（`UploadErrorKind`、`CredentialsException`）。テスト: `UploadPoliciesTest`。
  - 設計からの補足（フェーズ5で反映）: 期限切れとして扱うコードに `InvalidAccessKeyId`・`TokenRefreshRequired`・`RequestExpired`・`InvalidToken` を、リージョン違いに `AuthorizationHeaderMalformed`（400）を加えた。純粋な Kotlin なのは `classifyService(code, status)` で、`classify` は SDK の例外型を読む。
- [x] T10: `upload/CognitoCredentialsProvider`（1-5。キャッシュ、期限 5 分前の取り直し、`ResourceNotFound` で ID を取り直す、Mutex）
  - 結果: `upload/CognitoCredentialsProvider.kt`（`CognitoApi`・`CredentialSource` のインターフェースで SDK から切り離した。`current`・`fresh`・`invalidate`）、`upload/SdkClients.kt` の `SdkCognitoApi`（未署名の呼び出し。ResourceNotFound → ID の取り直し、TooManyRequests / InternalError / IOException / 5xx → 一時的）。テスト: `CognitoCredentialsProviderTest`。
  - 設計からの補足: キャッシュはリージョンと ID プール ID が一致するときだけ使う（設定の変更直後に古い認証情報を使わないため）。有効期限のない認証情報はキャッシュしない。
- [x] T11: `upload/S3ClientFactory`、`upload/NetworkChecker`、`upload/S3Uploader`（1-4。SDK の再試行は無効、ストリームは試行ごとに開き直す、メタデータ）
  - 結果: `upload/S3Uploader.kt`、`upload/SdkClients.kt` の `S3ClientFactory`（SDK の再試行なし、接続 10 秒・読み書き 60 秒）と `SdkObjectPutter`（ストリーム送信）、`upload/NetworkChecker.kt`。`ServiceLocator` に `credentials`・`uploader` を追加した。テスト: `S3UploaderTest`（SDK の本物の `S3Exception` で期限切れ・403・バケット違い・スロットリングを確認）。
  - 設計からの補足: 1 つの試行の中で期限切れが 2 回続いたら `CREDENTIALS_ERROR` で終える。Cognito の一時的なエラーで再試行を使い切った場合も `CREDENTIALS_ERROR` にする（原因が分かるように）。
  - 単体テストは計 289 件すべて成功。実際の AWS との通信は T24（AWS 構築後）で確認する。

### グループ4: パイプライン・一括処理（T5・T6・T11 完了後）
- [x] T12: `pipeline/SafFolderAccess`、`pipeline/ScannedFile`、`pipeline/FolderScanner`（6-4。直下のみ、対象 MIME、`display_name` 順）
  - 結果（2026-12-06）: `pipeline/SafFolderAccess.kt`（`ScannedFile` を含む。権限確認・直下の一覧・読み取り。撮影用の作成・削除は `camera-capture` で追加する）、`pipeline/FolderScanner.kt`、`pipeline/SafPhotoSource.kt`（実際の `PhotoSource` / `FolderGateway`）。テスト: `FolderScannerTest`。
  - 一覧できない（権限の取り消し・フォルダの削除）場合は `FOLDER_PERMISSION_LOST`。SAF がサイズを返さない場合は `sizeBytes = null`（記録には 0 を入れ、送信時に数える）。
- [x] T13: `pipeline/Outcome` と `pipeline/PhotoProcessor`（1-3。分類済みの FAILED は推論を省く、Bitmap を解放する）
  - 結果: `pipeline/PhotoProcessor.kt`（`Outcome`・`RunContext`・`PhotoSource`）、`inference/PhotoClassifier.kt`（`YoloClassifier` が実装する）。テスト: `PhotoProcessorTest`（Robolectric + インメモリの Room）。
  - 設計変更（フェーズ5で反映）: `photo_record` に `captured_at`（NULL 可）を追加した（スキーマ v1 のまま。未配布のため）。再送時に、初回と同じ撮影日時をメタデータに入れるため。`confidence` には、`unknown` のとき全検出の最大スコアを入れる（再送時のメタデータを初回と同じにするため）。想定外の例外は、その写真を `E_UNEXPECTED` で失敗にして処理を続ける。
- [x] T14: `batch/BatchNotifications`、`batch/BatchStatusMapper`、`batch/BatchWorker`（1-2）、`batch/BatchScheduler`（一意名 `snapsort-batch`、KEEP）。起動時に `pruneKeepingLatest(50)` を呼ぶ。
  - 結果: `batch/BatchStatus.kt`（`BatchStatusMapper`）、`batch/BatchNotifications.kt`（チャンネル `batch`、MSG-003）、`batch/BatchRunner.kt`（`doWork` の本体。WorkManager から切り離してテスト可能にした）、`batch/BatchWorker.kt`、`batch/BatchScheduler.kt`（`enqueue`・`cancel`・`observe`・`reconcile`）。`MainApplication` の起動時に `reconcile` と `pruneKeepingLatest(50)` を実行する。テスト: `BatchRunnerTest`。
  - 設計からの補足（フェーズ5で反映）: 実行記録（QUEUED）は enqueue の前に作る（`getBatchStatus` にすぐ出るように）。ワーカーは記録がなければ作る（`insertIfAbsent`）。QUEUED のまま中断した実行は `cancel` で CANCELLED にする（ワーカーが動かないため）。起動時、WorkManager 側で終わっているのに QUEUED / RUNNING のままの実行は、`reconcile` で FAILED（E_UNEXPECTED）または CANCELLED にする。各写真の処理は `NonCancellable` で最後まで行い、中断の確認は写真と写真の間だけにする。Android 12 以上でフォアグラウンドサービスを開始できない場合は、通知なしで処理を続ける。
  - 単体テスト計 312 件成功。端末の DAO テスト 11 件成功。アプリの起動を確認した。ワーカー・SAF を通した実際の一括処理は T24 で確認する。

### グループ5: JS との接続（T6・T7・T10・T14 完了後）
- [x] T15: Codegen 仕様 `src/specs/NativeSnapSort.ts` を 6-1 の全関数に広げる（カメラ以外）。
  - 結果: Codegen 生成 OK。`pickTargetFolder` は取消時 null、`getBatchStatus` は履歴なしで null を返す。
- [x] T16: `bridge/SnapSortModule` に `getSettings`・`saveSettings`・`pickTargetFolder`（ActivityEventListener）・`testConnection`・`startBatch`・`cancelBatch`・`getBatchStatus`・`onBatchProgress` を実装する。
  - 結果: 実装済み、既存 SnapSortModuleTest 9件 合格。保存は実行中なら `E_BATCH_RUNNING` で拒否。接続テストは保存済み設定で Cognito 認証情報を取得するだけ（S3 には書かない）。進捗は WorkManager の WorkInfo 変化ごとに DB の行を読んで送る。

### グループ6: 画面（T15 完了後。T16 とは並行可）
- [x] T17: `src/types.ts`、`src/messages.ts`（5-3 の全メッセージ）、`src/constants.ts`、`src/native/snapSort.ts`（ラッパーとイベント購読）
  - 結果: 完了（tsc OK）。
- [x] T18: フック `useSettings`・`useBatch`（7-3）
  - 結果: 完了。`useBatch` は初回読み込みよりイベントを優先する（遅い初回読み込みで新しい進捗を上書きしない）。
- [x] T19: 共通部品 `SetupBanner`・`ProgressPanel`・`LastRunSummary`・`FieldInput`・`ThresholdSlider`・`Toast`
  - 結果: 完了。追加で `Button`・`theme` を作成。進捗バーは View で描画（ライブラリ追加なし）。
- [x] T20: `SettingsScreen`（7-2）
  - 結果: 完了。設計からの補足（フェーズ5で反映）: 未保存の変更があるときは入力内容を保ち、接続テストは無効にする（保存済み設定で行うため）。
- [x] T21: `HomeScreen`（7-2。開始前に通知の権限を要求する）
  - 結果: 完了。エミュレータで表示を確認（未設定時のバナー・開始ボタン無効）。
- [x] T22: `navigation/RootTabs` と `App.tsx`（カメラタブは仮画面）。仮画面用だった既存テスト（`__tests__/App.test.tsx`）を新しい構成に合わせる。
  - 結果: 完了。MainActivity に `onCreate(null)`（react-native-screens 用）。旧テスト（仮画面用）を削除し、`__tests__/App.test.tsx`（画面 14件）・`__tests__/messages.test.ts`（20件）を新規作成、RNTL 14 と test-renderer を追加、jest の transformIgnorePatterns を設定。jest 34件・JVM 312件 合格、tsc・eslint・ktlint クリーン。

### グループ7: 動作確認・手順書（T16〜T22 完了後）
- [x] T23: `infra/terraform/`（`main.tf`・`variables.tf`・`outputs.tf`・`README.md`）で AWS の構成をコード化する（2026-12-06 利用者決定: Terraform のみ。Ansible は使わない）。
  - S3 バケット（Block Public Access、所有者の強制、SSE-S3、任意のライフサイクル）、Cognito ID プール（ゲストアクセス、クラシックフロー無効）、未認証ロール（信頼ポリシー・`s3:PutObject` だけのポリシー）、ロールの割り当て、任意の AWS Budgets 費用アラート。
  - 入力: リージョン・バケット名・ベースフォルダ・費用アラートのメール（任意）。出力: 設定画面に入れる値。
  - `terraform fmt` と `terraform validate` で確かめる。`terraform apply` は利用者が実行する。
  - 結果: `versions.tf`・`variables.tf`・`main.tf`・`outputs.tf`・`README.md`・`terraform.tfvars.example`・`tests/config.tftest.hcl` を作成。fmt・validate OK、`terraform test`（AWS をモック）7件 合格。追加: HTTP を拒否するバケットポリシー、未完了マルチパートの削除ルール。`base_prefix` の `*` は IAM のワイルドカードになるため Terraform 側で拒否（アプリは許可のまま。フェーズ5で設計書に反映）。2026-12-06 利用者の承認を得て apply 済み（ap-northeast-1、10 リソース）。ゲスト認証情報で確認: `snapsort/` への PutObject は成功（SSE-S3）、範囲外の PUT・GET・LIST・DELETE は AccessDenied。確認用オブジェクトは削除済み。
- [x] T24: エミュレータで確認する: テスト画像を置いたフォルダを選ぶ → 仮の S3 設定で保存 → 一括処理 → 分類はされ、送信は `CREDENTIALS_ERROR` などで失敗として記録され、結果が表示される → 再実行で推論が省かれる。
  - 結果（2026-12-06、snapsort_api35、実 AWS）: テスト画像 3 枚（bus.jpg・zidane.jpg・小さなアイコン PNG）のフォルダを SAF で選択 → T23 の実値で保存 → 接続テスト「接続できました」 → 一括処理で 送信 3 件（うち unknown 1 件）、失敗 0 件。S3 に `snapsort/bus/`・`snapsort/person/`・`snapsort/unknown/` の 3 オブジェクト（SSE-S3、Content-Type、メタデータ label・confidence・model・captured-at・app-version を確認）。再実行は「未処理の写真はありませんでした」で送信なし（重複なし）。ログのプール ID はマスクされている。
  - 計画からの変更: 送信まで実際に成功させた（仮設定での失敗確認ではなく、T23 の apply 後の実環境で確認）。
  - 見つけた不具合と修正: トーストが ScrollView の先頭に描画され、下までスクロールした状態では保存・接続テストの結果が見えなかった → `Toast` を画面下部に浮かせ、両画面とも ScrollView の外に置いた（jest 34 件 合格、実機で表示を確認）。
  - 未確認: 実行中の中断（3 枚では約 1 秒で終わるため操作できない）、実行中の進捗パネルの実機表示（jest では確認済み）、フォルダ権限の喪失、通信断からの再送。フェーズ6 の総合テストで扱う。

## 参照ドキュメント
- 要件定義: `docs/specs/requirements-definition.md`（F-01, F-02, F-04〜F-09, O-02）
- 基本設計: `docs/specs/basic-design.md`（2 画面設計、3 API 設計、4 バッチ、5-2 FILE-03、6 ストレージ、7-3 セキュリティ）
- 詳細設計: `docs/specs/detailed-design.md`（1-1〜1-5・1-7 シーケンス、2 クラス設計、3 実装方針、4 物理設計、5 一覧、6-1〜6-4 外部 IF、7 画面）

## 次の機能（範囲外）
- `camera-capture`: SCR-02、`SnapCameraView`（Fabric + CameraX）、`useCameraPermission`、撮影写真の保存（1-6）。

## フェーズ4: コードレビュー（2026-12-06）

4 観点（security / correctness / performance / maintainability）を並列でレビューした。

| 周 | 致命的 | 高 | 中 | 低 | 判定 |
| --- | --- | --- | --- | --- | --- |
| 1 | 0 | 1 | 8 | 14 | WARNING |
| 2（correctness・performance を再レビュー） | 0 | 0 | 0 | 3 | APPROVE |

### 対応した指摘
- [高] 中断後の最終状態が JS に届かず、ホームが「処理中」のまま固まる → 進捗イベントの元を WorkInfo から `BatchRunDao.observeLatest()`（Room の監視クエリ）に変更。`BatchScheduler.observe()` は削除。実機で、300 枚の処理中に中断すると 0.5 秒以内に「中断しました」になることを確認。端末テスト `observe_latest_emits_the_final_state_written_after_cancel` を追加。
- [中] 進捗イベントの収集に try/catch がない → 1 件ごとに保護し、上流の失敗はログに残す。
- [中] 進捗イベントが無制限 → `distinctUntilChanged`・`conflate` で、書き込み 1 回につき最大 1 件・遅い JS には最新だけを送る（再レビューで低に格下げ）。
- [中] 処理中にフォルダを選び直すと、実行中のフォルダの権限が解放される → ネイティブで `E_BATCH_RUNNING` として拒否し、設定画面の「フォルダを選択」も処理中は無効にする（jest で確認）。
- [中] プロセス強制終了後の再開で件数が壊れる、システム停止が「中断」になる → 再開時は今回の試行を 0 から数える。`markRunning` で `finished_at`・`error_code` を消す。システム停止（`stopReason` がアプリによる取消以外）は RUNNING のまま残し、WorkManager の再実行に任せる。BatchRunnerTest に 3 件追加。
- [低] 最後の写真のあとに中断が来ると CANCELLED になる → 未処理が残る場合だけ CANCELLED にする。
- [中] Home・Settings でトースト・エラー表示のコードが重複 → `useToast` フックに集約。
- [中] リリースビルドが debug キーストアで署名される → `SNAPSORT_UPLOAD_*`（`~/.gradle/gradle.properties` または環境変数）から読む。未設定なら署名なし、一部だけなら停止。使い捨ての鍵で 3 通りを確認済み（鍵は削除）。手順は README「リリース署名」。

### 持ち越した指摘（フェーズ6 または Feature 2 で扱う）
- [中] SnapSortModule にユースケースの手順（saveSettings）やモデル情報の組み立てが入っている。`SafFolderAccess`・`ModelLoader` の生成が ServiceLocator と二重。
- [中] `BatchRunner.execute` が長い（準備と処理ループに分ける、件数集計を `BatchStatus` の関数にする）。
- [低] release でも写真のファイル名・S3 キー・フォルダ名が Logcat に出る（i/w/e レベル）。
- [低] フォルダ選択で書き込み権限も永続化している（カメラ機能用。設計どおりだが、Feature 2 までは過剰）。`hasPersistedPermission` は読み取りしか確認しない。
- [低] 1 枚あたり SAF ストリームを 3 回開く（EXIF・境界・本デコード）。Bitmap の再利用（設計 7-2）は未実装。実測で目標未達なら対応する。
- [低] 進捗イベントに時間ベースの間引きがない（オフライン再実行で約 70 件/秒。UI は追従）。
- [低] `observeLatest` の上流エラー後は購読が再開しない（DB を閉じる経路は現状ない）。
- [低] `useBatch.start()` の取り直し結果が、直後の終了イベントを上書きしうる（極小の窓）。
- [低] `enqueueUniqueWork` が例外を投げると QUEUED の行が残る。起動時の `reconcile` と `enqueue` が重なると、新しい実行が FAILED になりうる。
- [低] `isActive()` の確認から保存までがアトミックでない。設定変更中の `testConnection` と `saveCognitoIdentityId` の競合。
- [低] 保存中に入力すると、保存成功後に入力が消える。保存後の再読込が失敗すると古い値に戻る。フォーカス時と保存後の再読込の順序。
- [低] スキャン後に写真が変わると `contentLength` が合わず、UNKNOWN の失敗になる（次回再送）。
- [低] `invalidate()` が Mutex の外にある。
- [低] `ServiceLocator.logger` が都度生成である旨が分かりにくい。`isSettingsComplete` が Kotlin と TS で二重。`savedS3` の条件と名前が合わない。
- テスト不足（フェーズ6 で扱う）: BatchScheduler、SnapSortModule の保存・フォルダ選択・開始・中断・状態取得、Mappers、SdkCognitoApi の分類、SafFolderAccess、BatchWorker を WorkManager 経由で動かす結合テスト。

## フェーズ5: ドキュメントの更新（2026-12-06、利用者の確認済み）

- 要件定義書: 変更なし（要件はすべて満たしている。AWS の構築手順は基本設計書から Terraform を参照する）。
- 基本設計書: 1-5 技術スタック（Terraform、RNTL 14、terraform test）、2-3 SCR-01・SCR-03（トースト、未保存の入力の保持、接続テストは保存済みの設定で行う、処理中のフォルダ変更・保存の拒否）、3-2 `onBatchProgress` の送り方、4-2 BAT-01（システムによる停止と再開、最後の 1 枚の後の取り消し、起動時の後始末）、5-2 FILE-03（label は置き換え後の値）、6-2・6-3 `captured_at`、7-2 Bitmap の扱い、7-3（HTTP の拒否、Terraform、`*` の拒否、リリース署名）、9（構築手順は Terraform で確定）。
- 詳細設計書: 1-1 シーケンス（observeLatest、QUEUED を先に作る、reconcile）、1-2（NonCancellable、stopReason、markRunning、BatchRunner への分離）、1-3（confidence・captured_at・E_UNEXPECTED・attempts）、1-4（期限切れ・リージョン違いのコード、CREDENTIALS_ERROR、2 段の判定）、1-5（キャッシュの条件、署名なしの Cognito 呼び出し）、1-7（実行中のフォルダ変更の拒否、入力チェックの補足）、2-1〜2-4（ファイル構成・クラス図・クラス一覧）、4-1（`captured_at`、スキーマの書き出し、DAO の一覧）、6-1（SettingsInput の書き下し、null の意味）、7-2・7-3（トースト、dirty、useBatch の初期取得、useToast）、8（テスト対象・RNTL・terraform test・jest の設定）、9（U-03・U-04 を解決済みに）。4-4 AndroidManifest は実装と一致していたため変更なし。

## フェーズ6: テスト（2026-12-06）

- 6-1 仕様書: 単体 26 ファイル 369 件、結合 5 ファイル 165 件、総合 3 ファイル 53 件（docs/tests/）。
- 6-2 ステップ 1（端末なし）: junit（単体 + 結合）、jest（単体 + 結合）、terraform test（結合）がすべて緑。
  - テストで見つかり、利用者の判断で直した実装: `messages.ts` の Object.prototype 参照（`toString`）、`AppLogger` の時刻で秒が落ちる、`SnapSortModule` が想定内のエラーをログに残さない。
  - 利用者の判断で直した仕様: UT-APP-007（バッチ状態の取得はホームと設定で 2 回）、IT-UPL-005（UTC は `Z`）。
  - 残課題: Terraform のバケット名検証が IP アドレス形式を通す（アプリは拒否。IT-AWS-016 で現状を記録）。
- 6-2 ステップ 1 の件数: junit 664 件、jest 361 件、terraform test 60 件（ステップ 2 で UT-PROC-022 を追加後）。
- 6-2 ステップ 2（エミュレータ snapsort_api35、2026-12-07）: android-instrumented 53 件（新規 10 件 + 既存）、maestro 37 フロー（リリースビルド）がすべて緑。
  - テストで見つかり、利用者の判断で直した実装: 送信に失敗した写真を、基本フォルダを直したあとに再送しても、記録済みの古いキーで送り続けて失敗する（ST-BATCH-014）→ 記録済みのキーが現在の基本フォルダの下にない場合は作り直して保存する（`PhotoProcessor.reuse`、UT-PROC-022、詳細設計 1-3）。
  - テスト側の修正（T、3 周）: 端末テストのフォルダ権限を、テスト用プロバイダではなく実際のフォルダ選択画面（DocumentsUI）と共有ストレージで取得する方式に変更。
  - S3 の検証用アップロード（`snapsort/st-20261206/`、423 件）は実行後に削除済み。
- 残課題: 手動 30 件は未実施（実機・通信断・長時間・目視確認など）。Terraform のバケット名検証（上記）。フェーズ4 から持ち越した中・低の指摘（上記）。費用アラート・オブジェクトの保存期限は任意で未設定。
