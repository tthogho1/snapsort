# 単体テスト仕様書: CameraPermissionPrompt

- 作成日: 2026-12-07
- 対象機能: カメラ撮影（changes/20261207-camera-capture）
- 対象: `src/components/CameraPermissionPrompt.tsx`（props: `permission`（`'checking' | 'denied' | 'blocked'`）、`onRequest`、`onOpenSettings`）
- インプット: 詳細設計書 7-2（CameraPermissionPrompt: 権限がないときの説明と操作）、7-3（`useCameraPermission` の状態: `blocked` は設定画面でしか許可できない）、5-3（MSG-022）、basic-design SCR-02（拒否時は説明と OS の設定画面への導線）

## 1. テスト方針

- React Native Testing Library + Jest（preset `react-native`）で JS のみで実行する（実行手段: jest）。モックは不要。`onRequest` / `onOpenSettings` は `jest.fn()`。
- 表示の分岐だけを見る。権限の確認・要求そのもの（use-camera-permission.md）、画面全体での表示（camera-screen.md）は対象外。
- 文言の期待値は設計書 5-3 のリテラルで書く。

## 2. テストデータ方針

- MSG-022: `カメラを使用できません。設定でカメラの権限を許可してください`。
- ボタンの表示名: `denied` は `カメラを許可する`（`testID: camera-request`）、`blocked` は `設定を開く`（`testID: camera-open-settings`）。コンテナは `testID: camera-permission`。

## 3. テストケース

## UT-CPP-001 checking では何も表示しない

- **ID**: UT-CPP-001
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

確認中に、説明やボタンが一瞬出ないこと（ちらつき防止）を確認する。

### 前提条件

- なし

### 入力

- `render(<CameraPermissionPrompt permission="checking" … />)`

### 期待結果

- 何も描画されない（`toJSON()` が null）
- `camera-permission`・`camera-request`・`camera-open-settings` が存在しない

## UT-CPP-002 denied では説明と「カメラを許可する」ボタンを表示する

- **ID**: UT-CPP-002
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

もう一度システムの許可ダイアログを出せる状態の表示を確認する。

### 前提条件

- なし

### 入力

- `render(<CameraPermissionPrompt permission="denied" … />)` → `camera-request` を押す

### 期待結果

- MSG-022 の文言が表示される
- ボタンは 1 つだけ: 表示名 `カメラを許可する`（`camera-request`）。`camera-open-settings` は存在しない
- 押すと `onRequest` が 1 回、`onOpenSettings` は呼ばれない

## UT-CPP-003 blocked では説明と「設定を開く」ボタンを表示する

- **ID**: UT-CPP-003
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

「今後は確認しない」で拒否された状態では、OS の設定画面への導線になることを確認する。

### 前提条件

- なし

### 入力

- `render(<CameraPermissionPrompt permission="blocked" … />)` → `camera-open-settings` を押す

### 期待結果

- MSG-022 の文言が表示される
- ボタンは 1 つだけ: 表示名 `設定を開く`（`camera-open-settings`）。`camera-request` は存在しない
- 押すと `onOpenSettings` が 1 回、`onRequest` は呼ばれない

## UT-CPP-004 描画しただけでは操作のコールバックを呼ばない

- **ID**: UT-CPP-004
- **観点**: 冪等性
- **実行手段**: jest
- **理由**: -

### 概要

表示・再描画で、利用者の操作なしに権限の要求や設定画面の起動が起きないことを確認する。

### 前提条件

- なし

### 入力

- `denied` → `blocked` → `denied` と `rerender` する

### 期待結果

- `onRequest` / `onOpenSettings` が一度も呼ばれない
- 各状態で、上記のボタンの表示が切り替わる（前の状態のボタンが残らない）
