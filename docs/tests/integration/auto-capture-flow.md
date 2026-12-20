# 結合テスト仕様書: 自動撮影フロー（O-05。カメラ画面 → SnapCameraView → FrameAnalyzer → YoloDetector → AutoCaptureTrigger → PhotoCapturer → 対象フォルダ → 次回の一括処理）

- 作成日: 2026-12-20
- 対象機能: 自動撮影 O-05（`changes/20261220-auto-capture/tasklist.md` T1〜T16、フェーズ 4 のレビュー対応を含む）
- 入力設計書: `docs/specs/basic-design.md`（AF-10、2-3 SCR-02、3-1〜3-3、6-3、7-2、8 の O-05 行）、`docs/specs/detailed-design.md`（1-6、1-8、4-2、6-1、6-5、6-6、7-2）
- ケース ID 接頭辞: `IT-AUTO-`
- 書式・ID 体系・実行手段の書き方は `camera-capture-flow.md`（IT-CAM-）に合わせる。手動撮影そのもの（権限・フォルダ未設定・準備完了・連番・失敗時の削除など）は `camera-capture-flow.md` で担保済みのため、ここでは再検証しない。
- 「自動撮影で保存した写真が次回の一括処理で処理される」「一括処理と自動撮影の同時実行」の連携ケースは本ファイルに置く（`batch-flow.md`・`camera-capture-flow.md` には追記しない）。

## 1. テスト方針

- 結合点:
  1. 画面（`CameraScreen` + `useAutoCapture` + `LabelPicker`）⇔ TurboModule（`getModelLabels` / `getAutoCaptureSettings` / `saveAutoCaptureSettings`）。表示、保存の呼び出しと順序、失敗時の巻き戻し、モデルの順。
  2. TurboModule（`SnapSortModule`）⇔ `SettingsRepository`（DataStore。キー `auto_capture_enabled` / `auto_capture_labels`）⇔ モデルのラベル一覧。保存・再読込・モデルにないラベルの除外・モデルの順（String Set は順序を持たないため）。
  3. 画面 ⇔ `SnapCameraView`（props `autoCapture` / `targetLabels` / `threshold`、イベント `onAutoCaptureStatus` / `onCaptureResult`（`trigger='auto'`・`label`））の契約。
  4. `SnapCameraView` ⇔ `FrameAnalyzer`（解析スレッド、メインスレッドへの `post`、`busy`、`rearm`）⇔ `YoloDetector` ⇔ `TargetMatcher` ⇔ `AutoCaptureTrigger` ⇔ `PhotoCapturer` ⇔ 実 `SafFolderAccess`。発火、1 回の登場につき 1 枚、対象が外れた後の再武装、手動撮影との排他、停止時のモデル解放。
  5. 自動撮影で保存した写真 ⇔ `FolderScanner` ⇔ `BatchRunner`（次回の一括処理で未処理として分類・送信。再送なし）。
  6. 一括処理（別モデル）と自動撮影（カメラ用の別モデル）の同時動作。
- 単体テストで担保済みの範囲は再検証しない: `TargetMatcher.match` の境界（しきい値ちょうど・同スコア・範囲外 classId）、`AutoCaptureTrigger` の状態遷移の個別境界、`FrameAnalyzer` の間引き（200 ms）、`LabelPicker` の絞り込みの個別分岐、`messages.ts` の対応表、`CaptureFileNamer`、`PhotoCapturer` の個別分岐。ここでは「実物同士をつないだとき、画面の表示・保存されるファイル・イベント・次回の一括処理が一致するか」に絞る。
- 実モデルを使う連携は `android-instrumented`（`android/app/src/androidTest/assets/images/` の `bus.jpg` `person.jpg` `empty.jpg` を使う）。実 CameraX のケースはエミュレータの仮想カメラ（CG の部屋）を使うため、**検出そのものは仮想カメラに期待しない**（PC の YOLO でも最大 0.17 程度）。実モデルが検出することを見るケースは、テスト画像をフレームとして解析に流して行う。
- 総合テストへ持ち越す（本書に入れない）: 実機・しきい値 0.50 で実物を写したときの検出と連写防止の値の妥当性（詳細設計 U-05）、発熱・電池、プレビューの滑らかさの体感、利用者視点の通し操作。
- 時間依存（2 秒の再武装）: junit・instrumented ではフレームの時刻を差し替えられる入口（または時計の注入）を使い、固定の sleep に頼らない。時刻を差し替えられない場合は、イベント・ファイルの出現を条件にした待機で観測する。
- 実行手段の使い分け:
  - `jest`: `App`（`RootTabs`）全体を描画。`SnapCameraView` は `jest.setup.js` のモック（`onAutoCaptureStatus` / `onCaptureResult` / `onCameraReadyChange` はテストから発火。props は描画されたビューから読む）、TurboModule は `src/test/mockSnapSort.ts`（`getModelLabels` / `getAutoCaptureSettings` / `saveAutoCaptureSettings` を含む）。
  - `junit`: Robolectric 上で複数クラスを結合。`DocumentsProvider`（インメモリ）を実物の `ContentResolver` に登録して `SafFolderAccess` を実物のまま使う。カメラ用モデルの生成口（`ServiceLocator` の `newCameraDetector`）には、フレームごとの検出結果を台本で返すフェイクを差す。
  - `android-instrumented`: エミュレータ `snapsort_api35`。実モデル（`YoloDetector`・`ModelLoader`）、実 `ExternalStorageProvider`、実 CameraX、実 WorkManager・実 Room。
  - `manual`: 実機の確認、キーボードなど OS の入力操作を伴うもの。

## 2. テスト対象範囲

| 区分 | 内容 |
| --- | --- |
| 対象 | スイッチ・対象ラベルの表示と有効・無効の条件、`LabelPicker` の決定・キャンセル、設定の保存・再読込・順序・モデルにないラベルの除外、`SnapCameraView` の props・イベントの契約、解析の開始・停止（オフ・タブ離脱・バックグラウンド・破棄）とモデルの解放、発火から保存までの通し、連写しないこと・外れた後の再撮影、手動撮影との排他と `rearm`、保存失敗時の挙動、モデル読み込み失敗、状態表示（MSG-024〜029）、保存した写真の一括処理での扱い、一括処理との同時実行 |
| 対象外（単体で担保） | 上記「テスト方針」の単体担保の範囲 |
| 対象外（別フロー） | 手動撮影の権限・フォルダ未設定・準備完了・連番（`camera-capture-flow.md`）、設定画面のしきい値の編集そのもの（`settings-flow.md`）、一括処理・S3 送信の詳細（`batch-flow.md`、`upload-flow.md`） |
| 持ち越し | 実機・しきい値 0.50 での実物の検出（総合・実機）、API 26 実機、性能・発熱・電池 |

## 3. テスト環境方針

- jest: Jest（preset `react-native`）+ React Native Testing Library 14。`RootTabs` を描画し、カメラタブを開く。`PermissionsAndroid.check` は true、`getSettings` はフォルダあり・しきい値ありを既定とし、ケースで変える。`getModelLabels` / `getAutoCaptureSettings` / `saveAutoCaptureSettings` は解決・reject・保留（テストから解決）を切り替えられるようにする。`onCameraReadyChange({ ready: true })` を発火済みの状態を前提とする（IT-CAM の共通段取り）。
- junit: JUnit 5 + Robolectric + MockK。`IntegrationEnv`（DataStore は一時ファイル、インメモリ Room、固定 `Clock`・ID）を土台にする。対象フォルダは `camera-capture-flow.md` と同じテスト用 `DocumentsProvider`。`SnapCameraView` は Robolectric で実物を使い、CameraX のバインドと `ImageAnalysis` はテスト用の差し替え（フレームを台本どおり `FrameAnalyzer` に渡せる口）を使う。分類器・S3 送信はフェイク。`./gradlew testDebugUnitTest`。
- android-instrumented: エミュレータ `snapsort_api35`。`TestDocs`・`SafGrants`・`CameraRig`・`BatchFlowEnv` を使う。実モデル、実 `ExternalStorageProvider`、実 CameraX（仮想カメラ。`CAMERA` 権限付与済み）。S3 送信だけフェイク。`./gradlew connectedDebugAndroidTest`。
- manual: debug APK、実機、`snapsort_api35`。
- 非同期の待機: jest は `waitFor`（トースト・保険は fake timers）。junit は完了待ち（タイムアウト付き）。instrumented はイベント・ファイルの出現を条件にタイムアウト付きで待つ（カメラの準備完了は 30 秒、モデルの読み込みは 30 秒）。「発火しないこと」「撮影が増えないこと」は、一定時間（例: 3 秒、または必要なフレーム数 + 余裕）待ってイベント・ファイルの数が変わらないことで確認する。固定の sleep だけで成立させない。

