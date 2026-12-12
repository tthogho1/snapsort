# 結合テスト仕様書: 一括処理フロー（開始 → WorkManager → BatchRunner → PhotoProcessor → Room → 進捗イベント → ホーム画面）

- 作成日: 2026-12-06
- 対象機能: 設定・一括処理・S3 送信（`changes/20261206-settings-batch-upload/tasklist.md` T5, T12〜T14, T16, T18, T21。フェーズ 4 のレビュー対応を含む）
- 入力設計書: `docs/specs/basic-design.md`（2-3 SCR-01、3-2 `onBatchProgress`、4-2 BAT-01、5-2 FILE-03、6-3 データ）、`docs/specs/detailed-design.md`（1-1〜1-3、2 章、4-1、5-2-2、5-3、6-1、7-2、7-3、8 章）
- ケース ID 接頭辞: `IT-BAT-`

## 1. テスト方針

- 結合点:
  1. ホーム画面 ⇔ `useBatch` ⇔ TurboModule（`startBatch` / `cancelBatch` / `getBatchStatus` / `onBatchProgress`）。
  2. `SnapSortModule` ⇔ `BatchScheduler` ⇔ WorkManager（一意名 `snapsort-batch`、KEEP）⇔ `BatchWorker` ⇔ `BatchRunner`。
  3. `BatchRunner` ⇔ `FolderScanner` / `PhotoProcessor` ⇔ `PhotoRecordDao` / `BatchRunDao`（Room）⇔ `S3Uploader`。
  4. 進捗イベントの流れ: Room の書き込み → `BatchRunDao.observeLatest()` → `SnapSortModule`（`distinctUntilChanged` / `conflate`）→ `emitDeviceEvent` → `useBatch` → 画面。
- 単体テストで担保済みの範囲は再検証しない: `BatchRunner` の個別の分岐（`BatchRunnerTest`）、`PhotoProcessor` の分岐、`FolderScanner` のフィルタ、`S3KeyBuilder`。ここでは、これらを**実物の Room とつなげたときに、記録（`batch_run` / `photo_record`）と JS へ届く状態が一致するか**に絞る。
- S3 への送信の細部（再試行・期限切れ・エラー分類）は `upload-flow.md` に任せる。ここでは「送信が成功・失敗したとき、一括処理の件数と記録がどうなるか」を見る。
- 実行手段の使い分け:
  - `jest`: ホーム画面 ⇔ フック ⇔ モックした TurboModule。進捗イベントはテストが発火する。
  - `junit`: Robolectric + Room（インメモリ）+ DataStore（一時ファイル）+ WorkManager のテスト用ドライバ（`work-testing`）。分類器・フォルダ・S3 への PutObject はフェイク。
  - `android-instrumented`: 実機の WorkManager・Room・実モデル。写真は `androidTest` のテスト用 `DocumentsProvider` から読み、S3 への送信はフェイク（ネットワーク不要）。
  - `manual`: 通知・権限ダイアログ・プロセス強制終了・OS による停止・実 AWS。

## 2. テスト対象範囲

| 区分 | 内容 |
| --- | --- |
| 対象 | 開始の重複排除、QUEUED の先行記録、進捗の公開と記録、完了の集計、送信済みの除外、失敗写真の再送（分類の再利用）、1 枚の失敗の隔離、全体失敗（設定不足・フォルダ権限喪失・モデル不正・想定外）、中断（写真の間での確認・最終状態の伝達）、システムによる停止と再開、起動時の後始末（`reconcile`・`pruneKeepingLatest(50)`）、ホーム画面の表示（案内・進捗・前回の結果・中断） |
| 対象外（単体で担保） | `BatchRunner` / `PhotoProcessor` / `FolderScanner` の個別分岐、`BatchStatusMapper`、メッセージ文言の個別（`messages.test.ts`） |
| 対象外（別フロー） | 設定の保存・フォルダ選択（`settings-flow.md`）、送信の再試行・認証情報（`upload-flow.md`） |
| 持ち越し | API 26 実機での WorkManager 動作、実 AWS を使った一括処理の通し（総合テスト）、端末再起動後の WorkManager の再スケジュール |

## 3. テスト環境方針

- jest: Jest + React Native Testing Library 14。`getBatchStatus` は任意の値、`onBatchProgress` はテストから任意の順序でイベントを流せるモック。`PermissionsAndroid.request` はスパイ。`Platform.Version` を 32 / 33 で切り替える。ナビゲーションは実物の `RootTabs`。
- junit: JUnit 5 + Robolectric + MockK。`AppDatabase` はインメモリ（スキーマは実物）、WorkManager は `WorkManagerTestInitHelper`（同期実行）。`Clock` と `IdGenerator` は固定。写真は `FolderGateway` / `PhotoSource` のフェイクで供給し、1 枚ごとに「成功・デコード失敗・送信失敗」を指定できる。S3 側は実物の `S3Uploader` + フェイクの `ObjectPutter` / `CredentialSource` / `NetworkChecker`。
- android-instrumented: エミュレータ `snapsort_api35`。実モデル（`yolo26n.tflite` が Git LFS のポインタでないこと）、実 WorkManager（テスト用の初期化は使わず、アプリ本番の `ServiceLocator` を使う）、実 Room。テスト用画像は `androidTest` の assets（`bus.jpg` 等）を、テスト用 `DocumentsProvider` で公開する。`ServiceLocator` の `uploader` 相当だけをフェイクに差し替える。
- manual: debug APK、`snapsort_api35`。実 AWS を使うケースは `infra/terraform` を apply 済みの環境で行う。
- 非同期の待機: jest は `waitFor`。junit は `runTest`（仮想時間）で、WorkManager は同期ドライバの完了を待つ。instrumented は `observeLatest` が終端状態（SUCCEEDED / FAILED / CANCELLED）になるまでを、タイムアウト付き（既定 60 秒）で待つ。固定の sleep は使わない。

## 4. テストデータ方針

| データ | 内容 |
| --- | --- |
| 設定 | 有効な設定一式（リージョン `ap-northeast-1`、バケット `snapsort-test`、ベースフォルダ `snapsort`、ID プール ダミー、しきい値 0.50）、フォルダ `content://test/tree/A` |
| 写真（junit） | フェイクのスキャン結果。`a.jpg` `b.jpg` `c.jpg` `d.png`（`documentId`・サイズ・更新日時・MIME あり）。分類結果は写真ごとに指定（`bus` 0.92、`person` 0.88、`unknown`（最大スコア 0.31））。1 枚をデコード失敗にする指定を持つ |
| 写真（instrumented） | `bus.jpg`・`person.jpg`・`empty.jpg`（無地、`unknown`）。中断の確認用に、同じ画像を複製した 300 枚のフォルダを用意する |
| 既存記録 | `photo_record`: UPLOADED（別フォルダの同じ `document_id` を含む）、FAILED（分類済み・`s3_key` あり、`NETWORK_UNAVAILABLE`）。`batch_run`: 古い RUNNING、55 件の履歴 |
| 後始末 | junit はケースごとにインメモリ DB・DataStore ファイルを作り直す。instrumented は DB・DataStore を消去し、WorkManager の全ジョブをキャンセルして終了を待つ。テスト用フォルダの権限を解放。manual は `adb shell pm clear` |
| 個人情報 | 使わない（テスト用画像のみ） |

