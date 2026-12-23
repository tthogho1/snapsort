# snapsort Detailed Design

- Created: 2026-12-05
- Version: 0.3 (2026-12-21: added O-06 UI language; 1-9 and other sections; translated into English)
- Previous: 0.2 (2026-12-20: added O-05 auto-capture; 1-8 and other sections)
- Input documents: `docs/specs/requirements-definition.md`, `docs/specs/basic-design.md` (both approved)
- Structure of this document: 1. Processing sequences / 2. Class design (including module and file structure) / 3. Implementation policy (error handling, logging, prohibitions) / 4. Storage physical design / 5. Lists (parameters, codes, messages) / 6. External interface design (native module IF, AWS, SAF, CameraX, model) / 7. Screen component design / 8. Test policy overview

---

## 1. Processing sequences

### 1-1. Starting a batch and progress notification (SCR-01 → `startBatch` → BAT-01)

```mermaid
sequenceDiagram
  participant UI as HomeScreen.tsx(useBatch)
  participant TM as SnapSortModule
  participant Sch as BatchScheduler
  participant WM as WorkManager
  participant DB as BatchRunDao
  participant W as BatchWorker

  Note over TM,DB: initialize() starts subscribing to observeLatest()
  UI->>TM: startBatch()
  TM->>Sch: enqueue() (serialized with a Mutex)
  Sch->>WM: getWorkInfosForUniqueWork("snapsort-batch")
  alt Running (ENQUEUED / RUNNING)
    WM-->>Sch: Existing WorkInfo
    Sch-->>TM: Existing runId
  else Not running
    Sch->>DB: insert(run_id, state=QUEUED)
    DB-->>TM: observeLatest() reports the new row
    TM-->>UI: onBatchProgress(QUEUED)
    Sch->>WM: enqueueUniqueWork(KEEP, OneTimeWorkRequest&lt;BatchWorker&gt;)
    Sch-->>TM: New runId
  end
  TM-->>UI: resolve(runId)
  WM->>W: doWork()
  W->>DB: insertIfAbsent → markRunning
  loop For each photo processed
    W->>DB: updateCounts
    DB-->>TM: observeLatest()
    TM-->>UI: onBatchProgress(BatchStatus)
    W->>WM: setProgress / update the notification
  end
  W->>DB: finish(SUCCEEDED / FAILED / CANCELLED, finished_at)
  DB-->>TM: observeLatest()
  TM-->>UI: onBatchProgress (final state)
```

- Progress events to JS are sent from the latest row of the run records (`BatchRunDao.observeLatest()`, a Room observable query). Every write to `batch_run` (create, start, counts, finish, cleanup at startup) becomes an event.
  - On cancellation, the WorkManager state becomes CANCELLED first, and the end of the run record is written afterwards (after the photo being processed has finished). If WorkInfo changes were used as the source, the final state would never arrive, so the run record is used instead.
  - `distinctUntilChanged` drops repeated notifications with the same content, and `conflate` sends only the latest state when the JS side is slow. If sending one event fails, the subscription continues.
  - WorkManager's `setProgress` and the notification are used only for the foreground service display.
- The run record (QUEUED) is created before enqueueing, so that it appears in `getBatchStatus()` right after the start. The worker creates the record if it does not exist (`insertIfAbsent`).
- A run cancelled while still QUEUED is set to CANCELLED by `BatchScheduler.cancel()`, because the worker never runs.
- `BatchScheduler.reconcile()` is called at app startup. Run records left as QUEUED / RUNNING even though the work has finished (or does not exist) on the WorkManager side are closed as CANCELLED (cancelled in WorkManager) or FAILED (`E_UNEXPECTED`). At the same time, only the newest 50 run records are kept.
- Even if the JS side opens the screen later, it can get the current state with `getBatchStatus()`. `useBatch` subscribes first and then calls `getBatchStatus()`; if an event has already been received, the event takes priority.

### 1-2. BatchWorker.doWork (activity diagram)

```mermaid
flowchart TD
  S([doWork]) --> FG["setForeground: notification 'Classifying photos'"]
  FG --> R["batch_run: insertIfAbsent → markRunning<br/>(RUNNING; clears finished_at and error_code)"]
  R --> Cfg{Settings complete?}
  Cfg -->|No| F1[FAILED: SETTINGS_INCOMPLETE]
  Cfg -->|Yes| Perm{"Persistent permission for the target folder?"}
  Perm -->|No| F2[FAILED: FOLDER_PERMISSION_LOST]
  Perm -->|Yes| Model[ModelLoader.load → YoloClassifier]
  Model -->|Failure| F3[FAILED: MODEL_INVALID]
  Model -->|Success| Scan[FolderScanner.scan: list target MIME types directly under the folder]
  Scan --> Filter["Exclude status=UPLOADED using PhotoRecordDao<br/>(no record, PENDING and FAILED are targets)"]
  Filter --> Tot["Fix total and count from 0<br/>(the same for a resumed run). Reflect in batch_run and progress"]
  Tot --> Loop{Next photo?}
  Loop -->|None| OK[SUCCEEDED]
  Loop -->|Yes| Stop{isStopped?}
  Stop -->|Yes| Who{Stopped by the system?}
  Who -->|"No (cancelled by the user)"| C[CANCELLED]
  Who -->|Yes| Keep["Leave as RUNNING<br/>(WorkManager reruns with the same ID)"]
  Stop -->|No| P["PhotoProcessor.process<br/>(to the end with NonCancellable)"]
  P --> Cnt["Add to uploaded / failed / unknown depending on the result<br/>setProgress"]
  Cnt --> Loop
  F1 --> End
  F2 --> End
  F3 --> End
  OK --> End
  C --> End([classifier.close, finalize batch_run, Result.success])
  Keep --> End2([classifier.close, batch_run is not finalized])
```

- The WorkManager return value is `Result.success()` even when the whole batch fails. WorkManager's automatic retry is not used. The state is expressed by `batch_run.state`.
- `isStopped` is checked only before processing each photo. The photo being processed is finished to the end with `NonCancellable` before stopping. Saving the counts and finalizing the run record are also done with `NonCancellable`.
- **Reason for stopping**: if `stopReason` is `STOP_REASON_CANCELLED_BY_APP` (cancellation by `cancelBatch`), it is treated as a user cancellation and set to CANCELLED. Anything else (execution time limit, change in constraints, OS reasons) is treated as a stop by the system, and the run record is left as RUNNING. WorkManager reruns it with the same ID, `markRunning` reopens it, and the counts for that attempt start again from 0 (photos already sent are excluded from the targets).
- If the cancellation arrives after the last photo (when no unprocessed photos remain), the result is SUCCEEDED.
- On Android 12 and later, if the foreground service cannot be started from the background (`IllegalStateException` from `setForeground`), processing continues without the notification.
- In the implementation, the body of the processing is in `BatchRunner` (does not depend on WorkManager; takes a `FolderGateway` and a `RunHost`), and `BatchWorker` only bridges to WorkManager.

### 1-3. PhotoProcessor.process (one photo)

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
  P->>Dao: upsertPending(folderUri, documentId, metadata, runId)
  Dao-->>P: record
  alt record.label and s3Key already recorded (only the send failed last time)
    P->>P: Skip classification and reuse the recorded label and key
    opt The recorded key is not under the current base folder (the base folder was changed)
      P->>K: build(basePrefix, label, capturedAt, originalName)
      P->>Dao: saveClassification(new key)
    end
  else Not classified
    P->>L: load(documentUri) (downscaled decode + EXIF rotation)
    alt Load failed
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
  alt Success
    U-->>P: UploadResult.Success
    P->>Dao: markUploaded(id, attempts, now)
    P-->>W: Outcome.Uploaded(isUnknown)
  else Failure (after retries)
    U-->>P: UploadResult.Failure(code)
    P->>Dao: markFailed(code, attempt_count += number of attempts)
    P-->>W: Outcome.Failed
  end
```

- `confidence` holds the confidence of the label when a label is decided, or the maximum score of all detections when `unknown` (0 if there are no detections). `captured_at` is also saved at classification time, so that the metadata (5-2 FILE-03) is the same as the first time when a photo whose send alone failed is sent again.
- A resend uses the recorded key (so that retrying a send whose response was lost overwrites the same object instead of creating a duplicate). However, if the key is not under the current base folder, a key under the current base folder is rebuilt from the recorded label and capture date/time and saved. This is so that photos that failed because of a wrong base folder can be sent after the settings are fixed.
- `attempts` in `markUploaded` is the number of attempts this time, including the successful one. `attempt_count` is the cumulative number of send attempts, so this is added to it.
- An unexpected exception (other than `AppException`) sets that photo to `FAILED` with `E_UNEXPECTED`, and the batch as a whole continues. `CancellationException` is not swallowed.

### 1-4. S3Uploader.upload (retry activity diagram)

```mermaid
flowchart TD
  S([upload]) --> Net{Network connection?}
  Net -->|No| NF[Failure: NETWORK_UNAVAILABLE]
  Net -->|Yes| A[attempt = 1]
  A --> Cred[CognitoCredentialsProvider.resolve]
  Cred -->|Failure| CE{Temporary error?}
  CE -->|Yes| Retry
  CE -->|No| CF[Failure: CREDENTIALS_ERROR]
  Cred -->|Success| Open[Open an InputStream with ContentResolver]
  Open -->|Not found| FNF[Failure: FILE_NOT_FOUND]
  Open --> Put["PutObject (streamed upload, SDK retries disabled)"]
  Put -->|200| OK([Success])
  Put -->|Exception| Map[UploadErrorMapper.classify]
  Map -->|ExpiredToken / expired signature| Inv["Discard the credentials<br/>(only once per attempt)"]
  Inv --> Cred
  Map -->|RETRYABLE: IOException / 5xx / SlowDown / 429| Retry{attempt < 4?}
  Retry -->|Yes| Wait["Wait: 1s, 2s, 4s × jitter 0.8–1.2"] --> Inc[attempt += 1] --> Cred
  Retry -->|No| RF[Failure: UPLOAD_NETWORK_ERROR / UPLOAD_SERVER_ERROR]
  Map -->|403 AccessDenied| F403[Failure: UPLOAD_FORBIDDEN]
  Map -->|NoSuchBucket / 301 wrong region| FB[Failure: UPLOAD_BUCKET_ERROR]
  Map -->|Other| FU[Failure: UPLOAD_UNKNOWN_ERROR]
```

- The maximum number of attempts is 4 (first attempt + 3 retries). A stream cannot be resent, so it is reopened for each attempt.
- S3 error codes treated as expiry: `ExpiredToken`, `InvalidAccessKeyId`, `TokenRefreshRequired`, `RequestExpired`, `InvalidToken`. If expiry occurs twice in a row within the same attempt, it ends with `CREDENTIALS_ERROR`.
- Treated as wrong region: 301 and `AuthorizationHeaderMalformed` (400). Both are `UPLOAD_BUCKET_ERROR`.
- If retries are used up on temporary Cognito errors, the result is `CREDENTIALS_ERROR` so that the cause is clear.
- Classification is done in two stages. `classifyService(code, status)` is a pure function that does not depend on the SDK, and `classify(throwable)` reads the code and HTTP status from the SDK exception type and passes them to the former.

### 1-5. Getting Cognito temporary credentials (CognitoCredentialsProvider.resolve)

```mermaid
sequenceDiagram
  participant U as S3Uploader
  participant CP as CognitoCredentialsProvider
  participant St as SettingsRepository
  participant CI as CognitoIdentityClient

  U->>CP: resolve()
  alt Cached and at least 5 minutes until expiry
    CP-->>U: Cached Credentials
  else
    CP->>St: Get cognitoIdentityId
    alt Not obtained yet
      CP->>CI: GetId(IdentityPoolId)
      CI-->>CP: IdentityId
      CP->>St: Save cognitoIdentityId
    end
    CP->>CI: GetCredentialsForIdentity(IdentityId)
    alt ResourceNotFoundException (the ID became invalid)
      CP->>St: Clear cognitoIdentityId
      CP->>CI: GetId → GetCredentialsForIdentity (retry only once)
    end
    CI-->>CP: AccessKeyId / SecretKey / SessionToken / Expiration
    CP->>CP: Cache in memory (exclusive with a Mutex)
    CP-->>U: Credentials
  end