## 4. テストデータ方針

| データ | 内容 |
| --- | --- |
| モデルのラベル一覧（jest・junit） | `['person', 'bicycle', 'car', 'bus', 'cat', 'dog']`（クラス ID の順。実モデルの一覧ではなくテスト用の短い一覧）。実モデルのケースは実際のラベル一覧を使う |
| 自動撮影の設定（jest） | 初期は `{ enabled: false, labels: [] }`、`{ enabled: true, labels: ['person', 'dog'] }`（モデルの順）、`{ enabled: true, labels: [] }`、読込失敗。保存の入力は選択順が違う `['dog', 'person']` も使い、モデルの順で保存されることを見る |
| 保存済みの DataStore（junit） | `auto_capture_labels` に `{ 'dog', 'person', 'unicorn' }`（`unicorn` はモデルにない）、`auto_capture_enabled = true` |
| 検出の台本（junit） | フレーム 1 枚ごとの検出リスト（クラス ID・スコア）。例: 対象 `bus` 0.9 / 対象 `bus` 0.3（しきい値 0.5 未満）/ 対象外 `person` 0.95 / 検出なし。フレームの時刻（ミリ秒）も台本で与える |
| しきい値 | 既定 0.5。ケースによって 0.2・0.9 を使う |
| テスト画像（instrumented） | `bus.jpg`（`bus` が写る）、`person.jpg`（`person` が写る）、`empty.jpg`（対象が写らない）。実モデルでの検出結果（ラベル・スコア）は、ケースの実行前に実モデルで一度確認し、しきい値はそれより十分低い値と高い値を使う（画像ごとの具体的なスコアは仕様書に固定しない） |
| JPEG（junit） | 数バイトの擬似 JPEG（先頭 `FF D8 FF`）。一括処理の連携ケースでは `bus.jpg` を保存内容とする |
| フォルダ | junit は空フォルダと既存の写真 `a.jpg` 入りのフォルダ。instrumented は `TestDocs` の `A`・`p300`、撮影用に `snapsort-it-cam`（空） |
| 時計 | 固定 `2026-12-20 10:30:15`（UTC+9）。2 秒の再武装はフレームの時刻の差で表す |
| 後始末 | jest は各ケースでモックをリセット。junit はケースごとにプロバイダ・DataStore・DB を作り直す。instrumented は `SNAP_*.jpg` を shell で削除、`auto_capture_*` を初期値に戻す、権限を解放、WorkManager の全ジョブの終了を待つ、`FrameAnalyzer` / ビューを閉じる。manual は `adb shell pm clear` |
| 個人情報 | 使わない（テスト用画像のみ） |

## 5. テストケース一覧

| ID | 観点 | 実行手段 | 内容 |
| --- | --- | --- | --- |
| IT-AUTO-001 | 画面-API連携 | jest | カメラタブを開くと `getModelLabels` と `getAutoCaptureSettings` が読まれ、スイッチ・対象ラベルがモデルの順で表示される |
| IT-AUTO-002 | 状態遷移 | jest | スイッチは、フォルダ未設定・対象ラベル 0 件・ラベル一覧の読み込み前は押せない（オフ表示）。対象 0 件では MSG-027 が出る |
| IT-AUTO-003 | 画面-API連携 | jest | スイッチをオンにすると表示がすぐ切り替わり、`saveAutoCaptureSettings({ enabled: true, labels })` が 1 回呼ばれ、`SnapCameraView` の `autoCapture=true`・`targetLabels`・`threshold` が渡る |
| IT-AUTO-004 | 外部サービス障害 | jest | 保存が失敗すると直前の保存値に戻り、MSG-028 が出て、ビューの props も戻る |
| IT-AUTO-005 | 画面-API連携 | jest | `LabelPicker` で複数選んで「決定」すると、モデルの順で保存され、表示が更新される。「キャンセル」・戻るでは保存も表示も変わらない |
| IT-AUTO-006 | 状態遷移 | jest | 対象を 0 件にして決定すると、自動撮影もオフで保存され、ビューの `autoCapture=false`、MSG-027 が出る |
| IT-AUTO-007 | 排他制御 | jest | スイッチ・決定を続けて操作すると、保存が呼んだ順に 1 件ずつ呼ばれ、最後の操作の結果だけが画面に残る |
| IT-AUTO-008 | 排他制御 | jest | 初回の読み込みが遅れている間に行った保存・選択を、遅れて返った読込結果が上書きしない。ラベル選択画面を開いている間に保存値が変わっても、選択が消えない |
| IT-AUTO-009 | 設定値差異 | jest | ビューの `threshold` は設定のしきい値を反映し、設定がなければ既定 0.5。変更後にカメラタブへ戻ると新しい値になる |
| IT-AUTO-010 | 状態遷移 | jest | `onAutoCaptureStatus`（`loading` / `watching` / `saving` / `waiting` / `error` / `off`）に応じて MSG-026 / 024 / 029 / 025 / 012 の表示が切り替わり、`off` では表示されない |
| IT-AUTO-011 | 排他制御 | jest | 自動撮影の状態が `saving` の間は撮影ボタンが押せず、`waiting` に変わると押せる（準備完了などほかの条件を満たしている場合） |
| IT-AUTO-012 | 画面-API連携 | jest | `onCaptureResult`（`trigger='auto'`・`label`）の成功で MSG-023 とラベル・ファイル名のトーストが出る。手動撮影の「保存しています…」は解除されない |
| IT-AUTO-013 | バリデーションエラー伝播 | jest | `trigger='auto'` の失敗結果（`FOLDER_PERMISSION_LOST` など）が対応する文言のエラーとして表示され、成功の文言は出ない |
| IT-AUTO-014 | 外部サービス障害 | jest | `getModelLabels` / `getAutoCaptureSettings` が失敗しても画面が壊れず、スイッチは押せず、手動撮影は使える |
| IT-AUTO-015 | 状態遷移 | jest | タブを離れる・バックグラウンドにすると `active=false` になり（自動撮影の props も止まる）、戻ると設定が読み直されて `active=true` と元の props に戻る |
| IT-AUTO-016 | 複数機能連携 | jest | 自動撮影の操作・結果は `startBatch` / `cancelBatch` / `pickTargetFolder` を呼ばず、一括処理の実行中でもホームの進捗が乱れない |
| IT-AUTO-017 | 画面-API連携 | junit | `saveAutoCaptureSettings` で保存した値が、`SettingsRepository`（DataStore）に残り、新しいリポジトリ・モジュールのインスタンスで `getAutoCaptureSettings` を呼んでも同じ値で返る |
| IT-AUTO-018 | 参照整合性 | junit | 保存時にモデルにないラベルは捨てられ、読込時にもモデルにないラベルは除かれてモデルの順で返る（モデル差し替え F-10）。未保存のときは `enabled=false`・空で返る |
| IT-AUTO-019 | データ形式整合性 | junit | `getModelLabels` がクラス ID の順でラベルを返し、`getAutoCaptureSettings` の順序（モデルの順）と一致する |
| IT-AUTO-020 | 正常系シナリオ | junit | 対象が 2 フレーム続けて写ると、対象フォルダに `SNAP_…jpg` が 1 枚保存され、`onCaptureResult(trigger=auto, label)` が 1 回、状態が `loading → watching → waiting → saving → waiting` の順に届く（発火した時点で解析側が waiting を送り、続けてビューが saving を送る。UT-FA-004・UT-SCV-042）。処理記録は作られない |
| IT-AUTO-021 | 状態遷移 | junit | 1 フレームだけ対象が写る、または 1 フレーム空いて写る場合は撮影されない。2 フレーム連続で初めて撮影される |
| IT-AUTO-022 | 設定値差異 | junit | 対象外のラベル（高スコアでも）・しきい値未満の対象では撮影されない。`threshold` を変えると境界が変わる。対象に別の対象外が高スコアで混ざっても、対象があれば撮影され `label` は対象のもの |
| IT-AUTO-023 | 冪等性 | junit | 対象が写り続ける間は 2 枚目が撮られない。対象が 2 秒以上かつ 3 フレーム以上写らなくなった後に再び写ると、次の 1 枚が撮られる。途切れが 2 秒未満の間は再撮影されない |
| IT-AUTO-024 | 排他制御 | junit | 発火が決まった直後に手動撮影の保存が始まると、自動撮影は結果イベントを送らずに捨てて監視に戻り、手動の保存の完了後も対象が写っていれば自動で 1 枚撮る |
| IT-AUTO-025 | 排他制御 | junit | 自動撮影の保存中に手動の撮影要求（`takePhoto`）が来ると、手動側に `E_CAPTURE_FAILED` の結果が 1 回返り（`trigger=manual`）、ファイルは増えず、自動撮影の結果は影響を受けない |
| IT-AUTO-026 | 異常系・障害対応 | junit | 保存先の権限喪失・未設定で自動撮影の保存が失敗すると、`ok=false`・`trigger=auto` の結果が 1 回届き、ファイルは残らず、対象が写り続けても同じ失敗を繰り返さない（外れるのを待つ） |
| IT-AUTO-027 | 状態遷移 | junit | 実行中に対象ラベルまたはしきい値が変わると、連続数・待機の状態がリセットされ、新しい条件で判定される |
| IT-AUTO-028 | 状態遷移 | junit | `autoCapture=false`・`active=false`・ビューの破棄のたびに、解析が止まり、モデルが解析スレッドで閉じられ、止めた後に遅れて届く通知が無視される。`off` はオフ・停止で届き、破棄時には届かない |
| IT-AUTO-029 | 外部サービス障害 | junit | カメラ用モデルの読み込みが失敗すると、`error`（`MODEL_INVALID`）が 1 回届き、以後のフレームは処理されず、手動撮影は引き続き保存できる |
| IT-AUTO-030 | 複数機能連携 | junit | 自動撮影で保存した写真を、次の一括処理が未処理として分類・送信し、記録が作られる。その次の一括処理では送信済みとして除かれる |
| IT-AUTO-031 | 排他制御 | junit | 一括処理の実行中（対象一覧の確定後）に自動撮影が保存されても、その実行の対象・件数は変わらず、写真は次回の対象になる |
| IT-AUTO-032 | 排他制御 | junit | 自動撮影の保存中（0 バイト）に一括処理が始まると、そのファイルは対象外で、保存完了後の次回に処理される |
| IT-AUTO-033 | データ形式整合性 | android-instrumented | 実モデルの `getModelLabels` が、クラス ID の順で `person`・`bus` を含む一覧を返し、保存済みのラベルがその一覧に対して除外・並べ替えされる |
| IT-AUTO-034 | 正常系シナリオ | android-instrumented | 実 `YoloDetector` に `bus.jpg` を連続フレームとして流し、対象 `bus` で 1 回だけ発火し、`label=bus` で実フォルダに有効な JPEG が保存され、結果イベントが 1 回届く |
| IT-AUTO-035 | 設定値差異 | android-instrumented | 対象外の画像（`person.jpg` で対象 `bus`、`empty.jpg`）では発火しない。しきい値を十分高くすると `bus.jpg` でも発火しない |
| IT-AUTO-036 | 冪等性 | android-instrumented | `bus.jpg` を流し続けても 1 枚だけで、`empty.jpg` を 2 秒以上・3 フレーム以上流してから `bus.jpg` に戻すと 2 枚目が保存される（実モデルでの再武装） |
| IT-AUTO-037 | 状態遷移 | android-instrumented | 実 CameraX（仮想カメラ）で `autoCapture` をオン・オフしても、プレビューは再バインドされず `onCameraReadyChange` はやり直されない。オンで `loading → watching`（フレームが来る）、オフで `off` が届き、アプリが異常終了しない |
| IT-AUTO-038 | 状態遷移 | android-instrumented | 実 CameraX で `active=false` にすると解析が止まりモデルが解放され（`off`）、`active=true` に戻すと再び `loading → watching` になる。ビューの破棄で異常終了しない |
| IT-AUTO-039 | 排他制御 | android-instrumented | 実 CameraX で自動撮影がオンの間も、手動の `takePhoto` が保存され、結果は `trigger=manual` で 1 回届く |
| IT-AUTO-040 | 複数機能連携 | android-instrumented | 自動撮影で保存した写真を、実 WorkManager・実モデルの一括処理が分類・送信（S3 はフェイク）し、記録の `document_id` が保存したファイルのものになる。次の実行では再送されない |
| IT-AUTO-041 | 排他制御 | android-instrumented | 実一括処理（`p300`）の実行中に、自動撮影（実モデル、別インスタンス）を動かしても落ちず、一括処理は対象 300 件のまま完了し、自動撮影の写真は次の実行で処理される |
| IT-AUTO-042 | 状態遷移 | manual | ラベル選択画面で絞り込みに入力し、キーボードを戻るで閉じた後でも、「決定」が 1 回目のタップで効く |
| IT-AUTO-043 | 性能劣化の兆候 | manual | 実機・しきい値 0.50 で、実物の対象を写すと撮影され、写し続けても 1 枚で、外して再び写すと次の 1 枚が撮れる。プレビューが固まらず、連続で動かしても異常な発熱がない |

