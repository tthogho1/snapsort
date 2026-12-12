# 結合テスト仕様書: AWS 構成フロー（infra/terraform: S3 バケット ⇔ Cognito ID プール ⇔ IAM ロール）

- 作成日: 2026-12-06
- 対象機能: 設定・一括処理・S3 送信（`changes/20261206-settings-batch-upload/tasklist.md` T23）
- 入力設計書: `docs/specs/basic-design.md`（7-3 セキュリティ、9 構築手順）、`docs/specs/detailed-design.md`（6-2 Cognito / S3 の外部 IF、2-5 キー、5-1-2 入力チェック）
- ケース ID 接頭辞: `IT-AWS-`

## 1. テスト方針

- 結合点: Terraform の入力変数（`aws_region` / `bucket_name` / `base_prefix` / `expiration_days` / `budget_email` / `budget_limit_usd` / `force_destroy`）→ リソース間の参照（バケット ⇔ IAM ポリシーの ARN、ID プール ⇔ 信頼ポリシーの `aud`、ロール ⇔ ID プールの割り当て）→ 出力（アプリの設定画面に入れる 4 値）。
- **「ゲストの権限は、`{base_prefix}/` 配下への PutObject だけ」「バケットは公開されない」「信頼関係は未認証ゲストと自分の ID プールに限られる」**という、アプリの前提（基本設計 7-3）が構成に反映されているかを確認する。
- 実行手段は `terraform-test`（`terraform test`、AWS プロバイダをモックした `plan` 実行。AWS の認証情報は不要）。
  - モックでは、`aws_iam_policy_document` が返す JSON が固定になる。**生成された JSON の中身は検証できない**ため、データソースの引数（`statement` の `actions` / `resources` / `condition` / `principals`）と、ローカル値（`local.upload_arn`）を検証する。
  - 実際の AWS での挙動（IAM が評価した結果）は `manual`（IT-AWS-021、022）で、`terraform apply` 後に確認する。apply は利用者が行う。
- 既存の `infra/terraform/tests/config.tftest.hcl` は 7 つの `run`（`defaults`、`optional_budget_and_expiry`、`rejects_wildcard_prefix`、`rejects_dotdot_prefix`、`allows_nested_prefix`、`rejects_bad_bucket`、`rejects_bad_region`）を持つ。本仕様書は、これらを含みつつ、不足している観点（信頼条件、バケットポリシー、暗号化・所有権、予算の詳細、変数検証の境界、出力）を追加する。各ケースに「既存」「追加」を記す。
- アプリ側の入力チェック（`SettingsValidator`）との差は、Terraform 側が `*`（IAM ではワイルドカード）を拒否する点だけ。これは意図した差であり、IT-AWS-015 で確認する。

## 2. テスト対象範囲

| 区分 | 内容 |
| --- | --- |
| 対象 | ゲスト用の IAM ポリシーの範囲、ロールの信頼ポリシーの条件、ID プールの設定（ゲスト許可・クラシックフロー無効）とロールの割り当て、バケットの公開遮断・所有者強制・暗号化・HTTP 拒否ポリシー、ライフサイクル（複数パートの掃除・任意の期限）、任意の費用アラート、入力変数の検証、出力 |
| 対象外 | AWS 側での実際の権限評価、`terraform apply` の成否、Cognito の発行する認証情報の内容、アプリの送信処理（`upload-flow.md`） |
| 持ち越し | 実環境での権限の確認（manual、IT-AWS-021）、`terraform apply` を 2 回行った差分なしの確認（manual、IT-AWS-022） |

## 3. テスト環境方針

