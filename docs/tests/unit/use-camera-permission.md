# 単体テスト仕様書: useCameraPermission

- 作成日: 2026-12-07
- 対象機能: カメラ撮影（changes/20261207-camera-capture）
- 対象: `src/hooks/useCameraPermission.ts`（`useCameraPermission`: `permission` / `request` / `openSettings`、型 `CameraPermission` = `checking | granted | denied | blocked`）
- インプット: 詳細設計書 7-3（`useCameraPermission()`: `PermissionsAndroid.check` / `request(CAMERA)`。`never_ask_again` は `blocked`。`useForeground` を使う）、basic-design SCR-02（カメラ画面を開いたときに確認・要求し、前面に戻ったときに再確認する。拒否時は OS の設定画面への導線）、requirements-definition 権限

## 1. テスト方針

- React Native Testing Library（`renderHook`）+ Jest（preset `react-native`）で JS のみで実行する（実行手段: jest）。
- `PermissionsAndroid.check` / `request` は `jest.spyOn` で差し替える（`PermissionsAndroid.RESULTS` と `PERMISSIONS.CAMERA` は実物の定数を使う）。`Linking.openSettings` も `jest.spyOn`。
- `useForeground` は `jest.mock('./useForeground')` で、テストごとに true / false を返せるようにする（`rerender` で前面への復帰を再現する。`useForeground` 自体は use-foreground.md）。
- 非同期の確定は `await waitFor(...)` か `await act(async () => {})` で待つ。固定の `sleep` は使わない。
- 対象外: 権限の案内の表示（camera-permission-prompt.md、camera-screen.md）、実際の OS の許可ダイアログ・設定画面（総合）。

## 2. テストデータ方針

- `PermissionsAndroid.check` の戻り値: `true`（許可済み）/ `false`。
- `PermissionsAndroid.request` の戻り値: `'granted'` / `'denied'` / `'never_ask_again'`。reject は `new Error('no activity')`。
- 前面: 既定 true。
- 各テストの前に `jest.clearAllMocks()` と既定の実装の復元を行う。

## 3. テストケース

## UT-UCP-001 最初の状態は checking

- **ID**: UT-UCP-001
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

確認が終わるまで、許可・拒否のどちらでもない状態であることを確認する。

### 前提条件

- `check` が未決着の Promise を返す

### 入力

- `renderHook(() => useCameraPermission())`

### 期待結果

- `result.current.permission` が `'checking'`
- `check` が `PERMISSIONS.CAMERA` で 1 回呼ばれ、`request` はまだ呼ばれない

## UT-UCP-002 許可済みなら granted になり、要求しない

- **ID**: UT-UCP-002
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

最初の確認で許可されていれば、ダイアログを出さないことを確認する。

### 前提条件

- `check` が `true`

### 入力

- `renderHook` → 解決を待つ

### 期待結果

- `permission` が `'granted'`
- `request` が呼ばれない

## UT-UCP-003 未許可なら 1 回だけ要求し、許可されれば granted

- **ID**: UT-UCP-003
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

初回の確認で未許可なら、自動で要求することを確認する。

### 前提条件

- `check` が `false`、`request` が `'granted'`

### 入力

- `renderHook` → 解決を待つ

### 期待結果

- `request` が `PERMISSIONS.CAMERA` で 1 回呼ばれる
- `permission` が `'granted'`

## UT-UCP-004 要求の結果が denied / never_ask_again なら denied / blocked

- **ID**: UT-UCP-004
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

要求の結果（3 種類）から状態への対応を確認する。

### 前提条件

- `check` が `false`。`request` の戻り値を次のとおり（`it.each`）

### 入力

- `'granted'` / `'denied'` / `'never_ask_again'` / 未知の値（`'unknown'` を型アサーションで）

### 期待結果

- `'granted'` / `'denied'` / `'blocked'` / `'denied'`

## UT-UCP-005 request が失敗したら denied になる

- **ID**: UT-UCP-005
- **観点**: 例外ハンドリング
- **実行手段**: jest
- **理由**: -

### 概要

許可ダイアログを出せない場合（Activity がない等）に、例外が漏れず、拒否として扱うことを確認する。

### 前提条件

- `check` が `false`、`request` が `Error('no activity')` で reject

### 入力

- `renderHook` → 解決を待つ。続けて、画面からの再要求として `await result.current.request()` も呼ぶ

### 期待結果

- `permission` が `'denied'`
- 未処理の Promise 拒否・`console.error` がない（`request()` の Promise は reject されず resolve する）

## UT-UCP-006 check が失敗したら denied になる

- **ID**: UT-UCP-006
- **観点**: 例外ハンドリング
- **実行手段**: jest
- **理由**: -

### 概要

権限の確認自体が失敗しても、`checking` のまま固まらないことを確認する。

### 前提条件

- `check` が reject

### 入力

- `renderHook` → 解決を待つ

### 期待結果

- `permission` が `'denied'`
- `request` が呼ばれない。未処理の Promise 拒否がない

