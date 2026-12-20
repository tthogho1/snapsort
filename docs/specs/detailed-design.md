# snapsort 詳細設計書

- 作成日: 2026-12-05
- 版: 0.2（2026-12-20: O-05 自動撮影を追加。1-8 ほか）
- 入力資料: `docs/specs/requirements-definition.md`、`docs/specs/basic-design.md`（いずれも承認済み）
- 本書の構成: 1. 処理シーケンス／2. クラス設計（モジュール・ファイル構成を含む）／3. 実装方針（エラー処理・ログ・禁止事項）／4. ストレージ物理設計／5. 各種一覧（パラメータ・コード・メッセージ）／6. 外部インターフェース設計（ネイティブモジュール IF・AWS・SAF・CameraX・モデル）／7. 画面コンポーネント設計／8. テスト方針の概要

---

## 1. 処理シーケンス

### 1-1. 一括処理の開始と進捗通知（SCR-01 → `startBatch` → BAT-01）

```mermaid
sequenceDiagram
  participant UI as HomeScreen.tsx(useBatch)
  participant TM as SnapSortModule
  participant Sch as BatchScheduler
  participant WM as WorkManager
  participant DB as BatchRunDao
  participant W as BatchWorker

  Note over TM,DB: initialize() で observeLatest() の購読を始める
  UI->>TM: startBatch()
  TM->>Sch: enqueue()（Mutex で直列化）
  Sch->>WM: getWorkInfosForUniqueWork("snapsort-batch")
  alt 実行中（ENQUEUED / RUNNING）
    WM-->>Sch: 既存の WorkInfo
    Sch-->>TM: 既存の runId
  else 実行中でない
    Sch->>DB: insert(run_id, state=QUEUED)
    DB-->>TM: observeLatest() が新しい行を通知
    TM-->>UI: onBatchProgress(QUEUED)
    Sch->>WM: enqueueUniqueWork(KEEP, OneTimeWorkRequest&lt;BatchWorker&gt;)
    Sch-->>TM: 新しい runId
  end
  TM-->>UI: resolve(runId)
  WM->>W: doWork()
  W->>DB: insertIfAbsent → markRunning
  loop 1 枚処理するごと
    W->>DB: updateCounts
    DB-->>TM: observeLatest()
    TM-->>UI: onBatchProgress(BatchStatus)
    W->>WM: setProgress / 通知の更新
  end
  W->>DB: finish(SUCCEEDED / FAILED / CANCELLED, finished_at)
  DB-->>TM: observeLatest()
  TM-->>UI: onBatchProgress（最終状態）
```

- JS への進捗イベントは、実行記録の最新行（`BatchRunDao.observeLatest()`、Room の監視クエリ）から送る。`batch_run` への書き込み（作成・開始・件数・終了・起動時の後始末）はすべてイベントになる。
  - 中断では、WorkManager の状態が先に CANCELLED になり、実行記録の終了はその後（処理中の 1 枚が終わってから）に書かれる。WorkInfo の変化を元にすると最終状態が届かないため、実行記録を元にする。
  - `distinctUntilChanged` で同じ内容の再通知を省き、`conflate` で JS 側が遅いときは最新の状態だけを送る。1 件の送信に失敗しても、購読は続ける。
  - WorkManager の `setProgress` と通知は、フォアグラウンドサービスの表示のためだけに使う。
- 実行記録（QUEUED）は enqueue の前に作る。`getBatchStatus()` に、開始直後から現れるようにするため。ワーカーは記録がなければ作る（`insertIfAbsent`）。
- QUEUED のまま中断した実行は、ワーカーが動かないため、`BatchScheduler.cancel()` で CANCELLED にする。
- アプリの起動時に `BatchScheduler.reconcile()` を呼ぶ。WorkManager 側では終わっている（または存在しない）のに QUEUED / RUNNING のまま残った実行記録を、CANCELLED（WorkManager で取り消し済み）か FAILED（`E_UNEXPECTED`）で閉じる。あわせて、実行記録を新しい 50 件だけ残す。
- JS 側が後から画面を開いても、`getBatchStatus()` で現在の状態を取得できる。`useBatch` は購読してから `getBatchStatus()` を呼び、イベントを先に受けていればそちらを優先する。

### 1-2. BatchWorker.doWork（アクティビティ図）

```mermaid
flowchart TD
  S([doWork]) --> FG[setForeground: 通知「写真を分類しています」]
  FG --> R["batch_run: insertIfAbsent → markRunning<br/>（RUNNING。finished_at・error_code を消す）"]
  R --> Cfg{設定がそろっている?}
  Cfg -->|いいえ| F1[FAILED: SETTINGS_INCOMPLETE]
  Cfg -->|はい| Perm{"対象フォルダの永続権限あり?"}
  Perm -->|いいえ| F2[FAILED: FOLDER_PERMISSION_LOST]
  Perm -->|はい| Model[ModelLoader.load → YoloClassifier]
  Model -->|失敗| F3[FAILED: MODEL_INVALID]
  Model -->|成功| Scan[FolderScanner.scan: 直下の対象 MIME を列挙]
  Scan --> Filter["PhotoRecordDao で status=UPLOADED を除外<br/>（記録なし・PENDING・FAILED が対象）"]
  Filter --> Tot["total を確定し、件数を 0 から数える<br/>（再開した実行も同じ）。batch_run と進捗に反映"]
  Tot --> Loop{次の写真あり?}
  Loop -->|なし| OK[SUCCEEDED]
  Loop -->|あり| Stop{isStopped?}
  Stop -->|はい| Who{システムによる停止?}
  Who -->|"いいえ（利用者の中断）"| C[CANCELLED]
  Who -->|はい| Keep["RUNNING のまま残す<br/>（WorkManager が同じ ID で再実行）"]
  Stop -->|いいえ| P["PhotoProcessor.process<br/>（NonCancellable で最後まで）"]
  P --> Cnt["結果に応じて uploaded / failed / unknown を加算<br/>setProgress"]
  Cnt --> Loop
  F1 --> End
  F2 --> End
  F3 --> End
  OK --> End
  C --> End([classifier.close, batch_run を確定, Result.success])
  Keep --> End2([classifier.close, batch_run は確定しない])
```

- WorkManager の戻り値は、処理全体の失敗でも `Result.success()` とする。WorkManager の自動再実行はさせない。状態は `batch_run.state` で表す。
- `isStopped` は写真 1 枚の処理の前にだけ見る。処理中の 1 枚は `NonCancellable` で最後まで終えてから止める。件数の保存と実行記録の確定も `NonCancellable` で行う。
- **停止の理由**: `stopReason` が `STOP_REASON_CANCELLED_BY_APP`（`cancelBatch` による取り消し）なら利用者の中断として CANCELLED にする。それ以外（実行時間の上限、制約の変化、OS の都合）はシステムによる停止とみなし、実行記録を RUNNING のまま残す。WorkManager が同じ ID で再実行し、`markRunning` で開き直して、その回の件数を 0 から数え直す（送信済みの写真は対象から外れる）。
- 取り消しが最後の 1 枚の後に届いた場合（未処理が残っていない場合）は SUCCEEDED とする。
- Android 12 以上でバックグラウンドからフォアグラウンドサービスを開始できない場合（`setForeground` の `IllegalStateException`）は、通知なしで処理を続ける。
- 実装上、処理の本体は `BatchRunner`（WorkManager に依存しない。`FolderGateway`・`RunHost` を受け取る）に置き、`BatchWorker` は WorkManager との橋渡しだけを行う。

### 1-3. PhotoProcessor.process（写真 1 枚分）

```mermaid
sequenceDiagram
  participant W as BatchWorker
  participant P as PhotoProcessor
  participant Dao as PhotoRecordDao
  participant L as ImageLoader
  participant C as YoloClassifier
  participant K as S3KeyBuilder
  participant U as S3Uploader

  W->>P: process(file: ScannedFile, runId, ctx)
  P->>Dao: upsertPending(folderUri, documentId, メタ情報, runId)
  Dao-->>P: record
  alt record.label と s3Key が記録済み（前回は送信だけ失敗した）
    P->>P: 分類を省略し、記録済みのラベル・キーを再利用
    opt 記録済みのキーが現在の基本フォルダの下にない（基本フォルダを変更した）
      P->>K: build(basePrefix, label, capturedAt, originalName)
      P->>Dao: saveClassification(新しいキー)
    end
  else 未分類
    P->>L: load(documentUri)（縮小デコード + EXIF 回転）
    alt 読み込み失敗
      L-->>P: AppException(DECODE_ERROR)
      P->>Dao: markFailed(DECODE_ERROR)
      P-->>W: Outcome.Failed
    end
    L-->>P: LoadedImage(bitmap, capturedAt)
    P->>C: classify(bitmap, threshold)
    C-->>P: Classification(label, confidence)
    P->>P: bitmap.recycle()
    P->>K: build(basePrefix, label, capturedAt, originalName)
    K-->>P: s3Key
    P->>Dao: saveClassification(id, label, confidence, capturedAt, modelName, s3Key, now)
  end
  P->>U: upload(documentUri, s3Key, mimeType, size, metadata)
  alt 成功
    U-->>P: UploadResult.Success
    P->>Dao: markUploaded(id, attempts, now)
    P-->>W: Outcome.Uploaded(isUnknown)
  else 失敗（再試行後）
    U-->>P: UploadResult.Failure(code)
    P->>Dao: markFailed(code, attempt_count += 試行回数)
    P-->>W: Outcome.Failed
  end
```

- `confidence` には、ラベルが決まったときはその信頼度、`unknown` のときは全検出の最大スコア（検出がなければ 0）を入れる。`captured_at` も分類時に保存する。送信だけ失敗した写真を再送するとき、メタデータ（5-2 FILE-03）を初回と同じにするため。
- 再送では、記録済みのキーを使う（返信が失われた送信の再試行で、同じオブジェクトを上書きし重複させないため）。ただし、キーが現在の基本フォルダの下にない場合は、記録済みのラベル・撮影日時で現在の基本フォルダのキーを作り直して保存する。基本フォルダの誤りで失敗した写真を、設定を直したあとに送れるようにするため。
- `markUploaded` の `attempts` は、成功した試行を含む今回の試行回数。`attempt_count` は送信の通算試行回数なので、これを加算する。
- 想定外の例外（`AppException` 以外）は、その写真を `E_UNEXPECTED` で `FAILED` にして、処理全体は続ける。`CancellationException` は握りつぶさない。

### 1-4. S3Uploader.upload（再試行のアクティビティ図）

```mermaid
flowchart TD
  S([upload]) --> Net{ネットワーク接続あり?}
  Net -->|いいえ| NF[Failure: NETWORK_UNAVAILABLE]
  Net -->|はい| A[attempt = 1]
  A --> Cred[CognitoCredentialsProvider.resolve]
  Cred -->|失敗| CE{一時的なエラー?}
  CE -->|はい| Retry
  CE -->|いいえ| CF[Failure: CREDENTIALS_ERROR]
  Cred -->|成功| Open[ContentResolver で InputStream を開く]
  Open -->|見つからない| FNF[Failure: FILE_NOT_FOUND]
  Open --> Put["PutObject（ストリーム送信、SDK の再試行は無効）"]
  Put -->|200| OK([Success])
  Put -->|例外| Map[UploadErrorMapper.classify]
  Map -->|ExpiredToken / 期限切れの署名| Inv["認証情報を破棄<br/>（同じ attempt で 1 回だけ）"]
  Inv --> Cred
  Map -->|RETRYABLE: IOException / 5xx / SlowDown / 429| Retry{attempt < 4?}
  Retry -->|はい| Wait["待つ: 1s, 2s, 4s × ジッター 0.8〜1.2"] --> Inc[attempt += 1] --> Cred
  Retry -->|いいえ| RF[Failure: UPLOAD_NETWORK_ERROR / UPLOAD_SERVER_ERROR]
  Map -->|403 AccessDenied| F403[Failure: UPLOAD_FORBIDDEN]
  Map -->|NoSuchBucket / 301 リージョン違い| FB[Failure: UPLOAD_BUCKET_ERROR]
  Map -->|その他| FU[Failure: UPLOAD_UNKNOWN_ERROR]
```

- 最大試行回数は 4 回（初回 + 再試行 3 回）。ストリームは再送できないため、試行のたびに開き直す。
- 期限切れとして扱う S3 のエラーコード: `ExpiredToken`・`InvalidAccessKeyId`・`TokenRefreshRequired`・`RequestExpired`・`InvalidToken`。同じ試行の中で期限切れが 2 回続いたら `CREDENTIALS_ERROR` で終える。
- リージョン違いとして扱うもの: 301 と `AuthorizationHeaderMalformed`（400）。いずれも `UPLOAD_BUCKET_ERROR`。
- Cognito の一時的なエラーで再試行を使い切った場合は、原因が分かるように `CREDENTIALS_ERROR` にする。
- 判定は 2 段に分ける。`classifyService(code, status)` は SDK に依存しない純粋な関数、`classify(throwable)` は SDK の例外型からコードと HTTP ステータスを読み出して前者に渡す。

### 1-5. Cognito 一時認証情報の取得（CognitoCredentialsProvider.resolve）

```mermaid
sequenceDiagram
  participant U as S3Uploader
  participant CP as CognitoCredentialsProvider
  participant St as SettingsRepository
  participant CI as CognitoIdentityClient

  U->>CP: resolve()
  alt キャッシュあり かつ 有効期限まで 5 分以上
    CP-->>U: キャッシュ済みの Credentials
  else
    CP->>St: cognitoIdentityId を取得
    alt 未取得
      CP->>CI: GetId(IdentityPoolId)
      CI-->>CP: IdentityId
      CP->>St: cognitoIdentityId を保存
    end
    CP->>CI: GetCredentialsForIdentity(IdentityId)
    alt ResourceNotFoundException（ID が無効になった）
      CP->>St: cognitoIdentityId をクリア
      CP->>CI: GetId → GetCredentialsForIdentity（1 回だけやり直す）
    end
    CI-->>CP: AccessKeyId / SecretKey / SessionToken / Expiration
    CP->>CP: メモリにキャッシュ（Mutex で排他する）
    CP-->>U: Credentials
  end
```

