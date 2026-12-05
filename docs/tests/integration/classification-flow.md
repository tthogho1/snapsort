# 結合テスト仕様書: 写真分類フロー（画像ファイル → 分類結果）

- 作成日: 2026-12-05
- 対象機能: 分類の中核（`changes/20261205-classification-core/tasklist.md`）
- 入力設計書: `docs/specs/basic-design.md`（1-4 AF-04、5-2 FILE-01、7-2 性能）、`docs/specs/detailed-design.md`（1-3、2-5、6-6、8 章）
- ケース ID 接頭辞: `IT-CLS-`

## 1. テスト方針

- 結合点: 画像ファイル → `ImageLoader`（縮小デコード・EXIF 回転）→ `YoloClassifier`（`Letterbox` → LiteRT `Interpreter` → `YoloOutputParser` → `LabelDecider`）→ `Classification`。
- 単体テスト（junit）で担保済みの `LabelDecider` / `YoloOutputParser` / `ModelConfig` の分岐（同スコア、埋め草行、範囲外 classId など）は再検証しない。ここでは「実モデルの実出力を各クラスが正しく受け渡せるか」「画像の前処理が推論結果に悪影響を与えないか」に絞る。
- 実行手段はすべて `android-instrumented`（`./gradlew connectedDebugAndroidTest`）。実モデル・実 assets を使い、モックは使わない。
- 性能（1 枚 1 秒以内）は、エミュレータでは参考値として計測・記録するだけとし、合否判定には使わない。

## 2. テスト対象範囲

| 区分 | 内容 |
| --- | --- |
| 対象 | `ImageLoader`、`Letterbox`、`YoloClassifier`、`YoloOutputParser`、`LabelDecider`、`ModelLoader`（分類に必要な範囲） |
| 対象外（単体で担保） | 各クラス内部の分岐・境界（junit） |
| 対象外（未実装） | S3 送信、`PhotoProcessor`、一括処理、設定画面（後続機能で追加する） |
| 持ち越し | 実機（arm64）での性能目標の判定、HEIC の分類（API 28 以上の端末で別途） |

## 3. テスト環境方針

- Android エミュレータ `snapsort_api35`（API 35 / arm64-v8a）または実機。`connectedDebugAndroidTest` で実行する。
- 実モデル `android/app/src/main/assets/models/`（`yolo26n.tflite` / `labels.txt` / `model.json`）をそのまま使う。`.tflite` が Git LFS のポインタのままでないこと（実体があること）を前提とする。
- スタブ・モックは使わない。ネットワークは不要（推論は端末内で完結）。
- 推論は決定的（同一入力・同一モデル・CPU）として扱う。信頼度の比較は小数 2 位程度の許容幅で行う（スレッド数による浮動小数点の差を許容）。
- 1 ケースごとに `YoloClassifier` を生成・`close()` し、ケース間で状態を共有しない（ケース間の順序依存を避ける）。

## 4. テストデータ方針

| データ | 場所 | 用途・期待 |
| --- | --- | --- |
| `bus.jpg` | `android/app/src/androidTest/assets/images/` | 期待ラベル `bus`（Python での参考値: 0.925） |
| `person.jpg` | 同上 | 期待ラベル `person`（参考値: 0.90） |
| `empty.jpg` | 同上（無地） | 期待ラベル `unknown` |
| 実行時生成ファイル | テスト実行中にアプリのキャッシュ領域へ生成 | EXIF 回転付き JPEG、PNG、破損 JPEG、0 バイトファイル。終了時に削除する（再実行可能） |

- 個人情報を含む画像は使わない。`bus.jpg` / `person.jpg` は Ultralytics 付属画像（AGPL-3.0）。
- しきい値の既定値は 0.50。
- 破損 JPEG・EXIF 回転付き画像は「追加予定」のため、リポジトリに置かず実行時に生成する。

## 5. テストケース一覧

