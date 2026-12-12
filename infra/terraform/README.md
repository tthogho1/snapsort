# snapsort の AWS 構成（Terraform）

アプリが写真を送る先の AWS リソースを作ります（basic-design 7-3、detailed-design の外部インターフェース「Cognito」「S3」）。

| リソース | 内容 |
| --- | --- |
| S3 バケット | 非公開（Block Public Access をすべて ON）、ACL 無効（所有者の強制）、SSE-S3 で暗号化、HTTP（非 TLS）のリクエストを拒否 |
| ライフサイクル | 途中で止まったマルチパートアップロードを 1 日で削除。`expiration_days` を指定すると、`{base_prefix}/` 以下の写真をその日数で削除 |
| Cognito ID プール | ゲストアクセス（未認証 ID）を有効、クラシックフローは無効 |
| IAM ロール `snapsort-guest-role` | ゲストに渡すロール。`s3:PutObject` を `{bucket}/{base_prefix}/*` にだけ許可（読み取り・一覧・削除はできない） |
| AWS Budgets（任意） | `budget_email` を指定したときだけ、月額の費用アラートを作る（実績 80% 超・予測 100% 超でメール） |

## 前提

- Terraform 1.6 以上
- リソースを作れる権限を持つ AWS の認証情報（例: `aws configure` や `AWS_PROFILE`）

## 手順

```sh
cd infra/terraform
cp terraform.tfvars.example terraform.tfvars   # bucket_name などを書き換える
terraform init
terraform plan      # 作られるものを確認する
terraform apply
```

`bucket_name` は全世界で一意である必要があります。すでに使われている名前だと `apply` で失敗するので、別の名前にしてください。

## アプリへの設定

`apply` が終わると、設定画面（設定 → S3 の送信先）に入れる値が表示されます。あとから見るときは `terraform output` を使います。

| 出力 | 設定画面の項目 |
| --- | --- |
| `aws_region` | AWS リージョン |
| `bucket` | バケット名 |
| `base_prefix` | ベースフォルダ |
| `identity_pool_id` | Cognito ID プール ID |

保存したら「接続テスト」で、一時認証情報が取得できることを確かめてください。

## 確認（AWS に接続しない）

```sh
terraform fmt -check -recursive
terraform validate
terraform test      # AWS をモックして、入力チェックとゲストの権限を確かめる
```

## 注意

- ID プール ID はアプリから抜き取られうる前提です。ゲストができるのは指定フォルダへの書き込みだけですが、勝手に書き込まれて費用が増えることはありえます。`budget_email` による費用アラートと、`expiration_days` による自動削除の設定をおすすめします。
- `base_prefix` には `*` を使えません（IAM のリソース指定ではワイルドカードになり、書き込める範囲が広がるため）。アプリ側では使えますが、この構成では拒否します。
- 状態ファイル（`terraform.tfstate`）は手元に作られます。秘密情報は含みませんが、消すと Terraform から管理できなくなるので保管してください。チームで使うなら S3 バックエンドへの移行を検討してください。
- `terraform destroy` は、写真が入っているバケットを削除しません（`force_destroy = false`）。検証用のバケットだけ `force_destroy = true` にしてください。
- S3 のサーバーアクセスログや CloudTrail のデータイベントは、必要に応じて運用者が有効にしてください（basic-design 7-3 監査）。