- ツール: Terraform（`required_version` は `versions.tf` に従う）。AWS プロバイダ 6.x。`infra/terraform` で `terraform init -backend=false` の後に `terraform test` を実行する。ネットワーク・AWS の認証情報は不要（プロバイダはモック）。
- モックの設定は既存の `tests/config.tftest.hcl` に従う（`mock_provider "aws"`、`override_during = plan`、`aws_partition` = `aws`、`aws_iam_policy_document` の `json` に有効な JSON、`aws_s3_bucket` の `id` / `arn`）。
- 共通の入力: `bucket_name = "snapsort-test"`。各ケースで必要な変数だけを上書きする。
- ケースは `run` ブロック（`command = plan`）で表現し、期待は `assert` または `expect_failures` で書く。
- 実行の再現性: ファイル・状態を作らない（`plan` のみ）。`terraform.tfstate` や `terraform.tfvars` に影響されないよう、`terraform test` が使う変数はテストファイルの `variables` で固定する。
- manual: 利用者自身の AWS アカウント、`terraform apply` 済みの環境（検証用リージョン `ap-northeast-1`）。確認後に `terraform destroy`（`force_destroy = true` のテスト用バケットのみ）で片付ける。

## 4. テストデータ方針

| データ | 内容 |
| --- | --- |
| 既定の入力 | `bucket_name = snapsort-test`、`aws_region = ap-northeast-1`、`base_prefix = snapsort`、`expiration_days = 0`、`budget_email = ""`、`budget_limit_usd = 5`、`force_destroy = false` |
| 任意機能を有効にする入力 | `budget_email = alerts@example.com`、`expiration_days = 365`、`budget_limit_usd = 20`、`force_destroy = true` |
| 入力エラー値（`base_prefix`） | `snap*`、`a/../b`、`/snapsort`、`snapsort/`、`a//b`、空文字、201 文字、`日本語` |
| 入力エラー値（`bucket_name`） | `Snap_Sort`、`ab`、64 文字、`a..b`、`-abc`、`abc-`、`192.168.0.1`（アプリ側は拒否。Terraform 側の現状の扱いも記録する） |
| 入力エラー値（`aws_region`） | `tokyo`、`AP-NORTHEAST-1`、`ap-northeast`、空文字 |
| 入力エラー値（`expiration_days`） | `-1`、`1.5` |
| 有効な境界値 | `base_prefix` = `team-a/photos`、`a`、200 文字、`A-Z a-z 0-9 ! _ . ' ( ) / -` の全種を含む値。`bucket_name` = `abc`、63 文字、`my.photos-1`。`aws_region` = `us-east-1`、`ap-southeast-2`、`us-gov-west-1`。`expiration_days` = 0、1 |
| 個人情報・実メール | 使わない（`example.com` のダミー） |

## 5. テストケース一覧

