# 単体テスト仕様書

各テストケースは「メタブロック（固定フィールド）＋詳細セクション」のブロック形式で記述する。

- メタフィールドは値を固定し、後段の自動抽出（実行手段ごとのグループ化・手動ケースの抽出など）を安定させる。
  - `実行手段` は `junit` / `jest` 等のツール名、または `manual` のいずれか（自由文禁止）。`manual` が旧 `自動化: manual` を兼ねる。
  - Kotlin（推論の前後処理・ネイティブモジュール）は `junit`、TypeScript / React Native（画面・フック）は `jest` を既定とする。
  - `実行手段: manual` の場合は `理由` を必須とする（なぜ自動化できないかを1行で）。
- `ID` は見出しとフィールドの両方に持たせ、テストコード・CIレポート・実行管理を貫通するキーとする。
- 合否などの実行結果はここに書かない（仕様書は仕様の正本であり、結果は CI / 実行管理側で持つ）。
- 単体テストは原則コードで自動化する（既定の実行手段は技術スタックに従う。例: `junit` / `jest`）。入力と期待結果が明確なため、手順は省略してよい（パラメータ化テストや `it.each` 等にそのまま対応する）。

## UT-NMS-001 重複する同一クラスの枠を1つに抑制する

- **ID**: UT-NMS-001
- **観点**: 正常系
- **実行手段**: junit
- **理由**: -

### 概要

同一クラスで IoU がしきい値を超える2つの候補枠のうち、信頼度の高い枠だけが残ることを確認する。

### 前提条件

- `YoloPostprocessor.nonMaxSuppression` がモデル・Android API に依存せず単独で呼び出せること

### 入力

- 候補A: `x1=0.10, y1=0.10, x2=0.50, y2=0.50, confidence=0.90, classId=0`
- 候補B: `x1=0.12, y1=0.12, x2=0.52, y2=0.52, confidence=0.60, classId=0`
- iouThreshold: 0.45

### 期待結果

- 返却件数が 1 であること
- 残った枠の confidence が 0.90 であること

### 備考

クラスが異なる場合は重なっていても両方残ることを別ケース（UT-NMS-002）で確認する。

## UT-PRE-001 レターボックスで縦横比を保って 640×640 にする

- **ID**: UT-PRE-001
- **観点**: 正常系
- **実行手段**: junit
- **理由**: -

### 概要

640×480 の画像を入力したとき、縦横比を保ったまま 640×640 に収め、上下の余白量（パディング）とスケールが正しく算出されることを確認する。

### 前提条件

- Robolectric 上で `Bitmap` を生成できること（`ImagePreprocessor` は Bitmap に依存するため）

### 入力

- bitmap: 640×480 の単色画像
- size: 640

### 期待結果

- 出力サイズが 640×640 であること
- scale が 1.0、padX が 0、padY が 80 であること
- 出力バッファの長さが `640 × 640 × 3` であること

### 備考

座標の逆変換（レターボックス解除）は UT-PRE-002 で確認する。

## UT-DETECT-001 未初期化で detectImage を呼ぶと E_NOT_READY で失敗する

- **ID**: UT-DETECT-001
- **観点**: 異常系
- **実行手段**: junit
- **理由**: -

### 概要

モデル初期化前に `DetectorModule.detectImage` を呼んだ場合に、クラッシュせず Promise が `E_NOT_READY` で reject されることを確認する。

### 前提条件

- `DetectorHolder` を未初期化の状態にできること
- `Promise` をモック（MockK）して reject の引数を記録できること

### 入力

- uri: `content://media/external/images/media/1`

### 期待結果

- `promise.reject` が code `E_NOT_READY` で1回呼ばれること
- `promise.resolve` が呼ばれないこと
- 例外が送出されないこと

### 備考

`ReactApplicationContext` は Robolectric のコンテキストからモックで生成する。

## UT-OVERLAY-001 正規化座標を表示サイズに換算して配置する

- **ID**: UT-OVERLAY-001
- **観点**: 正常系
- **実行手段**: jest
- **理由**: -

### 概要

検出結果の bbox（0〜1）が、オーバーレイの表示サイズに掛けた left / top / width / height に正しく変換されることを確認する。

### 前提条件

- `BoundingBoxOverlay` を単独で描画できること（ネイティブモジュールは使わない）

### 入力

- layout: `{ width: 400, height: 300 }`
- detections: `[{ bbox: [0.1, 0.2, 0.5, 0.6], label: 'person', confidence: 0.873 }]`

### 期待結果

- 枠の style が `left: 40`, `top: 60`, `width: 160`, `height: 120` であること
- ラベルに `person 87%` が表示されること

### 備考

浮動小数の誤差がある場合は `toBeCloseTo` で近似比較する。
