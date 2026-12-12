# 単体テスト仕様書: CameraScreen

- 作成日: 2026-12-07
- 対象機能: カメラ撮影（changes/20261207-camera-capture）
- 対象: `src/screens/CameraScreen.tsx`（`CameraScreen`、`SAVING_TIMEOUT_MS`）
- インプット: 詳細設計書 7-2（CameraScreen: `active = 権限あり && useIsFocused() && useForeground()`。撮影ボタンは `active` でない・カメラが準備完了でない（`cameraReady`）・設定の読み込み中・フォルダ未設定・`saving`・カメラの起動失敗のとき押せない。`cameraReady` は `onCameraReadyChange` で更新し、`active=false`・起動失敗・再起動で false に戻す。`ready=true` で起動失敗も解除。`saving` は `onCaptureResult` で解除、来なければ `SAVING_TIMEOUT_MS`）、1-6（準備完了前の押下の空振り防止）、6-4・6-5（Codegen: `onCaptureResult` / `onCameraError` / `onCameraReadyChange` / コマンド `takePhoto`、レイアウト）、5-3（MSG-002・011・020・021・022・099）、basic-design SCR-02・3-2（権限の案内、フォルダ未設定の案内、トーストはプレビューの上、カメラの再起動ボタン、前面に戻ったとき、カメラ準備完了）

## 更新履歴

| 日付 | 変更内容 | 変更理由 |
|---|---|---|
| 2026-12-07 | 新規作成（UT-CS-001〜026） | カメラ撮影（F-03）の追加 |
| 2026-12-11 | UT-CS-027〜035 を追加。撮影ボタンが押せることを前提とする既存ケース（UT-CS-008〜018・020〜022・025）の前提を「撮影可能な標準状態（`onCameraReadyChange(ready=true)` を受けた後）」に更新。UT-CS-009 に「カメラ準備完了前」の場合を含める。UT-CS-019・021 に、準備完了から無効・解除へ移る前提・期待結果を追記。1 章・2 章に ready の再現方法と状態の定義を追記 | 「カメラ準備完了」イベント `onCameraReadyChange({ ready })` の追加（撮影ボタンは `cameraReady=true` になるまで無効。設計書 1-6・2-4・6-1・6-5・7-2、basic-design SCR-02・3-2 の更新に伴う）。ケース ID は変更・欠番なし |

## 1. テスト方針

- React Native Testing Library + Jest（preset `react-native`）で JS のみで実行する（実行手段: jest）。端末・エミュレータ・実カメラは使わない。
- `SnapCameraView` と `Commands.takePhoto` は `jest.setup.js` の共通モック（`SnapCameraView` は props を持つホスト要素、`Commands.takePhoto` は `jest.fn`）を使う。結果は、プレビュー要素（`testID: camera-preview`）の `props.onCaptureResult` / `props.onCameraError` / `props.onCameraReadyChange` を `act` の中で呼んで再現する（`{ nativeEvent: {...} }` の形。準備完了は `{ nativeEvent: { ready: true } }`）。テストの補助関数 `sendReady(ready)` は、現在マウントされているプレビュー要素に対してこれを行う（再起動で作り直されたときは、新しいプレビュー要素に送る）。
- 周辺の依存は次のとおり差し替える。
  - `useCameraPermission` は `jest.mock('../hooks/useCameraPermission')` で `{ permission, request, openSettings }` を返す関数にする（`request` / `openSettings` は `jest.fn`）。権限フックそのものは use-camera-permission.md で確認する。
  - `useForeground` は `jest.mock` で、テストごとに true / false を返せるようにする（`useForeground.ts` は use-foreground.md）。
  - `@react-navigation/native` の `useIsFocused`（true / false を切り替え可能）と `useNavigation`（`navigate: jest.fn`）は `jest.mock` で差し替える。
  - 設定は実物の `useSettings` を使い、TurboModule は `createNativeMock()`（`src/test/mockSnapSort.ts`）を `jest.mock('../specs/NativeSnapSort', …)` で差し込む（`getSettings` の戻り値で、読み込み中・未設定・設定済みを作る）。`Toast`・`useToast`・`Button`・`SetupBanner` も実物。