- `testConnection()` は、上記の流れでキャッシュを使わずに実行し、成否だけを返す。
- キャッシュは、取得時のリージョンと ID プール ID が現在の設定と一致するときだけ使う（設定を変えた直後に古い認証情報を使わないため）。有効期限のない認証情報はキャッシュしない。
- Cognito の呼び出しは署名なしで行う（ゲストアクセスの `GetId`・`GetCredentialsForIdentity` は認証情報を必要としない）。

### 1-6. カメラ撮影（SCR-02 → `takePhoto`）

```mermaid
sequenceDiagram
  participant UI as CameraScreen.tsx
  participant V as SnapCameraView
  participant P as PhotoCapturer
  participant St as SettingsRepository
  participant Saf as SafFolderAccess
  participant CX as CameraX ImageCapture

  V->>CX: bindToLifecycle（active=true）
  CX-->>V: CameraState = OPEN
  V-->>UI: onCameraReadyChange(ready=true)（撮影ボタンを押せるようにする）
  UI->>V: takePhoto（コマンド）
  alt 前の撮影を保存中
    V-->>UI: onCaptureResult(ok=false, E_CAPTURE_FAILED)
  else カメラが動いていない
    V-->>UI: onCaptureResult(ok=false, E_CAMERA_UNAVAILABLE)
  end
  V->>P: capture(writeJpeg)
  P->>St: targetFolderUri を取得
  alt 未設定
    P-->>V: Failed(E_FOLDER_NOT_SET)
  end
  P->>Saf: hasPersistedWritePermission(treeUri)（なければ FOLDER_PERMISSION_LOST）
  P->>Saf: createUniqueFile(treeUri, "SNAP_yyyyMMdd_HHmmss", "jpg", "image/jpeg")（取り消さない）
  loop 希望の名前・_1・_2 …（最大 100 回）
    Saf->>Saf: createDocument(希望の名前)
    Saf->>Saf: 実際の表示名を取得。違えば（同名があり別名にされた）そのファイルを消して次へ
  end
  Saf-->>P: CreatedFile(uri, displayName)
  P->>Saf: openOutputStream(uri)（取り消さない）
  P->>CX: takePicture(OutputFileOptions(outputStream), captureExecutor)
  alt 成功
    CX-->>P: onImageSaved
    P-->>V: Saved(fileName)
  else 失敗・想定外の例外・取り消し
    P->>Saf: delete(uri)（作ったファイルを消す。取り消し中でも行う）
    P-->>V: Failed(E_CAPTURE_FAILED など)
  end
  V-->>UI: onCaptureResult(ok, fileName / errorCode)
```

- 処理記録は作らない。分類・送信は、次回の一括処理で未処理の写真として行われる。
- 撮影ボタンは、`onCameraReadyChange(ready=true)` を受けてから押せるようにする。`bindToLifecycle` はカメラが開く前に戻るため、バインドではなく `CameraInfo.getCameraState()` が `OPEN` になったことを準備完了とする（エミュレータなどでカメラが開くまで数秒かかっても、押下が空振りしない）。`OPEN` でなくなったとき、解放したときは `ready=false` を送る（ビューの破棄時は送らない）。監視開始時に LiveData が渡す直前の状態は使わない（再バインド直後は前回の `OPEN` が残っているため）。以後の変化だけで判定する。
- `takePhoto` 1 回に対して、`onCaptureResult` を必ず 1 回だけ返す。画面は、この結果でだけ「保存しています…」を解除する（結果が来ない場合の保険として 15 秒で解除する）。
- 同名の確認のためにフォルダを一覧しない（数千枚のフォルダでも、撮影から保存完了まで 2 秒以内にするため）。名前が重なるのは、同じ秒に撮影した場合だけ。
- ファイルの作成と出力ストリームを開く処理は取り消さない。途中で画面が破棄されても、作ったファイルを確実に消し、開いたストリームを確実に閉じるため（`withContext` は呼び出し元が取り消されていると戻り値を捨てるので、結果はブロックの中で外側の変数に入れる）。
- `PhotoCapturer` は、失敗をすべて `Failed` として返す（例外を投げるのは取り消しだけ）。`SnapCameraView` 側にも、想定外の例外で アプリが落ちないための保護を置く。
- 一括処理と同時に動いた場合: 作成直後の 0 バイトのファイルは、一括処理の対象にしない（`FolderScanner`）。書き込み中（ミリ秒単位）の JPEG を読んだ場合は、読み込みの失敗として記録され、次回の処理で再試行される。

### 1-7. 設定画面（フォルダ選択・保存・接続テスト）

```mermaid
sequenceDiagram
  participant UI as SettingsScreen.tsx(useSettings)
  participant TM as SnapSortModule
  participant Act as Activity(ActivityEventListener)
  participant V as SettingsValidator
  participant St as SettingsRepository

  UI->>TM: pickTargetFolder()
  TM->>Act: startActivityForResult(ACTION_OPEN_DOCUMENT_TREE)
  Act-->>TM: onActivityResult(treeUri | null)
  alt キャンセル
    TM-->>UI: resolve(null)
  else 選択
    alt 一括処理の実行中
      TM-->>UI: reject(E_BATCH_RUNNING)
    end
    TM->>TM: takePersistableUriPermission(READ | WRITE)
    TM->>TM: 以前の treeUri の権限を releasePersistableUriPermission
    TM->>St: target_folder_uri / name を保存
    TM-->>UI: resolve(FolderInfo)
  end

  UI->>TM: saveSettings(input)
  alt 一括処理の実行中
    TM-->>UI: reject(E_BATCH_RUNNING)
  end
  TM->>V: validate(input, hasFolder)
  alt エラーあり
    TM-->>UI: resolve({ ok:false, errors })
  else OK
    TM->>St: 保存（ID プール ID が変わったら cognito_identity_id をクリア）
    TM-->>UI: resolve({ ok:true, errors: [] })
  end

  UI->>TM: testConnection()
  TM->>TM: 保存済みの設定で CognitoCredentialsProvider.resolve（キャッシュを使わない）
  TM-->>UI: resolve({ ok, errorCode })
```

- フォルダの選び直しは、一括処理の実行中は `E_BATCH_RUNNING` で拒否する。以前のフォルダの権限を解放すると、実行中の処理が残りの写真を読めなくなるため。画面側でも、実行中は「フォルダを選択」と保存ボタンを押せなくする。
- `hasFolder` は、保存済みの対象フォルダに永続権限が残っているかを `saveSettings` が調べて渡す。
- 入力チェック（`SettingsValidator`）の補足:
  - 前後の空白は、すべてのテキスト項目で除去してから検査・保存する（貼り付けた値の空白で保存できない事態を防ぐ）。
  - 1 項目につきエラーは 1 件（最初に当てはまったもの）だけ返す。
  - ID プールのリージョン不一致（`V_POOL_REGION_MISMATCH`）は、リージョンと ID プール ID がどちらも形式として正しいときだけ判定する。
  - ベースフォルダの `..` は、`/` で区切った区間が `..` のときだけ不可とする（`a..b` は可、`a/../b` は不可）。
- 接続テストは保存済みの設定で行う。画面は、未保存の変更がある間は接続テストを押せなくする。

### 1-8. 自動撮影（O-05。SCR-02 → `SnapCameraView` → `FrameAnalyzer`）

```mermaid
sequenceDiagram
  participant UI as CameraScreen.tsx
  participant V as SnapCameraView（メイン）
  participant A as FrameAnalyzer（解析スレッド）
  participant D as YoloDetector
  participant T as AutoCaptureTrigger
  participant P as PhotoCapturer

  UI->>V: autoCapture=true, targetLabels, threshold
  Note over V: active かつ autoCapture かつ labels が空でなく、ImageAnalysis がバインド済みのときだけ開始
  V->>A: ImageAnalysis.setAnalyzer(analysisExecutor, analyzer)
  A->>D: 最初のフレームで ServiceLocator.newCameraDetector()（モデル読み込み）
  A-->>V: post: LOADING → WATCHING（失敗なら ERROR(MODEL_INVALID)。以後のフレームは処理しない）
  V-->>UI: onAutoCaptureStatus
  loop フレームごと（保存中は捨てる。前回から 200 ms 未満も捨てる）
    A->>D: detect(正立させた Bitmap)
    A->>A: TargetMatcher.match(detections, labels, targets, threshold)
    A->>T: onFrame(hit, busy, now)
    alt 2 フレーム連続で対象あり
      T-->>A: 発火（WAITING_FOR_ABSENCE へ）
      A-->>V: post: onFire(hit)
      alt 撮影を始められた
        V->>P: capture（1-6 と同じ手順）
        V-->>UI: onAutoCaptureStatus(saving)
        P-->>V: 結果
        V-->>UI: onCaptureResult(trigger=auto, label) と onAutoCaptureStatus(waiting)
      else ほかの撮影の保存中・カメラ停止直後
        V->>A: rearm()（次のフレームで WATCHING に戻る。結果イベントは送らない）
      end
    else 撮影後、対象が 2 秒以上かつ 3 フレーム以上写らない
      T-->>A: WATCHING に戻る
    end
  end
  UI->>V: autoCapture=false / active=false / 破棄
  V->>V: clearAnalyzer()、analyzer=null
  V->>A: analysisExecutor に close() を積む（解析中のフレームの後に、同じスレッドでモデルを閉じる）
  V-->>UI: onAutoCaptureStatus(off)（破棄時は送らない）
```

- **モデルは一括処理と別に持つ**: `YoloClassifier` はスレッドセーフでなく一括処理専用のため、カメラ用に `YoloDetector` を別に作る（CPU 2 スレッド）。自動撮影がオンでカメラが動いている間だけ読み込み、止めたら閉じる。
- **ImageAnalysis は常にバインドする**: 自動撮影のオン／オフで再バインドすると、プレビューが一瞬途切れ、準備完了（`onCameraReadyChange`）もやり直しになる。そのため Preview・ImageCapture と一緒に常にバインドし、オン／オフでは analyzer の設定・解除だけを行う。analyzer がない間、CameraX はフレームを変換・配信しない。
- **スレッドの受け渡し**: 解析スレッドからの通知（状態・発火）は `post` でメインスレッドに移し、`analyzer === 通知元` のときだけ使う（止めた analyzer の遅れた通知を無視する）。`busy`（撮影の保存中）は `@Volatile`、`targets`（対象ラベルとしきい値）は `AtomicReference` で丸ごと差し替える。解析側は差し替えを検出したら `AutoCaptureTrigger.reset()` する。
- **発火しても撮影できなかった場合**: 解析スレッドが発火を決めてから、メインスレッドで撮影を始めるまでの間に手動撮影が始まると、撮影できない。この場合、自動撮影は結果イベントを送らずに捨て、`FrameAnalyzer.rearm()` で監視に戻す（対象が写ったままなら、保存の完了後にもう一度撮る）。
- **保存に失敗した場合**: トリガーは「対象が外れるのを待つ」のままにする。すぐに撮り直すと、同じ失敗（フォルダの権限喪失など）を数フレームごとに繰り返すため。
- **手動の撮影との関係**: 同時に保存できるのは 1 枚だけ。自動撮影の保存中は `saving` を送り、画面は撮影ボタンを押せなくする。

---

## 2. クラス設計

### 2-1. モジュール・ファイル構成

