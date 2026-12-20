# 単体テスト仕様書: Mappers

- 作成日: 2026-12-06
- 対象機能: 設定と一括処理・送信（changes/20261206-settings-batch-upload）
- 対象: `bridge/Mappers.kt`（`settings`、`settingsInput`、`saveResult`、`folder`、`connection`、`batchStatus`、`iso`）
- インプット: 詳細設計書 2-4（Mappers: 日時は端末のオフセット付き ISO 8601、しきい値は小数 2 桁に丸める）、6-1（Codegen 仕様の型 `Settings`・`SettingsInput`・`SaveResult`・`FieldError`・`FolderInfo`・`ConnectionResult`・`BatchStatus`。`processed` の定義）、4-2（`cognito_identity_id` は JS へ渡さない）

## 1. テスト方針

- `Arguments.createMap()` / `createArray()` はネイティブライブラリ（SoLoader）を必要とするため、`mockkStatic(Arguments::class)` で、値を記録するフェイクの `WritableMap` / `WritableArray`（`putString` / `putInt` / `putDouble` / `putBoolean` / `putNull` / `putArray` / `pushMap` を `HashMap` / `ArrayList` に保存するもの）に差し替える。`ReadableMap` は、`hasKey` / `isNull` / `getString` / `getDouble` を持つ同様のフェイク（`JavaOnlyMap` が使えればそれでよい）。JUnit 5 + Robolectric で JVM 上で実行する（実行手段: junit）。
- 検証はフェイクに記録されたキーと値で行う。キー名は Codegen 仕様（`src/specs/NativeSnapSort.ts`）と一致していなければならない（どちらか片方だけ変えない。詳細設計 3-4）。
- `null` を持つ項目は `putNull`、値を持つ項目は `putString`（`putStringOrNull`）で書かれることを、記録の種類（null か否か）で確認する。
- 時刻は `ZoneId` を引数で受けるため、固定の `ZoneId` で決定的に検証する。
- 対象外: Codegen 生成物の型整合（ビルドで検証）、JS 側の解釈（hooks のテスト）。

## 2. テストデータ方針

- 標準 `Settings`: `targetFolderUri="content://tree/photos"`, `targetFolderName="photos"`, `awsRegion="ap-northeast-1"`, `bucket="snapsort-photos"`, `basePrefix="snapsort"`, `identityPoolId="ap-northeast-1:1234…"`, `confidenceThreshold=0.55f`, `cognitoIdentityId="ap-northeast-1:guest-1"`。
- 標準 `BatchStatus`: `runId="run-1"`, `state=RUNNING`, `total=10`, `uploaded=5`, `failed=2`, `unknown=1`, `startedAt=2026-12-05T01:15:30.123Z` のエポックミリ秒, `finishedAt=null`, `errorCode=null`。
- ゾーン: `Asia/Tokyo`、`UTC`、`America/New_York`。

## 3. テストケース

## UT-MAP-001 settings は 7 項目を JS の型どおりに写す

- **ID**: UT-MAP-001
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`Settings` のキー名と値を確認する。

### 前提条件

- 標準 `Settings`

### 入力

- `Mappers.settings(settings)`

### 期待結果

- `targetFolderUri` / `targetFolderName` / `awsRegion` / `bucket` / `basePrefix` / `identityPoolId` が文字列、`confidenceThreshold` が `Double`（0.55）
- キーは上の 7 つだけ

## UT-MAP-002 ゲスト ID は JS に渡さない

- **ID**: UT-MAP-002
- **観点**: センシティブデータ
- **実行手段**: junit
- **理由**: -

### 概要

`cognitoIdentityId` がマップに含まれないことを確認する。

### 前提条件

- `cognitoIdentityId` が設定されている `Settings`

### 入力

- `Mappers.settings(settings)`

### 期待結果

- キー `cognitoIdentityId` が存在しない
- 値のどこにもゲスト ID の文字列が含まれない

## UT-MAP-003 未設定の項目は null として渡す

- **ID**: UT-MAP-003
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### 概要

6 つの文字列項目が `null` のとき、`putNull`（キーは存在し値が null）で渡され、しきい値は既定値になることを確認する。

### 前提条件

