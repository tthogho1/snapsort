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