| ID | 観点 | 実行手段 | 内容 | 既存 / 追加 |
| --- | --- | --- | --- | --- |
| IT-AWS-001 | 設定値差異 | terraform-test | ID プールがゲストを許可し、クラシックフローを無効にしている | 既存（`defaults`） |
| IT-AWS-002 | 権限・認可連携 | terraform-test | ゲスト用ポリシーは `s3:PutObject` だけを許可する | 既存（`defaults`） |
| IT-AWS-003 | 権限・認可連携 | terraform-test | ゲスト用ポリシーの対象が `{bucket}/{base_prefix}/*` だけで、バケット全体を含まない | 既存 + 追加 |
| IT-AWS-004 | 権限・認可連携 | terraform-test | ベースフォルダを変えると、ポリシーの対象が同じ値に追従する（入れ子を含む） | 既存（`allows_nested_prefix`）+ 追加 |
| IT-AWS-005 | 権限・認可連携 | terraform-test | 信頼ポリシーの主体と操作が Cognito ID の Web ID 連携に限られる | 追加 |
| IT-AWS-006 | 権限・認可連携 | terraform-test | 信頼ポリシーの条件が、自分の ID プールかつ未認証ゲストに限られる | 追加 |
| IT-AWS-007 | 権限・認可連携 | terraform-test | ロールの割り当ては未認証ロールだけで、認証済みロールがない | 追加 |
| IT-AWS-008 | セキュリティヘッダ・CORS | terraform-test | バケットの公開アクセスがすべて遮断されている | 既存（`defaults`） |
| IT-AWS-009 | 設定値差異 | terraform-test | 所有者強制（ACL 無効）と SSE-S3 暗号化が設定されている | 追加 |
| IT-AWS-010 | セキュリティヘッダ・CORS | terraform-test | バケットポリシーが HTTP（非 TLS）を拒否し、公開遮断の後に作られる | 追加 |
| IT-AWS-011 | 設定値差異 | terraform-test | 既定では、未完了のマルチパートを掃除するルールだけがある | 既存（`defaults`）+ 追加 |
| IT-AWS-012 | 設定値差異 | terraform-test | 期限の指定で、ベースフォルダ限定の削除ルールが加わる | 既存（`optional_budget_and_expiry`）+ 追加 |
| IT-AWS-013 | 設定値差異 | terraform-test | 費用アラートは、メールが空なら作られず、あれば 2 つの通知付きで作られる | 既存 + 追加 |
| IT-AWS-014 | バリデーションエラー伝播 | terraform-test | 期限の日数の検証（負数・小数の拒否、0 と 1 の許可） | 追加 |
| IT-AWS-015 | バリデーションエラー伝播 | terraform-test | ベースフォルダの検証（アプリの規則との差は `*` だけ） | 既存（`rejects_wildcard_prefix`、`rejects_dotdot_prefix`、`allows_nested_prefix`）+ 追加 |
| IT-AWS-016 | バリデーションエラー伝播 | terraform-test | バケット名の検証 | 既存（`rejects_bad_bucket`）+ 追加 |
| IT-AWS-017 | バリデーションエラー伝播 | terraform-test | リージョンの検証 | 既存（`rejects_bad_region`）+ 追加 |
| IT-AWS-018 | データ形式整合性 | terraform-test | 出力の 4 値が入力・リソースと一致し、アプリの入力欄にそのまま入る形になる | 追加 |
| IT-AWS-019 | 設定値差異 | terraform-test | `force_destroy` は既定で false で、指定したときだけ true になる | 追加 |
| IT-AWS-020 | 権限・認可連携 | terraform-test | ベースフォルダの変更が、信頼ポリシーの条件を変えない | 追加 |
| IT-AWS-021 | 権限・認可連携 | manual | 実環境で、ゲストの権限が PutObject（配下）だけである | - |
| IT-AWS-022 | 冪等性 | manual | `terraform apply` の後の `plan` が差分なしで、再実行しても壊れない | - |

---

## IT-AWS-001 ゲスト許可とクラシックフロー無効

- **ID**: IT-AWS-001
- **観点**: 設定値差異
- **実行手段**: terraform-test
- **理由**: -

### 概要
アプリは Enhanced フロー（`GetId` → `GetCredentialsForIdentity`）だけを使うため、未認証ゲストを許可し、クラシックフローは無効にする。
### 前提条件
- 既定の入力（`bucket_name` のみ指定）。
### 入力
- なし（既定値）。
### 手順
1. `run`（`command = plan`）で ID プールのリソースを評価する。
### 期待結果
- `allow_unauthenticated_identities` が true、`allow_classic_flow` が false。
- ID プールは 1 つだけ作られる。

## IT-AWS-002 ゲスト用ポリシーの操作

- **ID**: IT-AWS-002
- **観点**: 権限・認可連携
- **実行手段**: terraform-test
- **理由**: -

### 概要
ゲストに許可する操作が `s3:PutObject` だけである（読み取り・一覧・削除・ACL 変更なし）。
### 前提条件
- 既定の入力。
### 入力
- なし。
### 手順
1. `guest_upload` ポリシードキュメントのステートメントを評価する。
### 期待結果
- ステートメントは 1 つで、`effect` が Allow、`actions` が `{s3:PutObject}` と完全に一致する（ワイルドカード・他の操作を含まない）。
- ロールへ付くインラインポリシーが 1 つだけ（`guest_upload`）で、管理ポリシーの添付がない。

## IT-AWS-003 ゲスト用ポリシーの対象

- **ID**: IT-AWS-003
- **観点**: 権限・認可連携
- **実行手段**: terraform-test
- **理由**: -

