# 単体テスト仕様書: App（ルートとタブ構成）

- 作成日: 2026-12-05
- 改訂日: 2026-12-06（設定と一括処理・送信の機能追加に伴い全面改訂。以前の仮画面（モデル情報の取得と表示）は削除したため、旧ケース UT-APP-001〜011 は廃止し、本書の UT-APP-001〜 に置き換える）
- 改訂日: 2026-12-07（カメラ撮影の機能追加に伴い、カメラのタブが「準備中の仮画面」から実際のカメラ画面になったため、UT-APP-004・005・007 を更新した。他のケースは変更なし）
- 対象機能: 設定と一括処理・送信（changes/20261206-settings-batch-upload）、カメラ撮影（changes/20261207-camera-capture）
- 対象: `src/App.tsx`（`SafeAreaProvider`・`StatusBar`・`NavigationContainer`）、`src/navigation/RootTabs.tsx`（下部タブ ホーム / カメラ / 設定、初期表示 `Home`）、`src/screens/CameraScreen.tsx`（カメラ画面。ルートとの接続のみ。中身は camera-screen.md）
- インプット: 詳細設計書 7-1（画面遷移: 下部タブ `Home` / `Camera` / `Settings`、初期表示は `Home`）、2-1（App は NavigationContainer + RootTabs）、7-2（CameraScreen。権限・撮影・フォルダ未設定の案内）、7-3（`useCameraPermission`: 画面を開いたときに確認する）、basic-design 2-1・2-2・SCR-02

## 1. テスト方針

- React Native Testing Library + Jest（preset `react-native`）で JS のみで実行する（実行手段: jest）。端末・エミュレータは使わない。
- `App` を実際に描画する。ナビゲーション（`@react-navigation/native`・`bottom-tabs`）は実物を使い、タブの切り替えはタブのボタン（`testID`: `tab-home` / `tab-camera` / `tab-settings`）の押下で行う。`react-native-safe-area-context` は `jest.setup.js` の共通モックを使う。
- TurboModule は `createNativeMock()`（`src/test/mockSnapSort.ts`）を `jest.mock('../src/specs/NativeSnapSort', …)` で差し込み、各テストの前に `jest.clearAllMocks()` と既定実装の復元を行う。ホーム画面が起動時に `getSettings` / `getBatchStatus` を呼ぶため、既定は「未設定・実行記録なし」（`EMPTY_SETTINGS`・`null`）。
- カメラのネイティブビュー（`SnapCameraView`）は `jest.setup.js` の共通モック（ホスト要素）を使う。カメラ権限は `PermissionsAndroid.check` / `request` を `jest.spyOn` で差し替える（既定: `check → true`）。
- 各タブの中身（ホーム・設定・カメラの詳細な振る舞い）は、`useBatch` / `useSettings` / `useToast` / `useCameraPermission` / 各コンポーネント・`CameraScreen` の仕様書と、画面を通した確認（__tests__/App.test.tsx）に委ね、ここではルート・タブの構成と、カメラ画面との接続に絞る。
- 対象外: カメラの実際の撮影・プレビュー（`SnapCameraView` のネイティブ側。junit・結合・総合）、ネイティブ側の実装（junit）、実機での表示・操作（総合）。

## 2. テストデータ方針

- 既定のモック: `getSettings → EMPTY_SETTINGS`、`getBatchStatus → null`、`getModelInfo → { name: 'yolo26n-coco', version: '1', numClasses: 80, inputSize: 640 }`、`PermissionsAndroid.check → true`。
- タブの表示名: ホーム / カメラ / 設定。画面タイトル（ヘッダー）: `snapsort` / `カメラ` / `設定`。
- 画面の識別: `home-screen` / `camera-screen` / `settings-screen`（`testID`）。カメラ画面の要素: `camera-preview` / `shutter-button`。

## 3. テストケース

## UT-APP-001 起動時はホーム画面が表示される

- **ID**: UT-APP-001
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

初期タブが `Home` で、他のタブの画面はまだ表示されていないことを確認する。

### 前提条件

- 既定のモック

### 入力

- `render(<App />)`

### 期待結果

