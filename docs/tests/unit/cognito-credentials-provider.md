# 単体テスト仕様書: CognitoCredentialsProvider

- 作成日: 2026-12-06
- 対象機能: 設定と一括処理・送信（changes/20261206-settings-batch-upload）
- 対象: `upload/CognitoCredentialsProvider.kt`（`current`、`resolve`、`fresh`、`invalidate`）、`CognitoApi`、`CognitoIdentityNotFoundException`、`CredentialSource`
- インプット: 詳細設計書 1-5（取得とキャッシュのシーケンス）、5-1-1（CREDENTIALS_REFRESH_MARGIN=5 分）、6-2（Cognito ID プール、エラー処理）、3-3（ログに出さないもの）

## 1. テスト方針

- AWS SDK を使わない。`CognitoApi`（`getId`・`getCredentials`）を MockK の `coEvery` で差し替え、`SettingsRepository` も MockK（または UT-SET と同じ一時ファイルの DataStore の実物）で差し替える。`Clock` は時刻を進められるフェイク。`AppLogger` は記録用の `Sink` を渡す。
- `suspend` 関数は `runTest`（kotlinx-coroutines-test）で実行する（実行手段: junit。Android の `Context` は不要）。`Credentials` は `aws.smithy.kotlin.runtime.auth.awscredentials.Credentials(accessKeyId, secretAccessKey, sessionToken, expiration)` を直接作る。
- キャッシュの条件: 取得時のリージョンと ID プール ID が現在の設定と一致し、有効期限まで 5 分より長く残っていること（残りが 5 分ちょうどなら取り直す）。有効期限のない認証情報はキャッシュしない。
- `CognitoIdentityNotFoundException`（ID が無効）: 保存済みの ID をクリアして GetId から 1 回だけやり直す。2 回続けば非一時的な `CredentialsException`。
- 対象外: SDK の `SdkCognitoApi`（署名なしの呼び出し・例外の変換。実機・結合）、S3 署名での利用（s3-uploader.md は `CredentialSource` をフェイクにする）。

## 2. テストデータ方針

- 設定: `awsRegion="ap-northeast-1"`、`identityPoolId="ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef"`。
- 固定時刻 `T0 = 2026-12-06T00:00:00Z`。認証情報は `expiration = T0 + 1 時間` を標準とし、`accessKeyId="AKIATEST"`、`secretAccessKey="SECRET-TEST"`、`sessionToken="TOKEN-TEST"` のように、ログに出てはいけないことを確認できる目印の文字列にする。
- ゲスト ID: `"ap-northeast-1:guest-1"`（保存済みの場合）、`"…guest-2"`（再取得後）。
- 各テストでプロバイダを新規に作る（キャッシュはインスタンスごと）。

## 3. テストケース

## UT-COG-001 ゲスト ID が未保存なら GetId して保存し、認証情報を取得する

- **ID**: UT-COG-001
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

初回の流れ（GetId → ID を保存 → GetCredentialsForIdentity）を確認する。

### 前提条件

- 設定: リージョン・ID プールあり、`cognitoIdentityId = null`

### 入力

- `current()`

### 期待結果

- `api.getId("ap-northeast-1", poolId)` が 1 回、`settings.saveCognitoIdentityId(<返された ID>)` が 1 回、`api.getCredentials(region, <ID>)` が 1 回（この順）
- 戻り値は `getCredentials` の `Credentials`

## UT-COG-002 保存済みのゲスト ID があれば GetId を呼ばない

- **ID**: UT-COG-002
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

ID の再利用を確認する。

### 前提条件

- `cognitoIdentityId = "…guest-1"`

### 入力

- `current()`

### 期待結果

- `getId` は呼ばれず、`getCredentials(region, "…guest-1")` が 1 回
- `saveCognitoIdentityId` は呼ばれない

## UT-COG-003 有効期限まで余裕があればキャッシュを返す

- **ID**: UT-COG-003
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

2 回目の `current()` で Cognito を呼ばないことを確認する。

### 前提条件

- 認証情報の有効期限 = `T0 + 1 時間`、時刻は `T0`

### 入力

- `current()` を 2 回（間で時刻を 10 分進める）

### 期待結果

- `getCredentials` は合計 1 回
- 2 回とも同じ `Credentials`

## UT-COG-004 有効期限の 5 分前が境界

- **ID**: UT-COG-004
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

