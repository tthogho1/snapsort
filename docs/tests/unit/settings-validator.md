# 単体テスト仕様書: SettingsValidator

- 作成日: 2026-12-06
- 対象機能: 設定と一括処理・送信（changes/20261206-settings-batch-upload）
- 対象: `settings/SettingsValidator.kt`（`validate`、`SettingsInput`、`FieldError`、`ValidationCode`、`ValidationResult`）
- インプット: 詳細設計書 1-7（入力チェックの補足）、5-1-2（入力チェック表）、6-1（`SaveResult` / `FieldError`）。メッセージの対応は 5-3（MSG-040〜047）

## 1. テスト方針

- Android 非依存の純粋な Kotlin。JUnit 5 で JVM 上で実行する（実行手段: junit）。モック不要。
- 戻り値は `ValidationResult(errors, value)`。エラーなしのときだけ `value`（`S3Settings`、正規化済み）が入り、エラーがあれば `value = null`。
- 規約: 前後の空白はすべてのテキスト項目で除去してから検査・保存する。1 項目につきエラーは最初に当てはまった 1 件だけ（空なら `V_REQUIRED`、形式違反なら項目固有のコード）。
- ID プールのリージョン不一致（`V_POOL_REGION_MISMATCH`）は、リージョンと ID プール ID がどちらも形式として正しいときだけ判定し、`identityPoolId` に付く。
- しきい値の範囲は 0.10〜0.95（両端を含む）。浮動小数の誤差のため `1e-6` の許容幅を持つ（`0.10 - 1e-6` 以上、`0.95 + 1e-6` 以下は OK）。
- 「正常な基準入力」をテストごとに 1 つ作り、見たい項目だけ差し替える（他項目の失敗が混ざらないようにする）。
- 対象外: 永続権限の実確認（呼び出し側 `SnapSortModule.saveSettings` が `hasFolder` を算出する。snap-sort-module.md）、メッセージ文言への変換（messages.md）。

## 2. テストデータ方針

- 基準入力: `awsRegion="ap-northeast-1"`, `bucket="snapsort-photos"`, `basePrefix="snapsort"`, `identityPoolId="ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef"`, `confidenceThreshold=0.5`、`hasFolder=true`。
- ID プール ID の UUID 部は 36 文字（`[0-9a-f-]`）。実在の ID プール ID は使わない。
- 各テストで入力を新規に組み立て、状態を共有しない（`object` は状態を持たない）。

## 3. テストケース

## UT-VAL-001 すべて正しい入力はエラーなしで正規化済みの値を返す

- **ID**: UT-VAL-001
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

基準入力が通り、保存用の `S3Settings` が組み立てられることを確認する。

### 前提条件

- なし

### 入力

- 基準入力、`hasFolder=true`

### 期待結果

- `ok == true`、`errors` が空
- `value == S3Settings("ap-northeast-1", "snapsort-photos", "snapsort", "ap-northeast-1:1234…", 0.5f)`

## UT-VAL-002 前後の空白はすべてのテキスト項目で除去して保存する

- **ID**: UT-VAL-002
- **観点**: 文字コード・特殊文字
- **実行手段**: junit
- **理由**: -

### 概要

貼り付けた値に付いた空白（半角・全角スペース、改行、タブ）で保存できなくならないことを確認する。

### 前提条件

- なし

### 入力

- 4 つのテキスト項目をそれぞれ `"  値  "`、`"\t値\n"`、`"　値　"`（全角スペース）で囲む（`it.each`）

### 期待結果

- `ok == true`
- `value` の各項目が空白なしの値になっている
- 値の内側の空白は変えない（例: バケットの途中の空白は除去されず形式エラーになる。UT-VAL-007 で確認）

## UT-VAL-003 対象フォルダがなければ V_FOLDER_REQUIRED を targetFolderUri に付ける

- **ID**: UT-VAL-003
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`hasFolder=false` のとき、他の項目が正しくてもエラーになり、保存用の値が作られないことを確認する。

### 前提条件

- なし

### 入力

- 基準入力、`hasFolder=false`

### 期待結果

- `errors == [FieldError("targetFolderUri", V_FOLDER_REQUIRED)]`
- `ok == false`、`value == null`
- フィールド名は `SettingsValidator.FIELD_FOLDER`（`"targetFolderUri"`）と一致する

