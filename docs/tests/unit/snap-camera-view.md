# 単体テスト仕様書: SnapCameraView / SnapCameraViewManager / CameraEvents

- 作成日: 2026-12-07
- 対象機能: カメラ撮影（changes/20261207-camera-capture）
- 対象: `bridge/SnapCameraView.kt`（`setActive`、`takePhoto`、`release`、カメラ準備完了の監視）、`bridge/SnapCameraViewManager.kt`、`bridge/CameraEvents.kt`（`CaptureResultEvent`、`CameraErrorEvent`、`CameraReadyChangeEvent`）、`bridge/SnapSortPackage.kt`（`createViewManagers`）
- インプット: 詳細設計書 1-6（撮影のシーケンス: 撮影要求には必ず 1 回だけ結果を返す。処理中の要求は E_CAPTURE_FAILED。カメラ準備完了の通知と、押下の空振りを防ぐ注記）、6-5（Codegen 仕様 `SnapCameraViewNativeComponent`: `active`、`onCaptureResult`、`onCameraError`、`onCameraReadyChange`、コマンド `takePhoto`。CameraX のライフサイクルと `cameraState` の監視）、2-4（SnapCameraView の責務・CameraEvents）、3-1（Executor・メインスレッド）、5-2（E_CAPTURE_FAILED・E_CAMERA_UNAVAILABLE）、basic-design 3-2（`CaptureResult`・`onCameraError`・`onCameraReadyChange`）、SCR-02

## 更新履歴

| 日付 | 変更内容 | 変更理由 |
|---|---|---|
| 2026-12-07 | 新規作成（UT-SCV-001〜016） | カメラ撮影（F-03）の追加 |
| 2026-12-11 | UT-SCV-017〜029 を追加。UT-SCV-013 の登録イベントの期待結果を 2 件から 3 件（`topCameraReadyChange → onCameraReadyChange` を追加）に更新。UT-SCV-012 の確認対象に `CameraReadyChangeEvent` は含めず、UT-SCV-026 で確認する | 「カメラ準備完了」イベント `onCameraReadyChange({ ready })` の追加（設計書 1-6・2-4・6-1・6-5・7-2、basic-design SCR-02・3-2 の更新に伴う）。UT-SCV-013 は Manager の登録が 3 件になったため整合させた |
| 2026-12-11 | UT-SCV-030 を追加（監視開始時に LiveData が同期的に渡す直前の値を無視し、以後の変化だけで ready を判定する） | 結合テスト IT-CAM-052（実 CameraX）で、タブに戻って再バインドした直後に `onCameraReadyChange` が `true` → `false` → `true` とチャタリングした。原因は `LiveData.observe()` が呼び出し中に前回セッションの古い `OPEN` を渡すため。実装修正（SnapCameraView.kt）に合わせて追加。設計書 1-6・6-5 にも追記 |
| 2026-12-12 | UT-SCV-031 を追加（タブを離れてすぐ戻ったとき、古い世代のプロバイダー準備完了リスナーは何もしない） | PR #1 のレビュー指摘。`bind()` / `unbind()` が `bindGeneration` を増やし、リスナーは active でない、または自分の世代が最新でなければ何もしない実装修正（SnapCameraView.kt）に合わせて追加 |

## 1. テスト方針

- JUnit 5 + Robolectric + MockK で JVM 上で実行する（実行手段: junit）。端末・CameraX の実バインド・実際のプレビューは使わない。
- 確認する範囲は、JVM で観測できる「結果イベントの内容」「保存中・カメラ未起動の判定」「カメラ準備完了イベントの送出条件」「Manager の登録情報と委譲」に限る。次は対象外とし、結合・総合（android-instrumented・maestro）に持ち越す: CameraX の `Preview` / `ImageCapture` のバインド・解放、実際の `CameraState` の遷移（実機・エミュレータでカメラが開くまでの時間を含む）、実際の撮影、プレビューの表示・レイアウト、ライフサイクル連動（タブ・バックグラウンドでの解放）。
- `SnapCameraView` は、コンストラクタ引数 `capturer: PhotoCapturer`（MockK）と `logger: AppLogger`（記録用の `Sink`）を注入する。`ThemedReactContext` は Robolectric の `Context` を包んだもの（`ThemedReactContext(reactContext, context)` か `mockk(relaxed = true)`）にする。
- 結果イベントの送出は `UIManagerHelper.getEventDispatcherForReactTag(context, id)` と `UIManagerHelper.getSurfaceId(view)` を `mockkStatic(UIManagerHelper::class)` で差し替え、`EventDispatcher.dispatchEvent` に渡された `Event` を `slot` で受けて検証する。
- 撮影可能な状態（CameraX がバインド済み）は、private フィールド `imageCapture` にリフレクションで `mockk<ImageCapture>(relaxed = true)` を設定して作る（CameraX の実バインドを避けるため）。「カメラ未起動」は `imageCapture = null` のまま。
- カメラ準備完了（UT-SCV-017〜025、030）の再現: `mockkStatic(ProcessCameraProvider::class)` で `getInstance(context)` が即座に完了する `ListenableFuture`（`provider`）を返すようにし、`provider.bindToLifecycle(any(), any(), *anyVararg())` が `camera: Camera`（MockK）を返すようにする。`camera.cameraInfo.cameraState` は `MutableLiveData<CameraState>`（`cameraStateLive`）とし、テストから `postValue` / `setValue` で状態（`CameraState.create(CameraState.Type.OPEN)` など）を流す。`reactContext.currentActivity` は、ライフサイクルを STARTED にした `LifecycleOwner` 兼 `Activity`（`TestLifecycleOwner` 相当）にする。LiveData の配信はメインスレッドで行われるため、Robolectric の `shadowOf(Looper.getMainLooper()).idle()` で進める。監視開始時にすでに値を持つ状態（UT-SCV-030）は、`setActive(true)` の前に `cameraStateLive.value = ...` を設定して作る（`observe()` が呼び出しの中で同期的にその値を渡す）。
- `CameraReadyChangeEvent` は `dispatchEvent` に渡された `Event` のうち、`getEventName() == "topCameraReadyChange"` のものだけを数える（他のイベントと混ざっても件数を誤らないようにする）。
- `WritableMap` は `Arguments.createMap()` が SoLoader（ネイティブ）を必要とするため、`mockkStatic(Arguments::class)` で、`putBoolean` / `putString` / `putNull` を記録するフェイクに差し替える（snap-sort-module.md と同じ方針）。
- コルーチンは `MainScope()`（Main ディスパッチャー）で動くため、`Dispatchers.setMain(StandardTestDispatcher)` を設定し `advanceUntilIdle` で進める。
- 対象外: `PhotoCapturer` の中身（photo-capturer.md）、JS 側の表示（camera-screen.md）、Codegen 生成物（`SnapCameraViewManagerDelegate` / `Interface`）の型整合（ビルドで検証）。

## 2. テストデータ方針

- `CaptureOutcome.Saved("SNAP_20261207_140509.jpg")`、`CaptureOutcome.Failed(code)`（`ErrorCode` の全値のうち、撮影に関係する `E_CAPTURE_FAILED` / `E_CAMERA_UNAVAILABLE` / `E_FOLDER_NOT_SET` / `FOLDER_PERMISSION_LOST`）。
- `CameraState.Type` の全値: `PENDING_OPEN` / `OPENING` / `OPEN` / `CLOSING` / `CLOSED`（`OPEN` 以外を「OPEN でない状態」として扱う）。
- `surfaceId = 1`、`viewTag = 42`（`view.id`）。
- テストごとにモックを新規に作り、`@AfterEach` で `unmockkAll()` と `Dispatchers.resetMain()`。

## 3. テストケース

### 3-1. takePhoto（SnapCameraView）

## UT-SCV-001 カメラが未起動なら E_CAMERA_UNAVAILABLE を 1 回返す

- **ID**: UT-SCV-001
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`imageCapture == null`（まだ起動していない、起動に失敗した、解放済み）で `takePhoto` を呼ぶと、撮影を始めず、失敗の結果が返ることを確認する。

### 前提条件

- `imageCapture` は null のまま

### 入力

- `view.takePhoto()`

### 期待結果

- `onCaptureResult` のイベントが 1 回: `ok = false`、`fileName = null`、`errorCode = "E_CAMERA_UNAVAILABLE"`
- `capturer.capture` が呼ばれない

