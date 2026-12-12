# 結合テスト仕様書: モデル情報表示フロー（設定画面のモデル情報欄 → TurboModule → Kotlin → ModelLoader）

- 作成日: 2026-12-05（2026-12-06 全面書き換え）
- 対象機能: 分類の中核（`changes/20261205-classification-core/tasklist.md` T14）→ 設定・一括処理・S3 送信（`changes/20261206-settings-batch-upload/tasklist.md` T20、T22）
- 入力設計書: `docs/specs/basic-design.md`（1-1 システム構成、2-3 SCR-03、3 章 `getModelInfo`、7-3 ライセンス表示）、`docs/specs/detailed-design.md`（6-1、7-2）
- ケース ID 接頭辞: `IT-MI-`

## 0. この仕様書の位置づけ（書き換えの説明）

- 本ファイルは、削除された仮の画面（`App.tsx` にモデル情報だけを表示していた画面）を対象とした旧仕様書（ケース ID `IT-UI-001`〜`IT-UI-010`）を、**設定画面（SCR-03）のモデル情報欄を対象とする内容に書き換えたもの**である（ファイル名は変えていない）。旧ケースは廃止し、新ケース `IT-MI-` に置き換えた。旧ケースの内容は引き継げる範囲で引き継いでいる。
- 旧ケース → 新ケースの対応:

| 旧 ID | 旧の内容 | 新 ID | 変更点 |
| --- | --- | --- | --- |
| IT-UI-001 | 読み込み中の文言 | IT-MI-002 | 文言の表示ではなく、プレースホルダー「—」になった |
| IT-UI-002 | モデル名・クラス数・入力サイズの表示 | IT-MI-001 | 入力サイズは画面に出なくなった（名前@版 と クラス数のみ） |
| IT-UI-003 | `MODEL_INVALID` のエラー文言 | IT-MI-003 | エラー文言は出さず「—」のまま（他の機能は使える） |
| IT-UI-004 | code のない例外 | IT-MI-003 | 同上（失敗の種類による表示の違いはない） |
| IT-UI-005 | アンマウント後の応答 | IT-MI-005 | そのまま |
| IT-UI-006 | 呼び出し回数 | IT-MI-004 | 「設定画面を開いたときに 1 回」。再描画・タブ切替・保存で再取得しない |
| IT-UI-007 | 版つき表記・整数 | IT-MI-006 | 表示形式は「名前@版（N クラス）」 |
| IT-UI-008 | 実アプリでの表示（maestro） | IT-MI-010 | 設定タブを開いて確認する |
| IT-UI-009 | 起動から表示までの時間（参考値） | （廃止） | 画面表示 1 秒以内の参考値は、起動直後に表示される画面ではなくなったため。性能は総合テストで扱う |
| IT-UI-010 | モデル不正の実アプリ（manual） | IT-MI-011 | 設定画面の表示に加え、一括処理の失敗（MSG-012）も確認する |

## 1. テスト方針

- 結合点: `SettingsScreen`（モデル情報欄）→ `snapSort.getModelInfo()`（Codegen 仕様 `src/specs/NativeSnapSort.ts`）→ Kotlin `SnapSortModule.getModelInfo` → `ModelLoader.readMetadata` → 欄に「`{name}@{version}（{numClasses} クラス）`」、ライセンス名（AGPL-3.0）、ソースコードの URL を表示する。
- 3 段で検証する。
  - **jest**: 画面と TurboModule の契約（成功・失敗・読み込み中）を、TurboModule をモックして確認する。
  - **junit**: `SnapSortModule.getModelInfo` が、実物の `ModelLoader`（実際の assets または不正な assets）から JS 向けの値を組み立てることを、Robolectric で確認する。
  - **maestro**: 実アプリで、実際の assets の値が設定画面まで届くことを確認する（型変換・モジュール名・Codegen 登録の不整合は実アプリでしか検知できない）。
- `ModelLoader` 自体の検証は `model-loading-flow.md` に任せる。
- モデル情報欄は設定画面の一部のため、保存・接続テストなど他の機能は `settings-flow.md` が扱う。ここでは、モデル情報の取得失敗が他の機能を妨げないことだけを確認する。

## 2. テスト対象範囲

