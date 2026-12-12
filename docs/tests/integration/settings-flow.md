# 結合テスト仕様書: 設定フロー（設定画面 → useSettings → SnapSortModule → SettingsValidator / SettingsRepository）

- 作成日: 2026-12-06
- 対象機能: 設定・一括処理・S3 送信（`changes/20261206-settings-batch-upload/tasklist.md` T6, T7, T15〜T16, T18, T20, T22）
- 入力設計書: `docs/specs/basic-design.md`（2-3 SCR-03、3 章 API、6-3 / 7-3 ストレージ・セキュリティ）、`docs/specs/detailed-design.md`（1-1、1-5、1-7、5-1-2、5-3、6-1、7-2、7-3、8 章）
- ケース ID 接頭辞: `IT-SET-`

## 1. テスト方針

- 結合点:
  1. `SettingsScreen` / `HomeScreen` ⇔ `useSettings` / `useBatch` ⇔ TurboModule（`NativeSnapSort`）の契約（引数の形、resolve / reject、エラーコード → メッセージ MSG-0xx）。
  2. `SnapSortModule` ⇔ `SettingsValidator` ⇔ `SettingsRepository`（DataStore）⇔ `BatchScheduler.isActive()` ⇔ `SafFolderAccess`（権限）の連携。
  3. フォルダ選択: ActivityResult → `takePersistableUriPermission` → 旧フォルダの権限解放 → 設定保存。
  4. 接続テスト: 保存済み設定 → `CognitoCredentialsProvider.fresh()` → 結果マッピング。
- 単体テストで担保済みの範囲は再検証しない: `SettingsValidator` の個々のルール（59 件）、`SettingsRepository` の各キー、`AppLogger.maskPoolId`。ここでは「検証結果が画面の項目下まで正しく届くか」「処理中の拒否が画面と Native の両方で効くか」「保存の途中失敗で半端な状態が残らないか」に絞る。
- 実行手段の使い分け:
  - `jest`: 画面 ⇔ フック ⇔ モックした TurboModule（`src/test/mockSnapSort.ts`）。Native の応答は仕様どおりの値をモックで返す。
  - `junit`: Robolectric 上で `SnapSortModule` を実物の DataStore（一時ファイル）・実物の `SettingsValidator` と組み合わせ、`BatchScheduler` / `SafFolderAccess` / `CognitoApi` / `ContentResolver` は差し替え（フェイク）で動かす。JS への応答は Promise のスパイで観測する。
  - `android-instrumented`: 実機の `ContentResolver` の永続権限（SAF）。
  - `manual`: システムのフォルダ選択 UI、実 AWS への接続など。
- 設定画面の文言は `src/messages.ts`（MSG-030〜034、040〜047、099）を正とする。

## 2. テスト対象範囲

| 区分 | 内容 |
| --- | --- |
| 対象 | `SettingsScreen` の入力・保存・フォルダ選択・接続テスト・未保存入力の保持、`useSettings`（focus での再読込・保存後の再読込）、`SnapSortModule` の `getSettings` / `saveSettings` / `pickTargetFolder`（ActivityResult）/ `testConnection`、`Mappers`（型変換）、`E_BATCH_RUNNING` の拒否、旧フォルダ権限の解放 |
| 対象外（単体で担保） | `SettingsValidator` の各ルール、`SettingsRepository` のキー名、`AppLogger` のマスク処理、`S3KeyBuilder` |
| 対象外（別フロー） | 一括処理そのもの（`batch-flow.md`）、S3 への送信と認証情報の更新（`upload-flow.md`）、モデル情報欄（`model-info-screen-flow.md`） |
| 持ち越し | API 26 実機での SAF 動作（AVD は API 35 のみ）、総合テストでの利用者視点の通し確認 |

## 3. テスト環境方針

- jest: Jest（preset `react-native`）+ React Native Testing Library 14。`src/native/snapSort` のラッパー越しに TurboModule をモックし、`onBatchProgress` はテストから任意のイベントを流せる形にする。ナビゲーションは `RootTabs` を実際に描画し、タブ切替は画面の操作で行う。端末不要。
- junit: JUnit 5 + Robolectric + MockK。DataStore は一時ファイル、`ReactApplicationContext` は Robolectric の Context から生成、Promise は結果を保持するスパイ。`ServiceLocator` の `scheduler` / `credentials` は差し替える。`./gradlew testDebugUnitTest`。
- android-instrumented: エミュレータ `snapsort_api35`。`androidTest` に登録するテスト用 `DocumentsProvider` が公開するフォルダを実物の `ContentResolver` で扱う。
- manual: エミュレータ `snapsort_api35` に debug APK。AWS が必要なケースは `infra/terraform` を apply 済みの環境で行う。
- 非同期の待機: jest は `waitFor`、junit は Promise の完了待ち（タイムアウト付き）。固定の sleep は使わない。

## 4. テストデータ方針

| データ | 内容 |
| --- | --- |
| 有効な設定 | リージョン `ap-northeast-1`、バケット `snapsort-test`、ベースフォルダ `snapsort`、ID プール `ap-northeast-1:` + UUID 形式 36 文字（実在しないダミー）、しきい値 0.50、フォルダ `content://…/tree/primary%3ATest`（名前 `Test`） |
| 入力エラー値 | 空文字、`tokyo`、`Snap_Sort`、`/snapsort/`、`a/../b`、`ap-northeast-1:xxx`、リージョン `us-east-1` + ID プール `ap-northeast-1:…`（不一致）、しきい値 0.05 / 0.96 |
| 前後空白付き値 | `  snapsort-test  `、`snapsort/ ` など（トリム確認用） |
| 後始末 | jest は各ケースでモックをリセット。junit は一時 DataStore ファイルと Promise スパイをケースごとに作り直す。instrumented はテスト用フォルダの権限を解放。manual は `adb shell pm clear` で初期化 |
| 個人情報・実 AWS 値 | 使わない。manual の AWS ケースのみ、利用者自身の検証用アカウントの値を使う（記録に残さない） |