## UT-VAL-004 必須のテキスト項目が null・空・空白だけなら V_REQUIRED

- **ID**: UT-VAL-004
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### 概要

4 項目それぞれで、未入力の 3 パターンが `V_REQUIRED` になる（形式エラーには変わらない）ことを確認する。

### 前提条件

- なし

### 入力

- 項目 = `awsRegion` / `bucket` / `basePrefix` / `identityPoolId`、値 = `null` / `""` / `"   "`（4 × 3 の `it.each`）。他項目は基準値

### 期待結果

- エラーは対象項目に `V_REQUIRED` が 1 件だけ（他の項目に波及しない）
- ただしリージョンが未入力のとき、ID プールの不一致判定は行われない（UT-VAL-015）

## UT-VAL-005 リージョンの形式

- **ID**: UT-VAL-005
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

`^[a-z]{2}(-[a-z]+)+-\d$` の正常・異常を確認する。

### 前提条件

- ID プール ID は、リージョン部が入力と同じ形式の値に差し替える（不一致判定を起こさないため）

### 入力

- 正常: `ap-northeast-1` / `us-east-1` / `us-gov-west-1` / `eu-central-2`
- 異常: `tokyo` / `AP-northeast-1` / `ap-northeast-` / `ap-northeast-12` / `apnortheast1` / `a-east-1` / `ap_northeast_1` / `ap-northeast-1 x`（内側の空白）/ `日本-1`（`it.each`）

### 期待結果

- 正常: `awsRegion` にエラーなし
- 異常: `awsRegion` に `V_REGION_FORMAT` が 1 件

## UT-VAL-006 バケット名の長さの境界

- **ID**: UT-VAL-006
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

3〜63 文字が許され、2 文字・64 文字が拒否されることを確認する。

### 前提条件

- なし

### 入力

- `"ab"`（2）/ `"abc"`（3）/ `"a"` × 63 / `"a"` × 64

### 期待結果

- 2 文字・64 文字: `bucket` に `V_BUCKET_FORMAT`
- 3 文字・63 文字: エラーなし

## UT-VAL-007 バケット名の文字種・先頭と末尾

- **ID**: UT-VAL-007
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

`^[a-z0-9][a-z0-9.-]*[a-z0-9]$` に合わない値を拒否することを確認する。

### 前提条件

- なし

### 入力

- 異常: `MyBucket`（大文字）/ `my_bucket`（アンダースコア）/ `-abc` / `.abc` / `abc-` / `abc.` / `my bucket`（空白）/ `バケット` / `abc/def` / `abc!`
- 正常: `my-bucket.1` / `a1b` / `0abc0` / `my.bucket-name`

### 期待結果

- 異常: `bucket` に `V_BUCKET_FORMAT` が 1 件
- 正常: エラーなし

## UT-VAL-008 バケット名に連続ドットと IP アドレスの形は使えない

- **ID**: UT-VAL-008
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

文字種は合っていても拒否される 2 つの規則を確認する。

### 前提条件

- なし

### 入力

- `a..b`（`..` を含む）/ `my..bucket`
- `192.168.1.1` / `1.2.3.4` / `999.999.999.999`（IP の形。数値の範囲は見ない）
- 正常（IP の形ではない）: `192.168.1` / `1.2.3.4.5` / `a1.2.3.4` / `192.168.1.a`

### 期待結果

- 前 2 つのグループ: `V_BUCKET_FORMAT`
- 最後のグループ: エラーなし

## UT-VAL-009 ベースフォルダの正常値

- **ID**: UT-VAL-009
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

許可された文字と階層が通ることを確認する。

### 前提条件

- なし

### 入力

- `snapsort` / `a/b/c` / `photo-2026_1.0` / `A!*'()` / `a..b`（`..` を区間にしない）/ `a/.../b`（3 つのドットは区間 `..` ではない）/ `a/./b` / `.hidden` / `0`

### 期待結果

- すべて `basePrefix` にエラーなし

## UT-VAL-010 ベースフォルダの長さの境界

- **ID**: UT-VAL-010
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

1〜200 文字が許され、空と 201 文字が拒否される（空は `V_REQUIRED`）ことを確認する。

### 前提条件

- なし

### 入力

- `""` / `"a"`（1）/ `"a"` × 200 / `"a"` × 201 / 階層（`/` を含む）で 200 文字ちょうどになる値