残りが 5 分より 1 ms でも長ければキャッシュ、5 分ちょうど以下なら取り直すことを確認する。

### 前提条件

- 有効期限 = `T0 + 1 時間`（秒未満の端数 0 と、`nanosecondsOfSecond` が 500,000,000 の 2 通り）

### 入力

- 取得後に時刻を「残り 5 分 + 1 ms」「残り 5 分ちょうど」「残り 4 分 59 秒」にして `current()`

### 期待結果

- 残り 5 分 + 1 ms: キャッシュを返す（`getCredentials` 追加なし）
- 残り 5 分ちょうど・4 分 59 秒: `getCredentials` がもう 1 回呼ばれ、新しい認証情報を返す
- 端数のある有効期限でもミリ秒単位で同じ境界になる

## UT-COG-005 期限切れの認証情報は取り直す

- **ID**: UT-COG-005
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

有効期限を過ぎた後の `current()` が新しい認証情報を返し、以降はそれがキャッシュされることを確認する。

### 前提条件

- 1 回目の認証情報（期限 T0+1h）、2 回目は別の値（期限 T0+2h）

### 入力

- `current()` → 時刻を T0+2h にする → `current()` → `current()`

### 期待結果

- 2 回目は 2 つ目の認証情報、3 回目はキャッシュ（`getCredentials` は合計 2 回）

## UT-COG-006 有効期限のない認証情報はキャッシュしない

- **ID**: UT-COG-006
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### 概要

`expiration = null` の認証情報は、毎回取り直すことを確認する。

### 前提条件

- `getCredentials` が `expiration = null` の認証情報を返す

### 入力

- `current()` を 3 回

### 期待結果

- `getCredentials` が 3 回呼ばれる

## UT-COG-007 リージョンか ID プールが変わったらキャッシュを使わない

- **ID**: UT-COG-007
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### 概要

設定を変えた直後に古い認証情報を使わないことを確認する。

### 前提条件

- 1 回取得してキャッシュ済み

### 入力

- A: 設定のリージョンを `us-east-1` に変えて `current()`
- B: 設定の ID プール ID を別の値に変えて `current()`（同じリージョン）

### 期待結果

- A・B ともキャッシュを使わず `getCredentials` が呼ばれる（A は `us-east-1` で呼ばれる）
- 設定を元に戻しても、直前のキャッシュ（上書き済み）が使われる

## UT-COG-008 invalidate 後は取り直す

- **ID**: UT-COG-008
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

`S3Uploader` が期限切れ応答を受けたときの破棄を確認する。

### 前提条件

- キャッシュ済み

### 入力

- `invalidate()` → `current()`、`invalidate()` を 2 回続けて呼ぶ

### 期待結果

- `getCredentials` がもう 1 回呼ばれる
- `invalidate()` の連続呼び出しで例外にならない

## UT-COG-009 fresh はキャッシュを使わずに取得し、キャッシュを更新する

- **ID**: UT-COG-009
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`testConnection` 用の取得が、常に Cognito を呼ぶことを確認する。

### 前提条件

- キャッシュ済み（有効）

### 入力

- `fresh()` → `current()`

### 期待結果

- `fresh()` で `getCredentials` が呼ばれ、新しい認証情報を返す
- 続く `current()` は `fresh()` で取得した値のキャッシュを返す（`getCredentials` の追加なし）

## UT-COG-010 保存済みのゲスト ID が無効なら ID を取り直して 1 回だけやり直す

- **ID**: UT-COG-010
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`CognitoIdentityNotFoundException` からの回復（クリア → GetId → 再取得）を確認する。

### 前提条件

- 保存済みの ID = `guest-1`。`getCredentials(guest-1)` は `CognitoIdentityNotFoundException`
- クリア後の `settings.current()` は `cognitoIdentityId = null`。`getId` は `guest-2`、`getCredentials(guest-2)` は成功

### 入力

- `current()`

### 期待結果

- 呼び出し順: `getCredentials(guest-1)` → `clearCognitoIdentityId()` → `getId` → `saveCognitoIdentityId(guest-2)` → `getCredentials(guest-2)`
- 戻り値は成功した認証情報（キャッシュされる）
- WARN ログが 1 件（ID プール ID は末尾 4 文字のみ。UT-COG-016）

## UT-COG-011 新しいゲスト ID も無効なら非一時的な CredentialsException

