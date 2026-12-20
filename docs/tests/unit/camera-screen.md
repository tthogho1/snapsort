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

## 自動撮影（O-05。2026-12-20 追加）

- 対象機能: 自動撮影（changes/20261220-auto-capture）
- 対象: `src/screens/CameraScreen.tsx` の自動撮影の行（`Switch`・「対象を選ぶ」ボタン・対象ラベルの表示・状態の表示）、`SnapCameraView` へ渡す `autoCapture` / `targetLabels` / `threshold`、`onAutoCaptureStatus`、`onCaptureResult` の `trigger='auto'` の扱い、`autoOn`・`autoSaving`、`LabelPicker` の開閉と保存、MSG-028
- インプット: 詳細設計書 7-2（CameraScreen: `autoOn = 保存値 enabled && 対象ラベルあり && フォルダ設定済み && 設定の読み込み完了`。`SnapCameraView` に `autoCapture=autoOn`・`targetLabels`・`threshold`（設定のしきい値、未読込なら `THRESHOLD_DEFAULT`）を渡す。状態は `onAutoCaptureStatus` で更新し、`active` か `autoOn` が false になったら `off` に戻す。`trigger='auto'` の `onCaptureResult` は `saving` を解除しない。撮影ボタンは自動撮影の保存中（状態 `saving`）も押せない）、7-3（useAutoCapture）、6-1（`CaptureResult.trigger` / `label`、`AutoCaptureStatus`）、5-3（MSG-023〜029、012、099）、basic-design SCR-02。コードレビュー（tasklist）: 自動撮影の保存中は撮影ボタンを押せなくする、保存の失敗は MSG-028

### 追加分の方針

- 既存分と同じく React Native Testing Library + Jest で JS のみで実行する（実行手段: jest）。周辺の依存（権限・前面・フォーカス・設定・`Toast`）も 1 章のとおり。
- `useAutoCapture` は実物を使い、TurboModule は `createNativeMock()` で差し替える。`getModelLabels` は `MODEL_LABELS`（`person, bicycle, car, dog, cat`）、`getAutoCaptureSettings` はテストごとに変える（`{ enabled, labels }`）、`saveAutoCaptureSettings` は `jest.fn`（入力のうち一覧にあるラベルを返す既定。失敗は reject）。`useFocusEffect` は 1 章の方針のまま（`@react-navigation/native` のモック）に、マウント時に 1 回実行する素朴な実装を追加する。
- 自動撮影の状態は、プレビュー要素の `props.onAutoCaptureStatus` を `act` の中で `{ nativeEvent: { state, errorCode } }` で呼んで再現する。自動撮影の保存結果は `props.onCaptureResult({ nativeEvent: { ok, fileName, errorCode, trigger: 'auto', label } })`。手動の結果は `trigger: 'manual'`（`label: null`）。
- `LabelPicker` は実物を使う（`label-picker`・`label-option-<label>`・`label-done`・`label-cancel`）。詳細な操作は label-picker.md。ここでは画面との接続（開閉・結果の保存）だけを見る。
- 準備: 特に記載がなければ「撮影可能な標準状態」（2 章）に加え、設定の読み込み完了・`getModelLabels` の完了まで進める。自動撮影が有効な状態（`autoOn`）は、`getAutoCaptureSettings` が `{ enabled: true, labels: ['dog'] }`、設定済み（フォルダあり）で作る。
- 既存ケースへの影響（既存の記述は変更せず、実装者がテストコードで合わせる）: UT-CS-009 の撮影ボタンの無効条件に「自動撮影の保存中（`autoOn` かつ状態 `saving`）」が加わる（UT-CS-055 で確認）。UT-CS-012・013・014 は手動の結果（`trigger` なし、または `'manual'`）のままで変わらない。UT-CS-017（アンマウントの警告なし）は自動撮影の保存・読み込みの未決着の Promise を含めて確認する（UT-CS-060）。
- 対象外: ネイティブ側の状態の送出（snap-camera-view.md）、フックの保存順序（use-auto-capture.md）、`LabelPicker` の絞り込み（label-picker.md）、実カメラでの撮影（結合・総合）。

### 追加分のテストデータ方針