| ID | 観点 | 実行手段 | 内容 |
| --- | --- | --- | --- |
| IT-CLS-001 | 正常系シナリオ | android-instrumented | bus.jpg が `bus` に分類される |
| IT-CLS-002 | 正常系シナリオ | android-instrumented | person.jpg が `person` に分類される |
| IT-CLS-003 | 正常系シナリオ | android-instrumented | empty.jpg が `unknown` になる |
| IT-CLS-004 | データ形式整合性 | android-instrumented | しきい値 0.95 で bus.jpg が `unknown` になり topScore が保持される |
| IT-CLS-005 | データ形式整合性 | android-instrumented | しきい値 0.10 でも bus.jpg は `bus`（最大スコアの検出）になる |
| IT-CLS-006 | 複数機能連携 | android-instrumented | 縮小デコードした画像でも分類結果が変わらない |
| IT-CLS-007 | 複数機能連携 | android-instrumented | EXIF 回転付き画像が回転補正されて分類される |
| IT-CLS-008 | データ形式整合性 | android-instrumented | PNG 形式でも分類される |
| IT-CLS-009 | 部分失敗 | android-instrumented | 破損 JPEG は `DECODE_ERROR`、直後の正常画像は分類できる |
| IT-CLS-010 | 部分失敗 | android-instrumented | 0 バイト・存在しないファイルは `DECODE_ERROR` |
| IT-CLS-011 | 状態遷移 | android-instrumented | 連続・順序入れ替えで分類しても結果が変わらない（バッファ再利用） |
| IT-CLS-012 | 冪等性 | android-instrumented | 同一画像を繰り返し分類すると同じ結果になる |
| IT-CLS-013 | 性能劣化の兆候 | android-instrumented | 1 枚の分類時間を計測・記録する（参考値） |
| IT-CLS-014 | 性能劣化の兆候 | android-instrumented | 100 回連続分類してもメモリ不足・極端な劣化が起きない |
| IT-CLS-015 | 再処理整合性 | android-instrumented | `close()` 後に再生成して分類できる（リソース解放と再初期化） |
| IT-CLS-016 | ログ・監査 | android-instrumented | 実モデルの出力が解析で捨てられず、WARN ログが出ない |

---

## IT-CLS-001 バス画像の分類

- **ID**: IT-CLS-001
- **観点**: 正常系シナリオ
- **実行手段**: android-instrumented
- **理由**: -

### 概要
実画像 → 実モデル → ラベル決定までの全連携が、期待ラベルを返すこと（要件 F-04 / 受け入れ条件）。
### 前提条件
- 実モデル一式が assets にある。しきい値 0.50。
### 入力
- `images/bus.jpg`
### 手順
1. `ModelLoader` で実モデルを読み込み、`YoloClassifier` を生成する。
2. `ImageLoader` で `bus.jpg` を読み込む。
3. `classify(bitmap, 0.50)` を呼ぶ。
4. `classifier.close()` を呼ぶ。
### 期待結果
- `label` が `bus`。
- `confidence` が 0.50 以上 1.0 以下（参考値 0.925。許容幅 ±0.05）。
- `topScore` が `confidence` と等しい。
- 例外が発生しない。

## IT-CLS-002 人物画像の分類

- **ID**: IT-CLS-002
- **観点**: 正常系シナリオ
- **実行手段**: android-instrumented
- **理由**: -

### 概要
IT-CLS-001 と同様に、`person` が返ること。
### 前提条件
- IT-CLS-001 と同じ。
### 入力
- `images/person.jpg`
### 手順
1. IT-CLS-001 の手順 1〜4 を `person.jpg` で行う。
### 期待結果
- `label` が `person`。
- `confidence` が 0.50 以上（参考値 0.90。許容幅 ±0.05）。

## IT-CLS-003 無地画像は unknown

- **ID**: IT-CLS-003
- **観点**: 正常系シナリオ
- **実行手段**: android-instrumented
- **理由**: -

### 概要
しきい値以上の検出がない場合に `unknown` になること。
### 前提条件
- IT-CLS-001 と同じ。
### 入力
- `images/empty.jpg`
### 手順
1. IT-CLS-001 の手順 1〜4 を `empty.jpg` で行う。
### 期待結果
- `label` が `unknown`。
- `confidence` が null。
- `topScore` が 0 以上 0.50 未満。
- 例外が発生しない（検出 0 件でも埋め草行のみの出力を処理できる）。

## IT-CLS-004 しきい値上限での unknown 化

- **ID**: IT-CLS-004
- **観点**: データ形式整合性
- **実行手段**: android-instrumented
- **理由**: -

### 概要
しきい値（設定可能範囲の上限 0.95）を、実モデルの実スコアが下回るとき `unknown` になり、`topScore` に実スコアが残ること（メタデータ `x-amz-meta-confidence` の元値）。
### 前提条件
- IT-CLS-001 と同じ。IT-CLS-001 で得た `bus` のスコアが 0.95 未満であること。
### 入力
- `images/bus.jpg`、しきい値 0.95
### 手順
1. `bus.jpg` を、しきい値 0.95 で分類する。
### 期待結果
- `label` が `unknown`、`confidence` が null。
- `topScore` が IT-CLS-001 の `confidence` と一致する（小数 2 位まで）。

## IT-CLS-005 しきい値下限でも最大スコアのラベルを採用

- **ID**: IT-CLS-005
- **観点**: データ形式整合性
- **実行手段**: android-instrumented
- **理由**: -

