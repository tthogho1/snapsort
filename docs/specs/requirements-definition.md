# snapsort Requirements Definition

- Created: 2026-12-05
- Version: 0.3 (2026-12-21: added O-06 UI language; translated into English)
- Previous: 0.2 (2026-12-20: added O-05 auto-capture)
- Input document: `docs/ideas/idea-summary.md`

## 1. Product Overview

### 1-1. Background

Photos pile up on smartphones every day, but sorting them by what they show tends to be manual work and takes effort. snapsort is an Android app that automatically classifies the photos on the device and saves them, sorted by classification result, into shared folders in the cloud (Amazon S3).

### 1-2. Current Problems

- Sorting photos by content means checking them one by one and moving or copying them, which takes effort.
- There is no way to gather photos taken by several people in one place under the same classification rules.
- It is hard to define your own classification categories to suit your purpose.

### 1-3. Goals

- Classify photos in a specified folder on the device, and photos taken with the app, with almost no user interaction.
- Automatically save classified photos to per-label folders on S3 that are shared by everyone.
- Start by classifying with the standard YOLO model (COCO, 80 classes). Later, allow classification into user-defined categories by swapping in a custom-trained model.

## 2. Product Concept

### 2-1. Value Proposition

Just "take a photo or put it in a folder", and the photos are sorted by content and collected in the cloud.

### 2-2. Differences from Existing Methods and Competitors

- **Compared with manual work**: Classification and sending are done automatically. Users only need to start processing or take photos.
- **Compared with cloud auto-classification services**:
  - Classification runs on the device; photos are not handed to a cloud analysis service.
  - Classification results remain, as-is and organised by folder, in an S3 bucket the user manages.
- **Categories can be changed**: By swapping the model and the label list, photos can be classified into categories suited to the purpose.

### 2-3. Target User Experience

- No confirmation or selection steps: an experience of "once started, it is done".
- Show at a glance how many photos were processed, how many were sent, and how many failed.
- Photos on the device are never deleted or modified, so the app is safe to use.

## 3. Target Users

### 3-1. Intended Users

- **Users**: The several people who have installed the app. They classify and send photos. There is no login, and users are not distinguished from one another.
- **Person who configures the app**: The person who enters the S3 destination and other settings on the app's Settings screen. May be the same person as a user. There are no dedicated administrator privileges.

### 3-2. User Problems and Goals

- Want to organise the photos accumulated on the device by content.
- Want to gather photos taken by several people in one place under the same classification.

### 3-3. Usage Scenarios

- **Folder batch processing**
  1. On the Settings screen, choose the folder to be classified in advance.
  2. When photos have accumulated, start processing on the app's Home screen.
  3. Unprocessed photos are classified one after another and sent to S3.
  4. When it finishes, check the processing result (number of successes and failures).
- **Take and save a photo**
  1. Take a photo on the app's Camera screen.
  2. The photo is saved to the target folder (it is not classified or sent on the spot).
  3. In the next batch run, it is classified and sent together with the other photos.
- **Auto-capture (O-05)**
  1. On the Camera screen, choose the labels of the objects to capture (e.g. dog, car) and turn auto-capture on.
  2. While the camera is pointed at the scene, the app automatically takes a photo when a chosen object appears, and saves it to the target folder.
  3. While the same object stays in view, no further photo is taken. Once it leaves the view and appears again, the next photo is taken.
  4. Saved photos are classified and sent in the next batch run, just like photos taken manually.
- **Choose the UI language (O-06)**
  1. By default the app follows the phone's language: Japanese on a Japanese phone, English otherwise.
  2. On the Settings screen, choose Auto, 日本語 or English. Every screen switches at once, and the choice is kept after the app restarts.

## 4. Functional Requirements

### 4-0. Common Assumptions

- **How the label is decided**:
  - One label is decided per photo.
  - Among the detected objects, the **label of the object with the highest confidence** is used.
  - If no object has a confidence at or above the threshold (default 0.50), the label is `unknown`.
- **S3 destination**:
  - The destination is `{base folder}/{label}/{upload file name}`. It is shared by everyone and not separated per user.
  - **Upload file name**: `{capture date/time yyyyMMdd'T'HHmmss}_{unique ID}_{original file name}`. This prevents collisions even when photos with the same name are sent from several devices. *The format is a proposal and is to be confirmed in Chapter 7.
- **Photos sent**: The original photo is sent as-is. No processing such as resizing or cropping is done.
- **Photos on the device**: The app never deletes or modifies photos on the device.