## UT-SCV-002 保存中に takePhoto を呼ぶと E_CAPTURE_FAILED を返し、保存は続く

- **ID**: UT-SCV-002
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

1 つ目の撮影が終わっていない間の 2 つ目の要求が、すぐに失敗で返ること（要求には必ず 1 回結果を返す）と、1 つ目に影響しないことを確認する。

### 前提条件

- `imageCapture` を設定。`capturer.capture` が `CompletableDeferred` で止まる（1 つ目は完了待ち）

### 入力

- `view.takePhoto()` → 開始を待つ → もう一度 `view.takePhoto()` → `CompletableDeferred` を `Saved(...)` で完了 → `advanceUntilIdle`

### 期待結果

- 2 回目の呼び出しで即座に `ok=false`・`errorCode="E_CAPTURE_FAILED"` のイベントが 1 回出る（`capturer.capture` はこの時点で 1 回のまま）
- 1 つ目の完了後、`ok=true`・`fileName="SNAP_20261207_140509.jpg"`・`errorCode=null` のイベントが 1 回出る
- イベントの合計は 2 回（要求と結果が 1 対 1）

## UT-SCV-003 撮影が終わると次の takePhoto を受け付ける

- **ID**: UT-SCV-003
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

保存が完了（成功・失敗とも）したら、「保存中」の状態が解除されることを確認する。

### 前提条件

- `imageCapture` を設定。`capturer.capture` が 1 回目 `Failed(E_CAPTURE_FAILED)`、2 回目 `Saved(...)` を返す

### 入力

- `takePhoto()` → `advanceUntilIdle` → `takePhoto()` → `advanceUntilIdle`

### 期待結果

- `capturer.capture` が 2 回呼ばれる
- イベントは順に `ok=false`（`E_CAPTURE_FAILED`）、`ok=true`

## UT-SCV-004 PhotoCapturer の結果をそのままイベントにする

- **ID**: UT-SCV-004
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`Saved` / `Failed` の各コードが、変換されずにイベントになることを確認する。

### 前提条件

- `imageCapture` を設定。`capturer.capture` が次を返す（`it.each`）: `Saved("SNAP_20261207_140509.jpg")` / `Saved("SNAP_20261207_140509_1.jpg")` / `Failed(E_FOLDER_NOT_SET)` / `Failed(FOLDER_PERMISSION_LOST)` / `Failed(E_CAPTURE_FAILED)`

### 入力

- `takePhoto()` → `advanceUntilIdle`

### 期待結果

- イベントのデータが UT-SCV-010・011 の対応どおり（`ok` / `fileName` / `errorCode`）
- イベントの発行先は、`getEventDispatcherForReactTag` で得た dispatcher、`surfaceId=1`、`viewTag=42`

## UT-SCV-005 想定外の例外でも E_CAPTURE_FAILED の結果を返し、ログを残す

- **ID**: UT-SCV-005
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`PhotoCapturer.capture` が（本来は投げないが）例外を投げても、アプリが落ちず、結果が 1 回返り、保存中の状態が解除されることを確認する。

### 前提条件

- `imageCapture` を設定。`capturer.capture` が 1 回目 `IllegalStateException("boom")` を投げ、2 回目は成功する

### 入力

- `takePhoto()` → `advanceUntilIdle` → `takePhoto()` → `advanceUntilIdle`

### 期待結果

- 1 回目: `ok=false`・`errorCode="E_CAPTURE_FAILED"` のイベントが 1 回。ERROR ログ `capture crashed`（`code=E_CAPTURE_FAILED`、例外付き）
- 2 回目の `takePhoto` が受け付けられる（`capture` が 2 回呼ばれる）

## UT-SCV-006 release 後は結果を返さず、撮影を取り消す

- **ID**: UT-SCV-006
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

保存中に画面が破棄されたとき、取り消しが `capturer` に伝わり、破棄後にイベントを送らないことを確認する。

### 前提条件

- `imageCapture` を設定。`capturer.capture` が止まり、取り消されたかを記録する

### 入力

- `takePhoto()` → 開始を待つ → `view.release()` → `advanceUntilIdle`

### 期待結果

- `capture` を実行していたコルーチンが取り消される（`CancellationException`）
- `onCaptureResult` のイベントは出ない（取り消しは失敗の結果にしない）
- `release()` を呼んだ後の `takePhoto()` は E_CAMERA_UNAVAILABLE を返す（`imageCapture` が解放済み）

### 3-2. setActive（SnapCameraView）

## UT-SCV-007 setActive は同じ値の繰り返しでは何もしない

- **ID**: UT-SCV-007
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

`active` が変わったときだけ起動・解放を行うことを確認する（CameraX の実バインドは行わず、起動の入口だけを見る）。

### 前提条件

- `mockkStatic(ProcessCameraProvider::class)`。`getInstance(context)` は、完了しない `ListenableFuture` を返す（`addListener` を記録するだけ）

### 入力

- `setActive(false)` → `setActive(true)` → `setActive(true)` → `setActive(false)` → `setActive(false)`

### 期待結果

- `ProcessCameraProvider.getInstance` が 1 回だけ呼ばれる（最初の false は初期値と同じ、2 回目の true は変化なし）
- 最後の `setActive(false)` の後、`imageCapture` が null（撮影できない状態）に戻る

## UT-SCV-008 起動中に active が false に戻ったらカメラをバインドしない

- **ID**: UT-SCV-008
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

プロバイダーの準備中にタブを離れた場合に、遅れて届いた準備完了で起動しないことを確認する。

### 前提条件

- `getInstance` が返す `ListenableFuture` のリスナーを保持し、後で手動で実行できる

### 入力

- `setActive(true)` → `setActive(false)` → 保持したリスナーを実行（メインスレッド）

### 期待結果

- `future.get()` が呼ばれない／`bindToLifecycle` が呼ばれない
- `onCameraError` のイベントが出ない。`imageCapture` は null のまま

## UT-SCV-009 カメラを起動できなければ onCameraError に E_CAMERA_UNAVAILABLE と理由を入れる

- **ID**: UT-SCV-009
- **観点**: エラー出力
- **実行手段**: junit
- **理由**: -

### 概要

プロバイダーの取得失敗・Activity なしで起動に失敗したときの `CameraErrorEvent` とログを確認する。

### 前提条件

- `setActive(true)` のあと、リスナーを実行する。場合（`it.each`）: `future.get()` が `ExecutionException(RuntimeException("no camera"))` を投げる（メッセージ `…no camera…`）/ 例外のメッセージが null（`IllegalStateException()`）/ `reactContext.currentActivity` が `LifecycleOwner` でない（`error("no Activity to bind the camera to")`）

### 入力

- リスナーの実行

### 期待結果

- `onCameraError` のイベントが 1 回: `code = "E_CAMERA_UNAVAILABLE"`、`message` は例外のメッセージ（`null` のときは例外のクラス名 `IllegalStateException`）
- ERROR ログ `camera could not be started`（`code=E_CAMERA_UNAVAILABLE`、例外付き）
- `imageCapture` は null（以後の `takePhoto` は E_CAMERA_UNAVAILABLE）

### 3-3. イベント（CameraEvents）

## UT-SCV-010 CaptureResultEvent: 保存できた結果のデータ

- **ID**: UT-SCV-010
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`Saved` から作ったイベントのデータが `ok = true`・`fileName`・`errorCode = null` であることを確認する。

### 前提条件

- `Arguments.createMap()` を記録用のフェイクに差し替える

### 入力

- `CaptureResultEvent(1, 42, Saved("SNAP_20261207_140509.jpg")).getEventData()`

### 期待結果

- `putBoolean("ok", true)`、`putString("fileName", "SNAP_20261207_140509.jpg")`、`putNull("errorCode")`
- これ以外のキーがない

## UT-SCV-011 CaptureResultEvent: 失敗した結果のデータ（コードごと）

- **ID**: UT-SCV-011
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`Failed` から作ったイベントが `ok = false`・`fileName = null`・`errorCode = コード文字列` であることを、撮影に関するコードごとに確認する。

### 前提条件

- UT-SCV-010 と同じ

### 入力

- `Failed(E_CAPTURE_FAILED)` / `Failed(E_CAMERA_UNAVAILABLE)` / `Failed(E_FOLDER_NOT_SET)` / `Failed(FOLDER_PERMISSION_LOST)`（`it.each`）

