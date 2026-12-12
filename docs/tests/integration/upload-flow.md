# 結合テスト仕様書: S3 送信フロー（PhotoProcessor → S3Uploader → CognitoCredentialsProvider → S3）

- 作成日: 2026-12-06
- 対象機能: 設定・一括処理・S3 送信（`changes/20261206-settings-batch-upload/tasklist.md` T8〜T11、T13、T24）
- 入力設計書: `docs/specs/basic-design.md`（5-2 FILE-03、6-3 `photo_record`、7-1 / 7-3 セキュリティ）、`docs/specs/detailed-design.md`（1-3〜1-5、2-5、3-4、5-1-1、5-2-2、6-2、6-3）
- ケース ID 接頭辞: `IT-UPL-`

## 1. テスト方針

- 結合点: `PhotoProcessor`（記録・分類・キー・メタデータ）→ `S3Uploader`（ネットワーク確認・再試行・期限切れ更新）→ `CognitoCredentialsProvider`（キャッシュ・ゲスト ID）→ SDK の境界（`CognitoApi` と `ObjectPutter`）→ `PhotoRecordDao`（`photo_record` への結果の書き込み）。
- SDK の境界（`CognitoApi`・`ObjectPutter`）はフェイクに差し替え、AWS SDK が返す**本物の例外型**を投げさせる。S3 側（`ObjectPutter`）は `S3Exception`（error code と HTTP ステータス）や `IOException`。Cognito 側（`CognitoApi`）は SDK の例外を変換した後の `CredentialsException(transient = true / false)` と `CognitoIdentityNotFoundException`（SDK の例外型からの変換は IT-UPL-028 で確認する）。再試行の待ち時間（`sleep`）と時計（`Clock`）はテストが制御し、待たない。
- 単体テストで担保済みの範囲は再検証しない: `RetryPolicy` の計算、`UploadErrorMapper.classifyService` の表、`S3KeyBuilder` / `ObjectMetadata` の個別形式、`CognitoCredentialsProvider` / `S3Uploader` 単体の分岐。ここでは、**各部品が実際につながったとき、結果が `photo_record` に正しく残り、一括処理が続けられるか**を見る。
- 実行手段の使い分け:
  - `junit`: Robolectric + Room（インメモリ）+ DataStore（一時ファイル）+ フェイクの SDK 境界。
  - `android-instrumented`: 実物の AWS SDK クライアント（ネットワーク接続は必要だが、AWS アカウント・実リソースは不要）。
  - `manual`: 実 AWS（`infra/terraform` を apply した環境）。
- AWS 側の構成（ポリシー・信頼関係）は `aws-configuration-flow.md`。

## 2. テスト対象範囲

| 区分 | 内容 |
| --- | --- |
| 対象 | 送信するキー・メタデータ・Content-Type・本文（元ファイルのバイト列）、認証情報の取得・キャッシュ・更新・ゲスト ID の扱い、再試行（回数・待ち時間・ストリームの開き直し）、エラー分類 → `photo_record.error_code`、試行回数の累積、ログの機密性 |
| 対象外（単体で担保） | `RetryPolicy` の数式、エラーコードの表（`classifyService`）、キー・メタデータの個別ルール、Cognito 取得の分岐 |
| 対象外（別フロー） | 一括処理の開始・中断・集計（`batch-flow.md`）、AWS の IAM / S3 の構成（`aws-configuration-flow.md`） |
| 持ち越し | 実 AWS での長時間の通し（認証情報の 1 時間の期限をまたぐ実行は IT-UPL-032 で手動）、API 26 実機での SDK 動作（T1 の未確認事項） |

## 3. テスト環境方針

- junit: JUnit 5 + Robolectric + MockK。
  - 実物: `PhotoProcessor`、`S3Uploader`、`CognitoCredentialsProvider`、`S3KeyBuilder`、`ObjectMetadata`、`RetryPolicy`、`UploadErrorMapper`、`PhotoRecordDao` / `BatchRunDao`（インメモリ Room）、`SettingsRepository`（一時ファイルの DataStore）。
  - フェイク: `CognitoApi`（呼び出しの記録と応答の指定）、`ObjectPutter`（受け取ったキー・メタデータ・Content-Type・本文のバイト列・長さの記録と、試行ごとの応答の指定）、`NetworkChecker`、`PhotoSource`（`open` の回数を数える）、`Clock`（時刻とタイムゾーンを固定。進められる）、`IdGenerator`（固定）、`sleep`（待ち時間を記録して待たない）。
  - ログは `AppLogger` のシンクに集める。
- android-instrumented: エミュレータ `snapsort_api35`。インターネット接続が必要（AWS の公開エンドポイントに、存在しないプール・偽の認証情報でアクセスし、エラー応答を得る）。接続できない環境ではケースを実行しない（スキップではなく、実行環境の前提として明記する）。
- manual: debug APK、`snapsort_api35`、terraform apply 済みの環境。
- 非同期の待機: `runTest` の仮想時間。再試行の待ちは `sleep` の記録で確認する。

## 4. テストデータ方針