### 期待結果

- `""`: `V_REQUIRED`
- 1 文字・200 文字・階層で 200 文字: エラーなし
- 201 文字: `V_PREFIX_FORMAT`

## UT-VAL-011 ベースフォルダの禁止パターン

- **ID**: UT-VAL-011
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

先頭・末尾の `/`、`//`、`..` 区間、`\`、制御文字、許可外の文字を拒否することを確認する。

### 前提条件

- なし

### 入力

- `/a` / `a/` / `/` / `a//b` / `..` / `../a` / `a/..` / `a/../b` / `a\b` / `a b`（内側の空白）/ `a\tb`（内側のタブ）/ `a\nb` / `a\u0000b`（NUL）/ `写真` / `a?b` / `a#b` / `a%b` / `a:b`

### 期待結果

- すべて `basePrefix` に `V_PREFIX_FORMAT` が 1 件
- 前後の空白だけは除去されるので、`" a "` は正常（UT-VAL-002）

## UT-VAL-012 ID プール ID の形式

- **ID**: UT-VAL-012
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

`^[a-z]{2}(-[a-z]+)+-\d:[0-9a-f-]{36}$` の正常・異常を確認する。リージョン入力は ID プールのリージョン部と同じにして、不一致判定を起こさない。

### 前提条件

- なし

### 入力

- 正常: UUID 部が 36 文字の小文字 16 進（ハイフンあり）
- 異常: UUID 部が 35 文字 / 37 文字 / 大文字 16 進（`ABCDEF…`）/ `g` を含む / コロンなし / コロンが 2 つ / リージョン部が `tokyo` / UUID 部が空 / 先頭にリージョンがない（UUID だけ）

### 期待結果

- 正常: エラーなし
- 異常: `identityPoolId` に `V_POOL_FORMAT` が 1 件

## UT-VAL-013 ID プールのリージョンが AWS リージョンと違えば V_POOL_REGION_MISMATCH

- **ID**: UT-VAL-013
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

両方とも形式が正しく、リージョンが異なるときだけ不一致エラーになることを確認する。

### 前提条件

- なし

### 入力

- `awsRegion="ap-northeast-1"`、`identityPoolId="us-east-1:<有効な UUID>"`
- `awsRegion="us-east-1"`、`identityPoolId="us-east-2:<有効な UUID>"`（末尾の数字だけ違う）

### 期待結果

- `errors == [FieldError("identityPoolId", V_POOL_REGION_MISMATCH)]`（`awsRegion` にエラーは付かない）
- `value == null`

## UT-VAL-014 リージョンが一致すれば不一致エラーは出ない

- **ID**: UT-VAL-014
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

不一致判定の偽側と、トリム後の比較を確認する。

### 前提条件

- なし

### 入力

- `awsRegion=" ap-northeast-1 "`、`identityPoolId=" ap-northeast-1:<UUID> "`（前後に空白）

### 期待結果

- エラーなし（空白除去後に比較される）

## UT-VAL-015 不一致判定はリージョンまたは ID プール ID の形式が不正なときは行わない

- **ID**: UT-VAL-015
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### 概要

形式エラーと不一致エラーが二重に出ないことを確認する。

### 前提条件

- なし

### 入力

- A: `awsRegion="tokyo"`、`identityPoolId` は正しい形式（別リージョン）
- B: `awsRegion` は正しい、`identityPoolId="bad"`
- C: 両方とも空
- D: `awsRegion` が正しい形式で ID プール ID が空

### 期待結果

- A: `awsRegion` に `V_REGION_FORMAT` のみ（`identityPoolId` にエラーなし）
- B: `identityPoolId` に `V_POOL_FORMAT` のみ
- C: 両方に `V_REQUIRED`（`V_POOL_REGION_MISMATCH` なし）
- D: `identityPoolId` に `V_REQUIRED` のみ

## UT-VAL-016 しきい値の範囲と境界

- **ID**: UT-VAL-016
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

0.10〜0.95 の両端を含む範囲と、許容幅（`1e-6`）の内外を確認する。

### 前提条件

- なし

### 入力