### 期待結果

- `putBoolean("ok", false)`、`putNull("fileName")`、`putString("errorCode", "E_CAPTURE_FAILED" など)`
- コードの文字列は `ErrorCode.code`（JS の `errorMessage` が受け取るコードと同じ）

## UT-SCV-012 CameraErrorEvent のデータと、イベント名

- **ID**: UT-SCV-012
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`code` と `message` がそのまま入ること、およびイベント名が Manager の登録と一致することを確認する。

### 前提条件

- UT-SCV-010 と同じ

### 入力

- `CameraErrorEvent(1, 42, "E_CAMERA_UNAVAILABLE", "no camera")`（`it.each` で、空の `message ""`・日本語・長い文字列も）

### 期待結果

- `putString("code", "E_CAMERA_UNAVAILABLE")`、`putString("message", "no camera")`（入力のまま。加工なし）
- `CameraErrorEvent.NAME == "topCameraError"`、`CaptureResultEvent.NAME == "topCaptureResult"`
- 各イベントの `getEventName()` がその `NAME` を返す。`surfaceId` / `viewTag` が引数のとおり（`1` / `42`）

### 3-4. Manager と Package

## UT-SCV-013 SnapCameraViewManager の名前と登録イベント

- **ID**: UT-SCV-013
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

JS の Codegen 仕様（`SnapCameraView`、`onCaptureResult`、`onCameraError`、`onCameraReadyChange`）と一致することを確認する。

### 前提条件

- `SnapCameraViewManager()`

### 入力

- `getName()`、`SnapCameraViewManager.NAME`、`getExportedCustomDirectEventTypeConstants()`、`getDelegate()`

### 期待結果

- `"SnapCameraView"`（両方）
- 登録イベントが 3 件のみ: `topCaptureResult → { registrationName: "onCaptureResult" }`、`topCameraError → { registrationName: "onCameraError" }`、`topCameraReadyChange → { registrationName: "onCameraReadyChange" }`
- `getDelegate()` が null でなく、同じインスタンスを返す

## UT-SCV-014 Manager の setActive・takePhoto はビューに委譲する

- **ID**: UT-SCV-014
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`setActive(view, value)` / `takePhoto(view)` がビューの同名のメソッドに渡されることを確認する。

### 前提条件

- `view = mockk<SnapCameraView>(relaxed = true)`

### 入力

- `manager.setActive(view, true)`、`manager.setActive(view, false)`、`manager.takePhoto(view)`

### 期待結果

- `view.setActive(true)` と `view.setActive(false)` がそれぞれ 1 回、`view.takePhoto()` が 1 回

## UT-SCV-015 ビューを破棄するときに release を呼ぶ

- **ID**: UT-SCV-015
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

React がビューを捨てるとき、カメラと保留中の処理が解放されることを確認する。

### 前提条件

- `view = mockk<SnapCameraView>(relaxed = true)`

### 入力

- `manager.onDropViewInstance(view)`

### 期待結果

- `view.release()` が 1 回呼ばれる

## UT-SCV-016 SnapSortPackage は SnapCameraViewManager を返す

- **ID**: UT-SCV-016
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

パッケージにビューマネージャーが登録されていることを確認する。

### 前提条件

- `SnapSortPackage()`、`ReactApplicationContext`（Robolectric のコンテキスト）

### 入力

- `createViewManagers(reactContext)`

### 期待結果

- 要素が 1 つで、`SnapCameraViewManager` のインスタンス（`getName() == "SnapCameraView"`）
- 呼ぶたびに新しいインスタンスを返しても問題ない（状態を共有しない）

## カメラ準備完了イベント（2026-12-11 追加）

### 3-5. カメラ準備完了の通知（SnapCameraView）

## UT-SCV-017 状態が OPEN になったら ready=true を 1 回だけ送る

- **ID**: UT-SCV-017
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

`bindToLifecycle` が戻っただけでは準備完了を送らず、`cameraState` が `OPEN` になった時点で `ready=true` を送ることを確認する（カメラが開く前に撮影ボタンが押せてしまうのを防ぐ）。

### 前提条件

- 1 章のカメラ準備完了の再現どおり（`provider`・`camera`・`cameraStateLive`・Activity）。`cameraStateLive` は初期値なし、または `CLOSED`

### 入力

- `setActive(true)` → プロバイダーのリスナーを実行（バインドまで進める）→ `idle` → `cameraStateLive` に `OPENING` → `idle` → `OPEN` → `idle`

### 期待結果

- バインド直後と `OPENING` の時点では、`onCameraReadyChange` のイベントが 0 回
- `OPEN` の後、`onCameraReadyChange` のイベントが 1 回: `ready = true`
- `bindToLifecycle` が 1 回だけ呼ばれる

## UT-SCV-018 同じ状態の繰り返しではイベントを送らない

- **ID**: UT-SCV-018
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

値が変わったときだけ送ることを確認する。`OPEN` が続けて通知されても、OPEN 以外の状態が続けて通知されても、重複して送らない。初期状態（ready=false）のまま OPEN 以外が通知されても false を送らない。

### 前提条件

- UT-SCV-017 と同じ。バインドまで進める

### 入力

- 場合（`it.each`）:
  - `CLOSED` → `PENDING_OPEN` → `OPENING`（OPEN にならない）
  - `OPEN` → `OPEN` → `OPEN`
  - `OPEN` → `OPEN` → `OPENING` → `CLOSING` → `CLOSED`（OPEN 以外が続く）

### 期待結果

- 1 つ目: `onCameraReadyChange` が 0 回
- 2 つ目: `ready=true` が 1 回のみ
- 3 つ目: `ready=true` が 1 回、その後 `ready=false` が 1 回（合計 2 回。OPEN 以外への 2 回目以降は送らない）

## UT-SCV-019 OPEN 以外へ変わったら ready=false を送る

- **ID**: UT-SCV-019
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

準備完了のあと、カメラが閉じかけた・閉じた・開き直しになったとき（OS によるカメラの取り上げなど）に、撮影ボタンを無効に戻すための `ready=false` が送られることを確認する。

### 前提条件

- UT-SCV-017 と同じ。`OPEN` まで進めて `ready=true` を 1 回送った状態

### 入力

- `OPEN` の後、次の状態を 1 つ流す（`it.each`）: `PENDING_OPEN` / `OPENING` / `CLOSING` / `CLOSED`

### 期待結果

- 各場合で、`ready=false` のイベントが 1 回追加される（合計 `true` → `false` の順に 2 回）
- `imageCapture` は変わらない（ready の通知は撮影可否の判定を変えない）

## UT-SCV-020 OPEN に戻れば再び ready=true を送る

- **ID**: UT-SCV-020
- **観点**: 繰り返し処理
- **実行手段**: junit
- **理由**: -

### 概要

`OPEN` → `CLOSED` → `OPEN` → `CLOSED` → `OPEN` と変化するたびに、変化の分だけ送られることを確認する（0 回・1 回・複数回の繰り返し）。

### 前提条件

- UT-SCV-017 と同じ。バインドまで進める

### 入力

- `OPEN` → `CLOSED` → `OPEN` → `CLOSED` → `OPEN`（各回 `idle`）

### 期待結果

- `onCameraReadyChange` が順に `true` / `false` / `true` / `false` / `true`（合計 5 回）

### 3-6. 解除と破棄（SnapCameraView）

## UT-SCV-021 active=false で監視を外し、ready だったなら ready=false を送る

- **ID**: UT-SCV-021
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

unbind（`setActive(false)`）で `cameraState` の監視が外れ、その時点で準備完了だった場合に限って `ready=false` が 1 回送られること、以後の状態変化には反応しないことを確認する。

### 前提条件

- UT-SCV-017 と同じ。`OPEN` まで進めて `ready=true` を送った状態。`cameraStateLive.hasObservers()` が true

### 入力

- `setActive(false)` → `idle` → `cameraStateLive` に `CLOSED` → `idle` → `OPEN` → `idle`

### 期待結果

- `setActive(false)` の直後に `ready=false` のイベントが 1 回出る（`true` → `false` で合計 2 回）
- `provider.unbindAll()` が呼ばれる。`cameraStateLive.hasObservers()` が false
- 監視を外した後の `CLOSED`・`OPEN` ではイベントが増えない（合計 2 回のまま）
- `imageCapture` が null に戻る