- 時間に依存するケース（保存中のタイムアウト、トーストが消える）は `jest.useFakeTimers()` + `act(() => jest.advanceTimersByTime(...))` で進める。固定の `sleep` は使わない。
- 文言の期待値は設計書 5-3 のリテラルで書く。
- 対象外: ネイティブ側（snap-camera-view.md。`CameraState` から `onCameraReadyChange` が送られる条件を含む）、権限の確認と要求の詳細（use-camera-permission.md）、権限の案内の見た目の分岐（camera-permission-prompt.md）、`Toast` / `SetupBanner` 単体、実機での撮影・プレビュー（結合・総合）。

## 2. テストデータ方針

- 設定: `EMPTY_SETTINGS`（フォルダ未設定）、設定済み（`targetFolderUri: 'content://example/tree/primary%3APictures'`）。`getSettings` が未決着の Promise → 読み込み中、reject → `loadError`。
- 撮影結果: `{ ok: true, fileName: 'SNAP_20261207_140509.jpg', errorCode: null }`、`{ ok: false, fileName: null, errorCode: 'E_CAPTURE_FAILED' }` など。
- 標準状態: 権限 `granted`、フォーカスあり、前面、設定済み。ただし `onCameraReadyChange` はまだ受けていない（`cameraReady = false`。撮影ボタンは無効）。
- 撮影可能な標準状態: 標準状態で、設定の読み込み後に `sendReady(true)`（`onCameraReadyChange({ nativeEvent: { ready: true } })`）を受けた後。撮影ボタンが押せることを前提とするケースはこちらを使う（2026-12-11 に、旧「撮影可能な標準状態: 権限 `granted`、フォーカスあり、前面、設定済み」から変更）。
- 各テストの前に `jest.clearAllMocks()`、`jest.useFakeTimers()`、既定のモックを復元する。

## 3. テストケース

### 3-1. 権限の状態ごとの表示

## UT-CS-001 権限を確認している間は何も操作できない

- **ID**: UT-CS-001
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

`permission = 'checking'` のとき、画面の枠だけが表示され、権限の案内ボタン・プレビュー・撮影ボタンが出ないことを確認する。

### 前提条件

- `permission = 'checking'`

### 入力

- `render(<CameraScreen />)`

### 期待結果

- `camera-screen` が表示される
- `camera-permission`・`camera-request`・`camera-open-settings`・`camera-preview`・`shutter-button` が存在しない

## UT-CS-002 権限が拒否されたら説明と「カメラを許可する」を出す

- **ID**: UT-CS-002
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

`denied` のとき、MSG-022 の説明と許可ボタンが出て、押すと `request` が呼ばれることを確認する。プレビューは出さない。

### 前提条件

- `permission = 'denied'`

### 入力

- `render` → `camera-request` を押す

### 期待結果

- `カメラを使用できません。設定でカメラの権限を許可してください` が表示される
- `camera-preview` と `shutter-button` が存在しない
- `request` が 1 回呼ばれ、`openSettings` は呼ばれない

## UT-CS-003 「今後は確認しない」で拒否されたら設定を開くボタンを出す

- **ID**: UT-CS-003
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

`blocked` のとき、`openSettings` に接続されたボタンが出ることを確認する。

### 前提条件

- `permission = 'blocked'`

### 入力

- `render` → `camera-open-settings` を押す

### 期待結果

- MSG-022 の説明が表示される。`camera-request` は存在しない
- `openSettings` が 1 回呼ばれ、`request` は呼ばれない
- `camera-preview` と `shutter-button` が存在しない

## UT-CS-004 権限があればプレビューと撮影ボタンを表示し、案内は出さない

- **ID**: UT-CS-004
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

`granted` の標準状態の表示を確認する（準備完了の前でも表示される。有効・無効は UT-CS-027〜）。

### 前提条件

- 標準状態（`onCameraReadyChange` はまだ受けていなくてよい）

### 入力

- `render`（設定の読み込みを待つ）

### 期待結果

- `camera-preview`・`shutter-button`（表示名 `撮影`）が表示される
- `camera-permission` は存在しない
- `camera-folder-banner` は存在しない（フォルダ設定済み）

## UT-CS-005 権限が後から許可されたらプレビューに切り替わる

- **ID**: UT-CS-005
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

`denied` から `granted` に変わったとき（設定画面で許可して戻った場合など）、案内がプレビューに置き換わることを確認する。

### 前提条件

- 初め `permission = 'denied'`

### 入力

- モックの `permission` を `'granted'` に変えて `rerender`

### 期待結果

- `camera-permission` が消え、`camera-preview` と `shutter-button` が表示される