```
snapsort/
├── src/                                   # React Native（TypeScript）
│   ├── App.tsx                            # NavigationContainer + RootTabs
│   ├── navigation/RootTabs.tsx            # 下部タブ（ホーム / カメラ / 設定）
│   ├── screens/HomeScreen.tsx / CameraScreen.tsx / SettingsScreen.tsx
│   ├── hooks/useSettings.ts / useBatch.ts / useToast.ts / useCameraPermission.ts / useForeground.ts
│   │         / useAutoCapture.ts
│   ├── components/SetupBanner.tsx / ProgressPanel.tsx / LastRunSummary.tsx
│   │             / FieldInput.tsx / ThresholdSlider.tsx / Toast.tsx / Button.tsx
│   │             / CameraPermissionPrompt.tsx / LabelPicker.tsx / theme.ts
│   ├── specs/NativeSnapSort.ts            # TurboModule の Codegen 仕様（正本）
│   ├── specs/SnapCameraViewNativeComponent.ts  # Fabric の Codegen 仕様（正本）
│   ├── native/snapSort.ts                 # TurboModule の薄いラッパー（イベント購読を含む）
│   ├── types.ts                           # Settings / BatchStatus など
│   ├── messages.ts                        # メッセージ一覧（5-3）の正本
│   ├── constants.ts                       # しきい値の範囲・ソースコードの URL・ライセンス名
│   └── test/mockSnapSort.ts               # jest 用の TurboModule の代役
├── __tests__/*.test.ts(x)                 # jest
├── android/app/
│   ├── build.gradle                       # リリース署名は SNAPSORT_UPLOAD_*（手元の設定）から読む
│   ├── schemas/                           # Room のスキーマ（exportSchema）
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── assets/models/yolo26n.tflite / labels.txt / model.json
│       │   └── java/com/snapsort/
│       │       ├── MainApplication.kt / MainActivity.kt
│       │       ├── bridge/      SnapSortPackage, SnapSortModule, SnapCameraViewManager, SnapCameraView,
│       │       │                CameraEvents（CaptureResultEvent, CameraErrorEvent）, Mappers
│       │       ├── camera/      PhotoCapturer（CaptureOutcome）, CaptureFileNamer,
│       │       │                AutoCaptureTrigger, FrameAnalyzer（AutoCaptureTargets, AutoCaptureState）
│       │       ├── batch/       BatchScheduler, BatchWorker, BatchRunner（FolderGateway, RunHost）,
│       │       │                BatchNotifications, BatchStatus, BatchStatusMapper
│       │       ├── pipeline/    PhotoProcessor（PhotoSource, RunContext）, FolderScanner, SafFolderAccess,
│       │       │                SafPhotoSource, ImageLoader, ScannedFile, Outcome
│       │       ├── inference/   PhotoClassifier, ModelConfig, ModelLoader, YoloDetector, YoloClassifier, Letterbox,
│       │       │                YoloOutputParser, LabelDecider, TargetMatcher（TargetHit）
│       │       ├── upload/      S3Uploader, CognitoCredentialsProvider（CognitoApi, CredentialSource）,
│       │       │                SdkClients（SdkCognitoApi, S3ClientFactory, ObjectPutter, SdkObjectPutter）,
│       │       │                S3KeyBuilder, ObjectMetadata, RetryPolicy, UploadErrorMapper, NetworkChecker
│       │       ├── data/        AppDatabase, PhotoRecordEntity, PhotoRecordDao, BatchRunEntity, BatchRunDao,
│       │       │                Statuses（PhotoStatus, RunState）, SettingsRepository, Settings
│       │       ├── settings/    SettingsValidator
│       │       └── common/      ErrorCode, AppException, AppLogger, Clock, IdGenerator, ServiceLocator
│       │                        （ErrorCode の JS へ渡す文字列は enum 名そのもの: `ErrorCode.code == name`）
│       ├── test/java/com/snapsort/        # junit（JVM 上）
│       └── androidTest/java/com/snapsort/ # android-instrumented（端末上）
├── .maestro/                              # Maestro フロー
├── tools/export_model.py / pyproject.toml # Ultralytics でのモデル書き出し（uv・Python 3.12。開発時のみ使う）
│                                          # 書き出し後、model.json と実物の形状の一致を検査する
├── jest.config.js / jest.setup.js         # jest（React Navigation の ESM を変換。safe-area-context・SnapCameraView のモック等）
├── infra/terraform/                       # AWS 側の構成（S3・Cognito ID プール・ゲストロール・費用アラート）
└── .github/workflows/android.yml
```

**レイヤー分割の方針**

| レイヤー | パッケージ | 方針 |
| --- | --- | --- |
| JS 境界 | `bridge` | 型変換・Promise 化・エラーコード化・スレッドの切り替えだけを行う。業務ロジックは書かない |
| 実行制御 | `batch` | WorkManager との接続、進捗、通知を扱う |
| 処理パイプライン | `pipeline` | 写真 1 枚分の処理手順をまとめる。Android API（ContentResolver、Bitmap）を使ってよい |
| 推論 | `inference` | `YoloDetector`・`YoloClassifier`・`ModelLoader`・`Letterbox` は Android 依存。`YoloOutputParser`・`LabelDecider`・`TargetMatcher`・`ModelConfig` は **Android 非依存の純粋な Kotlin** にする |
| 送信 | `upload` | AWS SDK の呼び出しを閉じ込める。`S3KeyBuilder`・`RetryPolicy`・`UploadErrorMapper` は純粋な Kotlin にする |
| データ | `data` | Room と DataStore。ほかのレイヤーは DAO と Repository 経由でだけアクセスする |
| 共通 | `common` | エラーコード、ログ、時計、ID 生成、依存の組み立て（`ServiceLocator`） |

- DI フレームワークは使わない。`ServiceLocator`（`Application` のスコープで遅延生成するシングルトン）で依存を組み立てる。
- `Clock`・`IdGenerator` はテストで差し替えられるようにインターフェースにする。
- テストで WorkManager・SAF・AWS SDK・モデルを外せるように、境界をインターフェースにする: `BatchRunner` は `FolderGateway`・`RunHost`・`() -> PhotoClassifier` を、`PhotoProcessor` は `PhotoSource` を、`S3Uploader` は `CredentialSource`・`ObjectPutter`・`NetworkChecker` を、`CognitoCredentialsProvider` は `CognitoApi` を受け取る。

### 2-2. クラス図（ネイティブ層）

```mermaid
classDiagram
  class SnapSortModule {
    <<TurboModule>>
    +getSettings(promise)
    +saveSettings(input, promise)
    +pickTargetFolder(promise)
    +testConnection(promise)
    +getModelInfo(promise)
    +startBatch(promise)
    +cancelBatch(promise)
    +getBatchStatus(promise)
    +initialize() 進捗イベントの購読（observeLatest）
  }
  class SnapCameraView {
    <<Fabric View>>
    +setActive(active: Boolean)
    +setAutoCapture(value: Boolean)
    +setTargetLabels(value: Set~String~)
    +setThreshold(value: Float)
    +takePhoto()
    +release()
    -bind()
    -unbind()
    -updateAnalyzer()
    -capture(trigger) Boolean
  }
  class FrameAnalyzer {
    <<ImageAnalysis.Analyzer>>
    +analyze(image)
    +rearm()
    +close()
  }
  class AutoCaptureTrigger {
    +state: WATCHING|WAITING_FOR_ABSENCE
    +onFrame(hit, busy, nowMillis) TargetHit?
    +reset()
  }
  class TargetMatcher {
    +match(dets, labels, targets, threshold) TargetHit?
  }
  class YoloDetector {
    +labels: List~String~
    +detect(bitmap) List~RawDetection~
    +close()
  }
  class PhotoCapturer {
    +capture(writeJpeg) CaptureOutcome
  }
  class CaptureFileNamer {
    +baseName() String
  }
  class BatchScheduler {
    +enqueue() String
    +cancel()
    +isActive() Boolean
    +reconcile()
  }
  class BatchWorker {
    <<CoroutineWorker>>
    +doWork() Result
  }
  class BatchRunner {
    +run(runId, host: RunHost) BatchStatus
  }
  class RunHost {
    <<interface>>
    +isStopped: Boolean
    +stoppedBySystem: Boolean
    +publish(status)
  }
  class FolderGateway {
    <<interface>>
    +hasPermission(treeUri) Boolean
    +scan(treeUri) List~ScannedFile~
  }
  class PhotoClassifier {
    <<interface>>
    +modelName: String
    +classify(bitmap, threshold) Classification
    +close()
  }
  class PhotoProcessor {
    +process(file, ctx: RunContext) Outcome
  }
  class FolderScanner {
    +scan(treeUri) List~ScannedFile~
  }
  class SafFolderAccess {
    +hasPersistedPermission(treeUri) Boolean
    +hasPersistedWritePermission(treeUri) Boolean
    +listChildren(treeUri) List~ScannedFile~
    +createUniqueFile(treeUri, baseName, extension, mime) CreatedFile
    +openInputStream(uri) InputStream
    +openOutputStream(uri) OutputStream
    +delete(uri) Boolean
  }
  class ImageLoader {
    +load(uri, minLongSide) LoadedImage
  }
  class ModelLoader {
    +load(assetDir) LoadedModel
  }
  class YoloClassifier {
    -detector: YoloDetector
    +classify(bitmap, threshold) Classification
    +close()
  }
  class Letterbox {
    +apply(bitmap, size, layout, buffer) LetterboxInfo
  }
  class YoloOutputParser {
    +parse(output, format, maxDet) List~RawDetection~
  }
  class LabelDecider {
    +decide(dets, labels, threshold) Classification
  }
  class S3Uploader {
    +upload(req) UploadResult
  }
  class CognitoCredentialsProvider {
    +resolve() Credentials
    +current() Credentials
    +fresh() Credentials
    +invalidate()
  }
  class S3KeyBuilder {
    +build(basePrefix, label, capturedAt, originalName) String
  }
  class RetryPolicy {
    +delayFor(attempt) Duration
    +maxAttempts: Int
  }
  class UploadErrorMapper {
    +classify(throwable) UploadErrorKind
    +classifyService(code, status) UploadErrorKind
  }
  class SettingsValidator {
    +validate(input, hasFolder) ValidationResult
  }
  class SettingsRepository {
    +settings: Flow~Settings~
    +current() Settings
    +saveS3(s3Settings)
    +saveTargetFolder(uri, name)
    +saveCognitoIdentityId(id)
    +clearCognitoIdentityId()
  }
  class PhotoRecordDao
  class BatchRunDao

  SnapSortModule --> BatchScheduler
  SnapSortModule --> SettingsRepository
  SnapSortModule --> SettingsValidator
  SnapSortModule --> CognitoCredentialsProvider : testConnection
  SnapSortModule --> BatchRunDao
  SnapCameraView --> PhotoCapturer
  SnapCameraView --> FrameAnalyzer
  FrameAnalyzer --> YoloDetector
  FrameAnalyzer --> TargetMatcher
  FrameAnalyzer --> AutoCaptureTrigger
  PhotoCapturer --> SettingsRepository
  PhotoCapturer --> SafFolderAccess
  PhotoCapturer --> CaptureFileNamer
  BatchScheduler --> BatchRunDao
  BatchWorker --> BatchRunner
  BatchWorker ..|> RunHost : 実装
  BatchRunner --> FolderGateway
  BatchRunner --> PhotoProcessor
  BatchRunner --> PhotoClassifier : 実行ごとに 1 回生成
  BatchRunner --> BatchRunDao
  BatchRunner --> PhotoRecordDao
  YoloClassifier ..|> PhotoClassifier
  YoloClassifier --> ModelLoader
  FolderScanner --> SafFolderAccess
  PhotoProcessor --> ImageLoader
  PhotoProcessor --> YoloClassifier
  PhotoProcessor --> S3KeyBuilder
  PhotoProcessor --> S3Uploader
  PhotoProcessor --> PhotoRecordDao
  YoloClassifier --> YoloDetector
  YoloClassifier --> LabelDecider
  YoloDetector --> Letterbox
  YoloDetector --> YoloOutputParser
  S3Uploader --> CognitoCredentialsProvider
  S3Uploader --> RetryPolicy
  S3Uploader --> UploadErrorMapper
  S3Uploader --> SafFolderAccess
```

### 2-3. クラス図（React Native 層）

```mermaid
classDiagram
  class RootTabs
  class HomeScreen
  class CameraScreen
  class SettingsScreen
  class useSettings {
    +settings: Settings
    +isComplete: boolean
    +save(input) Promise~SaveResult~
    +pickFolder() Promise~FolderInfo|null~
    +testConnection() Promise~ConnectionResult~
  }
  class useBatch {
    +status: BatchStatus|null
    +loaded: boolean
    +isRunning: boolean
    +start() Promise~void~
    +cancel() Promise~void~
  }
  class useToast {
    +toast: ToastMessage|null
    +notify(text, kind)
    +showError(e)
    +hide()
  }
  class useCameraPermission {
    +permission: 'checking'|'granted'|'denied'|'blocked'
    +request() Promise~void~
    +openSettings()
  }
  class useForeground {
    +foreground: boolean
  }
  class CameraPermissionPrompt
  class useAutoCapture {
    +value: AutoCaptureSettings
    +modelLabels: string[]|null
    +loadError: unknown
    +setEnabled(on) Promise~boolean~
    +setLabels(labels) Promise~boolean~
  }
  class LabelPicker
  class snapSort {
    <<native wrapper>>
    +onBatchProgress(cb) Unsubscribe
  }
  RootTabs --> HomeScreen
  RootTabs --> CameraScreen
  RootTabs --> SettingsScreen
  HomeScreen --> useBatch
  HomeScreen --> useToast
  SettingsScreen --> useToast
  HomeScreen --> useSettings
  CameraScreen --> useCameraPermission
  CameraScreen --> useForeground
  CameraScreen --> CameraPermissionPrompt
  CameraScreen --> useSettings
  CameraScreen --> useToast
  CameraScreen --> useAutoCapture
  CameraScreen --> LabelPicker
  useAutoCapture --> snapSort
  useCameraPermission --> useForeground
  SettingsScreen --> useSettings
  useBatch --> snapSort
  useSettings --> snapSort
```

### 2-4. クラス一覧（主要なもの）