| データ | 内容 |
| --- | --- |
| 設定 | リージョン `ap-northeast-1`、バケット `snapsort-test`、ベースフォルダ `snapsort`、ID プール `ap-northeast-1:` + UUID（ダミー）、しきい値 0.50 |
| 写真 | 小さなバイト列（先頭に JPEG / PNG のシグネチャ）と、名前 `IMG_0001.jpg`・`日本語 写真.JPG`・100 文字を超える名前。サイズあり／サイズ不明（null）。EXIF の撮影日時あり／なし（`lastModified` で代替） |
| 分類 | `bus` 0.92、`traffic light` 0.77（スペースを含むラベル）、`unknown`（最大スコア 0.31）、`unknown`（検出なし、スコア 0） |
| 認証情報 | アクセスキー `AKIAFAKE…`、秘密鍵 `SECRET-DO-NOT-LOG`、トークン `TOKEN-DO-NOT-LOG`（ログ・記録に出ないことの確認用）、有効期限 = 現在 + 60 分（別に + 4 分、+ 6 分、なし） |
| 例外 | `S3Exception`（error code: `ExpiredToken` `InvalidAccessKeyId` `SlowDown` `AccessDenied` `NoSuchBucket` `AuthorizationHeaderMalformed` ほか、HTTP 403 / 301 / 429 / 500 / 503 / 400）、`IOException`。Cognito のフェイクは `CredentialsException(transient = true / false)`・`CognitoIdentityNotFoundException`（SDK の `TooManyRequestsException` などからの変換は IT-UPL-028） |
| 後始末 | ケースごとにインメモリ DB・DataStore ファイル・フェイクを作り直す。実時刻・実乱数に依存しない（`Random` はシード固定） |
| 個人情報・実認証情報 | 使わない。ダミー値のみ |

## 5. テストケース一覧

| ID | 観点 | 実行手段 | 内容 |
| --- | --- | --- | --- |
| IT-UPL-001 | API-外部サービス連携 | junit | 正常送信で、キー・メタデータ・Content-Type・本文が設計どおりになり、記録が UPLOADED になる |
| IT-UPL-002 | データ形式整合性 | junit | サイズ不明の写真は、バイト数を数えてから開き直して送られる。PNG の Content-Type が保たれる |
| IT-UPL-003 | データ形式整合性 | junit | unknown の写真のキー・メタデータ（最大スコア・検出なしの 0） |
| IT-UPL-004 | データ形式整合性 | junit | ラベル・ファイル名の置き換えがキーとメタデータで揃う |
| IT-UPL-005 | タイムゾーン・時刻整合性 | junit | 撮影日時の由来と、端末のタイムゾーンでの表記 |
| IT-UPL-006 | 複数機能連携 | junit | 認証情報は初回に取得され、続く写真ではキャッシュが使われる |
| IT-UPL-007 | 再処理整合性 | junit | 保存済みのゲスト ID が再利用され、`GetId` が呼ばれない |
| IT-UPL-008 | タイムゾーン・時刻整合性 | junit | 期限の 5 分前を過ぎると、次の写真の前に取り直される |
| IT-UPL-009 | 外部サービス障害 | junit | S3 が期限切れを返すと、認証情報を取り直して同じ試行内で成功する |
| IT-UPL-010 | 外部サービス障害 | junit | 期限切れが続けて返ると `CREDENTIALS_ERROR` で終わり、無限に繰り返さない |
| IT-UPL-011 | データ形式整合性 | junit | 期限切れとして扱う各コードで、認証情報の取り直しが起きる |
| IT-UPL-012 | 外部サービス障害 | junit | ゲスト ID が Cognito に無いと、ID を取り直して成功する。取り直しても無ければ失敗する |
| IT-UPL-013 | 設定値差異 | junit | ID プールを変えた直後は、古い認証情報・ゲスト ID を使わない |
| IT-UPL-014 | 外部サービス障害 | junit | Cognito の一時的なエラーが再試行され、回復すれば成功する |
| IT-UPL-015 | 外部サービス障害 | junit | Cognito の恒久的な拒否は再試行されず `CREDENTIALS_ERROR` になる |
| IT-UPL-016 | 外部サービス障害 | junit | S3 の 5xx・スロットリングが最大 4 回まで再試行され、尽きると `UPLOAD_SERVER_ERROR` |
| IT-UPL-017 | 外部サービス障害 | junit | S3 との通信エラーが再試行され、試行ごとにストリームを開き直す |
| IT-UPL-018 | 権限・認可連携 | junit | 403 は再試行せず `UPLOAD_FORBIDDEN` になる |
| IT-UPL-019 | 設定値差異 | junit | バケットなし・リージョン違いは再試行せず `UPLOAD_BUCKET_ERROR` になる |
| IT-UPL-020 | 外部サービス障害 | junit | 分類できない失敗は `UPLOAD_UNKNOWN_ERROR` で、再試行されない |
| IT-UPL-021 | 外部サービス障害 | junit | オフラインでは即座に `NETWORK_UNAVAILABLE` で失敗し、何も呼ばれない |
| IT-UPL-022 | 部分失敗 | junit | 送信直前にファイルが消えると `FILE_NOT_FOUND` で失敗する |
| IT-UPL-023 | 再処理整合性 | junit | 試行回数が実行をまたいで累積し、エラーメッセージは長さが制限され機密を含まない |
| IT-UPL-024 | 部分失敗 | junit | 再試行の待機中に取り消されると、記録は失敗にならず再送できる状態で残る |
| IT-UPL-025 | 状態遷移 | junit | 失敗の記録が次回に PENDING へ戻り、成功で UPLOADED になる |
| IT-UPL-026 | 外部サービス障害 | junit | 再試行の待ち時間が 1・2・4 秒（±20%）の順になる |
| IT-UPL-027 | 冪等性 | junit | 再送は同じキー、同名の別写真は別のキーになる |
| IT-UPL-028 | API-外部サービス連携 | android-instrumented | 実 SDK で、存在しない ID プールの `GetId` が恒久的な失敗になる |
| IT-UPL-029 | API-外部サービス連携 | android-instrumented | 実 SDK で、偽の認証情報の PutObject が期限切れ扱いになり、1 回の更新後に失敗する |
| IT-UPL-030 | 設定値差異 | android-instrumented | 実物のネットワーク判定が、接続中は接続ありを返す |
| IT-UPL-031 | API-外部サービス連携 | manual | 実 AWS で、送信されたオブジェクトとゲストの権限が設計どおりになる |
| IT-UPL-032 | タイムゾーン・時刻整合性 | manual | 認証情報の期限（約 1 時間）をまたぐ長い実行で、更新されて続く |