- 設定: 設定済み（`confidenceThreshold = 0.5`）。別ケースで `0.7`、フォルダ未設定、読み込み中（未決着）を使う。
- 自動撮影の設定: `{ enabled: true, labels: ['dog'] }`（`autoOn`）、`{ enabled: false, labels: ['dog'] }`、`{ enabled: true, labels: [] }`、`{ enabled: false, labels: [] }`。
- 自動撮影の結果: `{ ok: true, fileName: 'SNAP_20261220_101500.jpg', errorCode: null, trigger: 'auto', label: 'dog' }`。

### 3-9. SnapCameraView へ渡す props

## UT-CS-036 autoCapture・targetLabels・threshold をネイティブビューへ渡す

- **ID**: UT-CS-036
- **観点**: 出力の正確性
- **実行手段**: jest
- **理由**: -

### 概要

保存済みの設定と、設定のしきい値が、プレビュー要素の props に反映されることを確認する。設定が読み込まれる前は既定値（`THRESHOLD_DEFAULT` = 0.5）。

### 前提条件

- 設定済み。`getAutoCaptureSettings` が `{ enabled: true, labels: ['dog','cat'] }`。`confidenceThreshold = 0.7`

### 入力

- `render(<CameraScreen />)`（読み込み前）→ 読み込み完了まで進める

### 期待結果

- 読み込み前: `autoCapture === false`、`targetLabels` が `[]`、`threshold === 0.5`
- 読み込み後: `autoCapture === true`、`targetLabels` が `['dog','cat']`（保存された順）、`threshold === 0.7`

## UT-CS-037 autoOn は「有効・ラベルあり・フォルダ設定済み・設定の読み込み完了」のすべてがそろったときだけ true

- **ID**: UT-CS-037
- **観点**: 組み合わせ
- **実行手段**: jest
- **理由**: -

### 概要

条件を 1 つずつ欠かし、プレビューの `autoCapture` が false になることを確認する。

### 前提条件

- 5 通り（`it.each`）
  - A: すべてそろう
  - B: 保存値の `enabled = false`
  - C: ラベルなし（`labels = []`）で `enabled = true`
  - D: フォルダ未設定
  - E: 設定の読み込み中（`getSettings` が未決着）

### 入力

- `render` → 読み込みを進める

### 期待結果

- A のみ `autoCapture === true`。B〜E は `false`
- B〜E でも、プレビューの `targetLabels` は保存済みの値のまま渡る（`autoCapture` だけで開始が決まる）

## UT-CS-038 しきい値は設定の値を渡し、設定が読めなかったときは既定値を渡す

- **ID**: UT-CS-038
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

`confidenceThreshold` の下限・上限・読み込み失敗（`loadError`）の扱いを確認する。

### 前提条件

- A: `confidenceThreshold = 0.1`。B: `0.95`。C: `getSettings` が reject（設定なし）

### 入力

- `render`

### 期待結果

- A: `threshold === 0.1`。B: `0.95`。C: `0.5`（`THRESHOLD_DEFAULT`）

### 3-10. スイッチ・対象ラベル・保存

## UT-CS-039 スイッチの有効・無効

- **ID**: UT-CS-039
- **観点**: 組み合わせ
- **実行手段**: jest
- **理由**: -

### 概要

`auto-capture-switch` が、設定の読み込み中・フォルダ未設定・ラベルなし・モデルのラベル一覧の読み込み前のいずれかのときは無効、それ以外は有効なことを確認する。スイッチの値は `autoOn` に従う。

### 前提条件

- 5 通り: A: すべてそろう（有効）、B: 設定の読み込み中、C: フォルダ未設定、D: ラベルなし、E: `getModelLabels` が未決着

### 入力

- `render` → 読み込みを進める

### 期待結果

- A: 有効。`value === true`（`enabled` 保存済みのとき）
- B〜E: 無効（`disabled`）
- 保存値が `enabled = true` でもラベルなしなら `value === false`（D）

## UT-CS-040 スイッチを操作すると、表示をすぐ切り替えて設定を保存する

- **ID**: UT-CS-040
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

オン・オフの操作が `saveAutoCaptureSettings({ enabled, labels })` になり、ラベルは保持されること、成功時にエラー表示が出ないことを確認する。