## UT-SCV-022 ready でなかったときの unbind では ready=false を送らない

- **ID**: UT-SCV-022
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

準備完了に至っていない（OPEN になる前、または一度 OPEN 以外へ戻って `false` を送済み）状態での unbind では、値が変わらないためイベントを送らず、監視は外れることを確認する。

### 前提条件

- UT-SCV-017 と同じ。場合（`it.each`）: バインド直後で状態なし / `OPENING` まで / `OPEN` → `CLOSED`（`false` 送出済み）

### 入力

- `setActive(false)` → `idle`

### 期待結果

- `onCameraReadyChange` のイベントが `setActive(false)` によって増えない（1 つ目 0 回、2 つ目 0 回、3 つ目は `true` / `false` の 2 回のまま）
- `cameraStateLive.hasObservers()` が false

## UT-SCV-023 再度 active=true にしたら、OPEN で改めて ready=true を送る

- **ID**: UT-SCV-023
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

unbind で ready が false に戻った後、再バインドして `OPEN` になれば、前回と同じ値でも送られる（前回の ready を引きずらない）ことを確認する。

### 前提条件

- UT-SCV-021 の終了時点（unbind 済み、`ready=true` → `false` が送出済み）。`provider.bindToLifecycle` は新しい `cameraStateLive`（または同じ LiveData に `CLOSED` を設定したもの）を返す

### 入力

- `setActive(true)` → リスナーを実行 → `OPEN` → `idle`

### 期待結果

- `ready=true` のイベントが新たに 1 回出る（合計 `true` / `false` / `true`）
- 監視は 1 つだけ（`hasObservers()` が true で、重複登録による二重送出がない）

## UT-SCV-024 release（ビュー破棄）では ready=false を送らず、監視を外す

- **ID**: UT-SCV-024
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

ビューの破棄時には、JS 側のビューがすでに無いため `ready=false` を送らない（破棄済みの React タグへイベントを出さない）ことを確認する。

### 前提条件

- UT-SCV-017 と同じ。`OPEN` まで進めて `ready=true` を送った状態

### 入力

- `view.release()` → `idle` → `cameraStateLive` に `CLOSED` → `idle`

### 期待結果

- `release()` の前後で `onCameraReadyChange` のイベントが増えない（`true` の 1 回のまま）
- `cameraStateLive.hasObservers()` が false
- `release()` 後の `takePhoto()` は `E_CAMERA_UNAVAILABLE`（UT-SCV-006 と同じ）

## UT-SCV-025 バインドに失敗したときは ready を送らない

- **ID**: UT-SCV-025
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

起動に失敗したときは `onCameraError` だけを送り、`onCameraReadyChange` は送らない（true も false も）ことを確認する。起動中に active が false に戻った場合も同様。

### 前提条件

- 場合（`it.each`）:
  - `provider.bindToLifecycle` が `IllegalArgumentException("no camera")` を投げる
  - `future.get()` が `ExecutionException` を投げる（UT-SCV-009 と同じ）
  - Activity が `LifecycleOwner` でない
  - `setActive(true)` → `setActive(false)` の後にリスナーが実行される（UT-SCV-008 と同じ）

### 入力

- `setActive(true)` → リスナーを実行 → `idle`

### 期待結果

- `onCameraReadyChange` のイベントが 0 回
- 最初の 3 つでは `onCameraError`（`E_CAMERA_UNAVAILABLE`）が 1 回。4 つ目では `onCameraError` も 0 回
- `cameraState` の監視が登録されていない（`hasObservers()` が false。バインド自体が行われない場合は監視対象なし）
- `imageCapture` は null のまま

## UT-SCV-026 CameraReadyChangeEvent のデータと、イベント名

- **ID**: UT-SCV-026
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`ready` の値がそのままデータになること、イベント名が Manager の登録と一致することを確認する。

### 前提条件

- UT-SCV-010 と同じ（`Arguments.createMap()` を記録用のフェイクに差し替える）

### 入力

- `CameraReadyChangeEvent(1, 42, ready).getEventData()`（`it.each`: `true` / `false`）

### 期待結果

- `putBoolean("ready", true)` / `putBoolean("ready", false)`。これ以外のキーがない
- `CameraReadyChangeEvent.NAME == "topCameraReadyChange"`。`getEventName()` が `NAME` を返す
- `surfaceId` / `viewTag` が引数のとおり（`1` / `42`）

## UT-SCV-027 ready のイベントの発行先は、ビューの dispatcher・surfaceId・viewTag

- **ID**: UT-SCV-027
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

撮影結果（UT-SCV-004）と同様に、準備完了イベントが正しい送り先（このビューの React タグ）に出ることを確認する。

### 前提条件

- UT-SCV-017 と同じ。`view.id = 42`、`getSurfaceId = 1`

### 入力

- `OPEN` まで進める

### 期待結果

- `getEventDispatcherForReactTag` で得た dispatcher に `CameraReadyChangeEvent` が渡される（`surfaceId = 1`、`viewTag = 42`、`ready = true`）

## UT-SCV-028 ready の通知は撮影の結果・エラーのイベントと独立している

- **ID**: UT-SCV-028
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### 概要

準備完了の通知が、`takePhoto` の「要求に 1 回だけ結果を返す」規則（UT-SCV-002）に影響せず、またその逆もないことを確認する。

### 前提条件

- UT-SCV-017 と同じ。`OPEN` まで進めて `imageCapture` も設定。`capturer.capture` が `Saved(...)` を返す

### 入力

- `takePhoto()` → `cameraStateLive` に `CLOSED` → `OPEN` → `advanceUntilIdle` と `idle`

### 期待結果

- `onCaptureResult` のイベントが 1 回（`ok=true`）
- `onCameraReadyChange` のイベントが `true` / `false` / `true` の 3 回
- 状態が変わっても `takePhoto` の結果の件数・内容が変わらない

### 3-7. Manager への登録（SnapCameraViewManager）

## UT-SCV-029 Manager の登録イベントに onCameraReadyChange が含まれ、既存の 2 件と衝突しない

- **ID**: UT-SCV-029
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`topCameraReadyChange` が `onCameraReadyChange` として登録され、イベント名が他の 2 つと重複しないこと、`SnapCameraViewManager` のイベント名定数が各 Event の `NAME` と一致することを確認する（UT-SCV-013 の登録件数の更新に対する個別の確認）。

### 前提条件

- `SnapCameraViewManager()`

### 入力

- `getExportedCustomDirectEventTypeConstants()`

### 期待結果

- キー `CameraReadyChangeEvent.NAME`（`"topCameraReadyChange"`）の値が `{ registrationName: "onCameraReadyChange" }`
- キーは `CaptureResultEvent.NAME`・`CameraErrorEvent.NAME`・`CameraReadyChangeEvent.NAME` の 3 つが互いに異なる
- JS の Codegen 仕様（`SnapCameraViewNativeComponent` の `onCameraReadyChange`）のイベント名と一致（ビルドでの型整合は対象外）

### 3-8. 監視開始時の直前の値の扱い（SnapCameraView、2026-12-11 追加）

## UT-SCV-030 監視開始時に LiveData が渡す直前の値では ready を送らず、以後の変化だけで判定する

- **ID**: UT-SCV-030
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

`LiveData.observe()` は、呼び出しの中で（同期的に）直前の値を渡す。再バインド直後は前回セッションの `OPEN` が残っているため、その値で `ready=true` を送ると、実際にはまだ開いていないカメラで撮影ボタンが押せてしまい、その後の本当の遷移で `false` → `true` とチャタリングする（IT-CAM-052 で発生）。監視開始の呼び出し中に渡された値は無視し、以後の変化だけで ready を判定することを確認する。

### 前提条件

- 1 章のカメラ準備完了の再現どおり（`provider`・`camera`・Activity）。`cameraStateLive` は `MutableLiveData<CameraState>` で、`bindToLifecycle` が返す `camera.cameraInfo.cameraState` として、**`setActive(true)` より前に**初期値を設定しておく（監視開始の時点で値を持つ状態を作る）
- Activity の `LifecycleOwner` は STARTED 以上（`observe()` が即座に値を配信する状態）
- 場合（`it.each`）:
  - A: 初期値 `OPEN`（前回セッションの `OPEN` が残っている）
  - B: 初期値 `CLOSED`（OPEN 以外。`PENDING_OPEN` / `OPENING` / `CLOSING` も確認してよい）

