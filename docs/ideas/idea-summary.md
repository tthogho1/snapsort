# snapsort Idea Summary

Created: 2026-12-05
Phase: 1 (idea exploration)

## 1. Background and motivation

- We want to sort and organize the photos on the device by what they show.
- We want to eliminate manual sorting, so that the app automatically classifies photos and routes them to their destination.

## 2. Goals

- Classify each photo with YOLO on the device and automatically send it to the S3 folder named after its classification label.
- In the future, allow classification into categories of our own choosing by swapping in a custom-trained model.

## 3. Target users and usage scenarios

- Users: multiple people who install the app (not only the owner).
- There is no login. The app does not distinguish who uploaded a photo.
- Usage scenarios
  - The user starts processing from the app to classify and send, in one go, the photos that have accumulated in a specified folder on the device.
  - The user takes photos with the app and saves them to the target folder. Classification and sending happen in the next batch run.

## 4. Main feature ideas

### 4.1 Required features (MVP)

| No | Feature | Description |
|---|---|---|
| 1 | Target folder setting | On the settings screen, the user chooses the folder on the device to classify |
| 2 | Folder batch processing | When processing is started from the app, the **unprocessed photos** in the target folder are classified and sent one by one |
| 3 | Camera capture | Photos are taken in the app and saved to the target folder. They are not classified or sent on the spot, but in the next batch run |
| 4 | Photo classification | Inference runs on the device with YOLO (LiteRT). One label is decided per photo |
| 5 | Label decision rule | Among the detected objects, the label of the **object with the highest confidence** is used |
| 6 | Handling when nothing is detected | If no object is detected, the photo is classified as `unknown` |
| 7 | Automatic sending to S3 | After classification, the photo is sent without any confirmation step. The original photo is not modified |
| 8 | Destination | Photos are saved to per-label folders shared by everyone (e.g. `{basePrefix}/dog/xxx.jpg`, `{basePrefix}/unknown/xxx.jpg`) |
| 9 | Record of processed photos | The app records processed photos so they are not sent twice |
| 10 | S3 settings screen | On the settings screen in the smartphone app, the user configures the S3 destination (region, bucket, base folder, Cognito identity pool ID, etc.) |

### 4.2 Nice-to-have features (future)

- Swapping in a custom-trained model (replacing the model file and the label list allows classification into custom categories).
- A list view of processing status and send results, and resending of failed photos.
- The confidence threshold can be changed in the settings.

## 5. Constraints and assumptions

### 5.1 Technology

- Target OS: Android only.
- Tech stack: React Native + TypeScript (UI) / Kotlin native module (CameraX, LiteRT).
- Inference runs on the device (classification works offline; sending requires a network connection).
- Model: initially the standard YOLO model (COCO, 80 classes). The design allows the model and the label list to be replaced.

### 5.2 Photo handling

- Photos on the device are **not deleted**.
- Photos are not modified (e.g. no sending of cropped or resized images). The original photo is sent as is.

### 5.3 Authentication and security

- There is no login feature.
- Permission to send to S3 is obtained through **Cognito identity pool guest access (unauthenticated identities)**.
  - Temporary credentials valid for only a short time are obtained automatically.
  - The IAM role allows only `s3:PutObject` on the specified base folder.
- No fixed AWS access keys are embedded in the app.
- The S3 bucket is private (Block Public Access is enabled).
- No dedicated backend server is built.

### 5.4 Schedule and budget

- There is no particular deadline. First, complete the end-to-end flow "folder processing / capture → classification → automatic sending" with a minimal setup.
- Keep AWS costs low (serverless setup; no always-on servers).

## 6. Differences from existing material

The main differences from `doc/Below is a practical **functional and te.md` (the initial rough draft) are as follows.

| Item | Rough draft | This summary (agreed direction) |
|---|---|---|
| Processing | Crop each object into a separate image | Only classify each photo. Send the original photo |
| Photo sources | Gallery selection, camera | The folder chosen in settings, camera (no gallery selection) |
| S3 path | `uploads/{userId}/{sessionId}/...` | `{basePrefix}/{label}/{fileName}` (shared by everyone) |
| Authentication | Login + backend issues presigned URLs | No login. Cognito identity pool guest access |
| Admin screen | Admin page for administrators | Settings screen in the smartphone app |

From the rough draft, the following are carried over as references: the approach of inference with LiteRT, keeping the S3 bucket private, and the retry policy for failed sends.

## 7. Points to settle in requirements definition

- How to name files on S3. How to avoid collisions when photos with the same name are sent from different devices (e.g. add a date/time or a unique ID).
- Which image formats to support (JPEG / PNG / HEIC, etc.), and whether subfolders are included.
- The initial value of the confidence threshold (e.g. below 0.5 is classified as `unknown`).
- How to handle send failures and offline conditions (number of retries, whether to resend in the next run).
- Whether progress display during processing and a way to stop midway are needed.
- How to name captured photos (the save location is fixed as the target folder).
- The input fields on the settings screen and their validation rules.
