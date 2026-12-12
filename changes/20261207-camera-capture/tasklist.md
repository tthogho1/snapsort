# タスクリスト: カメラ撮影（camera-capture）

作成日: 2026-12-07  
ステータス: 完了（フェーズ6）  
ブランチ: `feature/camera-capture`（`feature/settings-batch-upload` から分岐）

## 機能概要

アプリのカメラ画面（SCR-02）で背面カメラを使って撮影し、設定画面で選んだ対象フォルダに `SNAP_yyyyMMdd_HHmmss.jpg` として保存する。その場では分類・送信せず、次回の一括処理（F-02）で未処理の写真として分類・送信される（要件 F-03、Q-06）。

利用者との確認（2026-12-07）:
- 追加機能（フラッシュ・前面カメラ・ズーム・タップフォーカス）は入れない。設計どおり背面カメラと撮影ボタンだけ。
- 保存後の表示はメッセージだけ（MSG-020 とファイル名、数秒で消える）。サムネイルは出さない。

## 受け入れ条件

- カメラタブを開くと、2 秒以内に背面カメラのプレビューが表示される（非機能要件）。
- 撮影ボタンで撮影すると、2 秒以内に対象フォルダへ `SNAP_yyyyMMdd_HHmmss.jpg` が保存され、「保存しました（次回の処理で分類・送信します）: {ファイル名}」が表示される。同名があれば `_1`, `_2`… を付ける。
- 保存中は撮影ボタンを押せない。対象フォルダが未設定なら、案内（MSG-002）を出し、撮影ボタンを押せない。
- カメラの権限は、カメラ画面を開いたときに要求する。拒否された場合は説明（MSG-022）と OS の設定画面への導線を表示する。
- フォルダの権限が失われていれば `FOLDER_PERMISSION_LOST`、撮影・保存の失敗は `E_CAPTURE_FAILED`（作った空のファイルは消す）、カメラを使えなければ `E_CAMERA_UNAVAILABLE` を表示する。
- カメラは画面の表示中だけ動かし、別のタブやバックグラウンドに移ると解放する。
- 撮影では処理記録を作らない。撮影した写真は次回の一括処理で分類・送信される。
- 一括処理の実行中も撮影できる（推論とは競合しない）。

## タスク

### グループ1: 土台（並行実行可能）
- [x] T1: CameraX（core / camera2 / lifecycle / view）の依存を追加し、`AndroidManifest.xml` に `CAMERA` 権限と `android.hardware.camera.any`（required=false）を追加する
- [x] T2: `SafFolderAccess` に `createUniqueFile(treeUri, baseName, mime)`（同名なら `_1`, `_2`…）・`openOutputStream(uri)`・`delete(uri)` を追加する。書き込み権限の確認（`hasPersistedWritePermission`）も加える
- [x] T3: `messages.ts` に MSG-020（保存しました…: {fileName}）を追加する。撮影用のコード（`E_FOLDER_NOT_SET` など）の表示を確認する
- [x] T4: Codegen 仕様 `src/specs/SnapCameraViewNativeComponent.ts`（`active`、`onCaptureResult`、`onCameraError`、コマンド `takePhoto`）を作り、`package.json` の codegenConfig に含まれることを確認する

### グループ2: ネイティブ（T1, T2, T4 完了後）
- [x] T5: `CaptureFileNamer`（`SNAP_yyyyMMdd_HHmmss`、時計を注入）を作る
- [x] T6: `SnapCameraView`（Fabric ネイティブビュー）: `active` に応じて CameraX の Preview + ImageCapture をライフサイクルへバインド・解放する。`takePhoto` で、フォルダ確認 → `createUniqueFile` → `openOutputStream` → `takePicture`（専用 Executor）→ 結果イベント。失敗時は空のファイルを消す。ログには `captureId` を付ける
- [x] T7: `SnapCameraViewManager` を作り、`SnapSortPackage.createViewManagers` に登録する

