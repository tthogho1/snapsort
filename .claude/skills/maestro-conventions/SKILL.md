---
name: maestro-conventions
description: 実行手段=maestro のテスト実装プロファイル（配置・命名・トレーサビリティ・要素の指定方法・待機方針・サブフロー・証跡/レポート・Tの症状カタログ・診断方法）。test-to-code が maestro（Android エミュレータ／実機でアプリを操作する画面連携・総合テスト）でコードを書くとき、test-runner が maestro で診断するときに必ず参照する。Maestro CLI の YAML フロー + デバッグビルドのアプリを前提とする。
---

# 実装プロファイル：maestro（Maestro YAML フロー）

実行手段=maestro のときの**ツール固有の作法**をまとめる。ループ・分類スキーム（T/I/E）・「assert を緩めない」「ID対応」などツール非依存の原則は [[test-loop]] / test-to-code / test-runner 側が持つ。本書はそれらを **Maestro で具体化**する。実アプリを端末上で操作するため、ブラウザ E2E（playwright）と同じく「重い実行手段」として扱う。

## ディレクトリ・配置
- フロー: `.maestro/flows/<ケースID>.yaml`（1ケース = 1ファイル。例: `.maestro/flows/ST-IMAGE-001.yaml`）
- 共通の手順（サブフロー）: `.maestro/subflows/*.yaml`（起動・初期化待ち・タブ切替など。`runFlow` で呼ぶ）
- テスト用データ: `.maestro/fixtures/`（写真など。端末へは `adb push` で事前投入）
- 設定: `.maestro/config.yaml`（`flows: ["flows/*"]`、`executionOrder` は使わない＝各フローは独立）
- 証跡の出力先: `.maestro/evidence/`（スクリーンショット）、レポート: `.maestro/reports/junit.xml`
- 前提: Maestro CLI（`maestro --version`）・Java 17・`adb devices` で端末1台が `device` 状態・デバッグビルドがインストール済みであること（未導入なら E）

## 命名・トレーサビリティ
- フローの先頭で `appId` と `name` を指定し、**`name` の先頭にケースIDを置く**（例: `name: ST-IMAGE-001 写真を選んで写っている物を確認する`）。JUnit レポートの `<testcase name>` になる
- `tags` にテストレベルを入れる（`system` / `integration`）。`maestro test --include-tags=system` でレベル別に実行できる
- ファイル名もケースIDにし、レポート・証跡・仕様書をケースIDで突合できるようにする

## 要素の指定（実画面で確認したものを最優先・推測禁止）
1. `id:`（React Native の `testID`。Android では resource-id として見える）
2. `text:`（画面上の表示文字列。正規表現可）
3. `point:`（座標。最終手段。使ったら理由をコメントで残す）
- 要素は `maestro hierarchy`（または `maestro studio`）で実在を確認してから書く
- **システム UI（権限ダイアログ・Photo Picker）は OS バージョンで文言・id が変わる**。権限は可能な限り `launchApp: { permissions: { camera: allow | deny } }` で制御し、ダイアログ操作が仕様の検証対象のときだけ `text: "許可しない|Don't allow"` のように複数言語の正規表現で押す

## 待機方針
- 固定時間の待機（`waitForAnimationToEnd` 以外の `sleep` 相当）は禁止。`extendedWaitUntil: { visible: ..., timeout: 15000 }` で表示を待つ
- モデル初期化は MSG-001（「モデルを読み込んでいます…」）が消えるのを `extendedWaitUntil: { notVisible: ... }` で待つ。共通化してサブフロー `subflows/wait-ready.yaml` に置く
- `assertVisible` は自動で短時間リトライするが、推論結果のように遅れて出るものは `extendedWaitUntil` を使う

## 決定性方針（フレーキー禁止）
- 各フローは `launchApp: { clearState: true }` で始め、前のフローの状態を持ち越さない
- カメラを使うケースはエミュレータの背面カメラを映像ファイルまたは `VirtualScene` に固定する（AVD 設定 `hw.camera.back=virtualscene` 等）。実機での実行は仕様書が `manual` のケースに限る
- 写真選択のケースは、テスト写真を `adb push .maestro/fixtures/person_dog.jpg /sdcard/Pictures/` → メディアスキャン（`adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Pictures/person_dog.jpg`）で事前投入する。投入は test-loop の環境確認で行い、フロー内に書かない
- 推論結果は「ラベルが表示される」「切り出しが1件以上並ぶ」で検査し、信頼度の数値・枠の座標は検査しない