### 概要
書き込み先が、ベースフォルダ配下だけに限られる。
### 前提条件
- 既定の入力。
### 入力
- なし。
### 手順
1. `local.upload_arn` とポリシーの `resources` を評価する。
### 期待結果
- `local.upload_arn` が `arn:aws:s3:::snapsort-test/snapsort/*`。
- ポリシーの `resources` はこの 1 つだけで、バケット自体の ARN（`arn:aws:s3:::snapsort-test`）や `…/*` 全体を含まない。
- パーティション（`aws` 以外の例: `aws-us-gov`）をモックで切り替えると、ARN の接頭辞も追従する。

## IT-AWS-004 ベースフォルダへの追従

- **ID**: IT-AWS-004
- **観点**: 権限・認可連携
- **実行手段**: terraform-test
- **理由**: -

### 概要
ベースフォルダを変えたとき、ポリシーの対象とロールの説明、期限ルールの接頭辞が同じ値になる（アプリが書くキーの先頭と一致する）。
### 前提条件
- `base_prefix = team-a/photos`、`expiration_days = 30`。
### 入力
- 上記。
### 手順
1. `plan` を評価する。
### 期待結果
- `local.upload_arn` が `arn:aws:s3:::snapsort-test/team-a/photos/*`。
- ロールの説明に `team-a/photos/` が含まれる。期限ルールの接頭辞が `team-a/photos/`。
- 出力 `base_prefix` が `team-a/photos`（アプリの「ベースフォルダ」と同じ値）。

## IT-AWS-005 信頼ポリシーの主体と操作

- **ID**: IT-AWS-005
- **観点**: 権限・認可連携
- **実行手段**: terraform-test
- **理由**: -

### 概要
ロールを引き受けられるのは、Cognito ID の Web ID 連携だけ。
### 前提条件
- 既定の入力。
### 入力
- なし。
### 手順
1. `guest_trust` ポリシードキュメントを評価する。
### 期待結果
- ステートメントは 1 つで、`effect` が Allow、`actions` が `{sts:AssumeRoleWithWebIdentity}`。
- `principals` は種別 `Federated`、識別子 `cognito-identity.amazonaws.com` の 1 つだけ（`*` や AWS アカウントを含まない）。

## IT-AWS-006 信頼ポリシーの条件

- **ID**: IT-AWS-006
- **観点**: 権限・認可連携
- **実行手段**: terraform-test
- **理由**: -

### 概要
他の ID プール・認証済みユーザーが、ゲストのロールを引き受けられない。
### 前提条件
- 既定の入力（ID プールの ID はモックの値）。
### 入力
- なし。
### 手順
1. 信頼ポリシーの `condition` を評価する。
### 期待結果
- 条件は 2 つ。`StringEquals` / `cognito-identity.amazonaws.com:aud` / 値が ID プールの ID（`aws_cognito_identity_pool.guest.id`）の 1 つだけ。
- `ForAnyValue:StringLike` / `cognito-identity.amazonaws.com:amr` / 値 `unauthenticated` の 1 つだけ。`authenticated` を含まない。

## IT-AWS-007 ロールの割り当て

- **ID**: IT-AWS-007
- **観点**: 権限・認可連携
- **実行手段**: terraform-test
- **理由**: -

### 概要
ゲスト（未認証）にだけロールが割り当てられる。
### 前提条件
- 既定の入力。
### 入力
- なし。
### 手順
1. `aws_cognito_identity_pool_roles_attachment` を評価する。
### 期待結果
- `identity_pool_id` が ID プールの ID。`roles` のキーは `unauthenticated` だけで、値がゲスト用ロールの ARN。`authenticated` のキーがなく、`role_mapping`（ルールによるロール選択）もない。

## IT-AWS-008 公開アクセスの遮断

- **ID**: IT-AWS-008
- **観点**: セキュリティヘッダ・CORS
- **実行手段**: terraform-test
- **理由**: -

### 概要
撮影した写真が、公開されない。
### 前提条件
- 既定の入力。
### 入力
- なし。
### 手順
1. `aws_s3_bucket_public_access_block` を評価する。
### 期待結果
- `block_public_acls`、`block_public_policy`、`ignore_public_acls`、`restrict_public_buckets` がすべて true。対象はこの構成のバケット。
- 任意機能（期限・予算）を有効にしても変わらない。