## 5. テストケース一覧

| ID | 観点 | 実行手段 | 内容 |
| --- | --- | --- | --- |
| IT-BAT-001 | 画面-API連携 | jest | 履歴がないとき、前回の結果なしで表示され、設定が完全なら開始できる |
| IT-BAT-002 | 状態遷移 | jest | 設定不足のとき MSG-001 の案内が出て開始できず、案内から設定画面へ移れる |
| IT-BAT-003 | 画面-API連携 | jest | 開始で通知許可 → 開始 → 状態取得の順に呼ばれ、ボタンが「処理中です」になる |
| IT-BAT-004 | 設定値差異 | jest | 通知許可を拒否・API 33 未満でも処理は開始される |
| IT-BAT-005 | 画面-API連携 | jest | 進捗イベントが、件数・進捗文言（MSG-003）・バーに反映される |
| IT-BAT-006 | 状態遷移 | jest | QUEUED のとき「開始しています…」が出る |
| IT-BAT-007 | 排他制御 | jest | 遅れて返った初回読込が、先に届いた進捗イベントを上書きしない |
| IT-BAT-008 | 排他制御 | jest | 開始直後の状態取得が、新しい進捗を巻き戻さない（別の実行なら置き換える） |
| IT-BAT-009 | 状態遷移 | jest | 完了で進捗が前回の結果（MSG-004、失敗ありなら MSG-007）に切り替わる |
| IT-BAT-010 | 状態遷移 | jest | 対象 0 件で終了すると MSG-005 が出る |
| IT-BAT-011 | 状態遷移 | jest | 中断すると、ボタンが無効になり、最終状態 CANCELLED が届くと結果（MSG-006）が出て再開始できる |
| IT-BAT-012 | 外部サービス障害 | jest | 中断の呼び出しが失敗するとトーストが出て、中断を再度押せる |
| IT-BAT-013 | バリデーションエラー伝播 | jest | 全体失敗（FAILED + コード）が MSG-010 / 011 / 012 になる。未知のコードは MSG-099 |
| IT-BAT-014 | 再処理整合性 | jest | 画面を開き直しても、前回の結果・実行中の進捗が復元される |
| IT-BAT-015 | 冪等性 | jest | 開始の失敗がトーストになり、開始中の二重押下で `startBatch` が 1 回だけ呼ばれる |
| IT-BAT-016 | 状態遷移 | jest | アンマウント後にイベントが届いても警告が出ず、購読が解除される |
| IT-BAT-017 | 状態遷移 | junit | 開始で QUEUED の記録が先に作られ、一意名のジョブが 1 件登録される |
| IT-BAT-018 | 冪等性 | junit | 実行中の再開始は同じ実行 ID を返し、記録・ジョブが増えない（並行呼び出しでも 1 件） |
| IT-BAT-019 | 状態遷移 | junit | 終了後の開始は新しい実行になる |
| IT-BAT-020 | 状態遷移 | junit | 待機中の実行を中断すると、記録がすぐ CANCELLED になる |
| IT-BAT-021 | 状態遷移 | junit | 実行がないときの中断は何も起こさない |
| IT-BAT-022 | 再処理整合性 | junit | 起動時の `reconcile` が、取り残された実行を正しい終了状態にする |
| IT-BAT-023 | 参照整合性 | junit | 起動時に最新 50 件だけ残し、写真の記録は残って参照が外れる |
| IT-BAT-024 | 正常系シナリオ | junit | 通常の一括処理で、写真の記録と実行の集計が一致する |
| IT-BAT-025 | 状態遷移 | junit | 進捗が写真ごとに公開され、`observeLatest` が書き込みごとに発火する |
| IT-BAT-026 | バッチ-DB連携 | junit | 送信済みの写真が対象から除かれる（フォルダ単位） |
| IT-BAT-027 | 再処理整合性 | junit | 送信に失敗した写真が、次回に分類を再利用して再送される |
| IT-BAT-028 | 再処理整合性 | junit | unknown の写真の再送で、信頼度・撮影日時のメタデータが初回と同じになる |
| IT-BAT-029 | 部分失敗 | junit | 1 枚の失敗で全体が止まらず、失敗が記録・集計される |
| IT-BAT-030 | 正常系シナリオ | junit | 未処理の写真がないとき、0 件で正常終了する |
| IT-BAT-031 | 異常系・障害対応 | junit | 設定不足で FAILED（`SETTINGS_INCOMPLETE`）になり、何も処理されない |
| IT-BAT-032 | 参照整合性 | junit | フォルダ権限の喪失（開始時・一覧取得時）で FAILED（`FOLDER_PERMISSION_LOST`）になる |
| IT-BAT-033 | 異常系・障害対応 | junit | モデルが不正だと FAILED（`MODEL_INVALID`）になり、写真の記録は作られない |
| IT-BAT-034 | 異常系・障害対応 | junit | 想定外の例外で FAILED（`E_UNEXPECTED`）になり、記録が確定する |
| IT-BAT-035 | 状態遷移 | junit | 中断は写真と写真の間で効き、処理中の 1 枚は最後まで終わる |
| IT-BAT-036 | 状態遷移 | junit | 最後の写真の後に中断が来ても SUCCEEDED になる |
| IT-BAT-037 | 状態遷移 | junit | 中断後の最終状態が、モジュール経由で JS のイベントとして届く |
| IT-BAT-038 | 再処理整合性 | junit | システムによる停止では実行が RUNNING のまま残り、再開で今回分を 0 から数える |
| IT-BAT-039 | データ形式整合性 | junit | `getBatchStatus` が履歴なしで null、ありで最新の実行を JS の形で返す |
| IT-BAT-040 | データ形式整合性 | junit | 進捗イベントの形（件数・日時の表記）と、1 件の失敗で購読が止まらないこと |
| IT-BAT-041 | 画面-API連携 | junit | `startBatch` が実行 ID を返し、`cancelBatch` が null で解決する |
| IT-BAT-042 | 状態遷移 | junit | `BatchWorker` は結果にかかわらず success を返し、通知の開始失敗でも続行する |
| IT-BAT-043 | 状態遷移 | junit | 実行の状態遷移は前進だけで、終了済みの実行は書き換わらない |
| IT-BAT-044 | ログ・監査 | junit | ログに実行 ID が付き、全体失敗の理由が適切なレベルで残る |
| IT-BAT-045 | 正常系シナリオ | android-instrumented | 実 WorkManager・実 Room・実モデルで、開始から完了まで通る |
| IT-BAT-046 | 冪等性 | android-instrumented | 実 WorkManager で、連続した開始が 1 つの実行になる |
| IT-BAT-047 | 状態遷移 | android-instrumented | 実行中の中断が、短時間で CANCELLED として観測される |
| IT-BAT-048 | 再処理整合性 | android-instrumented | アプリ起動時の後始末で、取り残された実行が閉じられる |
| IT-BAT-049 | 参照整合性 | android-instrumented | 実フォルダの権限を解放すると、次の実行が FAILED（`FOLDER_PERMISSION_LOST`）になる |
| IT-BAT-050 | 状態遷移 | android-instrumented | 処理中に前面通知（チャンネル `batch`）が出て、終了後に消える |
| IT-BAT-051 | 状態遷移 | manual | 通知の表示と、Android 13 の通知許可ダイアログの拒否でも処理される |
| IT-BAT-052 | 再処理整合性 | manual | アプリを離れても継続し、強制終了後の再起動でホームが正しい状態になる |
| IT-BAT-053 | 再処理整合性 | manual | OS による停止後に、再開して完了する |
| IT-BAT-054 | 外部サービス障害 | manual | 機内モードでの実行が失敗として記録され、復旧後の再実行で再送される |