## 5. テストケース一覧

| ID | 観点 | 実行手段 | 内容 |
| --- | --- | --- | --- |
| IT-SET-001 | 画面-API連携 | jest | 保存済みの設定が入力欄・フォルダ名・しきい値に表示される |
| IT-SET-002 | 画面-API連携 | jest | 未設定のとき空欄・「未設定」・既定しきい値 0.50 が表示される |
| IT-SET-003 | バリデーションエラー伝播 | jest | 全項目が空のとき、各項目の下に MSG-040 が出て、保存成功の表示は出ない |
| IT-SET-004 | バリデーションエラー伝播 | jest | 形式エラー・リージョン不一致が MSG-041〜045 として該当項目の下に出る |
| IT-SET-005 | データ形式整合性 | jest | 検証コード V_* が MSG-040〜047 に対応づく。未知のコードは MSG-099 |
| IT-SET-006 | バリデーションエラー伝播 | jest | しきい値の範囲外が MSG-046 として出る。スライダーは 0.10〜0.95・0.05 刻み |
| IT-SET-007 | バリデーションエラー伝播 | jest | フォルダ未設定が MSG-047 としてフォルダ欄に出て、フォルダ選択成功で消える |
| IT-SET-008 | 状態遷移 | jest | 項目を編集すると、その項目のエラーだけが消える |
| IT-SET-009 | 状態遷移 | jest | 保存成功で MSG-030、再読込、接続テストの有効化が起きる |
| IT-SET-010 | データ形式整合性 | jest | 保存はフォームの値をそのまま（数値のしきい値を含む）送り、保存前に画面側で加工しない |
| IT-SET-011 | 冪等性 | jest | 保存中は保存・接続テスト・フォルダ選択が無効で、二重送信されない |
| IT-SET-012 | 排他制御 | jest | 一括処理中は保存・フォルダ選択が無効になり、MSG-031 が表示される |
| IT-SET-013 | 排他制御 | jest | 保存が `E_BATCH_RUNNING` で拒否されると MSG-031 が出て、入力は残る |
| IT-SET-014 | 外部サービス障害 | jest | 保存が想定外の理由で拒否されると MSG-099 が出て、入力は残る |
| IT-SET-015 | 状態遷移 | jest | フォルダ選択をキャンセル（null）しても何も変わらない |
| IT-SET-016 | 画面-API連携 | jest | フォルダ選択に成功すると設定が再読込され、新しいフォルダ名が表示される |
| IT-SET-017 | 排他制御 | jest | 処理中のフォルダ選択が `E_BATCH_RUNNING` で拒否されると MSG-031 が出る |
| IT-SET-018 | バリデーションエラー伝播 | jest | フォルダ選択の失敗（`E_PICK_FAILED` / `E_NO_ACTIVITY`）が MSG-034 になる |
| IT-SET-019 | 画面-API連携 | jest | 接続テスト成功で MSG-032 が出る |
| IT-SET-020 | バリデーションエラー伝播 | jest | 接続テストの失敗が MSG-033 になる（ok=false、`CREDENTIALS_ERROR` の reject、その他は MSG-099） |
| IT-SET-021 | 設定値差異 | jest | 接続テストは保存済み設定で行われ、未保存の編集があると無効になる |
| IT-SET-022 | 状態遷移 | jest | 未保存の編集がタブを切り替えても保たれ、再読込で上書きされない |
| IT-SET-023 | 複数機能連携 | jest | 設定画面で保存すると、ホームに戻ったとき案内が消えて開始できる |
| IT-SET-024 | 外部サービス障害 | jest | 設定の読込に失敗してもホームが壊れず、案内と開始ボタン無効が出る |
| IT-SET-025 | 画面-API連携 | junit | 正常な保存で、トリム済みの値が DataStore に入り、`ok=true` が返る |
| IT-SET-026 | バリデーションエラー伝播 | junit | 入力エラー時は項目名・コードが返り、DataStore は一切変わらない |
| IT-SET-027 | 参照整合性 | junit | フォルダ未保存・権限失効のとき `V_FOLDER_REQUIRED` になる |
| IT-SET-028 | 排他制御 | junit | 処理中の保存は、入力が不正でも `E_BATCH_RUNNING` で拒否され、何も保存されない |
| IT-SET-029 | 複数テーブル整合性 | junit | ID プールを変えるとゲスト ID が消え、同じなら残る |
| IT-SET-030 | データ形式整合性 | junit | `getSettings` の型変換（null、しきい値の丸め、ゲスト ID を返さない） |
| IT-SET-031 | 再処理整合性 | junit | DataStore を開き直しても設定が残る |
| IT-SET-032 | 状態遷移 | junit | フォルダ選択の取消で null が返り、権限も設定も変わらない |
| IT-SET-033 | 画面-API連携 | junit | フォルダ選択の成功で権限が永続化され、設定が保存され、`{uri, name}` が返る |
| IT-SET-034 | 排他制御 | junit | 処理中のフォルダ選択結果は拒否され、権限も設定も変わらない |
| IT-SET-035 | 参照整合性 | junit | 前のフォルダの権限が条件どおりに解放される |
| IT-SET-036 | 外部サービス障害 | junit | 権限の永続化に失敗すると `E_PICK_FAILED` になり、設定は変わらない |
| IT-SET-037 | 外部サービス障害 | junit | 選択画面を開けない・二重に開く場合のエラー |
| IT-SET-038 | API-外部サービス連携 | junit | 接続テストの成功・失敗・設定不足の結果 |
| IT-SET-039 | 設定値差異 | junit | 接続テストは保存済みの設定を使い、毎回取り直し、S3 には書かない |
| IT-SET-040 | ログ・監査 | junit | ログに ID プール ID が生では出ない |
| IT-SET-041 | ログ・監査 | junit | 想定外の例外が `E_UNEXPECTED` で返り、ログに残る |
| IT-SET-042 | 参照整合性 | android-instrumented | 実物の ContentResolver で永続権限の取得・解放・確認が連動する |
| IT-SET-043 | 状態遷移 | manual | 実際のフォルダ選択 → 表示 → アプリ再起動後も残る |
| IT-SET-044 | 参照整合性 | manual | フォルダを付け替えると、旧フォルダの権限が解放される |
| IT-SET-045 | 参照整合性 | manual | 権限が失われたフォルダでは保存が MSG-047 になる |
| IT-SET-046 | API-外部サービス連携 | manual | 実 AWS で接続テストが成功し、誤った ID プール ID では失敗する |

