# 単体テスト仕様書: SnapSortModule（getModelInfo）

- 作成日: 2026-12-05
- 対象機能: 分類の中核（changes/20261205-classification-core）
- 対象: `bridge/SnapSortModule.kt`（`getModelInfo`、`getName`、`invalidate`）。本機能では `getModelInfo` のみ実装済み
- インプット: 詳細設計書 2-4（SnapSortModule）、3-1（`Dispatchers.IO`・`invalidate()` で取り消し）、3-2（TurboModule のエラー: 想定内は `promise.reject(code, message)`、想定外は `E_UNEXPECTED`、`CancellationException` は再送出）、6-1（Codegen 仕様 ModelInfo）

## 1. テスト方針

- `ReactApplicationContext`・`Promise`・`Arguments` に依存するため、JUnit 5 + Robolectric + MockK で JVM 上で実行する（実行手段: junit）。端末・Metro は使わない。
- `ReactApplicationContext` は Robolectric のアプリケーションコンテキストから生成し、`assets` を差し替えたもの（MockK の `AssetManager` を返すサブクラス、または `spyk`）を使う。`ModelLoader` の読み込みロジック自体は model-loader.md で確認済みのため、ここでは `getModelInfo` の接続（変換・resolve/reject）に絞る。
- `Arguments.createMap()` はネイティブライブラリ（SoLoader）を必要とするため、`mockkStatic(Arguments::class)` で、`putString` / `putInt` を記録するフェイクのマップに差し替える。
- 処理は `Dispatchers.IO` 上で非同期に実行されるため、`verify(timeout = 5000)` で完了を待つ。固定の `sleep` は使わない。
- 対象外: ネイティブ側の Codegen 生成物（`NativeSnapSortSpec`）の型整合（ビルドで検証）、JS からの実呼び出し（結合・総合）、`getModelInfo` 以外のメソッド（後続機能）。

## 2. テストデータ方針

- assets のモック内容は model-loader.md の標準（標準 `model.json`＋ラベル 3 件）を使う。`numClasses=3`、`inputSize=640` 等はそこから決まる。
- 標準 `model.json` の `name="yolo26n-coco"`, `version="1"`。
- テストごとにモジュールと Promise のモックを新規に作り、`@AfterEach` で `unmockkAll()` する。

## 3. テストケース

## UT-MOD-001 getModelInfo は name・version・numClasses・inputSize を resolve する

- **ID**: UT-MOD-001
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

assets のモデル情報が、JS に渡すマップの 4 項目として resolve されることを確認する。

### 前提条件

- assets モック: 標準 `model.json`（`inputSize=640`）とラベル 3 件
- `Arguments.createMap()` を記録用のフェイクに差し替え済み

### 入力

- `module.getModelInfo(promise)`

### 期待結果

- `promise.resolve` が 1 回、引数のマップが `name="yolo26n-coco"`, `version="1"`, `numClasses=3`, `inputSize=640`
- `promise.reject` が呼ばれない
- マップのキーはこの 4 つだけ（設計書 6-1 の ModelInfo と一致）

## UT-MOD-002 numClasses はラベルの行数と一致する

- **ID**: UT-MOD-002
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

ラベルが 1 件・80 件のとき、`numClasses` がその件数になることを確認する。

### 前提条件

- assets モックのラベルを 1 件 / 80 件（`label0`〜`label79`）に差し替える

### 入力

- `getModelInfo(promise)`

### 期待結果

- `numClasses` が 1 / 80

## UT-MOD-003 モデル設定が不正な場合は MODEL_INVALID で reject する

- **ID**: UT-MOD-003
- **観点**: エラー出力
- **実行手段**: junit
- **理由**: -

### 概要

`AppException` が、そのエラーコード文字列・メッセージ・原因とともに `reject` されることを確認する。

### 前提条件

- assets モック: A: `model.json` が存在しない（`IOException`）。B: `model.json` が不正。C: ラベルが空