### グループ3: 画面（T3, T4 完了後。T5〜T7 と並行可）
- [x] T8: `useCameraPermission` フック（確認・要求・拒否時の状態、OS 設定画面を開く `Linking.openSettings`）
- [x] T9: `CameraScreen.tsx` を実装する（プレビュー、撮影ボタン、保存中は無効、フォルダ未設定の案内、結果メッセージを数秒表示、権限拒否時の説明、タブの表示中だけ `active=true`、アプリがバックグラウンドなら `false`）
- [x] T10: 既存の jest モック（`react-native` のネイティブコンポーネント、`mockSnapSort`）にカメラ用のモックを足し、既存テストが通ることを確認する

### グループ4: 確認（T1〜T10 完了後）
- [x] T11: ビルド（debug / release）、tsc・eslint・ktlint、既存テスト（junit・jest）がすべて通ることを確認する
- [x] T12: エミュレータ（snapsort_api35 の仮想カメラ）で、プレビュー表示・撮影・保存・次回の一括処理で分類・送信されることを手で確認する

## フェーズ3 の結果（2026-12-07）

- tsc・eslint・ktlint はエラーなし。junit 664 件はすべて成功。リリースビルド成功。
- jest は 361 件中 4 件が失敗。準備中の画面を前提にした既存テストで、この機能による想定どおりの変化（UT-APP-004・005・007、結合の「Camera tab › shows the placeholder」）。フェーズ6 で仕様書から更新する。
- T12（エミュレータ、仮想カメラ）: フォルダ未設定の案内と撮影ボタンの無効、撮影 2 枚の保存（`SNAP_yyyyMMdd_HHmmss.jpg`、押してから約 1 秒）、次回の一括処理で 2 件とも分類・送信を確認。S3 の確認用アップロード（`snapsort/st-20261207/`）は削除済み。
- T12 で見つけて直したこと: 保存結果のメッセージ（Toast）が撮影ボタンに重なり、表示中の約 3 秒は次の撮影を押せなかった → メッセージをプレビューの上に表示する。
- 実装上の補足（フェーズ5 で設計書に反映する）: 撮影の処理を CameraX から切り離した `camera/PhotoCapturer`・`camera/CaptureFileNamer` を追加。`SafFolderAccess` に `hasPersistedWritePermission`・`createUniqueFile`・`openOutputStream`・`delete`。プレビューは `PreviewView` の COMPATIBLE（TextureView）。`uses-feature android.hardware.camera.any required=false`。Codegen の import は `react-native` の最上位から（RN 0.88 は深い import を拒否）。

## フェーズ4: コードレビュー（2026-12-07、4 観点並列、2 周で承認）

- 1 周目: 致命的 0・高 2・中 5・低 4。利用者の判断で中・低もすべて対応。
  - [高・性能] 撮影のたびにフォルダ全体を一覧していた → 希望の名前で直接作成し、プロバイダが別名にしたとき（同じ秒の撮影）だけ消して `_1`, `_2`… を試す（最大 100 回）。
  - [高・正確性] 想定外の例外で アプリが落ちる → `PhotoCapturer` がすべての失敗を `Failed` にする。`SnapCameraView` の起動処理にも保護を追加。
  - [中] 保存途中で画面が破棄されると空の SNAP ファイルが残る → ファイル作成を NonCancellable で行い、取消を含むすべての失敗で作ったファイルを消す。
  - [中] タブを離れて戻ると「保存しています…」のまま固まりうる → 撮影要求には必ず 1 回だけ結果を返す（処理中の要求は E_CAPTURE_FAILED）。JS は結果でだけ解除し、15 秒の保険を付ける。
  - [中] 撮影中のファイルを一括処理が拾う → `FolderScanner` が 0 バイトのファイルを対象外にする。
  - [中] 解放時に Executor を止めるが CameraX の結果が後から届く → 自然に終わる 1 スレッドの Executor にし、止めない。
  - [中・保守性] 権限の表示を `CameraPermissionPrompt` に分離。[低] `useForeground` を共通フック化、`SnapCameraView` の logger を注入式に、ファイルを作れないときは E_CAPTURE_FAILED、握りつぶしに理由コメント。[低] カメラの起動失敗後に「カメラを再起動」ボタン。