- `Settings()`（すべて既定）

### 入力

- `Mappers.settings(settings)`

### 期待結果

- 6 つの文字列キーがすべて「存在して null」
- `confidenceThreshold == 0.5`

## UT-MAP-004 しきい値は小数 2 桁に丸めて渡す

- **ID**: UT-MAP-004
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

`Float` → `Double` の変換で `0.550000011920929` のような値にならないことを確認する。

### 前提条件

- なし

### 入力

- `confidenceThreshold` = `0.1f` / `0.15f` / `0.5f` / `0.55f` / `0.95f` / `0.1234f`（`it.each`）

### 期待結果

- `0.1` / `0.15` / `0.5` / `0.55` / `0.95` / `0.12`（`Double` で `==`）

## UT-MAP-005 settingsInput は JS の入力を SettingsInput に変換する

- **ID**: UT-MAP-005
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

5 つのキーが対応する項目に入ることを確認する。

### 前提条件

- `awsRegion` / `bucket` / `basePrefix` / `identityPoolId`（文字列）、`confidenceThreshold`（0.55）を持つ `ReadableMap`

### 入力

- `Mappers.settingsInput(map)`

### 期待結果

- 各項目が同じ値。文字列は加工（トリムなど）されない（トリムは `SettingsValidator` の責務）

## UT-MAP-006 キーがない・null の項目は null になる

- **ID**: UT-MAP-006
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### 概要

欠けたキーと明示的な null のどちらでも例外にならないことを確認する。

### 前提条件

- A: 空のマップ。B: 5 項目すべてが null 値のマップ。C: 文字列 4 項目が null で、しきい値だけ 0.5

### 入力

- `Mappers.settingsInput(map)`

### 期待結果

- A・B: 5 項目すべて `null`（`confidenceThreshold` も `null`）
- C: 文字列 4 項目が `null`、`confidenceThreshold == 0.5`

## UT-MAP-007 saveResult はエラーなしで ok=true と空の配列

- **ID**: UT-MAP-007
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

保存成功の応答を確認する。

### 前提条件

- なし

### 入力

- `Mappers.saveResult(emptyList())`

### 期待結果

- `ok == true`、`errors` が長さ 0 の配列（キー自体は存在する）

## UT-MAP-008 saveResult はエラーを順序どおりに { field, code } で渡す

- **ID**: UT-MAP-008
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`FieldError` の `field` と `ValidationCode.name` が配列に入ることを確認する。

### 前提条件

- `[FieldError("targetFolderUri", V_FOLDER_REQUIRED), FieldError("awsRegion", V_REGION_FORMAT), FieldError("identityPoolId", V_POOL_REGION_MISMATCH)]`

### 入力

- `Mappers.saveResult(errors)`

### 期待結果

- `ok == false`
- `errors` が 3 件で、順に `{field:"targetFolderUri", code:"V_FOLDER_REQUIRED"}` / `{field:"awsRegion", code:"V_REGION_FORMAT"}` / `{field:"identityPoolId", code:"V_POOL_REGION_MISMATCH"}`
- 各要素のキーは `field` と `code` の 2 つだけ

## UT-MAP-009 folder は uri と name を渡す

- **ID**: UT-MAP-009
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`FolderInfo` の形を確認する。

### 前提条件

- なし

### 入力

- `Mappers.folder("content://tree/写真", "旅行 📷")`

### 期待結果

- キーは `uri` と `name` の 2 つ、値は入力のまま（日本語・絵文字も変えない）

## UT-MAP-010 connection は成功と失敗で ok と errorCode を切り替える

- **ID**: UT-MAP-010
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`errorCode == null` なら成功として `errorCode` を null で渡し、コードがあれば失敗にすることを確認する。

### 前提条件

- なし

### 入力

- `Mappers.connection(null)` / `Mappers.connection("CREDENTIALS_ERROR")`

### 期待結果

- `{ok:true, errorCode:null}`（キーは存在して null）/ `{ok:false, errorCode:"CREDENTIALS_ERROR"}`

## UT-MAP-011 batchStatus は 10 項目を JS の型どおりに写す

- **ID**: UT-MAP-011
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`processed` が `uploaded + failed` で計算され、状態が列挙名になることを確認する。