### 3-2. active の条件

## UT-CS-006 active は権限・フォーカス・前面のすべてがそろったときだけ true

- **ID**: UT-CS-006
- **観点**: 組み合わせ
- **実行手段**: jest
- **理由**: -

### 概要

プレビューに渡す `active` を、フォーカスと前面の組み合わせで確認する（権限なしはプレビュー自体が出ない。UT-CS-001〜003）。

### 前提条件

- `permission = 'granted'`

### 入力

- （フォーカス, 前面）= (true, true) / (true, false) / (false, true) / (false, false)（`it.each`）

### 期待結果

- `camera-preview` の `props.active` が true / false / false / false

## UT-CS-007 タブを離れて戻ると active が false → true に変わる

- **ID**: UT-CS-007
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

フォーカスの変化とアプリのバックグラウンド化に追従して `active` が切り替わることを確認する。

### 前提条件

- 標準状態（`active = true`）

### 入力

- フォーカスを false → `rerender` → true → `rerender`。続けて前面を false → `rerender` → true → `rerender`

### 期待結果

- `active` が true → false → true → false → true と変わる
- 切り替え中にプレビュー要素が作り直されない（同じインスタンスのまま）

### 3-3. 撮影ボタン

## UT-CS-008 撮影ボタンは条件がそろえば押せる

- **ID**: UT-CS-008
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

撮影可能な標準状態で、無効になっていないことを確認する。

### 前提条件

- 撮影可能な標準状態（設定済み。`onCameraReadyChange(ready=true)` を受けた後）

### 入力

- `render` → 設定の読み込みを待つ → `sendReady(true)`

### 期待結果

- `shutter-button` が有効（`accessibilityState.disabled` が偽）。表示名 `撮影`

## UT-CS-009 撮影ボタンは条件ごとに押せない

- **ID**: UT-CS-009
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

無効になる条件を 1 つずつ確認する。

### 前提条件

- 次の各場合（`it.each`）。他の条件は撮影可能な標準状態（`onCameraReadyChange(ready=true)` を受けた後。ただし「カメラ準備完了前」の場合は受けない）
  - 設定の読み込み中（`getSettings` が未決着）
  - フォルダ未設定（`EMPTY_SETTINGS`）
  - フォーカスなし
  - 前面でない
  - 保存中（撮影ボタンを 1 回押した直後）
  - カメラの起動失敗（`onCameraError` を受けた後）
  - 設定の読み込みに失敗（`getSettings` が reject。フォルダ未設定と同じ扱い）
  - カメラ準備完了前（`onCameraReadyChange` をまだ受けていない。詳細は UT-CS-027）

### 入力

- `render` → 各条件を作る → `shutter-button` を押す（`fireEvent.press`）

### 期待結果

- 各場合で `shutter-button` が無効（`accessibilityState.disabled` が真）
- 押しても `Commands.takePhoto` が呼ばれない（保存中の場合は、最初の 1 回の呼び出しのみ）

## UT-CS-010 撮影ボタンを押すと takePhoto を呼び、保存中の表示にする

- **ID**: UT-CS-010
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

押下で、ネイティブのコマンドが 1 回呼ばれ、結果が来るまで「保存しています…」になることを確認する。

### 前提条件

- 撮影可能な標準状態（設定済み。`onCameraReadyChange(ready=true)` を受けた後）

### 入力

- `shutter-button` を押す

### 期待結果

- `Commands.takePhoto` が 1 回、第 1 引数は `camera-preview` の ref（プレビューのインスタンス）で呼ばれる
- ボタンの表示名が `保存しています…`、無効

## UT-CS-011 保存中の連打では takePhoto を 1 回しか呼ばない

- **ID**: UT-CS-011
- **観点**: 冪等性
- **実行手段**: jest
- **理由**: -

### 概要

結果が来る前に何度押しても、撮影の要求が増えないことを確認する。

### 前提条件

- 撮影可能な標準状態（`onCameraReadyChange(ready=true)` を受けた後）

### 入力

- `shutter-button` を同じ `act` の中で 3 回押す

### 期待結果

- `Commands.takePhoto` が 1 回

### 3-4. 結果の表示と保存中の解除

## UT-CS-012 保存できたら MSG-020 とファイル名を表示し、ボタンを戻す

- **ID**: UT-CS-012
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