### 入力

- A / B 共通: `setActive(true)` → プロバイダーのリスナーを実行（バインドまで進める）→ `idle`（ここで一度確認）→ `cameraStateLive` に `OPENING` → `idle` → `OPEN` → `idle`

### 期待結果

- A:
  - バインド直後（`observe()` が初期値 `OPEN` を渡した時点、および `idle` の後）は、`onCameraReadyChange` のイベントが 0 回（`ready=true` を送らない）
  - `OPENING` の時点でも 0 回（もともと `ready=false` のため `false` も送らない）
  - その後 `OPEN` になった時点で、`onCameraReadyChange` が 1 回: `ready = true`（合計 1 回）
- B:
  - 監視開始時の値（`CLOSED` など）では何も送らない（0 回。ready はもともと `false` なので `false` も送らない）
  - その後 `OPENING` → `OPEN` と変化したら `ready=true` が 1 回（合計 1 回）
- 両方で `cameraStateLive.hasObservers()` が true で、監視は 1 つだけ
- `true` の後に `false` が送られていない（チャタリングなし）

## 世代管理（PR #1 レビュー指摘、2026-12-12 追加）

### 3-9. 古いプロバイダー準備完了リスナーの無効化（SnapCameraView）

## UT-SCV-031 タブを離れてすぐ戻ったとき、古い世代のリスナーは何もせず、最新のリスナーだけがバインドする

- **ID**: UT-SCV-031
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

`bind()` は呼ばれるたびに、`unbind()` も呼ばれるたびに `bindGeneration` を増やす。`ProcessCameraProvider.getInstance` の `Future` のリスナーは、`active` でない、または自分の世代が最新でなければ何もしない。`setActive(true)` → `setActive(false)` → `setActive(true)` と素早く切り替え、1 回目の `Future` のリスナーが 2 回目の `bind()` の後に実行されても、古いリスナーが `unbindAll` / `bindToLifecycle` を呼ばず、`cameraState` の監視を二重に付けないことを確認する（`active` は再び true なので、UT-SCV-008 の `active` による判定だけでは防げない）。リスナーの実行順が逆（新しい方が先）でも、古い方は何もしないことを合わせて確認する。

### 前提条件

- 1 章のカメラ準備完了の再現どおり（`provider`・`camera`・`cameraStateLive`・Activity）。ただし `getInstance(context)` は呼ばれるたびに、完了済みの別々の `ListenableFuture`（`future1`、`future2`）を順に返し、各 `addListener` に渡されたリスナーを即実行せずに保持する（`listener1`、`listener2`。手動で任意の順に実行できる）
- `provider.bindToLifecycle` は `camera` を返す。`cameraStateLive` は初期値なし
- 場合（`it.each`）:
  - A: 古い方が後に実行される（`listener2` の後に `listener1`）
  - B: 古い方が先に実行される（`listener1` の後に `listener2`。1 回目のリスナーが 2 回目の `bind` の後に実行される）

### 入力

- 共通: `setActive(true)` → `setActive(false)` → `setActive(true)`（ここまでで `getInstance` が 2 回呼ばれ、リスナーは未実行）
- A: `listener2` を実行（メインスレッド）→ `idle` → `listener1` を実行 → `idle` → `cameraStateLive` に `OPEN` → `idle`
- B: `listener1` を実行 → `idle` → `listener2` を実行 → `idle` → `cameraStateLive` に `OPEN` → `idle`

### 期待結果

- 両方で、古い世代のリスナー（`listener1`）は何もしない: `future1.get()` が呼ばれない／`provider.unbindAll()` と `provider.bindToLifecycle` が `listener1` の実行によって呼ばれない／`onCameraError` のイベントが出ない
- 両方で、最新のリスナー（`listener2`）だけがバインドする: `provider.bindToLifecycle` が合計 1 回のみ
- 両方で、`cameraStateLive.hasObservers()` が true で、監視は 1 つだけ（二重に付いていない）
- 両方で、`OPEN` の後に `onCameraReadyChange` が 1 回: `ready = true`（二重送出がない）
- B で `listener1` を実行した時点では、`imageCapture` は null のまま（古いリスナーが撮影可能な状態を作らない）

## 自動撮影（O-05。2026-12-20 追加）

- 対象機能: 自動撮影（changes/20261220-auto-capture）
- 対象: `bridge/SnapCameraView.kt` の `setAutoCapture` / `setTargetLabels` / `setThreshold`、`updateAnalyzer`（analyzer の開始・停止）、`fire`（発火で撮影）、`capture(trigger)`（手動と自動の共通）、`setAutoState`（`onAutoCaptureStatus`）、`release`、`bind` / `unbind` での `ImageAnalysis`。`bridge/CameraEvents.kt` の `CaptureTrigger`、`CaptureResultEvent`（`trigger` / `label`）、`AutoCaptureStatusEvent`。`bridge/SnapCameraViewManager.kt` の `autoCapture` / `targetLabels` / `threshold` の props と、`onAutoCaptureStatus` の登録
- インプット: 詳細設計書 1-8（自動撮影のシーケンス。analyzer は「active かつ autoCapture かつ labels が空でなく、ImageAnalysis がバインド済み」のときだけ開始。停止は `clearAnalyzer()`、`analysisExecutor` に `close()` を積む、`onAutoCaptureStatus(off)`（破棄時は送らない）。止めた analyzer の遅れた通知を無視。発火しても撮影できなければ結果を送らず `rearm()`。保存に失敗しても「待つ」のまま）、2-4（SnapCameraView / Manager / CameraEvents）、6-1（`CaptureResult.trigger` / `label`、`AutoCaptureStatus.state` の 6 値、`onCaptureResult` は撮影を始められた自動撮影だけ 1 回）、6-5（ImageAnalysis は常にバインド）、5-1-1（ANALYSIS_SIZE）、8（テスト方針: props の組み合わせによる analyzer の開始・停止、停止時のモデルの解放、遅れた通知の無視、`rearm`、`trigger`/`label`、`AutoCaptureStatusEvent`）。コードレビュー（tasklist）: 撮影できなかった自動撮影の `rearm()`、自動撮影の保存中は `saving`

### 追加分の方針

- 既存分と同じく JUnit 5 + Robolectric + MockK で JVM 上で実行する（実行手段: junit）。実カメラ・実モデルは使わない。`WritableMap` のフェイク、`UIManagerHelper` の差し替え、`Dispatchers.setMain`、イベントの捕捉は 1 章と同じ。
- `SnapCameraView` のコンストラクタ引数に `newDetector: () -> YoloDetector`（MockK の `YoloDetector`。`labels`・`detect`・`close` を持つ。呼び出し回数を数える）を注入する。
- `active` と `imageAnalysis` は、`imageCapture` と同じくリフレクションで設定する（`ImageAnalysis` は `mockk<ImageAnalysis>(relaxed = true)`。`setAnalyzer(executor, analyzer)` の引数を `slot` で受け、`clearAnalyzer()` の呼び出しを記録する）。バインドそのもの（UT-SCV-048）だけ、`ProcessCameraProvider` のモック（1 章）を使う。
- `FrameAnalyzer` は実物を使う。`setAnalyzer` で受けた analyzer に、MockK の `ImageProxy`（`toBitmap()` が Robolectric の Bitmap を返す）を `analyze` で渡して通知を起こす。`SystemClock` に依存する `now` は既定のままだと決定性がないので、フレームの間引き（200 ms）を避けるため、1 つの analyzer には 1 フレームだけ渡す。2 フレーム必要な発火（2 フレーム連続）が必要なテストでは、`mockkConstructor(FrameAnalyzer::class)` で `rearm` を記録しつつ、発火のコールバック（`onFire` / `onState`）をテストから直接呼べるよう、`FrameAnalyzer` 生成時の引数を `slot` で捕捉して使う（`onFire(TargetHit(...))`、`onState(AutoCaptureState.WATCHING, null)`）。
- 通知はメインスレッドへ `post` されるため、`shadowOf(Looper.getMainLooper()).idle()` で進める。解析スレッド（`analysisExecutor`）での `close()` は、`verify(timeout = 5000)` で完了を待つ。固定の `sleep` は使わない。
- 手動撮影の保存中を作るには、`capturer.capture` が `CompletableDeferred` で止まる（未決着）ようにする。
- 既存ケースへの影響（既存の記述は変更せず、実装者がテストコードで合わせる）: UT-SCV-010・011 の `CaptureResultEvent` のデータは、既存のキーに加えて `trigger`（手動は `"manual"`）と `label`（手動は null）を持つ。UT-SCV-013 の Manager の登録イベントは 3 件から 4 件（`topAutoCaptureStatus → onAutoCaptureStatus` を追加）になる（UT-SCV-053 で確認する）。UT-SCV-001〜005 の結果イベントも `trigger = "manual"` になる。
- 対象外: `FrameAnalyzer` の内部（frame-analyzer.md）、`AutoCaptureTrigger`（auto-capture-trigger.md）、`PhotoCapturer` の中身、実カメラでの検出・実際の `ImageAnalysis` の動作（android-instrumented・maestro）、JS 側の表示（camera-screen.md）。

