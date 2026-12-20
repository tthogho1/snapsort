# 単体テスト仕様書: FrameAnalyzer

- 作成日: 2026-12-20
- 対象機能: 自動撮影 O-05（changes/20261220-auto-capture）
- 対象: `camera/FrameAnalyzer.kt`（`analyze`、`onFrame`（internal）、`rearm`、`close`、`MIN_INTERVAL_MS`）、`AutoCaptureTargets`、`AutoCaptureState`（`js` の値）
- インプット: 詳細設計書 1-8（自動撮影のシーケンス: 最初のフレームでモデル読み込み、LOADING → WATCHING、失敗は ERROR(MODEL_INVALID) で以後処理しない、保存中と 200 ms 未満のフレームは捨てる、発火、`rearm()`、`close()` は解析スレッドで）、2-4（FrameAnalyzer の責務）、4-3（Bitmap は推論後すぐ `recycle()`）、5-1-1（MIN_INTERVAL_MS=200）、6-1（`AutoCaptureStatus.state` の値）、6-5（解析フレームは `rotationDegrees` だけ回転して正立）、8（テスト方針: `FrameAnalyzer.onFrame`、状態の通知の重複排除、モデル読み込み失敗）。コードレビュー（tasklist）: `rearm()`、間引き 200 ms、保存中は解析しない、状態通知の重複なし

## 1. テスト方針

- JUnit 5 + Robolectric + MockK で JVM 上で実行する（実行手段: junit）。実カメラ・実モデルは使わない。次の 2 層に分ける。
  - `onFrame(detections, labels)`（internal）: 検出結果を直接渡す。`TargetMatcher` と `AutoCaptureTrigger`（実物）の接続、状態通知、発火、ターゲット差し替えによるリセット、`rearm()` を確認する。カメラ・Bitmap は不要。
  - `analyze(image)`: `ImageProxy` を MockK（`toBitmap()` が Robolectric で作った Bitmap を返し、`imageInfo.rotationDegrees` を返し、`close()` を記録する）にする。`YoloDetector` は MockK（`detect`・`labels`・`close`）。読み込み・間引き・保存中のスキップ・失敗・回転・解放を確認する。
- 依存の差し替え: `newDetector`（`{ detector }` または例外を投げる関数。呼ばれた回数を数える）、`targets`（`AtomicReference<AutoCaptureTargets>`）、`isBusy`（テストが切り替える `var`）、`onState` / `onFire`（呼び出しを記録するリスト）、`logger`（記録用 `Sink` の `AppLogger`）、`trigger`（既定の実物）、`now`（テストが進める `var time: Long` を返す）。固定の `sleep`・実時間は使わない。
- 注意: `analyze` は 1 フレームの中で `now()` を 1 回（間引き判定）、`onFrame` の中でさらに 1 回（トリガー用）呼ぶ。`now` は呼び出し回数ではなく、テストが設定した現在時刻を返す形にする。
- 解析スレッドでの実行（`ImageAnalysis` の `analysisExecutor`）は SnapCameraView の責務（snap-camera-view.md）。ここでは呼び出し元のスレッドで同期的に実行する。
- 対象外: 対象の判定（target-matcher.md）、発火・再監視の条件（auto-capture-trigger.md。ここでは接続だけを見る）、`YoloDetector` の中身（yolo-detector.md）、CameraX の `ImageAnalysis` へのバインド・Executor（snap-camera-view.md）、実モデル・実カメラでの検出（android-instrumented・総合）。

## 2. テストデータ方針

- labels: `["cat","dog","bird"]`。対象: `AutoCaptureTargets(setOf("cat"), 0.5f)`。
- 検出: 対象あり `[RawDetection(0, 0.9f)]`、対象なし `[RawDetection(2, 0.9f)]`、空 `[]`。
- 時刻: 200 ms 刻み（`time += 200`）を基本。境界は 199 / 200 ms。
- ImageProxy の Bitmap: 幅 640×高さ 480 の `Bitmap.createBitmap`（Robolectric）。`rotationDegrees` は 0 / 90 / 180 / 270。
- テストごとに Analyzer・モックを新規に作り、`@AfterEach` で `unmockkAll()`。

## 3. テストケース

### 3-1. onFrame（検出結果 → トリガー → 通知）