| クラス / 関数 | パス | 責務 | 主な依存 |
| --- | --- | --- | --- |
| SnapSortModule | bridge/ | TurboModule の実装。`Dispatchers.IO` で処理し、Promise で返す。`BatchRunDao.observeLatest()` を購読して進捗イベントを出す（1-1） | BatchScheduler, SettingsRepository, SettingsValidator, CognitoCredentialsProvider, BatchRunDao, Mappers |
| Mappers | bridge/ | ネイティブの型と JS の型（6-1）の相互変換。日時は端末のオフセット付き ISO 8601、しきい値は小数 2 桁に丸める | — |
| SnapCameraView / Manager | bridge/ | CameraX の Preview・ImageCapture・ImageAnalysis を Activity のライフサイクルへバインド・解放し、`takePhoto` ごとに結果イベントを 1 回送る。自動撮影（O-05）の analyzer を props に合わせて開始・停止し、発火で撮影する | PhotoCapturer, FrameAnalyzer |
| FrameAnalyzer | camera/ | 自動撮影の解析（1-8）。フレームを正立した Bitmap にして推論し、対象の有無をトリガーに渡す。モデルを解析スレッドで読み込み・閉じる。間引き（200 ms）と保存中のスキップ | YoloDetector, TargetMatcher, AutoCaptureTrigger |
| AutoCaptureTrigger | camera/ | いつ撮るかを決める（2 フレーム連続で発火、2 秒かつ 3 フレーム不在で再び監視）。純粋な Kotlin | — |
| CameraEvents | bridge/ | `onCaptureResult`（CaptureResultEvent）・`onCameraError`（CameraErrorEvent）・`onCameraReadyChange`（CameraReadyChangeEvent） | — |
| PhotoCapturer | camera/ | 撮影 1 枚を対象フォルダに保存する（フォルダ確認 → ファイル作成 → 書き込み → 失敗時は削除）。CameraX には依存せず、JPEG を書き込む関数を受け取る | SettingsRepository, SafFolderAccess, CaptureFileNamer |
| CaptureFileNamer | camera/ | `SNAP_yyyyMMdd_HHmmss`（端末のタイムゾーン）を作る | Clock |
| BatchScheduler | batch/ | 一意の作業を登録・取り消す（Mutex で直列化）。enqueue の前に実行記録（QUEUED）を作る。QUEUED のままの取り消しを確定し、起動時に残った実行記録を閉じる（`reconcile`） | WorkManager, BatchRunDao |
| BatchWorker | batch/ | WorkManager の入口。フォアグラウンド化と通知を行い、`RunHost`（停止の有無・停止の理由・進捗の表示）として `BatchRunner` に渡す | BatchRunner, BatchNotifications |
| BatchRunner | batch/ | 一括処理の本体（1-2）。WorkManager に依存しない。設定・権限・モデルの確認、スキャン、写真ごとの処理、件数の保存、実行記録の確定 | FolderGateway, PhotoProcessor, PhotoClassifier, BatchRunDao, PhotoRecordDao, SettingsRepository |
| BatchStatus / BatchStatusMapper | batch/ | 実行の状態（JS へ渡す形の元）と、実行記録・WorkManager の進捗データとの変換 | — |
| BatchNotifications | batch/ | 通知チャンネル `batch` の作成と、進捗通知の組み立て | — |
| PhotoProcessor | pipeline/ | 写真 1 枚の処理（1-3） | ImageLoader, YoloClassifier, S3KeyBuilder, S3Uploader, PhotoRecordDao |
| FolderScanner | pipeline/ | 直下ファイルを列挙して対象 MIME で絞り込み（0 バイトのファイルは除く）、`display_name` 順に並べる | SafFolderAccess |
| SafFolderAccess | pipeline/ | SAF 操作（読み・書きの権限確認、一覧、同名を避けたファイル作成、ストリーム、削除）をまとめる | ContentResolver |
| SafPhotoSource | pipeline/ | `PhotoSource`（PhotoProcessor 用）と `FolderGateway`（BatchRunner 用）の SAF 実装 | SafFolderAccess, FolderScanner, ImageLoader |
| ImageLoader | pipeline/ | 縮小デコード、EXIF 回転、撮影日時の取得 | BitmapFactory / ImageDecoder, ExifInterface |
| ModelConfig | inference/ | `model.json` のデータクラスと JSON の解析（純粋な Kotlin） | kotlinx.serialization |
| ModelLoader | inference/ | assets からモデル・ラベル・設定を読み、テンソル形状を検証する。Interpreter の生成は差し替え可能な関数（`interpreterFactory`、既定は本物の Interpreter）を通す（JVM の単体テストでは LiteRT のネイティブを読めないため）。生成に失敗したらファイル名付きで `MODEL_INVALID` | Interpreter, ModelConfig |
| PhotoClassifier | inference/ | 分類器のインターフェース（`modelName`・`classify`・`close`）。テストで差し替えるため | — |
| YoloDetector | inference/ | 前処理→推論→出力解析で、画像 1 枚の全検出を返す。バッファを再利用する。スレッドセーフでない | Letterbox, YoloOutputParser |
| YoloClassifier | inference/ | `PhotoClassifier` の実装。`YoloDetector` の検出から `LabelDecider` でラベルを 1 つ決める | YoloDetector, LabelDecider |
| Letterbox | inference/ | 640×640 のレターボックス（埋める値は 114/255）。NCHW / NHWC で float32 に書き込む | Bitmap |
| YoloOutputParser | inference/ | 出力テンソルを `RawDetection(classId, score)` の列に変換する（純粋な Kotlin） | — |
| LabelDecider | inference/ | しきい値以上で最大スコアの 1 件を選び、なければ `unknown` にする（純粋な Kotlin） | — |
| TargetMatcher | inference/ | 自動撮影の対象ラベルのうち、しきい値以上で写っている最大スコアの 1 件を返す（純粋な Kotlin） | — |
| S3Uploader | upload/ | 再試行付きの PutObject（1-4） | ObjectPutter, CredentialSource, RetryPolicy, UploadErrorMapper, NetworkChecker |
| SdkCognitoApi / SdkObjectPutter | upload/ | AWS SDK の呼び出しを閉じ込めた `CognitoApi`・`ObjectPutter` の実装。Cognito は署名なし、タイムアウトは接続 10 秒・全体 60 秒 | AWS SDK for Kotlin |
| ObjectMetadata | upload/ | ユーザー定義メタデータ（basic-design FILE-03）の組み立て（純粋な Kotlin） | — |
| S3ClientFactory | upload/ | 設定（リージョン）ごとに S3Client を作ってキャッシュする。SDK の再試行は無効（`maxAttempts=1`） | AWS SDK for Kotlin |
| CognitoCredentialsProvider | upload/ | 一時認証情報の取得とキャッシュ（1-5）。smithy の `CredentialsProvider` を実装する | CognitoIdentityClient, SettingsRepository |
| S3KeyBuilder | upload/ | S3 キーの生成と文字の置き換え（4-3。純粋な Kotlin） | Clock, IdGenerator |
| RetryPolicy / UploadErrorMapper | upload/ | 待ち時間の計算と、例外の分類（純粋な Kotlin） | — |
| SettingsValidator | settings/ | 設定画面の入力チェック（5-1-2。純粋な Kotlin） | — |
| SettingsRepository | data/ | DataStore の読み書き | DataStore |
| AppDatabase / DAO | data/ | Room（4-1） | Room |
| AppLogger | common/ | タグ・runId・recordId を付けて Logcat へ出力する（3-3）。ID プール ID は末尾 4 文字だけを出す（`maskPoolId`） | android.util.Log |
| ServiceLocator | common/ | 依存の組み立て（遅延生成のシングルトン） | — |
| useBatch | src/hooks/ | `getBatchStatus` の初期取得、`onBatchProgress` の購読、開始と中断 | snapSort |
| useSettings | src/hooks/ | 設定の取得・保存・フォルダ選択・接続テスト。設定がそろっているかを判定する | snapSort |
| useToast | src/hooks/ | 画面ごとのトーストの状態。通知と、ネイティブのエラーコードを文言にして出す `showError` | messages.ts |
| messages.ts | src/ | エラーコード → 表示文言の対応（5-3） | — |

### 2-5. 主要な関数の仕様

#### YoloClassifier.classify(bitmap: Bitmap, threshold: Float): Classification

手順 1〜3 は `YoloDetector.detect(bitmap)` が行い、4 を `YoloClassifier` が行う（自動撮影と共有するため、2026-12-20 に分けた）。

1. `Letterbox.apply(bitmap, cfg.inputSize, cfg.inputLayout, inputBuffer)` を呼ぶ。RGB を 0〜1 の float32 に変換し、余白は 114/255 で埋める。
2. `interpreter.run(inputBuffer, outputBuffer)` を実行する。
3. `YoloOutputParser.parse(outputBuffer, cfg.outputFormat, cfg.maxDetections)` で `List<RawDetection>` に変換する。
4. `LabelDecider.decide(dets, labels, threshold)` でラベルを決める。
   - 結果は `Classification(label, confidence, topScore)`。
   - `topScore` は、しきい値に関係なく全検出の中の最大スコアとする（`unknown` のときにメタデータに記録する）。
- bbox はラベル決定に使わないため、解析しない。
- このクラスはスレッドセーフではない。`BatchWorker` だけが使う。

#### YoloOutputParser.parse（`outputFormat = "end2end_xyxy_conf_cls"`）

- 出力 `[1, N, 6]`（N = `maxDetections`）。各行は `[x1, y1, x2, y2, score, classId]`。
- `score` が 0 以下の行（埋め草）は捨てる。
- `classId` は `Math.round` で整数にする。範囲外（`0 ≤ classId < labels.size` を満たさない）の行は捨て、WARN ログを出す。
- 別の形式（例: `raw_cxcywh_cls`。INT8 で NMS なしの出力）は、ここに分岐を追加する。MVP では未実装とし、`ModelLoader` で `MODEL_INVALID` にする。

#### TargetMatcher.match（O-05）

```text
if targets.isEmpty() -> null
hits = dets.filter { score >= threshold && classId in labels.indices && labels[classId] in targets }
best = hits.maxBy { score }  // 同じスコアなら classId が小さい方
-> TargetHit(labels[best.classId], best.score) / なければ null
```

- `LabelDecider` と違い、対象外の物体の方がスコアが高くても、対象が写っていれば拾う。

#### AutoCaptureTrigger.onFrame(hit, busy, nowMillis)（O-05）

| 状態 | フレームの内容 | 動作 |
| --- | --- | --- |
| WATCHING | 対象なし、または `busy` | 連続数を 0 に戻す |
| WATCHING | 対象あり | 連続数を数え、`FRAMES_TO_FIRE`（2）に達したら発火し、WAITING_FOR_ABSENCE へ |
| WAITING_FOR_ABSENCE | 対象あり | 最後に見た時刻を更新し、不在の連続数を 0 に戻す |
| WAITING_FOR_ABSENCE | 対象なし | 不在を数え、`FRAMES_TO_REARM`（3）以上かつ最後に見てから `REARM_MILLIS`（2 秒）以上で WATCHING へ |

- 時間でも判定するのは、検出が数フレーム途切れること（エミュレータで約 0.5 秒）があり、フレームの速さが端末で変わるため。`reset()` は WATCHING に戻して数を消す（対象の変更、`rearm()`）。

#### LabelDecider.decide

```text
candidates = dets.filter { it.score >= threshold }
if candidates.isEmpty() -> Classification("unknown", null, topScore = dets.maxOf{score} ?: 0f)
else best = candidates.maxBy { it.score }  // 同じスコアなら classId が小さい方
     -> Classification(labels[best.classId], best.score, best.score)
```

#### ImageLoader.load(uri, minLongSide = 640)

1. `inJustDecodeBounds` でサイズを取得する。長辺が `minLongSide` 未満にならない最大の 2 のべき乗を `inSampleSize` にする。
2. デコードする。HEIC/HEIF は API 28 以上だけで `ImageDecoder` を使う（API 28 未満では一覧から除外済み）。
3. ストリームを開き直して `ExifInterface` で回転情報を読み、Matrix で回転させる。
4. 撮影日時: `TAG_DATETIME_ORIGINAL`（`yyyy:MM:dd HH:mm:ss`、端末のタイムゾーン）を使う。なければファイルの `last_modified` を使う。
5. 失敗した場合（`null` が返る、`IOException`、`OutOfMemoryError`）は `AppException(DECODE_ERROR)` にする。

#### S3KeyBuilder.build

```text
prefix   = basePrefix（保存時に検証済み。先頭と末尾に / はない）
label'   = label.lowercase().replace(' ', '_').replace(Regex("[^a-z0-9_-]"), "_")
time     = capturedAt を "yyyyMMdd'T'HHmmss"（端末のタイムゾーン）で書式化
uid      = UUID v4 の 16 進数（ハイフンなし）の先頭 12 文字
name'    = originalName.replace(Regex("[^A-Za-z0-9._-]"), "_")。100 文字を超える場合は、拡張子を残して先頭から切り詰める
key      = "$prefix/$label'/${time}_${uid}_$name'"
```

---

## 3. 実装方針

命名・インデント・フォーマットは ktlint / Android Lint / ESLint / Prettier / tsc に任せる。ここでは、ツールで強制できない判断基準を定める。

### 3-1. スレッドと非同期

| 処理 | 実行場所 |
| --- | --- |
| TurboModule の関数 | `SnapSortModule` が持つ `CoroutineScope(SupervisorJob() + Dispatchers.IO)` で実行し、Promise で返す。`invalidate()` で取り消す |
| 一括処理 | `BatchWorker`（CoroutineWorker）。推論は `Dispatchers.Default`、I/O は `Dispatchers.IO` |
| カメラ撮影 | CameraX の `ImageCapture` に専用の Executor（1 スレッド。使わないと 5 秒で自然に終わるため、明示的には止めない。解放後に届く CameraX の結果も受けられる）を渡す。ファイルの作成・書き込み先を開く・閉じる処理は `Dispatchers.IO`。結果イベントはメインスレッドから送る |
| 自動撮影の解析（O-05） | `SnapCameraView` が持つ専用の Executor（1 スレッド。撮影と同じく、使わないと 5 秒で自然に終わる）。モデルの読み込み・推論・解放はこのスレッドだけで行う。メインスレッドへの通知は `post`（1-8） |
| JS へのイベント送信 | `ReactContext` の `RCTDeviceEventEmitter`（モジュール）/ `EventDispatcher`（ビュー） |

### 3-2. エラー処理の方針

- **例外の型**: ネイティブ側で業務的に想定するエラーは、すべて `AppException(code: ErrorCode, message, cause)` に変換する。
- **写真 1 枚単位のエラー**（読み込み・推論・送信の失敗）: 処理記録に `FAILED` と `error_code` を残し、処理全体は続ける。
- **処理全体のエラー**（設定不足・権限喪失・モデル不正）: `batch_run.state = FAILED` とし、`error_code` を残す。
- **TurboModule のエラー**: 想定したエラーは `promise.reject(code, message)`。想定外の例外は `E_UNEXPECTED` で reject し、ERROR ログを出す。
- **JS 側**: エラーコードを `messages.ts` で表示文言に変換する。表示はトーストかインラインで行う（5-3）。
- **`OutOfMemoryError`**: `ImageLoader` 内でだけ捕まえ、`DECODE_ERROR` にする（巨大な画像 1 枚で処理全体を止めないため）。それ以外の場所では捕まえない。
- **`CancellationException`**: 必ず再送出する（握りつぶさない）。