### 追加分のテストデータ方針

- 対象ラベル: `setOf("cat","dog")`、しきい値 0.5f。発火の対象: `TargetHit("cat", 0.9f)`。
- 撮影結果: `CaptureOutcome.Saved("SNAP_20261220_101500.jpg")`、`CaptureOutcome.Failed(ErrorCode.E_CAPTURE_FAILED)`。
- `surfaceId = 1`、`viewTag = 42`。テストごとにモックを新規に作り、`@AfterEach` で `unmockkAll()` と `Dispatchers.resetMain()`。

### 3-10. analyzer の開始・停止（props の組み合わせ）

## UT-SCV-032 analyzer は 4 つの条件がすべてそろったときだけ開始する

- **ID**: UT-SCV-032
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### 概要

「active」「autoCapture」「ラベルが空でない」「ImageAnalysis がバインド済み」のうち 1 つでも欠ければ `setAnalyzer` を呼ばないことを確認する。

### 前提条件

- 追加分の方針のとおり（`imageAnalysis` はモック）

### 入力

- 次の 5 通り（`it.each` 相当）で、`setAutoCapture` / `setTargetLabels` と `active`・`imageAnalysis` を設定する
  - A: `active=false`（ほかは満たす）
  - B: `autoCapture=false`
  - C: ラベルが空
  - D: `imageAnalysis=null`（バインド前、またはバインド失敗）
  - E: すべて満たす

### 期待結果

- A〜D: `setAnalyzer` が呼ばれず、`onAutoCaptureStatus` のイベントも出ない
- E: `setAnalyzer(analysisExecutor, FrameAnalyzer)` が 1 回

## UT-SCV-033 props を設定する順序に関係なく開始し、同じ値の再設定では二重に開始しない

- **ID**: UT-SCV-033
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

`setAutoCapture(true)` → `setTargetLabels` と、その逆順のどちらでも 1 回だけ開始することと、同じ値の繰り返しの設定（React の再描画）で再開始しないことを確認する。

### 前提条件

- `active=true`、`imageAnalysis` はモック

### 入力

- A: `setAutoCapture(true)` → `setTargetLabels({"cat"})` → `setAutoCapture(true)` → `setTargetLabels({"cat"})`
- B: `setTargetLabels({"cat"})` → `setAutoCapture(true)`

### 期待結果

- A・B とも `setAnalyzer` が合計 1 回、`clearAnalyzer` が 0 回

## UT-SCV-034 autoCapture を false にすると停止し、モデルを解析スレッドで閉じ、off を通知する

- **ID**: UT-SCV-034
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

停止時に、analyzer を CameraX から外し（`clearAnalyzer`）、`close()` を `analysisExecutor` に積み（解析中のフレームの後に、同じスレッドでモデルを閉じる）、`off` を 1 回送ることを確認する。

### 前提条件

- 開始済み。analyzer が最初のフレームでモデル（`YoloDetector` のモック）を読み込んだ状態

### 入力

- `analysisExecutor` を塞ぐ処理（`CountDownLatch` で待つタスク）を先に積んでおく → `setAutoCapture(false)` → 塞ぎを解く

### 期待結果

- `clearAnalyzer()` が 1 回
- 塞ぎが解けるまで `detector.close()` は呼ばれず、解けた後に 1 回、解析スレッド（呼び出しスレッドではない）で呼ばれる
- `onAutoCaptureStatus` に `state = "off"`、`errorCode = null` が 1 回

## UT-SCV-035 ラベルが空になる、active が false になる場合も同様に停止する

- **ID**: UT-SCV-035
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

停止の契機（ラベルを空にする、`setActive(false)`＝タブを離れる・バックグラウンド）ごとに、UT-SCV-034 と同じ後始末が行われることを確認する。

### 前提条件

- 開始済み

### 入力

- A: `setTargetLabels(emptySet())`
- B: `setActive(false)`（`unbind` 経由。`imageAnalysis` が null になる前に停止する）

### 期待結果

- A・B とも `clearAnalyzer()` が 1 回、`detector.close()` が 1 回、`off` が 1 回
- B: `provider.unbindAll()` も呼ばれる。再び `setActive(true)` で再バインドされ、条件がそろえば新しい analyzer が開始する（UT-SCV-036）

## UT-SCV-036 停止後に再開すると、新しい analyzer とモデルを使う

- **ID**: UT-SCV-036
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

停止した analyzer を再利用せず、再開のたびに新しい `FrameAnalyzer`（新しいモデルの読み込み）になることを確認する。

### 前提条件

- 開始 → 最初のフレームでモデルを読み込み → 停止済み

### 入力

- `setAutoCapture(true)`（再開）→ 新しい analyzer に最初のフレームを渡す

### 期待結果

- `setAnalyzer` が合計 2 回で、2 回目の analyzer は 1 回目と別のインスタンス
- `newDetector` が合計 2 回（フレームごとではなく開始ごとに 1 回）

## UT-SCV-037 release（ビューの破棄）は停止するが、off を通知しない

- **ID**: UT-SCV-037
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

破棄時は JS 側ビューがなくなっているため、状態イベントを送らないこと、ただしモデルは閉じることを確認する。

### 前提条件

- 開始済み（モデル読み込み済み）

### 入力

- `view.release()`

### 期待結果

- `clearAnalyzer()` が 1 回、`detector.close()` が 1 回
- `onAutoCaptureStatus` のイベントが 1 件も出ない（`off` も出ない）

## UT-SCV-038 対象ラベル・しきい値の変更は、analyzer を作り直さずに共有の値を差し替える

- **ID**: UT-SCV-038
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

ラベルやしきい値が変わっても analyzer は再開始せず、`targets`（`AtomicReference`）が新しいインスタンスに丸ごと差し替わることを確認する。内容が同じなら差し替えない（解析側が不要にリセットされない）。

### 前提条件

- 開始済み。`targets` の参照をリフレクションで読む

### 入力

- A: `setTargetLabels({"cat","dog"})` → `setTargetLabels({"dog","cat"})`（順序違いで同じ集合）
- B: `setTargetLabels({"cat"})`（別の内容）
- C: `setThreshold(0.5f)`（同じ値）→ `setThreshold(0.7f)`
- D: 初期状態の `targets`

### 期待結果

- A: 2 回目は差し替えない（同じインスタンス）
- B: 新しいインスタンス。`labels = {"cat"}`、`threshold` は変わらない
- C: 同じ値では差し替えない。`0.7f` で新しいインスタンス（`labels` は維持）
- すべての場合で `setAnalyzer` / `clearAnalyzer` は増えない
- D: 初期値は `labels = {}`、`threshold = Settings.DEFAULT_THRESHOLD`（0.5f）

## UT-SCV-039 しきい値の変更だけでは analyzer を開始・停止しない

- **ID**: UT-SCV-039
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`setThreshold` は analyzer の開始条件に含まれないことを確認する。

### 前提条件

- A: autoCapture 無効の状態。B: 開始済み

### 入力

- `setThreshold(0.8f)`

### 期待結果

- A: `setAnalyzer` が呼ばれない。B: `clearAnalyzer` が呼ばれない

### 3-11. 解析スレッドからの通知（遅れた通知の無視、状態イベント）

## UT-SCV-040 止めた analyzer の遅れた通知（状態・発火）は無視する