成功の結果で、通常の（エラーでない）トーストが出ることと、保存中が解除されることを確認する。

### 前提条件

- 撮影可能な標準状態（`onCameraReadyChange(ready=true)` を受けた後）。撮影ボタンを押して保存中にしておく

### 入力

- `onCaptureResult({ nativeEvent: { ok: true, fileName: 'SNAP_20261207_140509.jpg', errorCode: null } })`

### 期待結果

- `toast` に `保存しました（次回の処理で分類・送信します）: SNAP_20261207_140509.jpg` が表示される（通常の表示。エラー表示ではない）
- ボタンの表示名が `撮影` に戻り、有効になる（`cameraReady` は保存結果では変わらず true のまま）
- 続けてもう一度押すと `Commands.takePhoto` が 2 回目として呼ばれる

## UT-CS-013 失敗の結果はエラーコードに応じた文言をエラー表示で出す

- **ID**: UT-CS-013
- **観点**: エラー出力
- **実行手段**: jest
- **理由**: -

### 概要

撮影のエラーコードごとの文言と、保存中が解除されることを確認する。

### 前提条件

- 撮影可能な標準状態（`onCameraReadyChange(ready=true)` を受けた後）。保存中にしておく

### 入力

- `onCaptureResult({ nativeEvent: { ok: false, fileName: null, errorCode } })`（`it.each`）
  - `E_CAPTURE_FAILED` → `撮影に失敗しました。もう一度お試しください`（MSG-021）
  - `E_CAMERA_UNAVAILABLE` → `カメラを使用できません。設定でカメラの権限を許可してください`（MSG-022）
  - `E_FOLDER_NOT_SET` → `撮影するには、設定画面で保存先フォルダを選んでください`（MSG-002）
  - `FOLDER_PERMISSION_LOST` → `対象フォルダにアクセスできません。設定画面でフォルダを選び直してください`（MSG-011）
  - `null` / `'UNKNOWN_CODE'` → `予期しないエラーが発生しました`（MSG-099）

### 期待結果

- `toast` に上記の文言がエラー表示（エラーの種別）で出る
- ボタンの表示名が `撮影`、有効に戻る

## UT-CS-014 ok なのにファイル名がない結果はエラーとして扱う

- **ID**: UT-CS-014
- **観点**: NULL/None処理
- **実行手段**: jest
- **理由**: -

### 概要

`ok = true` で `fileName` が null・空のとき、「保存しました: null」のような表示にならないことを確認する。

### 前提条件

- 撮影可能な標準状態（`onCameraReadyChange(ready=true)` を受けた後）。保存中

### 入力

- `{ ok: true, fileName: null, errorCode: null }` / `{ ok: true, fileName: '', errorCode: null }`（`it.each`）

### 期待結果

- `toast` は `予期しないエラーが発生しました`（MSG-099）のエラー表示
- `保存しました` を含む表示が出ない。保存中は解除される

## UT-CS-015 結果が来なければ SAVING_TIMEOUT_MS で保存中を解除する

- **ID**: UT-CS-015
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

`SAVING_TIMEOUT_MS`（15000 ms）の境界で、保存中が解除されることを確認する。

### 前提条件

- 撮影可能な標準状態（`onCameraReadyChange(ready=true)` を受けた後）。`jest.useFakeTimers()`。撮影ボタンを押して保存中にする

### 入力

- `advanceTimersByTime(SAVING_TIMEOUT_MS - 1)` → 確認 → `advanceTimersByTime(1)` → 確認

### 期待結果

- `SAVING_TIMEOUT_MS` が `15000`
- 14999 ms 時点では、表示名 `保存しています…`・無効のまま
- 15000 ms 時点で、表示名 `撮影`・有効に戻る。トーストは出ない

## UT-CS-016 結果を受けたらタイムアウトの解除は働かない

- **ID**: UT-CS-016
- **観点**: 非同期処理
- **実行手段**: jest
- **理由**: -

### 概要

結果で保存中が解除されたあとにタイマーが残っていて、次の撮影を勝手に解除しないことを確認する。

### 前提条件

- 撮影可能な標準状態（`onCameraReadyChange(ready=true)` を受けた後）。1 回目の撮影を押し、5000 ms 後に結果を返す。続けて 2 回目を押す

### 入力

- 2 回目を押した時点から `advanceTimersByTime(SAVING_TIMEOUT_MS - 1)`、さらに 1

### 期待結果