### 入力

- `getModelInfo(promise)`

### 期待結果

- A・B・C いずれも `promise.reject("MODEL_INVALID", <空でないメッセージ>, <AppException>)` が 1 回
- `promise.resolve` が呼ばれない

## UT-MOD-004 想定外の例外は E_UNEXPECTED で reject する

- **ID**: UT-MOD-004
- **観点**: 例外ハンドリング
- **実行手段**: junit
- **理由**: -

### 概要

`AppException` 以外の例外（`RuntimeException` など）が握りつぶされず、`E_UNEXPECTED` で reject されることを確認する。

### 前提条件

- assets モック: `open` が `IllegalStateException("boom")` を投げる

### 入力

- `getModelInfo(promise)`

### 期待結果

- `promise.reject("E_UNEXPECTED", "boom", <IllegalStateException>)` が 1 回
- `resolve` は呼ばれない

## UT-MOD-005 resolve か reject のどちらか一方だけが 1 回呼ばれる

- **ID**: UT-MOD-005
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

成功・失敗のそれぞれで、Promise が二重に決着しないことを確認する。

### 前提条件

- UT-MOD-001（成功）と UT-MOD-003-A（失敗）の構成

### 入力

- `getModelInfo(promise)` を 1 回ずつ

### 期待結果

- 成功: `resolve` 1 回・`reject` 0 回。失敗: `resolve` 0 回・`reject` 1 回
- 完了後しばらく待っても（500 ms）追加の呼び出しがない

## UT-MOD-006 getModelInfo は呼び出しスレッドをブロックせず IO スレッドで処理する

- **ID**: UT-MOD-006
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

設計書 3-1（TurboModule の関数は `Dispatchers.IO` で処理）に従い、assets の読み込みが呼び出しスレッドとは別のスレッドで行われることを確認する。

### 前提条件

- assets モックの `open` 呼び出し時のスレッド名を記録する

### 入力

- テストスレッドから `getModelInfo(promise)`

### 期待結果

- 記録したスレッドがテストスレッドと異なり、名前が `DefaultDispatcher-worker-` で始まること（`Dispatchers.IO` のワーカー）

## UT-MOD-007 invalidate 後に getModelInfo を呼んでも Promise は決着しない

- **ID**: UT-MOD-007
- **観点**: 非同期処理
- **実行手段**: junit
- **理由**: -

### 概要

`invalidate()` でスコープが取り消された後は、処理が実行されず、`CancellationException` が reject に変換されない（取り消しを握りつぶさない。設計書 3-2）ことを確認する。

### 前提条件

- `module.invalidate()` を先に呼ぶ

### 入力

- `getModelInfo(promise)`

### 期待結果

- 1 秒待っても `promise.resolve` / `promise.reject` が呼ばれない
- assets の `open` が呼ばれない
- 例外は送出されない

### 備考

「呼ばれないこと」の検証のため、固定時間の待機を伴う（非決定的なテストにしないよう、待機は否定の確認にのみ使う）。

## UT-MOD-008 モジュール名は SnapSort である

- **ID**: UT-MOD-008
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

JS 側の `TurboModuleRegistry.getEnforcing('SnapSort')` と一致するモジュール名が固定されていることを確認する。

### 前提条件

- なし

### 入力

- `module.getName()`、`SnapSortModule.NAME`

### 期待結果

- どちらも `"SnapSort"`

## UT-MOD-009 getModelInfo を連続して呼んでも毎回独立して結果を返す

- **ID**: UT-MOD-009
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

同じモジュールで複数回呼んだとき、状態を持ち越さず、それぞれの Promise が正しく resolve されることを確認する。

### 前提条件

- UT-MOD-001 の構成。Promise を 3 つ用意

### 入力

- `getModelInfo(p1)`、`getModelInfo(p2)`、`getModelInfo(p3)` を続けて呼ぶ

### 期待結果

- 3 つとも同じ内容で resolve される（各 1 回）