- OK: `0.10` / `0.95` / `0.5` / `0.10 - 5e-7` / `0.95 + 5e-7` / `0.1 + 0.05 * 3`（浮動小数の累積誤差）
- NG: `0.09` / `0.96` / `0.0` / `1.0` / `-0.5` / `0.10 - 2e-6` / `0.95 + 2e-6` / `100.0`

### 期待結果

- OK: `confidenceThreshold` にエラーなし
- NG: `confidenceThreshold` に `V_THRESHOLD_RANGE` が 1 件

## UT-VAL-017 しきい値が null なら V_REQUIRED、NaN・無限大なら V_THRESHOLD_RANGE

- **ID**: UT-VAL-017
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### 概要

しきい値の null と非数の扱いを確認する。

### 前提条件

- なし

### 入力

- `null` / `Double.NaN` / `Double.POSITIVE_INFINITY` / `Double.NEGATIVE_INFINITY`

### 期待結果

- `null`: `V_REQUIRED`
- それ以外: `V_THRESHOLD_RANGE`
- いずれも `confidenceThreshold` に 1 件だけ。例外は送出されない

## UT-VAL-018 保存用のしきい値は Float に変換される

- **ID**: UT-VAL-018
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`Double` の入力が `S3Settings.confidenceThreshold`（Float）に丸めて入ることを確認する。

### 前提条件

- なし

### 入力

- `0.55` / `0.1` / `0.95`

### 期待結果

- `value.confidenceThreshold` が `0.55f` / `0.1f` / `0.95f` と等しい

## UT-VAL-019 1 項目につきエラーは 1 件だけ

- **ID**: UT-VAL-019
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

空かつ形式違反になりうる値が、最初に当てはまった `V_REQUIRED` だけになることを確認する。

### 前提条件

- なし

### 入力

- 4 つのテキスト項目をすべて `""` にする

### 期待結果

- 項目ごとに `V_REQUIRED` が 1 件ずつ（計 4 件）。`V_*_FORMAT` は付かない
- どの `field` も 2 回以上は現れない

## UT-VAL-020 複数の項目が不正なときはすべて返し、順序は固定

- **ID**: UT-VAL-020
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### 概要

エラーが項目順（フォルダ → リージョン → バケット → ベースフォルダ → ID プール → しきい値）に並び、全件が返ることを確認する。

### 前提条件

- なし

### 入力

- `hasFolder=false`、`awsRegion="x"`、`bucket="B"`、`basePrefix="/a"`、`identityPoolId="y"`、`confidenceThreshold=2.0`

### 期待結果

- `errors` のフィールドが `targetFolderUri, awsRegion, bucket, basePrefix, identityPoolId, confidenceThreshold` の順で各 1 件
- コードは `V_FOLDER_REQUIRED, V_REGION_FORMAT, V_BUCKET_FORMAT, V_PREFIX_FORMAT, V_POOL_FORMAT, V_THRESHOLD_RANGE`
- `value == null`

## UT-VAL-021 フィールド名とコードの名前が JS 側の仕様と一致する

- **ID**: UT-VAL-021
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`FieldError.field`（`SettingsInput` のキー名）と `ValidationCode.name`（JS が `messages.ts` で引くキー）が詳細設計 5-1-2・6-1 と一致することを確認する。

### 前提条件

- なし

### 入力

- `SettingsValidator.FIELD_*` の 6 定数、`ValidationCode.values()`

### 期待結果

- 定数が `targetFolderUri` / `awsRegion` / `bucket` / `basePrefix` / `identityPoolId` / `confidenceThreshold`
- コードが `V_REQUIRED` / `V_FOLDER_REQUIRED` / `V_REGION_FORMAT` / `V_BUCKET_FORMAT` / `V_PREFIX_FORMAT` / `V_POOL_FORMAT` / `V_POOL_REGION_MISMATCH` / `V_THRESHOLD_RANGE` の 8 つだけ
- `THRESHOLD_MIN == 0.10`、`THRESHOLD_MAX == 0.95`

## UT-VAL-022 同じ入力に対して毎回同じ結果を返す

- **ID**: UT-VAL-022
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

`validate` が状態を持たず、入力オブジェクトも変更しないことを確認する。

### 前提条件

- なし

### 入力

- UT-VAL-020 の入力で `validate` を 2 回呼ぶ

### 期待結果

- 2 回の `ValidationResult` が等しい
- 入力の `SettingsInput` の内容が呼び出し前後で変わらない