- **ID**: UT-SCV-040
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

解析スレッドから `post` された通知が、メインスレッドで処理される前に analyzer が止められた場合、その通知で撮影や状態イベントが起きないことを確認する（設計書 1-8: `analyzer === 通知元` のときだけ使う）。再開した新しい analyzer が動いている間も、古い analyzer の通知は無視される。

### 前提条件

- 開始済み。捕捉した `onState` / `onFire` を使う

### 入力

- A: analyzer の `onState(WATCHING)` と `onFire(hit)` を呼ぶ（メインスレッドの `idle` はまだ進めない）→ `setAutoCapture(false)` → `idle`
- B: 1 回目の analyzer を停止し、再開（2 回目の analyzer）→ 1 回目の analyzer の `onFire(hit)` を呼ぶ → `idle`

### 期待結果

- A: `capturer.capture` が呼ばれない。`onAutoCaptureStatus` は停止による `off` のみ（`watching` は出ない）。`onCaptureResult` が出ない
- B: `capturer.capture` が呼ばれず、2 回目の analyzer の状態も変わらない

## UT-SCV-041 analyzer の状態通知を onAutoCaptureStatus に変換し、同じ状態を繰り返し送らない

- **ID**: UT-SCV-041
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`loading` / `watching` / `waiting` / `error` が JS の状態文字列になること、同じ状態の繰り返しは送らないこと、`error` だけは同じでも毎回送ること（`state != ERROR` の例外）、エラーコードが付くことを確認する。

### 前提条件

- 開始済み

### 入力

- `onState` を次の順に呼び、`idle` で進める: `(LOADING, null)`、`(WATCHING, null)`、`(WATCHING, null)`、`(WAITING, null)`、`(ERROR, MODEL_INVALID)`、`(ERROR, MODEL_INVALID)`

### 期待結果

- `onAutoCaptureStatus` のイベントが順に: `loading`、`watching`、`waiting`、`error`（`errorCode = "MODEL_INVALID"`）、`error`（同）の 5 件（2 つ目の `watching` は送らない）
- 各イベントの `errorCode` は、`error` 以外で null

## UT-SCV-042 発火すると自動撮影を始め、saving → 結果（trigger=auto, label）→ waiting の順にイベントを送る

- **ID**: UT-SCV-042
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

`onFire(TargetHit("cat", 0.9f))` で既存の撮影処理（`PhotoCapturer`）が呼ばれ、画面が保存中を表示できるよう `saving` が送られ、保存が済むと結果イベントに `trigger="auto"` と `label="cat"` が付き、続いて `waiting` に戻ることを確認する。

### 前提条件

- 開始済み。`imageCapture` はモック。`capturer.capture` は `CompletableDeferred` で保留し、後で `Saved("SNAP_20261220_101500.jpg")` で完了させる

### 入力

- analyzer の `onState(WAITING)` → `onFire(TargetHit("cat", 0.9f))` → `idle` → 保存を完了 → `advanceUntilIdle`

### 期待結果

- `capturer.capture` が 1 回
- イベントの並びが `onAutoCaptureStatus(waiting)`、`onAutoCaptureStatus(saving)`、`onCaptureResult`（`ok=true`、`fileName="SNAP_20261220_101500.jpg"`、`errorCode=null`、`trigger="auto"`、`label="cat"`）、`onAutoCaptureStatus(waiting)`
- 保存の完了前は `onCaptureResult` が出ていない。`onCaptureResult` は 1 回だけ

## UT-SCV-043 自動撮影の保存に失敗しても、結果を送り、待機（waiting）に戻して再撮影しない

- **ID**: UT-SCV-043
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

自動撮影の保存失敗（フォルダの権限喪失など）で、`ok=false` の結果（`trigger="auto"`、`label` 付き）が 1 回送られ、状態は `waiting` に戻ること、`rearm()` を呼ばない（すぐ撮り直して同じ失敗を繰り返さない。設計書 1-8）ことを確認する。

### 前提条件

- 開始済み。`capturer.capture` が `Failed(E_CAPTURE_FAILED)` を返す。`FrameAnalyzer.rearm` を `mockkConstructor` + `callOriginal` で記録

### 入力

- `onFire(TargetHit("cat", 0.9f))` → `advanceUntilIdle`

### 期待結果

- `onCaptureResult` が 1 回: `ok=false`、`fileName=null`、`errorCode="E_CAPTURE_FAILED"`、`trigger="auto"`、`label="cat"`
- 最後の状態イベントが `waiting`
- `rearm()` が 0 回

## UT-SCV-044 撮影を始められない発火は結果を送らず、rearm() で監視に戻す

- **ID**: UT-SCV-044
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

発火したとき、手動撮影の保存中、またはカメラ停止直後（`imageCapture == null`）で撮影を始められなかった場合、利用者が頼んだものではないため結果イベントを送らず、`saving` も送らず、`FrameAnalyzer.rearm()` を呼ぶことを確認する（コードレビュー [中]）。

### 前提条件

- 開始済み。`FrameAnalyzer.rearm` を記録
- A: 手動撮影（`takePhoto`）が保存中（`capturer.capture` が保留）
- B: `imageCapture = null`

### 入力

- `onFire(TargetHit("cat", 0.9f))` → `idle`

### 期待結果

- A・B とも: `capturer.capture` が追加で呼ばれない（A は手動分の 1 回のみ、B は 0 回）
- A・B とも: `onCaptureResult`（自動分）が出ない。`onAutoCaptureStatus(saving)` が出ない
- A・B とも: `rearm()` が 1 回
- A: 手動撮影の保存はそのまま続き、完了すると手動の結果（`trigger="manual"`）が 1 回だけ出る

## UT-SCV-045 自動撮影の保存中に手動撮影を押すと、手動の失敗として結果を返す

- **ID**: UT-SCV-045
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

同時に保存できるのは 1 枚だけ。自動撮影の保存中に `takePhoto` が呼ばれたら、既存の規約（UT-SCV-002）どおり `E_CAPTURE_FAILED` を 1 回返し、`trigger="manual"`・`label=null` が付くことと、自動撮影の保存は続くことを確認する。

### 前提条件

- 自動撮影の保存中（`capturer.capture` が保留）

### 入力

- `view.takePhoto()`

### 期待結果

- `onCaptureResult` が 1 回: `ok=false`、`errorCode="E_CAPTURE_FAILED"`、`trigger="manual"`、`label=null`
- `capturer.capture` は自動分の 1 回のまま
- 自動撮影の保存を完了すると、自動の結果（`trigger="auto"`）が出る

## UT-SCV-046 保存中は analyzer が busy を見る（保存の完了・失敗・取り消しで解除）

- **ID**: UT-SCV-046
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

`FrameAnalyzer` に渡す `isBusy` が、手動・自動どちらの保存中も true で、完了・失敗・想定外の例外のいずれでも false に戻ることを確認する（保存中は解析を止めるため。コードレビュー [中]）。

### 前提条件

- 開始済み。analyzer の生成引数から `isBusy` を捕捉する

### 入力

- 手動撮影の保存を開始 → 完了、手動撮影が失敗（`Failed`）、`capturer.capture` が想定外の例外、自動撮影の保存を開始 → 完了

### 期待結果

- 各保存の開始から終了まで `isBusy() == true`、終了後は `false`
- 保存が始まる前も `false`

## UT-SCV-047 release 後は自動撮影の結果・状態イベントを送らない

- **ID**: UT-SCV-047
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

自動撮影の保存中にビューを破棄したら、撮影の取り消しにより結果・状態のイベントが出ないことを確認する（UT-SCV-006 の自動撮影版）。

### 前提条件

- 自動撮影の保存中（`capturer.capture` が保留）

### 入力

- `view.release()` → 保存を完了 → `advanceUntilIdle`

### 期待結果

- `onCaptureResult` が出ない。`onAutoCaptureStatus` も出ない

### 3-12. ImageAnalysis のバインド

## UT-SCV-048 バインド時に Preview・ImageCapture・ImageAnalysis を一緒にバインドし、条件がそろっていれば analyzer を開始する

- **ID**: UT-SCV-048
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

ImageAnalysis は自動撮影のオン・オフによらず常にバインドされる（再バインドによるプレビューの途切れを避ける。設計書 6-5）。バインドの完了前に `autoCapture` とラベルが設定されていた場合は、バインド完了で analyzer が開始することを確認する。

