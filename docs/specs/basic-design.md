# snapsort Basic Design

- Created: 2026-12-05
- Version: 0.3 (2026-12-21: added O-06 UI language; translated into English)
- Previous: 0.2 (2026-12-20: added O-05 auto-capture)
- Inputs: `docs/specs/requirements-definition.md` (approved), `docs/ideas/idea-summary.md`

## 0. System Overview

snapsort is an app that classifies the photos on an Android device with YOLO26 running on the device, and automatically sends each original photo, unchanged, to the S3 folder named after its classification label.

- **Entry points**
  - **Folder batch processing**: the user starts it from the app, and it processes all unprocessed photos in the folder chosen in Settings in one go.
  - **Camera capture**: it only saves the photo taken to the target folder. Classification and sending happen in the next batch run.
- **Classification**:
  - Inference runs on the device (LiteRT).
  - The label of the single detection with the highest confidence is used. If no detection is at or above the threshold, the label is `unknown`.
- **Sending**:
  - Temporary credentials are obtained through Cognito identity pool guest access, and the photo is sent to S3 with `PutObject`.
  - There is no dedicated backend server.
- **Recording**: the processing state is recorded in an on-device DB (Room) to prevent duplicate sends. Photos that failed to send are sent again in the next batch run.

---

## 1. Architecture Design

### 1-1. System Configuration

- Division of roles in the app
  - The React Native (TypeScript) layer is responsible only for the screens and status display.
  - Folder reading, inference, capture, S3 sending and DB recording are all done in the Kotlin native layer.
  - JS ⇔ Kotlin are connected with a TurboModule. The camera preview is displayed as a Fabric native component.
- Batch processing runs as a WorkManager worker. Running it as a foreground service lets it continue to the end even if the screen is closed.
- Camera capture only saves the photo to the target folder. The saved photo is processed as an ordinary file in the next batch run. This leaves a single path for classification and sending: batch processing (`PhotoProcessor`).

```mermaid
graph TB
  subgraph Device[User's Android device]
    subgraph JS[JS thread（Hermes）]
      RN[React Native UI<br/>Home / Camera / Settings]
    end
    subgraph Native[Kotlin native layer]
      Mod[SnapSortModule<br/>TurboModule]
      CamView[SnapCameraView<br/>Fabric component]
      Worker[BatchWorker<br/>WorkManager]
      Proc[PhotoProcessor<br/>classify→send→record]
      Cls[YoloClassifier<br/>LiteRT]
      Up[S3Uploader<br/>AWS SDK for Kotlin]
      Cred[CredentialsProvider<br/>Cognito guest]
      Repo[(Room DB<br/>processing records)]
      DS[(DataStore<br/>settings)]
      Assets[assets/models<br/>yolo26n.tflite + labels]
    end
    Folder[(Target folder<br/>SAF tree URI)]
  end
  subgraph AWS[AWS]
    Cog[Cognito identity pool<br/>guest access]
    S3[(S3 bucket<br/>{basePrefix}/{label}/)]
  end

  RN -->|function calls| Mod
  RN -->|props / commands| CamView
  Mod -->|enqueue / subscribe to progress| Worker
  Mod <--> DS
  Mod <--> Repo
  Worker --> Proc
  CamView -->|save captured image| Folder
  Worker -->|list files| Folder
  Proc -->|read| Folder
  Proc --> Cls --> Assets
  Proc --> Up --> Cred
  Proc --> Repo
  Cred -->|HTTPS| Cog
  Up -->|HTTPS PutObject| S3
  Mod -.->|onBatchProgress / onCaptureResult（save result）| RN
```

### 1-2. Software Configuration