| 区分 | 内容 |
| --- | --- |
| 対象 | 設定画面のモデル情報欄（読み込み中・成功・失敗）、ライセンス表示とソースコードのリンク、`getModelInfo` の呼び出し回数、Kotlin 側の Promise の resolve / reject、数値・文字列の型変換 |
| 対象外（単体で担保） | `ModelLoader` / `ModelConfig` の個別の検証ルール |
| 対象外（別フロー） | 設定の保存・フォルダ選択・接続テスト（`settings-flow.md`）、モデル不正時の一括処理の挙動（`batch-flow.md` IT-BAT-033） |
| 持ち越し | モデル不正ビルドでの実アプリの確認（IT-MI-011、manual） |

## 3. テスト環境方針

- jest: Jest（preset `react-native`）+ React Native Testing Library。`src/native/snapSort` をモックする。`Linking.openURL` はスパイ。端末不要。
- junit: JUnit 5 + Robolectric。assets は、実際の `app/src/main/assets/models/`（正常ケース）と、テスト用に差し替えた不正な `model.json`（異常ケース）。`Arguments.createMap` は Robolectric 環境で動く実物。
- maestro: エミュレータ `snapsort_api35` に debug APK をインストールして実行。Metro（JS バンドル）または埋め込みバンドルでアプリを起動した状態からフローを開始する。ネットワークは不要。
- 非同期の待機: jest は `waitFor`、maestro は表示要素の出現を待つ（固定の待機時間は使わない）。

## 4. テストデータ方針

| データ | 内容 |
| --- | --- |
| jest の正常応答 | `{ name: 'yolo26n-coco', version: '1', numClasses: 80, inputSize: 640 }` |
| jest の異常応答 | `reject({ code: 'MODEL_INVALID' })`、`reject(new Error('x'))`（code なし） |
| junit の不正データ | `model.json` から `inputSize` を欠落させたもの、`labels.txt` が空のもの（`model-loading-flow.md` の不正データと同じ） |
| maestro の期待値 | 同梱の `model.json` / `labels.txt` の値（モデル `yolo26n-coco@1`、クラス数 80） |
| ライセンス・URL | `AGPL-3.0`、`https://github.com/tthogho1/snapsort`（`src/constants.ts`） |
| 後始末 | jest は各ケースでモックをリセット。maestro は毎回 `clearState` で起動 |

## 5. テストケース一覧

| ID | 観点 | 実行手段 | 内容 |
| --- | --- | --- | --- |
| IT-MI-001 | 画面-API連携 | jest | 成功時に「名前@版（N クラス）」とライセンス・ソース URL が表示される |
| IT-MI-002 | 状態遷移 | jest | 取得中は「—」が出て、設定画面の他の欄は使える |
| IT-MI-003 | バリデーションエラー伝播 | jest | 取得に失敗すると「—」のままで、エラー表示も他機能の阻害もない |
| IT-MI-004 | 冪等性 | jest | 取得は設定画面の表示時に 1 回だけで、再描画・タブ切替・保存で再取得しない |
| IT-MI-005 | 状態遷移 | jest | 取得完了前にアンマウントしても状態更新が起きない |
| IT-MI-006 | データ形式整合性 | jest | 版つきのモデル名が `名前@版` で、クラス数が整数で表示される |
| IT-MI-007 | 複数機能連携 | jest | ソースコードの URL を押すと、そのリンクが開かれる |
| IT-MI-008 | データ形式整合性 | junit | `getModelInfo` が実物の assets から、名前・版・クラス数・入力サイズを返す |
| IT-MI-009 | バリデーションエラー伝播 | junit | 不正な assets では `MODEL_INVALID` で reject される |
| IT-MI-010 | 画面-API連携 | maestro | 実アプリの設定タブに、実値のモデル情報とライセンスが表示される |
| IT-MI-011 | バリデーションエラー伝播 | manual | モデルが不正な実アプリで、設定画面が「—」になり、一括処理が MSG-012 で終わる |

---

## IT-MI-001 モデル情報とライセンスの表示

- **ID**: IT-MI-001
- **観点**: 画面-API連携
- **実行手段**: jest
- **理由**: -