### 4-1. Required Features

| ID | Feature | Description | Actor | Input | Output | Stored data |
| --- | --- | --- | --- | --- | --- | --- |
| F-01 | Target folder setting | On the Settings screen, choose one folder on the device to be classified. Read permission for the chosen folder persists after the app restarts | User | Folder selection | Display of the chosen folder name | Reference to the target folder and its read permission (on the device) |
| F-02 | Folder batch processing | When processing is started on the Home screen, the **unprocessed** images directly under the target folder are classified (F-04) and sent (F-05) one at a time | User | Start-processing action | Progress (processed count / target count) and, on completion, the result (counts of successes, failures and unknown) | Per-photo processing record (F-06) |
| F-03 | Camera capture | Take a photo with the in-app camera and save it to the target folder. It is not classified or sent on the spot; it becomes a target of the next batch run (F-02) | User | Capture action | File name of the saved photo; whether saving succeeded | Captured photo (in the target folder) |
| F-04 | Photo classification | Run inference with the on-device YOLO model (LiteRT) and decide one label by the rules in 4-0. Works without a network connection | System | Image file | Label, confidence, name of the model used | None (the result is recorded in F-06) |
| F-05 | Automatic S3 upload | After classification, send the original photo to the destination in 4-0 without any confirmation step. Uploads use temporary credentials obtained through guest access to a Cognito identity pool | System | Image file, label, S3 settings | Whether the upload succeeded | Photo file on S3, with label, confidence, model name and capture date/time attached as metadata |
| F-06 | Processed record | For each photo, record on the device the processing state (not sent / sent / failed), the label, the S3 key and the processing date/time. Photos already sent are excluded from the next batch run | System | Processing result | None | Processing records (on-device database) |
| F-07 | Resend failed photos | Photos whose upload failed (including while offline) are recorded as "failed" and become upload targets again in the next batch run | User | Start-processing action (same as F-02) | Result of the resend | Updated processing records |
| F-08 | S3 settings screen | Enter and save the S3 destination on the Settings screen in the smartphone app. Input is validated on save (including items to be confirmed in Chapter 7) | User | AWS region, bucket name, base folder, Cognito identity pool ID | Save result; display of input errors | S3 settings (on the device) |
| F-09 | Classification settings | The confidence threshold can be changed on the Settings screen (range 0.10–0.95, default 0.50) | User | Threshold | Save result | Classification settings (on the device) |
| F-10 | Design that supports swapping the model | Structure the app so that the model file and label list used for inference can be swapped without changing the app code (screens or upload processing). In the MVP, the model is bundled with the app | Developer | Model file (`.tflite`), label list | Classification results using the swapped-in model's labels | Bundled model and label list |

#### Conditions for Target Images

- Target formats are JPEG and PNG. HEIC is a target only if the device can decode it. *This is a proposal and is to be confirmed in Chapter 7.
- Only files directly under the chosen folder are targets. Subfolders are not. *This is a proposal and is to be confirmed in Chapter 7.

### 4-2. Desirable Features

| ID | Feature | Description | Actor | Input | Output | Stored data |
| --- | --- | --- | --- | --- | --- | --- |
| O-01 | Processing history list | Show a list of processed photos with their label, upload state and processing date/time | User | None | Processing history list | None (refers to F-06) |
| O-02 | Stop processing | A batch run can be stopped partway through. Records are kept for photos already processed | User | Stop action | Result at the point of stopping | Processing records |
| O-03 | Model switching | Choose and switch, from the Settings screen, to a custom model and label list placed on the device (no need to rebuild the app) | User | Model file, label list file | Result of the switch | Setting for the model in use |
| O-05 | Auto-capture | Monitor the Camera screen preview with the on-device YOLO model, and automatically take a photo when an object with one of the user-chosen labels (multiple allowed) appears with a confidence at or above the Settings screen threshold. Save location and file name are the same as F-03; classification and sending happen in the next batch run. While the same object stays in view, no further photo is taken (one photo per appearance). Manual capture remains available | User | Auto-capture on/off, choice of target labels (from the model's label list) | Monitoring state (getting ready / watching / saving / waiting for the target to leave the view), file name of the saved photo and the label that triggered the capture | Auto-capture on/off and target labels (on the device). Captured photos (in the target folder) |
| O-06 | UI language | Show the app's text (screen labels, messages and the batch progress notification) in Japanese or English. The Settings screen has a Language choice: Auto (default: follows the app's Android language, which is Japanese if it is Japanese and English otherwise), 日本語, or English. The choice applies at once to every screen and is kept after a restart. The Japanese text is the same as before O-06. If the choice cannot be saved, an error is shown and the previous language is kept | User | Language choice | The app shown in the chosen language | Language setting (on the device) |
| O-04 | Settings lock | Protect the Settings screen with a PIN to restrict who can change the S3 settings | Person who configures the app | PIN | Locked/unlocked state | PIN (stored encrypted on the device) |