```

- `testConnection()` runs the flow above without using the cache and returns only success or failure.
- The cache is used only when the region and identity pool ID at the time of retrieval match the current settings (so that old credentials are not used right after the settings change). Credentials without an expiry are not cached.
- Cognito calls are made unsigned (guest access `GetId` and `GetCredentialsForIdentity` do not require credentials).

### 1-6. Camera capture (SCR-02 → `takePhoto`)

```mermaid
sequenceDiagram
  participant UI as CameraScreen.tsx
  participant V as SnapCameraView
  participant P as PhotoCapturer
  participant St as SettingsRepository
  participant Saf as SafFolderAccess
  participant CX as CameraX ImageCapture

  V->>CX: bindToLifecycle (active=true)
  CX-->>V: CameraState = OPEN
  V-->>UI: onCameraReadyChange(ready=true) (enable the shutter button)
  UI->>V: takePhoto (command)
  alt The previous photo is still being saved
    V-->>UI: onCaptureResult(ok=false, E_CAPTURE_FAILED)
  else The camera is not running
    V-->>UI: onCaptureResult(ok=false, E_CAMERA_UNAVAILABLE)
  end
  V->>P: capture(writeJpeg)
  P->>St: Get targetFolderUri
  alt Not set
    P-->>V: Failed(E_FOLDER_NOT_SET)
  end
  P->>Saf: hasPersistedWritePermission(treeUri) (FOLDER_PERMISSION_LOST if missing)
  P->>Saf: createUniqueFile(treeUri, "SNAP_yyyyMMdd_HHmmss", "jpg", "image/jpeg") (not cancellable)
  loop Desired name, _1, _2 … (up to 100 times)
    Saf->>Saf: createDocument(desired name)
    Saf->>Saf: Get the actual display name. If different (a file with the same name existed and it was renamed), delete that file and try the next
  end
  Saf-->>P: CreatedFile(uri, displayName)
  P->>Saf: openOutputStream(uri) (not cancellable)
  P->>CX: takePicture(OutputFileOptions(outputStream), captureExecutor)
  alt Success
    CX-->>P: onImageSaved
    P-->>V: Saved(fileName)
  else Failure, unexpected exception or cancellation
    P->>Saf: delete(uri) (delete the created file; done even while cancelling)
    P-->>V: Failed(E_CAPTURE_FAILED etc.)
  end
  V-->>UI: onCaptureResult(ok, fileName / errorCode)
```

- No processing record is created. Classification and sending are done in the next batch, treating the photo as unprocessed.
- The shutter button is enabled after `onCameraReadyChange(ready=true)` is received. `bindToLifecycle` returns before the camera opens, so readiness is defined not by binding but by `CameraInfo.getCameraState()` becoming `OPEN` (so that a press is not lost even if the camera takes several seconds to open, for example on an emulator). `ready=false` is sent when the state is no longer `OPEN` and when the camera is released (it is not sent when the view is destroyed). The previous state that LiveData delivers when observation starts is not used (right after a rebind, the previous `OPEN` is still there). Only subsequent changes are used for the decision.
- For each `takePhoto`, `onCaptureResult` is always returned exactly once. The screen clears "Saving…" only on this result (as a safeguard in case no result arrives, it is cleared after 15 seconds).
- The folder is not listed to check for duplicate names (so that saving completes within 2 seconds of capture even in a folder with thousands of photos). Names only collide when photos are taken within the same second.
- Creating the file and opening the output stream are not cancellable. This ensures that the created file is deleted and the opened stream is closed even if the screen is destroyed partway through (`withContext` discards the return value if the caller has been cancelled, so the result is stored in an outer variable inside the block).
- `PhotoCapturer` returns every failure as `Failed` (only cancellation throws). `SnapCameraView` also has protection so that the app does not crash on an unexpected exception.
- When running at the same time as a batch: a 0-byte file just after creation is not a batch target (`FolderScanner`). If a JPEG is read while being written (on the order of milliseconds), it is recorded as a read failure and retried in the next batch.

### 1-7. Settings screen (folder selection, save, connection test)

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
  alt Cancelled
    TM-->>UI: resolve(null)
  else Selected
    alt A batch is running
      TM-->>UI: reject(E_BATCH_RUNNING)
    end
    TM->>TM: takePersistableUriPermission(READ | WRITE)
    TM->>TM: releasePersistableUriPermission for the previous treeUri
    TM->>St: Save target_folder_uri / name
    TM-->>UI: resolve(FolderInfo)
  end

  UI->>TM: saveSettings(input)
  alt A batch is running
    TM-->>UI: reject(E_BATCH_RUNNING)
  end
  TM->>V: validate(input, hasFolder)
  alt Errors
    TM-->>UI: resolve({ ok:false, errors })
  else OK
    TM->>St: Save (clear cognito_identity_id if the identity pool ID changed)
    TM-->>UI: resolve({ ok:true, errors: [] })
  end

  UI->>TM: testConnection()
  TM->>TM: CognitoCredentialsProvider.resolve with the saved settings (without the cache)
  TM-->>UI: resolve({ ok, errorCode })
```

- Choosing the folder again is rejected with `E_BATCH_RUNNING` while a batch is running, because releasing the permission for the previous folder would stop the running batch from reading the remaining photos. The screen also disables "Choose folder" and the save button while a batch is running.
- `hasFolder` is determined by `saveSettings`, which checks whether the persistent permission for the saved target folder is still held, and passed in.
- Notes on input validation (`SettingsValidator`):
  - Leading and trailing whitespace is removed from all text fields before validating and saving (to avoid being unable to save because of whitespace in a pasted value).
  - Only one error per field is returned (the first one that applies).
  - Identity pool region mismatch (`V_POOL_REGION_MISMATCH`) is checked only when both the region and the identity pool ID are in a valid format.
  - `..` in the base folder is rejected only when a `/`-separated segment is `..` (`a..b` is allowed, `a/../b` is not).
- The connection test uses the saved settings. The screen disables the connection test while there are unsaved changes.

### 1-8. Auto-capture (O-05. SCR-02 → `SnapCameraView` → `FrameAnalyzer`)

```mermaid
sequenceDiagram
  participant UI as CameraScreen.tsx
  participant V as SnapCameraView (main)
  participant A as FrameAnalyzer (analysis thread)
  participant D as YoloDetector
  participant T as AutoCaptureTrigger
  participant P as PhotoCapturer

  UI->>V: autoCapture=true, targetLabels, threshold
  Note over V: Starts only when active, autoCapture is on, labels is not empty and ImageAnalysis is bound
  V->>A: ImageAnalysis.setAnalyzer(analysisExecutor, analyzer)
  A->>D: ServiceLocator.newCameraDetector() on the first frame (loads the model)
  A-->>V: post: LOADING → WATCHING (ERROR(MODEL_INVALID) on failure; later frames are not processed)
  V-->>UI: onAutoCaptureStatus
  loop Each frame (dropped while saving; also dropped if less than 200 ms since the previous one)
    A->>D: detect(upright Bitmap)
    A->>A: TargetMatcher.match(detections, labels, targets, threshold)
    A->>T: onFrame(hit, busy, now)
    alt Target present in 2 consecutive frames
      T-->>A: Fire (to WAITING_FOR_ABSENCE)
      A-->>V: post: onFire(hit)
      alt Capture could be started
        V->>P: capture (same steps as 1-6)
        V-->>UI: onAutoCaptureStatus(saving)
        P-->>V: Result
        V-->>UI: onCaptureResult(trigger=auto, label) and onAutoCaptureStatus(waiting)
      else Another photo is being saved, or the camera has just stopped
        V->>A: rearm() (back to WATCHING on the next frame; no result event is sent)
      end
    else After capture, the target is absent for at least 2 seconds and at least 3 frames
      T-->>A: Back to WATCHING
    end
  end
  UI->>V: autoCapture=false / active=false / destroyed
  V->>V: clearAnalyzer(), analyzer=null
  V->>A: Queue close() on analysisExecutor (closes the model on the same thread, after the frame being analyzed)
  V-->>UI: onAutoCaptureStatus(off) (not sent when destroyed)
```

- **The model is held separately from the batch**: `YoloClassifier` is not thread-safe and is dedicated to the batch, so a separate `YoloDetector` is created for the camera (2 CPU threads). It is loaded only while auto-capture is on and the camera is running, and closed when stopped.
- **ImageAnalysis is always bound**: rebinding when auto-capture is turned on or off would briefly interrupt the preview and restart readiness (`onCameraReadyChange`). Therefore it is always bound together with Preview and ImageCapture, and turning it on or off only sets or clears the analyzer. While there is no analyzer, CameraX does not convert or deliver frames.
- **Passing between threads**: notifications from the analysis thread (state, fire) are moved to the main thread with `post` and are used only when `analyzer === the sender` (delayed notifications from a stopped analyzer are ignored). `busy` (a photo is being saved) is `@Volatile`, and `targets` (target labels and threshold) is replaced as a whole via an `AtomicReference`. When the analysis side detects a replacement, it calls `AutoCaptureTrigger.reset()`.
- **When firing does not lead to a capture**: if a manual capture starts between the analysis thread deciding to fire and the main thread starting the capture, the photo cannot be taken. In that case, auto-capture discards it without sending a result event and returns to watching with `FrameAnalyzer.rearm()` (if the target is still in view, another photo is taken after the save completes).
- **When saving fails**: the trigger stays in "wait for the target to leave". Retaking immediately would repeat the same failure (such as a lost folder permission) every few frames.
- **Relationship with manual capture**: only one photo can be saved at a time. While an auto-captured photo is being saved, `saving` is sent and the screen disables the shutter button.

### 1-9. UI language (O-06. App start / SCR-03 → `LanguageProvider` → `SnapSortModule`)

```mermaid
sequenceDiagram
    participant App as App (LanguageProvider)
    participant Mod as SnapSortModule
    participant DS as SettingsRepository (DataStore)
    participant N as BatchNotifications
    App->>Mod: getLanguageSettings()
    Mod->>DS: currentLanguage()
    DS-->>Mod: AUTO / JA / EN
    Mod-->>App: { language, deviceLanguage }
    Note over App: lang = resolveLanguage(setting, deviceLanguage)<br/>the screens are drawn only now
    App->>App: user picks a language on SCR-03:<br/>setSetting(next), every screen switches
    App->>Mod: saveLanguage(next) (queued after earlier saves)
    Mod->>DS: saveLanguage(value)
    Mod->>N: renameChannel(value resolved)
    Mod-->>App: resolve
    Note over App: on reject: if this is still the latest choice,<br/>go back to the last saved setting, show MSG-035
```

- **Start**: `LanguageProvider` (wraps the navigation in `App.tsx`) calls `getLanguageSettings()` once. Nothing is drawn until it answers, so the app never shows the wrong language first. If the call fails, the setting is Auto and the device language is taken from the JS runtime's locale (`runtimeLanguage()`).
- **Resolution**: `resolveLanguage(setting, deviceLanguage)`: `auto` → `deviceLanguage`, otherwise the setting. The device language is the app's Android language (`resources.configuration.locales[0]`), which includes the per-app language of Android 13+. Japanese (`ja`, `ja-*`) → `ja`, anything else → `en` (`toLanguage` in JS and `AppLanguage.of` in Kotlin follow the same rule).
- **Change**: applied to the screen at once, then saved. Saves are chained so they reach DataStore in the order chosen. A failed save reverts the screen only if no newer choice was made since (`seq`), back to the last value saved (`saved`), and `setLanguage` resolves `false` (SCR-03 shows MSG-035). A failed save that a newer choice has already replaced is not reported (`setLanguage` resolves `true`); the newer choice's own save decides.
- **Language change of the app itself**: `MainActivity` does not handle `locale` in `configChanges`, so changing the Android language recreates the activity; JS mounts again and reads the setting again.
- **Notification**: `saveLanguage` renames the channel (`createNotificationChannel` with the same id updates only the name). A failure to rename is logged (`W`) and does not fail the save. `BatchWorker` reads the language once per run; `BatchNotifications` keeps the localized `Context` (`AppLanguage.localize`) and creates the channel only when the language differs from the one last used.