- `home-screen` が表示される（`findByTestId`）
- ヘッダーのタイトル `snapsort` が表示される
- `camera-screen` と `settings-screen` は表示されていない

## UT-APP-002 下部に 3 つのタブが、ホーム・カメラ・設定の順で並ぶ

- **ID**: UT-APP-002
- **観点**: 出力の正確性
- **実行手段**: jest
- **理由**: -

### 概要

タブの数・名前・順序・識別子を確認する。

### 前提条件

- 既定のモック

### 入力

- `render(<App />)`

### 期待結果

- タブのラベル `ホーム` / `カメラ` / `設定` が表示される（この順序。`getAllByRole('tab')` または `testID` の並びで確認）
- `tab-home` / `tab-camera` / `tab-settings` の 3 つがあり、他にタブはない（計 3 つ）

## UT-APP-003 初期状態で選択されているのはホームのタブだけ

- **ID**: UT-APP-003
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

選択状態（`accessibilityState.selected`）がホームだけに付くことを確認する。

### 前提条件

- 既定のモック

### 入力

- `render(<App />)`

### 期待結果

- `tab-home` が選択中（`selected = true`）、`tab-camera` と `tab-settings` は選択中でない

## UT-APP-004 カメラのタブを押すとカメラ画面が表示される

- **ID**: UT-APP-004
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

カメラのタブを開くと、準備中の案内ではなく、プレビューと撮影ボタンのあるカメラ画面（SCR-02）が出ることを確認する（2026-12-07 更新。以前は「準備中の画面」）。

### 前提条件

- 既定のモック（フォルダ未設定。カメラ権限は許可済み）

### 入力

- `fireEvent.press(tab-camera)`

### 期待結果

- `camera-screen` が表示される
- `camera-preview` と `shutter-button`（表示名 `撮影`）が表示される
- `カメラは準備中です` と `撮影した写真を対象フォルダに保存する機能は、次のバージョンで追加します。` は表示されない
- ヘッダーのタイトルが `カメラ`
- `tab-camera` が選択中になり、`tab-home` は選択中でなくなる

## UT-APP-005 カメラ画面はタブを開いたときにだけカメラの権限を確認する

- **ID**: UT-APP-005
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

起動時（ホームの表示中）にはカメラの権限を確認・要求せず、カメラのタブを開いたときに確認することを確認する（2026-12-07 更新。以前は「準備中の画面がネイティブを使わない」）。また、カメラ画面を開くだけでは一括処理や設定の操作が起きないことを確認する。

### 前提条件

- ホームの初期取得が完了している。`PermissionsAndroid.request` / `PermissionsAndroid.check` を `jest.spyOn` で監視する（`check` は `true`）。TurboModule のモックの呼び出し履歴を `mockClear` する

### 入力

- ホーム表示中の呼び出しを確認 → `fireEvent.press(tab-camera)` → `camera-screen` の表示を待つ

### 期待結果

- ホーム表示中は `PermissionsAndroid.check` / `request` が呼ばれていない
- カメラのタブを開いた後、`PermissionsAndroid.check` が `PermissionsAndroid.PERMISSIONS.CAMERA` で呼ばれる（1 回）。許可済みのため `request` は呼ばれない
- TurboModule の `startBatch` / `cancelBatch` / `saveSettings` / `pickTargetFolder` / `testConnection` が呼ばれない
- 別ケース（`check` が `false`、`request` が `'denied'`）: `camera-permission` の案内が表示され、`camera-preview` と `shutter-button` は表示されない

## UT-APP-006 設定のタブを押すと設定画面が表示される

- **ID**: UT-APP-006
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

もう一方のタブに切り替わることと、ヘッダーのタイトルを確認する。

### 前提条件

- 既定のモック

### 入力

- `fireEvent.press(tab-settings)`

### 期待結果

- `settings-screen` が表示される
- ヘッダーのタイトルが `設定`
- `tab-settings` が選択中

## UT-APP-007 タブを一巡してホームに戻れる

- **ID**: UT-APP-007
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

ホーム → カメラ → 設定 → ホームの順に切り替えたとき、各画面が表示されることと、各画面がフォーカスで設定を読み直すことを確認する（2026-12-07 更新。カメラ画面も `useSettings` でフォーカス時に設定を読むため、`getSettings` の回数が 1 回増える）。

