# 単体テスト仕様書: LastRunSummary

- 作成日: 2026-12-06
- 対象機能: 設定と一括処理・送信（changes/20261206-settings-batch-upload）
- 対象: `src/components/LastRunSummary.tsx`（`LastRunSummary`、`formatTime`）
- インプット: 詳細設計書 7-2（LastRunSummary: MSG-004〜007・010〜012）、5-3（メッセージ一覧）、6-1（`startedAt` は端末のタイムゾーン付き ISO 8601）

## 1. テスト方針

- `formatTime` は純粋な関数なので、表駆動で確認する。`LastRunSummary` は React Native Testing Library + Jest（preset `react-native`）で描画して確認する（実行手段: jest）。端末は使わない。
- 文言の組み立て（`runSummary`）は messages.md で確認済み。ここでは「どの行が、どの見出しとともに表示されるか」と、表示しない条件、失敗時の見た目の切り替えに絞る。
- 時刻は変換しない（端末のオフセット付きで届く文字列の、月日と時分を切り出すだけ）。タイムゾーンのずれで表示が変わらないことを確認する。
- 対象外: 状態を受け取るフック（useBatch）、色の細部（スタイルは `backgroundColor` の違いだけ確認）。

## 2. テストデータ方針

- `status(partial)`（`src/test/mockSnapSort.ts`）。`startedAt` の既定は `'2026-12-06T10:15:30.000+09:00'`（表示は `12/06 10:15`）。
- 実行の例: `SUCCEEDED`（total 10・uploaded 9・unknown 1・failed 1）、`CANCELLED`、`FAILED`（`errorCode='FOLDER_PERMISSION_LOST'`）。

## 3. テストケース

## UT-LRS-001 formatTime は ISO 8601 を「月/日 時:分」にする

- **ID**: UT-LRS-001
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

ミリ秒付き・なし、オフセットの種類による違いがないことを確認する。

### 前提条件

- なし

### 入力

- `2026-12-05T10:15:30.123+09:00` / `2026-12-05T10:15:30+09:00` / `2026-12-05T01:15:30Z` / `2026-12-05T10:15:30-05:00` / `2026-01-02T03:04:05.000+00:00`（`it.each`）

### 期待結果

- `12/05 10:15` / `12/05 10:15` / `12/05 01:15` / `12/05 10:15`（変換しない）/ `01/02 03:04`

## UT-LRS-002 formatTime の日付・時刻の境界

- **ID**: UT-LRS-002
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

0 埋めされた月・日・時・分が保たれ、年末・年始・0 時でも切り出しが正しいことを確認する。

### 前提条件

- なし

### 入力

- `2026-12-31T23:59:59+09:00` / `2027-01-01T00:00:00+09:00` / `2026-02-28T00:00:00Z`

### 期待結果

- `12/31 23:59` / `01/01 00:00` / `02/28 00:00`

## UT-LRS-003 formatTime は解釈できない文字列をそのまま返す

- **ID**: UT-LRS-003
- **観点**: 異常値
- **実行手段**: jest
- **理由**: -

### 概要

形式に合わない値で例外にならず、元の文字列が表示に使われることを確認する。

### 前提条件

- なし

### 入力

- `''` / `'not a date'` / `'2026-12-05'`（日付のみ）/ `'2026-12-05 10:15:30'`（`T` なし）/ `'12/05 10:15'` / `'26-12-05T10:15'`（年 2 桁）

### 期待結果

- 入力と同じ文字列がそのまま返る

## UT-LRS-004 成功した実行の結果を、開始時刻付きの見出しと完了メッセージで表示する

- **ID**: UT-LRS-004
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

`SUCCEEDED`（失敗なし）の表示を確認する。

### 前提条件

- `status({ state: 'SUCCEEDED', total: 10, processed: 10, uploaded: 10, unknown: 2, failed: 0 })`

### 入力

- `render(<LastRunSummary status={…} />)`

### 期待結果

- `testID=last-run` が存在する
- 見出し `前回の結果（12/06 10:15 開始）`
- `完了しました。送信 10 件（うち unknown 2 件）、失敗 0 件` が 1 行
- `失敗した写真は、次回の処理で再送します` は表示されない

## UT-LRS-005 失敗した写真があれば再送の案内を追加で表示する

- **ID**: UT-LRS-005
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

`SUCCEEDED` と `CANCELLED` のどちらでも、`failed > 0` なら 2 行になることを確認する。

### 前提条件

- A: `SUCCEEDED`（uploaded 9・unknown 1・failed 1）。B: `CANCELLED`（uploaded 3・failed 2）

### 入力

- `render`

### 期待結果

- A: `完了しました。送信 9 件（うち unknown 1 件）、失敗 1 件` と `失敗した写真は、次回の処理で再送します` の 2 行
- B: `中断しました。送信 3 件、失敗 2 件` と `失敗した写真は、次回の処理で再送します` の 2 行

## UT-LRS-006 対象の写真がなかった実行は MSG-005 だけを表示する

- **ID**: UT-LRS-006
- **観点**: 境界値
- **実行手段**: jest
- **理由**: -

### 概要

`total = 0` の `SUCCEEDED` を確認する。

### 前提条件

- `status({ state: 'SUCCEEDED', total: 0, uploaded: 0, failed: 0 })`

### 入力

- `render`

### 期待結果