---

## 2. Class design

### 2-1. Module and file structure

```
snapsort/
├── src/                                   # React Native (TypeScript)
│   ├── App.tsx                            # NavigationContainer + RootTabs
│   ├── navigation/RootTabs.tsx            # Bottom tabs (Home / Camera / Settings)
│   ├── screens/HomeScreen.tsx / CameraScreen.tsx / SettingsScreen.tsx
│   ├── hooks/useSettings.ts / useBatch.ts / useToast.ts / useCameraPermission.ts / useForeground.ts
│   │         / useAutoCapture.ts
│   ├── components/SetupBanner.tsx / ProgressPanel.tsx / LastRunSummary.tsx
│   │             / FieldInput.tsx / ThresholdSlider.tsx / Toast.tsx / Button.tsx
│   │             / CameraPermissionPrompt.tsx / LabelPicker.tsx / theme.ts
│   ├── specs/NativeSnapSort.ts            # TurboModule Codegen spec (source of truth)
│   ├── specs/SnapCameraViewNativeComponent.ts  # Fabric Codegen spec (source of truth)
│   ├── native/snapSort.ts                 # Thin wrapper around the TurboModule (including event subscription)
│   ├── types.ts                           # Settings / BatchStatus etc.
│   ├── messages.ts                        # Maps error / validation codes and run results to message IDs (5-3); every function takes the language table
│   ├── i18n/ja.ts                         # Japanese text (MSG-xxx and screen labels); `Messages = typeof ja` (O-06)
│   ├── i18n/en.ts                         # English text, typed `Messages`: same keys and formatter parameters (O-06)
│   ├── i18n/index.ts                      # Language / LanguageSetting, MESSAGES, LANGUAGE_NAMES, toLanguage, toSetting, resolveLanguage, runtimeLanguage
│   ├── i18n/useI18n.ts                    # Context + useI18n(); Japanese outside a provider; imports no native module
│   ├── i18n/LanguageProvider.tsx          # Loads and saves the language setting (1-9)
│   ├── constants.ts                       # Threshold range, source code URL, license name
│   └── test/mockSnapSort.ts               # Stand-in for the TurboModule in jest
├── __tests__/*.test.ts(x)                 # jest
├── android/app/
│   ├── build.gradle                       # Release signing is read from SNAPSORT_UPLOAD_* (local settings)
│   ├── schemas/                           # Room schemas (exportSchema)
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── assets/models/yolo26n.tflite / labels.txt / model.json
│       │   └── java/com/snapsort/
│       │       ├── MainApplication.kt / MainActivity.kt
│       │       ├── bridge/      SnapSortPackage, SnapSortModule, SnapCameraViewManager, SnapCameraView,
│       │       │                CameraEvents (CaptureResultEvent, CameraErrorEvent), Mappers
│       │       ├── camera/      PhotoCapturer (CaptureOutcome), CaptureFileNamer,
│       │       │                AutoCaptureTrigger, FrameAnalyzer (AutoCaptureTargets, AutoCaptureState)
│       │       ├── batch/       BatchScheduler, BatchWorker, BatchRunner (FolderGateway, RunHost),
│       │       │                BatchNotifications, BatchStatus, BatchStatusMapper
│       │       ├── pipeline/    PhotoProcessor (PhotoSource, RunContext), FolderScanner, SafFolderAccess,
│       │       │                SafPhotoSource, ImageLoader, ScannedFile, Outcome
│       │       ├── inference/   PhotoClassifier, ModelConfig, ModelLoader, YoloDetector, YoloClassifier, Letterbox,
│       │       │                YoloOutputParser, LabelDecider, TargetMatcher (TargetHit)
│       │       ├── upload/      S3Uploader, CognitoCredentialsProvider (CognitoApi, CredentialSource),
│       │       │                SdkClients (SdkCognitoApi, S3ClientFactory, ObjectPutter, SdkObjectPutter),
│       │       │                S3KeyBuilder, ObjectMetadata, RetryPolicy, UploadErrorMapper, NetworkChecker
│       │       ├── data/        AppDatabase, PhotoRecordEntity, PhotoRecordDao, BatchRunEntity, BatchRunDao,
│       │       │                Statuses (PhotoStatus, RunState), SettingsRepository, Settings
│       │       ├── settings/    SettingsValidator
│       │       └── common/      ErrorCode, AppException, AppLogger, Clock, IdGenerator, ServiceLocator, AppLanguage (O-06)
│       │                        (the string passed to JS for an ErrorCode is the enum name itself: `ErrorCode.code == name`)
│       │   res/values/strings.xml (English, the default) / res/values-ja/strings.xml (Japanese) / res/xml/locales_config.xml (en, ja) (O-06)
│       ├── test/java/com/snapsort/        # junit (on the JVM)
│       └── androidTest/java/com/snapsort/ # android-instrumented (on a device)
├── .maestro/                              # Maestro flows
├── tools/export_model.py / pyproject.toml # Model export with Ultralytics (uv, Python 3.12; used only during development)
│                                          # After export, checks that model.json matches the actual shapes
├── jest.config.js / jest.setup.js         # jest (transforms React Navigation ESM; mocks safe-area-context, SnapCameraView etc.)
├── infra/terraform/                       # AWS-side configuration (S3, Cognito identity pool, guest role, cost alert)
└── .github/workflows/android.yml
```

**Layering policy**

| Layer | Package | Policy |
| --- | --- | --- |
| JS boundary | `bridge` | Only type conversion, Promise wrapping, conversion to error codes and thread switching. No business logic |
| Execution control | `batch` | Handles the connection to WorkManager, progress and notifications |
| Processing pipeline | `pipeline` | Groups the processing steps for one photo. May use Android APIs (ContentResolver, Bitmap) |
| Inference | `inference` | `YoloDetector`, `YoloClassifier`, `ModelLoader` and `Letterbox` depend on Android. `YoloOutputParser`, `LabelDecider`, `TargetMatcher` and `ModelConfig` are **pure Kotlin with no Android dependency** |
| Upload | `upload` | Encapsulates AWS SDK calls. `S3KeyBuilder`, `RetryPolicy` and `UploadErrorMapper` are pure Kotlin |
| Data | `data` | Room and DataStore. Other layers access them only through DAOs and Repositories |
| Common | `common` | Error codes, logging, clock, ID generation, dependency wiring (`ServiceLocator`) |

- No DI framework is used. Dependencies are wired with `ServiceLocator` (singletons lazily created in the `Application` scope).
- `Clock` and `IdGenerator` are interfaces so they can be replaced in tests.
- Boundaries are interfaces so that WorkManager, SAF, the AWS SDK and the model can be removed in tests: `BatchRunner` takes `FolderGateway`, `RunHost` and `() -> PhotoClassifier`; `PhotoProcessor` takes `PhotoSource`; `S3Uploader` takes `CredentialSource`, `ObjectPutter` and `NetworkChecker`; `CognitoCredentialsProvider` takes `CognitoApi`.

### 2-2. Class diagram (native layer)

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
    +initialize() subscribes to progress events (observeLatest)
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
  BatchWorker ..|> RunHost : implements
  BatchRunner --> FolderGateway
  BatchRunner --> PhotoProcessor
  BatchRunner --> PhotoClassifier : created once per run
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

### 2-3. Class diagram (React Native layer)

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

### 2-4. Class list (main classes)