---

## IT-SET-001 保存済み設定の表示

- **ID**: IT-SET-001
- **観点**: 画面-API連携
- **実行手段**: jest
- **理由**: -

### 概要
`getSettings` の応答が、設定画面の各入力欄・フォルダ名・しきい値に反映される。
### 前提条件
- `getSettings` が有効な設定（フォルダ名 `Test`、しきい値 0.55）で解決するモック。
### 入力
- 設定タブを開く。
### 手順
1. アプリ（`RootTabs`）を描画し、設定タブを開く。
2. 入力欄が埋まるまで待つ。
### 期待結果
- 対象フォルダ欄に「Test」、リージョン・バケット・ベースフォルダ・ID プール ID に保存値、しきい値スライダーに 0.55 が表示される。
- 「保存」は有効。接続テストは有効（保存済み・未編集）。

## IT-SET-002 未設定の表示

- **ID**: IT-SET-002
- **観点**: 画面-API連携
- **実行手段**: jest
- **理由**: -

### 概要
何も保存されていない初回状態の表示。
### 前提条件
- `getSettings` が、文字列項目すべて null・しきい値 0.50 で解決するモック。
### 入力
- 設定タブを開く。
### 手順
1. 設定タブを描画する。
### 期待結果
- フォルダ欄は「未設定」、4 つの入力欄は空、しきい値は 0.50。
- 接続テストは無効で「接続テストは、保存した設定で行います」が出る。

## IT-SET-003 全項目が空のときの入力エラー

- **ID**: IT-SET-003
- **観点**: バリデーションエラー伝播
- **実行手段**: jest
- **理由**: -

### 概要
Native が返した複数の入力エラーが、項目ごとに正しい位置へ表示される。
### 前提条件
- `saveSettings` が `{ok:false, errors:[リージョン/バケット/ベースフォルダ/ID プール = V_REQUIRED、targetFolderUri = V_FOLDER_REQUIRED]}` を返すモック。
### 入力
- 全欄が空のまま「保存」。
### 手順
1. 設定タブを開き、「保存」を押す。
2. 結果の反映を待つ。
### 期待結果
- 4 つの入力欄の下に MSG-040「入力してください」、フォルダ欄の下に MSG-047。
- 「設定を保存しました」は出ない。`getSettings` の再読込は呼ばれない。

## IT-SET-004 形式エラーとリージョン不一致

- **ID**: IT-SET-004
- **観点**: バリデーションエラー伝播
- **実行手段**: jest
- **理由**: -

### 概要
形式エラー各種が対応する項目の下に出る。
### 前提条件
- `saveSettings` が、リージョン = V_REGION_FORMAT、バケット = V_BUCKET_FORMAT、ベースフォルダ = V_PREFIX_FORMAT、ID プール = V_POOL_FORMAT を返すモック（別ケースで ID プール = V_POOL_REGION_MISMATCH）。
### 入力
- 任意の値で「保存」。
### 手順
1. 「保存」を押す。
2. 表示を確認する。続けて、モックを V_POOL_REGION_MISMATCH のみの応答に変えて再度保存する。
### 期待結果
- 各項目の下に MSG-041 / MSG-042 / MSG-043 / MSG-044。
- 不一致のときは ID プール欄の下に MSG-045 だけが出て、他の項目のエラーは消える。

## IT-SET-005 検証コードとメッセージの対応

- **ID**: IT-SET-005
- **観点**: データ形式整合性
- **実行手段**: jest
- **理由**: -

### 概要
Native の `ValidationCode`（`V_*`）のすべてが、5-3 のメッセージに対応づく。
### 前提条件
- `fieldErrorMessage` を、画面経由（保存結果の表示）で確認する。コードは Native の列挙（V_REQUIRED / V_FOLDER_REQUIRED / V_REGION_FORMAT / V_BUCKET_FORMAT / V_PREFIX_FORMAT / V_POOL_FORMAT / V_POOL_REGION_MISMATCH / V_THRESHOLD_RANGE）の全 8 つ。
### 入力
- 各コードを 1 つずつ返す `saveSettings` モック、および未知のコード `V_X`。
### 手順
1. コードごとに保存を行い、該当項目の下の文言を確認する。
### 期待結果
- MSG-040 / 047 / 041 / 042 / 043 / 044 / 045 / 046 の順に対応する。
- 未知のコードは MSG-099「予期しないエラーが発生しました」。

## IT-SET-006 しきい値の範囲

- **ID**: IT-SET-006
- **観点**: バリデーションエラー伝播
- **実行手段**: jest
- **理由**: -

### 概要
スライダーで選べる範囲と、Native がそれ以外を拒否したときの表示。
### 前提条件
- `saveSettings` が `V_THRESHOLD_RANGE`（フィールド `confidenceThreshold`）を返すモック。
### 入力
- スライダーを最小・最大にして保存、およびモックによる範囲外応答。
### 手順
1. スライダーの最小値・最大値・刻みを確認する。
2. 範囲外応答のモックで保存する。
### 期待結果
- スライダーは 0.10〜0.95、0.05 刻み。保存で送る値は数値（例: 0.1、0.95）。
- 範囲外応答時はしきい値の下に MSG-046「0.10〜0.95 の範囲で指定してください」。

## IT-SET-007 フォルダ未設定のエラー

- **ID**: IT-SET-007
- **観点**: バリデーションエラー伝播
- **実行手段**: jest
- **理由**: -