### 前提条件

- 標準 `BatchStatus`、`zone = Asia/Tokyo`

### 入力

- `Mappers.batchStatus(status, zone)`

### 期待結果

- `runId="run-1"`、`state="RUNNING"`、`total=10`、`processed=7`、`uploaded=5`、`failed=2`、`unknown=1`、`startedAt="2026-12-05T10:15:30.123+09:00"`、`finishedAt`（存在して null）、`errorCode`（存在して null）
- キーは上の 10 個だけ（`NativeSnapSort.ts` の `BatchStatus` と同じ）
- 数値は `putInt`（整数）

## UT-MAP-012 終了した実行は finishedAt と errorCode を持つ

- **ID**: UT-MAP-012
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

終了時刻とエラーコードが文字列で渡ることを確認する。

### 前提条件

- `state=FAILED`、`errorCode="MODEL_INVALID"`、`finishedAt` = 開始の 1 分後

### 入力

- `Mappers.batchStatus(status, zone)`

### 期待結果

- `state="FAILED"`、`errorCode="MODEL_INVALID"`、`finishedAt` が ISO 8601（開始の 1 分後）

## UT-MAP-013 すべての RunState が列挙名で渡る

- **ID**: UT-MAP-013
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### 概要

5 つの状態の文字列が JS の `RunState` と一致することを確認する。

### 前提条件

- なし

### 入力

- `RunState.values()` それぞれ

### 期待結果

- `"QUEUED"` / `"RUNNING"` / `"SUCCEEDED"` / `"FAILED"` / `"CANCELLED"`

## UT-MAP-014 iso は端末のオフセット付き ISO 8601

- **ID**: UT-MAP-014
- **観点**: 日時・タイムゾーン
- **実行手段**: junit
- **理由**: -

### 概要

ゾーンごとの表記と、ミリ秒・年またぎの扱いを確認する。

### 前提条件

- なし

### 入力

- `iso(2026-12-05T01:15:30.123Z, Asia/Tokyo)` / 同 `UTC` / 同 `America/New_York`
- `iso(2026-12-31T16:00:00Z, Asia/Tokyo)`（年をまたぐ）
- `iso(2026-12-05T01:15:30Z, Asia/Tokyo)`（ミリ秒 0）
- `iso(0, UTC)`

### 期待結果

- `2026-12-05T10:15:30.123+09:00` / `2026-12-05T01:15:30.123Z` / `2026-12-04T20:15:30.123-05:00`
- `2027-01-01T01:00:00+09:00`
- `2026-12-05T10:15:30+09:00`（ミリ秒が 0 なら小数部は付かない）
- `1970-01-01T00:00:00Z`

## 自動撮影の設定（O-05。2026-12-20 追加）

- 対象機能: 自動撮影（changes/20261220-auto-capture）
- 対象: `bridge/Mappers.kt` の `autoCapture`（`AutoCaptureSettings` → JS のマップ）、`autoCaptureInput`（JS のマップ → `AutoCaptureSettings`）
- インプット: 詳細設計書 6-1（`AutoCaptureSettings = { enabled: boolean; labels: string[] }`）、2-4（Mappers: ネイティブの型と JS の型の相互変換）、4-2（`auto_capture_labels` は順序を持たない Set）。実装コメント: 欠けた・壊れた項目は「オフ・ラベルなし」として読み、モデルにないラベルは呼び出し側（`SnapSortModule`）が捨てる

### 追加分の方針

- 既存分と同じ（`Arguments.createMap()` を記録用のフェイクに差し替える。実行手段: junit）。さらに `Arguments.fromList(list)` を、要素を保持するフェイクの `WritableArray`（`ArrayList`）に差し替える。入力の `ReadableMap` / `ReadableArray` は `hasKey` / `isNull` / `getBoolean` / `getArray` / `size` / `getType` / `getString` を持つフェイク（`JavaOnlyMap` / `JavaOnlyArray` が使えればそれでよい）。
- キー名は Codegen 仕様（`src/specs/NativeSnapSort.ts`）と一致していなければならない。
- 対象外: モデルにないラベルを捨てる処理（snap-sort-module.md）、永続化（settings-repository.md）。