---

## IT-AUTO-001 初期読み込みと表示

- **ID**: IT-AUTO-001
- **観点**: 画面-API連携
- **実行手段**: jest
- **理由**: -

### 概要
カメラタブを開いたとき、モデルのラベル一覧と保存済みの設定が読まれ、スイッチ・対象ラベルの表示につながる。
### 前提条件
- 権限あり、フォルダ設定済み。`getModelLabels` がテスト用の一覧、`getAutoCaptureSettings` が `{ enabled: true, labels: ['person', 'dog'] }` で解決する。
### 入力
- カメラタブを開く。
### 手順
1. `RootTabs` を描画し、カメラタブを開く。
2. 読み込みが終わるまで待つ。
3. スイッチ・対象ラベル・ビューの props を確認する。
### 期待結果
- `getModelLabels` と `getAutoCaptureSettings` がそれぞれ 1 回呼ばれる。
- スイッチがオンで、「対象: person, dog」がモデルの順で表示される。
- `SnapCameraView` の `autoCapture=true`、`targetLabels` が `['person', 'dog']`。
- 読み込み中にオンの表示が一瞬出て消える、といった点滅がない（読込前はオフ表示で押せない）。

## IT-AUTO-002 スイッチの無効条件

- **ID**: IT-AUTO-002
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要
オンにできない条件では、スイッチが押せず、理由が分かる。
### 前提条件
- 次の 3 通り: (a) フォルダ未設定、(b) 対象ラベル 0 件、(c) `getModelLabels` が未解決（読み込み前）。
### 入力
- 各条件でカメラタブを開き、スイッチを押す。
### 手順
1. (a)(b)(c) の順に環境を作ってカメラタブを開く。
2. スイッチの状態を確認し、押す。
3. (c) は `getModelLabels` を解決してから、再度確認する。
### 期待結果
- (a)(b)(c) ともスイッチは押せず（オフ表示）、押しても `saveAutoCaptureSettings` は呼ばれない。
- (b) では MSG-027 が出る。(a) ではフォルダ未設定の案内（MSG-002）が出る。
- (c) は解決後に押せる（(a)(b) の条件がなければ）。

## IT-AUTO-003 オンにする操作と props

- **ID**: IT-AUTO-003
- **観点**: 画面-API連携
- **実行手段**: jest
- **理由**: -

### 概要
スイッチの操作が、表示・保存の呼び出し・ビューの props にそろって反映される。
### 前提条件
- フォルダ設定済み。`getAutoCaptureSettings` が `{ enabled: false, labels: ['person', 'dog'] }`。`saveAutoCaptureSettings` は保留でき、解決時に入力をそのまま返す。しきい値 0.6。
### 入力
- スイッチをオンにする。
### 手順
1. カメラタブを開き、読み込みを待つ。
2. スイッチをオンにし、保存を解決する前の状態を確認する。
3. 保存を解決する。
### 期待結果
- 手順 2: 表示がすぐオンになり、`saveAutoCaptureSettings` が `{ enabled: true, labels: ['person', 'dog'] }` で 1 回呼ばれる。ビューの `autoCapture=true`、`targetLabels`、`threshold=0.6`。
- 手順 3: 表示が変わらない。MSG-028 は出ない。

## IT-AUTO-004 保存失敗の巻き戻し