---

## IT-UPL-001 正常送信

- **ID**: IT-UPL-001
- **観点**: API-外部サービス連携
- **実行手段**: junit
- **理由**: -

### 概要
1 枚の写真が、分類 → キー作成 → 認証情報 → PutObject → 記録まで通る（受け入れ条件「送信」）。
### 前提条件
- 有効な設定が DataStore にある。`IMG_0001.jpg`（JPEG、サイズあり）、分類は `bus` 0.92、撮影日時 2026-12-05 10:15:30 +09:00。オンライン。
### 入力
- `PhotoProcessor.process(file, ctx)`。
### 手順
1. 処理を実行する。
2. `ObjectPutter` が受け取った内容と、`photo_record` を確認する。
### 期待結果
- 結果は `Outcome.Uploaded(isUnknown=false)`。
- リージョン・バケットは設定どおり。キーは `snapsort/bus/20261205T101530_{uid 12 文字}_IMG_0001.jpg`。Content-Type は `image/jpeg`。
- メタデータは `label=bus`、`confidence=0.9200`、`model=…`（分類器のモデル名）、`captured-at=2026-12-05T10:15:30+09:00`、`app-version`（テスト用の値）の 5 項目で、`x-amz-meta-` の接頭辞は付いていない。
- 本文のバイト列が元ファイルと完全に一致し、長さは `sizeBytes`。
- `photo_record` は UPLOADED、`label` `confidence` `captured_at` `model_name` `s3_key` が保存され、`attempt_count` 1、`error_code` と `error_message` は null。

## IT-UPL-002 サイズ不明の写真と PNG

- **ID**: IT-UPL-002
- **観点**: データ形式整合性
- **実行手段**: junit
- **理由**: -

### 概要
プロバイダがサイズを返さない（`sizeBytes = null`）写真が、正しい長さで送られる。
### 前提条件
- PNG の写真（`image/png`）。(a) サイズあり、(b) サイズ null。
### 入力
- 各条件で `process`。
### 手順
1. 実行して、`PhotoSource.open` の呼び出し回数と `ObjectPutter` の受け取りを確認する。
### 期待結果
- (a) `open` は 1 回。(b) `open` は 2 回（数える 1 回 + 送る 1 回）で、PutObject の長さと本文が実際のバイト数と一致する。
- Content-Type は `image/png`。キーの拡張子は元の名前のまま。
- 記録の `size_bytes` は、サイズ null のとき 0。

## IT-UPL-003 unknown の写真

- **ID**: IT-UPL-003
- **観点**: データ形式整合性
- **実行手段**: junit
- **理由**: -

### 概要
`unknown` のキーとメタデータ（FILE-03）。
### 前提条件
- (a) 最大スコア 0.31 の unknown、(b) 検出なし（0）の unknown。
### 入力
- 各条件で `process`。
### 手順
1. 実行して、キーとメタデータを確認する。
### 期待結果
- キーは `snapsort/unknown/…`。結果は `Outcome.Uploaded(isUnknown=true)`。
- (a) `label=unknown`、`confidence=0.3100`。(b) `confidence=0`。
- 記録の `confidence` はそれぞれ 0.31 / 0。

## IT-UPL-004 ラベルとファイル名の置き換え

- **ID**: IT-UPL-004
- **観点**: データ形式整合性
- **実行手段**: junit
- **理由**: -

