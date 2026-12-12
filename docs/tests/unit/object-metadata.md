# 単体テスト仕様書: ObjectMetadata

- 作成日: 2026-12-06
- 対象機能: 設定と一括処理・送信（changes/20261206-settings-batch-upload）
- 対象: `upload/ObjectMetadata.kt`（`build`）
- インプット: 詳細設計書 3-3・1-3（confidence・captured_at の扱い）、basic-design 5-2 FILE-03（ユーザー定義メタデータ）。実装メモ: label は置き換え後の値（S3 のメタデータは ASCII のみのため）

## 1. テスト方針

- Android 非依存の純粋な Kotlin。JUnit 5 で JVM 上で実行する（実行手段: junit）。`Clock` は固定のフェイク。
- 戻り値は `Map<String, String>`。キーは `x-amz-meta-` を付けない 5 つ（`label` / `confidence` / `model` / `captured-at` / `app-version`）。
- `confidence` は小数 4 桁（`Locale.ROOT`）。ちょうど `0f` のときだけ `"0"`。`unknown` のときは、呼び出し側が最大スコア（`topScore`）を渡す前提で、この関数はそのまま書式化する。
- `captured-at` は端末のオフセット付き ISO 8601 を秒まで（ミリ秒は切り捨て）。
- 対象外: ラベルを決める処理（label-decider.md）、`PhotoProcessor` での受け渡し（photo-processor.md）。

## 2. テストデータ方針

- 固定 `Clock`: `zone() = Asia/Tokyo`。撮影日時 `2026-12-05T10:15:30+09:00`。モデル名 `yolo26n-coco@1`、アプリのバージョン `1.0.0`。
- confidence の丸め境界は、Float の誤差で結果が揺れる値（`0.12345f` など）を避け、四捨五入の向きが明らかな値だけを使う。

## 3. テストケース

## UT-META-001 標準のメタデータを組み立てる

- **ID**: UT-META-001
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

5 つのキーと値が仕様どおりに入ることを確認する。

### 前提条件

- 固定 `Clock`

### 入力

- `build("dog", 0.8765f, "yolo26n-coco@1", 撮影日時, "1.0.0", clock)`

### 期待結果

- `{label: "dog", confidence: "0.8765", model: "yolo26n-coco@1", captured-at: "2026-12-05T10:15:30+09:00", app-version: "1.0.0"}`
- キーはこの 5 つだけ

## UT-META-002 confidence の書式

- **ID**: UT-META-002
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

小数 4 桁への丸めと、0・1 の境界を確認する。

### 前提条件

- なし

### 入力

- `0f` / `1f` / `0.5f` / `0.87654f` / `0.99996f` / `0.00004f`（`it.each`）

### 期待結果

- `"0"` / `"1.0000"` / `"0.5000"` / `"0.8765"` / `"1.0000"`（桁上がり）/ `"0.0000"`（`0f` ではないため `"0"` にはならない）

## UT-META-003 confidence は端末のロケールに依存しない

- **ID**: UT-META-003
- **観点**: 文字コード・特殊文字
- **実行手段**: junit
- **理由**: -

### 概要

小数点がカンマになるロケールでも `.` で出力されることを確認する。

### 前提条件

- `Locale.setDefault(Locale.GERMANY)`、`Locale.FRANCE`（テスト後に元へ戻す）

### 入力

- `confidence = 0.8765f`

### 期待結果

- `"0.8765"`（カンマにならない）

## UT-META-004 unknown のときは渡された最大スコアをそのまま書式化する

- **ID**: UT-META-004
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`unknown` でもラベルは `"unknown"`、confidence は呼び出し側が渡した最大スコアになることを確認する。

### 前提条件

- なし

### 入力

- `label="unknown"`、`confidence=0.42f` / `0f`（検出なし）

### 期待結果

- `label == "unknown"`、`confidence == "0.4200"` / `"0"`

## UT-META-005 label は置き換え後の値で、値はすべて ASCII

- **ID**: UT-META-005
- **観点**: 文字コード・特殊文字
- **実行手段**: junit
- **理由**: -

### 概要

置き換えたモデルのラベル（大文字・空白・日本語）が、S3 のメタデータに使える ASCII だけになることを確認する。

### 前提条件

- なし

### 入力

- `label = "Traffic Light"` / `"犬"` / `"hot-dog"`

### 期待結果

- `label` が `traffic_light` / `_` / `hot-dog`
- `label`・`confidence`・`captured-at` の全文字が ASCII（0x7F 以下）。キーも ASCII（S3KeyBuilder のフォルダ名と同じ置き換え。s3-key-builder.md UT-KEY-014）

## UT-META-006 captured-at は端末のオフセットで秒まで書式化する

- **ID**: UT-META-006
- **観点**: 日時・タイムゾーン
- **実行手段**: junit
- **理由**: -

### 概要

ミリ秒の切り捨て、オフセット、UTC の表記を確認する。

### 前提条件

- なし

### 入力

- zone = `Asia/Tokyo` で `2026-12-05T10:15:30.999+09:00`
- zone = `America/New_York` で `2026-12-05T10:15:30-05:00`
- zone = `UTC` で `2026-12-05T01:15:30Z`
- zone = `Asia/Tokyo` で `2026-12-31T23:59:59+09:00`、秒が 0 の時刻 `…T10:00:00+09:00`

### 期待結果

- `2026-12-05T10:15:30+09:00` / `2026-12-05T10:15:30-05:00` / `2026-12-05T01:15:30Z` / `2026-12-31T23:59:59+09:00` / `2026-12-05T10:00:00+09:00`（秒の `:00` が省略されない）

## UT-META-007 captured-at の下限（エポック 0）

- **ID**: UT-META-007
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

EXIF も `last_modified` も得られず 0 が渡されても、例外にならないことを確認する。

### 前提条件

- zone = `Asia/Tokyo`

### 入力

- `capturedAtMillis = 0`

### 期待結果

- `captured-at == "1970-01-01T09:00:00+09:00"`

## UT-META-008 モデル名とアプリのバージョンは加工しない

- **ID**: UT-META-008
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`model` と `app-version` が渡された文字列のままであることを確認する。

### 前提条件

- なし

### 入力

- `modelName = "yolo26n-coco@1"` / `"独自モデル@2"`、`appVersion = "1.0.0"` / `"1.2.3-debug"`

### 期待結果

- `model`・`app-version` が入力と完全に一致する（非 ASCII も変換しない。モデル名は `model.json` の値で、リポジトリ管理下のため ASCII にする運用）

## UT-META-009 同じ入力に対して毎回同じ結果を返す

- **ID**: UT-META-009
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

再送時にメタデータが初回と同じになる（`captured_at` と confidence を保存して再利用する設計。1-3）ことの裏づけとして、関数が決定的であることを確認する。

### 前提条件

- なし

### 入力

- 同じ引数で 2 回呼ぶ

### 期待結果

- 2 つのマップが等しい