### 概要
しきい値を下げて候補が増えても、最大スコアの 1 件が採用されること（バス画像に低スコアの別クラス検出が含まれても `bus`）。
### 前提条件
- IT-CLS-001 と同じ。
### 入力
- `images/bus.jpg`、しきい値 0.10
### 手順
1. `bus.jpg` を、しきい値 0.10 で分類する。
### 期待結果
- `label` が `bus`。`confidence` が IT-CLS-001 と一致する（小数 2 位まで）。

## IT-CLS-006 縮小デコードと推論の連携

- **ID**: IT-CLS-006
- **観点**: 複数機能連携
- **実行手段**: android-instrumented
- **理由**: -

### 概要
`ImageLoader` が長辺 640 以上を保って縮小した Bitmap を、`Letterbox` が正しく 640×640 に変換し、結果が原寸と同等になること。
### 前提条件
- 長辺が 1280 以上の画像を使う。`bus.jpg` の長辺が 1280 未満の場合は、実行時に `bus.jpg` を 2 倍に拡大して JPEG 保存した画像を使う。
### 入力
- 上記の画像
### 手順
1. `ImageLoader.load(uri, minLongSide = 640)` で読み込み、Bitmap の寸法を記録する。
2. 縮小なしで読み込んだ場合の寸法と比較する。
3. 縮小した Bitmap を `classify` に渡す。
### 期待結果
- Bitmap の長辺が 640 以上で、原寸より小さい（縮小率が 2 のべき乗）。
- `label` が `bus`。

## IT-CLS-007 EXIF 回転の補正と分類

- **ID**: IT-CLS-007
- **観点**: 複数機能連携
- **実行手段**: android-instrumented
- **理由**: -

### 概要
EXIF の向き情報を `ImageLoader` が反映し、見た目が正立した画像として推論されること。
### 前提条件
- 実行時に `person.jpg` の画素を 90 度回転して JPEG 保存し、EXIF Orientation を「正立に戻る値」で書き込んだファイルを生成する。
### 入力
- 生成した回転 JPEG
### 手順
1. 生成ファイルを `ImageLoader` で読み込む。
2. 読み込んだ Bitmap の幅・高さを、元の `person.jpg` と比較する。
3. `classify` を呼ぶ。
### 期待結果
- Bitmap の幅・高さが元の `person.jpg` と一致する（回転補正済み）。
- `label` が `person`。

## IT-CLS-008 PNG 形式の分類

- **ID**: IT-CLS-008
- **観点**: データ形式整合性
- **実行手段**: android-instrumented
- **理由**: -

### 概要
JPEG 以外の対応形式（PNG）でも読み込みから分類まで通ること。
### 前提条件
- 実行時に `bus.jpg` を PNG として保存する。
### 入力
- 生成した PNG
### 手順
1. PNG を `ImageLoader` で読み込み、`classify` する。
### 期待結果
- `label` が `bus`。

## IT-CLS-009 破損画像の後続処理への影響

- **ID**: IT-CLS-009
- **観点**: 部分失敗
- **実行手段**: android-instrumented
- **理由**: -

### 概要
1 枚の読み込み失敗が `DECODE_ERROR` として報告され、同じ `YoloClassifier` で次の画像を分類できること（BAT-01 の「1 枚の失敗で全体が止まらない」の前提）。
### 前提条件
- 実行時に、JPEG のヘッダだけを残して途中で切った破損ファイルを生成する。
### 入力
- 破損 JPEG、続けて `person.jpg`
### 手順
1. 同一の `YoloClassifier` を生成する。
2. 破損 JPEG を `ImageLoader.load` で読み込む。
3. 続けて `person.jpg` を読み込み、`classify` する。
### 期待結果
- 手順 2 で `AppException`（エラーコード `DECODE_ERROR`）が投げられる。例外メッセージに認証情報等の機微情報を含まない。
- 手順 3 の `label` が `person`。

## IT-CLS-010 空ファイル・存在しないファイル

- **ID**: IT-CLS-010
- **観点**: 部分失敗
- **実行手段**: android-instrumented
- **理由**: -

### 概要
一覧取得後にファイルが消える、0 バイトである等の場合に、未処理の例外ではなく `DECODE_ERROR` になること。
### 前提条件
- 0 バイトのファイルと、存在しないパスの URI を用意する。
### 入力
- 上記 2 件
### 手順
1. それぞれを `ImageLoader.load` で読み込む。
### 期待結果
- どちらも `AppException`（`DECODE_ERROR`）。`NullPointerException` や `IOException` が漏れない。

## IT-CLS-011 連続分類での状態汚染がない

- **ID**: IT-CLS-011
- **観点**: 状態遷移
- **実行手段**: android-instrumented
- **理由**: -