---

## IT-BAT-001 履歴なしの初期表示

- **ID**: IT-BAT-001
- **観点**: 画面-API連携
- **実行手段**: jest
- **理由**: -

### 概要
`getBatchStatus` が null のとき、前回の結果欄を出さず、設定が完全なら開始できる。
### 前提条件
- `getSettings` が完全な設定、`getBatchStatus` が null。
### 入力
- ホーム画面を開く。
### 手順
1. アプリを描画し、読み込みが終わるまで待つ。
### 期待結果
- 「前回の結果」が表示されない。進捗パネルも出ない。
- 「処理を開始」が有効。フォルダ名が表示される。

## IT-BAT-002 設定不足の案内

- **ID**: IT-BAT-002
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要
設定が不足していると開始できず、案内から設定画面へ移れる（受け入れ条件）。
### 前提条件
- `getSettings` の `bucket` が null。
### 入力
- ホーム画面を開き、案内の「設定を開く」を押す。
### 手順
1. ホーム画面を表示する。
2. 案内の操作ボタンを押す。
### 期待結果
- MSG-001「対象フォルダと S3 の設定を行ってください」が出て、「処理を開始」が無効。`startBatch` は呼ばれない。
- 操作後に設定タブが表示される。読み込み中（`settings` が未取得）の間は案内が出ない。

## IT-BAT-003 開始の呼び出し順

- **ID**: IT-BAT-003
- **観点**: 画面-API連携
- **実行手段**: jest
- **理由**: -

### 概要
開始前に通知許可を求め、`startBatch` の後に状態を取り直す。
### 前提条件
- `Platform.Version` が 34。`getSettings` は完全。`startBatch` は実行 ID で解決、続く `getBatchStatus` は QUEUED を返す。
### 入力
- 「処理を開始」。
### 手順
1. ボタンを押す。
### 期待結果
- `PermissionsAndroid.request(POST_NOTIFICATIONS)` → `startBatch` → `getBatchStatus` の順に 1 回ずつ呼ばれる。
- ボタンは「処理中です」で無効。進捗パネルが表示される。

## IT-BAT-004 通知許可なしでも開始

- **ID**: IT-BAT-004
- **観点**: 設定値差異
- **実行手段**: jest
- **理由**: -

### 概要
許可の拒否・要求の失敗・API 33 未満のいずれでも、処理は開始される。
### 前提条件
- (a) 許可要求が `denied`、(b) 許可要求が例外、(c) `Platform.Version` が 32。
### 入力
- 「処理を開始」。
### 手順
1. 各条件で押す。
### 期待結果
- (a)(b) は `startBatch` が呼ばれる。(c) は許可要求自体が呼ばれず、`startBatch` が呼ばれる。
- いずれもエラートーストは出ない。

## IT-BAT-005 進捗イベントの表示

- **ID**: IT-BAT-005
- **観点**: 画面-API連携
- **実行手段**: jest
- **理由**: -

### 概要
`onBatchProgress` の内容が、進捗の件数・文言・バーに反映される。
### 前提条件
- 実行中（RUNNING）で開いた状態。
### 入力
- イベント: total 10 / processed 3（uploaded 2、failed 1、unknown 1）→ processed 7（uploaded 6、failed 1、unknown 2）。
### 手順
1. ホームを表示する。
2. イベントを順に流す。
### 期待結果
- 「写真を分類しています（3 / 10）」→「（7 / 10）」。送信 2→6、うち unknown 1→2、失敗 1→1 が更新される。
- バーの進捗は 30% → 70%。中断ボタンが表示される。

## IT-BAT-006 QUEUED の表示

- **ID**: IT-BAT-006
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要
開始直後（QUEUED、total 0）の表示。
### 前提条件
- イベントとして QUEUED（total 0）を流せる。
### 入力
- QUEUED → RUNNING（total 5）。
### 手順
1. QUEUED のイベントを流し、続けて RUNNING を流す。
### 期待結果
- QUEUED では「開始しています…」が表示され、「（0 / 0）」は出ない。バーは 0%。
- RUNNING で進捗文言に切り替わる。

## IT-BAT-007 初回読込とイベントの競合

- **ID**: IT-BAT-007
- **観点**: 排他制御
- **実行手段**: jest
- **理由**: -

### 概要
`getBatchStatus` の応答が遅れ、先にイベントが届いても、古い状態に戻らない（フェーズ 4 の対応）。
### 前提条件
- `getBatchStatus` が手動で解決できる Promise（古い状態: processed 1）。
### 入力
- イベント processed 5 → その後に `getBatchStatus` を processed 1 で解決。
### 手順
1. ホームを描画する。
2. イベント（processed 5）を流す。
3. `getBatchStatus` を解決する。
### 期待結果
- 表示は processed 5 のまま。古い値（1）に戻らない。読み込み完了の表示にはなる。

## IT-BAT-008 開始直後の状態取得

- **ID**: IT-BAT-008
- **観点**: 排他制御
- **実行手段**: jest
- **理由**: -

### 概要
`start` の最後の状態取得が、同じ実行のより新しい進捗を巻き戻さない。別の実行なら置き換える。
### 前提条件
- `startBatch` 後の `getBatchStatus` を手動で解決できる。
### 入力
- (a) 取得前に同じ実行の processed 4 のイベントが届き、取得結果は processed 1。(b) 取得結果が別の実行 ID。
### 手順
1. 開始する。2. (a) の順で操作する。別の回で (b) を行う。
### 期待結果
- (a) 表示は processed 4。(b) 取得結果の実行に置き換わる。

## IT-BAT-009 完了の表示