### 3-3. ログ設計

- **出力先**: Logcat だけ（サーバーへのログ送信はしない）。タグは `SnapSort`。JS 側は `console.*` を使い、リリースビルドでは `warn` 以上だけを出す。
- **追跡用 ID**: 一括処理では `runId`（WorkManager の作業 ID）を、写真単位では `recordId` を、すべてのログに付ける。`AppLogger` が `[run=xxxx rec=123]` の形で自動的に付ける。撮影では `captureId`（UUID）を付ける。
- **形式**: `2026-12-05T10:15:30.123+09:00 INFO [run=3f9a… rec=42] uploaded key=snapsort/dog/…`
  - エラー時は `code=` とスタックトレースを付ける。
- **ログレベルの定義**（サーバーを持たない個人・小規模向けアプリのため、監視アラートはない。「誰が何をするか」は開発者の調査基準として定める）

| レベル | 出す場面 | 対応 |
| --- | --- | --- |
| DEBUG | 推論時間・デコードサイズ・スキャン件数など（デバッグビルドのみ） | 開発時の調査で使う |
| INFO | 一括処理の開始・終了（件数付き）、1 枚の送信成功、設定の保存 | 対応は不要 |
| WARN | 再試行の発生、認証情報の取り直し、範囲外の classId、HEIC の除外、1 枚の失敗 | 失敗が多い場合は、次の開発作業で原因を確認する |
| ERROR | 処理全体の失敗（設定不足を除く）、想定外の例外、モデルの読み込み失敗 | 不具合として起票し、修正する |

- **ログに出さないもの**: 一時認証情報（AccessKeyId / SecretKey / SessionToken）、署名付きのリクエストやヘッダー、画像データ、ID プール ID の全体（末尾 4 文字だけ出す）。
- 写真のファイル名と S3 キーは、INFO まで出してよい。

### 3-4. 禁止事項

- UI スレッド・JS スレッドで、推論・デコード・ネットワーク・DB の処理をしない。
- 端末内の写真を削除・上書き・移動する API（`DocumentsContract.deleteDocument` など）を呼ばない。
  - 例外は、撮影のためにアプリ自身が作ったばかりのファイルを消す次の 2 つだけ（`SafFolderAccess.delete`）。
    - 撮影・保存に失敗した（取り消しを含む）ときの、作ったファイル。
    - 同名があったためにプロバイダが別名で作ったファイル（`createUniqueFile` が次の名前を試す前に消す）。
- 元の写真を加工したもの（縮小版など）を S3 に送らない。送るのは、元ファイルのバイト列だけとする。
- AWS の固定アクセスキー・シークレットを、コード・リソース・`BuildConfig` に入れない。
- AWS SDK の自動再試行を有効にしない（ストリーム本体は再送できないため。再試行は `S3Uploader` で行う）。
- Kotlin・TypeScript・Codegen 仕様のうち、どれか 1 つだけの型を変えない（`Settings`・`BatchStatus`・`CaptureResult`・エラーコード）。
- `catch (e: Exception) {}` のような握りつぶしをしない。`CancellationException` を飲み込まない。
- `photo_record` を `UPLOADED` 以外の状態から削除しない（再送の手がかりがなくなるため）。

---

## 4. ストレージ物理設計

### 4-1. Room（DB 名 `snapsort.db`、スキーマバージョン 1）

```sql
CREATE TABLE batch_run (
  run_id        TEXT    NOT NULL PRIMARY KEY,
  state         TEXT    NOT NULL CHECK (state IN ('QUEUED','RUNNING','SUCCEEDED','FAILED','CANCELLED')),
  total         INTEGER NOT NULL DEFAULT 0 CHECK (total >= 0),
  uploaded      INTEGER NOT NULL DEFAULT 0 CHECK (uploaded >= 0),
  failed        INTEGER NOT NULL DEFAULT 0 CHECK (failed >= 0),
  unknown_count INTEGER NOT NULL DEFAULT 0 CHECK (unknown_count >= 0),
  error_code    TEXT,
  started_at    INTEGER NOT NULL,
  finished_at   INTEGER
);
CREATE INDEX idx_batch_run_started_at ON batch_run(started_at DESC);

CREATE TABLE photo_record (
  id            INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
  folder_uri    TEXT    NOT NULL,
  document_id   TEXT    NOT NULL,
  display_name  TEXT    NOT NULL,
  mime_type     TEXT    NOT NULL,
  size_bytes    INTEGER NOT NULL CHECK (size_bytes >= 0),
  last_modified INTEGER NOT NULL,
  status        TEXT    NOT NULL CHECK (status IN ('PENDING','UPLOADED','FAILED')),
  label         TEXT,
  confidence    REAL    CHECK (confidence IS NULL OR (confidence >= 0 AND confidence <= 1)),
  captured_at   INTEGER,
  model_name    TEXT,
  s3_key        TEXT,
  error_code    TEXT,
  error_message TEXT,
  attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
  last_run_id   TEXT REFERENCES batch_run(run_id) ON DELETE SET NULL,
  created_at    INTEGER NOT NULL,
  updated_at    INTEGER NOT NULL
);
CREATE UNIQUE INDEX idx_photo_record_doc ON photo_record(folder_uri, document_id);
CREATE INDEX idx_photo_record_status ON photo_record(folder_uri, status);
CREATE INDEX idx_photo_record_run ON photo_record(last_run_id);
```

- Room では、`@Entity(indices=…)` と `@ForeignKey(onDelete = SET_NULL)` で表現する。CHECK 制約は Room の注釈では書けない。そのため、enum の TypeConverter（`PhotoStatus` / `RunState`）で値を守り、上の SQL はスキーマの説明として扱う。
- 日時はすべて UTC のエポックミリ秒（`Clock.nowMillis()`）とする。
- `error_message` は 500 文字で切り詰める。
- `captured_at` は分類時に確定した撮影日時（再送のメタデータを初回と同じにするため）。未配布のため、追加してもスキーマバージョンは 1 のままとした。
- スキーマは `exportSchema` で `android/app/schemas/` に書き出し、リポジトリで管理する（マイグレーションを書くときの比較元）。

**主な DAO の操作**

| DAO | メソッド | SQL の概要 / 用途 |
| --- | --- | --- |
| PhotoRecordDao | `findUploadedDocIds(folderUri): List<String>` | `SELECT document_id … WHERE folder_uri=? AND status='UPLOADED'`（一覧から除外する対象） |
| PhotoRecordDao | `findByDoc(folderUri, documentId)` | 一意インデックスで 1 件取得する |
| PhotoRecordDao | `upsertPending(...)` | なければ INSERT（PENDING）。あれば `last_run_id`・`updated_at` を更新し、状態が FAILED なら PENDING に戻す（トランザクション内で行う） |
| PhotoRecordDao | `findById(id)` | 1 件取得する |
| PhotoRecordDao | `saveClassification(id, label, confidence, capturedAt, modelName, s3Key, now)` | 分類結果・撮影日時・キーを保存する |
| PhotoRecordDao | `markUploaded(id, attempts, now)` | UPLOADED にし、エラーを消し、`attempt_count` に今回の試行回数（成功した試行を含む）を加える |
| PhotoRecordDao | `markFailed(id, code, message, attempts, now)` | FAILED にし、エラー（500 文字まで）を記録し、`attempt_count` に加える |
| BatchRunDao | `insert` / `insertIfAbsent`（IGNORE） | 実行記録を作る。ワーカーは、スケジューラが作っていなければ作る |
| BatchRunDao | `findById(runId)` / `findActive()` | 1 件取得 / QUEUED・RUNNING のものを取得（起動時の `reconcile` 用） |
| BatchRunDao | `markRunning(runId)` | RUNNING にし、`finished_at`・`error_code` を消す（システムが止めた実行の再開にも使う） |
| BatchRunDao | `updateCounts(runId, total, uploaded, failed, unknown)` | 件数を保存する（写真 1 枚ごと） |
| BatchRunDao | `finish(runId, state, code, at)` | 実行を確定する。終了状態（SUCCEEDED・FAILED・CANCELLED）以外は受け付けない |
| BatchRunDao | `latest(): BatchRunEntity?` | `ORDER BY started_at DESC LIMIT 1` |
| BatchRunDao | `observeLatest(): Flow<BatchRunEntity?>` | 上と同じクエリの監視版。`batch_run` に書き込むたびに流れる（JS への進捗イベントの元。1-1） |
| BatchRunDao | `pruneKeepingLatest(50)` | アプリの起動時に古い実行記録を消す |

- **保持方針**: `photo_record` は削除しない（数千件規模なら容量の問題はない。1 件あたり約 0.5 KB）。
- **対象フォルダを変更した場合**: 以前のフォルダの記録は残す。同じフォルダを選び直したときに、送信済みの写真を二重に送らないようにするため。
- **マイグレーション**: スキーマを変えるときは `Migration` を必ず書く。`fallbackToDestructiveMigration` は禁止（消すと全写真が再送されるため）。

### 4-2. DataStore（`settings.preferences_pb`）

| キー | 型 | 既定値 | 備考 |
| --- | --- | --- | --- |
| `target_folder_uri` | String | なし | ツリー URI |
| `target_folder_name` | String | なし | 表示用 |
| `aws_region` | String | なし | |
| `bucket` | String | なし | |
| `base_prefix` | String | なし | 検証済みの値（先頭と末尾に `/` はない） |
| `identity_pool_id` | String | なし | |
| `confidence_threshold` | Float | 0.50 | 0.10〜0.95 |
| `cognito_identity_id` | String | なし | ID プール ID を変えたらクリアする |
| `auto_capture_enabled` | Boolean | false | 自動撮影のオン／オフ（O-05） |
| `auto_capture_labels` | String Set | 空 | 自動撮影の対象ラベル（O-05）。順序は持たないため、読み出し時にモデルの順に並べ、モデルにないラベルを除く（`SnapSortModule`） |

### 4-3. 同梱ファイル・メモリ

| 対象 | 配置 / 保持場所 | 管理方針 |
| --- | --- | --- |
| モデル一式 | `assets/models/`（`.tflite` は非圧縮。Git LFS で管理） | `ModelLoader` がメモリマップで読み込む。更新はアプリの更新で行う |
| Interpreter・入出力バッファ | `YoloClassifier`（一括処理 1 回ごとに生成） | `doWork` の終了時に `close()` する。バッファは写真ごとには確保しない |
| Interpreter・入出力バッファ（自動撮影） | `YoloDetector`（`FrameAnalyzer` が持つ。自動撮影を始めるたびに生成） | 自動撮影の停止・カメラの停止・ビューの破棄で、解析スレッドで `close()` する |
| Bitmap | `PhotoProcessor` のローカル変数 | 推論後すぐに `recycle()` する |
| Bitmap（自動撮影） | `FrameAnalyzer.analyze` のローカル変数（`toBitmap()` と回転後の 2 枚、各 約 1.2 MB） | 推論後すぐに `recycle()` する。間引き（最大 5 フレーム/秒）で確保の量を抑える |
| 一時認証情報 | `CognitoCredentialsProvider` のメモリ上だけ | プロセスの終了で消える |

### 4-4. AndroidManifest（抜粋）

```xml
<uses-permission android:name="android.permission.CAMERA"/>
<!-- カメラは必須にしない。カメラのない端末でも、フォルダの一括処理のために入れられる -->
<uses-feature android:name="android.hardware.camera.any" android:required="false"/>
<uses-permission android:name="android.permission.INTERNET"/>
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"/>
<uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC"/>
<uses-permission android:name="android.permission.POST_NOTIFICATIONS"/>
<application android:allowBackup="false" android:usesCleartextTraffic="false" ...>
  <service android:name="androidx.work.impl.foreground.SystemForegroundService"
           android:foregroundServiceType="dataSync" tools:node="merge"/>
</application>
```

---

## 5. 各種一覧

### 5-1. パラメータ一覧

#### 5-1-1. 固定パラメータ（コード定数）

| パラメータ | 値 | 定義箇所 |
| --- | --- | --- |
| UNIQUE_WORK_NAME | `snapsort-batch` | BatchScheduler |
| NOTIFICATION_CHANNEL_ID | `batch` | BatchNotifications |
| SUPPORTED_MIME | `image/jpeg`, `image/png`。API 28 以上では `image/heic`, `image/heif` も対象。0 バイトのファイルは対象にしない（保存中の撮影ファイル） | FolderScanner |
| DECODE_MIN_LONG_SIDE | 640 | ImageLoader |
| LETTERBOX_PAD | 114/255 | Letterbox |
| NUM_THREADS | 4（CPU。GPU Delegate は MVP では使わない） | ModelLoader |
| UNKNOWN_LABEL | `unknown` | LabelDecider |
| UPLOAD_MAX_ATTEMPTS | 4（初回 + 再試行 3 回） | RetryPolicy |
| UPLOAD_BACKOFF | 1s, 2s, 4s × ジッター 0.8〜1.2 | RetryPolicy |
| CREDENTIALS_REFRESH_MARGIN | 5 分 | CognitoCredentialsProvider |
| S3_KEY_UID_LENGTH | 12 | S3KeyBuilder |
| ORIGINAL_NAME_MAX | 100 | S3KeyBuilder |
| SOURCE_CODE_URL | `https://github.com/tthogho1/snapsort` | `src/constants.ts`（設定画面のモデル情報の欄に表示する。RN 側の定数） |
| BATCH_RUN_KEEP | 50 | BatchRunDao |
| CAMERA_FILE_PREFIX | `SNAP_` + `yyyyMMdd_HHmmss`（拡張子 `jpg`、MIME `image/jpeg`） | CaptureFileNamer |
| MAX_NAME_ATTEMPTS | 100（同名を避けて `_1`, `_2`… を試す上限） | SafFolderAccess |
| FRAMES_TO_FIRE | 2（自動撮影: 対象がこのフレーム数続けて写ったら撮る） | AutoCaptureTrigger |
| FRAMES_TO_REARM / REARM_MILLIS | 3 フレーム / 2000 ms（自動撮影: 撮影後、対象がこの両方を満たして写らなくなったら次を撮れる） | AutoCaptureTrigger |
| MIN_INTERVAL_MS | 200（自動撮影: 解析するフレームの最小間隔。最大 5 フレーム/秒） | FrameAnalyzer |
| ANALYSIS_SIZE | 640×480 に近い解像度（解析用フレーム。RGBA_8888） | SnapCameraView |
| CAMERA_MODEL_THREADS | 2（自動撮影用モデルの CPU スレッド数。プレビューと一括処理に CPU を残す） | ServiceLocator |
| SAVING_TIMEOUT_MS | 15000（撮影の結果が来ない場合に、撮影ボタンの「保存しています…」を解除するまでの時間） | CameraScreen |
| HTTP_TIMEOUT | 接続 10 秒 / 読み書き 60 秒 | S3ClientFactory |