## UT-FA-001 対象が 2 フレーム続けて写ると onFire を 1 回呼ぶ

- **ID**: UT-FA-001
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

`TargetMatcher` と `AutoCaptureTrigger` が接続され、対象あり 2 フレームで発火し、対象のラベルとスコアが `onFire` に渡ることを確認する。

### 前提条件

- targets: `(setOf("cat"), 0.5f)`、`isBusy = false`

### 入力

- `onFrame([(0, 0.8f)], labels)`（t=0）→ `onFrame([(0, 0.9f)], labels)`（t=200）

### 期待結果

- `onFire` が 1 回、引数 `TargetHit("cat", 0.9f)`（2 フレーム目のもの）
- 1 フレーム目の後は `onFire` が呼ばれていない

## UT-FA-002 対象がないフレームでは発火せず、WATCHING を通知する

- **ID**: UT-FA-002
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

対象外のラベル、しきい値未満、検出なしのいずれでも発火しないことを確認する。

### 前提条件

- targets: `(setOf("cat"), 0.5f)`

### 入力

- 5 フレーム: `[(2, 0.99f)]`（対象外）、`[(0, 0.49f)]`（しきい値未満）、`[]`、`[(2, 0.9f)]`、`[(0, 0.4f)]`

### 期待結果

- `onFire` が 0 回
- `onState` は `(WATCHING, null)` が 1 回だけ

## UT-FA-003 状態の通知は変化したときだけ（重複しない）

- **ID**: UT-FA-003
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`report` が前回と同じ状態を送らないこと（画面の再描画・イベントの無駄を防ぐ）と、WATCHING → WAITING → WATCHING の遷移が通知されることを確認する。

### 前提条件

- 既定の `AutoCaptureTrigger`（2 フレーム・3 フレーム・2000 ms）

### 入力

- 対象あり 2 フレーム（t=0, 200）で発火 → 対象あり 3 フレーム（t=400, 600, 800）→ 対象なし（t=1000 から t=2800 まで 200 ms ごと）

### 期待結果

- `onState` の記録は合計 3 回: 1 フレーム目に `(WATCHING, null)`、2 フレーム目に `(WAITING, null)`、t=2800 のフレーム（最後に対象を見た t=800 から 2000 ms）で `(WATCHING, null)`
- それ以外のフレームでは `onState` が呼ばれない
- `onFire` は 1 回だけ

## UT-FA-004 WAITING の通知は onFire より先に行う

- **ID**: UT-FA-004
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

発火したフレームで、状態通知（WAITING）の後に `onFire` が呼ばれることを確認する（SnapCameraView は WAITING のあとに SAVING を送る前提。順序が逆だと、画面の状態が保存中より後に WAITING へ戻ってしまう）。

### 前提条件

- `onState` と `onFire` を 1 本の呼び出し記録に追記する

### 入力

- UT-FA-001 と同じ 2 フレーム

### 期待結果

- 記録の並びが `State(WATCHING)`、`State(WAITING)`、`Fire(cat)` の順

## UT-FA-005 保存中（busy）は発火せず、連続数も数えない

- **ID**: UT-FA-005
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`isBusy()` が true のフレームで `AutoCaptureTrigger` に busy が渡り、発火しないことを確認する。busy が終わったあと、新たに 2 フレーム続けて写ったときに発火する。

### 前提条件

- `isBusy` を切り替え可能にする

### 入力

- `isBusy = true` で対象あり 3 フレーム → `isBusy = false` で対象あり 2 フレーム

### 期待結果

- busy 中の 3 フレームでは `onFire` が 0 回
- busy が終わった 1 フレーム目は 0 回、2 フレーム目で 1 回

## UT-FA-006 対象ラベルが差し替えられると、トリガーを最初からやり直す

- **ID**: UT-FA-006
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

`targets` が別のインスタンスに差し替えられたら `trigger.reset()` され、連続数が持ち越されないことを確認する（設計書 1-8: 差し替えを検出したら reset）。

### 前提条件

- targets: `(setOf("cat"), 0.5f)`

### 入力

- A: 対象あり 1 フレーム → `targets.set(AutoCaptureTargets(setOf("cat","dog"), 0.5f))` → 対象あり 1 フレーム
- B: 発火済み（WAITING）→ `targets.set(…)` → 対象あり 2 フレーム