- 2 周目: 4 観点とも承認（致命的・高・中 0）。低 4 件のうち 3 件を対応（companion の位置、ストリームを閉じる処理を IO スレッドへ、カメラが自然に復帰したときに撮影ボタンを戻す）。
- 持ち越し（低）: 一括処理が書き込み中（ミリ秒単位）の JPEG を読む可能性。読めなければ失敗として記録され、次回の処理で再試行される。
- 修正後の確認: tsc・eslint・ktlint はエラーなし、junit 664 件成功、jest は準備中画面を前提にした 3 件が想定どおり失敗（フェーズ6 で更新）。リリースビルドでエミュレータの確認（撮影 2 枚 → 一括処理で 2 件送信）に成功。S3 の確認用アップロードは削除済み。

## フェーズ6: テスト（2026-12-10〜）

- 6-1 仕様書: 単体（camera-screen・camera-permission-prompt・use-camera-permission・use-foreground・capture-file-namer・photo-capturer・saf-folder-access・snap-camera-view、app・folder-scanner を更新）、結合（camera-capture-flow）、総合（camera-capture、app-launch-model-info・batch-classify-upload を更新）。
- jest: 465 件すべて成功。
- junit 1 周目: 749 件中 8 件失敗。
  - [実装バグ] UT-CAP-010・012、IT-CAM-028: 作成中に取り消すと空の SNAP ファイルが残る。`withContext(NonCancellable + Dispatchers.IO)` は呼び出し元が取り消されていると戻り値を捨てるため、`created` が設定されず削除されなかった。利用者の確認のうえ、ブロックの中で `created` に代入するよう `PhotoCapturer` を修正。
  - [テスト側] UT-SCV-007・008・009: `ProcessCameraProvider.getInstance` は companion のメソッドのため `mockkStatic` では捕まらない → `mockkObject(ProcessCameraProvider.Companion)` に修正。
- junit 2 周目: 51 件中 UT-CAP-012 が失敗。同じ原因で、取り消し後は削除失敗の WARN が出なかった → `removeEmpty` の WARN を NonCancellable ブロックの中へ移す。
- junit 3 周目: 749 件すべて成功。ktlint はテストコード 3 ファイルの書式（11 件）を `ktlint --format` で修正し、エラーなし。
- android-instrumented: IT-CAM-036〜044 の 9 件を作成し、すべて成功。instrumented 全 62 件も成功（回帰なし）。
- maestro: ST-CAM 13 件を作成、ST-BATCH-018 を更新、ST-LAUNCH-009 のフローを削除。
  - 1 周目: デバッグビルドの LogBox がタブバーを覆い 11 件が失敗（環境）→ バンドル済みのリリースビルド（デバッグ鍵で署名）で実行。ST-CAM-005 の YAML、Gboard の初回ダイアログをフロー側で修正。
  - 2 周目: 6 件成功。`shoot.yaml` の `${...}` と `{n}` の同居で 7 件が失敗 → 修正。
  - 3 周目: 004・006・008 が成功。011・013・016・017 は Maestro が応答せず中断（環境、未判定）。
  - [実装バグ] ST-CAM-005: カメラが開く前（エミュレータで約 5 秒）でも撮影ボタンが押せ、押下が E_CAMERA_UNAVAILABLE になった。基本設計 SCR-02「カメラが動いていないときは押せない」に反する。利用者の確認のうえ、`onCameraReadyChange({ ready })` を追加（CameraX の `cameraState` が OPEN で ready=true）し、画面は ready まで撮影ボタンを無効にする。基本設計（SCR-02・3-2）・詳細設計（1-6・2-4・6-1・6-5・7-2）を更新。