### 前提条件

- `{ enabled: false, labels: ['dog'] }` 保存済み。`saveAutoCaptureSettings` が成功

### 入力

- `auto-capture-switch` の `onValueChange(true)` → 保存の決着 → `onValueChange(false)`

### 期待結果

- 1 回目: `saveAutoCaptureSettings` が `{ enabled: true, labels: ['dog'] }` で呼ばれ、決着後にプレビューの `autoCapture === true`
- 2 回目: `{ enabled: false, labels: ['dog'] }`。`autoCapture === false`
- トーストにエラー（MSG-028）が出ない

## UT-CS-041 スイッチの保存に失敗したら MSG-028 を出し、スイッチを元に戻す

- **ID**: UT-CS-041
- **観点**: 例外ハンドリング
- **実行手段**: jest
- **理由**: -

### 概要

`saveAutoCaptureSettings` の失敗で、「自動撮影の設定を保存できませんでした」（MSG-028）をエラー表示し、スイッチの値が保存済みの値に戻ることを確認する。

### 前提条件

- `{ enabled: false, labels: ['dog'] }` 保存済み。`saveAutoCaptureSettings` が reject

### 入力

- `onValueChange(true)` → 保存の決着

### 期待結果

- トーストに「自動撮影の設定を保存できませんでした」（エラー種別）
- スイッチの `value === false`、プレビューの `autoCapture === false`

## UT-CS-042 「対象を選ぶ」はラベル一覧の読み込み後に押せ、選択画面を開く

- **ID**: UT-CS-042
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

モデルのラベル一覧が読み込まれるまで `auto-capture-pick` は無効で、押すと `LabelPicker` が開き、保存済みの対象がチェックされていることを確認する。

### 前提条件

- A: `getModelLabels` が未決着。B: 読み込み済み、保存済みの対象 `['dog']`

### 入力

- A: 状態の確認。B: `auto-capture-pick` を押す

### 期待結果

- A: ボタンが無効
- B: `label-picker` が表示され、`label-option-dog` がチェック済み、一覧に 5 件のラベルがある

## UT-CS-043 選択画面で「決定」すると、閉じて対象を保存し、表示を更新する

- **ID**: UT-CS-043
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

「決定」で `LabelPicker` が閉じ、`saveAutoCaptureSettings` がラベルを（モデルの順で）受け取り、画面の「対象: …」とプレビューの `targetLabels` が更新されることを確認する。オンのまま保たれる。

### 前提条件

- `{ enabled: true, labels: ['dog'] }` 保存済み

### 入力

- `auto-capture-pick` → `label-option-cat` を押す → `label-done`

### 期待結果

- `label-picker` が閉じる
- `saveAutoCaptureSettings` が `{ enabled: true, labels: ['dog','cat'] }` で呼ばれる
- `auto-capture-labels` が「対象: dog, cat」、プレビューの `targetLabels` が `['dog','cat']`、`autoCapture === true`

## UT-CS-044 対象を 0 件にして決定すると、自動撮影はオフになり案内を出す

- **ID**: UT-CS-044
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

最後の対象を外して決定したとき、`saveAutoCaptureSettings` が `{ enabled: false, labels: [] }` になり、「自動撮影する対象を選んでください」（MSG-027）が表示され、プレビューの `autoCapture === false`、スイッチが無効になることを確認する。

### 前提条件

- `{ enabled: true, labels: ['dog'] }` 保存済み

### 入力

- `auto-capture-pick` → `label-option-dog` を押して外す → `label-done`

### 期待結果

- 保存の引数が `{ enabled: false, labels: [] }`
- `auto-capture-labels` が「自動撮影する対象を選んでください」
- スイッチが無効で `value === false`。`auto-capture-status` が存在しない

## UT-CS-045 選択画面で「キャンセル」すると、何も保存しない

- **ID**: UT-CS-045
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

`LabelPicker` のキャンセルで画面が閉じ、保存が呼ばれず、対象の表示が変わらないことを確認する。

### 前提条件

- `{ enabled: true, labels: ['dog'] }` 保存済み

### 入力

- `auto-capture-pick` → `label-option-cat` を押す → `label-cancel`

### 期待結果