- 2 回目の保存中は、2 回目を押した時点から数えて 15000 ms まで続く（1 回目のタイマーで早く解除されない）

## UT-CS-017 アンマウントしても警告が出ない

- **ID**: UT-CS-017
- **観点**: 非同期処理
- **実行手段**: jest
- **理由**: -

### 概要

保存中・トースト表示中にアンマウントし、その後タイマーが進んでも、状態更新の警告が出ないことを確認する。

### 前提条件

- 撮影可能な標準状態（`onCameraReadyChange(ready=true)` を受けた後）。`console.error` を監視。保存中にする

### 入力

- `unmount()` → `advanceTimersByTime(SAVING_TIMEOUT_MS)`。別ケースで結果トースト表示中に `unmount()` → `advanceTimersByTime(3000)`

### 期待結果

- `console.error` が呼ばれない

## UT-CS-018 結果のトーストは 3 秒で消える

- **ID**: UT-CS-018
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

結果のメッセージが数秒で消えること、続けた結果で表示が入れ替わることを確認する。

### 前提条件

- 撮影可能な標準状態（`onCameraReadyChange(ready=true)` を受けた後）

### 入力

- 成功の結果 → `advanceTimersByTime(2999)` → 確認 → `advanceTimersByTime(1)` → 確認。別ケースで、成功（`SNAP_..._1.jpg`）の 1 秒後に失敗の結果

### 期待結果

- 2999 ms 時点では `toast` が表示され、3000 ms 時点で消える
- 続けた結果では、新しい結果の文言に置き換わる（古い文言は表示されない）。置き換えた時点から 3 秒で消える

### 3-5. カメラの起動失敗と再起動

## UT-CS-019 onCameraError でエラー表示・再起動ボタン・撮影ボタンの無効化

- **ID**: UT-CS-019
- **観点**: エラー出力
- **実行手段**: jest
- **理由**: -

### 概要

カメラを起動できなかったとき、コードに応じた文言を出し、再起動ボタンを出すことを確認する。準備完了を受けて撮影ボタンが有効だった状態からでも、無効に戻る（UT-CS-032 も参照）。

### 前提条件

- 撮影可能な標準状態（`onCameraReadyChange(ready=true)` を受けた後で、撮影ボタンが有効）。`camera-restart` は存在しない

### 入力

- `onCameraError({ nativeEvent: { code, message: 'no camera' } })`（`it.each`）: `E_CAMERA_UNAVAILABLE` / `'UNKNOWN_CODE'`

### 期待結果

- `toast` が MSG-022 の文言 / MSG-099 の文言（エラー表示）
- `camera-restart`（表示名 `カメラを再起動`）が表示される
- `shutter-button` が無効

## UT-CS-020 「カメラを再起動」でプレビューが作り直され、再起動ボタンが消える

- **ID**: UT-CS-020
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

再起動で、ネイティブのビューを新しくマウントし直す（`key` が変わる）ことと、失敗の表示が解除されることを確認する。再起動直後は準備完了前のため撮影ボタンは無効で、新しいプレビューから `ready=true` を受けて有効に戻る（UT-CS-033）。

### 前提条件

- 撮影可能な標準状態（`onCameraReadyChange(ready=true)` を受けた後）。`onCameraError` を受けた後

### 入力

- `camera-restart` を押す → 新しいプレビューに `sendReady(true)`

### 期待結果

- 旧 `SnapCameraView` が unmount され、新しいインスタンスが mount される（インスタンスの同一性、またはモックの mount 回数で確認する）
- `camera-restart` が消える
- 新しいプレビューから `ready=true` を受けた後に、`shutter-button` が有効に戻る（`active = true` の場合）
- 新しいプレビューの `active` が true
- 再び押すたびに、プレビューが再度作り直される（2 回目の再起動でもさらに作り直される）

## UT-CS-021 active が戻ったら失敗の表示を解除する

- **ID**: UT-CS-021
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

タブを離れて戻る・バックグラウンドから戻るなど、カメラが新しく起動する場面で、前回の失敗の表示が残らないことを確認する。撮影ボタンは、`active` が戻ってもすぐには有効にならず、`ready=true` を受けてから有効になる（UT-CS-031）。

### 前提条件

- 撮影可能な標準状態（`onCameraReadyChange(ready=true)` を受けた後）。`onCameraError` を受けた後（再起動ボタンあり・撮影ボタン無効）