- **ID**: IT-BAT-009
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要
終了したら、進捗パネルが前回の結果に切り替わる。
### 前提条件
- 実行中の画面。
### 入力
- SUCCEEDED（uploaded 7、unknown 2、failed 0）。別の回は failed 3。開始日時 `2026-12-06T10:15:30.123+09:00`。
### 手順
1. SUCCEEDED のイベントを流す。
2. failed 3 の回を繰り返す。
### 期待結果
- 「前回の結果（12/06 10:15 開始）」の下に MSG-004「完了しました。送信 7 件（うち unknown 2 件）、失敗 0 件」。
- failed 3 のときは MSG-004 に続けて MSG-007「失敗した写真は、次回の処理で再送します」。
- 進捗パネルは消え、「処理を開始」が有効になる。

## IT-BAT-010 対象なしの完了

- **ID**: IT-BAT-010
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要
total 0 の SUCCEEDED は、MSG-005 になる。
### 前提条件
- 実行中の画面。
### 入力
- SUCCEEDED（total 0、他も 0）。
### 手順
1. イベントを流す。
### 期待結果
- 「未処理の写真はありませんでした」が表示される。MSG-004 は出ない。

## IT-BAT-011 中断と最終状態の到達

- **ID**: IT-BAT-011
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要
中断操作の後、最終状態が届くまでの表示と、届いた後に「処理中」のまま固まらないこと（フェーズ 4 の高の指摘の回帰）。
### 前提条件
- 実行中（processed 3 / total 10）。`cancelBatch` が解決するモック。
### 入力
- 「中断」を押し、続けて CANCELLED（uploaded 3、failed 1）のイベント。
### 手順
1. 「中断」を押す。
2. イベントを流す前の表示を確認する。
3. CANCELLED のイベントを流す。
### 期待結果
- `cancelBatch` が 1 回呼ばれ、ボタンが「中断しています…」で無効になる（連打されない）。
- CANCELLED 後、MSG-006「中断しました。送信 3 件、失敗 1 件」と MSG-007 が出て、進捗パネルが消え、「処理を開始」が有効になる。
- 次の実行（別の実行 ID）が始まったら、中断表示は引き継がれず、再び「中断」を押せる。

## IT-BAT-012 中断呼び出しの失敗

- **ID**: IT-BAT-012
- **観点**: 外部サービス障害
- **実行手段**: jest
- **理由**: -

### 概要
`cancelBatch` が失敗したとき、利用者が再度試せる。
### 前提条件
- `cancelBatch` が `E_UNEXPECTED` で reject。
### 入力
- 「中断」。
### 手順
1. 「中断」を押す。
### 期待結果
- MSG-099 のトースト。ボタンは「中断」に戻って有効。進捗は表示されたまま。

## IT-BAT-013 全体失敗の表示

- **ID**: IT-BAT-013
- **観点**: バリデーションエラー伝播
- **実行手段**: jest
- **理由**: -

### 概要
FAILED の `errorCode` が利用者向けの文言になる。
### 前提条件
- 実行中の画面。
### 入力
- FAILED + `SETTINGS_INCOMPLETE` / `FOLDER_PERMISSION_LOST` / `MODEL_INVALID` / `E_UNEXPECTED`。
### 手順
1. コードごとにイベントを流す。
### 期待結果
- 順に MSG-010、MSG-011、MSG-012、MSG-099 が、エラー色の「前回の結果」欄に出る。
- 開始ボタンは有効（再試行できる）。

## IT-BAT-014 開き直した後の復元

- **ID**: IT-BAT-014
- **観点**: 再処理整合性
- **実行手段**: jest
- **理由**: -

### 概要
アプリを開き直したとき、`getBatchStatus` から前回の結果と実行中の進捗が復元される。
### 前提条件
- (a) `getBatchStatus` が CANCELLED（uploaded 2、failed 1）。(b) RUNNING（processed 4 / total 9）。
### 入力
- アプリ起動。
### 手順
1. 各状態でアプリを描画する。
### 期待結果
- (a) 前回の結果に MSG-006 が出る。(b) 進捗パネルが「（4 / 9）」で表示され、開始ボタンは「処理中です」で無効。以降のイベントで更新される。

## IT-BAT-015 開始の失敗と二重押下

- **ID**: IT-BAT-015
- **観点**: 冪等性
- **実行手段**: jest
- **理由**: -

### 概要
開始の失敗がトーストになり、開始中は再度押せない。
### 前提条件
- `startBatch` が手動で解決・reject できる Promise。
### 入力
- 「処理を開始」を 2 回続けて押し、reject する。
### 手順
1. 押す。2. 解決前にもう一度押す。3. `E_UNEXPECTED` で reject する。
### 期待結果
- `startBatch` は 1 回。「開始しています…」の間はボタンが無効。
- reject 後に MSG-099 のトーストが出て、ボタンが「処理を開始」に戻る。

## IT-BAT-016 アンマウント後のイベント

- **ID**: IT-BAT-016
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要
画面が破棄された後にイベントや初回読込が届いても、状態更新の警告が出ない。
### 前提条件
- `console.error` を監視。購読解除関数のスパイ。
### 入力
- アンマウント後にイベントを流す。`getBatchStatus` を後から解決する。
### 手順
1. 描画する。2. アンマウントする。3. イベントと解決を行う。
### 期待結果
- 購読解除が呼ばれる。`console.error` は呼ばれず、例外もない。

## IT-BAT-017 開始時の記録とジョブ登録

- **ID**: IT-BAT-017
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要
`enqueue` が、ジョブの登録より前に `batch_run`（QUEUED）を作る。
### 前提条件
- インメモリの Room、WorkManager のテスト用初期化（実行はまだ許可しない設定）。
### 入力
- `enqueue()`。
### 手順
1. `enqueue()` を呼ぶ。
2. `batch_run` と WorkManager の一意名 `snapsort-batch` の状態を確認する。
### 期待結果
- 戻り値の実行 ID の行が QUEUED で存在し、`started_at` が時計の値、件数は 0、`finished_at` は null。
- 一意名のジョブが 1 件（ENQUEUED）で、ジョブ ID と実行 ID が一致する。
- 直後の `getBatchStatus` 相当の読み取りで、その実行が返る。

## IT-BAT-018 重複開始の抑止

- **ID**: IT-BAT-018
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要
実行中にもう一度開始しても、新しい実行を作らない（KEEP と排他）。
### 前提条件
- 実行が QUEUED または RUNNING。
### 入力
- (a) 逐次に 2 回、(b) 並行に 5 回の `enqueue()`。
### 手順
1. 各回で `enqueue()` を呼び、戻り値と記録を確認する。
### 期待結果
- すべて同じ実行 ID。`batch_run` は 1 行、一意名のジョブも 1 件。
- `isActive()` は true。

## IT-BAT-019 終了後の再開始

- **ID**: IT-BAT-019
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要
終了した実行があっても、新しい開始は新しい実行になる。
### 前提条件
- 1 回目の実行が SUCCEEDED（ジョブも終了）。
### 入力
- `enqueue()`。
### 手順
1. 1 回目を終わらせる。2. もう一度 `enqueue()` を呼ぶ。
### 期待結果
- 2 回目の実行 ID が 1 回目と異なる。`batch_run` は 2 行で、新しい方が最新（`latest`）。