#### 5-1-2. 利用者が設定するパラメータ（設定画面）と入力チェック

| 項目 | フィールド名 | 必須 | 検証ルール | エラーコード |
| --- | --- | --- | --- | --- |
| 対象フォルダ | `targetFolderUri` | ○ | 設定済みで、永続権限が有効 | `V_FOLDER_REQUIRED` |
| リージョン | `awsRegion` | ○ | `^[a-z]{2}(-[a-z]+)+-\d$` | `V_REGION_FORMAT` |
| バケット名 | `bucket` | ○ | 3〜63 文字、`^[a-z0-9][a-z0-9.-]*[a-z0-9]$`、`..` を含まない、IP アドレスの形でない | `V_BUCKET_FORMAT` |
| ベースフォルダ | `basePrefix` | ○ | 前後の空白は除去する。1〜200 文字、`^[A-Za-z0-9!_.*'()/-]+$`。先頭・末尾の `/`、`//`、`..` 区間、`\`、制御文字は不可 | `V_PREFIX_FORMAT` |
| ID プール ID | `identityPoolId` | ○ | `^[a-z]{2}(-[a-z]+)+-\d:[0-9a-f-]{36}$` | `V_POOL_FORMAT` |
| ID プールのリージョン | — | ○ | ID プール ID の `:` より前が `awsRegion` と一致する | `V_POOL_REGION_MISMATCH` |
| しきい値 | `confidenceThreshold` | ○ | 0.10〜0.95 | `V_THRESHOLD_RANGE` |
| 必須項目の共通エラー | 各項目 | — | 空文字 | `V_REQUIRED` |

### 5-2. コード一覧

#### 5-2-1. 状態コード

| 区分 | 値 | 意味 |
| --- | --- | --- |
| PhotoStatus | `PENDING` | 処理中、または処理途中で中断した（次回の対象） |
| | `UPLOADED` | 送信済み（次回の対象外） |
| | `FAILED` | 失敗した（次回の対象） |
| RunState | `QUEUED` / `RUNNING` / `SUCCEEDED` / `FAILED` / `CANCELLED` | 一括処理の状態 |

#### 5-2-2. エラーコード

| コード | 範囲 | 発生箇所 | 説明 | 再送の対象 |
| --- | --- | --- | --- | --- |
| `SETTINGS_INCOMPLETE` | 処理全体 | BatchWorker | 必須の設定がない | — |
| `FOLDER_PERMISSION_LOST` | 処理全体 / 撮影 | BatchWorker, SnapCameraView | フォルダの権限が失われた、またはフォルダが消えた | — |
| `MODEL_INVALID` | 処理全体 | ModelLoader | モデル・ラベル・`model.json` の不整合、または読み込みの失敗 | — |
| `DECODE_ERROR` | 写真 | ImageLoader | 画像を読み込めない（破損・非対応・メモリ不足） | ○（次回も同じ結果の可能性が高い） |
| `INFERENCE_ERROR` | 写真 | YoloClassifier | 推論中の例外 | ○ |
| `FILE_NOT_FOUND` | 写真 | S3Uploader | 一覧を取った後にファイルが消えた | ○（次回の一覧に出なければ処理されない） |
| `NETWORK_UNAVAILABLE` | 写真 | S3Uploader | 接続がない | ○ |
| `CREDENTIALS_ERROR` | 写真 | CognitoCredentialsProvider | 一時認証情報を取得できない（ID プール ID の誤り、ゲストアクセスが無効） | ○ |
| `UPLOAD_NETWORK_ERROR` | 写真 | S3Uploader | 再試行しても通信エラーだった | ○ |
| `UPLOAD_SERVER_ERROR` | 写真 | S3Uploader | 再試行しても 5xx・スロットリングだった | ○ |
| `UPLOAD_FORBIDDEN` | 写真 | S3Uploader | 403（IAM ポリシー・ベースフォルダの不一致） | ○ |
| `UPLOAD_BUCKET_ERROR` | 写真 | S3Uploader | バケットがない、またはリージョンが違う | ○ |
| `UPLOAD_UNKNOWN_ERROR` | 写真 | S3Uploader | 上記以外 | ○ |
| `E_BATCH_RUNNING` | TurboModule | saveSettings | 一括処理中は保存できない | — |
| `E_PICK_FAILED` | TurboModule | pickTargetFolder | フォルダ選択画面を開けない、または権限を取得できない | — |
| `E_NO_ACTIVITY` | TurboModule | pickTargetFolder | Activity がない | — |
| `E_FOLDER_NOT_SET` | 撮影 | SnapCameraView | 対象フォルダが未設定 | — |
| `E_CAMERA_UNAVAILABLE` | 撮影 | SnapCameraView | カメラのバインドに失敗した | — |
| `E_CAPTURE_FAILED` | 撮影 | PhotoCapturer, SnapCameraView | 撮影・保存に失敗した。ファイルを作れなかった、空いている名前がない、前の撮影を保存中に撮影を求められた場合も含む | — |
| `E_UNEXPECTED` | 共通 | 全体 | 想定外の例外 | — |

- 失敗した写真は、すべて次回の一括処理で再び対象になる（F-07）。MVP では、再試行回数の上限による打ち切りはしない。

#### 5-2-3. 分類ラベル

- 正本は `assets/models/labels.txt`（COCO 80 クラス: `person`, `bicycle`, `car`, … `toothbrush`）と、予約語の `unknown`。
- 独自モデルに差し替えた場合は、その `labels.txt` が正本になる。ラベルに `unknown` を含めることは禁止（`ModelLoader` で `MODEL_INVALID` にする）。

### 5-3. メッセージ一覧（`src/messages.ts`）

| ID | 種別 | 表示内容 | 表示タイミング |
| --- | --- | --- | --- |
| MSG-001 | 案内 | 対象フォルダと S3 の設定を行ってください | ホームで設定が不足しているとき |
| MSG-002 | 案内 | 撮影するには、設定画面で保存先フォルダを選んでください | カメラで対象フォルダが未設定のとき |
| MSG-003 | 情報 | 写真を分類しています（{processed} / {total}） | 一括処理中 |
| MSG-004 | 情報 | 完了しました。送信 {uploaded} 件（うち unknown {unknown} 件）、失敗 {failed} 件 | SUCCEEDED |
| MSG-005 | 情報 | 未処理の写真はありませんでした | SUCCEEDED かつ total = 0 |
| MSG-006 | 情報 | 中断しました。送信 {uploaded} 件、失敗 {failed} 件 | CANCELLED |
| MSG-007 | 情報 | 失敗した写真は、次回の処理で再送します | failed > 0 のとき（MSG-004 / 006 に添える） |
| MSG-010 | エラー | 設定が不足しているため、処理できませんでした | `SETTINGS_INCOMPLETE` |
| MSG-011 | エラー | 対象フォルダにアクセスできません。設定画面でフォルダを選び直してください | `FOLDER_PERMISSION_LOST` |
| MSG-012 | エラー | 分類モデルを読み込めませんでした。アプリを再インストールしてください | `MODEL_INVALID` |
| MSG-020 | 情報 | 保存しました（次回の処理で分類・送信します）: {fileName} | 撮影の成功（`savedPhotoMessage(fileName)`） |
| MSG-021 | エラー | 撮影に失敗しました。もう一度お試しください | `E_CAPTURE_FAILED` |
| MSG-022 | エラー | カメラを使用できません。設定でカメラの権限を許可してください | 権限の拒否、`E_CAMERA_UNAVAILABLE` |
| MSG-023 | 情報 | 自動で撮影しました（{label}）: {fileName} | 自動撮影の成功（`autoSavedPhotoMessage(label, fileName)`） |
| MSG-024 | 情報 | 自動撮影: 対象が写るのを待っています | 自動撮影の状態 `watching` |
| MSG-025 | 情報 | 自動撮影: 撮影しました。対象が画面から外れると、次の撮影を待ちます | 自動撮影の状態 `waiting` |
| MSG-026 | 情報 | 自動撮影: 準備しています… | 自動撮影の状態 `loading` |
| MSG-027 | 案内 | 自動撮影する対象を選んでください | 対象ラベルが 0 件のとき |
| MSG-028 | エラー | 自動撮影の設定を保存できませんでした | `saveAutoCaptureSettings` の失敗 |
| MSG-029 | 情報 | 自動撮影: 保存しています… | 自動撮影の状態 `saving` |
| MSG-030 | 情報 | 設定を保存しました | 保存の成功 |
| MSG-031 | エラー | 処理中は設定を変更できません | `E_BATCH_RUNNING` |
| MSG-032 | 情報 | 接続できました | testConnection 成功 |
| MSG-033 | エラー | 接続できませんでした。リージョンと ID プール ID を確認してください | testConnection 失敗 |
| MSG-034 | エラー | フォルダを選択できませんでした | `E_PICK_FAILED` / `E_NO_ACTIVITY` |
| MSG-040 | 入力エラー | 入力してください | `V_REQUIRED` |
| MSG-041 | 入力エラー | リージョンの形式が正しくありません（例: ap-northeast-1） | `V_REGION_FORMAT` |
| MSG-042 | 入力エラー | バケット名の形式が正しくありません | `V_BUCKET_FORMAT` |
| MSG-043 | 入力エラー | 使用できない文字が含まれています。先頭と末尾の「/」は不要です | `V_PREFIX_FORMAT` |
| MSG-044 | 入力エラー | ID プール ID の形式が正しくありません | `V_POOL_FORMAT` |
| MSG-045 | 入力エラー | ID プールのリージョンが、AWS リージョンと一致しません | `V_POOL_REGION_MISMATCH` |
| MSG-046 | 入力エラー | 0.10〜0.95 の範囲で指定してください | `V_THRESHOLD_RANGE` |
| MSG-047 | 入力エラー | 対象フォルダを選択してください | `V_FOLDER_REQUIRED` |
| MSG-099 | エラー | 予期しないエラーが発生しました | `E_UNEXPECTED` |

- **通知**（フォアグラウンドサービス）: タイトルは「snapsort」、本文は MSG-003 と同じ。終了時に通知を消す。

---

## 6. 外部インターフェース設計

### 6-1. React Native ⇔ Kotlin（Codegen 仕様の正本）

```ts
// src/specs/NativeSnapSort.ts
import type { TurboModule } from 'react-native';
import { TurboModuleRegistry } from 'react-native';

export type Settings = {
  targetFolderUri: string | null; targetFolderName: string | null;
  awsRegion: string | null; bucket: string | null; basePrefix: string | null;
  identityPoolId: string | null; confidenceThreshold: number;
};
// Codegen は Omit などのユーティリティ型を受け付けないため、すべて書き下す。
export type SettingsInput = {
  awsRegion: string | null; bucket: string | null; basePrefix: string | null;
  identityPoolId: string | null; confidenceThreshold: number;
};
// field は SettingsInput のキー名か targetFolderUri、code は V_* コード
export type FieldError = { field: string; code: string };
export type SaveResult = { ok: boolean; errors: FieldError[] };
export type FolderInfo = { uri: string; name: string };
export type ConnectionResult = { ok: boolean; errorCode: string | null };
export type ModelInfo = { name: string; version: string; numClasses: number; inputSize: number };
export type AutoCaptureSettings = { enabled: boolean; labels: string[] };  // O-05
export type BatchStatus = {
  runId: string; state: string;   // RunState
  total: number; processed: number; uploaded: number; failed: number; unknown: number;
  startedAt: string; finishedAt: string | null; errorCode: string | null;  // ISO 8601
};

export interface Spec extends TurboModule {
  getSettings(): Promise<Settings>;
  saveSettings(input: SettingsInput): Promise<SaveResult>;
  pickTargetFolder(): Promise<FolderInfo | null>;
  testConnection(): Promise<ConnectionResult>;
  getModelInfo(): Promise<ModelInfo>;
  getModelLabels(): Promise<string[]>;                                     // O-05。クラス ID の順
  getAutoCaptureSettings(): Promise<AutoCaptureSettings>;                  // O-05。モデルにないラベルは除く
  saveAutoCaptureSettings(input: AutoCaptureSettings): Promise<AutoCaptureSettings>; // O-05。保存した値を返す
  startBatch(): Promise<string>;
  cancelBatch(): Promise<void>;
  getBatchStatus(): Promise<BatchStatus | null>;
  addListener(eventName: string): void;      // 'onBatchProgress'
  removeListeners(count: number): void;
}
export default TurboModuleRegistry.getEnforcing<Spec>('SnapSort');
```

```ts
// src/specs/SnapCameraViewNativeComponent.ts
// RN 0.88 は react-native/Libraries/... の深い import を拒否するため、最上位から import する
import type { CodegenTypes, HostComponent, ViewProps } from 'react-native';
import { codegenNativeCommands, codegenNativeComponent } from 'react-native';