### 入力

- 場合（`it.each`）: フォーカス false → true / 前面 false → true
- 別ケース: フォーカスが false の間は（`active = false`）、失敗の表示が残っている

### 期待結果

- `active` が true に戻った時点で `camera-restart` が消える
- `active` が戻った後、`sendReady(true)` を受けた時点で `shutter-button` が有効になる
- 離れている間（`active = false`）は、表示が残ったまま（戻るまで解除されない）
- 解除後に再び `onCameraError` を受ければ、再度、再起動ボタンが出てエラー表示が出る

## UT-CS-022 起動に失敗していても再起動後の撮影結果は通常どおり扱う

- **ID**: UT-CS-022
- **観点**: 組み合わせ
- **実行手段**: jest
- **理由**: -

### 概要

起動失敗 → 再起動 → 準備完了 → 撮影 → 成功の一連で、状態が引きずられないことを確認する。

### 前提条件

- 撮影可能な標準状態（`onCameraReadyChange(ready=true)` を受けた後）

### 入力

- `onCameraError` → `camera-restart` を押す → 新しいプレビューに `sendReady(true)` → `shutter-button` を押す → 成功の結果

### 期待結果

- `Commands.takePhoto` が新しいプレビューの ref で 1 回呼ばれる
- 成功のトースト（MSG-020 とファイル名）が出る。再起動ボタンは出ない

### 3-6. フォルダ未設定の案内

## UT-CS-023 フォルダ未設定なら MSG-002 の案内と「設定を開く」を表示する

- **ID**: UT-CS-023
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

案内が出る条件（読み込み済みかつ未設定）と、出ない条件（設定済み・読み込み中）を確認する。

### 前提条件

- 各場合（`it.each`）: フォルダ未設定（`EMPTY_SETTINGS`）/ 設定済み / `getSettings` 未決着（読み込み中）/ `getSettings` が reject

### 入力

- `render` → 読み込みの完了を待つ

### 期待結果

- 未設定: `camera-folder-banner` が表示され、`撮影するには、設定画面で保存先フォルダを選んでください`（MSG-002）、`camera-folder-banner-action`（表示名 `設定を開く`）がある
- 設定済み: 表示されない
- 読み込み中: 表示されない（案内が一瞬出てすぐ消える、を避ける）
- 読み込み失敗: 表示される（フォルダが使えるか分からないため。撮影ボタンは無効）

## UT-CS-024 「設定を開く」で設定画面へ移動する

- **ID**: UT-CS-024
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

案内のボタンが、ナビゲーションの `navigate('Settings')` に接続されていることを確認する。

### 前提条件

- フォルダ未設定の標準状態

### 入力

- `camera-folder-banner-action` を押す

### 期待結果

- `navigation.navigate` が `'Settings'` で 1 回呼ばれる

### 3-7. レイアウト

## UT-CS-025 トーストはプレビュー領域の中にあり、撮影ボタンの領域にはない

- **ID**: UT-CS-025
- **観点**: 出力の正確性
- **実行手段**: jest
- **理由**: -

### 概要

トーストが撮影ボタンに重なって押せなくなる不具合（フェーズ3 の T12 で発見）が再発しないよう、要素の親子関係を確認する。

### 前提条件

- 撮影可能な標準状態（`onCameraReadyChange(ready=true)` を受けた後）。トーストが表示された状態（成功の結果を 1 回返す）

### 入力

- 要素ツリーの確認（`getByTestId('toast')` の祖先）

### 期待結果

- `toast` と `camera-preview` が同じ親（プレビュー領域の `View`）の子孫にある
- `shutter-button` はその親の子孫に含まれない（トーストと別の領域）
- 保存中でない状態では、トーストが出ていても `shutter-button` が有効なまま押せる

## UT-CS-026 権限のない画面ではプレビューもトーストも出さない

- **ID**: UT-CS-026
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

権限がない（`denied` / `blocked` / `checking`）間は、ネイティブのビューをマウントしないこと（カメラを起動しない）を確認する。

### 前提条件

- `permission` が `'checking'` / `'denied'` / `'blocked'`（`it.each`）

### 入力

- `render`

### 期待結果

- `UNSAFE_queryByType(SnapCameraView)` が null（モックの `SnapCameraView` がマウントされない）
- `toast` が存在しない
- `getSettings` の取得は行われてもよい（表示には影響しない）