### 概要
`targetFolderUri` のエラーがフォルダ欄に出て、フォルダ選択の成功で消える。
### 前提条件
- 保存が V_FOLDER_REQUIRED を返す。フォルダ選択は `{uri, name}` を返す。
### 入力
- 保存 → フォルダ選択。
### 手順
1. 「保存」を押し、フォルダ欄の下の文言を確認する。
2. 「フォルダを選択」を押し、成功させる。
### 期待結果
- 手順 1 で MSG-047 が表示される。
- 手順 2 の後、エラー文言が消える。

## IT-SET-008 編集でのエラー解除

- **ID**: IT-SET-008
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要
入力を直した項目のエラーだけが消え、他の項目のエラーは残る。
### 前提条件
- IT-SET-003 の状態（複数のエラーが表示されている）。
### 入力
- バケット欄に 1 文字入力。
### 手順
1. 複数エラーを表示する。
2. バケット欄を編集する。
### 期待結果
- バケット欄のエラーだけが消え、他の項目のエラーは残る。

## IT-SET-009 保存成功

- **ID**: IT-SET-009
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要
保存成功後の画面状態（トースト、再読込、編集中表示の解除）。
### 前提条件
- `saveSettings` が `{ok:true, errors:[]}`、再読込の `getSettings` が保存後の値を返すモック。
### 入力
- 全項目を入力して保存。
### 手順
1. 入力を編集する（接続テストが無効になる）。
2. 「保存」を押す。
### 期待結果
- MSG-030「設定を保存しました」が表示される。
- `getSettings` が保存後に再度呼ばれ、フォームは保存後の値になる。
- 接続テストが有効になり、「保存した設定で行います」の注意が消える。

## IT-SET-010 送信内容

- **ID**: IT-SET-010
- **観点**: データ形式整合性
- **実行手段**: jest
- **理由**: -

### 概要
画面の入力が、Native 仕様 `SettingsInput` の形で、加工なしに渡される（トリムは Native が担当）。
### 前提条件
- `saveSettings` の引数を記録するモック。
### 入力
- 前後に空白を含む値（`  snapsort-test  ` など）、しきい値 0.65。
### 手順
1. 値を入力して保存する。
### 期待結果
- 引数は `{awsRegion, bucket, basePrefix, identityPoolId, confidenceThreshold}` の 5 項目で、文字列は入力どおり（空白を含む）、しきい値は数値。
- `targetFolderUri` は含まれない（フォルダは選択時に保存済みのため）。

## IT-SET-011 保存中の二重操作防止

- **ID**: IT-SET-011
- **観点**: 冪等性
- **実行手段**: jest
- **理由**: -

### 概要
保存中に他の操作ができず、`saveSettings` が 1 回だけ呼ばれる。
### 前提条件
- `saveSettings` が外部から解決できる Promise を返すモック。
### 入力
- 保存を押し、解決前にもう一度押す。
### 手順
1. 「保存」を押す。
2. 解決前に「保存」「接続テスト」「フォルダを選択」を押す。
3. Promise を解決する。
### 期待結果
- `saveSettings` の呼び出しは 1 回。「保存しています…」が表示され、他のボタンは無効。
- 解決後はボタンが元に戻る。

## IT-SET-012 処理中は保存・フォルダ選択が無効

- **ID**: IT-SET-012
- **観点**: 排他制御
- **実行手段**: jest
- **理由**: -

### 概要
一括処理中を示すイベントを受けると、画面が保存とフォルダ選択を止める（受け入れ条件）。
### 前提条件
- `getBatchStatus` が RUNNING を返す、または `onBatchProgress` で RUNNING を流せるモック。
### 入力
- 設定タブを開く。
### 手順
1. 一括処理が RUNNING の状態で設定タブを開く。
2. 処理終了のイベント（SUCCEEDED）を流す。
### 期待結果
- 「保存」「フォルダを選択」が無効で MSG-031「処理中は設定を変更できません」が表示される。`saveSettings` / `pickTargetFolder` は呼ばれない。
- SUCCEEDED を受けると注意が消え、ボタンが有効になる。

## IT-SET-013 保存の競合拒否

- **ID**: IT-SET-013
- **観点**: 排他制御
- **実行手段**: jest
- **理由**: -

### 概要
画面が処理開始を知る前に保存した場合（開始直後の競合）、Native の拒否が利用者に伝わる。
### 前提条件
- `saveSettings` が `{code:'E_BATCH_RUNNING'}` で reject するモック。
### 入力
- 編集後に保存。
### 手順
1. 項目を編集して「保存」を押す。
### 期待結果
- MSG-031 のトーストが出る。
- 入力内容は消えない。「設定を保存しました」は出ない。ボタンは再び使える。

## IT-SET-014 保存の想定外エラー

- **ID**: IT-SET-014
- **観点**: 外部サービス障害
- **実行手段**: jest
- **理由**: -

### 概要
コードのない例外が `E_UNEXPECTED` として扱われ、MSG-099 になる。
### 前提条件
- `saveSettings` が `new Error('x')` で reject するモック。
### 入力
- 編集後に保存。
### 手順
1. 「保存」を押す。
### 期待結果
- MSG-099 のトースト。アプリは落ちない。入力は残り、再度保存できる。

## IT-SET-015 フォルダ選択のキャンセル

- **ID**: IT-SET-015
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要
キャンセル（Native が null を返す）で画面が変わらない。
### 前提条件
- `pickTargetFolder` が null で解決するモック。保存済みのフォルダ名 `Test`。
### 入力
- 「フォルダを選択」を押す。
### 手順
1. 「フォルダを選択」を押し、解決を待つ。
### 期待結果
- フォルダ名は「Test」のまま。`getSettings` の追加呼び出しはない。エラー文言・トーストは出ない。
- ボタンは再び有効になる。

## IT-SET-016 フォルダ選択の成功

- **ID**: IT-SET-016
- **観点**: 画面-API連携
- **実行手段**: jest
- **理由**: -