// trigger は 'manual' | 'auto'。label は自動撮影のきっかけになったラベル（O-05）
export type CaptureResult = Readonly<{
  ok: boolean; fileName: string | null; errorCode: string | null; trigger: string; label: string | null;
}>;
export type CameraError = Readonly<{ code: string; message: string }>;
export type CameraReadyChange = Readonly<{ ready: boolean }>;
// state は 'off' | 'loading' | 'watching' | 'saving' | 'waiting' | 'error'（O-05）
export type AutoCaptureStatus = Readonly<{ state: string; errorCode: string | null }>;
export interface NativeProps extends ViewProps {
  active: boolean;
  autoCapture?: CodegenTypes.WithDefault<boolean, false>;                  // O-05
  targetLabels?: ReadonlyArray<string>;                                    // O-05
  threshold?: CodegenTypes.WithDefault<CodegenTypes.Float, 0.5>;           // O-05。設定のしきい値
  onCaptureResult?: CodegenTypes.DirectEventHandler<CaptureResult>;
  onCameraError?: CodegenTypes.DirectEventHandler<CameraError>;
  onCameraReadyChange?: CodegenTypes.DirectEventHandler<CameraReadyChange>;
  onAutoCaptureStatus?: CodegenTypes.DirectEventHandler<AutoCaptureStatus>; // O-05
}
type ComponentType = HostComponent<NativeProps>;
interface NativeCommands { takePhoto: (viewRef: React.ElementRef<ComponentType>) => void; }
export const Commands: NativeCommands = codegenNativeCommands<NativeCommands>({ supportedCommands: ['takePhoto'] });
export default codegenNativeComponent<NativeProps>('SnapCameraView') as ComponentType;
```

- `takePhoto` 1 回に対して `onCaptureResult` を必ず 1 回だけ返す（1-6）。`onCameraError` は、カメラを起動できなかったときに送る。`onCameraReadyChange` は、カメラの状態が `OPEN` になったとき（`ready=true`）と、`OPEN` でなくなったとき・解放したとき（`ready=false`）に、変化があった場合だけ送る。`CameraError.message` は調査用で、画面には `code` から引いた文言だけを出す。
- 自動撮影（O-05）の `onCaptureResult` は、撮影を始められた場合だけ 1 回送る（`trigger='auto'`）。撮影を始められなかった自動撮影は送らない（1-8）。`onAutoCaptureStatus` は状態が変わったときだけ送り、ビューの破棄時は送らない。

- **`processed` の定義**: `uploaded + failed` とする。
- **`unknown`**: `uploaded` の内数。
- **`startedAt` / `finishedAt`**: 端末のタイムゾーン付きの ISO 8601 で返す。
- `pickTargetFolder` が保存するのはフォルダだけ。`saveSettings` はフォルダを扱わない。
- `saveSettings` が返す `FieldError.field` は、`SettingsInput` のキー名と一致させる。対象フォルダがない場合だけ `targetFolderUri`（`V_FOLDER_REQUIRED`）を返す。
- `pickTargetFolder` は、選択を取り消したら `null` を返す。一括処理の実行中は `E_BATCH_RUNNING` で reject する。
- `getBatchStatus` は、実行記録が 1 件もなければ `null` を返す。

### 6-2. Amazon Cognito ID プール

| 項目 | 内容 |
| --- | --- |
| エンドポイント | `https://cognito-identity.{region}.amazonaws.com/`（AWS SDK for Kotlin `CognitoIdentityClient`） |
| 操作 | `GetId { IdentityPoolId }` → `IdentityId`<br>`GetCredentialsForIdentity { IdentityId }` → `Credentials { AccessKeyId, SecretKey, SessionToken, Expiration }`（拡張フロー） |
| 認証 | 両 API とも署名は不要。クライアントは匿名の認証情報で構成する（実装時に SDK の動作を確認する） |
| ID プールの設定 | ゲストアクセス（未認証 ID）を有効にする。未認証ロール = `snapsort-guest-role`。Basic（クラシック）フローは無効 |
| エラー処理 | `ResourceNotFoundException`: ID を再取得する（1-5）<br>`NotAuthorizedException` / `InvalidParameterException`: `CREDENTIALS_ERROR`<br>`TooManyRequestsException` / `IOException` / 5xx: 再試行の対象 |

### 6-3. Amazon S3

| 項目 | 内容 |
| --- | --- |
| エンドポイント | 仮想ホスト形式 `https://{bucket}.s3.{region}.amazonaws.com/{key}`（`S3Client`、`forcePathStyle=false`） |
| 操作 | `PutObject`（単一 PUT。写真は 5 GB 未満を前提とする） |
| リクエスト | `Bucket`、`Key`（4-3 / 2-5）、`ContentType`（SAF の MIME）、`ContentLength`（SAF の SIZE。SIZE が取れない場合は、メモリに読み込まずにストリームを一度最後まで読んで長さを数え、開き直してから送る）、`Body = InputStream.asByteStream(contentLength)`、`Metadata`（basic-design FILE-03） |
| 認証 | `CognitoCredentialsProvider` による SigV4 署名 |
| バケットの設定 | Block Public Access をすべて ON、オブジェクト所有者 = バケット所有者の強制（ACL 無効）、デフォルト暗号化は SSE-S3、ライフサイクルルールの設定を推奨（運用者が判断） |
| 未認証ロールのポリシー | basic-design 7-3 のとおり（`s3:PutObject` を `arn:aws:s3:::{bucket}/{basePrefix}/*` に限る） |
| 信頼ポリシー | `Principal: {Federated: cognito-identity.amazonaws.com}`、`Action: sts:AssumeRoleWithWebIdentity`、`Condition: StringEquals aud={poolId}`、`ForAnyValue:StringLike amr=unauthenticated` |
| エラー処理 | 1-4 と 5-2-2 のとおり |

### 6-4. Storage Access Framework（端末のフォルダ）

| 項目 | 内容 |
| --- | --- |
| フォルダ選択 | `Intent.ACTION_OPEN_DOCUMENT_TREE` → `takePersistableUriPermission(uri, FLAG_GRANT_READ_URI_PERMISSION or FLAG_GRANT_WRITE_URI_PERMISSION)` |
| 一覧 | `DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, getTreeDocumentId(treeUri))` を、`COLUMN_DOCUMENT_ID, DISPLAY_NAME, MIME_TYPE, SIZE, LAST_MODIFIED` で照会する。`MIME_TYPE_DIR` は除外する |
| 読み取り | `buildDocumentUriUsingTree(treeUri, documentId)` → `ContentResolver.openInputStream` |
| 撮影の保存 | `DocumentsContract.createDocument(resolver, parentDocUri, "image/jpeg", name)` → `openOutputStream(uri, "w")`。事前の一覧はしない。作成後に `COLUMN_DISPLAY_NAME` を照会し、希望の名前と違えば（同名があり、プロバイダが `name (1).jpg` などの別名にした）そのファイルを消して `SNAP_…_1.jpg`, `_2` … を試す（最大 100 回） |
| 権限の確認 | `contentResolver.persistedUriPermissions` に treeUri があり、一括処理では読み取り、撮影では書き込みが許可されていること |
| 制約 | Android 11 以上では、ストレージのルートや `Download` フォルダ自体は選べない（OS の制約）。`DCIM` 配下のサブフォルダ、または利用者が作ったフォルダを選ぶ |

### 6-5. CameraX

| 項目 | 内容 |
| --- | --- |
| ユースケース | `Preview`（`PreviewView`。`COMPATIBLE` モード＝TextureView で、React のレイアウトの中に収める。`FILL_CENTER`）+ `ImageCapture`（`CAPTURE_MODE_MINIMIZE_LATENCY`）+ `ImageAnalysis`（O-05。`STRATEGY_KEEP_ONLY_LATEST`、`OUTPUT_IMAGE_FORMAT_RGBA_8888`、640×480 に近い解像度。常にバインドし、analyzer は自動撮影の間だけ設定する）。背面カメラだけ（前面カメラ・フラッシュ・ズームは扱わない） |
| 解析フレーム（O-05） | `ImageProxy.toBitmap()` の後、`imageInfo.rotationDegrees` だけ回転して正立させてから推論する（縦持ちでは通常 90 度。2026-12-20 にエミュレータで 480×640 の正立画像になることと、PC の YOLO と同じ検出結果になることを確認した） |
| ライフサイクル | `active=true` で `bindToLifecycle`、`false` または Activity の停止で `unbindAll`。バインド後は `cameraInfo.cameraState`（LiveData）を Activity のライフサイクルで監視し、`OPEN` かどうかを `onCameraReadyChange` で送る。監視開始時に LiveData が渡す直前の状態は使わず（再バインド直後は前回の `OPEN` が残っているため）、以後の変化だけで判定する。解放時に監視を外す。`ProcessCameraProvider.getInstance` の完了通知は、最新の `bind` のものだけを使う（`bind`・`unbind` のたびに世代を進め、古い通知は無視する。タブを離れてすぐ戻ったときに二重にバインドしないため） |
| 保存 | `ImageCapture.OutputFileOptions.Builder(outputStream)`。EXIF の回転・撮影日時は CameraX が書き込む |
| エラー処理 | バインドの失敗: `onCameraError(E_CAMERA_UNAVAILABLE)`。画面は「カメラを再起動」ボタンを出し、押されたらビューを作り直す（タブに戻ったときも再起動する）<br>撮影の失敗: `onCaptureResult(ok=false, E_CAPTURE_FAILED)` |
| レイアウト | React はネイティブビューの子を配置しないため、`requestLayout` で `PreviewView` を自分で measure・layout する |

### 6-6. 推論モデル（YOLO26n / LiteRT）

| 項目 | 内容 |
| --- | --- |
| 取得方法 | `tools/` で `uv run python export_model.py` を実行する。中身は `YOLO("yolo26n.pt").export(format="litert", imgsz=640, nms=False)`（FP32）。生成物を `assets/models/yolo26n.tflite` と `labels.txt` に置き（Git LFS で管理する）、`model.json` と形状が一致するかを検査する。<br>注意: `nms=False` を省くと、出力は NMS 前の `[1, 84, 8400]` になる。torch 2.14 と torchao 0.18 の組み合わせでは、`litert_torch` を先に import しないと書き出しが失敗するため、スクリプト内で対処している |
| 入力（確定） | `[1, 3, 640, 640]` float32 RGB 0〜1（`inputLayout=NCHW`）。2026-12-05 に実物で確認した |
| 出力（確定） | `[1, 300, 6]` float32: `x1, y1, x2, y2, score, classId`（`outputFormat=end2end_xyxy_conf_cls`）。bbox はピクセル単位（0〜640）。classId は float で返るため丸めて使う。2026-12-05 に実物で確認した。<br>Python での確認結果: バスの画像 → `bus` 0.925、人物の画像 → `person` 0.90 |
| 起動時の検証 | `ModelLoader` で、次の 3 点を確かめる。不一致なら `MODEL_INVALID`。<br>・入力の形状と dtype が、`inputSize`・`inputLayout`・FLOAT32 と一致する<br>・出力の形状が `[1, maxDetections, 6]`（FLOAT32）である<br>・`labels.txt` が空でなく、空行も `unknown` も含まない<br>NMS 不要の出力ではテンソルからクラス数を読み取れないため、ラベル数とクラス数の一致は検証しない。ラベル範囲外のクラス ID は、`YoloOutputParser` で行ごとに捨てる |
| `model.json` の値の検証 | `ModelConfig.parse` で次を確かめる。違反すれば `MODEL_INVALID`。<br>・未知のキーは許さない<br>・`name`・`version` は空白だけでない<br>・`modelFile`・`labelsFile` は assets/models 直下のファイル名（空でなく、`..`・`/`・`\` を含まない）<br>・`inputSize`・`maxDetections` は JSON の数値（`"640"` のような文字列は許さない。2026-12-05 利用者決定）<br>・`inputSize` は 32〜4096<br>・`maxDetections` は 1〜10000<br>・`inputLayout` は `NCHW` / `NHWC`、`outputFormat` は `end2end_xyxy_conf_cls` |
| ランタイム | LiteRT 2.4.1 の Interpreter（`org.tensorflow.lite.Interpreter`。CPU、`numThreads=4`）。XNNPACK は既定で有効。LiteRT 2.x は Kotlin 2.4 でビルドされているため、アプリの Kotlin も 2.4.10 にしている |
| **ライセンス** | Ultralytics YOLO26 は **AGPL-3.0**。**アプリのソースコードを AGPL-3.0 で公開する方針に決定した**（U-01、2026-12-05）。リポジトリのルートに `LICENSE`（AGPL-3.0 の全文）を置く。アプリの設定画面（モデル情報の欄）に、ライセンス名（AGPL-3.0）とソースコードの公開先 URL（`https://github.com/tthogho1/snapsort`）を表示する。依存ライブラリのライセンスが AGPL-3.0 と両立するかを、配布前に確認する |

---

## 7. 画面コンポーネント設計

### 7-1. 画面遷移

basic-design 2-2 のとおり（下部タブ: `Home` / `Camera` / `Settings`。初期表示は `Home`）。`Camera` タブの `unmountOnBlur` は使わず、`useIsFocused()` で `SnapCameraView.active` を切り替える。

### 7-2. 画面ごとのコンポーネント