### 期待結果

- A: `onFire` が 0 回（差し替え前の 1 フレームは数えない）
- B: 差し替えたフレームで `(WATCHING)` が通知され、そこから 2 フレームで再び発火（合計 `onFire` 2 回）

## UT-FA-007 内容が同じでも、別のインスタンスに差し替えたらリセットする（参照の比較）

- **ID**: UT-FA-007
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

差し替えの検出は参照の比較（`!==`）であることを確認する。同じ内容の `AutoCaptureTargets` を新しく作って渡してもリセットされる（SnapCameraView は内容が変わらない場合は差し替えないので実害はないが、挙動として固定する）。`targets.get()` が同じインスタンスのままならリセットされない。

### 前提条件

- なし

### 入力

- A: 対象あり 1 フレーム → 同じ内容の新しい `AutoCaptureTargets` を set → 対象あり 1 フレーム
- B: 対象あり 1 フレーム（set しない）→ 対象あり 1 フレーム

### 期待結果

- A: `onFire` 0 回
- B: `onFire` 1 回

## UT-FA-008 しきい値の変更が次のフレームから反映される

- **ID**: UT-FA-008
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### 概要

`threshold` だけを変えた `AutoCaptureTargets` に差し替えたとき、新しいしきい値で判定されることを確認する。

### 前提条件

- targets: `(setOf("cat"), 0.5f)`

### 入力

- `[(0, 0.6f)]` を 2 フレーム（発火）→ `(setOf("cat"), 0.7f)` に差し替え → `[(0, 0.6f)]` を 3 フレーム → `[(0, 0.7f)]` を 2 フレーム

### 期待結果

- 差し替え後の `0.6f` の 3 フレームでは `onFire` が増えない（合計 1 回）
- 続く `0.7f`（しきい値ちょうど）の 2 フレームで発火（合計 2 回。差し替えで WATCHING に戻っているため）

## UT-FA-009 対象ラベルが空のときは何も拾わない

- **ID**: UT-FA-009
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

targets のラベルが空（SnapCameraView は通常この状態で analyzer を動かさないが、差し替えの途中などで届きうる）でも例外にならず、発火しないことを確認する。

### 前提条件

- targets: `(emptySet(), 0.5f)`

### 入力

- `[(0, 0.99f)]` を 5 フレーム

### 期待結果

- `onFire` 0 回、例外なし、`onState` は `(WATCHING, null)` が 1 回

## UT-FA-010 rearm() で、次のフレームから監視に戻す

- **ID**: UT-FA-010
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

発火したが撮影できなかった（他の撮影の保存中・カメラ停止直後）とき、`rearm()` で WATCHING に戻り、対象がまだ写っていればもう一度発火することを確認する（コードレビュー [中]）。

### 前提条件

- 発火済み（WAITING。`onFire` 1 回）。対象は写ったまま

### 入力

- `rearm()` → 対象あり 1 フレーム → 対象あり 1 フレーム

### 期待結果

- `rearm()` を呼んだだけでは `onState` に追加はない（次のフレームで反映される）
- 次の 1 フレーム目で `(WATCHING)` が通知され、`onFire` は増えない（0 から数え直し）
- さらに次のフレームで `onFire` が 2 回目（合計 2 回）

## UT-FA-011 rearm() は 1 回の要求につき 1 回だけ反映される

- **ID**: UT-FA-011
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

要求フラグが反映後に下ろされ、以後のフレームで毎回リセットされないことを確認する。

### 前提条件

- 発火済み（WAITING）

### 入力

- A: `rearm()` → 対象あり 2 フレーム（再発火）→ 対象あり 5 フレーム
- B: `rearm()` を 2 回続けて呼ぶ → 対象あり 2 フレーム

### 期待結果

- A: 再発火は 1 回だけ（合計 2 回）。続く 5 フレームでは発火しない（要求が残ってリセットされていない）
- B: 1 フレーム目で発火せず、2 フレーム目で発火（リセットは 1 回分。`rearm()` を 2 回呼んでも連続数を余計に消さない）

## UT-FA-012 発火前の途中でも rearm() は連続数を消す

