# 単体テスト仕様書: useForeground

- 作成日: 2026-12-07
- 対象機能: カメラ撮影（changes/20261207-camera-capture）
- 対象: `src/hooks/useForeground.ts`（`useForeground`: アプリが前面にある間 true）
- インプット: 詳細設計書 7-3（`useForeground()`: `AppState` が `active` の間 true。カメラ画面と `useCameraPermission` が使う）、basic-design SCR-02（バックグラウンドではカメラを解放する）

## 1. テスト方針

- React Native Testing Library（`renderHook`）+ Jest（preset `react-native`）で JS のみで実行する（実行手段: jest）。
- `AppState` は `jest.spyOn(AppState, 'currentState', 'get')` で初期状態を差し替え、`AppState.addEventListener` を `jest.spyOn` で監視する（登録された `'change'` のコールバックを取り出して `act` の中で呼び、解除（`remove`）の呼び出しも記録する）。
- 対象外: 画面や `useCameraPermission` での利用（camera-screen.md、use-camera-permission.md）。

## 2. テストデータ方針

- `AppState` の状態: `'active'`、`'background'`、`'inactive'`、`'unknown'`、`'extension'`。
- `addEventListener` のモックは `{ remove: jest.fn() }` を返す。

## 3. テストケース

## UT-UFG-001 初期状態は AppState.currentState から決まる

- **ID**: UT-UFG-001
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

最初の描画から正しい値になること（一瞬だけ違う値にならない）を確認する。

### 前提条件

- `AppState.currentState` を次のとおり設定する（`it.each`）

### 入力

- `'active'` / `'background'` / `'inactive'` / `'unknown'`
- `renderHook(() => useForeground())`

### 期待結果

- `result.current` が true / false / false / false（最初の描画の時点）

## UT-UFG-002 変化イベントに追従する

- **ID**: UT-UFG-002
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

`'change'` イベントで true / false が切り替わることを確認する。

### 前提条件

- 初期状態 `'active'`。登録された `'change'` のコールバックを取得する

### 入力

- `'background'` → `'active'` → `'inactive'` → `'active'` の順に、コールバックを `act` の中で呼ぶ

### 期待結果

- `result.current` が false → true → false → true
- 状態更新の警告（`console.error`）が出ない

## UT-UFG-003 同じ状態の通知を繰り返しても変わらない

- **ID**: UT-UFG-003
- **観点**: 冪等性
- **実行手段**: jest
- **理由**: -

### 概要

同じ値の通知で、再描画の過剰な連鎖や誤った切り替えが起きないことを確認する。

### 前提条件

- 初期状態 `'active'`

### 入力

- `'active'` を 3 回通知する。続けて `'background'` を 3 回通知する

### 期待結果

- 前半は true のまま、後半は false のまま
- フックの描画回数が、値が変わった 1 回分（`'background'` の最初の通知）しか増えない

## UT-UFG-004 イベントの購読は 1 回だけ行い、アンマウントで解除する

- **ID**: UT-UFG-004
- **観点**: 非同期処理
- **実行手段**: jest
- **理由**: -

### 概要

リスナーの登録・解除が対になっていて、リークや、アンマウント後の更新警告が出ないことを確認する。

### 前提条件

- `AppState.addEventListener` を監視（`remove` を持つ購読を返す）

### 入力

- `renderHook` → `rerender` を 2 回 → `unmount()` → 保持したコールバックを呼ぶ

### 期待結果

- `addEventListener` が `'change'` で 1 回だけ呼ばれる（再描画で増えない）
- `unmount` で `remove` が 1 回呼ばれる
- アンマウント後にコールバックを呼んでも `console.error` が出ない