- `label-picker` が閉じる。`saveAutoCaptureSettings` が呼ばれない
- `auto-capture-labels` が「対象: dog」のまま

## UT-CS-046 対象の保存に失敗したら MSG-028 を出し、表示を元に戻す

- **ID**: UT-CS-046
- **観点**: 例外ハンドリング
- **実行手段**: jest
- **理由**: -

### 概要

「決定」の保存失敗でも、MSG-028 がエラー表示され、対象の表示とプレビューの `targetLabels` が保存済みの値に戻ることを確認する（選択画面は閉じたまま）。

### 前提条件

- `{ enabled: true, labels: ['dog'] }` 保存済み。`saveAutoCaptureSettings` が reject

### 入力

- `auto-capture-pick` → `label-option-cat` → `label-done` → 保存の決着

### 期待結果

- トーストに「自動撮影の設定を保存できませんでした」（エラー種別）
- `auto-capture-labels` が「対象: dog」、`targetLabels` が `['dog']`。`label-picker` は閉じている

## UT-CS-047 対象ラベルの表示（なし・複数・読み込み失敗）

- **ID**: UT-CS-047
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

`auto-capture-labels` の文言が、対象なしは MSG-027、あれば「対象: A, B」、設定の読み込みに失敗したらそのエラーコードの文言（コードなしは MSG-099）になることを確認する。

### 前提条件

- A: ラベルなし。B: `['dog','cat']`。C: `getModelLabels` が `{ code: 'MODEL_INVALID' }` で reject。D: reject がコードなしの `Error`

### 入力

- `render` → 読み込みを進める

### 期待結果

- A: 「自動撮影する対象を選んでください」
- B: 「対象: dog, cat」
- C: 「分類モデルを読み込めませんでした。アプリを再インストールしてください」
- D: 「予期しないエラーが発生しました」
- C・D とも、「対象を選ぶ」とスイッチは無効

### 3-11. 状態の表示

## UT-CS-048 自動撮影の状態に応じた文言を出す

- **ID**: UT-CS-048
- **観点**: 出力の正確性
- **実行手段**: jest
- **理由**: -

### 概要

`onAutoCaptureStatus` の `state` ごとに、`auto-capture-status` の文言が設計書 5-3 のとおりになることを確認する。`error` は `errorCode` に応じた文言。`off` では表示しない。

### 前提条件

- `autoOn`（有効・ラベルあり・フォルダ設定済み）

### 入力

- `onAutoCaptureStatus` を次の順に呼ぶ（`it.each`）: `loading`、`watching`、`waiting`、`saving`、`error`（`MODEL_INVALID`）、`error`（null）、`off`

### 期待結果

- `loading`: 「自動撮影: 準備しています…」
- `watching`: 「自動撮影: 対象が写るのを待っています」
- `waiting`: 「自動撮影: 撮影しました。対象が画面から外れると、次の撮影を待ちます」
- `saving`: 「自動撮影: 保存しています…」
- `error`（`MODEL_INVALID`）: 「分類モデルを読み込めませんでした。アプリを再インストールしてください」
- `error`（null）: 「予期しないエラーが発生しました」
- `off`: `auto-capture-status` が存在しない

## UT-CS-049 自動撮影がオフ（autoOn でない）なら、状態を受けても表示しない

- **ID**: UT-CS-049
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

`autoOn` が false のとき、遅れて届いた状態イベントで古い状態文言が出ないことを確認する。

### 前提条件

- A: 保存値が `enabled = false`。B: フォルダ未設定

### 入力

- `onAutoCaptureStatus({ state: 'watching', errorCode: null })`

### 期待結果

- A・B とも `auto-capture-status` が存在しない

## UT-CS-050 自動撮影をオフにする・画面から離れると状態を off に戻し、古い文言を残さない

- **ID**: UT-CS-050
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

ビューが破棄されるとき（タブを離れる）ネイティブは `off` を送らない（設計書 1-8）。画面側が `active` か `autoOn` が false になった時点で状態を `off` に戻し、再び有効になったとき、新しい状態イベントが届くまで古い文言を出さないことを確認する。

### 前提条件

- `autoOn`。`watching` を受けて表示済み

### 入力