- **ID**: UT-FA-012
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

WATCHING の途中（対象あり 1 フレームを数えた状態）で `rearm()` を呼ぶと、その数が消えることを確認する。

### 前提条件

- WATCHING で対象あり 1 フレームを渡した

### 入力

- `rearm()` → 対象あり 1 フレーム

### 期待結果

- 発火しない（`onFire` 0 回）

## UT-FA-013 rearm() は別スレッドから呼んでも反映される

- **ID**: UT-FA-013
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

`rearm()` はメインスレッドから、`onFrame` は解析スレッドから呼ばれる。別スレッドで呼んだ `rearm()` が、次のフレームで確実に見える（`@Volatile`）ことを確認する。

### 前提条件

- 発火済み（WAITING）

### 入力

- 別の `Thread` で `rearm()` を呼び、`join()` した後、呼び出し元スレッドで `onFrame` を実行

### 期待結果

- 次のフレームで `(WATCHING)` が通知される

## UT-FA-014 自動撮影の状態 AutoCaptureState の JS 値

- **ID**: UT-FA-014
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`onAutoCaptureStatus.state` として JS に渡る文字列が、Codegen 仕様（6-1）と一致することを確認する。

### 前提条件

- なし

### 入力

- `AutoCaptureState.values()` の `js`

### 期待結果

- `OFF="off"`、`LOADING="loading"`、`WATCHING="watching"`、`WAITING="waiting"`、`SAVING="saving"`、`ERROR="error"`（6 値のみ）

### 3-2. analyze（フレームの取り込み）

## UT-FA-015 最初のフレームでモデルを読み込み、LOADING → WATCHING を通知する

- **ID**: UT-FA-015
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

モデルは最初のフレームで読み込まれ（`newDetector` が 1 回呼ばれ）、以降のフレームでは読み込み直さないことと、通知の順序を確認する。

### 前提条件

- `newDetector` が成功する MockK の `YoloDetector`（`labels = ["cat","dog","bird"]`、`detect` は `[]`）を返す

### 入力

- `analyze(image)` を 3 回（t=0, 200, 400）

### 期待結果

- `newDetector` が 1 回
- `onState` が `(LOADING, null)` → `(WATCHING, null)` の順に 1 回ずつ
- `detect` が 3 回

## UT-FA-016 モデルを読み込めなければ ERROR を通知し、以後のフレームは処理しない

- **ID**: UT-FA-016
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

読み込みの失敗（`AppException(MODEL_INVALID)`）で、LOADING の後に ERROR(MODEL_INVALID) が通知され、ERROR ログが出て、以後は `newDetector` も `detect` も呼ばれないことを確認する。毎フレーム読み込みを繰り返さない。

### 前提条件

- `newDetector` が `AppException(ErrorCode.MODEL_INVALID, "…")` を投げる

### 入力

- `analyze(image)` を 5 回（t=0, 200, …）

### 期待結果

- `onState`: `(LOADING, null)` → `(ERROR, MODEL_INVALID)` の 2 回のみ
- `newDetector` が 1 回、`onFire` が 0 回
- `logger.e` が 1 回（コード MODEL_INVALID、原因の例外付き）
- 5 回とも `image.close()` が呼ばれる

## UT-FA-017 読み込みの失敗のコードを引き継ぐ。想定外の RuntimeException は MODEL_INVALID にする

- **ID**: UT-FA-017
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

`AppException` はそのコードを、それ以外の `RuntimeException`（例: LiteRT の `IllegalStateException`）は `MODEL_INVALID` として通知することを確認する。

### 前提条件

- なし

### 入力

- A: `newDetector` が `AppException(ErrorCode.INFERENCE_ERROR, …)` を投げる
- B: `newDetector` が `IllegalStateException("boom")` を投げる

### 期待結果

- A: `onState` の 2 件目が `(ERROR, INFERENCE_ERROR)`
- B: `onState` の 2 件目が `(ERROR, MODEL_INVALID)`、ログにはその例外が渡る
- どちらも例外は `analyze` の外へ出ない

## UT-FA-018 解析は最大 5 フレーム/秒に間引く（200 ms 未満のフレームは捨てる）

- **ID**: UT-FA-018
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