### 4-3. Out of Scope

- iOS support
- Login and user account management
- Choosing photos from the gallery
- Photo processing (cropping objects, removing backgrounds, sending resized images)
- Deleting or moving photos on the device
- Automatically monitoring and processing the folder while the app is closed
- Viewing photos sent to S3 in the app
- A dedicated backend server or web admin console

## 5. Non-Functional Requirements

### 5-1. Availability

#### 5-1-1. Service Hours and Allowable Downtime

- Service hours: 24 hours a day, 365 days a year. Classification runs on the device, so it can be used at any time. Whether uploads succeed depends on the availability of AWS (S3, Cognito) and the network.
- Allowable downtime: Not defined. There is no need for planned downtime on the app side.

#### 5-1-2. Business Continuity Policy During Failures

- Acceptable scope of outage during failures: Uploads may stop while the network or AWS is down.
- Work that must continue during failures:
  - Classification must be able to continue during the failure.
  - Photos that could not be sent are recorded as "failed" and can be resent in a batch run after recovery (F-07). A photo must never disappear from the records without having been sent.

#### 5-1-3. Backup, Recovery and Redundancy

- Backup policy:
  - The original photos remain on the device, so the app does not perform backups.
  - Protection of photos on S3 (versioning, etc.) is left to the judgement of whoever operates the bucket.
- Recovery policy:
  - If the processing records are lost, all photos are treated as unprocessed and sent again.
  - Because upload file names include a unique ID, no overwriting occurs. Duplicate uploads are therefore accepted.
- Need for and approach to redundancy: There is no in-house server, so redundancy is not needed. Availability depends on S3 and Cognito.

### 5-2. Performance

#### 5-2-1. Expected Number of Users and Access Volume

- Expected number of users: A few to a few dozen people (sharing the same S3 bucket).
- Expected access volume:
  - Up to about 1,000 photos per batch run.
  - A few devices uploading at the same time.

#### 5-2-2. Response Time Targets

- Screen display:
  - Each screen is displayed within 1 second.
  - The camera preview is displayed within 2 seconds of opening.
- Classification: Target of within 1 second per photo on a mid-range Android device (arm64-v8a) (from loading the image through inference).
- Registration (upload):
  - The upload time for one photo depends on the network conditions.
  - Target of within 2 seconds from taking a photo until saving completes.
- Search: Not applicable.

#### 5-2-3. Performance Conditions and Constraints

- Conditions to prevent performance degradation:
  - Classification and uploading run on threads separate from screen rendering, so the screen does not freeze during processing.
  - Photos are loaded and processed one at a time and released when done, so the app does not crash from running out of memory even with many photos.
  - The model used for inference is loaded only once, when processing starts.
  - Auto-capture (O-05) monitoring runs only while the Camera screen is displayed and auto-capture is on. Analysis is limited to at most 5 frames per second, and no analysis is done while a photo is being saved (to limit heat and battery drain and the impact on photo save time).
- Performance constraints:
  - Inference runs on the device CPU (or GPU if available), so processing speed depends on the device's performance.
  - Target devices are 64-bit Android devices.

### 5-3. Security

#### 5-3-1. Authentication, Authorization and Permission Management

- Authentication method:
  - There is no user login.
  - The app obtains short-lived temporary credentials through guest access (unauthenticated identities) to a Cognito identity pool.
- Authorization approach:
  - The IAM role assigned to guests allows only `s3:PutObject` on `{bucket}/{base folder}/*`.
  - Read, list and delete are not allowed.
- Permission management policy:
  - No fixed AWS access keys are embedded in the app.
  - Anyone who can use the app can change the Settings screen. However, writes are possible only to the locations allowed by the IAM role.
  - The feature to restrict who can change the settings is O-04.