- A: スイッチを off にする（保存成功）→ スイッチを on に戻す
- B: `useIsFocused` を false にする → true に戻す
- C: `useForeground` を false にする → true に戻す

### 期待結果

- A・B・C とも、オフ・離脱の間は `auto-capture-status` が存在しない
- 戻した直後（新しい `onAutoCaptureStatus` を受けるまで）も存在しない
- 新しく `loading` を受けると「自動撮影: 準備しています…」が出る

### 3-12. 自動撮影の結果と撮影ボタン

## UT-CS-051 自動撮影の保存結果は「自動で撮影しました（ラベル）: ファイル名」を表示する

- **ID**: UT-CS-051
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

`trigger='auto'` の成功結果が MSG-023 になり、手動撮影の文言（MSG-020）にならないことを確認する。

### 前提条件

- `autoOn`

### 入力

- `onCaptureResult({ ok: true, fileName: 'SNAP_20261220_101500.jpg', errorCode: null, trigger: 'auto', label: 'dog' })`

### 期待結果

- トーストが「自動で撮影しました（dog）: SNAP_20261220_101500.jpg」（情報種別）
- 「保存しました（次回の処理で分類・送信します）」ではない

## UT-CS-052 自動撮影の失敗は、エラーコードに応じた文言をエラー表示する

- **ID**: UT-CS-052
- **観点**: エラー出力
- **実行手段**: jest
- **理由**: -

### 概要

`trigger='auto'` の失敗結果（`E_CAPTURE_FAILED` / `FOLDER_PERMISSION_LOST`）と、`ok=true` なのにファイル名がない結果が、エラー表示になることを確認する。

### 前提条件

- `autoOn`

### 入力

- `{ ok: false, fileName: null, errorCode: 'E_CAPTURE_FAILED', trigger: 'auto', label: 'dog' }`
- `{ ok: false, …, errorCode: 'FOLDER_PERMISSION_LOST', … }`
- `{ ok: true, fileName: null, errorCode: null, trigger: 'auto', label: 'dog' }`

### 期待結果

- それぞれ「撮影に失敗しました。もう一度お試しください」、「対象フォルダにアクセスできません。設定画面でフォルダを選び直してください」、「予期しないエラーが発生しました」（エラー種別）

## UT-CS-053 自動撮影の結果は、手動撮影の「保存しています…」を解除しない

- **ID**: UT-CS-053
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

撮影ボタンの保存中（`saving`）は、手動撮影自身の結果だけで解除される。手動の保存中に自動撮影の結果が届いても、ボタンが「保存しています…」のまま無効であることを確認する（コードレビュー関連: `trigger='auto'` は `saving` を解除しない）。

### 前提条件

- 撮影可能な標準状態。撮影ボタンを押して `saving` にしてある（ボタン「保存しています…」）

### 入力

- 自動撮影の成功結果（`trigger='auto'`）を送る → 手動の成功結果（`trigger='manual'`）を送る

### 期待結果

- 自動の結果の後も、ボタンは「保存しています…」で無効。自動のトーストは表示される
- 手動の結果の後で、ボタンは「撮影」で有効。トーストは手動の文言（MSG-020）

## UT-CS-054 trigger がない・不明な結果は手動の結果として扱う

- **ID**: UT-CS-054
- **観点**: 異常値
- **実行手段**: jest
- **理由**: -

### 概要

`trigger` が欠けている（旧形式）・`'manual'` 以外の値（想定外）でも、`'auto'` でなければ手動の結果として `saving` を解除し、手動の文言を出すことを確認する。自動撮影で `label` が null の想定外の結果も、例外にならない。

### 前提条件

- 撮影ボタンを押して `saving` にしてある

### 入力

- A: `trigger` なしの成功結果
- B: `trigger: 'other'` の成功結果
- C: `trigger: 'auto'`、`label: null` の成功結果（保存中でない状態で）

### 期待結果

- A・B: `saving` が解除され、MSG-020 の文言
- C: 例外なし。トーストは「自動で撮影しました（）: SNAP_….jpg」の形（ラベル欠けでも画面が崩れない）

## UT-CS-055 自動撮影の保存中は撮影ボタンを押せず、文言は「撮影」のまま