### 概要
選択後に設定を再読込し、フォルダ名を更新する。
### 前提条件
- `pickTargetFolder` が `{uri, name:'Photos'}` で解決。直後の `getSettings` は `targetFolderName: 'Photos'` を返すモック。
### 入力
- 「フォルダを選択」。
### 手順
1. ボタンを押す（途中は「選択しています…」）。
2. 解決を待つ。
### 期待結果
- フォルダ名が「Photos」になる。
- 編集中の他の入力（未保存）は、再読込で上書きされない。

## IT-SET-017 処理中のフォルダ選択の拒否

- **ID**: IT-SET-017
- **観点**: 排他制御
- **実行手段**: jest
- **理由**: -

### 概要
選択画面から戻った時点で処理が走っていた場合（Native が拒否）の表示。
### 前提条件
- `pickTargetFolder` が `{code:'E_BATCH_RUNNING'}` で reject するモック。
### 入力
- 「フォルダを選択」。
### 手順
1. ボタンを押す。
### 期待結果
- MSG-031 のトースト。フォルダ名は変わらない。ボタンは再び使える。

## IT-SET-018 フォルダ選択の失敗

- **ID**: IT-SET-018
- **観点**: バリデーションエラー伝播
- **実行手段**: jest
- **理由**: -

### 概要
`E_PICK_FAILED` と `E_NO_ACTIVITY` がどちらも MSG-034 になる。
### 前提条件
- `pickTargetFolder` が各コードで reject するモック。
### 入力
- 「フォルダを選択」。
### 手順
1. `E_PICK_FAILED` で押す。モックを `E_NO_ACTIVITY` に変えて押す。
### 期待結果
- どちらも MSG-034「フォルダを選択できませんでした」のトースト。フォルダ名は変わらない。

## IT-SET-019 接続テストの成功

- **ID**: IT-SET-019
- **観点**: 画面-API連携
- **実行手段**: jest
- **理由**: -

### 概要
保存済みの設定がある状態で、接続テストの成功が MSG-032 で表示される。
### 前提条件
- 保存済み（リージョン・ID プール あり）、編集なし。`testConnection` が `{ok:true, errorCode:null}`。
### 入力
- 「接続テスト」。
### 手順
1. 「接続テスト」を押す（途中は「確認しています…」）。
### 期待結果
- MSG-032「接続できました」。`testConnection` は 1 回。

## IT-SET-020 接続テストの失敗

- **ID**: IT-SET-020
- **観点**: バリデーションエラー伝播
- **実行手段**: jest
- **理由**: -

### 概要
失敗が 3 通りの形で届いても、利用者向けの文言が正しい。
### 前提条件
- `testConnection` が (a) `{ok:false, errorCode:'CREDENTIALS_ERROR'}`、(b) `CREDENTIALS_ERROR` で reject、(c) `new Error('x')` で reject するモック。
### 入力
- 「接続テスト」を 3 回。
### 手順
1. (a)〜(c) の順にモックを変えて押す。
### 期待結果
- (a) MSG-033「接続できませんでした。リージョンと ID プール ID を確認してください」（エラー色）。(b) MSG-033。(c) MSG-099。
- いずれも画面は壊れず、再度押せる。

## IT-SET-021 接続テストは保存済み設定で行う

- **ID**: IT-SET-021
- **観点**: 設定値差異
- **実行手段**: jest
- **理由**: -

### 概要
未保存の編集中は接続テストを押せず、押せる状態でも入力値を渡さない。
### 前提条件
- 保存済みの設定。
### 入力
- リージョン欄を編集 → 保存。
### 手順
1. 欄を編集する。
2. 接続テストの状態を確認する。
3. 保存する。接続テストを押す。
### 期待結果
- 編集後は接続テストが無効で「接続テストは、保存した設定で行います」。
- 保存後は有効。`testConnection` は引数なしで呼ばれ、`saveSettings` は接続テストでは呼ばれない。

## IT-SET-022 タブをまたぐ未保存入力の保持

- **ID**: IT-SET-022
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要
入力途中でホームやカメラを見て戻っても、編集中の値が消えない（受け入れ条件・詳細設計 7-3）。
### 前提条件
- 保存済みの設定（バケット `snapsort-test`）。タブを切り替えるたびに `getSettings`（focus での再読込）が呼ばれる。
### 入力
- バケット欄を `edited-bucket` に変更 → ホームタブ → 設定タブ。
### 手順
1. 設定タブでバケット欄を編集する。
2. ホームタブへ移動し、設定タブへ戻る。
3. 続けて、保存せずにカメラタブ経由でも戻る。
4. 保存する。
### 期待結果
- 戻った後もバケット欄は `edited-bucket`。保存済みの値に戻らない。
- 接続テストは無効のまま。ホームタブには、保存前の設定（保存済みの値）が反映されている。
- 保存後は再読込され、編集中表示が解除される（以降は保存済みの値で上書きされる）。

## IT-SET-023 保存結果のホームへの反映

- **ID**: IT-SET-023
- **観点**: 複数機能連携
- **実行手段**: jest
- **理由**: -

### 概要
設定が完全になると、ホームの案内が消えて開始ボタンが有効になる。
### 前提条件
- 初期はフォルダだけ未設定（他は保存済み）。保存・フォルダ選択後の `getSettings` は完全な設定を返す。
### 入力
- ホームで案内を確認 → 案内の「設定を開く」→ フォルダ選択 → ホームへ戻る。
### 手順
1. ホームの MSG-001 と開始ボタン無効を確認する。
2. 「設定を開く」で設定タブへ移動する。
3. フォルダを選択する。ホームタブへ戻る。
### 期待結果
- 手順 2 で設定タブが開く。
- 戻ったホームに MSG-001 の案内がなく、「処理を開始」が有効で、フォルダ名が表示される。

## IT-SET-024 設定の読込失敗

- **ID**: IT-SET-024
- **観点**: 外部サービス障害
- **実行手段**: jest
- **理由**: -

### 概要
`getSettings` が失敗しても、ホームと設定が使い続けられる。
### 前提条件
- `getSettings` が `E_UNEXPECTED` で reject するモック。
### 入力
- アプリ起動。
### 手順
1. アプリを描画し、ホームを確認する。設定タブを開く。
### 期待結果
- ホームは「読み込み中」のまま固まらず、MSG-001 の案内と、無効な開始ボタンが表示される。
- 設定タブは空欄の既定状態で開く。未処理の例外・`console.error` はない。