- `未処理の写真はありませんでした` が表示され、`完了しました…` は表示されない
- 見出しは表示される

## UT-LRS-007 中断した実行は MSG-006 を表示する

- **ID**: UT-LRS-007
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### 概要

`CANCELLED`（失敗なし）の表示を確認する。

### 前提条件

- `status({ state: 'CANCELLED', uploaded: 3, failed: 0, total: 10 })`

### 入力

- `render`

### 期待結果

- `中断しました。送信 3 件、失敗 0 件` が 1 行で表示される

## UT-LRS-008 処理全体が失敗した実行はエラーの文言を、エラー用の見た目で表示する

- **ID**: UT-LRS-008
- **観点**: エラー出力
- **実行手段**: jest
- **理由**: -

### 概要

`FAILED` のコードごとの文言と、エラー用の背景色になることを確認する。

### 前提条件

- `errorCode` = `SETTINGS_INCOMPLETE` / `FOLDER_PERMISSION_LOST` / `MODEL_INVALID` / `null`（`it.each`）

### 入力

- `status({ state: 'FAILED', errorCode })` を `render`

### 期待結果

- 文言が `設定が不足しているため、処理できませんでした` / `対象フォルダにアクセスできません。設定画面でフォルダを選び直してください` / `分類モデルを読み込めませんでした。アプリを再インストールしてください` / `予期しないエラーが発生しました`
- `last-run` の背景色がエラー用（`failedBox` の `errorBg`）で、成功・中断のときは異なる色（通常用）
- 失敗のときだけ文字色がエラー用

## UT-LRS-009 実行中・待機中は何も表示しない

- **ID**: UT-LRS-009
- **観点**: 条件分岐
- **実行手段**: jest
- **理由**: -

### 概要

`runSummary` が空のとき、見出しも含めて `null` を返すことを確認する。

### 前提条件

- `state` = `QUEUED` / `RUNNING`

### 入力

- `render`

### 期待結果

- `testID=last-run` が存在しない。`前回の結果` の文字列もない

## UT-LRS-010 見出しの時刻は status の startedAt から作る

- **ID**: UT-LRS-010
- **観点**: 日時・タイムゾーン
- **実行手段**: jest
- **理由**: -

### 概要

`startedAt` が変われば見出しも変わり、端末のタイムゾーンの影響を受けない（実行環境の `TZ` に依存しない）ことを確認する。

### 前提条件

- `process.env.TZ` を `UTC` と `Asia/Tokyo` に変えた 2 通り（または既定のままでもよい）

### 入力

- `startedAt` = `2026-12-06T23:30:00+09:00` / `2026-12-06T14:30:00Z`

### 期待結果

- 見出しが `前回の結果（12/06 23:30 開始）` / `前回の結果（12/06 14:30 開始）`

## UT-LRS-011 同じ文言の行があっても React の警告が出ない

- **ID**: UT-LRS-011
- **観点**: 繰り返し処理
- **実行手段**: jest
- **理由**: -

### 概要

`key={line}` を使っているため、行が重複しない前提（MSG-004/006 と MSG-007 は常に異なる）で警告が出ないことを確認する。

### 前提条件

- `console.error` を `jest.spyOn` で監視

### 入力

- UT-LRS-005 の A・B を `render`

### 期待結果

- `console.error` が呼ばれない（`Encountered two children with the same key` などの警告なし）


## 2026-12-21 additions (O-06)

- Feature: UI language (changes/20261221-ui-language)
- Target: `LastRunSummary` text from `useI18n()` (`t.lastRun.heading`, and `runSummary(t, status)`)
- Input: detailed design 7-2 (LastRunSummary), 5-3 (MSG-004 to 007, 010 to 012 in both languages)
- Language of this section: English (user decision 2026-12-21).
- Policy: same as above (Jest + RNTL, execution method jest). Existing cases run without a provider (Japanese) and do not change. The English case wraps the component in `I18nContext.Provider` with the `en` table. `formatTime` is language-independent (`12/05 10:15`) and keeps its existing cases.

## UT-LRS-012 English heading and result lines in an English context

- **ID**: UT-LRS-012
- **観点**: 正常値
- **実行手段**: jest
- **理由**: -

### Summary

The heading and the lines of every kind of finished run in English; the text switches when the language changes.

### Preconditions

- Wrapper with the `en` table; `startedAt = '2026-12-05T10:15:30.123+09:00'`

### Input

- A: `SUCCEEDED` (total 10, uploaded 9, unknown 1, failed 1)
- B: `SUCCEEDED` (total 0)
- C: `CANCELLED` (uploaded 3, failed 0)
- D: `FAILED` with `errorCode = 'SETTINGS_INCOMPLETE'`
- E: `RUNNING`
- F: render A with the `ja` context, then re-render with the `en` context

### Expected result

- A: heading `Last run (started 12/05 10:15)`; lines `Done. Sent 9 (1 unknown), failed 1` and `Photos that failed will be sent again next time`
- B: the line `There were no unprocessed photos`
- C: the line `Stopped. Sent 3, failed 0`
- D: the line `Could not run because some settings are missing`, with the error look
- E: nothing is rendered
- F: before, the heading and lines are the Japanese literals of UT-LRS-004 (the first line of the Japanese result contains `完了しました`); after, they are the English text of A, with no remount
- No Japanese characters appear in the output of A to D
