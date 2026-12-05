# 単体テスト仕様書: LabelDecider

- 作成日: 2026-12-05
- 対象機能: 分類の中核（changes/20261205-classification-core）
- 対象: `inference/LabelDecider.kt`（`decide`、`Classification`、`UNKNOWN_LABEL`）
- インプット: 詳細設計書 2-5（LabelDecider.decide、classify の topScore）、5-1-1（UNKNOWN_LABEL）、5-2-3。要件定義 4-0（1 枚 1 ラベル）

## 1. テスト方針

- Android 非依存の純粋な Kotlin。JUnit 5 で JVM 上で実行する（実行手段: junit）。モック不要。
- 判定規則: しきい値以上（`>=`）の検出のうち最大スコアの 1 件。同スコアは classId が小さい方。該当なしは `unknown`（confidence=null、topScore=全検出の最大。検出なしは 0）。採用時は confidence = topScore = 採用した検出のスコア。
- 実装は、設計書の擬似コードに加えて「`labels` の範囲外 classId の検出は候補から除く（ただし unknown 時の topScore には含める）」という防御処理を持つ。この挙動も確認する（UT-DECIDE-014）。
- 浮動小数の境界は `Math.nextUp` / `Math.nextDown` で作る。しきい値の比較は `Float` 同士の厳密比較（誤差の許容は使わない）。

## 2. テストデータ方針

- ラベルは 3 件の小さな固定リスト `labels = ["cat","dog","bird"]`（index 0〜2）を既定とする。80 件の COCO ラベルは使わない。
- `RawDetection(classId, score)` をテスト内で直接組み立てる。

## 3. テストケース

## UT-DECIDE-001 しきい値以上の検出が 1 件ならそのラベルを返す

- **ID**: UT-DECIDE-001
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

しきい値を超える検出 1 件が採用され、label・confidence・topScore が設定されることを確認する。

### 前提条件

- なし

### 入力

- dets: `[(1, 0.9)]`、labels: 既定、threshold: 0.5

### 期待結果

- `Classification(label="dog", confidence=0.9f, topScore=0.9f)`

## UT-DECIDE-002 スコアがしきい値ちょうどの検出は採用する

- **ID**: UT-DECIDE-002
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

「しきい値以上」の等号側の境界を確認する。

### 前提条件

- なし

### 入力

- dets: `[(2, 0.5f)]`、threshold: `0.5f`
- 追加: dets `[(0, 0.1f)]` / threshold `0.1f`、dets `[(0, 0.95f)]` / threshold `0.95f`

### 期待結果

- いずれも unknown ではなく採用され、confidence がスコアと等しいこと（1 つ目は `label="bird"`）

## UT-DECIDE-003 スコアがしきい値の直下の検出は採用せず unknown にする

- **ID**: UT-DECIDE-003
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

しきい値より Float 1 ulp だけ小さいスコアが採用されず、topScore にはそのスコアが記録されることを確認する。

### 前提条件

- なし

### 入力

- dets: `[(1, Math.nextDown(0.5f))]`、threshold: `0.5f`

### 期待結果

- `Classification(label="unknown", confidence=null, topScore=Math.nextDown(0.5f))`

## UT-DECIDE-004 検出が 0 件のとき unknown・confidence=null・topScore=0

- **ID**: UT-DECIDE-004
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

空の検出リストで、`maxOf` の例外にならず既定値が返ることを確認する。

### 前提条件

- なし

### 入力

- dets: `[]`、threshold: 0.5

### 期待結果

- `Classification("unknown", null, 0f)`
- 例外なし

## UT-DECIDE-005 すべての検出がしきい値未満のとき topScore は全検出の最大スコア

- **ID**: UT-DECIDE-005
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

未検出（unknown）時に、しきい値に関係なく全検出の最大スコアが topScore に記録されることを確認する（メタデータ記録用。設計書 2-5）。

### 前提条件

- なし

### 入力

- dets: `[(0, 0.2), (1, 0.45), (2, 0.3)]`、threshold: 0.5（並べ替えた入力も試す）

### 期待結果

- `Classification("unknown", null, 0.45f)`（入力順に依存しない）

## UT-DECIDE-006 複数の候補があるとき最大スコアの検出を採用する

- **ID**: UT-DECIDE-006
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

しきい値以上の候補が複数あるとき、最大スコアのクラスが選ばれ、入力順に依存しないことを確認する。

### 前提条件

- なし

### 入力

- dets: `[(0, 0.6), (2, 0.9), (1, 0.7)]` と、その逆順 `[(1, 0.7), (2, 0.9), (0, 0.6)]`、threshold 0.5

### 期待結果

- どちらも `Classification("bird", 0.9f, 0.9f)`

## UT-DECIDE-007 スコアが同じ場合は classId の小さい方を採用する

- **ID**: UT-DECIDE-007
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

同スコアのタイが、入力順に関係なく小さい classId で決着することを確認する。

### 前提条件

- なし

### 入力

- dets: `[(2, 0.8), (0, 0.8), (1, 0.8)]` を全 6 通りの順列で、threshold 0.5

### 期待結果

- すべての順列で `Classification("cat", 0.8f, 0.8f)`（classId=0）

## UT-DECIDE-008 しきい値ちょうどのスコアが同点のときも classId の小さい方を採用する