## IT-BAT-020 待機中の実行の中断

- **ID**: IT-BAT-020
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要
まだ動き出していない（ENQUEUED）実行は、ワーカーが動かないので、スケジューラが CANCELLED にする。
### 前提条件
- 実行が QUEUED（ワーカーは未実行）。
### 入力
- `cancel()`。
### 手順
1. `cancel()` を呼ぶ。2. 記録とジョブの状態を確認する。
### 期待結果
- `batch_run` が CANCELLED、`finished_at` あり、`error_code` は null。ジョブは CANCELLED。
- `isActive()` は false。

## IT-BAT-021 対象のない中断

- **ID**: IT-BAT-021
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要
実行がないときの中断は、何も壊さない。
### 前提条件
- 実行なし、または全て終了済み。
### 入力
- `cancel()`（連続 2 回）。
### 手順
1. `cancel()` を 2 回呼ぶ。
### 期待結果
- 例外なし。`batch_run` は変わらない。終了済みの実行が書き換わらない。

## IT-BAT-022 起動時の取り残し実行の後始末

- **ID**: IT-BAT-022
- **観点**: 再処理整合性
- **実行手段**: junit
- **理由**: -

### 概要
プロセスが落ちたなどで、QUEUED / RUNNING のまま残った実行を閉じる（詳細設計 1-1）。
### 前提条件
- `batch_run` に以下を用意する。(a) RUNNING でジョブが存在しない、(b) RUNNING でジョブが CANCELLED、(c) RUNNING でジョブが SUCCEEDED、(d) RUNNING でジョブが実行中（生きている）、(e) すでに SUCCEEDED の行。
### 入力
- `reconcile()`。
### 手順
1. `reconcile()` を呼ぶ。2. 各行を確認する。
### 期待結果
- (a)(c) は FAILED + `E_UNEXPECTED`、`finished_at` あり。(b) は CANCELLED、`error_code` は null。
- (d)(e) は変化しない。警告ログが (a)〜(c) について出る。
- 実行がなければ何も起こらない。

## IT-BAT-023 履歴の整理

- **ID**: IT-BAT-023
- **観点**: 参照整合性
- **実行手段**: junit
- **理由**: -

### 概要
最新 50 件だけを残し、削除された実行を参照していた写真の記録は残る。
### 前提条件
- 開始時刻が異なる `batch_run` 55 行。古い方の実行 ID を `last_run_id` に持つ `photo_record` が複数ある。
### 入力
- `pruneKeepingLatest(50)`。
### 手順
1. 実行する。2. 戻り値と両テーブルを確認する。
### 期待結果
- 戻り値 5。新しい 50 件が残り、古い 5 件が消える。
- `photo_record` の件数は変わらず、消えた実行を指していた行の `last_run_id` は null。外部キー違反は起きない。

## IT-BAT-024 通常の一括処理

- **ID**: IT-BAT-024
- **観点**: 正常系シナリオ
- **実行手段**: junit
- **理由**: -

### 概要
対象 4 枚（うち 1 枚が unknown）の処理で、`photo_record` と `batch_run` が整合する。
### 前提条件
- 有効な設定とフォルダ権限。スキャン結果 4 枚（`a` `b` = 分類あり、`c` = unknown、`d` = png）。送信はすべて成功。
### 入力
- ワーカー（またはランナー）の実行。
### 手順
1. `enqueue()` してジョブを実行する。2. `batch_run`・`photo_record`・PutObject の記録を確認する。
### 期待結果
- `batch_run`: SUCCEEDED、total 4、uploaded 4、failed 0、unknown_count 1、`finished_at` あり、`error_code` は null。
- `photo_record` 4 行が UPLOADED、`s3_key` は `snapsort/{label}/…`、`last_run_id` が実行 ID、`attempt_count` 1、`error_*` は null。
- PutObject は 4 回。

## IT-BAT-025 進捗の公開と記録の発火

- **ID**: IT-BAT-025
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要
各写真の後に進捗が公開され、`observeLatest` が行の書き込みごとに値を出す。
### 前提条件
- IT-BAT-024 と同じ。`observeLatest()` を購読して値を集める。`RunHost.publish` の引数も集める。
### 入力
- 4 枚の実行。
### 手順
1. 購読を始めてから実行する。2. 集めた値を確認する。
### 期待結果
- `publish` は、開始時（total 0）、スキャン後（total 4）、各写真の後（processed 1〜4）の順。
- `observeLatest` の値は、QUEUED → RUNNING → total 確定 → 各件数更新 → SUCCEEDED の順で、`processed`（= uploaded + failed）が減らない。
- 同じ内容の連続した値は 1 回にまとめられる（`distinctUntilChanged`）。

## IT-BAT-026 送信済みの除外

- **ID**: IT-BAT-026
- **観点**: バッチ-DB連携
- **実行手段**: junit
- **理由**: -

### 概要
UPLOADED の写真は対象から外れ、推論も送信もされない。除外はフォルダ単位。
### 前提条件
- `photo_record`: フォルダ A の `a.jpg` が UPLOADED。フォルダ B（別フォルダ）の同じ `document_id` も UPLOADED。スキャン結果は、フォルダ A に `a.jpg` `b.jpg`。
### 入力
- フォルダ A で実行。
### 手順
1. 実行する。2. 分類器の呼び出し、PutObject、集計を確認する。
### 期待結果
- total 1（`b.jpg` のみ）。`a.jpg` の分類・PutObject は呼ばれない。
- `a.jpg` の記録は更新されない（`attempt_count`・`updated_at` が変わらない）。
- フォルダ B の UPLOADED は、フォルダ A の判断に影響しない。

## IT-BAT-027 失敗写真の再送

- **ID**: IT-BAT-027
- **観点**: 再処理整合性
- **実行手段**: junit
- **理由**: -

### 概要
オフラインで失敗した写真が、次回に推論を省いて同じキーで再送される（受け入れ条件）。
### 前提条件
- 1 回目: `NetworkChecker` が false で実行 → 2 枚とも FAILED（`NETWORK_UNAVAILABLE`）。2 回目: true。
### 入力
- 実行を 2 回。
### 手順
1. 1 回目を実行し、記録（label・confidence・captured_at・s3_key）を控える。
2. 2 回目を実行する。分類器の呼び出し回数と PutObject の内容を確認する。
### 期待結果
- 1 回目: `batch_run` は SUCCEEDED（failed 2、uploaded 0）。`photo_record` は FAILED で、分類結果と `s3_key` は保存済み、`attempt_count` は 0。
- 2 回目: 分類器は 0 回呼ばれる。PutObject のキー・メタデータ（label・confidence・captured-at）が 1 回目の記録と同じ。
- 2 枚とも UPLOADED、`error_*` は null、`attempt_count` 1。`batch_run`（2 回目）は total 2、uploaded 2。

## IT-BAT-028 unknown の再送