- **ID**: IT-AUTO-004
- **観点**: 外部サービス障害
- **実行手段**: jest
- **理由**: -

### 概要
保存に失敗したら、画面と props が直前の保存値に戻り、エラーが分かる。
### 前提条件
- IT-AUTO-003 の前提。`saveAutoCaptureSettings` が reject する。
### 入力
- スイッチをオンにする。
### 手順
1. スイッチをオンにする。
2. 失敗が反映されるまで待つ。
### 期待結果
- スイッチがオフに戻り、ビューの `autoCapture=false` に戻る。
- MSG-028 がエラーとして表示される。
- 画面が壊れず、再度押せる。

## IT-AUTO-005 ラベルの選択と決定・キャンセル

- **ID**: IT-AUTO-005
- **観点**: 画面-API連携
- **実行手段**: jest
- **理由**: -

### 概要
`LabelPicker` の結果が、モデルの順で保存され、表示とビューに反映される。キャンセルでは何も変わらない。
### 前提条件
- フォルダ設定済み。設定は `{ enabled: true, labels: ['person'] }`。
### 入力
- 「対象を選ぶ」を押し、`dog` と `bus` を追加（選択順は `dog`、`bus`）して「決定」。別の回では選んだ後に「キャンセル」と戻る操作。
### 手順
1. 「対象を選ぶ」を押して一覧を開く。絞り込みに `d` を入力し、結果を確認して消す。
2. `dog`、`bus` の順にチェックして「決定」を押す。
3. 別の回で、チェックを変えて「キャンセル」を押す。さらに別の回で戻る操作を行う。
### 期待結果
- 手順 1: 絞り込みは大文字小文字を区別しない部分一致で、選んだ件数が表示される。
- 手順 2: `saveAutoCaptureSettings` が `labels: ['person', 'bus', 'dog']`（モデルの順）で 1 回呼ばれ、表示は「対象: person, bus, dog」。ビューの `targetLabels` も同じ。
- 手順 3: `saveAutoCaptureSettings` は呼ばれず、表示と props は変わらない。

## IT-AUTO-006 対象を 0 件にしたときの自動オフ

- **ID**: IT-AUTO-006
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要
対象ラベルがなくなると、自動撮影も止まる。
### 前提条件
- 設定は `{ enabled: true, labels: ['person'] }`。
### 入力
- 一覧で `person` を外して「決定」。
### 手順
1. 「対象を選ぶ」から全て外して「決定」を押す。
### 期待結果
- `saveAutoCaptureSettings` が `{ enabled: false, labels: [] }` で呼ばれる。
- スイッチがオフで押せず、MSG-027 が出る。ビューの `autoCapture=false`、`targetLabels` が空。

## IT-AUTO-007 保存の順序

- **ID**: IT-AUTO-007
- **観点**: 排他制御
- **実行手段**: jest
- **理由**: -

### 概要
続けた操作の保存が、順序どおりに 1 件ずつ行われ、結果が入れ替わらない。
### 前提条件
- `saveAutoCaptureSettings` が呼び出しごとに保留でき、テストから好きな順で解決できる。
### 入力
- スイッチをオン → 直後にオフ → 対象を変更して決定、と続けて操作する。
### 手順
1. 3 つの操作を、保存の完了を待たずに続けて行う。
2. 呼び出しの数と順序を確認する。
3. 1 件目を解決する → 2 件目 → 3 件目の順に解決し、そのたびに表示を確認する。別の回では 1 件目だけ失敗させる。
### 期待結果
- 手順 2: 2 件目の呼び出しは 1 件目の完了後、3 件目は 2 件目の完了後に行われる（同時に 2 件以上保留されない）。
- 手順 3: 最終的な表示は最後の操作の内容。途中の完了が最終表示を古い値に戻さない。1 件目が失敗しても、後続の操作の結果が表示に残る（巻き戻しの対象は直前の保存値）。

## IT-AUTO-008 読み込みと保存の競合

- **ID**: IT-AUTO-008
- **観点**: 排他制御
- **実行手段**: jest
- **理由**: -

### 概要
遅れて返った読み込みの結果で、画面で行った操作を消さない。ラベル選択画面を開いている間に保存値が変わっても、選択は消えない。
### 前提条件
- `getAutoCaptureSettings` が保留でき、解決を遅らせられる。
### 入力
- 読み込み中にスイッチ・選択を操作し、その後に読み込みを解決する。別の回では、一覧を開いている間に保存値を変える。
### 手順
1. カメラタブを開き、`getModelLabels` だけ先に解決する。読み込みが終わる前に、操作できる範囲で操作する（操作できない場合は、一度解決した後の再読込で行う）。
2. `getAutoCaptureSettings` を古い値で解決する。
3. 別の回で、一覧を開いて選択した後、タブの再フォーカスなどで保存値が再読込されるようにする。
### 期待結果
- 手順 2: 画面の表示が、保存済みの新しい値のまま（古い値で上書きされない）。
- 手順 3: 一覧の選択が消えない。「決定」で選択どおりに保存される。

## IT-AUTO-009 しきい値の反映

- **ID**: IT-AUTO-009
- **観点**: 設定値差異
- **実行手段**: jest
- **理由**: -

### 概要
自動撮影のしきい値は設定画面の値を使う（新しい値を持たない）。
### 前提条件
- `getSettings` が `threshold: 0.7`、別の回は `threshold` なし（未保存）。
### 入力
- カメラタブを開く。設定タブでしきい値を変えてカメラタブへ戻る。
### 手順
1. カメラタブを開き、ビューの `threshold` を確認する。
2. しきい値を 0.3 に変えた状態で（モックの `getSettings` を切り替え）、ホーム → カメラへ戻り、確認する。
### 期待結果
- 手順 1: `threshold` が 0.7、未保存のときは 0.5。
- 手順 2: `threshold` が 0.3。

## IT-AUTO-010 状態の表示

- **ID**: IT-AUTO-010
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要
`onAutoCaptureStatus` の状態が、文言に正しく対応する。
### 前提条件
- 自動撮影オン、対象ラベルあり、フォルダ設定済み。
### 入力
- `onAutoCaptureStatus` に `loading` / `watching` / `saving` / `waiting` / `error`（`errorCode: 'MODEL_INVALID'`）/ `off` を順に発火する。
### 手順
1. 状態ごとに発火して、状態表示を確認する。
2. 自動撮影をオフにして表示を確認する。
### 期待結果
- MSG-026 / MSG-024 / MSG-029 / MSG-025 / MSG-012 がそれぞれ出る。
- `off`、およびスイッチがオフのときは、状態表示が出ない。

## IT-AUTO-011 自動撮影の保存中の撮影ボタン

- **ID**: IT-AUTO-011
- **観点**: 排他制御
- **実行手段**: jest
- **理由**: -

### 概要
同時に保存できるのは 1 枚だけのため、自動撮影の保存中は手動の撮影ボタンを押せない。
### 前提条件
- 自動撮影オン。準備完了を発火済みで、撮影ボタンが有効。
### 入力
- `onAutoCaptureStatus({ state: 'saving' })` → `waiting` を発火する。
### 手順
1. `saving` を発火して撮影ボタンを確認し、押す。
2. `waiting` を発火して確認する。
### 期待結果
- 手順 1: 撮影ボタンが無効で、押しても `takePhoto` が呼ばれない。
- 手順 2: 有効に戻り、押すと `takePhoto` が 1 回呼ばれる。

## IT-AUTO-012 自動撮影の成功結果

- **ID**: IT-AUTO-012
- **観点**: 画面-API連携
- **実行手段**: jest
- **理由**: -

### 概要
自動撮影の成功が MSG-023 になり、手動撮影の状態に干渉しない。
### 前提条件
- 自動撮影オン。準備完了を発火済み。
### 入力
- `onCaptureResult({ ok: true, fileName: 'SNAP_20261220_103015.jpg', trigger: 'auto', label: 'person' })`。別の回では、手動の撮影ボタンを押して保存中の間に発火する。
### 手順
1. 結果を発火して表示を確認する。
2. 別の回: 撮影ボタンを押し、結果を送らないまま自動の結果を発火して、ボタンの状態を確認する。
### 期待結果
- 手順 1: 「自動で撮影しました（person）: SNAP_20261220_103015.jpg」が表示され、数秒で消える。
- 手順 2: ボタンは「保存しています…」のまま（自動の結果で解除されない）。手動の結果が届くと戻る。

