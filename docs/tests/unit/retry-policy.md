# 単体テスト仕様書: RetryPolicy

- 作成日: 2026-12-06
- 対象機能: 設定と一括処理・送信（changes/20261206-settings-batch-upload）
- 対象: `upload/RetryPolicy.kt`（`maxAttempts`、`canRetry`、`delayFor`、`MAX_ATTEMPTS`、`JITTER_MIN`、`JITTER_MAX`）
- インプット: 詳細設計書 1-4（最大試行 4 回・1s/2s/4s × ジッター）、5-1-1（UPLOAD_MAX_ATTEMPTS、UPLOAD_BACKOFF）

## 1. テスト方針

- Android 非依存の純粋な Kotlin。JUnit 5 で JVM 上で実行する（実行手段: junit）。
- 乱数は `kotlin.random.Random` を注入できる。固定値を返すフェイクの `Random`（`nextDouble()` を固定）か、シード固定の `Random(seed)` を使い、決定的に検証する。
- 試行番号は 1 始まり。`delayFor(n)` は「n 回目が失敗した後、n+1 回目の前に待つ時間」。基準は 1 秒を `n-1` ビット左シフトした値（1s, 2s, 4s）に、`0.8 + nextDouble() × 0.4` を掛ける。
- 対象外: 実際の待機（`S3Uploader` の `sleep` 注入は s3-uploader.md）。

## 2. テストデータ方針

- 「ジッター 1.0」: `nextDouble()` が `0.5` を返すフェイク（`0.8 + 0.5 × 0.4 = 1.0`）。
- 「最小」: `nextDouble() = 0.0`（ジッター 0.8）。「最大直前」: `nextDouble() = Math.nextDown(1.0)`（ジッター 1.2 未満）。

## 3. テストケース

## UT-RETRY-001 最大試行回数は 4 回（初回 + 再試行 3 回）

- **ID**: UT-RETRY-001
- **観点**: 正常値
- **実行手段**: junit
- **理由**: -

### 概要

設計値が定数と公開プロパティの両方で 4 であることを確認する。

### 前提条件

- なし

### 入力

- `RetryPolicy().maxAttempts`、`RetryPolicy.MAX_ATTEMPTS`

### 期待結果

- どちらも `4`

## UT-RETRY-002 canRetry は 4 回目の失敗で false になる

- **ID**: UT-RETRY-002
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

1〜3 回目の失敗は再試行でき、4 回目以降はできないことを確認する。

### 前提条件

- なし

### 入力

- `canRetry(1)` / `(2)` / `(3)` / `(4)` / `(5)` / `(100)`

### 期待結果

- `true` / `true` / `true` / `false` / `false` / `false`

## UT-RETRY-003 待ち時間は 1 秒・2 秒・4 秒に比例する

- **ID**: UT-RETRY-003
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

ジッターが 1.0 のとき、基準の待ち時間がそのまま返ることを確認する。

### 前提条件

- ジッター 1.0 のフェイク `Random`

### 入力

- `delayFor(1)` / `delayFor(2)` / `delayFor(3)`

### 期待結果

- `1000ms` / `2000ms` / `4000ms`

## UT-RETRY-004 ジッターは 0.8〜1.2 の範囲

- **ID**: UT-RETRY-004
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

乱数の両端で、待ち時間が基準の 0.8 倍以上 1.2 倍未満になることを確認する。

### 前提条件

- 「最小」「最大直前」のフェイク `Random`

### 入力

- 各 attempt（1, 2, 3）で `delayFor`

### 期待結果

- 最小: `800ms` / `1600ms` / `3200ms`
- 最大直前: 各基準の 1.2 倍未満で、`1199ms`〜`1200ms` / `2399ms`〜`2400ms` / `4799ms`〜`4800ms` の範囲（ミリ秒への丸めを許容）

## UT-RETRY-005 実際の乱数でも常に範囲内に収まる

- **ID**: UT-RETRY-005
- **観点**: 繰り返し処理
- **実行手段**: junit
- **理由**: -

### 概要

既定の `Random` で多数回呼んでも、範囲外の値が出ないことを確認する。

### 前提条件

- `RetryPolicy()`（既定の乱数）

### 入力

- attempt = 1, 2, 3 それぞれ 1000 回

### 期待結果

- すべて `基準 × 0.8` 以上 `基準 × 1.2` 以下
- 1000 回の値がすべて同一ではない（ジッターが働いている）

## UT-RETRY-006 シード固定の乱数なら同じ列を返す

- **ID**: UT-RETRY-006
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要

注入した `Random` の値だけで結果が決まり、他の状態に依存しないことを確認する。

### 前提条件

- `Random(42)` を持つ 2 つの `RetryPolicy`

### 入力

- どちらも `delayFor(1)`, `delayFor(2)`, `delayFor(3)` を順に呼ぶ

### 期待結果

- 2 つの列が等しい

## UT-RETRY-007 再試行が続かない試行番号を渡すと例外

- **ID**: UT-RETRY-007
- **観点**: 例外の発生
- **実行手段**: junit
- **理由**: -

### 概要

`attempt in 1 until maxAttempts` を外れる値で `IllegalArgumentException` になることを確認する。

### 前提条件

- なし

### 入力

- `delayFor(0)` / `delayFor(-1)` / `delayFor(4)` / `delayFor(5)`（`it.each`）

### 期待結果

- すべて `IllegalArgumentException`（メッセージに `attempt` の値を含む）
- `canRetry` が `false` を返す試行番号（4 以上）と、`delayFor` が例外になる番号が一致する

## UT-RETRY-008 待ち時間の合計は最大でも約 8.4 秒

- **ID**: UT-RETRY-008
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### 概要

3 回の待ち時間の合計が、写真 1 枚あたりの待ちの上限（4 × 1.2 + 2 × 1.2 + 1 × 1.2 = 8.4 秒）を超えないことを確認する。

### 前提条件

- 「最大直前」のフェイク `Random`

### 入力

- `delayFor(1) + delayFor(2) + delayFor(3)`

### 期待結果

- 合計が `8400ms` 以下（かつ 8300ms 以上）