| 画面 | コンポーネント構成 | 状態・ロジック |
| --- | --- | --- |
| HomeScreen | `SetupBanner`（MSG-001、設定画面へ移るボタン）／`Text` 対象フォルダ名／`Button` 開始／`ProgressPanel`（ProgressBar、件数、中断ボタン）／`LastRunSummary`（MSG-004〜007・010〜012） | `useSettings().isComplete`、`useBatch()`、`useToast()`。開始ボタンは `!isComplete \|\| isRunning` のとき押せない。開始前に `PermissionsAndroid.request(POST_NOTIFICATIONS)` を呼ぶ（API 33 以上。結果に関係なく続ける）。中断ボタンは押したら、その実行の間は押せなくする。開始・中断の失敗はトーストで出す |
| CameraScreen | `SnapCameraView`（プレビュー領域）／`Toast`（MSG-020〜023。プレビューの上に重ね、撮影ボタンには重ねない）／`SetupBanner`（MSG-002）／自動撮影の行（`Switch`・「対象を選ぶ」ボタン）・対象ラベルの表示（MSG-027）・自動撮影の状態（MSG-024〜026・029、エラー）／「カメラを再起動」ボタン（`onCameraError` の後だけ）／撮影ボタン／`LabelPicker`／`CameraPermissionPrompt`（権限がないとき） | `active = 権限あり && useIsFocused() && useForeground()`。`autoOn = 保存値 enabled && 対象ラベルあり && フォルダ設定済み && 設定の読み込み完了`。`SnapCameraView` に `autoCapture=autoOn`・`targetLabels`・`threshold`（設定のしきい値、未読込なら `THRESHOLD_DEFAULT`）を渡す。自動撮影の状態は `onAutoCaptureStatus` で更新し、`active` か `autoOn` が false になったら `off` に戻す。`trigger='auto'` の `onCaptureResult` は `saving` を解除しない。撮影ボタンは、`active` でない・カメラが準備完了でない（`cameraReady`。`onCameraReadyChange` で更新し、`active=false`・起動失敗・再起動で `false` に戻す）・設定の読み込み中・フォルダ未設定・`saving`・自動撮影の保存中（状態 `saving`）・カメラの起動失敗のときは押せない。`ready=true` を受けたら起動失敗の表示も解除する。`saving` は `onCaptureResult` を受けたら解除する（来なければ `SAVING_TIMEOUT_MS` で解除） |
| LabelPicker（O-05） | `Modal`（全画面。上下はシステムバーの領域を空ける）／絞り込みの `TextInput`／ラベルのチェックボックスの一覧（`FlatList`）／選んだ件数／「キャンセル」「決定」 | 開いたときだけ、保存済みの選択から始める（開いている間に保存値が変わっても、選択を消さない）。絞り込みは大文字小文字を区別しない部分一致。「決定」はモデルの順で返す |
| CameraPermissionPrompt | MSG-022 ／「カメラを許可する」（`denied`）または「設定を開く」（`blocked`、`Linking.openSettings()`） | `checking` の間は何も出さない |
| SettingsScreen | フォルダ行（名前 + 「フォルダを選択」）／`FieldInput` × 4（リージョン・バケット・ベースフォルダ・ID プール ID）／`ThresholdSlider`／接続テストボタン／保存ボタン／モデル情報 | 入力はローカルの state で持つ。保存済みの値で入力欄を埋め直すのは、未保存の変更（`dirty`）がないときだけ（タブを移っても入力は消えない）。項目を編集したら、その項目のエラーを消す。保存時は `saveSettings` の `errors` を項目の下に表示する（MSG-040〜047）。一括処理中は保存ボタンと「フォルダを選択」を押せない（`useBatch().isRunning`）。接続テストは保存済みの設定で行うため、`dirty` の間は押せない。結果は `useToast()` のトーストで出す |

- `Toast` は画面の下部に重ねて表示する（`position: absolute`）。`ScrollView` の外に置く。中に置くと、スクロールした状態では見えないため。3 秒で消える。

### 7-3. フックの仕様

- **`useBatch()`**
  - マウント時に `onBatchProgress` を購読してから、`getBatchStatus()` で初期値を取る。初期値の取得より先にイベントを受けていたら、イベントの値を優先する（遅い初期取得で新しい状態を上書きしない）。
  - `isRunning = state ∈ {QUEUED, RUNNING}`。
  - `start()` は `startBatch()` を呼ぶ。`cancel()` は `cancelBatch()` を呼ぶ。
- **`useSettings()`**
  - フォーカスが当たるたびに `getSettings()` を呼ぶ。
  - `isComplete` は、`targetFolderUri`・`awsRegion`・`bucket`・`basePrefix`・`identityPoolId` がすべて null でないこと。
  - 権限の有効性はネイティブ側で判定し、処理全体の失敗（MSG-011）として返す。
- **`useToast()`**: `toast`・`notify(text, kind)`・`showError(e)`（reject の `code` を 5-3 の文言にする）・`hide()`。トーストの ID は連番で、同じ文言でも表示し直す。
- **`useCameraPermission()`**: `PermissionsAndroid.check` / `request(CAMERA)`。`never_ask_again` は `blocked` として扱う。
  - 初めて前面に出たときに確認し、なければ 1 回だけ要求する。以後、前面に戻るたびに確認だけ行う（OS の設定で許可された場合に反映するため。勝手に要求し直さない）。
  - `request()` の失敗（表示する Activity がないなど）は `denied` にする。
- **`useForeground()`**: `AppState` が `active` の間 true。カメラ画面と `useCameraPermission` が使う。
- **`useAutoCapture()`**（O-05）
  - フォーカスが当たるたびに `getModelLabels()` と `getAutoCaptureSettings()` を読む。読み込みの間に保存を行っていたら、読んだ値で上書きしない。
  - `setEnabled(on)` / `setLabels(labels)` は、表示をすぐ切り替えてから `saveAutoCaptureSettings()` を呼ぶ。保存は呼んだ順に 1 件ずつ行う（ネイティブ側はスレッドプールで動くため、並べないと順番が入れ替わりうる）。最新の呼び出しの結果だけを反映する。失敗したら直前の保存値に戻し、false を返す（画面が MSG-028 を出す）。
  - `setLabels([])` は自動撮影もオフにする。

---

## 8. テスト方針の概要

テストレベルと実行手段は 1 対 1 ではない。各テスト仕様書（`docs/tests/…`）で、ケースごとに実行手段を選ぶ。

| 対象 | 主な観点 | 実行手段 |
| --- | --- | --- |
| `LabelDecider`, `YoloOutputParser`, `ModelConfig` | 最大スコアの選択、しきい値の境界（ちょうど等しい・下回る）、未検出時の `unknown`、範囲外の classId、同じスコア、埋め草の行 | junit |
| `S3KeyBuilder` | 空白・記号・日本語ファイル名の置き換え、100 文字での切り詰め、`unknown`、EXIF がないときの日時 | junit |
| `SettingsValidator` | 全項目の正常値・異常値・境界値、リージョンの不一致 | junit |
| `RetryPolicy`, `UploadErrorMapper` | 待ち時間の列、例外ごとの分類（IOException / 5xx / 403 / ExpiredToken / NoSuchBucket） | junit |
| `S3Uploader`, `CognitoCredentialsProvider` | 再試行の回数、ExpiredToken で 1 回だけ再取得、ID の再取得、キャッシュの期限（SDK クライアントは MockK で置き換える） | junit |
| `PhotoProcessor`, `BatchRunner`, `BatchWorker` | 対象の絞り込み（UPLOADED を除く）、分類済み FAILED の再送で推論を省くこと、1 枚の失敗で処理全体が続くこと、取り消し（最後の 1 枚の後の取り消し、システムによる停止と再開）、件数の集計 | junit（Robolectric。`BatchRunner` は WorkManager なしで試す。`BatchWorker` は `TestListenableWorkerBuilder`）、android-instrumented |
| `BatchScheduler`, `SnapSortModule` | 二重起動の防止、QUEUED の取り消し、起動時の後始末、実行中の保存・フォルダ変更の拒否、進捗イベント（中断後の最終状態を含む） | junit（Robolectric + work-testing）、android-instrumented |
| `ImageLoader`, `Letterbox` | 縮小率、EXIF 回転、破損ファイル、PNG / HEIC | junit（Robolectric）、android-instrumented |
| `YoloClassifier` + 実モデル | テスト画像（バス・人物・何も写っていない画像）で、期待するラベル（`bus`・`person`・`unknown`）になること、1 枚 1 秒以内 | android-instrumented |
| Room の DAO / マイグレーション | 一意制約、upsert、状態遷移、古い実行記録の削除、`observeLatest` が中断後の最終状態を流すこと | android-instrumented |
| 撮影の保存（CameraX なし） | `PhotoCapturer` の手順と失敗時の削除・取り消し時の削除、`CaptureFileNamer`、`FolderScanner` の 0 バイト除外 | junit（`SafFolderAccess` はモック） |
| SAF / 撮影保存 | 連番の付与（実際のプロバイダが別名にしたときの扱い）、撮影失敗時に空ファイルを消すこと | android-instrumented |
| `TargetMatcher`, `AutoCaptureTrigger`, `FrameAnalyzer.onFrame`（O-05） | 対象の選び方（しきい値の境界、対象外が高スコア、同じスコア、範囲外の classId）、発火・再監視の条件（フレーム数と時間の境界、`busy`、`reset`・`rearm`）、状態の通知の重複排除、モデル読み込み失敗 | junit |
| `SnapCameraView` の自動撮影（O-05） | props の組み合わせによる analyzer の開始・停止、停止時のモデルの解放、止めた analyzer の遅れた通知の無視、撮影できなかった発火の `rearm`、`CaptureResultEvent` の `trigger`/`label`、`AutoCaptureStatusEvent` | junit（Robolectric） |
| 自動撮影の画面（O-05） | スイッチの有効・無効、対象ラベルの表示、状態ごとの文言、自動撮影の結果のトースト、保存の失敗、`LabelPicker` の絞り込み・決定・キャンセル、`useAutoCapture` の保存の順序 | jest |
| カメラ画面 | 権限の状態ごとの表示、フォルダ未設定の案内、撮影ボタンの有効・無効、結果の表示、再起動ボタン | jest（`SnapCameraView` は `jest.setup.js` のモック。`Commands.takePhoto` を記録し、`onCaptureResult` / `onCameraError` / `onCameraReadyChange` をテストから送る） |
| 実カメラ | プレビューの表示、撮影から保存まで | Maestro（エミュレータの仮想カメラ）／手動（実機の画質・回転） |
| 自動撮影の実カメラ（O-05） | 対象が写ったら 1 枚だけ撮ること、外れて戻ると次を撮ること、オフ・タブ移動・バックグラウンドで止まること | Maestro（エミュレータの virtualscene カメラ。CG の部屋では検出の信頼度が低いため、しきい値を下げて確認する）／手動（実機で、しきい値 0.50 のまま実物を写す） |
| RN 画面・フック | 設定不足時の案内、ボタンの有効・無効、進捗の表示、エラーコードから文言への変換、入力エラーの表示 | jest（React Native Testing Library 14 + test-renderer。TurboModule は `src/test/mockSnapSort.ts` でモックし、進捗イベントは `DeviceEventEmitter` で送る） |
| AWS 構成（Terraform） | 入力チェック（リージョン・バケット名・ベースフォルダ）、ゲストの権限が `s3:PutObject` を `{bucket}/{base_prefix}/*` に限ること、公開ブロック、任意の費用アラートと削除ルール | `terraform test`（AWS プロバイダをモック。AWS に接続しない） |
| 一連の操作 | 設定→撮影→一括処理→完了表示、再起動後の再送、中断 | Maestro（検証用バケット・ID プールを使う） |

- **テスト用データ**: `android/app/src/androidTest/assets/images/` に置く（Git LFS）。
  - 配置済み: `bus.jpg`（期待値 `bus`）、`person.jpg`（期待値 `person`）、`empty.jpg`（無地。期待値 `unknown`）。`bus.jpg` と `person.jpg` は Ultralytics 付属の画像（AGPL-3.0）。
  - 追加予定: 破損 JPEG、EXIF 回転付きの画像。
- **S3 の検証**: Maestro では、検証用バケットに送ったキーを、テスト後に AWS CLI（運用者の権限）で確認・削除する。
- **jest の設定**: React Navigation などは ESM で配布されるため、`jest.config.js` の `transformIgnorePatterns` で Babel の変換対象に含める。

---

## 9. 未確定事項・実装時の確認事項

| No | 事項 | 本書での扱い | 確認先 |
| --- | --- | --- | --- |
| U-01 | YOLO26 の AGPL-3.0 ライセンスへの対応 | **決定済み**: ソースコードを AGPL-3.0 で公開する（6-6）。公開先は `https://github.com/tthogho1/snapsort` | 利用者（プロダクトオーナー） |
| U-02 | YOLO26n を書き出した実物のテンソル形状・レイアウト | **解決済み（2026-12-05）**: 入力 `[1,3,640,640]` NCHW、出力 `[1,300,6]`（`nms=False` で書き出した場合）。6-6 に反映した | — |
| U-03 | AWS SDK for Kotlin を Android（minSdk 26）で使うときの依存設定と APK サイズ | **解決済み（2026-12-06）**: SDK 1.9.53（`s3`・`cognitoidentity`）をそのまま使う。エミュレータ（API 35）で、実際の ID プールから一時認証情報を取得し、S3 への送信が成功することを確認した。API 26 の実機での動作は未確認 | API 26 の実機は総合テストで確認する |
| U-04 | SAF の `SIZE` が取得できないプロバイダーでの送信方法 | **実装済み**: 6-3 のとおり、ストリームを一度読んで長さを数え、開き直してから送る | — |
| U-05 | 自動撮影（O-05）の、実機・しきい値 0.50 での検出と、連写防止の値（2 フレーム、2 秒） | エミュレータの CG の部屋では最大 0.17 程度しか出ないため、しきい値 0.10 で動作を確認した（2026-12-20）。実物を写したときの検出、発熱・電池、値の妥当性は実機で確認する | 実機での総合テスト |
| U-06 | ラベル選択画面で、絞り込み欄の入力後に「戻る」でキーボードを閉じた直後、最初の「決定」のタップが効かないことがある（エミュレータ） | 原因は未特定（コードの状態遷移からは見つからない）。実機で再現するかを確認する | 実機での総合テスト |
