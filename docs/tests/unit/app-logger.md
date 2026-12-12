# 単体テスト仕様書: AppLogger

- 作成日: 2026-12-06
- 対象機能: 設定と一括処理・送信（changes/20261206-settings-batch-upload）
- 対象: `common/AppLogger.kt`（`d` / `i` / `w` / `e`、`forRun` / `forRecord` / `forCapture`、`format`、`maskPoolId`、`TAG`、`Level`、`Sink`）
- インプット: 詳細設計書 3-3（ログ設計: タグ・追跡用 ID・形式・レベル・ログに出さないもの）、2-4（AppLogger の責務、`maskPoolId`）

## 1. テスト方針

- `android.util.Log` を使う既定の出力先（`AndroidSink`）は使わず、`AppLogger.Sink` に記録用のフェイクを渡す（`fun interface` なのでラムダで書ける）。`Clock` は固定のフェイク。`debugEnabled` はコンストラクタ引数で切り替える。素の JUnit 5 で JVM 上で実行する（実行手段: junit）。`BuildConfig.DEBUG` の既定値はコンストラクタの既定引数でしか使わないので、必ず `debugEnabled` を明示して渡す。
- 書式は `"{time} [run=… rec=… cap=…] {message} code={code}"`（レベルは `Sink` に別引数で渡し、行には含めない）。`[…]` は ID が 1 つもなければ省略、`code=` はコードがなければ省略。run と capture の ID は先頭 8 文字だけを出す。
- 対象外: Logcat への実出力（`AndroidSink`。android-instrumented か実機で確認）、ログを出す側のメッセージ内容（各クラスのテストで確認）。

## 2. テストデータ方針

- 固定 `Clock`: `nowMillis() = 2026-12-05T01:15:30.123Z`、`zone() = Asia/Tokyo`（期待する時刻部は `2026-12-05T10:15:30.123+09:00`）。
- 実行 ID: `"3f9a1c2e-7b4d-4e6a-9c1f-0123456789ab"`（先頭 8 文字は `3f9a1c2e`）、短い ID `"abc"`。
- 記録用 `Sink` は `(level, tag, message, error)` の列を保存する。

## 3. テストケース

## UT-LOG-001 ID がなければ「時刻 メッセージ」だけの行になる

- **ID**: UT-LOG-001
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

追跡用の ID もコードもない基本形を確認する。

### 前提条件

- `AppLogger(clock = 固定, sink = 記録用, debugEnabled = false)`

### 入力

- `logger.i("hello")`

### 期待結果

- `Sink` に `(INFO, "SnapSort", "2026-12-05T10:15:30.123+09:00 hello", null)` が 1 件
- `[` `]` を含まない

## UT-LOG-002 実行 ID は先頭 8 文字だけを出す

- **ID**: UT-LOG-002
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

長い ID の切り詰めと、短い ID・ちょうど 8 文字の ID の扱いを確認する。

### 前提条件

- なし

### 入力

- `forRun("3f9a1c2e-7b4d-…")` / `forRun("abc")` / `forRun("12345678")` / `forRun("123456789")` で `i("m")`

### 期待結果

- `[run=3f9a1c2e]` / `[run=abc]` / `[run=12345678]` / `[run=12345678]`

## UT-LOG-003 記録 ID は run の後ろに rec= で付く

- **ID**: UT-LOG-003
- **観点**: 組み合わせ
- **実行手段**: junit
- **理由**: -

### 概要

写真単位のログの形を確認する。

### 前提条件

- なし

### 入力

- `logger.forRun(runId).forRecord(42).i("uploaded key=k")`、`logger.forRecord(7).i("x")`（run なし）

### 期待結果

- `… [run=3f9a1c2e rec=42] uploaded key=k`
- `… [rec=7] x`

## UT-LOG-004 撮影 ID は cap= で先頭 8 文字だけを出す

- **ID**: UT-LOG-004
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`forCapture` の出力と、3 つの ID を併用したときの並び順（run → rec → cap）を確認する。

### 前提条件

- なし

### 入力

- `forCapture("aaaaaaaa-bbbb-…").i("m")`
- `forRun(runId).forRecord(1).forCapture(captureId).i("m")`

### 期待結果

- `[cap=aaaaaaaa]`
- `[run=3f9a1c2e rec=1 cap=<先頭 8 文字>]`

## UT-LOG-005 エラーコードは行末に code= で付く

- **ID**: UT-LOG-005
- **観点**: 出力の正確性
- **実行手段**: junit
- **理由**: -

### 概要

`w` / `e` のコードの付き方と、コードなしの場合を確認する。

### 前提条件

- なし

### 入力

- `w("upload failed", ErrorCode.UPLOAD_FORBIDDEN)` / `e("boom", ErrorCode.E_UNEXPECTED, ex)` / `w("no code")` / `e("no code")`

### 期待結果

- `… upload failed code=UPLOAD_FORBIDDEN`（WARN）/ `… boom code=E_UNEXPECTED`（ERROR、`error` に `ex`）/ `code=` を含まない 2 件