### 概要
S3 のキーとメタデータ（ASCII のみ）が、置き換え後の同じ値になる。
### 前提条件
- ラベル `traffic light`。別の回は日本語のラベル。ファイル名 `日本語 写真.JPG`、100 文字を超える名前（拡張子 `.jpg`）。
### 入力
- 各条件で `process`。
### 手順
1. 実行して、キーとメタデータを確認する。
### 期待結果
- キーのフォルダとメタデータの `label` が同じ（`traffic_light`）。日本語のラベルは `_` に置き換わり、メタデータに非 ASCII 文字が含まれない。
- ファイル名の非 ASCII・スペースは `_` に置き換わる。100 文字超の名前は、拡張子を残して 100 文字に収まる。
- 記録の `s3_key` が、送ったキーと同じ。

## IT-UPL-005 撮影日時と時刻表記

- **ID**: IT-UPL-005
- **観点**: タイムゾーン・時刻整合性
- **実行手段**: junit
- **理由**: -

### 概要
撮影日時の由来（EXIF / 更新日時）と、端末のタイムゾーンでの表記が、キーとメタデータで揃う。
### 前提条件
- 時計のタイムゾーンを `Asia/Tokyo` と `UTC` に切り替える。EXIF ありの写真と、なしの写真（`lastModified` のみ）。
### 入力
- 各条件で `process`。
### 手順
1. 実行して、キーの時刻部分とメタデータの `captured-at` を確認する。
### 期待結果
- EXIF ありは EXIF の時刻、なしは `lastModified` の時刻が使われる。
- キーの `yyyyMMdd'T'HHmmss` はそのタイムゾーンの現地時刻。`captured-at` は同じ時刻に、そのオフセット（`+09:00`。UTC では `Z`）を付けた ISO 8601（秒まで）。
- 記録の `captured_at` は UTC のエポックミリ秒。

## IT-UPL-006 認証情報の取得とキャッシュ

- **ID**: IT-UPL-006
- **観点**: 複数機能連携
- **実行手段**: junit
- **理由**: -

### 概要
複数枚の送信で、Cognito への問い合わせが最小限に抑えられる。
### 前提条件
- ゲスト ID は未保存。認証情報の有効期限は取得から 60 分。
### 入力
- 3 枚を続けて `process`。
### 手順
1. 3 枚を処理する。
2. `CognitoApi` の呼び出しと DataStore を確認する。
### 期待結果
- `GetId` は 1 回、`GetCredentialsForIdentity` は 1 回。3 枚とも同じ認証情報で送られる。
- DataStore にゲスト ID が保存される。
- ログと記録に、アクセスキー・秘密鍵・トークンが含まれない。

## IT-UPL-007 ゲスト ID の再利用

- **ID**: IT-UPL-007
- **観点**: 再処理整合性
- **実行手段**: junit
- **理由**: -

### 概要
アプリを再起動した後（メモリのキャッシュなし）も、保存済みのゲスト ID が使われる。
### 前提条件
- DataStore にゲスト ID `id-1`。`CognitoCredentialsProvider` は新しく作ったもの。
### 入力
- 1 枚を `process`。
### 手順
1. 処理する。
### 期待結果
- `GetId` は呼ばれず、`GetCredentialsForIdentity` が `id-1` で 1 回呼ばれる。送信は成功する。

## IT-UPL-008 期限前の取り直し

- **ID**: IT-UPL-008
- **観点**: タイムゾーン・時刻整合性
- **実行手段**: junit
- **理由**: -

### 概要
有効期限の 5 分前を過ぎた認証情報は使われず、取り直される。
### 前提条件
- 有効期限は取得から 60 分。時計を進められる。
### 入力
- (a) 取得から 54 分後、(b) 55 分 1 秒後、(c) 有効期限のない認証情報で 2 枚。
### 手順
1. 1 枚目を処理する。時計を進めて 2 枚目を処理する。
### 期待結果
- (a) キャッシュを再利用（取得回数 1）。(b) 取り直す（取得回数 2）。
- (c) 有効期限がない認証情報は保持されず、毎回取り直される。

## IT-UPL-009 期限切れの更新

- **ID**: IT-UPL-009
- **観点**: 外部サービス障害
- **実行手段**: junit
- **理由**: -

### 概要
S3 が期限切れを返したとき、認証情報を捨てて取り直し、同じ試行内でやり直して成功する。
### 前提条件
- 1 回目の PutObject が `S3Exception(ExpiredToken, 400)`、2 回目が成功。
### 入力
- 1 枚を `process`。
### 手順
1. 処理する。
2. PutObject の回数、Cognito の呼び出し、`sleep` の記録、記録を確認する。
### 期待結果
- PutObject は 2 回。`GetCredentialsForIdentity` は 2 回（1 回目 + 取り直し）。待ち時間（`sleep`）は発生しない。
- 結果は成功で、`attempt_count` は 1（再試行の回数には数えない）、状態は UPLOADED。
- 警告ログに「credentials rejected」が出る（認証情報の値は含まない）。

## IT-UPL-010 期限切れの連続

- **ID**: IT-UPL-010
- **観点**: 外部サービス障害
- **実行手段**: junit
- **理由**: -