## 実行コマンド・レポート（結果の正本）
- 実行はプロジェクトルートで `maestro test .maestro/flows --format junit --output .maestro/reports/junit.xml --test-output-dir .maestro/evidence`
- 単一: `maestro test .maestro/flows/ST-IMAGE-001.yaml`
- アプリは事前に `cd android && ./gradlew installDebug`（Metro が必要なデバッグビルドなら `npx react-native start` を別途起動。CI では `assembleRelease` 相当のバンドル済みビルドを使う）
- 結果は仕様書に書き戻さず、JUnit とスクリーンショットを正本とする

## 証跡（スクリーンショット）
- 全フローの最後に `takeScreenshot: ${ケースID}_END` を置き、期待結果の画面を残す（Maestro は失敗時にも自動でスクリーンショットを `--test-output-dir` に保存する）
- 証跡のために assert を外したり、`optional: true` で握りつぶしたりしない

## 雛形
```yaml
# .maestro/flows/ST-IMAGE-001.yaml
appId: com.snapsort
name: ST-IMAGE-001 写真を選んで写っている物を確認する
tags:
  - system
---
- launchApp:
    clearState: true
- runFlow: ../subflows/wait-ready.yaml
- assertVisible:
    id: tab-image
    selected: true
- tapOn:
    id: pick-image-button
- runFlow: ../subflows/pick-first-photo.yaml
- extendedWaitUntil:
    visible:
      text: "person \\d+%"
    timeout: 15000
- assertVisible:
    text: "dog \\d+%"
- assertVisible:
    id: detection-crop-0
- takeScreenshot: ST-IMAGE-001_END
```

```yaml
# .maestro/subflows/wait-ready.yaml
appId: com.snapsort
---
- extendedWaitUntil:
    notVisible:
      text: "モデルを読み込んでいます…"
    timeout: 20000
```

## test-runner 向け：Tの症状カタログと診断方法
失敗時、**Maestro の出力（失敗したコマンドと要素）・失敗時スクリーンショット・`maestro hierarchy` で取得した実画面の要素一覧**を確認してから分類する。クラッシュは `adb logcat -d -s AndroidRuntime ReactNativeJS` で確認する。

| 症状 | 分類 | 例 |
|---|---|---|
| 要素指定のずれ（画面は正常なのに要素が見つからない） | **T** | `id: pickImage` だが実画面は `pick-image-button` → `maestro hierarchy` で実在の id/text に合わせる |
| 待ち不足（初期化・推論完了前に検査して落ちる） | **T** | 読込中に `tapOn` → `wait-ready` サブフローや `extendedWaitUntil` を追加 |
| システム UI の文言・言語差 | **T** | 権限ダイアログの「Allow」が端末言語で「許可」→ `launchApp.permissions` で制御するか正規表現で両対応 |
| 状態の持ち越し | **T** | 前フローで権限を許可済みのため拒否ケースが成立しない → `clearState: true` と `permissions` を明示 |
| 仕様書の期待と実画面が食い違う | **I** | 仕様は権限拒否で「カメラにアクセスできません」を期待するが、実画面は空白のまま／アプリがクラッシュ（テストは正しくバグを検出） |
| 端末なし・アプリ未インストール・テスト写真未投入・Metro 未起動 | **E** | `No devices found`、`Unable to launch app com.snapsort`、Photo Picker に写真がない、赤画面 `Unable to load script` |

T の直し方（test-to-code 向け）：
- 要素指定のずれ → `maestro hierarchy` で実在の要素を再確認し、`id`（testID）優先で直す。testID が無い場合は実装への testID 追加を I ではなく「人間確認」として報告する
- 待ち不足 → 固定待ちではなく `extendedWaitUntil` / サブフローで直す