## IT-AWS-009 所有者強制と暗号化

- **ID**: IT-AWS-009
- **観点**: 設定値差異
- **実行手段**: terraform-test
- **理由**: -

### 概要
ACL を使わず、保存時の暗号化（SSE-S3）が有効。アプリが SSE の指定なしで送っても、バケットの既定で暗号化される。
### 前提条件
- 既定の入力。
### 入力
- なし。
### 手順
1. `aws_s3_bucket_ownership_controls` と `aws_s3_bucket_server_side_encryption_configuration` を評価する。
### 期待結果
- `object_ownership` が `BucketOwnerEnforced`。
- 暗号化ルールが 1 つで、`sse_algorithm` が `AES256`（KMS ではない）。

## IT-AWS-010 HTTP の拒否

- **ID**: IT-AWS-010
- **観点**: セキュリティヘッダ・CORS
- **実行手段**: terraform-test
- **理由**: -

### 概要
HTTPS 以外の通信が拒否され、バケットポリシーは公開遮断の後に作られる（途中で「公開」と判定されない）。
### 前提条件
- 既定の入力。
### 入力
- なし。
### 手順
1. `bucket` ポリシードキュメントと `aws_s3_bucket_policy` の依存関係を評価する。
### 期待結果
- ステートメント `DenyInsecureTransport`: `effect` が Deny、`actions` が `{s3:*}`、`principals` が `*`、`resources` がバケット ARN とその配下（`/*`）の 2 つ、条件が `Bool` / `aws:SecureTransport` / `false`。
- `aws_s3_bucket_policy` が公開アクセスの遮断に依存する（`depends_on`）。
- バケットポリシーにゲストへの Allow がない（許可は IAM ロール側だけ）。

## IT-AWS-011 既定のライフサイクル

- **ID**: IT-AWS-011
- **観点**: 設定値差異
- **実行手段**: terraform-test
- **理由**: -

### 概要
既定では写真を自動削除せず、未完了のマルチパートだけを掃除する。
### 前提条件
- 既定の入力（`expiration_days = 0`）。
### 入力
- なし。
### 手順
1. `aws_s3_bucket_lifecycle_configuration` を評価する。
### 期待結果
- ルールは 1 つ（`abort-incomplete-multipart`）。`status` が Enabled、フィルタは全体、`days_after_initiation` が 1。
- 写真を削除する `expiration` ルールがない。

## IT-AWS-012 任意の期限ルール

- **ID**: IT-AWS-012
- **観点**: 設定値差異
- **実行手段**: terraform-test
- **理由**: -

### 概要
`expiration_days` を指定したときだけ、ベースフォルダ配下の削除ルールが加わる。
### 前提条件
- `expiration_days = 365`（別の回は 1）。
### 入力
- 上記。
### 手順
1. `plan` を評価する。
### 期待結果
- ルールが 2 つ。追加の `expire-photos` は Enabled、フィルタの接頭辞が `snapsort/`、`expiration.days` が指定値（365 / 1）。
- マルチパートの掃除ルールも残る。

## IT-AWS-013 任意の費用アラート

- **ID**: IT-AWS-013
- **観点**: 設定値差異
- **実行手段**: terraform-test
- **理由**: -

### 概要
メールを指定したときだけ月次予算が作られ、通知の条件が設計どおりである。
### 前提条件
- (a) 既定（メール空）、(b) `budget_email = alerts@example.com`、(c) (b) に `budget_limit_usd = 20`。
### 入力
- 各条件。
### 手順
1. 各条件で `plan` を評価する。
### 期待結果
- (a) 予算は 0 件。
- (b) 1 件。`budget_type` が COST、`time_unit` が MONTHLY、`limit_unit` が USD、`limit_amount` が `5`。通知は 2 つ: 実績 80%（`GREATER_THAN` / `PERCENTAGE` / `ACTUAL`）、予測 100%（`GREATER_THAN` / `PERCENTAGE` / `FORECASTED`）。どちらも宛先は指定したメール 1 件。
- (c) `limit_amount` が `20`。