### 概要
取り直した認証情報も拒否されたら、それ以上繰り返さない。
### 前提条件
- PutObject が常に `ExpiredToken`。
### 入力
- 1 枚を `process`。
### 手順
1. 処理する。
### 期待結果
- PutObject は 2 回で終わり、`Outcome.Failed(CREDENTIALS_ERROR)`。`photo_record` は FAILED + `CREDENTIALS_ERROR`、`attempt_count` 1。
- 一括処理の中では、この 1 枚の失敗で次の写真に進める。

## IT-UPL-011 期限切れのコード

- **ID**: IT-UPL-011
- **観点**: データ形式整合性
- **実行手段**: junit
- **理由**: -

### 概要
`InvalidAccessKeyId`・`TokenRefreshRequired`・`RequestExpired`・`InvalidToken` も、期限切れとして更新される。
### 前提条件
- 1 回目の PutObject が各コード（HTTP 400 / 403）の `S3Exception`、2 回目は成功。
### 入力
- コードごとに `process`。
### 手順
1. 各コードで処理する。
### 期待結果
- すべてで、認証情報の取り直しが 1 回起き、成功する。`InvalidAccessKeyId` を HTTP 403 で返しても `UPLOAD_FORBIDDEN` にならない（期限切れが優先）。

## IT-UPL-012 ゲスト ID が見つからない

- **ID**: IT-UPL-012
- **観点**: 外部サービス障害
- **実行手段**: junit
- **理由**: -

### 概要
プールを作り直したなどで、保存済みのゲスト ID が無効になったとき。
### 前提条件
- DataStore にゲスト ID `old`。(a) `GetCredentialsForIdentity(old)` が `CognitoIdentityNotFoundException`、新しい ID では成功。(b) 新しい ID でも見つからない。
### 入力
- 各条件で `process`。
### 手順
1. 処理する。
### 期待結果
- (a) 古い ID が消され、`GetId` で新しい ID を取得して保存し、送信が成功する。取り直しは 1 回だけ。
- (b) `CREDENTIALS_ERROR`（再試行なし）。記録は FAILED。保存済みのゲスト ID は、取り直した新しい ID に置き換わっている（`old` ではない）。

## IT-UPL-013 ID プール変更の直後

- **ID**: IT-UPL-013
- **観点**: 設定値差異
- **実行手段**: junit
- **理由**: -

### 概要
設定の保存で ID プールが変わったら、古い認証情報・ゲスト ID が使われない。
### 前提条件
- プール A で 1 枚送信済み（キャッシュあり、ゲスト ID 保存済み）。その後、`saveS3` でプール B に変更。
### 入力
- もう 1 枚を `process`。
### 手順
1. プール B に保存する。2. 処理する。
### 期待結果
- ゲスト ID は消えており、プール B で `GetId` が呼ばれる。A のキャッシュは使われない（有効期限内でも取り直す）。
- 同じプールのまま、リージョンだけ変えた場合も、キャッシュは使われない。

## IT-UPL-014 Cognito の一時的なエラー

- **ID**: IT-UPL-014
- **観点**: 外部サービス障害
- **実行手段**: junit
- **理由**: -

### 概要
Cognito の一時的な失敗が、S3 の失敗と同じ再試行の対象になる。
### 前提条件
- `CognitoApi.getCredentials` が 1・2 回目は `CredentialsException(transient = true)`（SDK の `TooManyRequestsException`・`InternalErrorException`・通信エラーを変換した形）、3 回目は成功。
### 入力
- 1 枚を `process`。
### 手順
1. 処理する。
2. `sleep` の記録と結果を確認する。
### 期待結果
- 2 回待って（約 1 秒、約 2 秒）3 回目で成功。`attempt_count` 3、UPLOADED。
- 4 回すべて失敗すると、`CREDENTIALS_ERROR`、`attempt_count` 4（原因が分かるよう S3 のエラーにはならない）。

## IT-UPL-015 Cognito の恒久的な拒否

- **ID**: IT-UPL-015
- **観点**: 外部サービス障害
- **実行手段**: junit
- **理由**: -

### 概要
ゲスト認証が許可されていない、プールが違うなどの拒否は、再試行しない。
### 前提条件
- (a)(b) `CognitoApi.getId` が `CredentialsException(transient = false)`（SDK の `NotAuthorizedException`・`ResourceNotFoundException` を変換した形）。(c) リージョンまたは ID プールが未設定。
### 入力
- 各条件で `process`。
### 手順
1. 処理する。
### 期待結果
- 再試行なし（`sleep` の記録が空）。`CREDENTIALS_ERROR`、`attempt_count` 1。PutObject は呼ばれない。
- (c) も `CREDENTIALS_ERROR`（設定不足は一括処理の開始時に弾かれるが、ここでは単体の処理として確認）。

## IT-UPL-016 S3 のサーバー側エラー

- **ID**: IT-UPL-016
- **観点**: 外部サービス障害
- **実行手段**: junit
- **理由**: -