- **ID**: UT-DECIDE-008
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### 概要

「しきい値ちょうど」と「同スコアのタイ」が重なった場合を確認する。

### 前提条件

- なし

### 入力

- dets: `[(2, 0.5f), (1, 0.5f)]`、threshold `0.5f`

### 期待結果

- `Classification("dog", 0.5f, 0.5f)`

## UT-DECIDE-009 しきい値を変えると候補が切り替わる

- **ID**: UT-DECIDE-009
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

同じ検出列でも、しきい値が高いと低スコアの検出が候補から外れ、全部外れると unknown になることを確認する。

### 前提条件

- なし

### 入力

- dets: `[(0, 0.55), (1, 0.75)]`
- threshold = 0.5 / 0.6 / 0.8

### 期待結果

- 0.5 → `dog`（0.75）、0.6 → `dog`（0.75）、0.8 → unknown（topScore=0.75）

## UT-DECIDE-010 同一クラスの検出が複数あるときは最大スコアを confidence とする

- **ID**: UT-DECIDE-010
- **観点**: 繰り返し処理
- **実行手段**: junit
- **理由**: -

### 概要

同じ classId の検出が複数あっても、最大スコアが採用されることを確認する。

### 前提条件

- なし

### 入力

- dets: `[(1, 0.6), (1, 0.85), (1, 0.7)]`、threshold 0.5

### 期待結果

- `Classification("dog", 0.85f, 0.85f)`

## UT-DECIDE-011 採用時はしきい値未満の検出が topScore に影響しない

- **ID**: UT-DECIDE-011
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

採用時の topScore は採用した検出のスコアであることを確認する。

### 前提条件

- なし

### 入力

- dets: `[(0, 0.3), (1, 0.8)]`、threshold 0.5

### 期待結果

- `confidence == 0.8f` かつ `topScore == 0.8f`

## UT-DECIDE-012 スコア 1.0 の採用としきい値 0.95 直下の不採用

- **ID**: UT-DECIDE-012
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

スコア上限（1.0）での採用と、しきい値上限（0.95）の直下スコアの不採用を確認する。

### 前提条件

- なし

### 入力

- dets: `[(0, 1.0f)]`、threshold 0.95f
- dets: `[(0, Math.nextDown(0.95f))]`、threshold 0.95f

### 期待結果

- 1 つ目は `("cat", 1.0f, 1.0f)`
- 2 つ目は unknown（topScore = `Math.nextDown(0.95f)`）

## UT-DECIDE-013 しきい値の下限 0.10・上限 0.95 の両端で判定できる

- **ID**: UT-DECIDE-013
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

設計上のしきい値範囲（0.10〜0.95）の両端で、採否が正しく切り替わることを確認する。

### 前提条件

- なし

### 入力

- dets: `[(0, 0.1f)]` に threshold = `0.1f` / `Math.nextUp(0.1f)`
- dets: `[(0, 0.95f)]` に threshold = `0.95f` / `Math.nextUp(0.95f)`

### 期待結果

- threshold `0.1f` は採用、`nextUp(0.1f)` は unknown
- threshold `0.95f` は採用、`nextUp(0.95f)` は unknown

## UT-DECIDE-014 ラベル範囲外の classId の検出は候補にしない

- **ID**: UT-DECIDE-014
- **観点**: 異常値
- **実行手段**: junit
- **理由**: -

### 概要

防御的処理：labels の範囲外 classId（パーサを通れば到達しない）が渡されても例外にならず、範囲外の検出は候補にならず、次点の有効な検出が選ばれることを確認する。

### 前提条件

- なし

### 入力

- A: dets `[(5, 0.95), (1, 0.7)]`（5 は範囲外）、threshold 0.5
- B: dets `[(-1, 0.9)]`、threshold 0.5
- C: dets `[(3, 0.9)]`（labels.size と同値）、threshold 0.5

### 期待結果

- A: `("dog", 0.7f, 0.7f)`（採用時の topScore は採用した検出のスコア）
- B・C: `("unknown", null, 0.9f)`（unknown 時の topScore は全検出の最大）、例外なし

## UT-DECIDE-015 labels が空のときはすべて unknown になる

- **ID**: UT-DECIDE-015
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

ラベルが 0 件でも例外にならないこと（防御的ケース）を確認する。

### 前提条件

- なし

### 入力

- dets: `[(0, 0.9)]`、labels: `[]`、threshold 0.5

### 期待結果

- `Classification("unknown", null, 0.9f)`

## UT-DECIDE-016 入力のリストを変更せず、同じ入力で同じ結果を返す

- **ID**: UT-DECIDE-016
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

`decide` が副作用を持たないことを確認する。

### 前提条件

- dets の内容・順序のコピーを保持する

### 入力

- UT-DECIDE-006 の dets を 2 回渡す

### 期待結果

- 結果が同一
- 呼び出し後も dets の内容・順序が呼び出し前と同じ

## UT-DECIDE-017 UNKNOWN_LABEL の値は "unknown" である

- **ID**: UT-DECIDE-017
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

予約語（設計書 5-1-1 / 5-2-3）の値が固定されていることを確認する。S3 キーのフォルダ名・表示と一致する前提。

### 前提条件

- なし

### 入力

- `LabelDecider.UNKNOWN_LABEL`

### 期待結果

- `"unknown"` と等しい（すべて小文字）