- **ID**: IT-BAT-028
- **観点**: 再処理整合性
- **実行手段**: junit
- **理由**: -

### 概要
`unknown` の写真は、記録の `confidence` に最大スコアが入り、再送のメタデータが初回と同じになる。
### 前提条件
- 分類結果が unknown（採用値なし、最大スコア 0.31）。1 回目は送信失敗（`UPLOAD_SERVER_ERROR`、4 回試行）、2 回目は成功。
### 入力
- 実行を 2 回。
### 手順
1. 実行して記録を確認する。2. もう一度実行する。
### 期待結果
- 記録の `label` は `unknown`、`confidence` は 0.31、`s3_key` は `snapsort/unknown/…`。
- 2 回目の PutObject のメタデータは `confidence=0.3100`、`label=unknown`、撮影日時は 1 回目と同じ。
- `attempt_count` は 1 回目の試行数（4）に 2 回目（1）を足した 5。集計では unknown が 1 件。

## IT-BAT-029 1 枚の失敗で止まらない

- **ID**: IT-BAT-029
- **観点**: 部分失敗
- **実行手段**: junit
- **理由**: -

### 概要
途中の写真が失敗しても、残りが処理され、失敗が記録・集計される。
### 前提条件
- 4 枚。2 枚目がデコード失敗（`DECODE_ERROR`）。別の回は 3 枚目が想定外の例外。
### 入力
- 実行。
### 手順
1. 実行する。2. 記録と集計を確認する。
### 期待結果
- 2 枚目は FAILED + `DECODE_ERROR`（`attempt_count` 0）。他の 3 枚は UPLOADED。`batch_run` は SUCCEEDED、uploaded 3、failed 1。
- 想定外の例外の回は、その 1 枚が FAILED + `E_UNEXPECTED`（`error_message` に例外の種類）で、続きが処理される。
- 失敗した写真は次回の実行で対象に戻る（IT-BAT-027）。

## IT-BAT-030 対象なしの実行

- **ID**: IT-BAT-030
- **観点**: 正常系シナリオ
- **実行手段**: junit
- **理由**: -

### 概要
未処理の写真がないとき、正常に 0 件で終わる。
### 前提条件
- スキャン結果が空、または全て UPLOADED。
### 入力
- 実行。
### 手順
1. 実行する。
### 期待結果
- `batch_run` は SUCCEEDED、total 0、`finished_at` あり。PutObject・分類は呼ばれない。`photo_record` は変化しない。

## IT-BAT-031 設定不足

- **ID**: IT-BAT-031
- **観点**: 異常系・障害対応
- **実行手段**: junit
- **理由**: -

### 概要
設定が揃っていない状態の実行は、何も処理せず FAILED で終わる。
### 前提条件
- (a) DataStore が空、(b) バケットだけ未設定。
### 入力
- 実行。
### 手順
1. 実行する。
### 期待結果
- `batch_run` は FAILED、`error_code` は `SETTINGS_INCOMPLETE`、`finished_at` あり。スキャン・分類・PutObject は呼ばれず、`photo_record` は作られない。
- 警告レベルのログが出る（エラーレベルではない）。ワーカーは success を返す。

## IT-BAT-032 フォルダ権限の喪失

- **ID**: IT-BAT-032
- **観点**: 参照整合性
- **実行手段**: junit
- **理由**: -

### 概要
権限がない、または一覧取得に失敗するとき、FAILED で終わる。
### 前提条件
- (a) `FolderGateway.hasPermission` が false、(b) 権限は true だが `scan` が `FOLDER_PERMISSION_LOST` を投げる。
### 入力
- 実行。
### 手順
1. 各条件で実行する。
### 期待結果
- どちらも FAILED + `FOLDER_PERMISSION_LOST`。`photo_record` は作られない。(a) では分類器も作られない。
- エラーレベルのログに実行 ID が付く。

## IT-BAT-033 モデル不正

- **ID**: IT-BAT-033
- **観点**: 異常系・障害対応
- **実行手段**: junit
- **理由**: -

### 概要
分類器を作れないとき、FAILED で終わる。
### 前提条件
- `newClassifier` が `MODEL_INVALID` の `AppException` を投げる。
### 入力
- 実行。
### 手順
1. 実行する。
### 期待結果
- FAILED + `MODEL_INVALID`。スキャンは行われず、`photo_record` は作られない。原因（例外メッセージ）がエラーログに残る。

## IT-BAT-034 想定外の例外

- **ID**: IT-BAT-034
- **観点**: 異常系・障害対応
- **実行手段**: junit
- **理由**: -

### 概要
ランナーの想定外の例外でも、実行記録が確定する。
### 前提条件
- `scan` が `IllegalStateException` を投げる。
### 入力
- 実行。
### 手順
1. 実行する。
### 期待結果
- FAILED + `E_UNEXPECTED`、`finished_at` あり。ワーカーは success を返し、実行が RUNNING のまま残らない。

## IT-BAT-035 写真の間での中断

- **ID**: IT-BAT-035
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要
中断は写真と写真の間で確認され、処理中の 1 枚は記録が完結するまで終わる。
### 前提条件
- 5 枚。2 枚目の送信中にジョブの中断を要求する（ホストの `isStopped` が真になる）。
### 入力
- 中断。
### 手順
1. 2 枚目の PutObject の途中で中断を要求する。
2. 実行の終了を待つ。
### 期待結果
- 1・2 枚目は UPLOADED（2 枚目の記録も完結）。3〜5 枚目の `photo_record` は作られない。
- `batch_run` は CANCELLED、total 5、uploaded 2、failed 0、`finished_at` あり、`error_code` は null。

## IT-BAT-036 最後の写真の後の中断

- **ID**: IT-BAT-036
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要
全件が処理済みのときに中断が来ても、完了として扱う。
### 前提条件
- 3 枚。3 枚目の完了直後に中断を要求。
### 入力
- 中断。
### 手順
1. 実行して 3 枚目の完了直後に中断を要求する。
### 期待結果
- `batch_run` は SUCCEEDED（CANCELLED ではない）、uploaded 3。

## IT-BAT-037 中断後の最終状態の伝達

- **ID**: IT-BAT-037
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要
WorkManager が CANCELLED を報告した後に書かれる最終状態も、JS のイベントとして送られる（フェーズ 4 の高の指摘の回帰）。
### 前提条件
- `SnapSortModule.initialize()` を実行し、`emitDeviceEvent` の呼び出しを記録する。実行中の実行がある。
### 入力
- 中断し、ワーカーが最終状態を書き込む。
### 手順
1. RUNNING の行を書く（イベントを確認）。
2. 中断し、`batch_run` を CANCELLED に更新する。
### 期待結果
- 最後に送られたイベントの `state` が `CANCELLED`、`finishedAt` が付く。
- それ以降に、古い RUNNING のイベントは送られない。

## IT-BAT-038 システムによる停止と再開

- **ID**: IT-BAT-038
- **観点**: 再処理整合性
- **実行手段**: junit
- **理由**: -