## IT-AWS-014 期限の日数の検証

- **ID**: IT-AWS-014
- **観点**: バリデーションエラー伝播
- **実行手段**: terraform-test
- **理由**: -

### 概要
不正な日数が、`plan` の時点で変数の検証エラーになる。
### 前提条件
- 既定の入力。
### 入力
- `expiration_days` = -1、1.5。許可される値: 0、1。
### 手順
1. 各値で `run` を実行する（不正値は `expect_failures = [var.expiration_days]`）。
### 期待結果
- -1 と 1.5 は変数の検証エラーで失敗する（エラーメッセージに「0 or more / whole number」の趣旨）。
- 0 と 1 は成功する。

## IT-AWS-015 ベースフォルダの検証

- **ID**: IT-AWS-015
- **観点**: バリデーションエラー伝播
- **実行手段**: terraform-test
- **理由**: -

### 概要
IAM の対象範囲を広げうる値（`*`）と、キーとして不正な値を拒否する。アプリの入力チェックとの差は `*` だけ。
### 前提条件
- 既定の入力。
### 入力
- 拒否: `snap*`、`a/../b`、`/snapsort`、`snapsort/`、`a//b`、空文字、201 文字、`日本語`。許可: `team-a/photos`、`a`、200 文字、使える記号をすべて含む値（`*` を除く）。
### 手順
1. 各値で `run` を実行する（拒否は `expect_failures = [var.base_prefix]`）。
### 期待結果
- 拒否の値はすべて変数の検証エラーで失敗する。許可の値は成功し、`local.upload_arn` がその値で組み立てられる。
- `..` は「区間が `..`」のときだけ拒否する（`a..b` は許可）。
- アプリ（`SettingsValidator`）が `*` を許可していることが、README に書かれている（Terraform のほうが厳しい）。

## IT-AWS-016 バケット名の検証

- **ID**: IT-AWS-016
- **観点**: バリデーションエラー伝播
- **実行手段**: terraform-test
- **理由**: -

### 概要
アプリの設定画面と同じ規則で、バケット名を検証する。
### 前提条件
- 既定の入力。
### 入力
- 拒否: `Snap_Sort`、`ab`、64 文字、`a..b`、`-abc`、`abc-`、空文字。許可: `abc`、63 文字、`my.photos-1`。IP アドレス形式（`192.168.0.1`）は、アプリは拒否する。Terraform 側は現状の結果を記録する（差があれば課題として報告する）。
### 手順
1. 各値で `run` を実行する（拒否は `expect_failures = [var.bucket_name]`）。
### 期待結果
- 拒否の値はすべて変数の検証エラー。許可の値は成功する。
- IP アドレス形式の結果を、仕様書の「差異」として記録する。

## IT-AWS-017 リージョンの検証

- **ID**: IT-AWS-017
- **観点**: バリデーションエラー伝播
- **実行手段**: terraform-test
- **理由**: -

### 概要
アプリのリージョン形式（`[a-z]{2}(-[a-z]+)+-\d`）と同じ値だけを受け付ける。
### 前提条件
- 既定の入力。
### 入力
- 拒否: `tokyo`、`AP-NORTHEAST-1`、`ap-northeast`、空文字。許可: `us-east-1`、`ap-southeast-2`、`us-gov-west-1`。
### 手順
1. 各値で `run` を実行する（拒否は `expect_failures = [var.aws_region]`）。
### 期待結果
- 拒否の値は変数の検証エラー。許可の値は成功する。

## IT-AWS-018 出力と設定画面の対応

- **ID**: IT-AWS-018
- **観点**: データ形式整合性
- **実行手段**: terraform-test
- **理由**: -