### 概要
`YoloClassifier` は入出力バッファを使い回す。前の画像の内容（出力の残り、レターボックスの余白）が次の結果に影響しないこと。
### 前提条件
- IT-CLS-001〜003 の期待値が確定している。
### 入力
- `bus.jpg` → `empty.jpg` → `person.jpg` → `empty.jpg` → `bus.jpg`
### 手順
1. 1 つの `YoloClassifier` で上記の順に分類する。
### 期待結果
- 結果が順に `bus` / `unknown` / `person` / `unknown` / `bus`。
- `empty.jpg` の直前が検出の多い画像でも `unknown` のまま（前回の検出が残らない）。

## IT-CLS-012 同一画像の再現性

- **ID**: IT-CLS-012
- **観点**: 冪等性
- **実行手段**: android-instrumented
- **理由**: -

### 概要
同じ入力は、同じ分類結果・同じ信頼度になること。
### 前提条件
- IT-CLS-001 と同じ。
### 入力
- `bus.jpg` を 10 回
### 手順
1. 同じ `YoloClassifier` で 10 回分類する。
2. 新しい `YoloClassifier` を生成し、1 回分類する。
### 期待結果
- 11 回すべて `label` が `bus`。`confidence` の最大差が 0.001 以下。

## IT-CLS-013 1 枚の分類時間の計測（参考値）

- **ID**: IT-CLS-013
- **観点**: 性能劣化の兆候
- **実行手段**: android-instrumented
- **理由**: -

### 概要
性能目標「1 枚 1 秒以内」（basic-design 7-2）に対する実測値を記録する。エミュレータでは合否判定せず、記録のみ行う。
### 前提条件
- ウォームアップとして 1 回分類済み。
### 入力
- `bus.jpg`、`person.jpg`、`empty.jpg` を各 10 回
### 手順
1. 画像ごとに「読み込み（`ImageLoader`）」と「`classify`」の所要時間を別々に計測する。
2. 中央値・最大値を算出する。
3. 実行環境（エミュレータ／実機、API レベル、ABI）とともにログ（Logcat タグ `IT-CLS`）とテストレポートに出力する。
### 期待結果
- 計測値（読み込み・分類・合計の中央値と最大値）が記録される。
- 実機（arm64）で実行した場合のみ、合計の中央値が 1 秒以内であることを確認する（エミュレータでは不問）。
- 計測自体が失敗・例外にならない。

## IT-CLS-014 連続分類の負荷

- **ID**: IT-CLS-014
- **観点**: 性能劣化の兆候
- **実行手段**: android-instrumented
- **理由**: -

### 概要
1 枚ずつ読み込んで解放する運用（basic-design 7-2、1,000 枚の一括処理）で、`Bitmap` 解放漏れ・バッファ増加がないこと。
### 前提条件
- 実機またはエミュレータ。
### 入力
- 3 画像を循環して合計 100 回
### 手順
1. 1 回ごとに `ImageLoader.load` → `classify` → `Bitmap.recycle()` を行う。
2. 開始時と終了時のヒープ使用量を記録する。
3. 最初の 10 回と最後の 10 回の平均所要時間を比較する。
### 期待結果
- `OutOfMemoryError` が発生しない。
- 終了時のヒープ使用量が開始時の 2 倍以内。
- 後半の平均所要時間が前半の 2 倍以内。
- 全 100 回で期待ラベルが返る。

## IT-CLS-015 close 後の再生成

- **ID**: IT-CLS-015
- **観点**: 再処理整合性
- **実行手段**: android-instrumented
- **理由**: -

### 概要
一括処理 1 回ごとに `YoloClassifier` を生成し、終了時に `close()` する運用（detailed-design 4-3）の再現。
### 前提条件
- 実モデルがある。
### 入力
- `bus.jpg`
### 手順
1. `YoloClassifier` を生成し、分類して `close()` する。
2. 再度 `ModelLoader` から生成し、分類して `close()` する。これを 5 回繰り返す。
### 期待結果
- 5 回とも `label` が `bus`。
- 例外（`IllegalStateException` 等）が出ない。

## IT-CLS-016 実モデル出力の解析整合（ログ確認）

- **ID**: IT-CLS-016
- **観点**: ログ・監査
- **実行手段**: android-instrumented
- **理由**: -

### 概要
実モデルの出力（`[1,300,6]`、classId が float）を `YoloOutputParser` が正しく受け取り、範囲外 classId として捨てる行が発生しないこと。モデル出力形式と `model.json` の不整合を早期に検知する。
### 前提条件
- Logcat の WARN ログを取得できる。
### 入力
- `bus.jpg`、`person.jpg`、`empty.jpg`
### 手順
1. テスト開始前に Logcat をクリアする。
2. 3 画像を分類する。
3. `YoloOutputParser` が出す「範囲外 classId」の WARN ログを検索する。
### 期待結果
- 範囲外 classId の WARN ログが 0 件。
- 3 画像で、`label` が `bus` / `person` / `unknown`。