### 概要
5xx・スロットリング・リクエストタイムアウトが、最大 4 回まで再試行される。
### 前提条件
- PutObject が `SlowDown`（HTTP 503）、`InternalError`（500）、HTTP 429、`RequestTimeout` を返す。(a) 2 回失敗して 3 回目に成功、(b) 4 回とも失敗。
### 入力
- 各条件で `process`。
### 手順
1. 処理する。
### 期待結果
- (a) 成功、`attempt_count` 3。
- (b) `Outcome.Failed(UPLOAD_SERVER_ERROR)`、PutObject は 4 回、待ちは 3 回。記録は FAILED + `UPLOAD_SERVER_ERROR`、`attempt_count` 4。分類と `s3_key` は保存されたまま。

## IT-UPL-017 通信エラーとストリームの開き直し

- **ID**: IT-UPL-017
- **観点**: 外部サービス障害
- **実行手段**: junit
- **理由**: -

### 概要
タイムアウトや切断（`IOException`）が再試行され、試行のたびに新しいストリームで送られる。
### 前提条件
- 1 回目の PutObject が、本文の一部を読んだ後に `IOException`。2 回目が成功。
### 入力
- 1 枚を `process`。
### 手順
1. 処理する。
2. `PhotoSource.open` の回数と、成功した試行で送られた本文を確認する。
### 期待結果
- `open` は試行回数と同じ（2 回）。2 回目で送られた本文は、元ファイルと完全に一致する（途中から送られない）。
- 4 回とも失敗した場合は `UPLOAD_NETWORK_ERROR`、`attempt_count` 4。

## IT-UPL-018 権限なし（403）

- **ID**: IT-UPL-018
- **観点**: 権限・認可連携
- **実行手段**: junit
- **理由**: -

### 概要
IAM のポリシーが許可しない書き込みは、再試行しない。
### 前提条件
- PutObject が `AccessDenied`（HTTP 403）。
### 入力
- 1 枚を `process`。
### 手順
1. 処理する。
### 期待結果
- PutObject は 1 回。`UPLOAD_FORBIDDEN`、`attempt_count` 1。記録は FAILED。

## IT-UPL-019 バケット・リージョンの誤り

- **ID**: IT-UPL-019
- **観点**: 設定値差異
- **実行手段**: junit
- **理由**: -

### 概要
`NoSuchBucket`、HTTP 301、`PermanentRedirect`、`AuthorizationHeaderMalformed`（HTTP 400）、`IllegalLocationConstraintException` が、設定の誤りとして扱われる。
### 前提条件
- PutObject が各コード・ステータスを返す。
### 入力
- コードごとに `process`。
### 手順
1. 各コードで処理する。
### 期待結果
- すべて再試行なしで `UPLOAD_BUCKET_ERROR`、`attempt_count` 1。記録は FAILED。エラーメッセージにコード名が残る。

## IT-UPL-020 分類できない失敗

- **ID**: IT-UPL-020
- **観点**: 外部サービス障害
- **実行手段**: junit
- **理由**: -

### 概要
上記のどれでもない失敗は、不明なエラーとして 1 回で終わる。
### 前提条件
- PutObject が HTTP 400 の `S3Exception`（例: `EntityTooLarge`）。別の回は `IllegalArgumentException`。
### 入力
- 各条件で `process`。
### 手順
1. 処理する。
### 期待結果
- 再試行なし。`UPLOAD_UNKNOWN_ERROR`、`attempt_count` 1。次の写真の処理は続けられる。

## IT-UPL-021 オフライン

- **ID**: IT-UPL-021
- **観点**: 外部サービス障害
- **実行手段**: junit
- **理由**: -

### 概要
ネットワークがないときは、認証情報も送信も試みず、すぐに失敗にする（分類は行われる）。
### 前提条件
- `NetworkChecker` が false。
### 入力
- 1 枚を `process`。
### 手順
1. 処理する。
2. 各フェイクの呼び出しと記録を確認する。
### 期待結果
- `Cognito` も `ObjectPutter` も呼ばれず、`open` も呼ばれない。`sleep` もない。
- 結果は `Outcome.Failed(NETWORK_UNAVAILABLE)`。記録は FAILED、`attempt_count` 0。
- 分類結果・`s3_key` は保存されている（次回の再送の準備）。

## IT-UPL-022 送信直前にファイルが消えた

- **ID**: IT-UPL-022
- **観点**: 部分失敗
- **実行手段**: junit
- **理由**: -

### 概要
一覧の取得後に写真が削除された場合。
### 前提条件
- `PhotoSource.open` が `FileNotFoundException`。(a) サイズあり、(b) サイズ不明（数える段階で失敗）。
### 入力
- 各条件で `process`。
### 手順
1. 処理する。
### 期待結果
- `FILE_NOT_FOUND`。(a) の `attempt_count` は 1、(b) は 0。再試行しない。記録は FAILED。
- 例外で一括処理は止まらない。

## IT-UPL-023 試行回数の累積とメッセージ

- **ID**: IT-UPL-023
- **観点**: 再処理整合性
- **実行手段**: junit
- **理由**: -