### 概要
TurboModule の応答が、設定画面のモデル情報欄に反映され、ライセンス（AGPL-3.0）とソースコード URL が併記される（受け入れ条件）。
### 前提条件
- `getModelInfo` が正常応答（4.データ方針）で解決するモック。`getSettings` は任意の設定。
### 入力
- 設定タブを開く。
### 手順
1. アプリ（`RootTabs`）を描画し、設定タブを開く。
2. モデル情報の表示を待つ。
### 期待結果
- 「yolo26n-coco@1（80 クラス）」が表示される。
- 「ライセンス: AGPL-3.0」と「https://github.com/tthogho1/snapsort」が表示される。
- 入力サイズ（640）は画面に出ない。

## IT-MI-002 取得中の表示

- **ID**: IT-MI-002
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要
`getModelInfo` が未解決の間は「—」が出て、ライセンスとリンクは出ており、他の機能（入力・保存）が使える。
### 前提条件
- `getModelInfo` が、解決しない Promise を返すモック。
### 入力
- 設定タブを開く。
### 手順
1. 設定タブを描画する。
2. バケット欄に入力する。
### 期待結果
- モデル情報欄に「—」が表示される。
- ライセンスとソース URL は表示される。入力が反映され、「保存」が操作できる。

## IT-MI-003 取得失敗時の表示

- **ID**: IT-MI-003
- **観点**: バリデーションエラー伝播
- **実行手段**: jest
- **理由**: -

### 概要
Kotlin 側が `MODEL_INVALID`（または code のない例外）で reject しても、設定画面が壊れない。モデル情報欄は「—」のまま、利用者向けのエラー表示は出さない。
### 前提条件
- `getModelInfo` が (a) `{ code: 'MODEL_INVALID' }`、(b) `new Error('x')` で reject するモック。
### 入力
- 設定タブを開く。
### 手順
1. 各条件で設定タブを描画する。
2. 設定の保存・接続テストの操作を行う。
### 期待結果
- 「—」が表示される。トースト・エラー文言（MSG-012 など）は出ない。アプリはクラッシュしない。
- 他の欄（フォルダ、S3 設定、しきい値、保存、接続テスト）は通常どおり動作する。
- モデル不正は、一括処理の開始時に MSG-012 として表示される（`batch-flow.md` IT-BAT-013、033）。

## IT-MI-004 呼び出し回数

- **ID**: IT-MI-004
- **観点**: 冪等性
- **実行手段**: jest
- **理由**: -

### 概要
モデル情報の取得は、画面の表示時の 1 回だけで、再描画・タブ切替・保存で TurboModule を余分に呼ばない。
### 前提条件
- IT-MI-001 と同じ。
### 入力
- 再描画、ホームタブへの移動と復帰、設定の保存。
### 手順
1. 設定タブを描画し、表示を待つ。
2. `rerender` する。
3. ホームタブへ移動して設定タブへ戻る。
4. 設定を保存する（保存成功のモック）。
### 期待結果
- `getModelInfo` の呼び出しは合計 1 回。表示は変わらない。

## IT-MI-005 アンマウント後の応答

- **ID**: IT-MI-005
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要
画面が破棄された後に Promise が解決・reject されても、状態更新の警告や例外が出ない。
### 前提条件
- 外部から解決タイミングを制御できる Promise を返すモック。`console.error` を監視する。
### 入力
- アンマウント後に、正常応答で解決（別ケースで reject）。
### 手順
1. 設定タブを描画する。
2. アンマウントする。
3. Promise を解決する。別の回で reject する。
### 期待結果
- `console.error` が呼ばれない。例外が発生しない。

## IT-MI-006 表記の形式

- **ID**: IT-MI-006
- **観点**: データ形式整合性
- **実行手段**: jest
- **理由**: -

### 概要
`name` と `version` が `名前@版` で連結され、`numClasses` が整数で表示される（`80.0` にならない）。
### 前提条件
- (a) `version: '2'`、`numClasses: 1`、(b) `numClasses: 1000`、`name` に記号を含む。
### 入力
- 各応答。
### 手順
1. 設定タブを描画し、表示を待つ。
### 期待結果
- (a) 「<name>@2（1 クラス）」。(b) 「<name>@<version>（1000 クラス）」。小数・桁区切りは付かない。

## IT-MI-007 ソースコードのリンク

- **ID**: IT-MI-007
- **観点**: 複数機能連携
- **実行手段**: jest
- **理由**: -