## IT-SET-025 正常な保存

- **ID**: IT-SET-025
- **観点**: API-DB連携
- **実行手段**: junit
- **理由**: -

### 概要
`saveSettings` → `SettingsValidator` → `SettingsRepository` の通しで、検証済みの値だけが永続化される。
### 前提条件
- 実物の DataStore（一時ファイル）。`scheduler.isActive()` は false。保存済みフォルダの権限は有効（フェイクの `SafFolderAccess`）。
### 入力
- 前後に空白のある有効な入力（しきい値 0.65）。
### 手順
1. `saveSettings(input)` を呼ぶ。
2. Promise の結果と DataStore の内容を確認する。
### 期待結果
- 結果は `{ok:true, errors:[]}`。
- DataStore の region / bucket / base_prefix / identity_pool_id は空白除去後の値、しきい値は 0.65（Float）。
- ログに「settings saved」が出る（ID プールはマスク済み）。

## IT-SET-026 入力エラー時は何も保存しない

- **ID**: IT-SET-026
- **観点**: バリデーションエラー伝播
- **実行手段**: junit
- **理由**: -

### 概要
入力エラーが複数あるとき、すべてが項目名とコードで返り、半端な保存が起きない。
### 前提条件
- IT-SET-025 と同じ環境。DataStore に有効な設定が保存済み。
### 入力
- リージョン `tokyo`、バケット `Snap_Sort`、ベースフォルダ空、ID プール `ap-northeast-1:xxx`、しきい値 0.96。
### 手順
1. `saveSettings(input)` を呼ぶ。
2. 結果と DataStore を確認する。
### 期待結果
- `ok=false`。`errors` に `{field:'awsRegion', code:'V_REGION_FORMAT'}`、`bucket` / `V_BUCKET_FORMAT`、`basePrefix` / `V_REQUIRED`、`identityPoolId` / `V_POOL_FORMAT`、`confidenceThreshold` / `V_THRESHOLD_RANGE`。1 項目につき 1 件。
- 保存済みの設定は変更前のまま（部分的な書き込みなし）。

## IT-SET-027 フォルダの有無と権限

- **ID**: IT-SET-027
- **観点**: 参照整合性
- **実行手段**: junit
- **理由**: -

### 概要
`hasFolder` が「フォルダが保存済み」かつ「永続権限が有効」で決まる。
### 前提条件
- 他の項目は有効な入力。フェイクの `SafFolderAccess.hasPersistedPermission` を切り替える。
### 入力
- (a) フォルダ未保存、(b) フォルダ保存済みだが権限が失効、(c) 保存済みで権限あり。
### 手順
1. 各状態で `saveSettings` を呼ぶ。
### 期待結果
- (a)(b) は `{field:'targetFolderUri', code:'V_FOLDER_REQUIRED'}` を含み、S3 設定は保存されない。
- (c) は `ok=true`。

## IT-SET-028 処理中の保存拒否

- **ID**: IT-SET-028
- **観点**: 排他制御
- **実行手段**: junit
- **理由**: -

### 概要
一括処理が QUEUED / RUNNING の間は、保存が `E_BATCH_RUNNING` で拒否される。
### 前提条件
- `scheduler.isActive()` が true を返す。DataStore に旧設定。
### 入力
- 有効な入力、および不正な入力。
### 手順
1. 有効な入力で `saveSettings` を呼ぶ。
2. 不正な入力で `saveSettings` を呼ぶ。
3. `isActive` を false にして、有効な入力でもう一度呼ぶ。
### 期待結果
- 手順 1・2 とも Promise は `E_BATCH_RUNNING` で reject され（検証より先に判定される）、DataStore は変わらない。
- 手順 3 は成功する。

## IT-SET-029 ID プール変更とゲスト ID

- **ID**: IT-SET-029
- **観点**: 複数テーブル整合性
- **実行手段**: junit
- **理由**: -

### 概要
ID プール ID を変えたとき、旧プールのゲスト ID が同じ書き込みの中で消える。
### 前提条件
- DataStore に ID プール A とゲスト ID `id-A` が保存済み。
### 入力
- (a) 同じ ID プール A で再保存、(b) ID プール B（同じリージョン）で保存。
### 手順
1. (a) を保存して、ゲスト ID を確認する。
2. (b) を保存して、ゲスト ID を確認する。
### 期待結果
- (a) 後は `id-A` が残る。(b) 後は null（次の認証情報取得で `GetId` が行われる）。

## IT-SET-030 設定の JS への型変換

- **ID**: IT-SET-030
- **観点**: データ形式整合性
- **実行手段**: junit
- **理由**: -

### 概要
`getSettings` の戻り値が Codegen 仕様どおりで、内部情報を含まない。
### 前提条件
- (a) 空の DataStore、(b) しきい値 0.55f とゲスト ID を保存した DataStore。
### 入力
- なし。
### 手順
1. 各状態で `getSettings` を呼ぶ。
### 期待結果
- (a) 文字列項目はすべて null（キーはある）、しきい値 0.5。
- (b) しきい値は 0.55（`0.550000011920929` にならない）。戻り値にゲスト ID が含まれない。

## IT-SET-031 再起動後の保持

- **ID**: IT-SET-031
- **観点**: 再処理整合性
- **実行手段**: junit
- **理由**: -

### 概要
保存した設定とフォルダが、DataStore を開き直した後も読める。
### 前提条件
- 一時ファイルの DataStore。
### 入力
- 有効な設定とフォルダを保存する。
### 手順
1. 保存する。
2. DataStore とリポジトリを破棄し、同じファイルで作り直す。
3. `getSettings` を呼ぶ。
### 期待結果
- 保存した全項目（フォルダ URI・名前を含む）が同じ値で返る。

## IT-SET-032 フォルダ選択の取消