## カメラ準備完了イベント（2026-12-11 追加）

### 3-8. 撮影ボタンと cameraReady

## UT-CS-027 カメラ準備完了を受けるまで撮影ボタンは無効で、押しても撮影しない

- **ID**: UT-CS-027
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

他の条件がすべてそろっていても、`onCameraReadyChange` を受けるまでは撮影ボタンが無効であり、押下が空振り（`takePhoto` の呼び出し）にならないことを確認する。

### 前提条件

- 標準状態（権限 `granted`、フォーカスあり、前面、設定済み）。`onCameraReadyChange` はまだ受けていない

### 入力

- `render` → 設定の読み込みを待つ → `shutter-button` を押す（`fireEvent.press`）

### 期待結果

- `camera-preview` が表示され、`props.active` が true（カメラの起動は始まっている）
- `shutter-button` が無効（`accessibilityState.disabled` が真）。表示名は `撮影`（`保存しています…` ではない）
- `Commands.takePhoto` が呼ばれない。トーストも出ない

## UT-CS-028 ready=true を受けたら撮影ボタンが有効になり、押せる

- **ID**: UT-CS-028
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

`onCameraReadyChange({ ready: true })` で撮影ボタンが有効になり、押すと撮影が始まることを確認する。

### 前提条件

- 標準状態（UT-CS-027 と同じ。`cameraReady = false`）

### 入力

- `sendReady(true)` → `shutter-button` を押す

### 期待結果

- `sendReady(true)` の直後に `shutter-button` が有効
- 押すと `Commands.takePhoto` が 1 回呼ばれ、表示名が `保存しています…`・無効になる

## UT-CS-029 ready=false を受けたら撮影ボタンが無効に戻る

- **ID**: UT-CS-029
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

準備完了のあと、ネイティブからカメラが閉じた（`ready=false`）と通知されたら、撮影ボタンが無効に戻り、再び `ready=true` を受けたら有効に戻ることを確認する。

### 前提条件

- 撮影可能な標準状態（`onCameraReadyChange(ready=true)` を受けた後で、撮影ボタンが有効）

### 入力

- `sendReady(false)` → `shutter-button` を押す → `sendReady(true)`

### 期待結果

- `sendReady(false)` の後、`shutter-button` が無効。押しても `Commands.takePhoto` が呼ばれない
- `camera-preview` はそのまま（作り直されない）。`camera-restart` は出ない（起動失敗ではない）
- `sendReady(true)` の後、`shutter-button` が有効に戻る

## UT-CS-030 ready=true を受けたら起動失敗の表示を解除し、再起動ボタンを消す

- **ID**: UT-CS-030
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

起動失敗（`onCameraError`）の表示が出ている状態で、カメラが実際に開いた（`ready=true`）場合に、失敗の表示を残さないことを確認する（例: 初回の起動失敗の後、自動の再試行で開いた場合）。

### 前提条件

- 標準状態。`onCameraError`（`E_CAMERA_UNAVAILABLE`）を受けた後（`camera-restart` が表示され、撮影ボタンが無効）

### 入力

- 場合（`it.each`）: `sendReady(true)` / `sendReady(false)`

### 期待結果

- `ready=true` の場合: `camera-restart` が消え、`shutter-button` が有効になる
- `ready=false` の場合: `camera-restart` が表示されたまま、`shutter-button` は無効のまま（失敗の解除は `ready=true` のときだけ）
- どちらの場合もプレビューは作り直されない（同じインスタンス）

## UT-CS-031 active が false になったら撮影ボタンを無効に戻し、戻っても ready を受けるまで無効

- **ID**: UT-CS-031
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

タブを離れる・バックグラウンドに入ると `active=false` になり、`cameraReady` が false に戻ること（ネイティブの unbind が `ready=false` を送る前でも、JS 側で無効に戻す）、および `active` が true に戻ってもネイティブが `ready=true` を送るまでは有効にならないことを確認する。

### 前提条件

- 撮影可能な標準状態（`onCameraReadyChange(ready=true)` を受けた後で、撮影ボタンが有効）

### 入力

- 場合（`it.each`）: フォーカス false → `rerender` / 前面 false → `rerender`
- 続けて、フォーカス（または前面）を true に戻す → `rerender` → `sendReady(true)`

### 期待結果