## UT-LOG-006 レベルが Sink に正しく渡る

- **ID**: UT-LOG-006
- **観点**: ログレベル
- **実行手段**: junit
- **理由**: -

### 概要

`i` → INFO、`w` → WARN、`e` → ERROR、`d` → DEBUG の対応とタグを確認する。

### 前提条件

- `debugEnabled = true`

### 入力

- `d` / `i` / `w` / `e` を 1 回ずつ

### 期待結果

- レベルが `DEBUG, INFO, WARN, ERROR` の順に 4 件、すべてタグ `"SnapSort"`（`AppLogger.TAG`）
- `i` の `error` 引数は `null`

## UT-LOG-007 デバッグログはデバッグビルドでだけ出る

- **ID**: UT-LOG-007
- **観点**: 条件分岐
- **実行手段**: junit
- **理由**: -

### 概要

`debugEnabled` による `d` の出し分けと、他のレベルには影響しないことを確認する。

### 前提条件

- A: `debugEnabled = false`。B: `debugEnabled = true`

### 入力

- `d("x")`、`i("y")`

### 期待結果

- A: `d` は `Sink` に届かない（`i` のみ 1 件）
- B: 2 件

## UT-LOG-008 forRun などは新しいインスタンスを返し、元は変わらない

- **ID**: UT-LOG-008
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要

ID の付与が不変（コピー）で、既存の ID を引き継ぎ、`Clock` と `Sink` を共有することを確認する。

### 前提条件

- `base = AppLogger(clock, sink)`

### 入力

- `r = base.forRun(runId)`、`rr = r.forRecord(5)`、`base.i("a")` → `r.i("b")` → `rr.i("c")` → `r.i("d")`

### 期待結果

- `base` の行は ID なし、`r` は `[run=…]`、`rr` は `[run=… rec=5]`
- `r` に `rec` が付かない（`rr` の作成で `r` が変わらない）
- 4 行すべてが同じ `Sink` に届く

## UT-LOG-009 時刻は Clock のタイムゾーンで書式化する

- **ID**: UT-LOG-009
- **観点**: 日時・タイムゾーン
- **実行手段**: junit
- **理由**: -

### 概要

ゾーンによるオフセットの表記と、ミリ秒・秒が 0 の時刻を確認する。

### 前提条件

- `Clock.zone()` = `Asia/Tokyo` / `UTC` / `America/New_York`、時刻 `2026-12-05T01:15:30.123Z`。別に `…T01:15:00Z`

### 入力

- `i("m")`

### 期待結果

- `2026-12-05T10:15:30.123+09:00` / `2026-12-05T01:15:30.123Z` / `2026-12-04T20:15:30.123-05:00`
- 秒が 0 のとき `2026-12-05T10:15:00+09:00`（秒が省略されない）

## UT-LOG-010 maskPoolId は末尾 4 文字だけを出す

- **ID**: UT-LOG-010
- **観点**: センシティブデータ
- **実行手段**: junit
- **理由**: -

### 概要

ID プール ID の全体がログに出ないことを確認する。

### 前提条件

- なし

### 入力

- `maskPoolId("ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef")`

### 期待結果

- `"…cdef"`
- 結果にリージョン部・UUID の他の部分が含まれない

## UT-LOG-011 maskPoolId の境界

- **ID**: UT-LOG-011
- **観点**: 境界値
- **実行手段**: junit
- **理由**: -

### 概要

`null`・空・4 文字以下・ちょうど 4 文字・5 文字の扱いを確認する。

### 前提条件

- なし

### 入力

- `null` / `""` / `"ab"` / `"abcd"` / `"abcde"`

### 期待結果

- `"-"` / `"-"` / `"…ab"` / `"…abcd"` / `"…bcde"`

## UT-LOG-012 メッセージは加工せず、日本語・改行・絵文字もそのまま出す

- **ID**: UT-LOG-012
- **観点**: 文字コード・特殊文字
- **実行手段**: junit
- **理由**: -

### 概要

`format` がメッセージを変更しない（エスケープ・切り詰めなし）ことを確認する。

### 前提条件

- なし

### 入力

- `i("写真 📷 IMG_0001.jpg\n2 行目 %s ${x}")`

### 期待結果

- `Sink` のメッセージが、時刻部の後ろに入力そのままで続く
- 書式指定子（`%s`）が展開されない

## UT-LOG-013 例外オブジェクトを Sink へそのまま渡す

- **ID**: UT-LOG-013
- **観点**: エラー出力
- **実行手段**: junit
- **理由**: -

### 概要

`w` / `e` に渡した `Throwable` が加工されず（スタックトレースを失わず）`Sink` に届くことを確認する。

### 前提条件

- なし

### 入力

- `w("m", null, ex1)`、`e("m", E_UNEXPECTED, ex2)`

### 期待結果

- `Sink` の `error` 引数が `ex1` / `ex2`（同一インスタンス）