- **ID**: IT-SET-032
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要
`onActivityResult` が取消・データなしのとき、null で解決する。
### 前提条件
- `pickTargetFolder` を呼んで Promise が保留中。`ContentResolver` はスパイ。
### 入力
- (a) `RESULT_CANCELED`、(b) `RESULT_OK` だが data が null。
### 手順
1. ピッカーを開く。リスナーに (a) の結果を渡す。別の回で (b) を渡す。
### 期待結果
- Promise は null で解決。永続権限の取得・解放は呼ばれず、設定は変わらない。
- 他の requestCode の結果は無視され、保留中の Promise は解決されない。

## IT-SET-033 フォルダ選択の成功

- **ID**: IT-SET-033
- **観点**: 画面-API連携
- **実行手段**: junit
- **理由**: -

### 概要
選ばれたフォルダの権限が永続化され、URI と名前が保存・返却される。
### 前提条件
- `ContentResolver` のスパイ。`DocumentFile` の名前が `Photos` を返す（取れない場合の確認用に、名前なしの回も用意）。
### 入力
- `RESULT_OK` と tree URI。
### 手順
1. ピッカーを開き、結果を渡す。
2. Promise、DataStore、スパイを確認する。
### 期待結果
- `takePersistableUriPermission` が読み取り・書き込みのフラグで 1 回呼ばれる。
- Promise は `{uri, name:'Photos'}`。DataStore の target_folder_uri / target_folder_name が同じ値。
- 名前が取れないときは URI の最後の区間、それも無ければ URI 文字列が名前になる。

## IT-SET-034 処理中のフォルダ選択結果の拒否

- **ID**: IT-SET-034
- **観点**: 排他制御
- **実行手段**: junit
- **理由**: -

### 概要
実行中のフォルダの権限を解放しないために、処理中の選択結果は拒否される。
### 前提条件
- `scheduler.isActive()` が true。DataStore に旧フォルダが保存済み。
### 入力
- `RESULT_OK` と別の tree URI。
### 手順
1. ピッカーの結果を渡す。
### 期待結果
- Promise は `E_BATCH_RUNNING` で reject。
- 永続権限の取得・解放は一度も呼ばれず、DataStore のフォルダは旧のまま。

## IT-SET-035 旧フォルダ権限の解放

- **ID**: IT-SET-035
- **観点**: 参照整合性
- **実行手段**: junit
- **理由**: -

### 概要
フォルダを付け替えたとき、旧フォルダの権限が解放される条件と、解放に失敗しても保存は続く。
### 前提条件
- DataStore に旧フォルダ A が保存済み。フェイクの `SafFolderAccess` と `ContentResolver` スパイ。
### 入力
- (a) 別フォルダ B を選択（A の権限は有効）、(b) A と同じフォルダを再選択、(c) B を選択（A の権限はすでに無い）、(d) B を選択（解放が SecurityException）。
### 手順
1. 各条件で選択結果を渡し、`releasePersistableUriPermission` の呼び出しと保存内容を確認する。
### 期待結果
- (a) A を解放し、B を保存。(b) 解放しない。(c) 解放を呼ばない。(d) 警告ログを出すが、B は保存され成功する。
- いずれも B の権限は取得されている。

## IT-SET-036 権限の永続化に失敗

- **ID**: IT-SET-036
- **観点**: 外部サービス障害
- **実行手段**: junit
- **理由**: -

### 概要
`takePersistableUriPermission` が SecurityException のとき、設定を変えずに失敗する。
### 前提条件
- スパイが SecurityException を投げる。旧フォルダ A が保存済み。
### 入力
- `RESULT_OK` と tree URI。
### 手順
1. 結果を渡す。
### 期待結果
- Promise は `E_PICK_FAILED` で reject。DataStore は変わらず、A の権限も解放されない。

## IT-SET-037 選択画面の起動エラー

- **ID**: IT-SET-037
- **観点**: 外部サービス障害
- **実行手段**: junit
- **理由**: -

### 概要
ピッカーを開けない場合・二重に開く場合に、Promise が必ず決着する。
### 前提条件
- `currentActivity` を (a) null、(b) 有効、(c) `startActivityForResult` が例外を投げる、に切り替える。
### 入力
- `pickTargetFolder` の呼び出し。
### 手順
1. (a) で呼ぶ。2. (b) で 2 回続けて呼ぶ。3. (c) で呼ぶ。
### 期待結果
- (a) `E_NO_ACTIVITY` で reject。
- (b) 1 回目の Promise は `E_PICK_FAILED`（「別の選択が始まった」）で reject され、2 回目だけが有効。
- (c) `E_PICK_FAILED` で reject。保留中の Promise は残らない（その後の結果は無視される）。

## IT-SET-038 接続テストの結果

- **ID**: IT-SET-038
- **観点**: API-外部サービス連携
- **実行手段**: junit
- **理由**: -

### 概要
`testConnection` の結果が `{ok, errorCode}` に変換される。
### 前提条件
- 実物の `CognitoCredentialsProvider` + 実物の DataStore + フェイクの `CognitoApi`。
### 入力
- (a) 有効な設定で成功、(b) `CognitoApi` が `CredentialsException` を投げる、(c) リージョンまたは ID プールが未設定。
### 手順
1. 各条件で `testConnection` を呼ぶ。
### 期待結果
- (a) `{ok:true, errorCode:null}`。(b)(c) `{ok:false, errorCode:'CREDENTIALS_ERROR'}`（Promise は resolve。reject ではない）。
- (b)(c) で警告ログが出る。(b) のログに認証情報は含まれない。

## IT-SET-039 接続テストの使う設定

- **ID**: IT-SET-039
- **観点**: 設定値差異
- **実行手段**: junit
- **理由**: -

