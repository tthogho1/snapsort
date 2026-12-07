# snapsort

端末内の写真を、端末上の YOLO26（LiteRT）で写真 1 枚ごとに分類し、分類ラベル名の Amazon S3 フォルダへ自動送信する Android アプリです。

- 分類対象: 設定画面で選んだフォルダ内の未処理の写真（アプリから一括処理を開始）
- カメラ: アプリで撮影した写真は対象フォルダに保存され、次回の一括処理で分類・送信されます
- 送信先: `{basePrefix}/{label}/...`（検出なしは `unknown`）。Cognito ID プールのゲストアクセスで送信します

## ドキュメント

| 文書 | パス |
| --- | --- |
| アイデアのまとめ | [docs/ideas/idea-summary.md](docs/ideas/idea-summary.md) |
| 要件定義書 | [docs/specs/requirements-definition.md](docs/specs/requirements-definition.md) |
| 基本設計書（技術スタックの正本） | [docs/specs/basic-design.md](docs/specs/basic-design.md) |
| 詳細設計書 | [docs/specs/detailed-design.md](docs/specs/detailed-design.md) |

## セットアップ

```sh
git lfs install   # モデル重み（*.tflite）は Git LFS で管理しています
```

## AWS の準備

送信先の S3 バケットと Cognito ID プールは Terraform で作ります。手順は [`infra/terraform/README.md`](infra/terraform/README.md) を参照してください。

## リリース署名

リリースビルドは、自分で作った鍵で署名します。鍵とパスワードはリポジトリに入れず、手元の `~/.gradle/gradle.properties`（または同名の環境変数）に置きます。設定がないと、リリースビルドは署名なしで出力されます（デバッグ用の共有鍵では署名しません）。

1. 鍵を作ります（一度だけ。リポジトリの外に置き、なくさないよう保管します。なくすと同じアプリとして更新を配布できません）。

   ```sh
   keytool -genkeypair -v -keystore ~/keys/snapsort-upload.jks -alias snapsort-upload \
     -keyalg RSA -keysize 2048 -validity 10000
   ```

2. `~/.gradle/gradle.properties` に追記します。

   ```properties
   SNAPSORT_UPLOAD_STORE_FILE=/Users/<you>/keys/snapsort-upload.jks
   SNAPSORT_UPLOAD_STORE_PASSWORD=<ストアのパスワード>
   SNAPSORT_UPLOAD_KEY_ALIAS=snapsort-upload
   SNAPSORT_UPLOAD_KEY_PASSWORD=<鍵のパスワード>
   ```

3. `cd android && ./gradlew assembleRelease`（Google Play 向けは `bundleRelease`）。4 つのうち一部だけ設定するとビルドは止まります。

## ライセンス

[GNU Affero General Public License v3.0](LICENSE)

本アプリは Ultralytics YOLO26（AGPL-3.0）のモデルを使用しています。