### 概要
OS 都合の停止では実行を閉じず、再開した実行は今回分を 0 から数える（フェーズ 4 の中の指摘の回帰）。
### 前提条件
- 5 枚。1 回目に 2 枚送信したところで、`stoppedBySystem` が真の停止。2 回目は同じ実行 ID で再開する。
### 入力
- 停止 → 再実行。
### 手順
1. 1 回目を停止させ、実行の記録を確認する。
2. 同じ実行 ID でランナーを再実行する。
### 期待結果
- 1 回目の後: `batch_run` は RUNNING のまま、`finished_at` は null（CANCELLED / FAILED にならない）。
- 2 回目: 送信済みの 2 枚は対象外で、total 3、uploaded 3、failed 0（前回分を引き継がない）。state SUCCEEDED、`finished_at` あり、`error_code` は null。
- 3 枚目以降の `photo_record` が UPLOADED。

## IT-BAT-039 状態の取得

- **ID**: IT-BAT-039
- **観点**: データ形式整合性
- **実行手段**: junit
- **理由**: -

### 概要
`getBatchStatus` の戻り値が Codegen 仕様の形になる。
### 前提条件
- (a) `batch_run` が空。(b) 複数行（最新は FAILED + `MODEL_INVALID`）。端末のタイムゾーンは +09:00。
### 入力
- `getBatchStatus`。
### 手順
1. 各状態で呼ぶ。
### 期待結果
- (a) null で解決。
- (b) 開始時刻が最新の行が返る。`runId` `state` `total` `processed`（= uploaded + failed）`uploaded` `failed` `unknown` `startedAt`（`…+09:00` 付きの ISO 8601）`finishedAt` `errorCode`。未終了なら `finishedAt` は null。

## IT-BAT-040 進捗イベントの形と継続性

- **ID**: IT-BAT-040
- **観点**: データ形式整合性
- **実行手段**: junit
- **理由**: -

### 概要
イベントの項目が `getBatchStatus` と同じ形で、1 件の送信失敗で購読が終わらない。
### 前提条件
- `emitDeviceEvent` が 1 回目だけ例外を投げる。
### 入力
- 行を 3 回更新する。
### 手順
1. 購読を始める。2. 1 回目の更新でイベント送信が例外になる。3. 続けて更新する。
### 期待結果
- 2 回目以降のイベントが送られる。警告ログ（`E_UNEXPECTED`）が 1 回出る。
- 各イベントは `getBatchStatus` と同じ項目・値。行がない状態では何も送られない。

## IT-BAT-041 開始と中断の戻り値

- **ID**: IT-BAT-041
- **観点**: 画面-API連携
- **実行手段**: junit
- **理由**: -

### 概要
モジュールの `startBatch` / `cancelBatch` の戻り値と副作用。
### 前提条件
- WorkManager のテスト用初期化。
### 入力
- `startBatch` → `startBatch` → `cancelBatch`。
### 手順
1. 3 つを順に呼ぶ。
### 期待結果
- `startBatch` は 2 回とも同じ実行 ID（文字列）で解決。`cancelBatch` は null で解決。
- 最新の実行が CANCELLED。

## IT-BAT-042 BatchWorker の戻り値と通知の失敗

- **ID**: IT-BAT-042
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要
ワーカーは結果に関わらず success を返し、前面サービスを開始できなくても処理を続ける。
### 前提条件
- `TestListenableWorkerBuilder` で `BatchWorker` を生成。`setForeground` が `IllegalStateException` を投げる条件を用意。
### 入力
- (a) 全件成功、(b) FAILED になる実行（設定不足）、(c) 通知の開始失敗。
### 手順
1. 各条件でワーカーを実行する。
### 期待結果
- いずれも `Result.success()`。(b) は `batch_run` が FAILED。
- (c) は警告ログ「cannot show the progress notification」が出て、写真は処理され `batch_run` が完了する。

## IT-BAT-043 状態遷移の前進

- **ID**: IT-BAT-043
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要
実行の状態が QUEUED → RUNNING → 終端の順にしか進まず、終端に QUEUED / RUNNING を指定できない。
### 前提条件
- インメモリの Room。
### 入力
- 通常の実行、および `finish(runId, RUNNING, …)` の呼び出し。
### 手順
1. 実行中の `observeLatest` の `state` を集める。
2. 不正な `finish` を呼ぶ。
### 期待結果
- 集めた値は QUEUED → RUNNING → SUCCEEDED の順（逆戻りなし）。
- 不正な `finish` は例外になり、行は変わらない。

## IT-BAT-044 ログと実行 ID

- **ID**: IT-BAT-044
- **観点**: ログ・監査
- **実行手段**: junit
- **理由**: -

### 概要
一括処理のログから、実行と写真を追跡できる。
### 前提条件
- `AppLogger` のシンクにログを集める。IT-BAT-024・029・031・032 の条件。
### 入力
- 各実行。
### 手順
1. 実行して、ログを確認する。
### 期待結果
- すべての行に実行 ID が付く。写真に関するログには記録 ID が付く。
- 設定不足は警告、フォルダ権限喪失・モデル不正・想定外はエラー。終了時に state と件数のログが出る。
- 認証情報・ゲスト ID の値は含まれない。

## IT-BAT-045 実機での通し

- **ID**: IT-BAT-045
- **観点**: 正常系シナリオ
- **実行手段**: android-instrumented
- **理由**: -

### 概要
実 WorkManager・実 Room・実モデル・実 SAF 風の読み取りで、開始から完了までがつながる。
### 前提条件
- `ServiceLocator` の送信だけフェイク（PutObject は成功）。有効な設定と、テスト用 `DocumentsProvider` のフォルダ（`bus.jpg`、`person.jpg`、`empty.jpg`）。権限は取得済み。
### 入力
- `SnapSortModule.startBatch` 相当（`scheduler.enqueue()`）。
### 手順
1. `observeLatest` を購読し、`enqueue()` する。
2. 終端状態まで待つ。
3. `photo_record` を確認する。
### 期待結果
- `batch_run`: SUCCEEDED、total 3、uploaded 3、unknown_count 1。`photo_record`: ラベルは `bus` / `person` / `unknown`、`s3_key` がラベルのフォルダ配下。
- 購読した値が QUEUED → RUNNING → … → SUCCEEDED の順。

## IT-BAT-046 実機での重複開始

- **ID**: IT-BAT-046
- **観点**: 冪等性
- **実行手段**: android-instrumented
- **理由**: -

### 概要
実 WorkManager で、連続した開始が 1 つの実行にまとまる。
### 前提条件
- IT-BAT-045 と同じ。300 枚のフォルダ（処理が数秒続く）。
### 入力
- 連続して `enqueue()` を 3 回。
### 手順
1. 3 回呼び、戻り値を比べる。
2. WorkManager のジョブ情報と `batch_run` の行数を確認する。
3. 終了させる（中断）。
### 期待結果
- 戻り値は同じ実行 ID。`batch_run` は 1 行、実行中のジョブは 1 件。