- 撮影ボタンの準備完了対応のテスト: jest 487 件、junit 763 件（UT-SCV-017〜030 を追加）、android-instrumented 64 件（IT-CAM-051・052 を追加）がすべて成功。
  - [実装バグ] IT-CAM-052: 再バインド直後に ready が true→false→true とチャタリング。`observe()` が直前の値（前回の OPEN）を同期的に渡すため → 監視開始時の値は使わないよう修正。詳細設計 1-6・6-5 に追記、UT-SCV-030 を追加。
- maestro 4 周目（準備完了対応後、1 ケースずつ実行）: 13/16 成功（ST-CAM-005・022 を含む。回帰確認 7 件も成功）。ST-CAM-017・011 は再実行で成功（011 の前回のハングはホスト側の停止が原因とみられる）。
  - ST-CAM-023「タブに戻った直後は撮影ボタンがグレー」は、エミュレータで 2 回目のカメラの起動が約 0.2 秒と速く、Maestro では観測できず失敗。利用者の確認のうえ、仕様を「戻ったあと 1 回押すと 1 枚だけ保存される」に改訂（戻った直後のグレーは IT-CAM-049・052 で担保）し、成功。
- フェーズ6 の結果: jest 487・junit 763・android-instrumented 64 件すべて成功。maestro は ST-CAM 15 件・関連 8 件（ST-BATCH-018 と回帰確認 7 件）すべて成功。manual 8 件（ST-CAM）と IT-CAM-045 は手作業の確認として残る。
- S3 の確認用アップロード（`st-cam-*`）は各周で削除済み。

## フェーズ5: ドキュメントの更新（2026-12-07、利用者の確認済み）

- 要件定義書: 変更なし（F-03・Q-06・性能・権限の要件を満たしている）。
- 基本設計書: 1-5（CameraX 1.6.0）、SCR-02（撮影ボタンを押せない条件、トーストはプレビューの上、カメラの再起動ボタン、権限の案内、結果は撮影 1 回につき 1 回、前面に戻ったときの再確認）、4-2 BAT-01 手順 2（0 バイトのファイルを除く）、7-2（撮影保存で一覧しない、保存中に一括処理が始まった場合）、7-3（`uses-feature` の `required=false`）。
- 詳細設計書: 1-6 シーケンス（PhotoCapturer、一覧なしの名前決め、取り消さない作成、失敗時の削除、結果は必ず 1 回、一括処理との同時実行）、2-1（`camera/`・`CameraEvents`・`useForeground`・`CameraPermissionPrompt`）、2-2・2-3 クラス図、2-4 クラス一覧、3-1（撮影用 Executor、IO スレッド）、3-4（削除してよい 2 つの場合）、4-4（`uses-feature`）、5-1（`MAX_NAME_ATTEMPTS`・`SAVING_TIMEOUT_MS`、0 バイト除外）、5-2（`E_CAPTURE_FAILED` の範囲）、5-3（MSG-020 は `capturedMessage`）、6-1（最上位からの import）、6-4・6-5（撮影の保存、権限、PreviewView、再起動、レイアウト）、7-2・7-3（カメラ画面、`CameraPermissionPrompt`、`useCameraPermission`、`useForeground`）、8（テストの割り当て）。

## 参照ドキュメント
- 要件定義: `docs/specs/requirements-definition.md`（F-03、Q-06、非機能要件の性能・権限）
- 基本設計: `docs/specs/basic-design.md`（AF-03、SCR-02、SnapCameraView の IF、FILE-02）
- 詳細設計: `docs/specs/detailed-design.md`（1-6 シーケンス、2 章クラス、5 章コード・メッセージ、6 章 Codegen 仕様、CameraX の Executor）