- Device permissions:
  - Reading photos is limited to the folder the user chose (permission is granted each time through Android's folder picker mechanism).
  - Camera permission is requested when the capture feature is used.

#### 5-3-2. Protection of Communication and Stored Data

- Communication protection requirements: All communication with AWS uses HTTPS (TLS).
- Stored data protection requirements:
  - The S3 bucket is private, with Block Public Access enabled.
  - Photos on S3 are stored with S3 default encryption (SSE-S3).
  - Settings and processing records stored on the device are kept in the app's private storage. No AWS secrets are stored.

#### 5-3-3. Logging, Auditing and Vulnerability Countermeasures

- Logging requirements:
  - The app keeps processing results (date/time, original file name, label, S3 key, success/failure, error details) as processing records.
  - Temporary credentials are not written to logs.
- Auditing requirements: Writes to S3 can be traced, when needed, with AWS CloudTrail (data events) or S3 server access logs. Whether to enable them is decided by whoever operates the system.
- Vulnerability countermeasure requirements:
  - Dependency libraries are checked regularly for known vulnerabilities and updated.
  - With guest access, there is a risk that anyone who reverse-engineers the app can write to the bucket. This risk is mitigated by the following measures:
    - Writes are limited to `PutObject` on the specified folder.
    - Setting an S3 lifecycle rule and an AWS Budgets cost alert is recommended.

## 6. Decisions and Assumptions

### 6-1. Decisions (agreed during idea review)

- One label is decided per photo. The label of the object with the highest confidence is used; if nothing is detected, the label is `unknown`.
- The destination is per-label folders shared by everyone. Photos are sent automatically once classified.
- The only entry point for classification and sending is batch processing of the folder chosen in Settings. Photos taken with the camera are saved to the target folder and classified and sent in the next batch run (changed 2026-12-05).
- Photos on the device are not deleted. The original photo is sent as-is.
- There is no login. Upload permission is obtained through guest access to a Cognito identity pool.
- S3 settings are configured on the Settings screen in the smartphone app.
- Android only. The technology stack is React Native + TypeScript / Kotlin native modules (CameraX, LiteRT).
- Start with the standard YOLO model (COCO, 80 classes). Design the app so the model can be swapped.
- Because YOLO26 is licensed under AGPL-3.0, the app's source code is published under AGPL-3.0 (decided 2026-12-05).
- Add auto-capture (O-05) (decided 2026-12-20). Multiple target labels can be chosen; the selection and on/off switch are set on the Camera screen and saved. No further photos are taken until the target leaves the view. The confidence threshold from the Settings screen is used as-is.
- Add the UI language (O-06) (decided 2026-12-21). Japanese and English. Auto follows the app's Android language (with Android 13+ per-app language). The choice is made on the Settings screen, and the batch notification follows it. The design documents are kept in English from this version.

### 6-2. Assumptions

- The S3 bucket, Cognito identity pool and IAM role are prepared on AWS in advance (setup steps are given in the design phase).
- Classification accuracy depends on the accuracy of the model used. No accuracy target is set for the app.

## 7. Open Issues (awaiting confirmation)

| No | Item | Tentative decision in this document | Confirm with |
| --- | --- | --- | --- |
| Q-01 | Upload file name format | `{capture date/time}_{unique ID}_{original file name}` | User (product owner) |
| Q-02 | Target image formats | JPEG, PNG (HEIC only if the device can decode it) | User |
| Q-03 | Whether subfolders are targets | Not targets | User |
| Q-04 | Default confidence threshold | 0.50 | User |
| Q-05 | Retry on upload failure | Up to 3 times on the spot (with exponentially increasing intervals). If it still fails, record it and resend in the next batch run | User |
| Q-06 | Save location for captured photos | Saved to the target folder (decided). Classification and sending happen in the next batch run | Decided |
| Q-07 | Input validation on the Settings screen | Region format, bucket naming rules, forbidden characters in the base folder (`..`, leading `/`, `\`), identity pool ID format | To be detailed in the design phase |
| Q-08 | Duplicate uploads when processing records are lost | Accepted (5-1-3) | User |

## 8. Key Issues to Work Out in the Next Design Phase

- How to determine "unprocessed": how to identify photos in the target folder (file URI, modification time, size, hash, etc.).
- Folder access method (how to retain permission for a folder chosen through the Storage Access Framework).
- Division of responsibilities between React Native and the native module (Kotlin). How progress is reported to the screen.
- Input/output specification of the YOLO model (input size, preprocessing, output parsing, NMS). How the label list is held.
- How Cognito temporary credentials are obtained and refreshed, and how uploads to S3 are done (use the AWS SDK or implement signing ourselves).
- Steps for configuring the AWS side (bucket policy, IAM role, identity pool settings).