## IT-BAT-047 実機での中断

- **ID**: IT-BAT-047
- **観点**: 状態遷移
- **実行手段**: android-instrumented
- **理由**: -

### 概要
実行中の中断が、短時間で CANCELLED として観測される（フェーズ 4 の実機確認の自動化）。
### 前提条件
- 300 枚のフォルダ。`observeLatest` を購読。
### 入力
- 実行が RUNNING で processed が 1 以上になってから `cancel()`。
### 手順
1. 開始し、processed が増え始めるのを待つ。
2. `cancel()` を呼ぶ。
3. 終端状態を待つ。
### 期待結果
- 5 秒以内（目安: 写真 1 枚の処理時間 + 余裕）に `observeLatest` が CANCELLED を出す。以後、値は変わらない。
- `uploaded + failed` は total より小さく、処理済みの写真すべての記録が完結している（PENDING のまま残る行がない）。

## IT-BAT-048 起動時の後始末

- **ID**: IT-BAT-048
- **観点**: 再処理整合性
- **実行手段**: android-instrumented
- **理由**: -

### 概要
プロセスが落ちて取り残された RUNNING の実行が、アプリ起動時に閉じられる。
### 前提条件
- 実 Room に RUNNING の行（対応するジョブなし）を直接挿入する。
### 入力
- アプリケーションの起動時処理（`reconcile` と `pruneKeepingLatest(50)` を含む）を実行。
### 手順
1. 行を挿入する。
2. 起動時の後始末を実行する。
3. 行を確認する。
### 期待結果
- 行が FAILED + `E_UNEXPECTED`、`finished_at` あり。その後の `enqueue()` が新しい実行を作れる。

## IT-BAT-049 実フォルダの権限喪失

- **ID**: IT-BAT-049
- **観点**: 参照整合性
- **実行手段**: android-instrumented
- **理由**: -

### 概要
実物の `ContentResolver` で権限を解放した後の実行が、FAILED になる。
### 前提条件
- テスト用 `DocumentsProvider` のフォルダの権限を取得し、設定に保存済み。
### 入力
- 権限を解放してから `enqueue()`。
### 手順
1. 権限を解放する。2. 実行して終端状態を待つ。
### 期待結果
- `batch_run` が FAILED + `FOLDER_PERMISSION_LOST`。`photo_record` は作られない。
- 同じ権限を取得し直した次の実行は成功する。

## IT-BAT-050 前面通知

- **ID**: IT-BAT-050
- **観点**: 状態遷移
- **実行手段**: android-instrumented
- **理由**: -

### 概要
処理中に前面サービスの通知（チャンネル `batch`）が出て、終了後に消える（受け入れ条件）。
### 前提条件
- 300 枚のフォルダ。アプリの通知許可を付与（`adb shell pm grant`）。
### 入力
- 実行を開始。
### 手順
1. 開始し、processed が増えるのを待つ。
2. `NotificationManager.activeNotifications` を確認する。
3. 終端状態の後に再確認する。
### 期待結果
- 処理中は、チャンネル `batch` の通知が 1 件あり、進捗（MSG-003）の文言が含まれる。
- 終了後はその通知が消える。

## IT-BAT-051 通知の表示と許可ダイアログ

- **ID**: IT-BAT-051
- **観点**: 状態遷移
- **実行手段**: manual
- **理由**: システムの通知シェードと権限ダイアログの操作は自動化できないため

### 概要
実機で、通知の見え方と、許可を拒否した場合の挙動。
### 前提条件
- Android 13 以上のエミュレータ。データ消去後の初回起動。設定は完了済み。
### 入力
- 「処理を開始」。
### 手順
1. 開始を押し、通知許可のダイアログで「許可しない」を選ぶ。
2. 処理が進むことをホームで確認する。
3. 別の回で「許可」を選び、通知シェードを確認する。
### 期待結果
- 「許可しない」でも処理は最後まで行われ、ホームに結果が出る。通知は出ない。
- 「許可」の場合は、進捗の通知が出て、終了時に消える。

## IT-BAT-052 アプリを離れる・強制終了

- **ID**: IT-BAT-052
- **観点**: 再処理整合性
- **実行手段**: manual
- **理由**: アプリの切り替えとプロセスの強制終了を伴うため

### 概要
画面を離れても処理が続き、強制終了後の再起動でホームが「処理中」で固まらない。
### 前提条件
- 300 枚のフォルダ。実行中の状態。
### 入力
- ホームボタンで離れる → 戻る。別の回で、最近使ったアプリから強制終了 → 再起動。
### 手順
1. 開始して、アプリを離れ、30 秒後に戻る。
2. 再度開始し、`adb shell am force-stop` で強制終了する。
3. アプリを起動し、ホームを確認する。
### 期待結果
- 手順 1: 戻ったとき進捗が進んでいるか、完了の結果が出ている。
- 手順 3: ホームが「処理中です」のまま固まらない。再開されて完了するか、結果（失敗・中断）が出ており、再度開始できる。

## IT-BAT-053 OS による停止後の再開

- **ID**: IT-BAT-053
- **観点**: 再処理整合性
- **実行手段**: manual
- **理由**: OS が処理を止める条件（時間制限・制約）を、テストから再現できないため

### 概要
システムが処理を止めたとき、実行が閉じられず、再開されて完了する。
### 前提条件
- 300 枚のフォルダ。
### 入力
- 実行中に `adb shell cmd jobscheduler` 等でジョブを停止する。
### 手順
1. 開始する。
2. 処理中にジョブを停止する。
3. しばらく待つ。
### 期待結果
- ホームに「中断しました」は出ない。WorkManager が再実行し、最終的に完了の結果が出る。
- 完了時の件数は、再開した後に処理した分で、送信済みの写真は重複して送られない（S3 のオブジェクトが重複しない）。

## IT-BAT-054 オフライン実行と復旧後の再送

- **ID**: IT-BAT-054
- **観点**: 外部サービス障害
- **実行手段**: manual
- **理由**: 端末のネットワーク切断と実 AWS が必要なため

### 概要
機内モードでも分類は行われ、送信は失敗として記録され、復旧後の再実行で再送される（受け入れ条件）。
### 前提条件
- terraform apply 済みの環境と設定。画像 3 枚のフォルダ。
### 入力
- 機内モードで実行 → 解除して再実行。
### 手順
1. 機内モードにして「処理を開始」を押す。結果を確認する。
2. 機内モードを解除し、もう一度「処理を開始」を押す。
3. S3 のオブジェクトを確認する。
### 期待結果
- 手順 1: 完了表示で失敗 3 件と MSG-007。
- 手順 2: 送信 3 件、失敗 0 件。推論を省くため、2 回目は 1 回目より明らかに短い時間で終わる（参考値）。
- S3 に 3 オブジェクトのみ（重複なし）。キーのラベルのフォルダと、メタデータ（label・confidence・captured-at）が 1 回目の分類と一致する。