### 概要
接続テストは、保存済みの設定を使い、キャッシュを使わず取り直し、S3 には何も書かない。
### 前提条件
- 有効なキャッシュ（期限まで十分）がある状態。フェイクの `CognitoApi` と `ObjectPutter` の呼び出しを記録する。
### 入力
- `testConnection` を 2 回。間に ID プール B で `saveSettings`。
### 手順
1. `testConnection` を呼ぶ（キャッシュは有効）。
2. ID プールを B に保存し、もう一度呼ぶ。
### 期待結果
- 1 回目でもキャッシュは使われず、`GetCredentialsForIdentity` が呼ばれる。
- 2 回目はプール B で `GetId` が呼ばれ、新しいゲスト ID が保存される。
- `ObjectPutter.put` は一度も呼ばれない。

## IT-SET-040 ログのマスク

- **ID**: IT-SET-040
- **観点**: ログ・監査
- **実行手段**: junit
- **理由**: -

### 概要
設定の保存・接続テストのログに ID プール ID が生では出ない。
### 前提条件
- `AppLogger` のシンクにログを集める。
### 入力
- ID プール `ap-northeast-1:` + UUID を保存し、接続テストを失敗させる。
### 手順
1. 保存 → 接続テスト（失敗）を行う。
2. 集めたログを確認する。
### 期待結果
- ログ全体に、ID プール ID の UUID 部分がそのままの形で含まれない（マスク済みの表記）。
- ゲスト ID・認証情報の値も含まれない。

## IT-SET-041 想定外の例外

- **ID**: IT-SET-041
- **観点**: ログ・監査
- **実行手段**: junit
- **理由**: -

### 概要
想定外の例外が `E_UNEXPECTED` として返り、ログに残る。
### 前提条件
- DataStore の読み取りが例外を投げる（壊れたファイルのフェイク）。
### 入力
- `getSettings` と `saveSettings` の呼び出し。
### 手順
1. 各メソッドを呼ぶ。
### 期待結果
- どちらも `E_UNEXPECTED` で reject され、Promise が保留のまま残らない。
- エラーレベルのログに例外の種類が残る。

## IT-SET-042 実物の永続権限

- **ID**: IT-SET-042
- **観点**: 参照整合性
- **実行手段**: android-instrumented
- **理由**: -

### 概要
`SafFolderAccess.hasPersistedPermission` が、実物の ContentResolver の永続権限の取得・解放と連動する。
### 前提条件
- `androidTest` に登録したテスト用 `DocumentsProvider` が、フォルダ `A` と `B` を公開している。
### 入力
- A・B の tree URI。
### 手順
1. 権限なしで `hasPersistedPermission(A)` を確認する。
2. A の権限を取得して確認する。B を取得し、A を解放して再確認する。
3. 終了時に両方を解放する。
### 期待結果
- 手順 1 は false。手順 2 で A は true、解放後は false、B は true。
- 読み取りだけの権限は「有効」と判定される（現状の実装）。

## IT-SET-043 実機のフォルダ選択と再起動後の保持

- **ID**: IT-SET-043
- **観点**: 状態遷移
- **実行手段**: manual
- **理由**: システムのフォルダ選択画面の操作は自動化できないため

### 概要
実際の選択 UI から選んだフォルダが表示され、アプリを再起動しても残る。
### 前提条件
- debug APK をインストール、データ消去済み。選択用のフォルダ（画像入り）を用意。
### 入力
- 設定タブで「フォルダを選択」。
### 手順
1. 設定タブを開き「フォルダを選択」を押し、フォルダを選んで「このフォルダを使用」を許可する。
2. 表示を確認する。アプリを完全終了して再起動する。
3. 設定タブとホームタブを確認する。
### 期待結果
- フォルダ名が設定画面に表示される。再起動後も同じ名前が表示される。
- ホームのフォルダ名も同じ。選択画面で「キャンセル」した場合は表示が変わらない。

## IT-SET-044 フォルダ付替えで旧権限を解放

- **ID**: IT-SET-044
- **観点**: 参照整合性
- **実行手段**: manual
- **理由**: 端末の URI 権限の一覧は adb での確認が必要で、自動で安定して観測できないため

### 概要
フォルダ A → B に変えた後、A への永続権限が残らない。
### 前提条件
- 2 つのフォルダ A、B。debug APK。
### 入力
- A を選択 → B を選択。
### 手順
1. A を選択する。端末の URI 権限（`adb shell dumpsys` 等）で A の付与を確認する。
2. B を選択する。再度権限を確認する。
### 期待結果
- 手順 2 の後、B のみが付与済みで、A は付与されていない。

## IT-SET-045 権限を失ったフォルダでの保存

- **ID**: IT-SET-045
- **観点**: 参照整合性
- **実行手段**: manual
- **理由**: 権限の取り消しはシステム設定側の操作が必要なため

### 概要
フォルダへのアクセスを失った状態で保存すると、フォルダ欄に MSG-047 が出る。
### 前提条件
- フォルダ選択・S3 設定を保存済み。
### 入力
- 保存し直す。
### 手順
1. 選択したフォルダを端末側で削除する（またはアプリの権限を取り消す）。
2. アプリの設定タブで任意の項目を編集して「保存」を押す。
### 期待結果
- フォルダ欄の下に MSG-047「対象フォルダを選択してください」が出て、保存されない。
- 再度フォルダを選択すると保存できる。

## IT-SET-046 実 AWS での接続テスト

- **ID**: IT-SET-046
- **観点**: API-外部サービス連携
- **実行手段**: manual
- **理由**: 実際の AWS アカウントと Cognito ID プールが必要なため

### 概要
`infra/terraform` で作成した実環境に対して、接続テストの成否が正しく出る。
### 前提条件
- terraform apply 済み。出力 4 値（リージョン・バケット・ベースフォルダ・ID プール ID）を控えている。端末はオンライン。
### 入力
- 正しい値、および ID プール ID の UUID を 1 文字変えた値。
### 手順
1. 正しい値を入力・保存し、「接続テスト」を押す。
2. ID プール ID を変えて保存し、「接続テスト」を押す。
3. `adb logcat` で ID プール ID の表示を確認する。
### 期待結果
- 手順 1 は MSG-032「接続できました」。手順 2 は MSG-033。
- ログの ID プール ID はマスクされている。S3 にオブジェクトは作られない。
