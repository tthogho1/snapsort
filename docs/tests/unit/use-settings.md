# 単体テスト仕様書: useSettings

- 作成日: 2026-12-06
- 対象機能: 設定と一括処理・送信（changes/20261206-settings-batch-upload）
- 対象: `src/hooks/useSettings.ts`（`useSettings`、`isSettingsComplete`）
- インプット: 詳細設計書 7-3（useSettings: フォーカスのたびに `getSettings`、`isComplete` の条件）、2-3（クラス図）、6-1（`Settings` / `SaveResult` / `FolderInfo` / `ConnectionResult`）

## 1. テスト方針

- React Native Testing Library（`renderHook`）+ Jest（preset `react-native`）で JS のみで実行する（実行手段: jest）。
- TurboModule は `createNativeMock()`（`src/test/mockSnapSort.ts`）を `jest.mock('../src/specs/NativeSnapSort', …)` で差し込む。`getSettings` などの決着は、テストで制御できる `Promise` にする。
- `useFocusEffect` は React Navigation の機能なので、`NavigationContainer` と最小のスクリーン（2 つ）を `wrapper` にして実際のフォーカス・ブラーを起こす（`navigation.navigate` で切り替える）。または `@react-navigation/native` の `useFocusEffect` を、マウント時に実行しアンマウント時にクリーンアップを呼ぶ `useEffect` 相当へ `jest.mock` で置き換えてもよい。どちらの方式でも、フォーカス獲得 = 効果の実行、ブラー = クリーンアップ、として確認する。
- 状態更新は `act` で包む。`console.error` を `jest.spyOn` で監視し、アンマウント後の更新警告がないことを確認する。
- 対象外: 画面での表示と入力（SettingsScreen。App 経由の確認）、ネイティブ側の検証ロジック（SettingsValidator）。

## 2. テストデータ方針

- `EMPTY_SETTINGS`（すべて null）、`COMPLETE_SETTINGS`（フォルダ・リージョン・バケット・ベースフォルダ・ID プール ID あり。`mockSnapSort.ts`）を使う。
- `SettingsInput`: `{ awsRegion: 'ap-northeast-1', bucket: 'snapsort-photos', basePrefix: 'snapsort', identityPoolId: 'ap-northeast-1:1234…', confidenceThreshold: 0.5 }`。
- `SaveResult`: 成功 `{ ok: true, errors: [] }`、失敗 `{ ok: false, errors: [{ field: 'bucket', code: 'V_REQUIRED' }] }`。

## 3. テストケース

## UT-US-001 isSettingsComplete は 5 項目すべてが null でないときだけ true

- **ID**: UT-US-001
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

純粋な関数の真偽を、各項目の欠落ごとに確認する。

### 前提条件

- なし

### 入力

- `null` / `EMPTY_SETTINGS` / `COMPLETE_SETTINGS` / `COMPLETE_SETTINGS` から `targetFolderUri` / `awsRegion` / `bucket` / `basePrefix` / `identityPoolId` を 1 つずつ `null` にしたもの（`it.each`）/ しきい値と `targetFolderName` だけが設定されたもの

### 期待結果

- `false` / `false` / `true` / 5 件とも `false` / `false`

## UT-US-002 空文字は設定済みとして扱う

- **ID**: UT-US-002
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

`isComplete` は null かどうかだけを見る（入力チェックはネイティブの責務）ことを確認する。

### 前提条件

- `COMPLETE_SETTINGS` の `bucket` を `''` にしたもの

### 入力

- `isSettingsComplete(settings)`

### 期待結果

- `true`

## UT-US-003 フォーカスを得たら getSettings を呼んで settings と isComplete を設定する

- **ID**: UT-US-003
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

初期状態と、取得後の状態を確認する。

### 前提条件

- `getSettings` が `COMPLETE_SETTINGS` で resolve する

### 入力