| Component | Product / technology | Version | Role |
| --- | --- | --- | --- |
| UI framework | React Native (New Architecture) | 0.88.1 | Screen rendering, status display |
| JS engine | Hermes | Bundled with RN | JS execution |
| Native language | Kotlin | 2.4.10 (RN 0.88 defaults to 2.2.0; raised because LiteRT 2.x is built with Kotlin 2.4) | All native processing |
| Camera | CameraX (core / camera2 / lifecycle / view) | 1.6.0 | Preview, still capture (ImageCapture) |
| Inference engine | LiteRT (`com.google.ai.edge.litert:litert`; CPU; GPU Delegate optional) | 2.4.1 | YOLO26n inference (uses the `org.tensorflow.lite.Interpreter` API) |
| Folder access | Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE`, DocumentFile) | AndroidX | Persistent read/write permission for the chosen folder |
| Background execution | WorkManager (foreground worker) | 2.9.x or later | Batch processing |
| On-device DB | Room (SQLite) | 2.6.x or later | Processing records |
| Settings storage | Jetpack DataStore (Preferences) | 1.1.x or later | S3 settings, classification settings, target folder |
| AWS SDK | AWS SDK for Kotlin (`cognitoidentity`, `s3`) | 1.x | Obtaining temporary credentials, sending to S3 |
| Image metadata | AndroidX ExifInterface | 1.3.x or later | Reading capture date/time and rotation |
| Concurrency | Kotlin Coroutines | 1.8.x or later | Keeping inference and sending off the UI thread |
| Runtime environment | Android | minSdk 26 / compileSdk 37 / targetSdk 36 (matching the RN 0.88 template) | 64-bit devices (arm64-v8a preferred) |

### 1-3. Network Configuration

- The only communication is HTTPS (TLS 1.2 or later) from the device to AWS. There are no listening ports or servers.
- There are two endpoints:
  - Cognito Identity endpoint (`cognito-identity.{region}.amazonaws.com`)
  - S3 endpoint (`{bucket}.s3.{region}.amazonaws.com`)
- Inference does not use the network. Classification works offline; only sending fails.

```mermaid
graph LR
  Dev[Developer] -->|APK / AAB| Dist[Distribution<br/>Google Play internal testing or APK]
  Dist -->|install| User[User's Android device]
  User -->|HTTPS: GetId / GetCredentialsForIdentity| Cog[Cognito identity pool]
  User -->|HTTPS: PutObject（SigV4-signed with temporary credentials）| S3[(S3 bucket<br/>private, SSE-S3)]
  Admin[Bucket operator] -->|AWS console / CLI| S3
  Admin --> Cog
```

### 1-4. Application Function Configuration

| ID | Function (requirement ID) | Summary | Implementation |
| --- | --- | --- | --- |
| AF-01 | Target folder setting (F-01) | Choose a folder with SAF, obtain a persistent permission and save it | Settings screen + TurboModule `pickTargetFolder` |
| AF-02 | Folder batch processing (F-02, F-07) | List unprocessed and failed photos and process them one at a time | Home screen + `startBatch` + BatchWorker |
| AF-03 | Camera capture (F-03) | Take a photo, save it to the target folder and report the save result (classification and sending are done by AF-02) | Camera screen + SnapCameraView |
| AF-04 | Photo classification (F-04) | Run inference with YOLO26n and decide one label | YoloClassifier |
| AF-05 | Automatic S3 sending (F-05) | PutObject the original photo using temporary credentials | S3Uploader + CredentialsProvider |
| AF-06 | Processing records (F-06) | Record the processing state and prevent duplicate sends | Room (`photo_record`) |
| AF-07 | S3 settings (F-08) | Enter, validate and save the destination | Settings screen + `saveSettings` |
| AF-08 | Classification settings (F-09) | Change the confidence threshold | Settings screen + `saveSettings` |
| AF-09 | Model replacement support (F-10) | Externalize the model, labels and input/output spec in `model.json` | assets + ModelConfig |
| AF-10 | Auto-capture (O-05) | Watch the camera preview with YOLO and take a photo when a chosen label appears (saving is the same as AF-03) | Camera screen + SnapCameraView (ImageAnalysis) + FrameAnalyzer |
| AF-11 | UI language (O-06) | Shows the screens, messages and the batch progress notification in Japanese or English. Auto follows the app's Android language | Settings screen + LanguageProvider (JS) + SettingsRepository / BatchNotifications (native) |

Note: O-01, O-03 and O-04 (nice-to-have functions) are out of scope for the MVP. O-05 (auto-capture) was added on 2026-12-20 (AF-10), and O-06 (UI language) on 2026-12-21 (AF-11). O-02 (cancel), however, is easy to implement with WorkManager cancellation, so only the `cancelBatch` entry point is provided.

### 1-5. Technology Stack

This is the authoritative source for project-specific tool choices (they are not written in CLAUDE.md).

| Category | Technology | Notes |
| --- | --- | --- |
| Languages | TypeScript 5 / Kotlin 2 | |
| UI | React Native (New Architecture enabled) | `newArchEnabled=true`. Navigation uses React Navigation (bottom tabs) |
| Native | Kotlin + CameraX + LiteRT + SAF + WorkManager | |
| Inference model | YOLO26n detection model (COCO, 80 classes). LiteRT format, FP32 (NMS-free output) | Ultralytics `model.export(format="litert", nms=False)` (`tools/export_model.py`). Without `nms=False` the output is the raw form that needs NMS. Use w8a32 if a smaller file is wanted |
| On-device data | Room (processing records) / DataStore (settings) | |
| Cloud | Amazon S3, Amazon Cognito identity pool (guest access), IAM | No dedicated server |
| AWS configuration management | Terraform 1.6 or later (AWS provider 6.x). `infra/terraform/` | Creates the bucket, identity pool, guest role and optional cost alert. The operator runs `terraform apply` |
| AWS integration | AWS SDK for Kotlin (`cognitoidentity`, `s3`) | |
| Unit tests (native side) | junit (JUnit 5 + Robolectric + MockK, `./gradlew testDebugUnitTest`) | Preprocessing, output parsing, label decision, S3 key generation, input validation, retry decisions |
| Unit and integration tests (UI side) | jest (Jest + React Native Testing Library 14 + test-renderer) | The TurboModule is mocked |
| AWS configuration checks | `terraform fmt` / `validate` / `test` (with a mocked AWS provider) | Checks input validation and guest permissions without connecting to AWS |
| Integration tests (on device) | android-instrumented (`./gradlew connectedDebugAndroidTest`) | Inference with the real model, Room, SAF, WorkManager |
| System and screen integration tests | Maestro | Run on an emulator or a real device. S3 uses a test bucket |
| Type checking / lint / formatter | tsc / ESLint / Prettier / ktlint / Android Lint | |
| CI | GitHub Actions (build, unit tests) | Distribution is manual |
| UI language (O-06) | JS text tables (`src/i18n`: Japanese, English); Android resources `values/` (English, the default) and `values-ja/` (Japanese); per-app language (Android 13+) declared with `android:localeConfig` | The JS tables hold the screen text; the Android resources hold only the notification text |

> Test levels (unit, integration, system) and execution tools are not one-to-one. The tool is chosen as the means of running each test case.

---

## 2. Screen Design

### 2-1. Screen List

| ID | Screen | Summary | From | To |
| --- | --- | --- | --- | --- |
| SCR-01 | Home screen (initial screen) | Starts batch processing and shows its progress and result. Guides the user to the Settings screen if settings are missing | Launch / tab | SCR-02, SCR-03 |
| SCR-02 | Camera screen | Takes photos and saves them to the target folder. Turns auto-capture (O-05) on/off and chooses its target labels | Tab | SCR-01, SCR-03 |
| SCR-03 | Settings screen | Sets the UI language (O-06), target folder, S3 settings and threshold | Tab / guidance on SCR-01 | SCR-01, SCR-02 |

> The three screens are switched with bottom tabs (Home / Camera / Settings). The camera runs only while the Camera screen is shown.

### 2-2. Screen Transitions

```mermaid
flowchart LR
  Start((Launch)) --> SCR01[SCR-01 Home]
  SCR01 <-->|tab| SCR02[SCR-02 Camera]
  SCR01 <-->|tab / guidance when settings are missing| SCR03[SCR-03 Settings]
  SCR02 <-->|tab| SCR03
```

### 2-3. Screen Specifications

#### SCR-01: Home screen

**Display items**

| Item | Type | Description | Validation |
| --- | --- | --- | --- |
| Target folder name | Text | Name of the configured folder. "Not set" if not configured | — |
| Missing-settings guidance | Banner + button | Shown when the target folder or the S3 settings are not set; navigates to the Settings screen | — |
| Start button | Button | Starts batch processing. Disabled when settings are missing and while processing | — |
| Progress | ProgressBar + Text | `processed count / target count`, and the counts of successes, failures and unknown | — |
| Stop button | Button | Shown only while processing (the O-02 entry point) | — |
| Last result | Text | Start date/time, final state, and counts of successes, failures and unknown for the previous run | — |

**Processing**

| Action | Trigger | Processing |
| --- | --- | --- |
| Initial display | Screen shown | Use `getSettings()` to determine whether the settings are complete. Use `getBatchStatus()` to show the running job or the previous result |
| Start processing | Start button | If notification permission (Android 13 or later) is not granted, request it (processing continues even if it is denied). Then call `startBatch()`. If a run is already in progress, show that run |
| Progress update | `onBatchProgress` received | Update the progress display. When `state` becomes completed, failed or cancelled, reflect it in the last-result area |
| Error display | Failure of `startBatch()` / `cancelBatch()` | Show it in a message at the bottom of the screen that disappears after a few seconds (toast) |
| Stop | Stop button | Call `cancelBatch()`. Processing stops once the photo being processed is finished |

#### SCR-02: Camera screen

**Display items**

| Item | Type | Description | Validation |
| --- | --- | --- | --- |
| Camera preview | SnapCameraView (native) | Rear camera feed (front camera, flash and zoom are not supported) | — |
| Take photo button | Button | Takes a photo. Disabled while saving ("Saving…"), while an auto-capture photo is being saved, while the camera is not running (including until the camera has finished opening, i.e. until readiness is received via `onCameraReadyChange`), and when the target folder is not set | — |
| Save result | Toast (disappears after a few seconds) | "Saved (classified and sent next time)" and the saved file name. On failure, the error. Shown over the preview without covering the take photo button (so the user can keep taking photos) | — |
| Missing-settings guidance | Banner | If the target folder is not set, the take photo button is disabled (S3 settings are not needed for capture) | — |
| Restart camera | Button | Shown only when the camera could not be started. Pressing it starts the camera again | — |
| Permission guidance | Screen display | When there is no camera permission, shows an explanation (MSG-022) instead of the preview, together with "Allow camera" (if the permission was denied) or "Open Settings" (if "Don't ask again" was chosen) | — |
| Auto-capture switch (O-05) | Switch | Turns auto-capture on/off. Disabled (shown as off) when the target folder is not set, when there are 0 target labels, or before the label list has loaded | — |
| Choose targets (O-05) | Button | Opens the label selection screen (below) | — |
| Target labels (O-05) | Text | Shows the chosen labels in model order, as in "Targets: person, dog". MSG-027 if there are none | — |
| Auto-capture status (O-05) | Text | Shown only when auto-capture is on. Getting ready (MSG-026), watching (MSG-024), saving (MSG-029), waiting for the target to leave (MSG-025), error (model could not be loaded: MSG-012) | — |
| Label selection screen (O-05) | Modal | Choose multiple labels from the model's label list with checkboxes. Shows a filter input field and the number of labels chosen. "Done" saves; "Cancel" and Back make no change | — |

**Processing**

| Action | Trigger | Processing |
| --- | --- | --- |
| Permission check | Screen shown | Check the `CAMERA` permission and, if not granted, request it once. If denied, show an explanation and either a way to allow it again or a link to the OS settings screen. Check again each time the app returns to the foreground (to pick up a permission granted in the OS settings) |
| Capture | Take photo button | Call the `takePhoto` command of `SnapCameraView`. The native side saves the photo to the target folder as `SNAP_yyyyMMdd_HHmmss.jpg` (appending `_1`, `_2`… if the name already exists). No processing record is created (the next batch run finds it as unprocessed) |
| Result display | `onCaptureResult` received | Show the save result and re-enable the take photo button. Exactly one result arrives per capture |
| Ready | `onCameraReadyChange` received | `ready=true` enables the take photo button (if startup had failed, treat it as having recovered on its own and hide the restart button). `ready=false` disables it |
| Startup failure | `onCameraError` received | Show the error and the "Restart camera" button. The camera is also restarted when the user returns to the tab or the app returns to the foreground |
| Stop | Screen hidden / background | Set `active=false` and release the camera (also release auto-capture watching and its model) |
| Auto-capture load (O-05) | Screen shown | Read `getModelLabels()` and `getAutoCaptureSettings()`. Labels not in the model are removed from the result |
| Auto-capture on/off (O-05) | Switch | Switch the display immediately and save with `saveAutoCaptureSettings()`. Saves are performed one at a time in call order. On failure, revert to the previously saved value and show MSG-028 |
| Target label selection (O-05) | "Done" on the label selection screen | Save the chosen labels in model order. If the selection is reduced to 0, auto-capture is also turned off |
| Auto-capture (O-05) | `autoCapture=true`, target labels exist, and the camera is running | The native side analyzes the preview (up to 5 frames/s) and takes a photo when any target label appears at or above the configured threshold in 2 consecutive frames. The capture method and save location are the same as "Capture". After a capture, the next one is not taken until the target has been absent for at least 2 seconds (and at least 3 frames) |
| Auto-capture result (O-05) | `onCaptureResult` (`trigger='auto'`) | Show "Auto-captured (label): file name" (MSG-023), or the error on failure. Does not clear the "Saving…" state of a manual capture |
| Auto-capture status (O-05) | `onAutoCaptureStatus` | Update the status display. While `saving`, the take photo button is disabled (only one photo can be saved at a time) |

#### SCR-03: Settings screen

**Display items**

| Item | Type | Description | Validation |
| --- | --- | --- | --- |
| Language (O-06) | Radio group | Auto (device: <language>) / 日本語 / English. Each language is written in its own language. Below the Save and Test connection buttons, above Model information, so the S3 form keeps its place on the screen | — |
| Target folder | Text + Button | "Choose folder" opens the SAF folder picker | Selection required |
| AWS region | TextInput | e.g. `ap-northeast-1` | Required. `^[a-z]{2}(-[a-z]+)+-\d$` |
| Bucket name | TextInput | e.g. `snapsort-photos` | Required. 3–63 characters, `^[a-z0-9][a-z0-9.-]*[a-z0-9]$`, must not contain `..` |
| Base folder | TextInput | e.g. `snapsort` | Required. 1–200 characters, `^[A-Za-z0-9!_.*'()/-]+$`. Leading/trailing `/`, `//`, `..` and `\` are not allowed |
| Cognito identity pool ID | TextInput | e.g. `ap-northeast-1:xxxxxxxx-...` | Required. `^[a-z]{2}(-[a-z]+)+-\d:[0-9a-f-]{36}$`. The region part must match "AWS region" |
| Confidence threshold | Slider + Text | 0.10–0.95 (steps of 0.05), default 0.50 | Within range |
| Test connection button | Button | Checks whether temporary credentials can be obtained | — |
| Save button | Button | Validates the input and saves it | — |
| Model information | Text | Name and number of classes of the model in use (read-only) | — |

**Processing**

| Action | Trigger | Processing |
| --- | --- | --- |
| Initial display | Screen shown | Display `getSettings()` and `getModelInfo()` |
| Language change (O-06) | Tap a language option | Applied at once, apart from the form's Save: every screen switches to the chosen language, and `saveLanguage()` saves it. Saves run one at a time in the order chosen. If a save fails, the screen goes back to the last saved choice and MSG-035 is shown. Available while batch processing is running (it changes only how the app is shown) |
| Folder selection | Choose folder button | Call `pickTargetFolder()`. Persist the read/write permission for the chosen tree URI (write access is also used to save captured photos). When the folder is changed, release the permission for the previous folder. Not available while batch processing is running (because it would release the permission for the folder in use; the button is also disabled) |
| Save | Save button | `saveSettings()`; the native-side validation is authoritative. Errors are shown per field. Cannot save while batch processing is running (the button is also disabled) |
| Navigating away while editing | Switching tabs | Unsaved input is kept. The input fields are refilled with the saved values only when there are no unsaved changes |
| Test connection | Test connection button | Call `testConnection()`. Checks only whether temporary credentials can be obtained from Cognito. Write permission to S3 is confirmed by an actual send. Because it tests with the saved settings, it is disabled while there are unsaved changes |
| Result display | Completion of save, test connection or folder selection | Show it in a message at the bottom of the screen that disappears after a few seconds (toast). It is shown in a position that is visible even when the screen is scrolled |

---

## 3. API Design (Native Module Interface and AWS APIs)

This system has no server API (`docs/specs/api/openapi.yaml` is not created). Instead, this section defines the React Native ⇔ Kotlin interface and the AWS APIs used. The authoritative sources are the Codegen spec files (`src/specs/NativeSnapSort.ts`, `src/specs/SnapCameraViewNativeComponent.ts`).

### 3-1. TurboModule Public Functions (SnapSortModule)

| Function | Signature (TS) | Summary |
| --- | --- | --- |
| `getSettings` | `getSettings(): Promise<Settings>` | Reads the settings from DataStore. Unset items are `null` |
| `saveSettings` | `saveSettings(input: SettingsInput): Promise<SaveResult>` | Validates and saves. `SaveResult = { ok: boolean, errors: FieldError[] }` |
| `pickTargetFolder` | `pickTargetFolder(): Promise<FolderInfo \| null>` | Chooses a folder with SAF, persists the permission and saves it. `null` if cancelled |
| `testConnection` | `testConnection(): Promise<ConnectionResult>` | Checks whether temporary credentials can be obtained from Cognito |
| `getModelInfo` | `getModelInfo(): Promise<ModelInfo>` | `{ name, version, numClasses, inputSize }` |
| `startBatch` | `startBatch(): Promise<string>` | Enqueues batch processing and returns the run ID. If a run is in progress, returns its ID (does not enqueue a duplicate) |
| `cancelBatch` | `cancelBatch(): Promise<void>` | Cancels the running batch |
| `getBatchStatus` | `getBatchStatus(): Promise<BatchStatus \| null>` | Status of the running job, or of the latest run |
| `getModelLabels` (O-05) | `getModelLabels(): Promise<string[]>` | Label list of the bundled model (in class ID order) |
| `getAutoCaptureSettings` (O-05) | `getAutoCaptureSettings(): Promise<AutoCaptureSettings>` | Saved auto-capture settings. Labels not in the model are removed, and the rest are returned in model order |
| `saveAutoCaptureSettings` (O-05) | `saveAutoCaptureSettings(input: AutoCaptureSettings): Promise<AutoCaptureSettings>` | Saves the settings. Labels not in the model are discarded, and the saved value is returned |
| `getLanguageSettings` (O-06) | `getLanguageSettings(): Promise<LanguageSettings>` | The saved language choice and the app's Android language |
| `saveLanguage` (O-06) | `saveLanguage(language: string): Promise<void>` | Saves `auto` / `ja` / `en` and renames the notification channel. Any other value is rejected (`E_UNEXPECTED`) |

### 3-2. Events and Native Components

| Kind | Name | Payload / props | Summary |
| --- | --- | --- | --- |
| Event (Native → JS) | `onBatchProgress` | `BatchStatus` | Sent each time processing of one photo finishes and whenever the state changes. Because it watches and sends the latest row of the run record (`batch_run`), the final state written after a cancel always arrives |
| Component | `SnapCameraView` | `active: boolean` | Runs the camera while `true` (Preview + ImageCapture + ImageAnalysis) |
| Component (O-05) | `SnapCameraView` | `autoCapture?: boolean` (default false), `targetLabels?: string[]`, `threshold?: number` (default 0.5) | While `active`, `autoCapture` and a non-empty `targetLabels`, analyzes the preview and captures automatically. `threshold` is the threshold from the Settings screen |
| Command | `SnapCameraView.takePhoto()` | None | Takes a photo and saves it to the target folder |
| Event (component) | `onCaptureResult` | `CaptureResult` | Save result of one captured photo |
| Event (component) | `onCameraError` | `{ code: string, message: string }` | Camera error |
| Event (component) | `onCameraReadyChange` | `{ ready: boolean }` | The camera has opened and is ready to take photos (`true`) / is no longer in that state (`false`) |
| Event (component, O-05) | `onAutoCaptureStatus` | `{ state: 'off' \| 'loading' \| 'watching' \| 'saving' \| 'waiting' \| 'error', errorCode: string \| null }` | Sent when the auto-capture state changes. Not sent when the view is destroyed |

### 3-3. Main Data Types

| Type | Fields |
| --- | --- |
| `Settings` | `targetFolderUri: string \| null`, `targetFolderName: string \| null`, `awsRegion: string \| null`, `bucket: string \| null`, `basePrefix: string \| null`, `identityPoolId: string \| null`, `confidenceThreshold: number` |
| `FieldError` | `field: string`, `code: string`, `message: string` |
| `BatchStatus` | `runId: string`, `state: 'QUEUED' \| 'RUNNING' \| 'SUCCEEDED' \| 'FAILED' \| 'CANCELLED'`, `total`, `processed`, `uploaded`, `failed`, `unknown: number`, `startedAt: string`, `finishedAt: string \| null`, `errorCode: string \| null` |
| `CaptureResult` | `ok: boolean`, `fileName: string \| null`, `errorCode: string \| null`, `trigger: 'manual' \| 'auto'`, `label: string \| null` (the label that triggered the auto-capture) |
| `AutoCaptureSettings` (O-05) | `enabled: boolean`, `labels: string[]` |
| `LanguageSettings` (O-06) | `language: string` (`auto` / `ja` / `en`), `deviceLanguage: string` (`ja` / `en`: the app's Android language) |

- `BatchStatus.state` becomes `FAILED` only when the run as a whole cannot continue. Specifically: missing settings, loss of the folder permission, or failure to load the model.
- A failure of an individual photo is counted in `failed`, and the run as a whole continues.

### 3-4. AWS APIs Used

| API | Caller | Purpose |
| --- | --- | --- |
| Cognito Identity `GetId` | CredentialsProvider | Obtains the guest ID (first time only; the ID is saved in DataStore and reused) |
| Cognito Identity `GetCredentialsForIdentity` | CredentialsProvider | Obtains temporary credentials (valid for 1 hour). They are refreshed once less than 5 minutes remain before expiry |
| S3 `PutObject` | S3Uploader | Sends the original photo, with `Content-Type` and user-defined metadata (5-2 FILE-03) |

---

## 4. Batch Processing Design

### 4-1. Batch List

| ID | Batch | When it runs | Summary |
| --- | --- | --- | --- |
| BAT-01 | Folder batch processing (BatchWorker) | When processing is started on the Home screen (only when the user starts it; no scheduled runs) | Classifies and sends the unprocessed and failed photos in the target folder |

### 4-2. BAT-01 Details

- **Execution method**:
  - A WorkManager `OneTimeWorkRequest`. Unique name `snapsort-batch` with `ExistingWorkPolicy.KEEP`, so it is never started twice.
  - Runs as a foreground service (type `dataSync`) via `setForeground()`, showing progress in a notification.
  - The notification text (MSG-003) and its channel name are in the UI language (O-06): the language chosen in Settings, or for Auto the app's Android language. It is read once at the start of a run.
  - No network constraint is set (classification and recording proceed even offline).
- **Input**:
  - Settings in DataStore
  - List of files directly under the target folder (queried with `DocumentsContract`)
  - Processing records in Room
- **Processing**:
  1. Check that the settings and the folder permission are valid. If not, set the whole run to `FAILED` (errorCode: `SETTINGS_INCOMPLETE` / `FOLDER_PERMISSION_LOST`).
  2. List the files directly under the target folder and filter them by MIME type (`image/jpeg`, `image/png`, `image/heic`, `image/heif`). Subfolders are not included. 0-byte files are not included either (photos still being saved by the camera; they are picked up next time).
  3. For each file, look up the processing record by `(folder_uri, document_id)` and target the following photos:
     - Those with no record
     - Those whose state is `PENDING` or `FAILED`
     - Those whose state is `UPLOADED` are excluded.
  4. Fix the target count and report progress.
  5. Call `PhotoProcessor.process()` for one photo at a time (the PhotoProcessor flow below). Update progress after each photo. If cancelled, stop once the current photo is finished.
  6. On completion, update `batch_run` (`SUCCEEDED` / `CANCELLED` / `FAILED`).
     - If the cancel arrives after the last photo (no unprocessed photos remain), the state is `SUCCEEDED`.
     - If the system, rather than the user, stopped the run (execution time limit, change in constraints, etc.), it is left as `RUNNING`. WorkManager resumes the same run, and that attempt counts from 0 again (photos already sent drop out of the targets).
- **PhotoProcessor flow (per photo)**:
  1. Create a processing record with `PENDING` (reuse it if it already exists).
  2. Load the image. It is downscaled on load as long as the long side stays at 640 or more, and EXIF rotation is applied.
  3. Run inference with YOLO26n and decide the label (including `unknown`).
  4. Generate the S3 key and `PutObject` the original file's bytes unchanged.
  5. On success record `UPLOADED`; on failure record `FAILED` with the error code and the attempt count.
- **Output**: photos on S3, updated processing and run records, progress events.
- **Error behavior**:
  - **Image cannot be read (corrupt or unsupported)**: mark that photo `FAILED` (`DECODE_ERROR`) and move on.
  - **Inference failed**: mark that photo `FAILED` (`INFERENCE_ERROR`) and move on.
  - **Sending failed**:
    - Network error, 5xx, throttling: retry up to 3 times (waits of 1, 2 and 4 seconds, with jitter).
    - Expired credentials (`ExpiredToken`): obtain new credentials and retry once.
    - 403 (forbidden) or misconfiguration: do not retry; mark `FAILED` (`UPLOAD_FORBIDDEN`, etc.).
  - **No network**: only classify; mark the send `FAILED` (`NETWORK_UNAVAILABLE`). It is sent again in the next batch run.
  - **The app process was terminated**: photos left as `PENDING` become targets next time. Run records left as `QUEUED` / `RUNNING` without WorkManager resuming the run are closed at the next launch (`FAILED` or `CANCELLED`).

---

## 5. Report and File Design

### 5-1. Report and File List

| ID | Name | Output trigger | Format | Summary |
| --- | --- | --- | --- | --- |
| FILE-01 | Model set (input) | When the inference engine is initialized | `.tflite` + `labels.txt` + `model.json` | Bundled in `assets/models/`. The unit of replacement |
| FILE-02 | Captured photo (output) | When a photo is taken with the camera | JPEG | Saved in the target folder as `SNAP_yyyyMMdd_HHmmss.jpg` |
| FILE-03 | S3 object (output) | After classification | Original format, unchanged | `{basePrefix}/{label}/{sent file name}` |

### 5-2. Report and File Specifications

#### FILE-01: Model set

- **`yolo26n.tflite`**
  - Created with Ultralytics `YOLO("yolo26n.pt").export(format="litert", nms=False)` (FP32, NMS-free output). The steps are in `tools/export_model.py`.
  - Note that omitting `nms=False` makes the output the raw pre-NMS shape (`[1, 84, 8400]`).
  - Stored uncompressed in the APK (`androidResources.noCompress += "tflite"`) and loaded with a memory map.
- **`labels.txt`**: one class per line. The line number corresponds to the class ID (0-based). COCO, 80 classes.
- **`model.json`**: externalizes the model's input/output spec. Edit this when replacing the model.

  ```json
  {
    "name": "yolo26n-coco",
    "version": "1",
    "modelFile": "yolo26n.tflite",
    "labelsFile": "labels.txt",
    "inputSize": 640,
    "inputLayout": "NCHW",
    "outputFormat": "end2end_xyxy_conf_cls",
    "maxDetections": 300
  }
  ```

  - Values confirmed on the actual file (2026-12-05): input `[1, 3, 640, 640]` float32 (NCHW), output `[1, 300, 6]` float32 (`x1, y1, x2, y2, score, classId`).
  - The bbox is in pixels (0–640), not normalized to 0–1. This has no effect because classification does not use the bbox.
- **Validation at startup**: when loading, verify that `model.json` matches the tensor shapes and that the label list is valid (not empty, does not contain `unknown`). If there is a problem, processing that uses inference stops with `MODEL_INVALID`.
  - With NMS-free output, the number of classes cannot be read from the tensor, so the match between the number of labels and the model's number of classes is not verified. Class IDs outside the label range are discarded on every inference.

#### FILE-03: S3 object

- **Key**: `{basePrefix}/{label}/{capturedAt:yyyyMMdd'T'HHmmss}_{uid12}_{originalName}`
  - **`label`**: the label in lowercase with spaces replaced by `_`. Characters other than alphanumerics, `_` and `-` become `_` (e.g. `traffic light` → `traffic_light`).
  - **`capturedAt`**: uses EXIF `DateTimeOriginal`; if absent, the file's last-modified time (in the device time zone).
  - **`uid12`**: the first 12 digits (hex) of a UUID v4.
  - **`originalName`**: the original file name. Characters other than alphanumerics, `.`, `_` and `-` become `_`, up to 100 characters.
  - Example: `snapsort/dog/20261205T101530_3f9a1c0b7e21_IMG_0012.jpg`
- **Content-Type**: the MIME type of the original file.
- **User-defined metadata**

  | Key | Example value |
  | --- | --- |
  | `x-amz-meta-label` | `dog` (the same replaced value as `label` in the key, because S3 metadata is limited to ASCII) |
  | `x-amz-meta-confidence` | `0.9132` (for `unknown`, the highest confidence; `0` if there are no detections) |
  | `x-amz-meta-model` | `yolo26n-coco@1` |
  | `x-amz-meta-captured-at` | `2026-12-05T10:15:30+09:00` |
  | `x-amz-meta-app-version` | `1.0.0` |

---

## 6. Storage Design

### 6-1. Storage Used

| Storage type | Product / technology | Purpose | Reason for choice |
| --- | --- | --- | --- |
| APK assets | AssetManager | Bundling the model set | Inference works offline, with no download at run time |
| On-device DB | Room (SQLite, app-private storage) | Processing records, run records | Many records (up to several thousand) that are queried by condition |
| Settings | DataStore (Preferences, app-private storage) | S3 settings, threshold, target folder, guest ID | Small key-value data that can be read and written asynchronously and safely |
| Target folder | SAF tree URI | Reading photos, saving captured photos | Access to only the folder the user chose, without storage permissions |
| Cloud | Amazon S3 | Storing (sharing) classified photos | The destination specified in the requirements |

### 6-2. Data Model

```mermaid
erDiagram
  batch_run ||--o{ photo_record : "last run that processed it"
  batch_run {
    TEXT run_id PK
    TEXT state
    INTEGER total
    INTEGER uploaded
    INTEGER failed
    INTEGER unknown_count
    TEXT error_code
    INTEGER started_at
    INTEGER finished_at
  }
  photo_record {
    INTEGER id PK
    TEXT folder_uri
    TEXT document_id
    TEXT display_name
    TEXT mime_type
    INTEGER size_bytes
    INTEGER last_modified
    TEXT status
    TEXT label
    REAL confidence
    INTEGER captured_at
    TEXT model_name
    TEXT s3_key
    TEXT error_code
    TEXT error_message
    INTEGER attempt_count
    TEXT last_run_id FK
    INTEGER created_at
    INTEGER updated_at
  }
```

### 6-3. Table Definitions

#### photo_record (processing record per photo)

| Column | Type | Constraints | Description |
| --- | --- | --- | --- |
| id | INTEGER | PK, AUTOINCREMENT | Internal ID |
| folder_uri | TEXT | NOT NULL | Tree URI of the target folder |
| document_id | TEXT | NOT NULL | SAF document ID (unique within the folder) |
| display_name | TEXT | NOT NULL | Original file name |
| mime_type | TEXT | NOT NULL | MIME type |
| size_bytes | INTEGER | NOT NULL | File size |
| last_modified | INTEGER | NOT NULL | Last-modified time (epoch milliseconds) |
| status | TEXT | NOT NULL, `PENDING` / `UPLOADED` / `FAILED` | Processing state |
| label | TEXT | Nullable | Decided label (NULL if not yet classified) |
| confidence | REAL | Nullable | Confidence used (for `unknown`, the highest score among all detections; 0 if there are no detections) |
| captured_at | INTEGER | Nullable | Capture time (epoch milliseconds). Fixed at classification time; resends put the same value in the metadata |
| model_name | TEXT | Nullable | e.g. `yolo26n-coco@1` |
| s3_key | TEXT | Nullable | Destination key (once generated, resends use the same key) |
| error_code | TEXT | Nullable | Last error code |
| error_message | TEXT | Nullable | Last error details (never includes credentials) |
| attempt_count | INTEGER | NOT NULL, DEFAULT 0 | Total number of send attempts |
| last_run_id | TEXT | Nullable, FK → batch_run.run_id | Last batch run that processed it |
| created_at | INTEGER | NOT NULL | Created time |
| updated_at | INTEGER | NOT NULL | Updated time |

- Unique constraint: `(folder_uri, document_id)`
- Index: `(folder_uri, status)`

#### batch_run (batch processing run record)

| Column | Type | Constraints | Description |
| --- | --- | --- | --- |
| run_id | TEXT | PK | WorkManager work ID (UUID) |
| state | TEXT | NOT NULL, `QUEUED` / `RUNNING` / `SUCCEEDED` / `FAILED` / `CANCELLED` | State |
| total | INTEGER | NOT NULL, DEFAULT 0 | Target count |
| uploaded | INTEGER | NOT NULL, DEFAULT 0 | Number sent successfully |
| failed | INTEGER | NOT NULL, DEFAULT 0 | Number failed |
| unknown_count | INTEGER | NOT NULL, DEFAULT 0 | Number classified as `unknown` (among those sent successfully) |
| error_code | TEXT | Nullable | Reason when the run as a whole failed |
| started_at | INTEGER | NOT NULL | Start time |
| finished_at | INTEGER | Nullable | End time |

- Retention: old run records beyond the latest 50 are deleted at launch.

#### DataStore (settings) keys

| Key | Type | Default | Description |
| --- | --- | --- | --- |
| `target_folder_uri` / `target_folder_name` | String | None | Target folder |
| `aws_region` / `bucket` / `base_prefix` / `identity_pool_id` | String | None | S3 settings |
| `confidence_threshold` | Float | 0.50 | Confidence threshold |
| `cognito_identity_id` | String | None | Guest ID already obtained (cleared when the identity pool ID changes) |
| `auto_capture_enabled` | Boolean | false | Auto-capture on/off (O-05) |
| `auto_capture_labels` | String Set | Empty | Auto-capture target labels (O-05). No order is stored (they are sorted into model order when read) |
| `app_language` | String | `auto` | UI language (O-06): `auto` / `ja` / `en`. Any other value is read as `auto` |

### 6-4. S3 Layout

```text
s3://{bucket}/
  {basePrefix}/
    person/   20261205T101530_3f9a1c0b7e21_IMG_0012.jpg
    dog/      ...
    unknown/  ...
```

---

## 7. Non-functional Design

### 7-1. Availability

- Inference is completed on the device, so classification works even during an AWS outage or offline (corresponds to 5-1-2).
- Photos that could not be sent are recorded as `FAILED` and sent again in the next batch run.
  - Photos left behind as `PENDING` (e.g. when the process is terminated) also become targets next time.
  - They are not removed from the processing records until the send succeeds.
- If the processing records are lost, all photos are sent again. Because the key contains `uid12`, nothing is overwritten; the duplicate copies are accepted (Q-08).
- There is no in-house server, so no redundancy is needed. Availability depends on S3 and Cognito.

### 7-2. Performance

| Item | Target | Design measure |
| --- | --- | --- |
| Screen display | Within 1 second | Screens are rendered with RN; heavy processing runs on native background threads |
| Camera preview | Within 2 seconds | CameraX is started only while the Camera screen is shown |
| Classifying one photo | Within 1 second (mid-range arm64 device) | Downscale on load. The Interpreter is created only once per run and reused. 4 CPU threads |
| From capture to save complete | Within 2 seconds | The ImageCapture output is written directly to an OutputStream in the target folder. The folder is not listed to check for name clashes (so time does not grow even with thousands of photos in the folder) |
| Auto-capture watching (O-05) | The preview does not freeze. Capture to save complete stays within 2 seconds | Analysis runs on a single dedicated thread, throttled to at most 5 frames/s. Frames that arrive during processing are dropped (`STRATEGY_KEEP_ONLY_LATEST`). No analysis while a photo is being saved. The model is loaded only while auto-capture is on and the camera is running, and runs on 2 CPU threads |
| Batch of 1,000 photos | No out-of-memory crash | Load and release one photo at a time (`recycle` each Bitmap after use; reuse is considered only if measurements fall short of the target). Sending uses streams |

- Photos are sent one at a time in order (not in parallel), to keep the load on the device and the network down.
- **When camera capture and batch processing run at the same time**: auto-capture (O-05) uses a different model (Interpreter) from batch processing, so inference does not conflict (they share the CPU). A photo taken while a batch is running becomes a target next time if it was taken after that run's target list was fixed. If a batch starts while a capture is being saved (a 0-byte file just after creation), that file is not included and becomes a target next time.

### 7-3. Security

| Aspect | Design |
| --- | --- |
| Authentication | Cognito identity pool guest access (enhanced flow: `GetId` → `GetCredentialsForIdentity`). No fixed access keys are put in the app |
| Authorization | The unauthenticated role's policy allows only `s3:PutObject` on `arn:aws:s3:::{bucket}/{basePrefix}/*` (below). Read, list, delete and ACL changes are not allowed |
| Device permissions | `CAMERA`, `INTERNET`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS` (Android 13 or later). No storage permission is used; only the folder chosen with SAF is accessed. The camera is not a required feature (`uses-feature` with `required=false`, so the app can be installed on devices without a camera for batch processing) |
| Communication | HTTPS only (`usesCleartextTraffic=false`). The bucket policy also denies non-HTTPS requests |
| Stored data | S3 has Block Public Access enabled and stores with SSE-S3. On-device settings and records are kept in app-private storage and excluded from automatic backup (`allowBackup=false`). Temporary credentials are held only in memory |
| Logging | Error details are kept in the processing records. Credentials and signed requests are never written to Logcat or in release builds |
| Auditing | S3 server access logs or CloudTrail data events are enabled at the operator's discretion |
| Abuse risk | Assume the identity pool ID can be extracted, and take the following measures:<br>• Limit writes to PutObject in the specified folder only<br>• Set lifecycle rules<br>• Set an AWS Budgets cost alert<br>Documented in the operations guide (`infra/terraform/README.md`) |
| AWS configuration | Created with `infra/terraform/` (bucket, identity pool, guest role, role attachment, optional cost alert). A `*` in the base folder becomes a wildcard in an IAM resource specification and widens the writable scope, so Terraform's input validation rejects it (the app's input validation still allows it). Incomplete multipart uploads are deleted after 1 day |
| App signing | Release builds are signed with a signing key the user created. The key and passwords are not put in the repository; they are read from the local `~/.gradle/gradle.properties` or environment variables (`SNAPSORT_UPLOAD_*`). If they are not configured, the build is output unsigned; it is never signed with the shared debug key |

**IAM policy for the unauthenticated role (example)**

```json
{
  "Version": "2012-10-17",
  "Statement": [{
    "Effect": "Allow",
    "Action": "s3:PutObject",
    "Resource": "arn:aws:s3:::{bucket}/{basePrefix}/*"
  }]
}
```

The trust policy has the conditions `cognito-identity.amazonaws.com:aud = {identityPoolId}` and `cognito-identity.amazonaws.com:amr = unauthenticated`.

---

## 8. Requirements Traceability

| Requirement | Corresponding design |
| --- | --- |
| F-01 Target folder setting | AF-01, SCR-03, `pickTargetFolder`, DataStore |
| F-02 Folder batch processing | AF-02, SCR-01, BAT-01, `startBatch` / `onBatchProgress` |
| F-03 Camera capture | AF-03, SCR-02, SnapCameraView, FILE-02 (classification and sending in BAT-01) |
| F-04 Photo classification | AF-04, YoloClassifier, FILE-01 |
| F-05 Automatic S3 sending | AF-05, 3-4, FILE-03, 7-3 |
| F-06 Processed records | AF-06, `photo_record` |
| F-07 Resending failed photos | BAT-01 target conditions (`PENDING` / `FAILED`) |
| F-08 S3 settings screen | AF-07, SCR-03, `saveSettings` / `testConnection` |
| F-09 Classification settings | AF-08, SCR-03 |
| F-10 Model replacement support | AF-09, FILE-01 (`model.json`) |
| O-02 Cancel processing | `cancelBatch` (entry point only) |
| O-05 Auto-capture | AF-10, SCR-02, SnapCameraView (`autoCapture` / `onAutoCaptureStatus`), `getModelLabels` / `getAutoCaptureSettings` / `saveAutoCaptureSettings`, DataStore (`auto_capture_*`) |
| O-06 UI language | AF-11, SCR-03 (Language), `getLanguageSettings` / `saveLanguage`, DataStore (`app_language`), BAT-01 notification |
| Non-functional 5-1 / 5-2 / 5-3 | 7-1 / 7-2 / 7-3 |
| Q-01–Q-08 (provisional decisions) | This document is designed according to the proposals in the requirements definition |

## 9. Items to Be Finalized in Detailed Design

- Shapes, data types and coordinate system of the input/output tensors of the actual exported YOLO26n file (the final values for `model.json`).
- Details of preprocessing (letterbox or resize, normalization) and the output parsing procedure.
- Kotlin package structure and class design (`PhotoProcessor`, `YoloClassifier`, `S3Uploader`, `CredentialsProvider`, `BatchWorker`, Repository).
- Gradle configuration for using the AWS SDK for Kotlin on Android (dependency exclusions, minSdk, R8 rules).
- The list of error codes and the text shown on screen.
- Procedure for building the AWS-side resources (S3, identity pool, IAM role). → Finalized: Terraform (`infra/terraform/`; the procedure is in the README in that directory).