## IT-AUTO-013 自動撮影の失敗結果

- **ID**: IT-AUTO-013
- **観点**: バリデーションエラー伝播
- **実行手段**: jest
- **理由**: -

### 概要
自動撮影の失敗も、手動と同じ対応でエラー表示になる。
### 前提条件
- 自動撮影オン。
### 入力
- `onCaptureResult({ ok: false, errorCode, trigger: 'auto', label: 'dog' })`（`E_FOLDER_NOT_SET` / `FOLDER_PERMISSION_LOST` / `E_CAPTURE_FAILED` / 未知のコード）。
### 手順
1. コードごとに発火して表示を確認する。
### 期待結果
- MSG-002 / MSG-011 / MSG-021 / MSG-099 がそれぞれエラーとして出る。成功の文言は出ない。
- 手動撮影の保存中の状態は変わらない。

## IT-AUTO-014 設定・ラベル一覧の読込失敗

- **ID**: IT-AUTO-014
- **観点**: 外部サービス障害
- **実行手段**: jest
- **理由**: -

### 概要
自動撮影の設定が読めなくても、カメラ画面と手動撮影は使える。
### 前提条件
- `getModelLabels` が reject、または `getAutoCaptureSettings` が reject（別々の回）。
### 入力
- カメラタブを開く。
### 手順
1. 各条件でカメラタブを開き、読み込みの失敗が反映されるまで待つ。
2. スイッチを押し、準備完了を発火して撮影ボタンを押す。
### 期待結果
- 例外なく描画され、読込中のまま固まらない。スイッチは押せず、ビューの `autoCapture=false`。
- 撮影ボタンは有効で、押すと `takePhoto` が呼ばれる。

## IT-AUTO-015 タブ移動・バックグラウンドでの停止と復帰

- **ID**: IT-AUTO-015
- **観点**: 状態遷移
- **実行手段**: jest
- **理由**: -

### 概要
画面を離れると自動撮影も止まり、戻ると設定が読み直されて再開する。
### 前提条件
- 自動撮影オン、対象 `person`。
### 入力
- ホームへ移って戻る。`AppState` を background → active にする。
### 手順
1. カメラタブでビューの props を確認する。
2. ホームタブへ移り、確認する。
3. カメラタブへ戻り、確認する。`getAutoCaptureSettings` の呼び出し数を数える。
4. `AppState` を background にして確認し、active に戻して確認する。
### 期待結果
- 手順 2・4（background）: `active=false`（画面が残っていない場合はビューが存在しない）。
- 手順 3・4（active）: `active=true`、`autoCapture=true`、`targetLabels=['person']`。手順 3 で設定が読み直される（呼び出し数が増える）。
- 権限の再要求は行われない。

## IT-AUTO-016 一括処理・設定への非干渉

- **ID**: IT-AUTO-016
- **観点**: 複数機能連携
- **実行手段**: jest
- **理由**: -

### 概要
自動撮影の操作と結果表示は、一括処理の進捗・設定に触れない。
### 前提条件
- ホームで一括処理が RUNNING（3 / 10）。自動撮影オン。
### 入力
- カメラタブで自動撮影の結果を発火し、その間に進捗 5 / 10 を流す。
### 手順
1. ホームで一括処理を開始し、進捗 3 / 10 を流す。
2. カメラタブへ移り、スイッチ操作・対象の変更・自動撮影の結果の発火を行う。
3. 進捗 5 / 10 を流してホームへ戻る。
### 期待結果
- `startBatch` / `cancelBatch` / `saveSettings` / `pickTargetFolder` が一度も呼ばれない（`saveAutoCaptureSettings` は呼ばれる）。
- ホームは「写真を分類しています（5 / 10）」で「処理中です」のまま。巻き戻りや重複がない。

## IT-AUTO-017 設定の保存と再読込

- **ID**: IT-AUTO-017
- **観点**: 画面-API連携
- **実行手段**: junit
- **理由**: -

### 概要
`SnapSortModule` → `SettingsRepository` → DataStore の通しで、保存した設定が再読込でも残る。
### 前提条件
- `IntegrationEnv`（DataStore は一時ファイル）。モデルのラベル一覧はテスト用の短い一覧。
### 入力
- `saveAutoCaptureSettings({ enabled: true, labels: ['dog', 'person'] })`。
### 手順
1. 保存を呼び、返り値を確認する。
2. 同じ DataStore ファイルから、新しいリポジトリとモジュールのインスタンスを作る。
3. `getAutoCaptureSettings` を呼ぶ。
### 期待結果
- 手順 1: 返り値は `{ enabled: true, labels: ['person', 'dog'] }`（モデルの順。保存した値）。
- 手順 3: 同じ値で返る。`auto_capture_enabled`・`auto_capture_labels` 以外の設定（フォルダ・S3・しきい値）が変わらない。

## IT-AUTO-018 モデルにないラベルの除外と既定値

- **ID**: IT-AUTO-018
- **観点**: 参照整合性
- **実行手段**: junit
- **理由**: -

### 概要
保存済みのラベルがモデルにないとき（モデルの差し替え後）は、無視されて落ちない。
### 前提条件
- (a) 何も保存していない DataStore。(b) `auto_capture_labels = { 'dog', 'person', 'unicorn' }` を直接入れた DataStore。(c) 保存の入力に `unicorn` を含める。
### 入力
- `getAutoCaptureSettings`、`saveAutoCaptureSettings`。
### 手順
1. (a) で `getAutoCaptureSettings` を呼ぶ。
2. (b) で `getAutoCaptureSettings` を呼ぶ。
3. (c) で `saveAutoCaptureSettings({ enabled: true, labels: ['unicorn', 'cat'] })` を呼び、その後 DataStore の内容を確認する。
### 期待結果
- (a) `{ enabled: false, labels: [] }`。
- (b) `labels` が `['person', 'dog']`（モデルの順、`unicorn` なし）で、例外にならない。
- (c) 返り値の `labels` は `['cat']`。DataStore にも `unicorn` が残らない。

## IT-AUTO-019 ラベル一覧とモデルの順

- **ID**: IT-AUTO-019
- **観点**: データ形式整合性
- **実行手段**: junit
- **理由**: -

### 概要
`getModelLabels` の順序と、`getAutoCaptureSettings` / `saveAutoCaptureSettings` の並びが一致する。
### 前提条件
- モデルのラベル一覧がテスト用の一覧（クラス ID の順）。
### 入力
- `getModelLabels` と、順不同のラベルでの保存・読込。
### 手順
1. `getModelLabels` を呼ぶ。
2. 逆順のラベルで保存し、読込する。
### 期待結果
- 手順 1: クラス ID の順の一覧（空・重複がない）。
- 手順 2: 保存の返り値も読込も、手順 1 の順に並ぶ。

## IT-AUTO-020 発火から保存・イベントまでの通し

- **ID**: IT-AUTO-020
- **観点**: 正常系シナリオ
- **実行手段**: junit
- **理由**: -

### 概要
`SnapCameraView` → `FrameAnalyzer` → `TargetMatcher` → `AutoCaptureTrigger` → `PhotoCapturer` → 実 `SafFolderAccess` が、対象の登場 1 回で 1 枚を保存し、イベントを正しい順で返す。
### 前提条件
- テスト用プロバイダの空フォルダが保存先（書き込み権限あり）。`autoCapture=true`、`targetLabels=['bus']`、`threshold=0.5`、`active=true`。検出の台本は「`bus` 0.9 のフレームが連続」。時計は固定。
### 入力
- フレームを台本どおりに流す。
### 手順
1. ビューを表示し、`autoCapture` を有効にして最初のフレームを流す。
2. 台本のフレームを順に流し、保存の完了を待つ。
3. 受け取ったイベントの列、フォルダ、`photo_record`・`batch_run` を調べる。
### 期待結果
- 状態イベントが `loading` → `watching` → `waiting` → `saving` → `waiting` の順（同じ状態は連続して届かない。発火時の waiting は解析側が送り、すぐ後にビューが saving を送る。UT-FA-004・UT-SCV-042）。
- `onCaptureResult` が 1 回、`ok=true`、`trigger=auto`、`label=bus`、`fileName` が `SNAP_yyyyMMdd_HHmmss.jpg`。
- フォルダ直下に同名のファイルが 1 つだけあり、内容が書いた JPEG と一致する。`photo_record`・`batch_run` は 0 件。