- フォーカスのある画面で `renderHook(() => useSettings())`

### 期待結果

- 取得前: `settings === null`、`isComplete === false`、`loadError === null`
- 取得後: `settings` が取得した値、`isComplete === true`、`loadError === null`
- `getSettings` が 1 回

## UT-US-004 設定がそろっていなければ isComplete は false

- **ID**: UT-US-004
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

未設定の初期状態を確認する。

### 前提条件

- `getSettings` が `EMPTY_SETTINGS` で resolve する

### 入力

- `renderHook(() => useSettings())`

### 期待結果

- `settings` は取得した値（`null` ではない）、`isComplete === false`

## UT-US-005 getSettings が失敗したら loadError を設定し、settings は null のまま

- **ID**: UT-US-005
- **観点**: 例外ハンドリング
- **実行手段**: jest
- **理由**: -

### 概要

reject が握られ、例外が画面に漏れないことを確認する。

### 前提条件

- `getSettings` が `{ code: 'E_UNEXPECTED' }` で reject する

### 入力

- `renderHook(() => useSettings())`

### 期待結果

- `loadError` が reject された値、`settings === null`、`isComplete === false`
- 未処理の Promise 拒否・`console.error` がない
- `reload()` の戻り値は `null`

## UT-US-006 失敗のあとに成功したら loadError を消す

- **ID**: UT-US-006
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

再読み込みの成功で、エラー状態から回復することを確認する。

### 前提条件

- 1 回目の `getSettings` は reject、2 回目は成功

### 入力

- `await act(() => result.current.reload())`

### 期待結果

- `loadError === null`、`settings` が取得した値
- `reload()` の戻り値が `settings`

## UT-US-007 フォーカスを得るたびに読み直す

- **ID**: UT-US-007
- **観点**: 繰り返し処理
- **実行手段**: jest
- **理由**: -

### 概要

別のタブで保存した設定が、戻ってきたとき反映されることを確認する。

### 前提条件

- 1 回目の `getSettings` は `EMPTY_SETTINGS`、2 回目は `COMPLETE_SETTINGS`

### 入力

- 他の画面へ移動（ブラー）→ 元の画面に戻る（フォーカス）

### 期待結果

- `getSettings` が合計 2 回
- 戻った後に `settings` が `COMPLETE_SETTINGS`、`isComplete === true`

## UT-US-008 フォーカスを失った後に決着した取得は状態を更新しない

- **ID**: UT-US-008
- **観点**: 非同期処理
- **実行手段**: jest
- **理由**: -

### 概要

`mounted` フラグ（フォーカス中のみ true）により、ブラー後の遅い解決・拒否が無視されることを確認する。

### 前提条件

- `getSettings` が後から決着できる Promise。`console.error` を監視

### 入力

- A: ブラー → resolve。B: ブラー → reject

### 期待結果

- A・B とも `settings` は `null` のまま、`loadError` も変わらない
- `console.error` が呼ばれない

## UT-US-009 save は saveSettings を呼び、成功したら読み直して結果を返す

- **ID**: UT-US-009
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

保存の成功経路（保存 → 再読込）と戻り値を確認する。

### 前提条件

- `saveSettings` が `{ ok: true, errors: [] }`。保存後の `getSettings` が `COMPLETE_SETTINGS`

### 入力

- `await act(() => result.current.save(input))`

### 期待結果

- `saveSettings` が `input` で 1 回、続いて `getSettings` がもう 1 回（フォーカス時と合わせて合計 2 回）
- 戻り値が `{ ok: true, errors: [] }`
- `settings` が保存後の値に更新される

## UT-US-010 入力エラーのときは読み直さず、エラーをそのまま返す

- **ID**: UT-US-010
- **観点**: エラー出力
- **実行手段**: jest
- **理由**: -

### 概要

`ok=false` のとき、設定が変わっていないので再取得しないことを確認する。

### 前提条件