## UT-UCP-007 前面に戻ったときは確認だけ行い、勝手に再要求しない

- **ID**: UT-UCP-007
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

初回に要求して拒否された後、アプリがバックグラウンドから戻るたびに、確認はするがダイアログは出さないことを確認する。

### 前提条件

- 初回: `check` が `false`、`request` が `'denied'`（状態 `denied`）

### 入力

- 前面を false → `rerender` → true → `rerender`（2 回繰り返す）。復帰のたびに `check` は `false`

### 期待結果

- 復帰のたびに `check` が 1 回ずつ呼ばれる（合計 初回 + 2 回 = 3 回）
- `request` は初回の 1 回だけ（合計 1 回）
- `permission` は `'denied'` のまま

## UT-UCP-008 OS の設定で許可して戻ると granted になる

- **ID**: UT-UCP-008
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

`denied` / `blocked` の後、設定画面で許可してアプリに戻ったとき、再起動なしで反映されることを確認する。

### 前提条件

- 初回: `check` が `false`、`request` が `'never_ask_again'`（状態 `blocked`）。別ケースは `'denied'`（状態 `denied`）（`it.each`）

### 入力

- 前面を false → true にし、このとき `check` が `true` を返す

### 期待結果

- `permission` が `'granted'`
- `request` は追加で呼ばれない

## UT-UCP-009 バックグラウンドの間は確認しない

- **ID**: UT-UCP-009
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

前面にいないときに確認・要求を始めないことを確認する。

### 前提条件

- `useForeground` が false を返す

### 入力

- `renderHook`

### 期待結果

- `check` / `request` が呼ばれない。`permission` は `'checking'` のまま
- 前面を true にして `rerender` すると、通常どおり確認が行われる（`check` が 1 回）

## UT-UCP-010 前面のままの再描画では確認を繰り返さない

- **ID**: UT-UCP-010
- **観点**: 冪等性
- **実行手段**: jest
- **理由**: -

### 概要

`rerender` だけで `check` が増えないことを確認する。

### 前提条件

- `check` が `true`

### 入力

- `renderHook` → 解決を待つ → `rerender` を 3 回

### 期待結果

- `check` が 1 回だけ。`permission` は `'granted'` のまま

## UT-UCP-011 request を呼ぶと画面から再要求できる

- **ID**: UT-UCP-011
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

`denied` の状態で、利用者が「カメラを許可する」を押したとき（`request()` の直接呼び出し）の挙動を確認する。

### 前提条件

- 初回: `check` が `false`、`request` が `'denied'`。2 回目の `request` は `'granted'`

### 入力

- `await act(() => result.current.request())`

### 期待結果

- `request` が合計 2 回（初回の自動 + 画面からの 1 回）
- `permission` が `'granted'`

## UT-UCP-012 granted の後に取り消されて戻ったときの扱い

- **ID**: UT-UCP-012
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

許可済みで始まり、OS の設定で取り消されて前面に戻ったとき、現在の実装がどうなるかを確認する（実装の挙動の記録。設計 7-3 は「前面に戻ったときの再確認」のみを定めている）。

### 前提条件

- 初回: `check` が `true`（状態 `granted`。この時点で `request` は未実施）

### 入力

- 前面を false → true にし、このとき `check` が `false`、`request` が `'denied'`

### 期待結果

- 復帰時に `check` が 1 回呼ばれる
- 初回に要求していないため、`request` が 1 回呼ばれ、結果の `'denied'` が `permission` に反映される
- （設計 7-3 と整合する。Android は、OS の設定で権限が取り消されるとアプリのプロセスを終了させるため、実際には新しい起動として扱われ、「初めて前面に出たときに 1 回だけ要求する」に当たる）

## UT-UCP-013 openSettings は OS の設定画面を開く

- **ID**: UT-UCP-013
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

`Linking.openSettings` に接続されていること、失敗しても例外が漏れないことを確認する。

### 前提条件

- `Linking.openSettings` が resolve する場合と、reject（`Error('cannot open')`）する場合（`it.each`）

### 入力

- `result.current.openSettings()`

### 期待結果

- `Linking.openSettings` が 1 回呼ばれる
- reject の場合でも、未処理の Promise 拒否・`console.error` がなく、`permission` は変わらない
- 同じ関数インスタンスが再描画でも返る（`useCallback` の安定性: `rerender` の前後で `openSettings` / `request` が同一参照）

## UT-UCP-014 アンマウント後に結果が届いても警告が出ない

- **ID**: UT-UCP-014
- **観点**: 非同期処理
- **実行手段**: jest
- **理由**: -

### 概要

`check` / `request` の決着前にアンマウントしても、状態更新の警告が出ないことを確認する。

### 前提条件

- `check` が外から決着できる Promise。`console.error` を監視

### 入力

- `renderHook` → `unmount()` → `check` を `false` で resolve → `request` を `'granted'` で resolve

### 期待結果

- `console.error`（act 警告・アンマウント済み更新の警告）が呼ばれない