## IT-AUTO-021 2 フレーム連続の条件

- **ID**: IT-AUTO-021
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要
一瞬だけの検出（誤検出）では撮影しない。
### 前提条件
- IT-AUTO-020 の環境。
### 入力
- 台本 (a) `bus` 1 フレーム → なし 1 フレーム → `bus` 1 フレーム → なし。(b) `bus` を 2 フレーム連続。
### 手順
1. 台本 (a) を流し、一定時間待ってイベントとフォルダを確認する。
2. 環境を作り直して台本 (b) を流す。
### 期待結果
- (a) 結果イベントは届かず、ファイルは作られない。状態は `watching` のまま。
- (b) 2 フレーム目で撮影が始まり、ファイルが 1 つ作られる。

## IT-AUTO-022 対象・しきい値の判定

- **ID**: IT-AUTO-022
- **観点**: 設定値差異
- **実行手段**: junit
- **理由**: -

### 概要
`targetLabels`・`threshold` の props が、実際の発火の判定に使われる。
### 前提条件
- IT-AUTO-020 の環境。`targetLabels=['bus']`。
### 入力
- (a) 対象外 `person` 0.95 を連続。(b) `bus` 0.3 を連続（`threshold=0.5`）。(c) `bus` 0.3 を連続（`threshold=0.2`）。(d) `person` 0.95 と `bus` 0.6 が同じフレームに連続。
### 手順
1. 条件ごとに環境を作り直し、フレームを流して、結果イベントとファイルを確認する。
### 期待結果
- (a)(b) 撮影されない。(c) 撮影される。
- (d) 撮影され、`label=bus`（対象外の方がスコアが高くても対象を拾う）。

## IT-AUTO-023 連写しないことと再武装

- **ID**: IT-AUTO-023
- **観点**: 冪等性
- **実行手段**: junit
- **理由**: -

### 概要
1 回の登場につき 1 枚。外れて再び写ると次の 1 枚。
### 前提条件
- IT-AUTO-020 の環境。フレームは 100 ms 間隔の時刻で与える。
### 入力
- 台本: `bus` を 30 フレーム → 不在を (a) 1.0 秒（10 フレーム）、再び `bus` 数フレーム → 不在を 2.5 秒 → `bus` 数フレーム。
### 手順
1. 台本を流し、保存の完了ごとにファイルの数とイベントを確認する。
### 期待結果
- 最初の 30 フレームで撮影は 1 枚だけ（以降 `waiting`）。
- (a) 不在が 2 秒未満のうちに `bus` が戻っても 2 枚目は撮られない。
- 2 秒以上かつ 3 フレーム以上の不在の後に `bus` が 2 フレーム続くと、2 枚目が撮られる。フォルダには計 2 枚、結果イベントは計 2 回。

## IT-AUTO-024 手動撮影の保存中に発火した場合

- **ID**: IT-AUTO-024
- **観点**: 排他制御
- **実行手段**: junit
- **理由**: -

### 概要
撮影できなかった発火は、結果イベントを送らずに捨て、監視へ戻る。保存が終わって対象がまだ写っていれば、もう一度撮る。
### 前提条件
- IT-AUTO-020 の環境。手動撮影の書き込みが待機できる（テストから完了を制御）。
### 入力
- 手動の `takePhoto` で保存を始め、書き込み待ちの間に台本の `bus` を連続で流す。
### 手順
1. `takePhoto` を呼び、書き込み待ちにする。
2. `bus` のフレームを流し、一定時間待つ。
3. 手動の書き込みを完了させる。対象が写り続ける台本の続きを流す。
### 期待結果
- 手順 2: 自動撮影の結果イベント（`trigger=auto`）は届かず、フォルダに自動のファイルは作られない（保存中はフレームの解析自体も止まる）。
- 手順 3: 手動の結果が `trigger=manual` で 1 回届く。その後、自動撮影が 1 枚保存され、`trigger=auto` の結果が 1 回届く。

## IT-AUTO-025 自動撮影の保存中の手動撮影要求

- **ID**: IT-AUTO-025
- **観点**: 排他制御
- **実行手段**: junit
- **理由**: -

### 概要
同時に保存できるのは 1 枚だけ。後から来た手動の要求は失敗の結果を 1 回返し、自動撮影を壊さない。
### 前提条件
- IT-AUTO-020 の環境。自動撮影の書き込みが待機できる。
### 入力
- 自動撮影の保存中に `takePhoto` を呼ぶ。
### 手順
1. 台本で自動撮影を発火させ、書き込み待ちにする。
2. `takePhoto` を呼ぶ。
3. 自動撮影の書き込みを完了させる。
### 期待結果
- 手順 2: `trigger=manual`、`ok=false`、`errorCode=E_CAPTURE_FAILED` の結果がちょうど 1 回届き、ファイルは増えない。
- 手順 3: 自動撮影が `ok=true`、`trigger=auto` で 1 回完了し、ファイルは 1 つだけ。

## IT-AUTO-026 自動撮影の保存失敗

- **ID**: IT-AUTO-026
- **観点**: 異常系・障害対応
- **実行手段**: junit
- **理由**: -

### 概要
保存先の権限喪失・未設定でも、結果を返し、同じ失敗を繰り返さない。
### 前提条件
- IT-AUTO-020 の環境。(a) 永続権限なし、(b) 保存先が null、(c) 書き込みが失敗する。
### 入力
- `bus` を連続で流し続ける。
### 手順
1. (a)(b)(c) ごとに環境を作り、台本の `bus` を 60 フレーム流す。
2. 結果イベントとフォルダを確認する。
### 期待結果
- 結果イベントは 1 回、`ok=false`、`trigger=auto`、(a)`FOLDER_PERMISSION_LOST`、(b)`E_FOLDER_NOT_SET`、(c)`E_CAPTURE_FAILED`。
- 作りかけのファイルが残らない。対象が写り続けても結果イベントが増えない（状態は `waiting`）。

## IT-AUTO-027 対象・しきい値の変更でのリセット

- **ID**: IT-AUTO-027
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要
実行中に条件が変わったら、数えかけの連続数や待機の状態を引き継がない。
### 前提条件
- IT-AUTO-020 の環境。
### 入力
- (a) `bus` 1 フレームの後に `targetLabels` を `['bus', 'dog']` に変えて 1 フレーム。(b) 撮影後（`waiting`）に `targetLabels` を `['dog']` に変え、`dog` を連続で流す。
### 手順
1. (a)(b) を順に実行し、イベントとファイルを確認する。
### 期待結果
- (a) 変更前の 1 フレームは数えられず、変更後に 2 フレーム連続して初めて撮影される。
- (b) 待機の状態が解除され、新しい条件で `dog` が 2 フレーム続いたら撮影される。

## IT-AUTO-028 停止とモデルの解放

- **ID**: IT-AUTO-028
- **観点**: 状態遷移
- **実行手段**: junit
- **理由**: -

### 概要
オフ・カメラ停止・破棄のどれでも、解析が止まりモデルが閉じられ、遅れた通知で撮影されない。
### 前提条件
- IT-AUTO-020 の環境。フェイクの検出器が `close()` の呼び出しとスレッドを記録する。
### 入力
- (a) `autoCapture=false`。(b) `active=false`。(c) ビューの破棄。それぞれ、解析中・発火通知が `post` された直後にも行う。
### 手順
1. 対象が写っている状態で、(a)(b)(c) を別の回で行う。
2. 停止した後に残りのフレームと、発火の通知を処理させる。
3. `close()` の呼び出しとイベントを確認する。
### 期待結果
- `close()` が 1 回、解析スレッドで呼ばれる（メインスレッドではない）。
- 停止後に撮影・結果イベントが発生しない。(a)(b) は `off` が届き、(c) は状態イベントが届かない。
- (a) の後で再度オンにすると、モデルが新しく読み込まれて `loading → watching` になる。

## IT-AUTO-029 モデルの読み込み失敗

- **ID**: IT-AUTO-029
- **観点**: 外部サービス障害
- **実行手段**: junit
- **理由**: -

### 概要
モデルが読み込めなくても、アプリは落ちず、手動撮影は使える。
### 前提条件
- カメラ用モデルの生成口が `MODEL_INVALID` で失敗する。
### 入力
- `autoCapture=true` で、フレームを流す。その後、手動の `takePhoto`。
### 手順
1. ビューを表示し、フレームを複数流す。
2. 状態イベントを確認する。
3. `takePhoto` を呼ぶ。
### 期待結果
- `error`（`errorCode=MODEL_INVALID`）が 1 回届く。以降のフレームは処理されず、同じ状態が繰り返し届かない。
- 手動の撮影は `ok=true` で保存される。