- `active=false` になった時点で `shutter-button` が無効（ネイティブから `ready=false` を受けなくても）
- `active` が true に戻った直後は、`shutter-button` が無効のまま（前回の ready を引きずらない）。押しても `Commands.takePhoto` が呼ばれない
- `sendReady(true)` の後、`shutter-button` が有効に戻る
- プレビュー要素は作り直されない（同じインスタンス）

## UT-CS-032 onCameraError を受けたら撮影ボタンが無効になり、ready で戻る

- **ID**: UT-CS-032
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

準備完了の後に `onCameraError` を受けた場合、`cameraReady` が false に戻り、起動失敗の表示と合わせて撮影ボタンが無効になることを確認する。その後 `ready=true` を受けて初めて有効に戻る。

### 前提条件

- 撮影可能な標準状態（`onCameraReadyChange(ready=true)` を受けた後で、撮影ボタンが有効）

### 入力

- `onCameraError({ nativeEvent: { code: 'E_CAMERA_UNAVAILABLE', message: 'no camera' } })` → `sendReady(true)`

### 期待結果

- `onCameraError` の後、`shutter-button` が無効、`camera-restart` が表示される
- `sendReady(true)` の後、`camera-restart` が消え、`shutter-button` が有効になる（UT-CS-030 と整合）

## UT-CS-033 「カメラを再起動」を押すと撮影ボタンが無効に戻り、新しいプレビューの ready で有効になる

- **ID**: UT-CS-033
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

再起動ボタンの押下で `cameraReady` が false に戻る（新しいネイティブビューが開くまで撮影できない）ことを確認する。古いプレビューからの遅れた `ready` 通知では有効にならない。

### 前提条件

- 撮影可能な標準状態（`onCameraReadyChange(ready=true)` を受けた後）。`onCameraError` を受けた後（再起動ボタンあり）

### 入力

- `camera-restart` を押す → `shutter-button` を押す → 新しいプレビューに `sendReady(true)` → `shutter-button` を押す

### 期待結果

- 再起動直後は `camera-restart` が消えているが、`shutter-button` は無効。1 回目の押下では `Commands.takePhoto` が呼ばれない
- 新しいプレビューの `sendReady(true)` の後、`shutter-button` が有効になり、2 回目の押下で `Commands.takePhoto` が新しいプレビューの ref で 1 回呼ばれる

## UT-CS-034 ready=true でも、他の無効条件があれば撮影ボタンは無効のまま

- **ID**: UT-CS-034
- **観点**: 組み合わせ
- **実行手段**: jest
- **理由**: -

### 概要

`cameraReady` は撮影ボタンを有効にする条件の 1 つにすぎず、`ready=true` だけで有効にならないことを確認する（UT-CS-009 の各条件と `cameraReady` の組み合わせ）。保存中に `ready` が通知されても保存中の状態は変わらない。

### 前提条件

- 各場合（`it.each`）。いずれも `sendReady(true)` を受けた後
  - 設定の読み込み中（`getSettings` が未決着）
  - フォルダ未設定（`EMPTY_SETTINGS`）
  - 設定の読み込みに失敗（reject）
  - 保存中（撮影ボタンを押した直後に、さらに `sendReady(true)` を受ける）

### 入力

- `render` → 各条件を作る → `sendReady(true)` → `shutter-button` を押す

### 期待結果

- 各場合で `shutter-button` が無効のまま（保存中は表示名 `保存しています…`）
- 押しても `Commands.takePhoto` が呼ばれない（保存中の場合は、最初の 1 回のみ）

## UT-CS-035 同じ ready の繰り返しでも状態が変わらない

- **ID**: UT-CS-035
- **観点**: 冪等性
- **実行手段**: jest
- **理由**: -

### 概要

`ready=true` が続けて届いても、`ready=false` が続けて届いても、表示が崩れない（余計な再描画でプレビューが作り直されない、保存中が解除されない）ことを確認する。

### 前提条件

- 標準状態

### 入力

- `sendReady(true)` → `sendReady(true)` → 撮影ボタンを押す（保存中）→ `sendReady(true)` → `sendReady(false)` → `sendReady(false)`

### 期待結果

- 最初の 2 回の後も `shutter-button` は有効。押すと `Commands.takePhoto` が 1 回
- 保存中の `sendReady(true)` で、表示名 `保存しています…` が維持される（保存中が解除されない）
- `sendReady(false)` を 2 回受けても `shutter-button` は無効のまま。`camera-restart` は出ず、プレビューは作り直されない