### 前提条件

- 1 章のカメラ準備完了の再現（`provider`・`camera`・`cameraStateLive`・Activity）。`ImageAnalysis.Builder` は `mockkConstructor` で差し替え、`build()` がモックの `ImageAnalysis` を返す（差し替えが JVM でできなければ、このケースは `android-instrumented` に移す）
- A: `setAutoCapture(true)` と `setTargetLabels({"cat"})` を先に設定。B: 何も設定しない

### 入力

- `setActive(true)` → `idle`

### 期待結果

- 両方で `provider.bindToLifecycle` が、Preview・ImageCapture・ImageAnalysis の 3 つのユースケースで 1 回
- A: バインド後に `setAnalyzer` が 1 回。B: `setAnalyzer` は呼ばれない（その後 `setAutoCapture(true)` と `setTargetLabels` で開始する）
- 自動撮影のオン・オフを切り替えても `bindToLifecycle` / `unbindAll` が増えない

## UT-SCV-049 バインドに失敗したときは analyzer を開始しない

- **ID**: UT-SCV-049
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`bindToLifecycle` が例外を投げ、`imageAnalysis` が null に戻った状態で、`autoCapture` / ラベルを設定しても analyzer が開始せず、例外にならないことを確認する（UT-SCV-009 の自動撮影版）。

### 前提条件

- `bindToLifecycle` が例外を投げる

### 入力

- `setActive(true)` → `idle` → `setAutoCapture(true)` → `setTargetLabels({"cat"})`

### 期待結果

- `onCameraError`（`E_CAMERA_UNAVAILABLE`）が 1 回
- `setAnalyzer` が呼ばれない。`onAutoCaptureStatus` が出ない

## UT-SCV-050 再バインドでは、古い ImageAnalysis から外し、新しい ImageAnalysis に新しい analyzer を設定する

- **ID**: UT-SCV-050
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

タブを離れて戻る（`setActive(false)` → `true`）とき、`unbind` が `imageAnalysis` を null にする前に analyzer を止め、再バインドで作られた新しい `ImageAnalysis` に新しい analyzer が設定されることを確認する。

### 前提条件

- UT-SCV-048 の再現。`autoCapture=true`、ラベル設定済み、開始済み

### 入力

- `setActive(false)` → `idle` → `setActive(true)` → `idle`（2 回目の `bindToLifecycle` は新しい `ImageAnalysis` のモックを使う）

### 期待結果

- 1 つ目の `ImageAnalysis` の `clearAnalyzer()` が 1 回、1 回目のモデルが閉じられる
- 2 つ目の `ImageAnalysis` に `setAnalyzer` が 1 回（別の analyzer インスタンス）
- `off` が 1 回（停止時）。再開後に `loading` を analyzer から受けると通知される

### 3-13. イベントのデータ（CaptureResultEvent / AutoCaptureStatusEvent）と Manager

## UT-SCV-051 CaptureResultEvent は trigger と label を持つ

- **ID**: UT-SCV-051
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`onCaptureResult` のデータ（Codegen の `CaptureResult`）に、手動・自動の別と自動撮影のラベルが入ることを確認する。成功・失敗の既存の項目も維持される。

### 前提条件

- `Arguments.createMap()` を記録用のフェイクに差し替え

### 入力

- `CaptureResultEvent(1, 42, outcome, trigger)` の `getEventData()` を次の 4 通りで取る（`it.each` 相当）
  - A: `Saved("SNAP_20261220_101500.jpg")`、`CaptureTrigger.Manual`
  - B: `Failed(E_CAPTURE_FAILED)`、`CaptureTrigger.Manual`
  - C: `Saved("SNAP_20261220_101500.jpg")`、`CaptureTrigger.Auto("cat")`
  - D: `Failed(FOLDER_PERMISSION_LOST)`、`CaptureTrigger.Auto("日本語 ラベル")`

### 期待結果

- A: `ok=true`、`fileName` 文字列、`errorCode` は null、`trigger="manual"`、`label` は null（`putNull`）
- B: `ok=false`、`fileName` は null、`errorCode="E_CAPTURE_FAILED"`、`trigger="manual"`、`label` は null
- C: `ok=true`、`trigger="auto"`、`label="cat"`
- D: `ok=false`、`errorCode="FOLDER_PERMISSION_LOST"`、`trigger="auto"`、`label="日本語 ラベル"`（文字化けなし）
- イベント名は `topCaptureResult`。キーは `ok`・`fileName`・`errorCode`・`trigger`・`label` の 5 つだけ

## UT-SCV-052 AutoCaptureStatusEvent のデータと、イベント名

- **ID**: UT-SCV-052
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`onAutoCaptureStatus` のデータ（`state`、`errorCode`）とイベント名を確認する。`errorCode` が null のときは `putNull`、あるときは文字列。

### 前提条件

- `Arguments.createMap()` を記録用のフェイクに差し替え

### 入力

- `AutoCaptureStatusEvent(1, 42, state, errorCode)` を、`("off", null)`、`("loading", null)`、`("watching", null)`、`("waiting", null)`、`("saving", null)`、`("error", "MODEL_INVALID")` で作り、`getEventData()` と `getEventName()` を取る

### 期待結果

- イベント名が `topAutoCaptureStatus`
- `state` が入力と同じ文字列。`errorCode` は `error` だけ `"MODEL_INVALID"` の文字列、ほかは null（`putNull`）
- キーは `state`・`errorCode` の 2 つだけ（Codegen の `AutoCaptureStatus` と一致）

## UT-SCV-053 Manager の登録イベントに onAutoCaptureStatus が含まれる

- **ID**: UT-SCV-053
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`getExportedCustomDirectEventTypeConstants()` が 4 件（`topCaptureResult → onCaptureResult`、`topCameraError → onCameraError`、`topCameraReadyChange → onCameraReadyChange`、`topAutoCaptureStatus → onAutoCaptureStatus`）を返し、キー同士が衝突しないことを確認する。UT-SCV-013（3 件）を置き換える。

### 前提条件

- なし

### 入力

- `SnapCameraViewManager().getExportedCustomDirectEventTypeConstants()`

### 期待結果

- 4 件。各値が `mapOf("registrationName" to "<on...>")`
- `AutoCaptureStatusEvent.NAME == "topAutoCaptureStatus"`

## UT-SCV-054 Manager の autoCapture・threshold の props はビューに委譲し、既定値を持つ

- **ID**: UT-SCV-054
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

`setAutoCapture`・`setThreshold` が `SnapCameraView` に委譲されること（`view` は MockK）と、`@ReactProp` の既定値（`autoCapture = false`、`threshold = 0.5f`。Codegen 仕様の既定と同じ）を確認する。

### 前提条件

- `view` は MockK の `SnapCameraView`

### 入力

- `manager.setAutoCapture(view, true)`、`manager.setThreshold(view, 0.7f)`
- リフレクションで `@ReactProp` の `name` と `defaultBoolean` / `defaultFloat` を読む

### 期待結果

- `view.setAutoCapture(true)`、`view.setThreshold(0.7f)` が各 1 回
- プロパティ名 `autoCapture`（既定 false）、`threshold`（既定 0.5f）、`targetLabels`

## UT-SCV-055 Manager の targetLabels は文字列だけを集合にしてビューに渡す

- **ID**: UT-SCV-055
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

`ReadableArray` を `Set<String>` に変換するときの扱いを確認する（文字列以外・null・重複・空）。

### 前提条件

- `ReadableArray` は `JavaOnlyArray` か、`size` / `getType` / `getString` を持つフェイク
- `view` は MockK

### 入力

- A: `["cat","dog"]`
- B: `["cat", 1, null, true, "dog"]`（文字列以外が混ざる）
- C: `["cat","cat"]`
- D: `[]`
- E: `null`（prop を未設定に戻したとき）
- F: `["猫", ""]`

### 期待結果

- `view.setTargetLabels` に渡る集合が、A: `{"cat","dog"}`、B: `{"cat","dog"}`、C: `{"cat"}`、D・E: 空集合、F: `{"猫", ""}`（空文字も値としては通す。保存時にネイティブが一覧にないものを捨てる）
- A の集合の順序は入力の順（`LinkedHashSet`）
- いずれも例外なし