## IT-AUTO-030 自動撮影の写真が次回の一括処理で処理される

- **ID**: IT-AUTO-030
- **観点**: 複数機能連携
- **実行手段**: junit
- **理由**: -

### 概要
自動撮影で保存した写真は、手動撮影と同じく次回の一括処理で未処理として分類・送信され、再送されない。
### 前提条件
- `IntegrationEnv` の `folders` を、テスト用プロバイダ上の実 `FolderScanner` に差し替える（IT-CAM-033 と同じ）。設定は完全。分類器は `bus` 0.92 を返し、S3 送信はフェイクで成功。
### 入力
- 自動撮影で 1 枚保存 → 一括処理を 2 回実行。
### 手順
1. IT-AUTO-020 の手順で自動撮影を 1 枚保存する。`photo_record` を調べる。
2. 一括処理を実行し、集計と記録を調べる。
3. もう一度一括処理を実行する。
### 期待結果
- 手順 1: `photo_record`・`batch_run` が 0 件。
- 手順 2: SUCCEEDED、対象 1・送信 1・失敗 0。`photo_record` が 1 件（UPLOADED）で、`document_id` が自動撮影したファイルのもの。フェイクの S3 に 1 件。
- 手順 3: 対象 0 で、S3 への送信が増えない。

## IT-AUTO-031 一括処理の実行中の自動撮影

- **ID**: IT-AUTO-031
- **観点**: 排他制御
- **実行手段**: junit
- **理由**: -

### 概要
一括処理の実行中に自動撮影が保存されても、その実行は影響を受けず、次回の対象になる。
### 前提条件
- IT-CAM-034 と同じ。一括処理が対象一覧を確定した後、1 枚目の処理中で止められる。フォルダに既存の写真が 2 枚。
### 入力
- 実行中に、自動撮影を発火させて保存する。
### 手順
1. 一括処理を開始し、1 枚目の処理中で止める。
2. 台本で自動撮影を発火させ、保存の完了を待つ。
3. 一括処理を再開して完了を待つ。もう一度実行する。
### 期待結果
- 手順 2: 自動撮影は待たされず `ok=true` で保存される。
- 手順 3: 最初の実行は対象 2 件のまま成功 2 件。2 回目は自動撮影の写真だけが対象 1 件で処理される。

## IT-AUTO-032 自動撮影の保存中に始まった一括処理

- **ID**: IT-AUTO-032
- **観点**: 排他制御
- **実行手段**: junit
- **理由**: -

### 概要
書き込み前の 0 バイトのファイルは、その一括処理の対象外で、完了後の次回に処理される。
### 前提条件
- 自動撮影の書き込みが待機中（0 バイトのファイルが存在）。フォルダに既存の写真が 1 枚。
### 入力
- 自動撮影の保存中に一括処理を実行し、その後に保存を完了させてもう一度実行する。
### 手順
1. 台本で自動撮影を発火させ、書き込み待ちにする。
2. 一括処理を実行する。
3. 自動撮影の保存を完了させる。
4. もう一度一括処理を実行する。
### 期待結果
- 手順 2: 対象 1 件（既存の写真のみ）。0 バイトのファイルの失敗の記録が作られない。
- 手順 4: 自動撮影した写真が対象 1 件として処理され、UPLOADED になる。

## IT-AUTO-033 実モデルのラベル一覧と設定の整合

- **ID**: IT-AUTO-033
- **観点**: データ形式整合性
- **実行手段**: android-instrumented
- **理由**: -

### 概要
同梱モデルの実際のラベル一覧に対して、`getModelLabels` と設定の除外・並べ替えが働く。
### 前提条件
- 実アプリの `SnapSortModule`・実 `ModelLoader`・実 DataStore。設定は初期状態。
### 入力
- `getModelLabels`、`saveAutoCaptureSettings({ enabled: true, labels: ['person', 'bus', 'not-a-label'] })`、`getAutoCaptureSettings`。
### 手順
1. `getModelLabels` を呼ぶ。
2. 保存と読込を呼ぶ。
### 期待結果
- 手順 1: 空でなく、重複がなく、`person` と `bus` を含む。クラス ID の順で、`person` が `bus` より前（実モデルの一覧での順を確認する）。
- 手順 2: `not-a-label` が除かれ、`person`・`bus` が手順 1 の順で返る。保存した値が再読込でも同じ。

## IT-AUTO-034 実モデルでの発火と保存

- **ID**: IT-AUTO-034
- **観点**: 正常系シナリオ
- **実行手段**: android-instrumented
- **理由**: -

### 概要
実 `YoloDetector` → `TargetMatcher` → `AutoCaptureTrigger` → 実 `PhotoCapturer` → 実フォルダが、実画像で通る。
### 前提条件
- 実 DocumentsUI で権限を取得した空フォルダが保存先。`targetLabels=['bus']`、しきい値は `bus.jpg` が検出されるより十分低い値。`FrameAnalyzer` に `bus.jpg` を正立した画像としてフレーム入力口から流す（時刻は差し替え可能）。
### 入力
- `bus.jpg` を 10 フレーム以上、連続で流す。
### 手順
1. 自動撮影を開始し、モデルの読み込み（`watching`）を待つ。
2. `bus.jpg` を流し続け、保存の完了を待つ。
3. さらに数秒分のフレームを流す。
4. shell で保存されたファイルを確認する。
### 期待結果
- 結果イベントがちょうど 1 回、`ok=true`、`trigger=auto`、`label=bus`。
- 実フォルダにそのファイルが 1 つだけあり、サイズが 0 でなく、先頭が JPEG（`FF D8`）。
- 手順 3 の後も増えない。

## IT-AUTO-035 実モデルでの非発火

- **ID**: IT-AUTO-035
- **観点**: 設定値差異
- **実行手段**: android-instrumented
- **理由**: -

### 概要
対象外・対象なし・高いしきい値では撮影しない（実モデルでの確認）。
### 前提条件
- IT-AUTO-034 の環境。
### 入力
- (a) `person.jpg`（`targetLabels=['bus']`）。(b) `empty.jpg`。(c) `bus.jpg` で、しきい値を実モデルの `bus` のスコアより十分高くする。
### 手順
1. 条件ごとに環境を作り直し、10 フレーム以上を流す。
2. 待機後、イベントとフォルダを確認する。
### 期待結果
- (a)(b)(c) いずれも結果イベントが届かず、ファイルが作られない。状態は `watching` のまま。
- (a) で `person.jpg` の検出が `bus` と取り違えられない。

## IT-AUTO-036 実モデルでの再武装

- **ID**: IT-AUTO-036
- **観点**: 冪等性
- **実行手段**: android-instrumented
- **理由**: -

### 概要
実モデルでも、1 回の登場につき 1 枚で、外れて戻ると次の 1 枚が撮れる。
### 前提条件
- IT-AUTO-034 の環境。フレームの時刻を 100 ms 間隔で与えられる。
### 入力
- `bus.jpg` を 20 フレーム → `empty.jpg` を 2.5 秒分（25 フレーム）→ `bus.jpg` を 20 フレーム。
### 手順
1. 台本を順に流し、`bus.jpg` の区間ごとにファイルの数を確認する。
### 期待結果
- 1 つ目の `bus.jpg` の区間で 1 枚。`empty.jpg` の区間でも増えない。
- 2 つ目の `bus.jpg` の区間で 2 枚目が保存される。計 2 枚、結果イベントは計 2 回、どちらも `label=bus`。

## IT-AUTO-037 実 CameraX での自動撮影のオン・オフ

- **ID**: IT-AUTO-037
- **観点**: 状態遷移
- **実行手段**: android-instrumented
- **理由**: -