### 概要
`attempt_count` が実行をまたいで累積し、`error_message` が長さ・機密の制約を守る。
### 前提条件
- 1 回目: 4 回失敗（`UPLOAD_SERVER_ERROR`）。例外のメッセージを 1,000 文字にし、認証情報の文字列を含まない。2 回目: 1 回で成功。
### 入力
- 実行を 2 回。
### 手順
1. 1 回目を処理し、記録を確認する。
2. 2 回目を処理し、記録を確認する。
### 期待結果
- 1 回目の後: FAILED、`attempt_count` 4、`error_message` は 500 文字以内。
- 2 回目の後: UPLOADED、`attempt_count` 5、`error_code` / `error_message` は null。
- ログと記録のどこにも `SECRET-DO-NOT-LOG`、`TOKEN-DO-NOT-LOG`、アクセスキーは出ない。

## IT-UPL-024 再試行の待機中の取り消し

- **ID**: IT-UPL-024
- **観点**: 部分失敗
- **実行手段**: junit
- **理由**: -

### 概要
待機中にコルーチンが取り消された場合、失敗として確定せず、次回に再送できる。
### 前提条件
- PutObject が 1 回目に `IOException`。`sleep` の中でコルーチンを取り消す。
### 入力
- 1 枚を `process`。
### 手順
1. 処理する。待機中に取り消す。
2. 記録を確認する。続けて、もう一度 `process` する（送信成功）。
### 期待結果
- `CancellationException` が上に伝わる（`Outcome` は返らない）。記録は FAILED にならず、分類結果と `s3_key` は保存済み。
- 2 回目は分類器を呼ばず、同じキーで送信され UPLOADED になる。

## IT-UPL-025 失敗記録の状態遷移

- **ID**: IT-UPL-025
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要
`photo_record` の状態（PENDING → FAILED → PENDING → UPLOADED）が、各エラー区分の `error_code` とともに遷移する。
### 前提条件
- エラー区分ごとに 1 枚（期限切れ連続、Cognito 恒久、5xx、通信、403、バケット、不明、オフライン、ファイルなし、デコード失敗）。
### 入力
- 各写真を `process`（失敗）→ もう一度 `process`（成功）。
### 手順
1. 失敗の後の記録を確認する。
2. 2 回目の処理を始めた直後（`upsertPending`）と終了後の記録を確認する。
### 期待結果
- 失敗後は FAILED で `error_code` が、`CREDENTIALS_ERROR` / `CREDENTIALS_ERROR` / `UPLOAD_SERVER_ERROR` / `UPLOAD_NETWORK_ERROR` / `UPLOAD_FORBIDDEN` / `UPLOAD_BUCKET_ERROR` / `UPLOAD_UNKNOWN_ERROR` / `NETWORK_UNAVAILABLE` / `FILE_NOT_FOUND` / `DECODE_ERROR`。
- 2 回目の開始時は PENDING に戻り（分類結果・キーは保持）、成功後は UPLOADED、`error_*` は null。

## IT-UPL-026 待ち時間の列

- **ID**: IT-UPL-026
- **観点**: 外部サービス障害
- **実行手段**: junit
- **理由**: -

### 概要
S3 の再試行の待ち時間が、1 秒・2 秒・4 秒を基準に、0.8〜1.2 倍の揺らぎで並ぶ。
### 前提条件
- 乱数をシード固定。PutObject が 4 回とも `SlowDown`。
### 入力
- 1 枚を `process`。
### 手順
1. 処理して、`sleep` に渡された時間を集める。
### 期待結果
- 3 回の待ちが、[0.8, 1.2] 秒、[1.6, 2.4] 秒、[3.2, 4.8] 秒の範囲に入る。4 回目の失敗の後は待たない。

## IT-UPL-027 再送のキー

- **ID**: IT-UPL-027
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要
同じ写真の再送は同じキー（同じオブジェクトの上書き）、別の写真は同名でも別のキー。
### 前提条件
- `IdGenerator` が呼び出しごとに異なる UUID を返す。(a) 1 回目に送信失敗した写真の再送。(b) 同じ名前 `IMG_0001.jpg` で別のフォルダ位置にある 2 枚。
### 入力
- 各条件で `process`。
### 手順
1. (a) 2 回処理して、PutObject のキーを比べる。
2. (b) 2 枚を処理して、キーを比べる。
### 期待結果
- (a) 2 回のキーが一致する（再送で uid を作り直さない）。
- (b) キーの uid 部分が異なり、互いを上書きしない。

## IT-UPL-028 実 SDK での Cognito 失敗

- **ID**: IT-UPL-028
- **観点**: API-外部サービス連携
- **実行手段**: android-instrumented
- **理由**: -