### 前提条件

- 既定のモック。ホーム初回の `getSettings` 呼び出しは 1 回

### 入力

- `tab-camera` → `tab-settings` → `tab-home` を順に押す

### 期待結果

- 各押下後に `camera-screen` / `settings-screen` / `home-screen` が表示される（それぞれ `findByTestId`）
- `getSettings` の呼び出しが、ホーム初回 1 + カメラ画面初回 1 + 設定画面初回 1 + ホーム再フォーカス 1 = 計 4 回になる（フォーカスのたびに読み直す。useSettings の仕様）。カメラのタブを押した直後は 2 回
- `getBatchStatus` は、バッチの状態を表示・利用する画面のマウント時に 1 回ずつ（ホームと設定で計 2 回。設定画面は実行中の保存・フォルダ変更を止めるため `useBatch` を使う）。カメラ画面は `useBatch` を使わないので増えない。再フォーカスでは呼ばれない（`useBatch` はマウント時のみ）

## UT-APP-008 現在のタブをもう一度押しても画面は変わらない

- **ID**: UT-APP-008
- **観点**: 冪等性
- **実行手段**: jest
- **理由**: -

### 概要

同じタブの連打でも、画面・選択状態が変わらず、エラーにならないことを確認する。

### 前提条件

- 既定のモック。`console.error` を `jest.spyOn` で監視

### 入力

- `tab-home` を 3 回押す。続けて `tab-camera` を 2 回押す

### 期待結果

- ホームのまま表示が変わらない。その後カメラの画面が表示されたままになる
- `console.error` が呼ばれない

## UT-APP-009 ホームの設定を開くボタンから設定タブへ移動できる

- **ID**: UT-APP-009
- **観点**: 組み合わせ
- **実行手段**: jest
- **理由**: -

### 概要

ホームの案内バナーの操作が、ルートのナビゲーションに届くこと（App と画面の接続）を確認する。

### 前提条件

- `getSettings` が `EMPTY_SETTINGS`（設定不足）

### 入力

- `findByTestId('setup-banner-action')` を押す

### 期待結果

- `settings-screen` が表示され、`tab-settings` が選択中になる

## UT-APP-010 ネイティブの取得が失敗しても、アプリは表示とタブ移動を続けられる

- **ID**: UT-APP-010
- **観点**: 例外ハンドリング
- **実行手段**: jest
- **理由**: -

### 概要

起動時の `getSettings` と `getBatchStatus` が reject されても、App が落ちず（エラー境界に頼らない）、タブが使えることを確認する。

### 前提条件

- `getSettings` が `{ code: 'E_UNEXPECTED' }` で reject、`getBatchStatus` も reject。`console.error` を監視

### 入力

- `render(<App />)` → `tab-camera` を押す

### 期待結果

- `home-screen` が表示される（クラッシュしない）
- `camera-screen` に移動できる
- 未処理の Promise 拒否・`console.error` がない

## UT-APP-011 ステータスバーは dark-content で表示する

- **ID**: UT-APP-011
- **観点**: 出力の正確性
- **実行手段**: jest
- **理由**: -

### 概要

`App` が `StatusBar` に `barStyle="dark-content"` を渡していることを確認する。

### 前提条件

- なし

### 入力

- `render(<App />)`

### 期待結果

- `StatusBar` の要素（`UNSAFE_getByType(StatusBar)`）の `barStyle` が `'dark-content'`

## UT-APP-012 アンマウントしても警告や例外が出ない

- **ID**: UT-APP-012
- **観点**: 非同期処理
- **実行手段**: jest
- **理由**: -

### 概要

取得中（`getSettings` / `getBatchStatus` が未決着）にアンマウントし、後で決着しても、状態更新の警告が出ないことを確認する。

### 前提条件

- `getSettings`・`getBatchStatus` が外から決着できる Promise。`console.error` を監視

### 入力

- `render(<App />)` → `unmount()` → 2 つの Promise を resolve

### 期待結果

- `console.error`（act 警告・アンマウント済み更新の警告）が呼ばれない
- 進捗イベントのリスナー（`DeviceEventEmitter`）が 0 件に戻る