### 概要
`ImageAnalysis` は常にバインドされており、オン・オフで再バインド（プレビューの途切れ・準備完了のやり直し）が起きない。実カメラのフレームが解析に届く。
### 前提条件
- IT-CAM-041 と同じ環境（仮想カメラ、権限付与済み、保存先は実フォルダ）。`targetLabels=['person']`、しきい値は既定。`onCameraReadyChange`・`onAutoCaptureStatus`・`onCaptureResult` の全イベントを順に記録する。
### 入力
- `active=true`、`autoCapture=false` で表示し、`ready=true` を待ってから `autoCapture=true`、その後 `false` にする。
### 手順
1. 表示して `ready=true` を待つ。
2. `autoCapture=true` にし、状態イベントを待つ（モデルの読み込みを含めて 30 秒）。
3. 数秒間そのままにする。
4. `autoCapture=false` にして、`off` が届くまで待つ。
5. 記録を確認し、アプリが生きていることを確認する。
### 期待結果
- 手順 2: `loading` → `watching` の順に届く（`error` にならない）。
- 手順 3: 仮想カメラの CG の部屋で対象が検出されないため、撮影は起きない（起きても `trigger=auto` のファイルとして正しく保存される）。解析のフレームが止まらず、プレビューが固まらない。
- 手順 4: `off` が届く。`onCameraReadyChange` はオン・オフの間で追加されず（再バインドなし）、`onCameraError` は届かない。

## IT-AUTO-038 実 CameraX での停止・復帰・破棄

- **ID**: IT-AUTO-038
- **観点**: 状態遷移
- **実行手段**: android-instrumented
- **理由**: -

### 概要
カメラを解放すると解析も止まってモデルが解放され、復帰で再開する。破棄しても落ちない。
### 前提条件
- IT-AUTO-037 の環境で `autoCapture=true`、`watching` まで届いている。
### 入力
- `active` を `false` → `true` に切り替え、最後にビューを破棄する。
### 手順
1. `active=false` にし、`ready=false` と `off` が届くまで待つ。
2. `active=true` に戻し、`ready=true` と `watching` が届くまで待つ。
3. ビューを破棄し、一定時間待つ。
### 期待結果
- 手順 1: `ready=false` と `off` が届く。
- 手順 2: `loading` → `watching` が再び届く（モデルが新しく読み込まれる）。
- 手順 3: 破棄の前後で新しい状態イベントが届かない。アプリが異常終了しない。

## IT-AUTO-039 実 CameraX で自動撮影オン中の手動撮影

- **ID**: IT-AUTO-039
- **観点**: 排他制御
- **実行手段**: android-instrumented
- **理由**: -

### 概要
自動撮影が動いている間も、実カメラの手動撮影が保存される。
### 前提条件
- IT-AUTO-037 の環境で `autoCapture=true`、`watching` まで届いている。
### 入力
- `takePhoto` を 1 回呼ぶ。
### 手順
1. `ready=true` と `watching` を確認する。
2. `takePhoto` を呼び、結果イベントを待つ。
3. shell で保存されたファイルを確認する。
### 期待結果
- 結果イベントが 1 回、`ok=true`、`trigger=manual`、`label=null`。
- 実フォルダに有効な JPEG（サイズ 0 でなく先頭 `FF D8`）が保存される。状態が `watching` に戻る、または解析が継続する。

## IT-AUTO-040 自動撮影の写真の実一括処理

- **ID**: IT-AUTO-040
- **観点**: 複数機能連携
- **実行手段**: android-instrumented
- **理由**: -

### 概要
自動撮影で保存した写真を、実 WorkManager・実 Room・実モデルの一括処理が拾って処理し、再送しない。
### 前提条件
- `BatchFlowEnv`（S3 送信はフェイク）。権限取得済みの実フォルダ（既存の写真なし）が保存先。
### 入力
- IT-AUTO-034 の手順で自動撮影を 1 枚保存 → 一括処理を 2 回開始。
### 手順
1. 自動撮影で保存する。この時点の `photo_record` を調べる。
2. 一括処理を開始し、終端状態まで待つ。
3. 記録とフェイクの S3 への送信内容を調べる。
4. もう一度一括処理を開始し、終端まで待つ。
### 期待結果
- 手順 1: `photo_record` は 0 件。
- 手順 3: SUCCEEDED、対象 1・送信 1。`photo_record.document_id` が自動撮影したファイルのもの。S3 に 1 件、分類ラベル `bus` で送信された。
- 手順 4: 対象 0 で、S3 への送信が増えない。

## IT-AUTO-041 実一括処理と自動撮影の同時実行

- **ID**: IT-AUTO-041
- **観点**: 排他制御
- **実行手段**: android-instrumented
- **理由**: -

### 概要
一括処理のモデルと自動撮影のモデルは別で、同時に動いても落ちず、お互いの結果を壊さない。
### 前提条件
- `p300`（300 枚）を一括処理の対象フォルダとする。自動撮影の保存先は別の空フォルダ、または `p300` と同じフォルダ（同じ場合は、実行中に増えたファイルが対象外になることも確認する）。
### 入力
- 一括処理の開始後、RUNNING を観測してから、自動撮影（実モデル、`bus.jpg` のフレーム）を開始する。
### 手順
1. 一括処理を開始し、RUNNING で進んでいることを観測する。
2. 自動撮影を開始し、`bus.jpg` を流して 1 枚保存させる。
3. 一括処理の終端状態まで待つ。
4. もう一度一括処理を開始して終端まで待つ（保存先が同じ場合）。
### 期待結果
- 手順 2: 自動撮影が `watching` になり、1 枚保存される（結果イベント 1 回）。アプリが異常終了しない。
- 手順 3: 一括処理が SUCCEEDED で、対象は 300 件のまま（実行中に増えたファイルを含まない）。進捗は巻き戻らない。
- 手順 4: 自動撮影の写真 1 件が処理され、SUCCEEDED。

## IT-AUTO-042 ラベル選択画面の「決定」とキーボード

- **ID**: IT-AUTO-042
- **観点**: 状態遷移
- **実行手段**: manual
- **理由**: ソフトウェアキーボードの表示・戻る操作は OS の入力操作で、自動環境での再現が不安定なため

### 概要
エミュレータで、絞り込みに入力したあとキーボードを戻るで閉じると、最初の「決定」のタップが効かないことがあった（`tasklist.md` の「気になる点」）。修正後・再発の有無を確認する。
### 前提条件
- debug APK。フォルダ設定済み。自動撮影のラベル一覧が読み込まれている。
### 入力
- 「対象を選ぶ」→ 絞り込みに入力 → 戻るでキーボードを閉じる → 1 件選ぶ → 「決定」。
### 手順
1. カメラタブで「対象を選ぶ」を押す。
2. 絞り込み欄に文字を入力し、キーボードが出た状態で端末の戻る操作を 1 回行う（キーボードが閉じる）。
3. 候補を 1 件選び、「決定」を 1 回だけタップする。
### 期待結果
- 1 回のタップで画面が閉じ、選んだ対象が「対象: …」に表示される。
- 再起動しても選んだ対象が残る。

## IT-AUTO-043 実機・しきい値 0.50 での自動撮影

- **ID**: IT-AUTO-043
- **観点**: 性能劣化の兆候
- **実行手段**: manual
- **理由**: 実物の被写体と実機の検出性能・発熱を、自動環境（CG のエミュレータ）では再現できないため

### 概要
詳細設計 U-05。しきい値 0.50 のままで、実物を写したときの検出と連写防止の値（2 フレーム・2 秒）が実用になるかを確認する。
### 前提条件
- 実機に debug APK、設定のしきい値は 0.50、保存先フォルダ設定済み。対象に身近な物体（例: `person`、`cup`）を選び、自動撮影をオンにする。
### 入力
- 対象を写す・写し続ける・外す・再び写す。対象外の物を写す。
### 手順
1. 対象を写し、撮影されるまでの時間と表示（MSG-023）を確認する。
2. 対象を写したまま 30 秒保つ。
3. 対象を外して 3 秒以上置き、再び写す。
4. 対象外の物だけを写す。
5. 5 分間オンのまま使い、プレビューの滑らかさと端末の発熱を確認する。
### 期待結果
- 手順 1: 数秒以内に 1 枚保存され、「自動で撮影しました（ラベル）: ファイル名」が出る。
- 手順 2: 撮影は 1 枚だけで、状態は「対象が外れるのを待つ」。
- 手順 3: 次の 1 枚が撮られる。手順 4: 撮影されない。
- 手順 5: プレビューが固まらず、異常な発熱がない。結果（検出の安定性、値の妥当性）は実行時のエビデンスに残し、必要なら詳細設計の値を見直す。

---

## 更新履歴

- 2026-12-20: 新規作成（IT-AUTO-001〜043。jest 16 件、junit 16 件、android-instrumented 9 件、manual 2 件）。