| Class / function | Path | Responsibility | Main dependencies |
| --- | --- | --- | --- |
| SnapSortModule | bridge/ | TurboModule implementation. Processes on `Dispatchers.IO` and returns Promises. Subscribes to `BatchRunDao.observeLatest()` and emits progress events (1-1) | BatchScheduler, SettingsRepository, SettingsValidator, CognitoCredentialsProvider, BatchRunDao, Mappers |
| Mappers | bridge/ | Converts between native types and JS types (6-1). Date/times are ISO 8601 with the device offset; the threshold is rounded to 2 decimal places | — |
| SnapCameraView / Manager | bridge/ | Binds and releases CameraX Preview, ImageCapture and ImageAnalysis to the Activity lifecycle, and sends one result event per `takePhoto`. Starts and stops the auto-capture (O-05) analyzer according to props, and captures when it fires | PhotoCapturer, FrameAnalyzer |
| FrameAnalyzer | camera/ | Auto-capture analysis (1-8). Converts a frame to an upright Bitmap, runs inference and passes whether a target is present to the trigger. Loads and closes the model on the analysis thread. Throttling (200 ms) and skipping while saving | YoloDetector, TargetMatcher, AutoCaptureTrigger |
| AutoCaptureTrigger | camera/ | Decides when to capture (fires on 2 consecutive frames; watches again after 2 seconds and 3 frames of absence). Pure Kotlin | — |
| CameraEvents | bridge/ | `onCaptureResult` (CaptureResultEvent), `onCameraError` (CameraErrorEvent), `onCameraReadyChange` (CameraReadyChangeEvent) | — |
| PhotoCapturer | camera/ | Saves one captured photo to the target folder (check folder → create file → write → delete on failure). Does not depend on CameraX; takes a function that writes the JPEG | SettingsRepository, SafFolderAccess, CaptureFileNamer |
| CaptureFileNamer | camera/ | Builds `SNAP_yyyyMMdd_HHmmss` (device time zone) | Clock |
| BatchScheduler | batch/ | Registers and cancels the unique work (serialized with a Mutex). Creates the run record (QUEUED) before enqueueing. Finalizes cancellation of a run still QUEUED, and closes run records left over at startup (`reconcile`) | WorkManager, BatchRunDao |
| BatchWorker | batch/ | Entry point from WorkManager. Goes to the foreground and shows the notification, and passes itself to `BatchRunner` as a `RunHost` (whether stopped, reason for stopping, progress display) | BatchRunner, BatchNotifications |
| BatchRunner | batch/ | Body of the batch (1-2). Does not depend on WorkManager. Checks settings, permission and model, scans, processes each photo, saves counts and finalizes the run record | FolderGateway, PhotoProcessor, PhotoClassifier, BatchRunDao, PhotoRecordDao, SettingsRepository |
| BatchStatus / BatchStatusMapper | batch/ | Run state (the basis of the form passed to JS), and conversion to and from run records and WorkManager progress data | — |
| BatchNotifications | batch/ | Creates the notification channel `batch` and builds the progress notification. The text and the channel name are in the UI language (O-06); the localized `Context` is kept, and the channel is created again only when the language changes. `renameChannel(language)` is called by `saveLanguage` | AppLanguage |
| AppLanguage | common/ | UI language (O-06): `AUTO` / `JA` / `EN` with the JS value (`js`). `fromJs`, `of(Locale)` (Japanese → `JA`, otherwise `EN`), `device(context)` (the app's Android language), `resolve(device)`, `localize(context)` (a `Context` in that language) | — |
| PhotoProcessor | pipeline/ | Processing of one photo (1-3) | ImageLoader, YoloClassifier, S3KeyBuilder, S3Uploader, PhotoRecordDao |
| FolderScanner | pipeline/ | Lists the files directly under the folder, filters by target MIME type (excluding 0-byte files) and sorts by `display_name` | SafFolderAccess |
| SafFolderAccess | pipeline/ | Groups SAF operations (checking read/write permission, listing, creating files while avoiding duplicate names, streams, deletion) | ContentResolver |
| SafPhotoSource | pipeline/ | SAF implementation of `PhotoSource` (for PhotoProcessor) and `FolderGateway` (for BatchRunner) | SafFolderAccess, FolderScanner, ImageLoader |
| ImageLoader | pipeline/ | Downscaled decoding, EXIF rotation, reading the capture date/time | BitmapFactory / ImageDecoder, ExifInterface |
| ModelConfig | inference/ | Data class for `model.json` and JSON parsing (pure Kotlin) | kotlinx.serialization |
| ModelLoader | inference/ | Reads the model, labels and config from assets and validates tensor shapes. The Interpreter is created through a replaceable function (`interpreterFactory`, the real Interpreter by default), because JVM unit tests cannot load LiteRT's native code. If creation fails, `MODEL_INVALID` with the file name | Interpreter, ModelConfig |
| PhotoClassifier | inference/ | Classifier interface (`modelName`, `classify`, `close`), so it can be replaced in tests | — |
| YoloDetector | inference/ | Returns all detections for one image via preprocessing → inference → output parsing. Reuses buffers. Not thread-safe | Letterbox, YoloOutputParser |
| YoloClassifier | inference/ | Implementation of `PhotoClassifier`. Decides one label from the `YoloDetector` detections with `LabelDecider` | YoloDetector, LabelDecider |
| Letterbox | inference/ | 640×640 letterbox (fill value 114/255). Writes float32 in NCHW / NHWC | Bitmap |
| YoloOutputParser | inference/ | Converts the output tensor into a sequence of `RawDetection(classId, score)` (pure Kotlin) | — |
| LabelDecider | inference/ | Picks the one with the highest score at or above the threshold, or `unknown` if none (pure Kotlin) | — |
| TargetMatcher | inference/ | Returns the one with the highest score among the auto-capture target labels detected at or above the threshold (pure Kotlin) | — |
| S3Uploader | upload/ | PutObject with retries (1-4) | ObjectPutter, CredentialSource, RetryPolicy, UploadErrorMapper, NetworkChecker |
| SdkCognitoApi / SdkObjectPutter | upload/ | Implementations of `CognitoApi` and `ObjectPutter` that encapsulate AWS SDK calls. Cognito is unsigned; timeouts are 10 seconds to connect and 60 seconds overall | AWS SDK for Kotlin |
| ObjectMetadata | upload/ | Builds the user-defined metadata (basic-design FILE-03) (pure Kotlin) | — |
| S3ClientFactory | upload/ | Creates and caches an S3Client per setting (region). SDK retries are disabled (`maxAttempts=1`) | AWS SDK for Kotlin |
| CognitoCredentialsProvider | upload/ | Gets and caches temporary credentials (1-5). Implements smithy's `CredentialsProvider` | CognitoIdentityClient, SettingsRepository |
| S3KeyBuilder | upload/ | Builds the S3 key and replaces characters (4-3; pure Kotlin) | Clock, IdGenerator |
| RetryPolicy / UploadErrorMapper | upload/ | Computes wait times and classifies exceptions (pure Kotlin) | — |
| SettingsValidator | settings/ | Input validation for the settings screen (5-1-2; pure Kotlin) | — |
| SettingsRepository | data/ | Reads and writes DataStore | DataStore |
| AppDatabase / DAO | data/ | Room (4-1) | Room |
| AppLogger | common/ | Outputs to Logcat with tag, runId and recordId (3-3). Only the last 4 characters of the identity pool ID are output (`maskPoolId`) | android.util.Log |
| ServiceLocator | common/ | Dependency wiring (lazily created singletons) | — |
| useBatch | src/hooks/ | Initial fetch with `getBatchStatus`, subscription to `onBatchProgress`, start and cancel | snapSort |
| useSettings | src/hooks/ | Gets and saves settings, folder selection, connection test. Determines whether the settings are complete | snapSort |
| useToast | src/hooks/ | Toast state per screen. Notifications, and `showError`, which turns a native error code into text | messages.ts |
| messages.ts | src/ | Mapping from error and validation codes to message IDs (5-3). `errorMessage(t, code)`, `fieldErrorMessage(t, code)`, `runSummary(t, status)` take the language table `t` | i18n |
| LanguageProvider / useI18n | src/i18n/ | Provides `{ lang, t, setting, deviceLanguage, setLanguage }` to every screen (O-06, 1-9) | snapSort (provider only) |

### 2-5. Main function specifications

#### YoloClassifier.classify(bitmap: Bitmap, threshold: Float): Classification

Steps 1–3 are done by `YoloDetector.detect(bitmap)`, and step 4 by `YoloClassifier` (split on 2026-12-20 so that they can be shared with auto-capture).

1. Call `Letterbox.apply(bitmap, cfg.inputSize, cfg.inputLayout, inputBuffer)`. RGB is converted to float32 in the range 0–1, and the padding is filled with 114/255.
2. Run `interpreter.run(inputBuffer, outputBuffer)`.
3. Convert to `List<RawDetection>` with `YoloOutputParser.parse(outputBuffer, cfg.outputFormat, cfg.maxDetections)`.
4. Decide the label with `LabelDecider.decide(dets, labels, threshold)`.
   - The result is `Classification(label, confidence, topScore)`.
   - `topScore` is the maximum score among all detections regardless of the threshold (recorded in the metadata when `unknown`).
- The bbox is not used to decide the label, so it is not parsed.
- This class is not thread-safe. Only `BatchWorker` uses it.

#### YoloOutputParser.parse (`outputFormat = "end2end_xyxy_conf_cls"`)

- Output `[1, N, 6]` (N = `maxDetections`). Each row is `[x1, y1, x2, y2, score, classId]`.
- Rows with `score` of 0 or less (padding) are discarded.
- `classId` is converted to an integer with `Math.round`. Rows out of range (not satisfying `0 ≤ classId < labels.size`) are discarded and a WARN log is output.
- Other formats (e.g. `raw_cxcywh_cls`, INT8 output without NMS) are handled by adding a branch here. Not implemented in the MVP; `ModelLoader` treats them as `MODEL_INVALID`.

#### TargetMatcher.match (O-05)

```text
if targets.isEmpty() -> null
hits = dets.filter { score >= threshold && classId in labels.indices && labels[classId] in targets }
best = hits.maxBy { score }  // on equal scores, the smaller classId
-> TargetHit(labels[best.classId], best.score) / null if none
```

- Unlike `LabelDecider`, a target is picked up if it is in view, even if a non-target object has a higher score.

#### AutoCaptureTrigger.onFrame(hit, busy, nowMillis) (O-05)

| State | Frame content | Behavior |
| --- | --- | --- |
| WATCHING | No target, or `busy` | Reset the consecutive count to 0 |
| WATCHING | Target present | Count consecutive frames; on reaching `FRAMES_TO_FIRE` (2), fire and go to WAITING_FOR_ABSENCE |
| WAITING_FOR_ABSENCE | Target present | Update the last-seen time and reset the absence count to 0 |
| WAITING_FOR_ABSENCE | No target | Count absences; go to WATCHING when there are at least `FRAMES_TO_REARM` (3) and at least `REARM_MILLIS` (2 seconds) have passed since last seen |

- Time is also used because detection can drop out for a few frames (about 0.5 seconds on an emulator), and the frame rate differs between devices. `reset()` goes back to WATCHING and clears the counts (on target change and `rearm()`).

#### LabelDecider.decide

```text
candidates = dets.filter { it.score >= threshold }
if candidates.isEmpty() -> Classification("unknown", null, topScore = dets.maxOf{score} ?: 0f)
else best = candidates.maxBy { it.score }  // on equal scores, the smaller classId
     -> Classification(labels[best.classId], best.score, best.score)
```

#### ImageLoader.load(uri, minLongSide = 640)

1. Get the size with `inJustDecodeBounds`. Set `inSampleSize` to the largest power of 2 that does not make the long side smaller than `minLongSide`.
2. Decode. For HEIC/HEIF, use `ImageDecoder` only on API 28 and later (below API 28 they are already excluded from the list).
3. Reopen the stream, read the rotation with `ExifInterface` and rotate with a Matrix.
4. Capture date/time: use `TAG_DATETIME_ORIGINAL` (`yyyy:MM:dd HH:mm:ss`, device time zone). If absent, use the file's `last_modified`.
5. On failure (`null` returned, `IOException`, `OutOfMemoryError`), throw `AppException(DECODE_ERROR)`.

#### S3KeyBuilder.build

```text
prefix   = basePrefix (validated when saved; no leading or trailing /)
label'   = label.lowercase().replace(' ', '_').replace(Regex("[^a-z0-9_-]"), "_")
time     = capturedAt formatted as "yyyyMMdd'T'HHmmss" (device time zone)
uid      = first 12 characters of a UUID v4 in hex (without hyphens)
name'    = originalName.replace(Regex("[^A-Za-z0-9._-]"), "_"). If longer than 100 characters, truncate from the start, keeping the extension
key      = "$prefix/$label'/${time}_${uid}_$name'"
```

---

## 3. Implementation policy

Naming, indentation and formatting are left to ktlint / Android Lint / ESLint / Prettier / tsc. This section sets out the decision criteria that tools cannot enforce.

### 3-1. Threads and asynchrony

| Processing | Where it runs |
| --- | --- |
| TurboModule functions | Run in the `CoroutineScope(SupervisorJob() + Dispatchers.IO)` held by `SnapSortModule`, and return Promises. Cancelled in `invalidate()` |
| Batch | `BatchWorker` (CoroutineWorker). Inference on `Dispatchers.Default`, I/O on `Dispatchers.IO` |
| Camera capture | A dedicated Executor (1 thread; it ends on its own after 5 seconds of non-use, so it is not stopped explicitly, and CameraX results arriving after release can still be received) is passed to CameraX `ImageCapture`. Creating the file and opening/closing the write destination are on `Dispatchers.IO`. Result events are sent from the main thread |
| Auto-capture analysis (O-05) | A dedicated Executor held by `SnapCameraView` (1 thread; like capture, it ends on its own after 5 seconds of non-use). Model loading, inference and release are done only on this thread. Notifications to the main thread use `post` (1-8) |
| Sending events to JS | `RCTDeviceEventEmitter` of `ReactContext` (module) / `EventDispatcher` (view) |

### 3-2. Error handling policy

- **Exception type**: on the native side, every business error that is anticipated is converted to `AppException(code: ErrorCode, message, cause)`.
- **Errors for a single photo** (load, inference or send failure): `FAILED` and `error_code` are left in the processing record, and the batch as a whole continues.
- **Errors for the whole batch** (missing settings, lost permission, invalid model): `batch_run.state = FAILED`, and `error_code` is recorded.
- **TurboModule errors**: anticipated errors use `promise.reject(code, message)`. Unexpected exceptions are rejected with `E_UNEXPECTED` and an ERROR log is output.
- **JS side**: error codes are converted to display text with `messages.ts`. They are shown as a toast or inline (5-3).
- **`OutOfMemoryError`**: caught only inside `ImageLoader` and converted to `DECODE_ERROR` (so that one huge image does not stop the whole batch). Not caught anywhere else.
- **`CancellationException`**: always rethrown (never swallowed).

### 3-3. Logging design

- **Output destination**: Logcat only (logs are not sent to a server). The tag is `SnapSort`. The JS side uses `console.*`, and release builds output only `warn` and above.
- **Tracking IDs**: in a batch, `runId` (the WorkManager work ID) is added to every log, and `recordId` for each photo. `AppLogger` adds them automatically in the form `[run=xxxx rec=123]`. Capture adds `captureId` (UUID).
- **Format**: `2026-12-05T10:15:30.123+09:00 INFO [run=3f9a… rec=42] uploaded key=snapsort/dog/…`
  - On error, `code=` and the stack trace are added.
- **Log level definitions** (this is a serverless app for individuals and small groups, so there are no monitoring alerts. "Who does what" is defined as the developer's investigation criteria)

| Level | When output | Response |
| --- | --- | --- |
| DEBUG | Inference time, decode size, scan count, etc. (debug builds only) | Used for investigation during development |
| INFO | Start and end of a batch (with counts), successful send of a photo, saving settings | No action needed |
| WARN | A retry occurred, credentials re-fetched, out-of-range classId, HEIC excluded, failure of a photo | If there are many failures, check the cause in the next development work |
| ERROR | Failure of the whole batch (except missing settings), unexpected exception, model load failure | File as a bug and fix |

- **Not logged**: temporary credentials (AccessKeyId / SecretKey / SessionToken), signed requests and headers, image data, the full identity pool ID (only the last 4 characters are output).
- Photo file names and S3 keys may be output at up to INFO.

### 3-4. Prohibitions

- Do not run inference, decoding, network or DB processing on the UI thread or JS thread.
- Do not call APIs that delete, overwrite or move photos on the device (`DocumentsContract.deleteDocument` etc.).
  - The only exceptions are the following two, which delete a file the app itself has just created for capture (`SafFolderAccess.delete`).
    - The created file when capture or saving fails (including cancellation).
    - A file that the provider created with a different name because a file with the same name existed (deleted by `createUniqueFile` before trying the next name).
- Do not send processed versions of the original photo (such as downscaled versions) to S3. Only the bytes of the original file are sent.
- Do not put fixed AWS access keys or secrets in code, resources or `BuildConfig`.
- Do not enable automatic retries in the AWS SDK (the stream body cannot be resent; retries are done in `S3Uploader`).
- Do not change a type in only one of Kotlin, TypeScript and the Codegen spec (`Settings`, `BatchStatus`, `CaptureResult`, error codes).
- Do not swallow exceptions as in `catch (e: Exception) {}`. Do not swallow `CancellationException`.
- Do not delete a `photo_record` in any state other than `UPLOADED` (that would lose the information needed to resend).

---

## 4. Storage physical design

### 4-1. Room (DB name `snapsort.db`, schema version 1)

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

- In Room, this is expressed with `@Entity(indices=…)` and `@ForeignKey(onDelete = SET_NULL)`. CHECK constraints cannot be written with Room annotations. Therefore, the values are guarded by the enum TypeConverters (`PhotoStatus` / `RunState`), and the SQL above is treated as a description of the schema.
- All date/times are UTC epoch milliseconds (`Clock.nowMillis()`).
- `error_message` is truncated to 500 characters.
- `captured_at` is the capture date/time fixed at classification time (so that the metadata on resend is the same as the first time). Since the app had not yet been released, the schema version was kept at 1 even after adding it.
- The schema is exported to `android/app/schemas/` with `exportSchema` and kept in the repository (the baseline for comparison when writing migrations).

**Main DAO operations**

| DAO | Method | SQL outline / purpose |
| --- | --- | --- |
| PhotoRecordDao | `findUploadedDocIds(folderUri): List<String>` | `SELECT document_id … WHERE folder_uri=? AND status='UPLOADED'` (the ones to exclude from the list) |
| PhotoRecordDao | `findByDoc(folderUri, documentId)` | Gets one row via the unique index |
| PhotoRecordDao | `upsertPending(...)` | INSERT (PENDING) if absent. If present, update `last_run_id` and `updated_at`, and return the state to PENDING if it is FAILED (done in a transaction) |
| PhotoRecordDao | `findById(id)` | Gets one row |
| PhotoRecordDao | `saveClassification(id, label, confidence, capturedAt, modelName, s3Key, now)` | Saves the classification result, capture date/time and key |
| PhotoRecordDao | `markUploaded(id, attempts, now)` | Sets UPLOADED, clears the error, and adds the number of attempts this time (including the successful one) to `attempt_count` |
| PhotoRecordDao | `markFailed(id, code, message, attempts, now)` | Sets FAILED, records the error (up to 500 characters), and adds to `attempt_count` |
| BatchRunDao | `insert` / `insertIfAbsent` (IGNORE) | Creates a run record. The worker creates one if the scheduler has not |
| BatchRunDao | `findById(runId)` / `findActive()` | Gets one row / gets those in QUEUED or RUNNING (for `reconcile` at startup) |
| BatchRunDao | `markRunning(runId)` | Sets RUNNING and clears `finished_at` and `error_code` (also used to resume a run stopped by the system) |
| BatchRunDao | `updateCounts(runId, total, uploaded, failed, unknown)` | Saves the counts (after each photo) |
| BatchRunDao | `finish(runId, state, code, at)` | Finalizes the run. Accepts only end states (SUCCEEDED, FAILED, CANCELLED) |
| BatchRunDao | `latest(): BatchRunEntity?` | `ORDER BY started_at DESC LIMIT 1` |
| BatchRunDao | `observeLatest(): Flow<BatchRunEntity?>` | Observable version of the query above. Emits on every write to `batch_run` (the source of progress events to JS; 1-1) |
| BatchRunDao | `pruneKeepingLatest(50)` | Deletes old run records at app startup |

- **Retention policy**: `photo_record` rows are not deleted (at a scale of thousands of rows, size is not a problem; about 0.5 KB per row).
- **When the target folder is changed**: records for the previous folder are kept, so that photos already sent are not sent twice if the same folder is chosen again.
- **Migrations**: always write a `Migration` when changing the schema. `fallbackToDestructiveMigration` is prohibited (deleting the data would cause all photos to be resent).

### 4-2. DataStore (`settings.preferences_pb`)

| Key | Type | Default | Notes |
| --- | --- | --- | --- |
| `target_folder_uri` | String | None | Tree URI |
| `target_folder_name` | String | None | For display |
| `aws_region` | String | None | |
| `bucket` | String | None | |
| `base_prefix` | String | None | Validated value (no leading or trailing `/`) |
| `identity_pool_id` | String | None | |
| `confidence_threshold` | Float | 0.50 | 0.10–0.95 |
| `cognito_identity_id` | String | None | Cleared when the identity pool ID changes |
| `auto_capture_enabled` | Boolean | false | Auto-capture on/off (O-05) |
| `auto_capture_labels` | String Set | Empty | Auto-capture target labels (O-05). Since a set has no order, they are sorted in model order when read, and labels not in the model are removed (`SnapSortModule`) |
| `app_language` | String | `auto` | UI language (O-06): `auto` / `ja` / `en`. Any other value is read as `auto` |

### 4-3. Bundled files and memory

| Item | Location / where held | Management policy |
| --- | --- | --- |
| Model set | `assets/models/` (`.tflite` uncompressed; managed with Git LFS) | `ModelLoader` loads it with a memory map. Updated by updating the app |
| Interpreter and I/O buffers | `YoloClassifier` (created once per batch) | `close()` at the end of `doWork`. Buffers are not allocated per photo |
| Interpreter and I/O buffers (auto-capture) | `YoloDetector` (held by `FrameAnalyzer`; created each time auto-capture starts) | `close()` on the analysis thread when auto-capture stops, the camera stops or the view is destroyed |
| Bitmap | Local variable in `PhotoProcessor` | `recycle()` right after inference |
| Bitmap (auto-capture) | Local variables in `FrameAnalyzer.analyze` (2 bitmaps, from `toBitmap()` and after rotation, about 1.2 MB each) | `recycle()` right after inference. Throttling (at most 5 frames/second) limits the amount allocated |
| Temporary credentials | Only in the memory of `CognitoCredentialsProvider` | Gone when the process ends |

### 4-4. AndroidManifest (excerpt)

```xml
<uses-permission android:name="android.permission.CAMERA"/>
<!-- The camera is not required. The app can be installed on devices without a camera for batch processing of folders -->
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

## 5. Lists

### 5-1. Parameter list

#### 5-1-1. Fixed parameters (code constants)

| Parameter | Value | Defined in |
| --- | --- | --- |
| UNIQUE_WORK_NAME | `snapsort-batch` | BatchScheduler |
| NOTIFICATION_CHANNEL_ID | `batch` | BatchNotifications |
| SUPPORTED_MIME | `image/jpeg`, `image/png`. On API 28 and later, `image/heic` and `image/heif` are also targets. 0-byte files are not targets (camera files being saved) | FolderScanner |
| DECODE_MIN_LONG_SIDE | 640 | ImageLoader |
| LETTERBOX_PAD | 114/255 | Letterbox |
| NUM_THREADS | 4 (CPU; the GPU Delegate is not used in the MVP) | ModelLoader |
| UNKNOWN_LABEL | `unknown` | LabelDecider |
| UPLOAD_MAX_ATTEMPTS | 4 (first attempt + 3 retries) | RetryPolicy |
| UPLOAD_BACKOFF | 1s, 2s, 4s × jitter 0.8–1.2 | RetryPolicy |
| CREDENTIALS_REFRESH_MARGIN | 5 minutes | CognitoCredentialsProvider |
| S3_KEY_UID_LENGTH | 12 | S3KeyBuilder |
| ORIGINAL_NAME_MAX | 100 | S3KeyBuilder |
| SOURCE_CODE_URL | `https://github.com/tthogho1/snapsort` | `src/constants.ts` (shown in the model information section of the settings screen; an RN-side constant) |
| BATCH_RUN_KEEP | 50 | BatchRunDao |
| CAMERA_FILE_PREFIX | `SNAP_` + `yyyyMMdd_HHmmss` (extension `jpg`, MIME `image/jpeg`) | CaptureFileNamer |
| MAX_NAME_ATTEMPTS | 100 (upper limit on trying `_1`, `_2`… to avoid duplicate names) | SafFolderAccess |
| FRAMES_TO_FIRE | 2 (auto-capture: capture when the target is in view for this many consecutive frames) | AutoCaptureTrigger |
| FRAMES_TO_REARM / REARM_MILLIS | 3 frames / 2000 ms (auto-capture: after a capture, the next one can be taken once the target has been out of view for both of these) | AutoCaptureTrigger |
| MIN_INTERVAL_MS | 200 (auto-capture: minimum interval between analyzed frames; at most 5 frames/second) | FrameAnalyzer |
| ANALYSIS_SIZE | Resolution close to 640×480 (frames for analysis; RGBA_8888) | SnapCameraView |
| CAMERA_MODEL_THREADS | 2 (CPU threads for the auto-capture model; leaves CPU for the preview and the batch) | ServiceLocator |
| SAVING_TIMEOUT_MS | 15000 (time until "Saving…" on the shutter button is cleared if no capture result arrives) | CameraScreen |
| HTTP_TIMEOUT | Connect 10 seconds / read and write 60 seconds | S3ClientFactory |

#### 5-1-2. Parameters set by the user (settings screen) and input validation

| Item | Field name | Required | Validation rule | Error code |
| --- | --- | --- | --- | --- |
| Target folder | `targetFolderUri` | ○ | Set, and the persistent permission is valid | `V_FOLDER_REQUIRED` |
| Region | `awsRegion` | ○ | `^[a-z]{2}(-[a-z]+)+-\d$` | `V_REGION_FORMAT` |
| Bucket name | `bucket` | ○ | 3–63 characters, `^[a-z0-9][a-z0-9.-]*[a-z0-9]$`, does not contain `..`, not in the form of an IP address | `V_BUCKET_FORMAT` |
| Base folder | `basePrefix` | ○ | Leading and trailing whitespace is removed. 1–200 characters, `^[A-Za-z0-9!_.*'()/-]+$`. Leading or trailing `/`, `//`, a `..` segment, `\` and control characters are not allowed | `V_PREFIX_FORMAT` |
| Identity pool ID | `identityPoolId` | ○ | `^[a-z]{2}(-[a-z]+)+-\d:[0-9a-f-]{36}$` | `V_POOL_FORMAT` |
| Identity pool region | — | ○ | The part of the identity pool ID before `:` matches `awsRegion` | `V_POOL_REGION_MISMATCH` |
| Threshold | `confidenceThreshold` | ○ | 0.10–0.95 | `V_THRESHOLD_RANGE` |
| Common error for required fields | Each field | — | Empty string | `V_REQUIRED` |

### 5-2. Code list

#### 5-2-1. State codes

| Category | Value | Meaning |
| --- | --- | --- |
| PhotoStatus | `PENDING` | Being processed, or interrupted partway through (a target next time) |
| | `UPLOADED` | Sent (not a target next time) |
| | `FAILED` | Failed (a target next time) |
| RunState | `QUEUED` / `RUNNING` / `SUCCEEDED` / `FAILED` / `CANCELLED` | Batch state |

#### 5-2-2. Error codes

| Code | Scope | Raised in | Description | Resent |
| --- | --- | --- | --- | --- |
| `SETTINGS_INCOMPLETE` | Whole batch | BatchWorker | Required settings are missing | — |
| `FOLDER_PERMISSION_LOST` | Whole batch / capture | BatchWorker, SnapCameraView | The folder permission was lost, or the folder was deleted | — |
| `MODEL_INVALID` | Whole batch | ModelLoader | Inconsistency among the model, labels and `model.json`, or a load failure | — |
| `DECODE_ERROR` | Photo | ImageLoader | The image cannot be read (corrupt, unsupported, out of memory) | ○ (likely to give the same result next time) |
| `INFERENCE_ERROR` | Photo | YoloClassifier | Exception during inference | ○ |
| `FILE_NOT_FOUND` | Photo | S3Uploader | The file was deleted after the list was taken | ○ (not processed if it does not appear in the next list) |
| `NETWORK_UNAVAILABLE` | Photo | S3Uploader | No connection | ○ |
| `CREDENTIALS_ERROR` | Photo | CognitoCredentialsProvider | Cannot get temporary credentials (wrong identity pool ID, guest access disabled) | ○ |
| `UPLOAD_NETWORK_ERROR` | Photo | S3Uploader | Still a communication error after retries | ○ |
| `UPLOAD_SERVER_ERROR` | Photo | S3Uploader | Still 5xx or throttling after retries | ○ |
| `UPLOAD_FORBIDDEN` | Photo | S3Uploader | 403 (IAM policy or base folder mismatch) | ○ |
| `UPLOAD_BUCKET_ERROR` | Photo | S3Uploader | The bucket does not exist, or the region is wrong | ○ |
| `UPLOAD_UNKNOWN_ERROR` | Photo | S3Uploader | Anything else | ○ |
| `E_BATCH_RUNNING` | TurboModule | saveSettings | Cannot save while a batch is running | — |
| `E_PICK_FAILED` | TurboModule | pickTargetFolder | Cannot open the folder picker, or cannot get the permission | — |
| `E_NO_ACTIVITY` | TurboModule | pickTargetFolder | No Activity | — |
| `E_FOLDER_NOT_SET` | Capture | SnapCameraView | The target folder is not set | — |
| `E_CAMERA_UNAVAILABLE` | Capture | SnapCameraView | Binding the camera failed | — |
| `E_CAPTURE_FAILED` | Capture | PhotoCapturer, SnapCameraView | Capturing or saving failed. Also includes when the file could not be created, when no free name is available, and when a capture is requested while the previous photo is still being saved | — |
| `E_UNEXPECTED` | Common | Everywhere | Unexpected exception | — |

- Every failed photo becomes a target again in the next batch (F-07). In the MVP, there is no cut-off based on a maximum number of retries.

#### 5-2-3. Classification labels

- The source of truth is `assets/models/labels.txt` (COCO 80 classes: `person`, `bicycle`, `car`, … `toothbrush`) plus the reserved word `unknown`.
- If the model is replaced with a custom one, its `labels.txt` becomes the source of truth. Including `unknown` among the labels is prohibited (`ModelLoader` treats it as `MODEL_INVALID`).

### 5-3. Message list (text in `src/i18n/ja.ts` and `en.ts`; codes mapped in `src/messages.ts`)

| ID | Type | Japanese | English | When shown |
| --- | --- | --- | --- | --- |
| MSG-001 | Guidance | 対象フォルダと S3 の設定を行ってください | Set the target folder and the S3 settings | On Home when settings are incomplete |
| MSG-002 | Guidance | 撮影するには、設定画面で保存先フォルダを選んでください | To take photos, choose a save folder in Settings | On Camera when the target folder is not set |
| MSG-003 | Info | 写真を分類しています（{processed} / {total}） | Classifying photos ({processed} / {total}) | During a batch |
| MSG-004 | Info | 完了しました。送信 {uploaded} 件（うち unknown {unknown} 件）、失敗 {failed} 件 | Done. Sent {uploaded} ({unknown} unknown), failed {failed} | SUCCEEDED |
| MSG-005 | Info | 未処理の写真はありませんでした | There were no unprocessed photos | SUCCEEDED and total = 0 |
| MSG-006 | Info | 中断しました。送信 {uploaded} 件、失敗 {failed} 件 | Stopped. Sent {uploaded}, failed {failed} | CANCELLED |
| MSG-007 | Info | 失敗した写真は、次回の処理で再送します | Photos that failed will be sent again next time | When failed > 0 (appended to MSG-004 / 006) |
| MSG-010 | Error | 設定が不足しているため、処理できませんでした | Could not run because some settings are missing | `SETTINGS_INCOMPLETE` |
| MSG-011 | Error | 対象フォルダにアクセスできません。設定画面でフォルダを選び直してください | Cannot access the target folder. Choose the folder again in Settings | `FOLDER_PERMISSION_LOST` |
| MSG-012 | Error | 分類モデルを読み込めませんでした。アプリを再インストールしてください | Could not load the classification model. Please reinstall the app | `MODEL_INVALID` |
| MSG-020 | Info | 保存しました（次回の処理で分類・送信します）: {fileName} | Saved (classified and sent next time): {fileName} | Successful capture (`savedPhotoMessage(fileName)`) |
| MSG-021 | Error | 撮影に失敗しました。もう一度お試しください | Could not take the photo. Please try again | `E_CAPTURE_FAILED` |
| MSG-022 | Error | カメラを使用できません。設定でカメラの権限を許可してください | The camera is not available. Allow camera access in Settings | Permission denied, `E_CAMERA_UNAVAILABLE` |
| MSG-023 | Info | 自動で撮影しました（{label}）: {fileName} | Auto-captured ({label}): {fileName} | Successful auto-capture (`autoSavedPhotoMessage(label, fileName)`) |
| MSG-024 | Info | 自動撮影: 対象が写るのを待っています | Auto-capture: waiting for a target | Auto-capture state `watching` |
| MSG-025 | Info | 自動撮影: 撮影しました。対象が画面から外れると、次の撮影を待ちます | Auto-capture: photo taken. The next one is taken after the target leaves the view | Auto-capture state `waiting` |
| MSG-026 | Info | 自動撮影: 準備しています… | Auto-capture: getting ready… | Auto-capture state `loading` |
| MSG-027 | Guidance | 自動撮影する対象を選んでください | Choose what to auto-capture | When there are 0 target labels |
| MSG-028 | Error | 自動撮影の設定を保存できませんでした | Could not save the auto-capture settings | `saveAutoCaptureSettings` failed |
| MSG-029 | Info | 自動撮影: 保存しています… | Auto-capture: saving… | Auto-capture state `saving` |
| MSG-030 | Info | 設定を保存しました | Settings saved | Save succeeded |
| MSG-031 | Error | 処理中は設定を変更できません | Settings cannot be changed while photos are being processed | `E_BATCH_RUNNING` |
| MSG-032 | Info | 接続できました | Connected | testConnection succeeded |
| MSG-033 | Error | 接続できませんでした。リージョンと ID プール ID を確認してください | Could not connect. Check the region and the identity pool ID | testConnection failed |
| MSG-034 | Error | フォルダを選択できませんでした | Could not select the folder | `E_PICK_FAILED` / `E_NO_ACTIVITY` |
| MSG-040 | Input error | 入力してください | Required | `V_REQUIRED` |
| MSG-041 | Input error | リージョンの形式が正しくありません（例: ap-northeast-1） | Invalid region (e.g. ap-northeast-1) | `V_REGION_FORMAT` |
| MSG-042 | Input error | バケット名の形式が正しくありません | Invalid bucket name | `V_BUCKET_FORMAT` |
| MSG-043 | Input error | 使用できない文字が含まれています。先頭と末尾の「/」は不要です | Contains characters that are not allowed. Leave out the leading and trailing "/" | `V_PREFIX_FORMAT` |
| MSG-044 | Input error | ID プール ID の形式が正しくありません | Invalid identity pool ID | `V_POOL_FORMAT` |
| MSG-045 | Input error | ID プールのリージョンが、AWS リージョンと一致しません | The identity pool region does not match the AWS region | `V_POOL_REGION_MISMATCH` |
| MSG-046 | Input error | 0.10〜0.95 の範囲で指定してください | Enter a value from 0.10 to 0.95 | `V_THRESHOLD_RANGE` |
| MSG-047 | Input error | 対象フォルダを選択してください | Choose a target folder | `V_FOLDER_REQUIRED` |
| MSG-035 | Error | 表示言語を保存できませんでした | Could not save the language | When saving the language choice fails (O-06) |
| MSG-099 | Error | 予期しないエラーが発生しました | An unexpected error occurred | `E_UNEXPECTED` |

- **Notification** (foreground service): the title is "snapsort" and the text is the same as MSG-003. The notification is removed when the batch ends. Its text and channel name come from the Android resources `batch_progress` / `batch_channel_name` (`values/` English, `values-ja/` Japanese) in the UI language (O-06).
- **Languages (O-06)**: the messages above and the screen labels (tab names, buttons, field labels, section titles) are defined in `src/i18n/ja.ts` and `src/i18n/en.ts` under the same keys (MSG-xxx → `MSG_xxx`; MSG-003/004/006/020/023 → the formatters `progress` / `completed` / `cancelled` / `savedPhoto` / `autoSavedPhoto`; screen labels are grouped by screen: `common`, `tabs`, `home`, `progressPanel`, `lastRun`, `camera`, `labelPicker`, `settings`). The type of `en.ts` is the shape of `ja.ts`, so a missing or extra key is a compile error. Language names in the Settings choice are always written in their own language (日本語 / English).

---

## 6. External interface design

### 6-1. React Native ⇔ Kotlin (source of truth for the Codegen spec)

```ts
// src/specs/NativeSnapSort.ts
import type { TurboModule } from 'react-native';
import { TurboModuleRegistry } from 'react-native';

export type Settings = {
  targetFolderUri: string | null; targetFolderName: string | null;
  awsRegion: string | null; bucket: string | null; basePrefix: string | null;
  identityPoolId: string | null; confidenceThreshold: number;
};
// Codegen does not accept utility types such as Omit, so everything is written out.
export type SettingsInput = {
  awsRegion: string | null; bucket: string | null; basePrefix: string | null;
  identityPoolId: string | null; confidenceThreshold: number;
};
// field is a key name of SettingsInput or targetFolderUri; code is a V_* code
export type FieldError = { field: string; code: string };
export type SaveResult = { ok: boolean; errors: FieldError[] };
export type FolderInfo = { uri: string; name: string };
export type ConnectionResult = { ok: boolean; errorCode: string | null };
export type ModelInfo = { name: string; version: string; numClasses: number; inputSize: number };
export type AutoCaptureSettings = { enabled: boolean; labels: string[] };  // O-05
export type LanguageSettings = { language: string; deviceLanguage: string };  // O-06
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
  getModelLabels(): Promise<string[]>;                                     // O-05. In class ID order
  getAutoCaptureSettings(): Promise<AutoCaptureSettings>;                  // O-05. Labels not in the model are removed
  saveAutoCaptureSettings(input: AutoCaptureSettings): Promise<AutoCaptureSettings>; // O-05. Returns the saved value
  getLanguageSettings(): Promise<LanguageSettings>;                         // O-06. { language: 'auto'|'ja'|'en', deviceLanguage: 'ja'|'en' }
  saveLanguage(language: string): Promise<void>;                            // O-06. Other values reject with E_UNEXPECTED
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
// RN 0.88 rejects deep imports from react-native/Libraries/..., so import from the top level
import type { CodegenTypes, HostComponent, ViewProps } from 'react-native';
import { codegenNativeCommands, codegenNativeComponent } from 'react-native';

// trigger is 'manual' | 'auto'. label is the label that triggered the auto-capture (O-05)
export type CaptureResult = Readonly<{
  ok: boolean; fileName: string | null; errorCode: string | null; trigger: string; label: string | null;
}>;
export type CameraError = Readonly<{ code: string; message: string }>;
export type CameraReadyChange = Readonly<{ ready: boolean }>;
// state is 'off' | 'loading' | 'watching' | 'saving' | 'waiting' | 'error' (O-05)
export type AutoCaptureStatus = Readonly<{ state: string; errorCode: string | null }>;
export interface NativeProps extends ViewProps {
  active: boolean;
  autoCapture?: CodegenTypes.WithDefault<boolean, false>;                  // O-05
  targetLabels?: ReadonlyArray<string>;                                    // O-05
  threshold?: CodegenTypes.WithDefault<CodegenTypes.Float, 0.5>;           // O-05. The threshold from settings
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

- For each `takePhoto`, `onCaptureResult` is always returned exactly once (1-6). `onCameraError` is sent when the camera could not be started. `onCameraReadyChange` is sent only on a change: when the camera state becomes `OPEN` (`ready=true`), and when it is no longer `OPEN` or the camera is released (`ready=false`). `CameraError.message` is for investigation; the screen shows only the text looked up from `code`.
- For auto-capture (O-05), `onCaptureResult` is sent once only when the capture could be started (`trigger='auto'`). An auto-capture that could not be started is not sent (1-8). `onAutoCaptureStatus` is sent only when the state changes, and not when the view is destroyed.

- **Definition of `processed`**: `uploaded + failed`.
- **`unknown`**: included in `uploaded`.
- **`startedAt` / `finishedAt`**: returned as ISO 8601 with the device time zone.
- `pickTargetFolder` saves only the folder. `saveSettings` does not handle the folder.
- `FieldError.field` returned by `saveSettings` matches the key names of `SettingsInput`. Only when there is no target folder is `targetFolderUri` (`V_FOLDER_REQUIRED`) returned.
- `pickTargetFolder` returns `null` if the selection is cancelled. While a batch is running, it rejects with `E_BATCH_RUNNING`.
- `getBatchStatus` returns `null` if there are no run records at all.

### 6-2. Amazon Cognito identity pool

| Item | Details |
| --- | --- |
| Endpoint | `https://cognito-identity.{region}.amazonaws.com/` (AWS SDK for Kotlin `CognitoIdentityClient`) |
| Operations | `GetId { IdentityPoolId }` → `IdentityId`<br>`GetCredentialsForIdentity { IdentityId }` → `Credentials { AccessKeyId, SecretKey, SessionToken, Expiration }` (enhanced flow) |
| Authentication | Neither API requires signing. The client is configured with anonymous credentials (check the SDK's behavior during implementation) |
| Identity pool settings | Enable guest access (unauthenticated identities). Unauthenticated role = `snapsort-guest-role`. The basic (classic) flow is disabled |
| Error handling | `ResourceNotFoundException`: get the ID again (1-5)<br>`NotAuthorizedException` / `InvalidParameterException`: `CREDENTIALS_ERROR`<br>`TooManyRequestsException` / `IOException` / 5xx: retried |

### 6-3. Amazon S3

| Item | Details |
| --- | --- |
| Endpoint | Virtual-hosted style `https://{bucket}.s3.{region}.amazonaws.com/{key}` (`S3Client`, `forcePathStyle=false`) |
| Operation | `PutObject` (single PUT; photos are assumed to be smaller than 5 GB) |
| Request | `Bucket`, `Key` (4-3 / 2-5), `ContentType` (MIME from SAF), `ContentLength` (SIZE from SAF; if SIZE is not available, read the stream to the end once to count the length without loading it into memory, then reopen it and send), `Body = InputStream.asByteStream(contentLength)`, `Metadata` (basic-design FILE-03) |
| Authentication | SigV4 signing via `CognitoCredentialsProvider` |
| Bucket settings | Block Public Access all ON, object ownership enforced as bucket owner (ACLs disabled), default encryption SSE-S3, lifecycle rules recommended (decided by the operator) |
| Unauthenticated role policy | As in basic-design 7-3 (`s3:PutObject` limited to `arn:aws:s3:::{bucket}/{basePrefix}/*`) |
| Trust policy | `Principal: {Federated: cognito-identity.amazonaws.com}`, `Action: sts:AssumeRoleWithWebIdentity`, `Condition: StringEquals aud={poolId}`, `ForAnyValue:StringLike amr=unauthenticated` |
| Error handling | As in 1-4 and 5-2-2 |

### 6-4. Storage Access Framework (folders on the device)

| Item | Details |
| --- | --- |
| Folder selection | `Intent.ACTION_OPEN_DOCUMENT_TREE` → `takePersistableUriPermission(uri, FLAG_GRANT_READ_URI_PERMISSION or FLAG_GRANT_WRITE_URI_PERMISSION)` |
| Listing | Query `DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, getTreeDocumentId(treeUri))` with `COLUMN_DOCUMENT_ID, DISPLAY_NAME, MIME_TYPE, SIZE, LAST_MODIFIED`. `MIME_TYPE_DIR` is excluded |
| Reading | `buildDocumentUriUsingTree(treeUri, documentId)` → `ContentResolver.openInputStream` |
| Saving a capture | `DocumentsContract.createDocument(resolver, parentDocUri, "image/jpeg", name)` → `openOutputStream(uri, "w")`. No listing beforehand. After creation, query `COLUMN_DISPLAY_NAME`; if it differs from the desired name (a file with the same name existed and the provider used another name such as `name (1).jpg`), delete that file and try `SNAP_…_1.jpg`, `_2` … (up to 100 times) |
| Permission check | treeUri is in `contentResolver.persistedUriPermissions`, with read permission for the batch and write permission for capture |
| Constraints | On Android 11 and later, the storage root and the `Download` folder itself cannot be chosen (OS constraint). Choose a subfolder under `DCIM` or a folder the user has created |

### 6-5. CameraX

| Item | Details |
| --- | --- |
| Use cases | `Preview` (`PreviewView`; `COMPATIBLE` mode = TextureView, so it fits within the React layout; `FILL_CENTER`) + `ImageCapture` (`CAPTURE_MODE_MINIMIZE_LATENCY`) + `ImageAnalysis` (O-05; `STRATEGY_KEEP_ONLY_LATEST`, `OUTPUT_IMAGE_FORMAT_RGBA_8888`, resolution close to 640×480; always bound, with the analyzer set only during auto-capture). Back camera only (front camera, flash and zoom are not handled) |
| Analysis frames (O-05) | After `ImageProxy.toBitmap()`, rotate by `imageInfo.rotationDegrees` to make it upright before inference (normally 90 degrees in portrait. On 2026-12-20 it was confirmed on an emulator that this gives a 480×640 upright image and the same detections as YOLO on a PC) |
| Lifecycle | `bindToLifecycle` on `active=true`; `unbindAll` on `false` or when the Activity stops. After binding, `cameraInfo.cameraState` (LiveData) is observed with the Activity lifecycle, and whether it is `OPEN` is sent via `onCameraReadyChange`. The previous state that LiveData delivers when observation starts is not used (right after a rebind, the previous `OPEN` is still there); only subsequent changes are used for the decision. Observation is removed on release. Only the completion notification of `ProcessCameraProvider.getInstance` for the latest `bind` is used (the generation is advanced on each `bind` and `unbind`, and old notifications are ignored, so that the camera is not bound twice when leaving the tab and coming back immediately) |
| Saving | `ImageCapture.OutputFileOptions.Builder(outputStream)`. CameraX writes the EXIF rotation and capture date/time |
| Error handling | Bind failure: `onCameraError(E_CAMERA_UNAVAILABLE)`. The screen shows a "Restart camera" button, and when it is pressed, the view is recreated (it is also restarted when returning to the tab)<br>Capture failure: `onCaptureResult(ok=false, E_CAPTURE_FAILED)` |
| Layout | React does not lay out the children of a native view, so `PreviewView` is measured and laid out by the view itself in `requestLayout` |

### 6-6. Inference model (YOLO26n / LiteRT)

| Item | Details |
| --- | --- |
| How to obtain | Run `uv run python export_model.py` in `tools/`. It runs `YOLO("yolo26n.pt").export(format="litert", imgsz=640, nms=False)` (FP32). The output is placed at `assets/models/yolo26n.tflite` and `labels.txt` (managed with Git LFS), and the shapes are checked against `model.json`.<br>Note: if `nms=False` is omitted, the output is the pre-NMS `[1, 84, 8400]`. With the combination of torch 2.14 and torchao 0.18, export fails unless `litert_torch` is imported first; the script handles this |
| Input (confirmed) | `[1, 3, 640, 640]` float32 RGB 0–1 (`inputLayout=NCHW`). Confirmed with the actual model on 2026-12-05 |
| Output (confirmed) | `[1, 300, 6]` float32: `x1, y1, x2, y2, score, classId` (`outputFormat=end2end_xyxy_conf_cls`). The bbox is in pixels (0–640). classId is returned as a float, so it is rounded before use. Confirmed with the actual model on 2026-12-05.<br>Results checked in Python: bus image → `bus` 0.925, person image → `person` 0.90 |
| Validation at startup | `ModelLoader` checks the following 3 points. `MODEL_INVALID` on a mismatch.<br>• The input shape and dtype match `inputSize`, `inputLayout` and FLOAT32<br>• The output shape is `[1, maxDetections, 6]` (FLOAT32)<br>• `labels.txt` is not empty and contains neither blank lines nor `unknown`<br>With NMS-free output, the number of classes cannot be read from the tensor, so the match between the number of labels and the number of classes is not validated. Class IDs outside the label range are discarded row by row in `YoloOutputParser` |
| Validation of `model.json` values | `ModelConfig.parse` checks the following. `MODEL_INVALID` on a violation.<br>• Unknown keys are not allowed<br>• `name` and `version` are not whitespace only<br>• `modelFile` and `labelsFile` are file names directly under assets/models (not empty, and not containing `..`, `/` or `\`)<br>• `inputSize` and `maxDetections` are JSON numbers (strings such as `"640"` are not allowed; decided by the user on 2026-12-05)<br>• `inputSize` is 32–4096<br>• `maxDetections` is 1–10000<br>• `inputLayout` is `NCHW` / `NHWC`, and `outputFormat` is `end2end_xyxy_conf_cls` |
| Runtime | LiteRT 2.4.1 Interpreter (`org.tensorflow.lite.Interpreter`; CPU, `numThreads=4`). XNNPACK is enabled by default. LiteRT 2.x is built with Kotlin 2.4, so the app's Kotlin is also 2.4.10 |
| **License** | Ultralytics YOLO26 is **AGPL-3.0**. **It was decided to publish the app's source code under AGPL-3.0** (U-01, 2026-12-05). A `LICENSE` file (full text of AGPL-3.0) is placed at the repository root. The app's settings screen (model information section) shows the license name (AGPL-3.0) and the URL where the source code is published (`https://github.com/tthogho1/snapsort`). Before distribution, check that the licenses of dependencies are compatible with AGPL-3.0 |

---

## 7. Screen component design

### 7-1. Screen transitions

As in basic-design 2-2 (bottom tabs: `Home` / `Camera` / `Settings`; `Home` is shown first). `unmountOnBlur` is not used for the `Camera` tab; `SnapCameraView.active` is switched with `useIsFocused()`.

### 7-2. Components per screen

| Screen | Components | State and logic |
| --- | --- | --- |
| HomeScreen | `SetupBanner` (MSG-001, button to go to the settings screen) / `Text` target folder name / `Button` start / `ProgressPanel` (ProgressBar, counts, stop button) / `LastRunSummary` (MSG-004–007, 010–012) | `useSettings().isComplete`, `useBatch()`, `useToast()`. The start button is disabled when `!isComplete \|\| isRunning`. Before starting, `PermissionsAndroid.request(POST_NOTIFICATIONS)` is called (API 33 and later; continues regardless of the result). Once the stop button is pressed, it stays disabled for the rest of that run. Failures to start or stop are shown as a toast |
| CameraScreen | `SnapCameraView` (preview area) / `Toast` (MSG-020–023; overlaid on the preview, not on the shutter button) / `SetupBanner` (MSG-002) / auto-capture row (`Switch`, "Choose targets" button), target label display (MSG-027), auto-capture state (MSG-024–026, 029, errors) / "Restart camera" button (only after `onCameraError`) / shutter button / `LabelPicker` / `CameraPermissionPrompt` (when there is no permission) | `active = permission granted && useIsFocused() && useForeground()`. `autoOn = saved enabled && target labels exist && folder set && settings loaded`. `autoCapture=autoOn`, `targetLabels` and `threshold` (the threshold from settings, or `THRESHOLD_DEFAULT` if not loaded) are passed to `SnapCameraView`. The auto-capture state is updated by `onAutoCaptureStatus` and reset to `off` when `active` or `autoOn` becomes false. An `onCaptureResult` with `trigger='auto'` does not clear `saving`. The shutter button is disabled when not `active`, when the camera is not ready (`cameraReady`; updated by `onCameraReadyChange` and reset to `false` on `active=false`, start failure and restart), while settings are loading, when no folder is set, while `saving`, while an auto-captured photo is being saved (state `saving`), and when the camera failed to start. When `ready=true` is received, the start-failure display is also cleared. `saving` is cleared when `onCaptureResult` is received (or after `SAVING_TIMEOUT_MS` if it does not arrive) |
| LabelPicker (O-05) | `Modal` (full screen; leaves room for the system bars at the top and bottom) / filter `TextInput` (`keyboardType="visible-password"`: the labels are English, so Android shows a plain Latin keyboard even in Japanese; O-06) / list of label checkboxes (`FlatList`) / number selected / "Cancel" and "Done" | Starts from the saved selection only when opened (the selection is not cleared even if the saved value changes while it is open). Filtering is a case-insensitive substring match. "Done" returns the labels in model order |
| CameraPermissionPrompt | MSG-022 / "Allow camera" (`denied`) or "Open Settings" (`blocked`, `Linking.openSettings()`) | Shows nothing while `checking` |
| SettingsScreen | Folder row (name + "Choose folder") / `FieldInput` × 4 (region, bucket, base folder, identity pool ID; no auto-correct, `keyboardType="visible-password"` so Android shows a plain Latin keyboard without suggestions even in Japanese) / `ThresholdSlider` / connection test button / save button / language choice (O-06: Auto / 日本語 / English, `accessibilityRole="radio"`, testID `language-auto` / `language-ja` / `language-en`; below the buttons) / model information | Input is held in local state. The input fields are refilled from the saved values only when there are no unsaved changes (`dirty`) (input is not lost when switching tabs). Editing a field clears that field's error. On save, `errors` from `saveSettings` are shown below the fields (MSG-040–047). The screen keeps their codes and looks the text up when drawing, so errors already shown follow a language change (O-06). During a batch, the save button and "Choose folder" are disabled (`useBatch().isRunning`). The connection test uses the saved settings, so it is disabled while `dirty`. Results are shown as a toast with `useToast()`. The language choice is applied at once through `useI18n().setLanguage`; a failed save shows MSG-035 |

- `Toast` is overlaid at the bottom of the screen (`position: absolute`). It is placed outside the `ScrollView`, because inside it, it would not be visible when the view is scrolled. It disappears after 3 seconds.

### 7-3. Hook specifications

- **`useBatch()`**
  - On mount, subscribes to `onBatchProgress` and then gets the initial value with `getBatchStatus()`. If an event was received before the initial value, the event's value takes priority (a slow initial fetch does not overwrite a newer state).
  - `isRunning = state ∈ {QUEUED, RUNNING}`.
  - `start()` calls `startBatch()`. `cancel()` calls `cancelBatch()`.
- **`useSettings()`**
  - Calls `getSettings()` every time the screen gains focus.
  - `isComplete` means that `targetFolderUri`, `awsRegion`, `bucket`, `basePrefix` and `identityPoolId` are all non-null.
  - Whether the permission is valid is determined on the native side and returned as a failure of the whole batch (MSG-011).
- **`useI18n()`** (O-06): `lang`, `t` (the table of `lang`), `setting`, `deviceLanguage`, `setLanguage(next)` (resolves `false` if saving failed). Every screen and component reads its text from `t`. Outside `LanguageProvider` (single-component tests) it gives Japanese.
- **`useToast()`**: `toast`, `notify(text, kind)`, `showError(e)` (turns the `code` of a rejection into the text in 5-3, in the UI language) and `hide()`. Toast IDs are sequential, so the same text is shown again.
- **`useCameraPermission()`**: `PermissionsAndroid.check` / `request(CAMERA)`. `never_ask_again` is treated as `blocked`.
  - Checks the first time the app comes to the foreground, and requests once if not granted. After that, it only checks each time the app returns to the foreground (to pick up permission granted in the OS settings; it does not request again on its own).
  - A failure of `request()` (such as no Activity to show it) is treated as `denied`.
- **`useForeground()`**: true while `AppState` is `active`. Used by the camera screen and `useCameraPermission`.
- **`useAutoCapture()`** (O-05)
  - Reads `getModelLabels()` and `getAutoCaptureSettings()` every time the screen gains focus. If a save was made while loading, the loaded value does not overwrite it.
  - `setEnabled(on)` / `setLabels(labels)` switch the display immediately and then call `saveAutoCaptureSettings()`. Saves are done one at a time in the order called (the native side runs on a thread pool, so without queuing the order could be swapped). Only the result of the latest call is applied. On failure, it reverts to the previous saved value and returns false (the screen shows MSG-028).
  - `setLabels([])` also turns auto-capture off.

---

## 8. Test policy overview

Test levels and execution means are not one-to-one. Each test specification (`docs/tests/…`) chooses the execution means per case.

| Target | Main points | Execution means |
| --- | --- | --- |
| `LabelDecider`, `YoloOutputParser`, `ModelConfig` | Choosing the highest score, threshold boundaries (exactly equal, just below), `unknown` when nothing is detected, out-of-range classId, equal scores, padding rows | junit |
| `S3KeyBuilder` | Replacing whitespace, symbols and Japanese file names, truncation at 100 characters, `unknown`, date/time when there is no EXIF | junit |
| `SettingsValidator` | Valid, invalid and boundary values for all fields, region mismatch | junit |
| `RetryPolicy`, `UploadErrorMapper` | Sequence of wait times, classification per exception (IOException / 5xx / 403 / ExpiredToken / NoSuchBucket) | junit |
| `S3Uploader`, `CognitoCredentialsProvider` | Number of retries, re-fetching only once on ExpiredToken, re-fetching the ID, cache expiry (SDK clients replaced with MockK) | junit |
| `PhotoProcessor`, `BatchRunner`, `BatchWorker` | Target filtering (excluding UPLOADED), skipping inference when resending an already classified FAILED photo, continuing the whole batch after one photo fails, cancellation (cancellation after the last photo, stop by the system and resume), count totals | junit (Robolectric; `BatchRunner` is tested without WorkManager, `BatchWorker` with `TestListenableWorkerBuilder`), android-instrumented |
| `BatchScheduler`, `SnapSortModule` | Preventing double start, cancelling a QUEUED run, cleanup at startup, rejecting save and folder change while running, progress events (including the final state after cancellation) | junit (Robolectric + work-testing), android-instrumented |
| `ImageLoader`, `Letterbox` | Downscale ratio, EXIF rotation, corrupt files, PNG / HEIC | junit (Robolectric), android-instrumented |
| `YoloClassifier` + real model | With test images (bus, person, an image with nothing in it), the expected labels (`bus`, `person`, `unknown`) are produced, within 1 second per image | android-instrumented |
| Room DAOs / migrations | Unique constraint, upsert, state transitions, deleting old run records, `observeLatest` emitting the final state after cancellation | android-instrumented |
| Saving a capture (without CameraX) | `PhotoCapturer` steps, deletion on failure and on cancellation, `CaptureFileNamer`, `FolderScanner` excluding 0-byte files | junit (`SafFolderAccess` mocked) |
| SAF / saving a capture | Adding sequence numbers (handling when the real provider uses a different name), deleting the empty file when capture fails | android-instrumented |
| `TargetMatcher`, `AutoCaptureTrigger`, `FrameAnalyzer.onFrame` (O-05) | How targets are chosen (threshold boundary, non-target with a higher score, equal scores, out-of-range classId), conditions for firing and re-watching (boundaries of frame count and time, `busy`, `reset`, `rearm`), de-duplication of state notifications, model load failure | junit |
| `SnapCameraView` auto-capture (O-05) | Starting and stopping the analyzer depending on combinations of props, releasing the model on stop, ignoring delayed notifications from a stopped analyzer, `rearm` after a fire that could not capture, `trigger`/`label` of `CaptureResultEvent`, `AutoCaptureStatusEvent` | junit (Robolectric) |
| Auto-capture screen (O-05) | Switch enabled/disabled, target label display, text per state, toast for auto-capture results, save failure, filtering, Done and Cancel in `LabelPicker`, order of saves in `useAutoCapture` | jest |
| Camera screen | Display per permission state, guidance when no folder is set, shutter button enabled/disabled, result display, restart button | jest (`SnapCameraView` is the mock in `jest.setup.js`; it records `Commands.takePhoto`, and tests send `onCaptureResult` / `onCameraError` / `onCameraReadyChange`) |
| Real camera | Preview display, capture through to save | Maestro (emulator virtual camera) / manual (image quality and rotation on a real device) |
| Auto-capture with a real camera (O-05) | Takes exactly one photo when a target appears, takes the next after the target leaves and comes back, stops when turned off, when switching tabs and in the background | Maestro (emulator virtualscene camera; detection confidence is low in the CG room, so the threshold is lowered for the check) / manual (on a real device, capturing real objects with the threshold left at 0.50) |
| RN screens and hooks | Guidance when settings are missing, buttons enabled/disabled, progress display, converting error codes to text, display of input errors | jest (React Native Testing Library 14 + test-renderer; the TurboModule is mocked with `src/test/mockSnapSort.ts`, and progress events are sent with `DeviceEventEmitter`) |
| AWS configuration (Terraform) | Input validation (region, bucket name, base folder), guest permission limited to `s3:PutObject` on `{bucket}/{base_prefix}/*`, public access block, optional cost alert and deletion rule | `terraform test` (AWS provider mocked; does not connect to AWS) |
| End-to-end operation | Settings → capture → batch → completion display, resend after restart, cancellation | Maestro (uses a test bucket and identity pool) |

- **Test data**: placed in `android/app/src/androidTest/assets/images/` (Git LFS).
  - In place: `bus.jpg` (expected `bus`), `person.jpg` (expected `person`), `empty.jpg` (plain; expected `unknown`). `bus.jpg` and `person.jpg` are images bundled with Ultralytics (AGPL-3.0).
  - To be added: a corrupt JPEG, an image with EXIF rotation.
- **Verifying S3**: with Maestro, the keys sent to the test bucket are checked and deleted after the test with the AWS CLI (with the operator's permissions).
- **jest configuration**: React Navigation and others are distributed as ESM, so they are included in Babel transformation via `transformIgnorePatterns` in `jest.config.js`.

---

## 9. Open issues and items to check during implementation

| No | Item | How this document handles it | Who to check with |
| --- | --- | --- | --- |
| U-01 | Handling the AGPL-3.0 license of YOLO26 | **Decided**: publish the source code under AGPL-3.0 (6-6). Published at `https://github.com/tthogho1/snapsort` | User (product owner) |
| U-02 | Tensor shapes and layout of the actual exported YOLO26n | **Resolved (2026-12-05)**: input `[1,3,640,640]` NCHW, output `[1,300,6]` (when exported with `nms=False`). Reflected in 6-6 | — |
| U-03 | Dependency setup and APK size when using the AWS SDK for Kotlin on Android (minSdk 26) | **Resolved (2026-12-06)**: SDK 1.9.53 (`s3`, `cognitoidentity`) is used as is. On an emulator (API 35), it was confirmed that temporary credentials are obtained from a real identity pool and sending to S3 succeeds. Behavior on a real API 26 device has not been confirmed | Check on a real API 26 device in system testing |
| U-04 | How to send with providers whose SAF `SIZE` is not available | **Implemented**: as in 6-3, read the stream once to count the length, then reopen it and send | — |
| U-05 | Auto-capture (O-05) detection on a real device with threshold 0.50, and the values for preventing burst capture (2 frames, 2 seconds) | In the emulator's CG room, scores only reach about 0.17 at most, so behavior was checked with a threshold of 0.10 (2026-12-20). Detection with real objects, heat and battery, and whether the values are appropriate are to be checked on a real device | System testing on a real device |
| U-06 | On the label selection screen, right after typing in the filter field and closing the keyboard with "Back", the first tap on "Done" sometimes has no effect (emulator) | Cause not identified (not found in the code's state transitions). Check whether it reproduces on a real device | System testing on a real device |