- `saveSettings` が `{ ok: false, errors: [{ field: 'bucket', code: 'V_REQUIRED' }] }`

### 入力

- `save(input)`

### 期待結果

- 戻り値が同じ `SaveResult`
- `getSettings` の呼び出しが増えない（フォーカス時の 1 回のまま）

## UT-US-011 save の reject（E_BATCH_RUNNING など）はそのまま伝える

- **ID**: UT-US-011
- **観点**: 例外の発生
- **実行手段**: jest
- **理由**: -

### 概要

呼び出し側（SettingsScreen）がトーストを出せるよう、reject を握りつぶさないことを確認する。

### 前提条件

- `saveSettings` が `{ code: 'E_BATCH_RUNNING' }` で reject

### 入力

- `save(input)`

### 期待結果

- `{ code: 'E_BATCH_RUNNING' }` で reject される
- `getSettings` は呼び直されない

## UT-US-012 保存は成功したが読み直しに失敗しても、保存結果は返る

- **ID**: UT-US-012
- **観点**: 例外ハンドリング
- **実行手段**: jest
- **理由**: -

### 概要

`reload` の失敗が `loadError` に入るだけで、`save` 自体は成功扱いのままであることを確認する。

### 前提条件

- `saveSettings` が成功、保存後の `getSettings` が reject

### 入力

- `save(input)`

### 期待結果

- 戻り値が `{ ok: true, errors: [] }`
- `loadError` が設定される

## UT-US-013 pickFolder は選んだら読み直し、取り消しなら読み直さない

- **ID**: UT-US-013
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

`FolderInfo | null` の戻り値と、再取得の有無を確認する。

### 前提条件

- A: `pickTargetFolder` が `{ uri: 'content://tree/new', name: 'new' }`。B: `null`

### 入力

- `pickFolder()`

### 期待結果

- A: 戻り値がその `FolderInfo`、`getSettings` が追加で 1 回呼ばれる
- B: 戻り値が `null`、`getSettings` の追加呼び出しなし

## UT-US-014 pickFolder の reject はそのまま伝え、読み直さない

- **ID**: UT-US-014
- **観点**: 例外の発生
- **実行手段**: jest
- **理由**: -

### 概要

`E_PICK_FAILED` / `E_BATCH_RUNNING` などが呼び出し側へ伝わることを確認する。

### 前提条件

- `pickTargetFolder` が `{ code: 'E_PICK_FAILED' }` / `{ code: 'E_BATCH_RUNNING' }` で reject（`it.each`）

### 入力

- `pickFolder()`

### 期待結果

- 同じ値で reject される。`getSettings` の追加呼び出しなし

## UT-US-015 testConnection は結果をそのまま返し、設定を読み直さない

- **ID**: UT-US-015
- **観点**: 出力の正確性
- **実行手段**: jest
- **理由**: -

### 概要

成功・失敗・reject の伝播を確認する。

### 前提条件

- `testConnection` が `{ ok: true, errorCode: null }` / `{ ok: false, errorCode: 'CREDENTIALS_ERROR' }` / `{ code: 'E_UNEXPECTED' }` で reject（`it.each`）

### 入力

- `testConnection()`

### 期待結果

- 前 2 つ: 同じ `ConnectionResult` を返す。reject は同じ値で reject される
- `getSettings` の追加呼び出しなし

## UT-US-016 関数は再描画しても同じ参照

- **ID**: UT-US-016
- **観点**: 冪等性
- **実行手段**: jest
- **理由**: -

### 概要

`reload` / `save` / `pickFolder` / `testConnection` が状態の更新で変わらないことを確認する（フォーカス効果の再実行を防ぐ）。

### 前提条件

- なし

### 入力

- `rerender` と設定の更新の前後で各関数を比較

### 期待結果

- 4 つとも同一の関数オブジェクト（`toBe`）
- `getSettings` が余分に呼ばれない