### 追加分のテストデータ方針

- 標準 `AutoCaptureSettings`: `enabled = true`、`labels = linkedSetOf("dog","cat")`。

## UT-MAP-015 autoCapture は enabled と labels を JS の型どおりに写す

- **ID**: UT-MAP-015
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

キー名と型、ラベルの並び（入力の `Set` の順）を確認する。

### 前提条件

- 標準 `AutoCaptureSettings`

### 入力

- `Mappers.autoCapture(settings)`

### 期待結果

- `enabled` が Boolean（`true`）、`labels` が文字列の配列 `["dog","cat"]`（`Set` の反復順）
- キーは `enabled` と `labels` の 2 つだけ

## UT-MAP-016 autoCapture は空のラベルを空の配列にし、オフを false にする

- **ID**: UT-MAP-016
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

既定値（オフ・ラベルなし）の写しを確認する。

### 前提条件

- `AutoCaptureSettings()`

### 入力

- `Mappers.autoCapture(settings)`

### 期待結果

- `enabled = false`、`labels = []`（null にならない）

## UT-MAP-017 autoCapture は日本語・空白・記号を含むラベルをそのまま渡す

- **ID**: UT-MAP-017
- **観点**: 文字コード・特殊文字
- **実行手段**: junit
- **理由**: -

### 概要

独自モデルのラベルが加工されないことを確認する。

### 前提条件

- `labels = linkedSetOf("猫", "traffic light", "a,b", "🐱")`

### 入力

- `Mappers.autoCapture(settings)`

### 期待結果

- 配列がその 4 件と同じ順・同じ文字列

## UT-MAP-018 autoCaptureInput は JS の入力を AutoCaptureSettings に変換する

- **ID**: UT-MAP-018
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

`enabled` と `labels` が読み取られ、ラベルの順序が保たれる（`LinkedHashSet`）ことを確認する。

### 前提条件

- 入力: `enabled = true`、`labels = ["dog","cat"]`

### 入力

- `Mappers.autoCaptureInput(map)`

### 期待結果

- `AutoCaptureSettings(true, {"dog","cat"})`。`labels` を列挙すると `dog`, `cat` の順

## UT-MAP-019 autoCaptureInput はキーがない・null の項目を「オフ・ラベルなし」にする

- **ID**: UT-MAP-019
- **観点**: NULL/None処理
- **実行手段**: junit
- **理由**: -

### 概要

欠けた入力で例外にならず、既定値になることを確認する。

### 前提条件

- なし

### 入力

- A: 空のマップ
- B: `enabled = null`、`labels = null`
- C: `enabled = true` のみ（`labels` なし）
- D: `labels = ["dog"]` のみ（`enabled` なし）

### 期待結果

- A: `AutoCaptureSettings(false, {})`
- B: `AutoCaptureSettings(false, {})`
- C: `AutoCaptureSettings(true, {})`
- D: `AutoCaptureSettings(false, {"dog"})`

## UT-MAP-020 autoCaptureInput は文字列でない要素を無視し、重複を 1 つにする

- **ID**: UT-MAP-020
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

`labels` に文字列以外（数値・真偽値・null・マップ）が混ざる、重複がある場合の扱いを確認する。空文字は `Mappers` では除かない（モデルにないラベルとして `SnapSortModule` が捨てる）。

### 前提条件

- なし

### 入力

- A: `["dog", 1, null, true, "cat"]`
- B: `["dog","dog","cat","dog"]`
- C: `["", "dog"]`

### 期待結果

- A: `{"dog","cat"}`（この順）
- B: `{"dog","cat"}`（最初に現れた順）
- C: `{"", "dog"}`

## UT-MAP-021 autoCapture と autoCaptureInput は往復しても内容が変わらない

- **ID**: UT-MAP-021
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

保存して読み出した内容が JS と食い違わないことを、変換の往復で確認する（JS → Kotlin → JS）。

### 前提条件

- 入力: `enabled = true`、`labels = ["dog","cat","猫"]`

### 入力

- `Mappers.autoCapture(Mappers.autoCaptureInput(map))`

### 期待結果

- `enabled = true`、`labels = ["dog","cat","猫"]`（順序・内容とも同じ）