### 概要
実物の `SdkCognitoApi` が、存在しない ID プールへの `GetId` を、恒久的な失敗として返す（T1 の確認の自動化。署名なしの呼び出しも確認）。
### 前提条件
- インターネットに接続できるエミュレータ。実在しない ID プール `ap-northeast-1:` + 0 埋めの UUID。
### 入力
- `SdkCognitoApi.getId` を直接、および `CognitoCredentialsProvider` + `S3Uploader`（`ObjectPutter` はフェイク）経由で呼ぶ。
### 手順
1. 実物の `SdkCognitoApi` で `getId` を呼ぶ。
2. `S3Uploader` 経由で送信を試みる。
### 期待結果
- `CredentialsException` になり、`transient` は false。認証情報プロバイダーが署名のために呼ばれない（未署名の呼び出し）。
- `S3Uploader` は再試行せず `CREDENTIALS_ERROR`。例外メッセージに ID プールの全文が含まれない（または、含む場合はログではマスクされる）。

## IT-UPL-029 実 SDK での S3 失敗

- **ID**: IT-UPL-029
- **観点**: API-外部サービス連携
- **実行手段**: android-instrumented
- **理由**: -

### 概要
実物の `SdkObjectPutter` と SDK の例外が、実際に `UploadErrorMapper` で期限切れと分類され、更新 1 回の後に失敗する。
### 前提条件
- インターネットに接続できるエミュレータ。`CognitoApi` はフェイク（偽のアクセスキー・秘密鍵・トークン、有効期限 60 分）。バケット名はランダムな文字列（実在しない）。
### 入力
- 小さな JPEG を 1 枚。
### 手順
1. `S3ClientFactory` + `SdkObjectPutter` を使う `S3Uploader` で送信する。
2. 例外の分類、フェイクの呼び出し回数、所要時間を確認する。
### 期待結果
- S3 が `InvalidAccessKeyId`（HTTP 403）などで拒否する。期限切れとして扱われ、認証情報が 1 回取り直され、2 回目の拒否で `CREDENTIALS_ERROR`。
- SDK 自身の再試行は動かない（フェイクの取得回数と、S3 への呼び出し回数が `S3Uploader` の制御どおり）。10 秒の接続タイムアウトを超える待ちが起きない。

## IT-UPL-030 実物のネットワーク判定

- **ID**: IT-UPL-030
- **観点**: 設定値差異
- **実行手段**: android-instrumented
- **理由**: -

### 概要
`AndroidNetworkChecker` が実物の `ConnectivityManager` と連動する。
### 前提条件
- `ACCESS_NETWORK_STATE` 権限あり。エミュレータはオンライン。
### 入力
- `isConnected()`。
### 手順
1. オンラインで呼ぶ。
2. `adb shell svc wifi disable` / `svc data disable` でオフラインにして呼び、最後に元へ戻す。
### 期待結果
- オンラインで true、オフラインで false。後始末で元の接続状態に戻る。

## IT-UPL-031 実 AWS での送信結果と権限

- **ID**: IT-UPL-031
- **観点**: API-外部サービス連携
- **実行手段**: manual
- **理由**: 実際の AWS アカウントと、`terraform apply` 済みのリソースが必要なため

### 概要
実環境で、オブジェクトの内容・暗号化・メタデータ、およびゲスト権限の範囲が設計どおりである（T24 の再現手順）。
### 前提条件
- terraform apply 済み。設定を保存済み。テスト画像 3 枚（`bus.jpg`、`zidane.jpg`、小さな PNG）。AWS CLI で確認できる自分のアカウント。
### 入力
- 「処理を開始」。
### 手順
1. 一括処理を実行する。
2. `aws s3api list-objects-v2` と `head-object` で、キー・暗号化・メタデータ・Content-Type を確認する。
3. ゲストの一時認証情報（テスト用に取得）で、範囲外の PutObject と GET・LIST・DELETE を試す（`aws s3api`）。
4. もう一度「処理を開始」を押す。
### 期待結果
- 3 オブジェクトが `snapsort/{label}/…` にあり、SSE-S3（AES256）で暗号化され、Content-Type が元の MIME、メタデータに `label` `confidence` `model` `captured-at` `app-version` がある。本文が元ファイルと一致する。
- 範囲外の PUT と、GET・LIST・DELETE は AccessDenied。
- 手順 4 は「未処理の写真はありませんでした」で、送信が増えない。

## IT-UPL-032 認証情報の期限をまたぐ実行

- **ID**: IT-UPL-032
- **観点**: タイムゾーン・時刻整合性
- **実行手段**: manual
- **理由**: 認証情報の期限（約 1 時間）を実時間でまたぐ必要があり、自動実行に向かないため

### 概要
長時間の実行で、期限前に認証情報が更新され、失敗なく続く。
### 前提条件
- terraform apply 済み。1 時間以上かかる枚数（または送信間隔を空ける調整）のフォルダ。ログを `adb logcat` で確認できる。
### 入力
- 「処理を開始」。
### 手順
1. 一括処理を開始し、1 時間以上継続させる。
2. ログで認証情報の取得（`GetCredentialsForIdentity`）の時刻を確認する。
### 期待結果
- 取得から約 55 分後（期限の 5 分前）に取り直しが行われ、`CREDENTIALS_ERROR` の失敗が 0 件。
- 全件が送信され、完了表示が出る。ログに認証情報の値が出ない。