### 概要
AGPL-3.0 のソース提供のため、リンクを押すと外部のページを開く依頼が出る。
### 前提条件
- `Linking.openURL` がスパイ。
### 入力
- ソースコードの URL を押す。
### 手順
1. 設定タブを描画する。
2. URL の文字列を押す。
### 期待結果
- `Linking.openURL` が `https://github.com/tthogho1/snapsort` で 1 回呼ばれる。リンクとして支援技術に伝わる（リンクの役割が付く）。

## IT-MI-008 実物の assets からの取得

- **ID**: IT-MI-008
- **観点**: データ形式整合性
- **実行手段**: junit
- **理由**: -

### 概要
`SnapSortModule.getModelInfo` が、実物の `ModelLoader.readMetadata` の結果を、Codegen 仕様の形（文字列 2 つ、整数 2 つ）で返す。
### 前提条件
- Robolectric で実際の `assets/models/`（`model.json`、`labels.txt`）が読める。`.tflite` は読まない。
### 入力
- `getModelInfo`。
### 手順
1. `getModelInfo(promise)` を呼ぶ。
2. Promise の結果を確認する。
### 期待結果
- `name` が `yolo26n-coco`、`version` が `1`（文字列）、`numClasses` が 80（`labels.txt` の行数。整数）、`inputSize` が 640（整数）。
- モデル本体（`.tflite`）の読み込みは行わない（速やかに返る）。

## IT-MI-009 不正な assets

- **ID**: IT-MI-009
- **観点**: バリデーションエラー伝播
- **実行手段**: junit
- **理由**: -

### 概要
`ModelLoader` の失敗が、`MODEL_INVALID` の reject として JS へ伝わる。
### 前提条件
- `model.json` の `inputSize` が欠落した assets。別の回は `labels.txt` が空。
### 入力
- `getModelInfo`。
### 手順
1. 各条件で `getModelInfo(promise)` を呼ぶ。
### 期待結果
- Promise が `MODEL_INVALID` で reject され、保留のまま残らない。
- 原因（`model.json` / `labels.txt` の不備）がメッセージとログに残る。想定外の例外の場合は `E_UNEXPECTED`。

## IT-MI-010 実アプリでの表示

- **ID**: IT-MI-010
- **観点**: 画面-API連携
- **実行手段**: maestro
- **理由**: -

### 概要
React Native → TurboModule（Codegen）→ `SnapSortModule` → `ModelLoader` → 設定画面の全経路が、実 APK で繋がっていること。モジュール名（`SnapSort`）や数値型の不整合を検知する。
### 前提条件
- debug APK がエミュレータにインストール済み。アプリのデータは消去済み。
### 入力
- なし（起動後、設定タブを開く）。
### 手順
1. アプリを起動する（`clearState`）。ホームが初期表示になる。
2. 下部タブの「設定」を開く。
3. 画面を下へスクロールして、モデル情報欄が表示されるまで待つ。
### 期待結果
- 「yolo26n-coco@1（80 クラス）」が表示される。「80.0」のような小数表記がない。
- 「ライセンス: AGPL-3.0」とソースコードの URL が表示される。
- 「—」のままにならない。アプリが落ちない。

## IT-MI-011 モデルが不正な実アプリ

- **ID**: IT-MI-011
- **観点**: バリデーションエラー伝播
- **実行手段**: manual
- **理由**: モデル不正の APK を別ビルドする必要があり、Maestro 単体の流れでは再現できないため

### 概要
実アプリで `ModelLoader` の失敗が、設定画面（「—」）と一括処理（MSG-012）の両方で、利用者に分かる形で現れる。
### 前提条件
- `model.json` の `inputSize` を壊した（例: 欠落させた）debug APK をビルドして、エミュレータにインストールする。フォルダと S3 の設定を保存できる状態にする（保存は AWS なしでも可能）。確認後は正常な APK に戻す。
### 入力
- 設定タブの表示、ホームの「処理を開始」。
### 手順
1. 不正な APK でアプリを起動し、設定タブを開く。
2. 設定を保存する。ホームの「処理を開始」を押す。
3. `adb logcat` で `SnapSort` 関連のエラーログを確認する。
### 期待結果
- 設定タブのモデル情報欄は「—」。設定の保存・接続テストは通常どおり動作する。
- 「処理を開始」の後、前回の結果に MSG-012「分類モデルを読み込めませんでした。アプリを再インストールしてください」が出る。アプリは落ちない。
- ログに、原因（`model.json` の不備）が出力されている。