前回の解析から `MIN_INTERVAL_MS`（200 ms）未満のフレームでは推論しないことと、ちょうど 200 ms で解析することを確認する（コードレビュー [中]）。最初のフレームは時刻に関係なく解析する。

### 前提条件

- モデル読み込み成功

### 入力

- t=0（1 枚目）、t=199、t=200、t=399、t=400 の順に `analyze`
- 別ケース: 1 枚目の `now()` が 0 や負の値

### 期待結果

- `detect` は t=0・t=200・t=400 の 3 回（t=199 は前回 t=0 から 199 ms、t=399 は前回 t=200 から 199 ms のため捨てる）
- 5 回とも `image.close()` が呼ばれる
- 別ケースでも 1 枚目は解析される

## UT-FA-019 保存中（busy）のフレームは解析せず、間引きの基準時刻も進めない

- **ID**: UT-FA-019
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`isBusy()` が true の間は推論しない（保存する JPEG と CPU を取り合わない。コードレビュー [中]）。busy で捨てたフレームは間引きの基準時刻を更新しないので、busy が終わった最初のフレームは待たずに解析される。

### 前提条件

- モデル読み込み成功

### 入力

- t=0 を解析 → `isBusy = true` にして t=300, 500, 700 → `isBusy = false` にして t=720

### 期待結果

- `detect` は t=0 と t=720 の 2 回（busy の間は `toBitmap()` も呼ばれない。t=720 は直前の解析 t=0 から 200 ms 以上のため解析される）
- 全フレームで `image.close()`

## UT-FA-020 推論が失敗したフレームは捨て、次のフレームで再試行する

- **ID**: UT-FA-020
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`detect` が `AppException(INFERENCE_ERROR)` を投げても、警告ログを残して続け、エラー状態にならず、次のフレームで再び推論することを確認する（1 フレームの失敗で自動撮影全体を止めない）。

### 前提条件

- `detect` が 1 回目だけ `AppException(INFERENCE_ERROR)` を投げ、2 回目以降は `[]` を返す

### 入力

- t=0, 200, 400 の 3 フレーム

### 期待結果

- `detect` が 3 回呼ばれる
- `logger.w` が 1 回（フレームの推論失敗）
- 1 フレーム目の後の `onState` は `(LOADING)` のみ（`ERROR` は出ない）。2 フレーム目で `(WATCHING)` が追加される
- 例外は `analyze` の外へ出ない

## UT-FA-021 フレームを Bitmap にできなければ、そのフレームだけ捨てる

- **ID**: UT-FA-021
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`toBitmap()` が `RuntimeException`（例: 未対応の形式）を投げたとき、警告ログのみで、推論せず、ImageProxy を閉じることを確認する。

### 前提条件

- `image.toBitmap()` が `IllegalArgumentException` を投げる

### 入力

- `analyze(image)` 1 回

### 期待結果

- `detect` が 0 回、`logger.w` が 1 回、`image.close()` が 1 回
- `onState` は `(LOADING)` のみ。例外は外へ出ない

## UT-FA-022 解析した Bitmap は推論後に必ず recycle する

- **ID**: UT-FA-022
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

設計書 4-3 のとおり、推論後すぐに Bitmap を解放することを、成功時と推論失敗時の両方で確認する（`finally`）。

### 前提条件

- `toBitmap()` が `rotationDegrees = 0` の Bitmap を返す（同じインスタンスで確認できるよう保持する）

### 入力

- A: `detect` が成功
- B: `detect` が `AppException` を投げる

### 期待結果

- A・B とも、`detect` に渡した Bitmap が `isRecycled == true`

## UT-FA-023 フレームは rotationDegrees だけ回転して推論に渡し、元の Bitmap は解放する

- **ID**: UT-FA-023
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

縦持ちでは 90 度回転して正立させた画像を推論に使う（設計書 6-5。エミュレータで 480×640 の正立画像になることを確認済み）。回転なしでは元の Bitmap をそのまま渡し、回転した場合は元の Bitmap を解放する。

### 前提条件

- `toBitmap()` が 640×480 の Bitmap を返す

### 入力

- `rotationDegrees` = 0 / 90 / 180 / 270 で `analyze`（`it.each` 相当のパラメータ化）

### 期待結果