### 概要
`terraform output` の 4 値が、アプリの設定画面の 4 つの入力欄にそのまま入れられる。
### 前提条件
- `aws_region = us-east-1`、`bucket_name = snapsort-test`、`base_prefix = team-a/photos`。モックの ID プールの ID を、`us-east-1:` + UUID 形式にする。
### 入力
- 上記。
### 手順
1. `plan` を評価し、出力を確認する。
### 期待結果
- `aws_region`、`bucket`、`base_prefix` が入力・バケットの ID と一致する。`identity_pool_id` が ID プールの ID と一致する。`guest_role_arn` がロールの ARN と一致する。
- 4 値は、アプリの検証規則（リージョン形式、バケット名、ベースフォルダ、ID プール `{リージョン}:{UUID}` でリージョンが一致）を満たす。

## IT-AWS-019 force_destroy の既定

- **ID**: IT-AWS-019
- **観点**: 設定値差異
- **実行手段**: terraform-test
- **理由**: -

### 概要
写真が入ったバケットを、誤って `destroy` で消せないようにしている。
### 前提条件
- (a) 既定、(b) `force_destroy = true`。
### 入力
- 各条件。
### 手順
1. `plan` を評価する。
### 期待結果
- (a) バケットの `force_destroy` が false。(b) true。

## IT-AWS-020 ベースフォルダと信頼ポリシーの独立

- **ID**: IT-AWS-020
- **観点**: 権限・認可連携
- **実行手段**: terraform-test
- **理由**: -

### 概要
ベースフォルダの変更で、誰がロールを引き受けられるかが変わらない。
### 前提条件
- (a) 既定、(b) `base_prefix = team-a/photos`。
### 入力
- 各条件。
### 手順
1. 各条件で、信頼ポリシーの `principals`・`condition` を評価する。
### 期待結果
- (a)(b) で主体・条件が同じ（IT-AWS-005、006 の期待のまま）。ポリシーの `resources` だけが異なる。

## IT-AWS-021 実環境でのゲスト権限

- **ID**: IT-AWS-021
- **観点**: 権限・認可連携
- **実行手段**: manual
- **理由**: IAM の権限評価は実際の AWS でしか確認できず、`terraform apply` は利用者が行うため

### 概要
実環境で、ゲストの認証情報が PutObject（ベースフォルダ配下）だけを許可され、バケットが公開されていない（T23 の確認の再現手順）。
### 前提条件
- terraform apply 済み（検証用アカウント）。AWS CLI。テスト用の小さなファイル。
### 入力
- ゲストの一時認証情報（`aws cognito-identity get-id` → `get-credentials-for-identity`）。
### 手順
1. ゲストの認証情報で `snapsort/test/x.txt` へ PutObject する。
2. 同じ認証情報で、`other/x.txt` への PutObject、`snapsort/test/x.txt` の GetObject、`list-objects-v2`、DeleteObject を試す。
3. 認証情報なしで、オブジェクトの URL へ HTTP / HTTPS でアクセスする。
4. 利用者の通常の認証情報で、手順 1 のオブジェクトの暗号化を確認し、削除する。
### 期待結果
- 手順 1 は成功し、SSE-S3 で保存される。手順 2 はすべて AccessDenied。
- 手順 3 は AccessDenied（HTTP は拒否または転送なし）。
- 確認後、テスト用オブジェクトは残らない。

## IT-AWS-022 apply の冪等性

- **ID**: IT-AWS-022
- **観点**: 冪等性
- **実行手段**: manual
- **理由**: `terraform apply` と、その後の差分確認に実 AWS が必要なため

### 概要
`apply` の直後の `plan` が差分なしで、再度 `apply` しても壊れない。任意機能の切り替えが差分として現れる。
### 前提条件
- 検証用アカウント。`terraform.tfvars` に 4 つの値。
### 入力
- `terraform apply` → `terraform plan` → `expiration_days` と `budget_email` を追加して `plan`。
### 手順
1. `apply` する。
2. `plan` を実行する。
3. `expiration_days = 30` と `budget_email` を設定して `plan` する。
4. 検証用環境なら `destroy`（`force_destroy = true` で）で片付ける。
### 期待結果
- 手順 2 は「No changes」。手順 3 は、ライフサイクルの期限ルールと予算の追加だけが差分になる（バケット・ID プール・ロールの作り直しがない）。
- 手順 4 でリソースが残らない。