- **ID**: UT-CS-055
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要

自動撮影の保存中（状態 `saving`）に押しても撮影は失敗するだけなので、撮影ボタンが無効になること、手動の「保存しています…」にはならないこと、保存が終わる（`waiting`）と有効に戻ることを確認する（コードレビュー [低]）。

### 前提条件

- 撮影可能な標準状態で `autoOn`

### 入力

- `onAutoCaptureStatus('saving')` → ボタンを押す → `onAutoCaptureStatus('waiting')` → ボタンを押す

### 期待結果

- `saving` の間: ボタンが無効。押しても `Commands.takePhoto` が呼ばれない。タイトルは「撮影」
- `waiting` の後: ボタンが有効。押すと `Commands.takePhoto` が 1 回呼ばれる

## UT-CS-056 自動撮影がオフなら、状態が saving でも撮影ボタンは無効にならない

- **ID**: UT-CS-056
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

`autoSaving` は `autoOn` と状態 `saving` の両方が必要。ネイティブが `saving` を送ったままオフになった（タブ復帰の直後など）場合に、撮影ボタンが無効のまま残らないことを確認する。

### 前提条件

- 撮影可能な標準状態。`autoOn` で `saving` を受けた後、スイッチをオフにする

### 入力

- スイッチをオフ（保存成功）

### 期待結果

- 撮影ボタンが有効（ほかの無効条件がなければ）。`Commands.takePhoto` を呼べる

## UT-CS-057 自動撮影中（watching / waiting）も、手動の撮影ボタンで撮影できる

- **ID**: UT-CS-057
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

受け入れ条件「自動撮影中も手動の撮影ボタンで撮影できる」。`watching` / `waiting` / `loading` の各状態で、撮影ボタンが有効で、押すと `takePhoto` と保存中の表示になることを確認する。

### 前提条件

- 撮影可能な標準状態で `autoOn`

### 入力

- `watching`、`waiting`、`loading` のそれぞれを受けた状態で、ボタンを押す

### 期待結果

- ボタンが有効。押すと `Commands.takePhoto` が 1 回、ボタンが「保存しています…」になる

## UT-CS-058 フォルダ未設定のときは、自動撮影の保存値がオンでも監視せず、案内を出す

- **ID**: UT-CS-058
- **観点**: 組み合わせ
- **実行手段**: jest
- **理由**: -

### 概要

保存値が `enabled = true`・ラベルありでも、フォルダ未設定なら `autoCapture = false`、スイッチは無効でオフ表示、MSG-002 の案内が出て、状態文言が出ないことを確認する。

### 前提条件

- フォルダ未設定、`{ enabled: true, labels: ['dog'] }` 保存済み

### 入力

- `render` → 読み込みを進める

### 期待結果

- `autoCapture === false`、スイッチは無効で `value === false`
- 「撮影するには、設定画面で保存先フォルダを選んでください」の案内がある
- `auto-capture-status` が存在しない

## UT-CS-059 権限がないときは、自動撮影の操作を出さない

- **ID**: UT-CS-059
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

権限が `granted` でないとき、権限の案内だけが表示され、自動撮影のスイッチ・対象ボタン・`LabelPicker` が出ないこと、およびフックが読み込みに失敗しても画面が落ちないことを確認する。

### 前提条件

- `permission = 'denied'`

### 入力

- `render`

### 期待結果

- `auto-capture-switch`・`auto-capture-pick`・`label-picker` が存在しない
- 権限の案内（`camera-permission`）が表示される

## UT-CS-060 アンマウントしても、自動撮影の読み込み・保存の完了で警告が出ない

- **ID**: UT-CS-060
- **観点**: 非同期処理
- **実行手段**: jest
- **理由**: -

### 概要

`getModelLabels`・`getAutoCaptureSettings`・`saveAutoCaptureSettings` が未決着のままアンマウントし、後から決着しても `act` の警告・例外が出ないことを確認する（UT-CS-017 の自動撮影版）。

### 前提条件

- 3 つの呼び出しが未決着の Promise

### 入力

- `render` → スイッチ操作で保存を開始 → `unmount()` → 3 つを resolve（別ケース: reject）

### 期待結果

- `console.error`・`act` の警告がない