- 0: `detect` に渡る Bitmap は元のインスタンス（640×480）
- 90・270: `detect` に渡る Bitmap は 幅 480 × 高さ 640。元の Bitmap は `isRecycled == true`
- 180: 幅 640 × 高さ 480。元の Bitmap は `isRecycled == true`
- いずれも推論後、渡した Bitmap は `isRecycled == true`

## UT-FA-024 マッチングには検出器のラベル一覧を使う

- **ID**: UT-FA-024
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`analyze` が `detector.labels` を `TargetMatcher` に渡し、検出の classId がそのラベル名に解決されることを確認する。

### 前提条件

- `detector.labels = ["cat","dog","bird"]`、targets: `{"bird"}`、`detect` が `[(2, 0.9f)]`

### 入力

- `analyze` を 2 回（t=0, 200）

### 期待結果

- `onFire` が 1 回、引数 `TargetHit("bird", 0.9f)`

## UT-FA-025 すべての経路で ImageProxy を閉じる

- **ID**: UT-FA-025
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`ImageProxy` を閉じ忘れると CameraX が次のフレームを配信しなくなる。正常・間引き・busy・読み込み失敗後・close 後・推論失敗・Bitmap 変換失敗のいずれでも `image.close()` が 1 回ずつ呼ばれることを確認する。

### 前提条件

- 各経路を 1 回ずつ作る（UT-FA-015〜023 の前提を使う）

### 入力

- 各経路で `analyze(image)` 1 回

### 期待結果

- 経路ごとに、渡した `image.close()` がちょうど 1 回

## UT-FA-026 読み込み後、最初の解析まで（保存中・間引き）は LOADING のまま

- **ID**: UT-FA-026
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

モデルを読み込んだ最初のフレームが保存中で捨てられたら、WATCHING は通知されず、最初に解析されたフレームで WATCHING になることを確認する（状態は解析したフレームの結果で決まる）。

### 前提条件

- `isBusy = true`

### 入力

- `analyze` 1 回（t=0。モデルは読み込まれる）→ `isBusy = false` → `analyze` 1 回（t=10）

### 期待結果

- 1 回目の後: `onState` は `(LOADING)` のみ。`newDetector` は 1 回
- 2 回目の後: `(WATCHING)` が追加される。`newDetector` は 1 回のまま

## UT-FA-027 close はモデルを 1 回だけ閉じ、以後のフレームは処理しない

- **ID**: UT-FA-027
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`close()` でモデルが解放され、二重に呼んでも `detector.close()` が 1 回だけであること、解放後のフレームでは推論も再読み込みもしないことを確認する。

### 前提条件

- 1 フレーム解析済み（モデル読み込み済み）

### 入力

- `close()` を 2 回 → `analyze(image)`

### 期待結果

- `detector.close()` が 1 回
- `analyze` 後も `detect` は増えず、`newDetector` も増えない。`image.close()` は呼ばれる

## UT-FA-028 読み込み前・読み込み失敗後の close でも例外にならない

- **ID**: UT-FA-028
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

モデルが未読み込み、または読み込みに失敗している状態で `close()` しても例外にならず、その後のフレームで読み込みを始めないことを確認する（停止要求が最初のフレームより先に届く場合）。

### 前提条件

- A: 1 度も `analyze` していない
- B: 読み込みに失敗済み

### 入力

- `close()` → `analyze(image)`

### 期待結果

- A・B とも例外なし
- `newDetector` は A で 0 回（close 後は読み込まない）、B で 1 回のまま増えない
- `image.close()` は呼ばれる

## UT-FA-029 停止後は通知も発火もしない

- **ID**: UT-FA-029
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

`close()` 後に届いたフレームが、状態通知・発火を起こさないことを確認する。

### 前提条件

- 発火の直前（対象あり 1 フレームを解析済み）の状態で `close()` する

### 入力

- 対象あり 1 フレームの `analyze`

### 期待結果

- `onFire` が 0 回、`onState` が増えない

## UT-FA-030 MIN_INTERVAL_MS は 200

- **ID**: UT-FA-030
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

設計書 5-1-1 の定数が固定されていることを確認する。

### 前提条件

- なし

### 入力

- `FrameAnalyzer.MIN_INTERVAL_MS`

### 期待結果

- `200L`