- **ID**: UT-COG-011
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

やり直しは 1 回だけで、無限に繰り返さないことを確認する。

### 前提条件

- `getCredentials` が常に `CognitoIdentityNotFoundException` を投げる

### 入力

- `current()`

### 期待結果

- `CredentialsException`（`transient == false`、`cause` が `CognitoIdentityNotFoundException`）が送出される
- `getCredentials` は 2 回、`getId` は 1〜2 回で止まる（3 回目の試行はない）
- キャッシュされない

## UT-COG-012 リージョンか ID プールが未設定なら Cognito を呼ばずに失敗する

- **ID**: UT-COG-012
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### 概要

設定不足が、非一時的な `CredentialsException` になることを確認する。

### 前提条件

- A: `awsRegion = null`。B: `identityPoolId = null`。C: 両方 `null`

### 入力

- `current()` と `fresh()`

### 期待結果

- すべて `CredentialsException(transient = false)`
- `CognitoApi` のメソッドは 1 回も呼ばれない

## UT-COG-013 Cognito の失敗はそのまま伝え、キャッシュに残さない

- **ID**: UT-COG-013
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`getCredentials` の `CredentialsException`（一時的・非一時的）が、フラグを保ったまま呼び出し元へ届くことと、次回に再取得されることを確認する。

### 前提条件

- 1 回目の `getCredentials` は `CredentialsException(transient = true)`、2 回目は成功

### 入力

- `current()` → `current()`（`transient = false` の場合も同様に）

### 期待結果

- 1 回目: `CredentialsException`（`transient == true`）
- 2 回目: 成功（失敗がキャッシュされていない）
- `getCredentials` は合計 2 回

## UT-COG-014 GetId の失敗は ID を保存せずに伝える

- **ID**: UT-COG-014
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`getId` が失敗したとき、中途半端な状態が残らないことを確認する。

### 前提条件

- `cognitoIdentityId = null`、`getId` が `CredentialsException` を投げる

### 入力

- `current()`

### 期待結果

- `CredentialsException` が送出される
- `saveCognitoIdentityId`・`getCredentials` は呼ばれない

## UT-COG-015 resolve（SDK 署名用）は current と同じ動作

- **ID**: UT-COG-015
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`CredentialsProvider.resolve(attributes)` が `current()` に委譲され、同じキャッシュを共有することを確認する。

### 前提条件

- なし

### 入力

- `resolve(Attributes())` → `current()`

### 期待結果

- 同じ `Credentials` が返り、`getCredentials` は 1 回

## UT-COG-016 ログに認証情報と ID プール ID の全体を出さない

- **ID**: UT-COG-016
- **観点**: センシティブデータ
- **実行手段**: junit
- **理由**: -

### 概要

ID の再取得時の WARN ログと、失敗時の例外メッセージに、秘密情報が含まれないことを確認する。

### 前提条件

- UT-COG-010 の構成。ログは記録用 `Sink` に集める

### 入力

- `current()` を実行して、全ログ行と、UT-COG-011・UT-COG-012 の例外メッセージを集める

### 期待結果

- どの行・メッセージにも `AKIATEST` / `SECRET-TEST` / `TOKEN-TEST` と ID プール ID の全体（UUID 部）が含まれない
- ログに ID プール ID の末尾 4 文字（`…cdef`）が含まれる（`AppLogger.maskPoolId`）

## UT-COG-017 同時に呼んでも Cognito への取得は 1 回

- **ID**: UT-COG-017
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

`Mutex` で排他され、複数のコルーチンが同時に `current()` しても取得が重複しないことを確認する。

### 前提条件

- `getCredentials` が少し待つ（`delay`）フェイク

### 入力

- 10 個のコルーチンから同時に `current()`

### 期待結果

- 10 個とも同じ `Credentials`、`getCredentials` は合計 1 回

## UT-COG-018 取得中にキャンセルされたら CancellationException を伝え、キャッシュしない

- **ID**: UT-COG-018
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

キャンセルが `CredentialsException` などに変換されず、中途半端な値が残らないことを確認する。

### 前提条件

- `getCredentials` が `awaitCancellation()` で止まる

### 入力

- `current()` を起動して、すぐにジョブをキャンセルし、その後に別の `current()`

### 期待結果

- 1 つ目は `CancellationException`
- 2 つ目は通常どおり取得できる（Mutex がロックされたままにならない）
