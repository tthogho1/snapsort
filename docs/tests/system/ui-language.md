# System test spec: UI language (the app shows Japanese or English)

- Created: 2026-12-21
- Feature: Feature "ui-language" (requirement O-06). The user can choose the UI language on the Settings screen (Auto / 日本語 / English). By default the app follows the phone's language. The choice switches every screen at once, is kept after a restart, and also decides the language of the batch progress notification (`changes/20261221-ui-language/tasklist.md`).
- Inputs: `docs/specs/requirements-definition.md` (3 "Choose the UI language (O-06)", 4-2 O-06, 6-1 decision of 2026-12-21), `docs/specs/basic-design.md` (SCR-03 Language, 4-2 notification), `docs/specs/detailed-design.md` (1-9, 5-3 message list in both languages), `src/i18n/en.ts` and `src/i18n/ja.ts` (exact wording)
- Related specs (all in Japanese, they assume the Japanese UI): `settings-folder-and-s3.md` (settings, validation), `camera-capture.md` (camera, permission, folder), `auto-capture.md` (auto-capture), `batch-classify-upload.md` (batch processing)

## 1. Test policy

- The user scenario is checked end to end: "install on a phone with a given language -> the app shows that language everywhere -> the user opens Settings and picks another language -> every tab changes at once -> restart -> the choice is still there -> choose Auto -> the phone's language is back".
- Anything visible on screen is run with maestro. The notification shade, the Android system settings, a phone set to a third language, and forced save failures are manual (the reason is given in each case).
- **How the language is set in a run**: the emulator's own language is English. Before each maestro case, the runner sets the app's own language with `.maestro/scripts/set-app-locale.sh`, using the environment variable `APP_LOCALE`.
  - "**Japanese device**" means `APP_LOCALE=ja-JP` (the default of the runner). "**English device**" means `APP_LOCALE=en-US`.
  - Every maestro flow starts with the app data cleared, so the language setting inside the app is **Auto**. Auto follows the language set by the script, so this stands in for "the phone's language".
  - Existing flows (other specs) assume Japanese, so they run with the default `ja-JP` and are not affected.
- Wording is quoted from the language tables, so cases can name the exact text. Where the same text is used by many cases it is listed once in section 5.
- Not repeated here: the rules that decide the language (Japanese codes become Japanese, anything else English; a failed load falls back to Auto), and the check that both languages have the same set of messages. These are covered by unit and integration tests (jest / junit).
- Names of things that stay the same in both languages: the object labels of the model (e.g. "cat", "dog"), S3 / AWS / Cognito, file names such as `SNAP_yyyyMMdd_HHmmss.jpg`, and the app name "snapsort". These are not counted as untranslated text.
- Pass or fail results are not written here. The evidence and the report of each run are the record.

## 2. Test scope

### 2-1. Requirements and cases

| Requirement ID | Summary | What is checked (user view) | Cases |
| --- | --- | --- | --- |
| O-06 | The app shows Japanese or English. By default it follows the phone (Japanese on a Japanese phone, English otherwise). On Settings the user chooses Auto / 日本語 / English; every screen switches at once and the choice is kept after a restart. The batch notification follows the choice | English phone shows English everywhere, Japanese phone shows Japanese everywhere, the language row (default, option names, Auto label), switching both ways, restart, return to Auto, messages and errors in the chosen language, batch progress in the app and in the notification, change during a batch, quick repeated changes, Android "App languages", other phone languages, a failed save | ST-LANG-001 to 023 |
| F-01 / F-09 (related) | Settings and field checks | The error messages of the Save button come out in the chosen language | ST-LANG-011 |
| F-02 / F-04 (related) | Batch processing and its progress | Progress and result text in the chosen language; changing the language while it runs | ST-LANG-016, 017, 019, 020 |
| F-03 / O-05 (related) | Camera and auto-capture | Camera text, guidance, auto-capture status and saved-photo messages in the chosen language | ST-LANG-003, 013, 014, 015 |

### 2-2. Out of scope / left to other levels

| Item | Reason |
| --- | --- |
| Checking every one of the ~80 texts in both languages one by one | The type system guarantees both languages have the same messages (unit level). Here the screens are checked by representative texts on every screen and every message group (screen labels, field errors, guidance, status, results) |
| Translation quality (natural wording, style) | A review of the text itself, not a test of behavior |
| Rules for choosing the language from the locale code (`ja-JP`, `ja`, `en-GB`, `fr`) | Unit tests. Only the user-visible result on the phone is checked here (ST-LANG-021, 022) |
| S3 keys, file names and logs | They do not change with the language (design decision). Not checked here |
| Languages other than Japanese and English, right-to-left text | Out of scope of O-06 |
| Vulnerability checks | Another phase |

## 3. Test environment

- Android emulator `snapsort_api35` (API 35, arm64-v8a) with the debug build. The emulator's system language is English. API 35 supports the per-app language (Android 13+).
- The maestro runners run `.maestro/scripts/set-app-locale.sh` with `APP_LOCALE` before each case. A case that says "English device" runs with `APP_LOCALE=en-US`; "Japanese device" runs with `APP_LOCALE=ja-JP` (default).
- Each flow starts with the app data cleared: language setting = Auto, no settings saved, camera permission not decided. A case that needs "set up" (folder, S3 values) or camera permission says so, and the runner prepares it the same way as in `camera-capture.md` ("configured", "permission allowed").
- Batch and notification cases use a test destination and base folder as in `batch-classify-upload.md` (sub-prefix `st-lang-<run date and time>`, for example `st-lang-20261221-1030`), and the same clean-up.
- Manual cases that need other phone languages use the emulator or a device's system settings. Put the phone back to English afterwards.

## 4. Test data

- No personal data or production data. Photos are the usual test photos (`Pictures/snapsort-test`, 60 copies for batch cases, as in `batch-classify-upload.md`) and the emulator's virtual camera.
- The wrong values for the Save button checks are fixed: leave the fields empty, and region `abc`. (The threshold slider cannot go below 0.10, so its out-of-range message is checked by the jest cases, not here.)
- After a case, restore the data: clear the app data, remove uploaded S3 objects under the test base folder, delete `SNAP_*.jpg` from the target folder.

## 5. Reference: the text on screen in each language

Texts quoted by the cases (from `en.ts` / `ja.ts`).

| Where | English | 日本語 |
| --- | --- | --- |
| Tabs | Home / Camera / Settings | ホーム / カメラ / 設定 |
| Home | Target folder / Not set / Start processing | 対象フォルダ / 未設定 / 処理を開始 |
| Home banner (setup missing) | Set the target folder and the S3 settings | 対象フォルダと S3 の設定を行ってください |
| Settings sections | Language / Target folder / S3 destination / Classification / Model | 表示言語 / 対象フォルダ / S3 の送信先 / 分類 / モデル情報 |
| Settings buttons | Choose folder / Save / Test connection | フォルダを選択 / 保存 / 接続テスト |
| Settings fields | AWS region / Bucket name / Base folder / Cognito identity pool ID / Confidence threshold | AWS リージョン / バケット名 / ベースフォルダ / Cognito ID プール ID / 信頼度しきい値 |
| Language options | Auto (device: English) / 日本語 / English | 自動（端末の言語: 日本語）/ 日本語 / English |
| Field errors | Required / Invalid region (e.g. ap-northeast-1) / Enter a value from 0.10 to 0.95 / Choose a target folder | 入力してください / リージョンの形式が正しくありません（例: ap-northeast-1）/ 0.10〜0.95 の範囲で指定してください / 対象フォルダを選択してください |
| Saved | Settings saved | 設定を保存しました |
| Camera guidance, no folder | To take photos, choose a save folder in Settings, with "Open Settings" | 撮影するには、設定画面で保存先フォルダを選んでください、と「設定を開く」 |
| Camera guidance, no permission | The camera is not available. Allow camera access in Settings, with "Allow camera" | カメラを使用できません。設定でカメラの権限を許可してください、と「カメラを許可する」 |
| Camera controls | Auto-capture / Choose targets / Take photo / Choose what to auto-capture (MSG-027) | 自動撮影 / 対象を選ぶ / 撮影 / 自動撮影する対象を選んでください |
| Label picker | What to auto-capture / Filter (e.g. dog) / n selected / Cancel / Done | 自動撮影する対象 / 絞り込み（例: dog）/ n 件選択 / キャンセル / 決定 |
| Auto-capture status | Auto-capture: getting ready… / Auto-capture: waiting for a target | 自動撮影: 準備しています… / 自動撮影: 対象が写るのを待っています |
| Photo saved by hand | Saved (classified and sent next time): SNAP_….jpg | 保存しました（次回の処理で分類・送信します）: SNAP_….jpg |
| Batch progress | Classifying photos (n / 60) | 写真を分類しています（n / 60） |
| Batch result | Done. Sent 60 (X unknown), failed 0 | 完了しました。送信 60 件（うち unknown X 件）、失敗 0 件 |
| Settings locked while running | Settings cannot be changed while photos are being processed | 処理中は設定を変更できません |
| Language save failed | Could not save the language | 表示言語を保存できませんでした |
| Notification (channel name) | Classifying photos (n / 60) (Batch progress) | 写真を分類しています（n / 60）（一括処理の進捗） |

## 6. Test case list

| ID | Content | Viewpoint | Execution method | Requirement ID |
| --- | --- | --- | --- | --- |
| ST-LANG-001 | English device, first launch: tabs and Home are all in English | Normal scenario | maestro | O-06 |
| ST-LANG-002 | English device, first launch: the whole Settings screen is in English | Normal scenario | maestro | O-06 |
| ST-LANG-003 | English device, first launch: the Camera screen and the target picker are in English | Normal scenario | maestro | O-06, O-05 |
| ST-LANG-004 | Japanese device, first launch: every tab (Home, Settings, Camera) is in Japanese | Normal scenario | maestro | O-06 |
| ST-LANG-005 | The Language row is below the Save buttons on Settings, starts on Auto, and Auto shows the device language in its label | Display accuracy | maestro | O-06 |
| ST-LANG-006 | Japanese device: choosing English switches every tab at once, without Save or restart | Normal scenario | maestro | O-06 |
| ST-LANG-007 | English device: choosing 日本語 switches every tab at once | Alternative flow | maestro | O-06 |
| ST-LANG-008 | The chosen language is kept after the app is closed and opened again | State consistency | maestro | O-06 |
| ST-LANG-009 | Choosing Auto goes back to the device language, and its label follows it | State consistency | maestro | O-06 |
| ST-LANG-010 | The option names 日本語 and English look the same in both languages | Display accuracy | maestro | O-06 |
| ST-LANG-011 | Saving with wrong values shows the field errors, and a good save shows "Settings saved", in the chosen language | Input error display | maestro | O-06, F-01, F-09 |
| ST-LANG-012 | The setup banner on Home follows the chosen language, and changes when the language changes | Cross-feature consistency | maestro | O-06 |
| ST-LANG-013 | The Camera guidance for "no save folder" follows the chosen language | Input error display | maestro | O-06, F-03 |
| ST-LANG-014 | The Camera guidance for "no camera permission" follows the chosen language | Permission-based availability | maestro | O-06, F-03 |
| ST-LANG-015 | Auto-capture status and the message after a manual photo follow the chosen language | Cross-feature consistency | maestro | O-06, O-05, F-03 |
| ST-LANG-016 | The batch progress and the result text on Home follow the chosen language | Cross-feature consistency | maestro | O-06, F-02 |
| ST-LANG-017 | Changing the language while a batch runs is allowed, and the progress text switches | State consistency | maestro | O-06, F-02 |
| ST-LANG-018 | Choosing the language several times in a row ends on the last choice, and that choice is kept | Boundary | maestro | O-06 |
| ST-LANG-019 | The batch progress notification is in the chosen language (English and Japanese), and so is its channel name | Notification | manual | O-06, F-02 |
| ST-LANG-020 | Changing the language while a batch runs: the running notification keeps its language, the next run uses the new one | State consistency | manual | O-06, F-02 |
| ST-LANG-021 | Changing the app's language in Android "App languages" is followed when Auto is chosen | Permission/state | manual | O-06 |
| ST-LANG-022 | A phone set to a language other than Japanese or English shows English | Boundary | manual | O-06 |
| ST-LANG-023 | If the language cannot be saved, the screen goes back to the previous language and says "Could not save the language" | Recovery guidance | manual | O-06 |

maestro 18 cases, manual 5 cases, 23 in total.

---

## ST-LANG-001 English device, first launch: tabs and Home are all in English

- **ID**: ST-LANG-001
- **Viewpoint**: Normal scenario
- **Execution method**: maestro
- **Reason**: -
- **Requirement ID**: O-06

### Overview
A user whose phone is not Japanese opens the app for the first time and sees English without doing anything.

### Preconditions
- English device (`APP_LOCALE=en-US`). App data cleared (language setting = Auto, no settings saved).

### Steps
1. Open the app.
2. Look at the bottom tabs and at the Home screen.
3. Look for any Japanese characters on the screen.

### Expected results
- Step 2: The tabs read "Home", "Camera" and "Settings". Home shows the banner "Set the target folder and the S3 settings", the item "Target folder" with "Not set", and the button "Start processing".
- Step 3: No Japanese text is on the screen. The screen is not shown in Japanese first and then switched (it appears in English from the first moment).
- The app does not close.

---

## ST-LANG-002 English device, first launch: the whole Settings screen is in English

- **ID**: ST-LANG-002
- **Viewpoint**: Normal scenario
- **Execution method**: maestro
- **Reason**: -
- **Requirement ID**: O-06

### Overview
Every label of the Settings screen, including the new Language row, is in English on an English phone.

### Preconditions
- Same as ST-LANG-001.

### Steps
1. Open the "Settings" tab.
2. Read the screen from top to bottom (scroll down to the end).

### Expected results
- Step 2: The section titles are "Language", "Target folder", "S3 destination", "Classification" and "Model". The field names are "AWS region", "Bucket name", "Base folder", "Cognito identity pool ID" and "Confidence threshold", with the hint "Photos whose detections are all below this confidence are classified as unknown". The buttons are "Choose folder", "Save" and "Test connection", with the note "The connection test uses the saved settings".
- No Japanese text is left (S3, AWS, Cognito and the model name are the same in both languages).

---

## ST-LANG-003 English device, first launch: the Camera screen and the target picker are in English

- **ID**: ST-LANG-003
- **Viewpoint**: Normal scenario
- **Execution method**: maestro
- **Reason**: -
- **Requirement ID**: O-06, O-05

### Overview
The Camera screen (the controls and the target picker of auto-capture) is in English on an English phone.

### Preconditions
- English device. App data cleared, then set up as in `camera-capture.md` (target folder chosen, S3 values saved) and camera permission allowed. The language setting is still Auto.

### Steps
1. Open the "Camera" tab and wait for the picture.
2. Read the controls under the picture.
3. Press "Choose targets" and read the screen that opens.
4. Press "Cancel".

### Expected results
- Step 2: "Auto-capture" with its switch, "Choose targets", the message "Choose what to auto-capture", and the button "Take photo".
- Step 3: The screen title is "What to auto-capture"; the filter box shows "Filter (e.g. dog)"; the counter reads "0 selected"; the buttons are "Cancel" and "Done". The object names in the list (for example "cat", "dog") are the same as always.
- Step 4: The screen closes and the Camera screen is shown. No Japanese text is on any of these screens.

---

## ST-LANG-004 Japanese device, first launch: every tab (Home, Settings, Camera) is in Japanese

- **ID**: ST-LANG-004
- **Viewpoint**: Normal scenario
- **Execution method**: maestro
- **Reason**: -
- **Requirement ID**: O-06

### Overview
A user on a Japanese phone sees Japanese everywhere on first launch. The object names stay in English.

### Preconditions
- Japanese device (`APP_LOCALE=ja-JP`). App data cleared, then set up and camera permission allowed as in ST-LANG-003.

### Steps
1. Open the app and look at the tabs and the Home screen.
2. Open "設定" and read the screen from top to bottom.
3. Open "カメラ", then press "対象を選ぶ" and look at the screen that opens.
4. Look for any English sentences on these screens.

### Expected results
- Step 1: The tabs read "ホーム", "カメラ" and "設定". Home shows "対象フォルダ" and "処理を開始".
- Step 2: The sections are "表示言語", "対象フォルダ", "S3 の送信先", "分類" and "モデル情報"; the buttons are "フォルダを選択", "保存" and "接続テスト".
- Step 3: The Camera screen shows "自動撮影", "対象を選ぶ" and "撮影". The picker shows "自動撮影する対象", "絞り込み（例: dog）", "0 件選択", "キャンセル" and "決定".
- Step 4: No English sentences remain. Only the same names as always stay in English: S3, AWS, Cognito, the object names such as "cat", and the language option "English".

---

## ST-LANG-005 The Language row is below the Save buttons on Settings, starts on Auto, and Auto shows the device language in its label

- **ID**: ST-LANG-005
- **Viewpoint**: Display accuracy
- **Execution method**: maestro
- **Reason**: -
- **Requirement ID**: O-06

### Overview
The user can see where the language is chosen, what is chosen now, and what Auto means on this phone.

### Preconditions
- App data cleared. Run it twice: once as an English device and once as a Japanese device.

### Steps
1. Open the "Settings" tab (English device: "Settings"; Japanese device: "設定").
2. Scroll down past the "Save" and "Test connection" buttons.
3. Read the three options and see which one is selected.

### Expected results
- Step 2: The Language row ("Language" / "表示言語") is below the "Save" and "Test connection" buttons and above the model information.
- Step 3, English device: the options are "Auto (device: English)", "日本語" and "English". "Auto (device: English)" is selected.
- Step 3, Japanese device: the options are "自動（端末の言語: 日本語）", "日本語" and "English". The "自動…" option is selected.
- The row has no Save button of its own; nothing needs to be pressed for the choice to apply (see ST-LANG-006).

---

## ST-LANG-006 Japanese device: choosing English switches every tab at once, without Save or restart

- **ID**: ST-LANG-006
- **Viewpoint**: Normal scenario
- **Execution method**: maestro
- **Reason**: -
- **Requirement ID**: O-06

### Overview
The main use of O-06: a Japanese phone user prefers English. Every tab changes immediately.

### Preconditions
- Japanese device. App data cleared, then set up and camera permission allowed as in ST-LANG-003.

### Steps
1. Open "設定" and press the option "English" in the Language row.
2. Without pressing "保存", look at the same screen.
3. Open the tab that is now called "Home", then "Camera".
4. Press "Choose targets" on the Camera screen and read the screen.
5. Come back to "Settings" and look at the Language row.

### Expected results
- Step 2: The Settings screen turns to English right away (section titles "Language", "Target folder", ...; buttons "Choose folder", "Save", "Test connection"). "English" is selected. The app is not restarted and no extra message is needed.
- Step 3: The tabs read "Home", "Camera" and "Settings". Home shows "Target folder" and "Start processing". Camera shows "Auto-capture", "Choose targets" and "Take photo".
- Step 4: The picker is in English ("What to auto-capture", "Cancel", "Done").
- Step 5: "English" is still selected, and the option "日本語" is still written in Japanese.
- No screen stays in Japanese.

---

## ST-LANG-007 English device: choosing 日本語 switches every tab at once

- **ID**: ST-LANG-007
- **Viewpoint**: Alternative flow
- **Execution method**: maestro
- **Reason**: -
- **Requirement ID**: O-06

### Overview
The same as ST-LANG-006 the other way round: an English phone user chooses Japanese.

### Preconditions
- English device. App data cleared, then set up and camera permission allowed as in ST-LANG-003.

### Steps
1. Open "Settings" and press the option "日本語".
2. Look at the same screen.
3. Open the tabs "ホーム" and "カメラ", then press "対象を選ぶ".
4. Look at the Language row on the Settings screen again.

### Expected results
- Step 2: The screen turns to Japanese at once ("表示言語", "対象フォルダ", "保存", ...). "日本語" is selected, and the Auto option reads "自動（端末の言語: English）" (the phone is still English, so it says so).
- Step 3: The tabs read "ホーム", "カメラ" and "設定"; the Camera screen shows "自動撮影", "対象を選ぶ" and "撮影"; the picker shows "自動撮影する対象".
- Step 4: "日本語" is still selected.

---

## ST-LANG-008 The chosen language is kept after the app is closed and opened again

- **ID**: ST-LANG-008
- **Viewpoint**: State consistency
- **Execution method**: maestro
- **Reason**: -
- **Requirement ID**: O-06

### Overview
The user does not have to choose the language every time.

### Preconditions
- English device. App data cleared, then set up as in ST-LANG-003.

### Steps
1. Open "Settings" and choose "日本語". Confirm the screen is Japanese.
2. Close the app completely (remove it from recent apps, or stop it from the command line) and open it again.
3. Look at the tabs and the Home screen.
4. Open "設定" and look at the Language row.
5. Choose "English", close the app completely and open it again. Look at the tabs.

### Expected results
- Step 3: The app opens in Japanese straight away (it does not show English first). The tabs read "ホーム", "カメラ" and "設定".
- Step 4: "日本語" is selected.
- Step 5: The app opens in English straight away, the tabs read "Home", "Camera" and "Settings", and "English" is selected.

---

## ST-LANG-009 Choosing Auto goes back to the device language, and its label follows it

- **ID**: ST-LANG-009
- **Viewpoint**: State consistency
- **Execution method**: maestro
- **Reason**: -
- **Requirement ID**: O-06

### Overview
"Auto" means "follow the phone". After a manual choice, the user can go back to it.

### Preconditions
- English device. App data cleared.

### Steps
1. Open "Settings" and choose "日本語". Confirm the screen is Japanese.
2. Press the first option, "自動（端末の言語: English）".
3. Look at the screen.
4. Close the app completely and open it again.

### Expected results
- Step 3: The screen goes back to English at once. The first option reads "Auto (device: English)" and is selected.
- Step 4: The app opens in English and Auto is still selected.
- Run the same steps on a Japanese device (choose English, then "Auto (device: 日本語)"): the screen goes back to Japanese, and the first option reads "自動（端末の言語: 日本語）".

---

## ST-LANG-010 The option names 日本語 and English look the same in both languages

- **ID**: ST-LANG-010
- **Viewpoint**: Display accuracy
- **Execution method**: maestro
- **Reason**: -
- **Requirement ID**: O-06

### Overview
A user who chose the wrong language must still be able to find their own language. So the two language names are always written in their own language.

### Preconditions
- App data cleared.

### Steps
1. On an English device, open "Settings" and read the second and third options.
2. Choose "日本語" and read the second and third options again.
3. Choose "English" and read them once more.

### Expected results
- In all three cases the second option is written "日本語" and the third option is written "English" (no "Japanese" or "英語" anywhere).
- Only the first option (Auto) and the row title change with the language.

---

## ST-LANG-011 Saving with wrong values shows the field errors, and a good save shows "Settings saved", in the chosen language

- **ID**: ST-LANG-011
- **Viewpoint**: Input error display
- **Execution method**: maestro
- **Reason**: -
- **Requirement ID**: O-06, F-01, F-09

### Overview
Error and result messages come out in the language the user chose, not only the fixed labels.

### Preconditions
- English device. App data cleared. No target folder chosen.

### Steps
1. Open "Settings". Leave the fields empty and press "Save".
2. Look at the messages under the fields and at the folder item.
3. Enter `abc` in "AWS region", then press "Save".
4. Choose "日本語" in the Language row (do not clear the screen).
5. Press "保存" again and read the messages.
6. Enter valid values (as in `settings-folder-and-s3.md`, including choosing a target folder) and press "保存". Then choose "English" and do a valid save again.

### Expected results
- Step 2: Under the empty fields "Required" is shown. For the folder, "Choose a target folder" is shown.
- Step 3: "Invalid region (e.g. ap-northeast-1)" under the region.
- Step 5: The same errors are now in Japanese: "入力してください", "対象フォルダを選択してください", "リージョンの形式が正しくありません（例: ap-northeast-1）". The values the user typed are not lost by switching the language.
- Step 6: After the valid save the short message "設定を保存しました" is shown; after the second save "Settings saved". The message is never shown in the other language.

---

## ST-LANG-012 The setup banner on Home follows the chosen language, and changes when the language changes

- **ID**: ST-LANG-012
- **Viewpoint**: Cross-feature consistency
- **Execution method**: maestro
- **Reason**: -
- **Requirement ID**: O-06

### Overview
A message the user sees without doing anything (the banner on Home when the app is not set up) must be in the chosen language, and must change when the language is changed on another tab.

### Preconditions
- Japanese device. App data cleared (nothing set up).

### Steps
1. Open the app and read the banner on Home.
2. Open "設定", choose "English", and go back to the Home tab.
3. Read the banner again.
4. Choose "日本語" again in Settings and go back to Home.

### Expected results
- Step 1: "対象フォルダと S3 の設定を行ってください" is shown, with the item "対象フォルダ" and its value "未設定".
- Step 3: "Set the target folder and the S3 settings" is shown, with "Target folder" and "Not set".
- Step 4: The banner is Japanese again. The banner is the same one at all times, only the language changes (no second banner appears).

---

## ST-LANG-013 The Camera guidance for "no save folder" follows the chosen language

- **ID**: ST-LANG-013
- **Viewpoint**: Input error display
- **Execution method**: maestro
- **Reason**: -
- **Requirement ID**: O-06, F-03

### Overview
When the user has not chosen a save folder, the Camera screen explains what to do. The explanation and its button are in the chosen language.

### Preconditions
- English device. App data cleared, no target folder chosen. Camera permission allowed.

### Steps
1. Open the "Camera" tab and read the guidance.
2. Open "Settings", choose "日本語", and go back to the "カメラ" tab.
3. Read the guidance.
4. Press "設定を開く".

### Expected results
- Step 1: "To take photos, choose a save folder in Settings" with the button "Open Settings". The photo button cannot be used.
- Step 3: "撮影するには、設定画面で保存先フォルダを選んでください" with the button "設定を開く".
- Step 4: The Settings screen opens, in Japanese.

---

## ST-LANG-014 The Camera guidance for "no camera permission" follows the chosen language

- **ID**: ST-LANG-014
- **Viewpoint**: Permission-based availability
- **Execution method**: maestro
- **Reason**: -
- **Requirement ID**: O-06, F-03

### Overview
The text of the camera permission guidance is in the chosen language.

### Preconditions
- English device. App data cleared, set up as in ST-LANG-003. Camera permission not decided.

### Steps
1. Open the "Camera" tab. In the system permission window, press "Don't allow".
2. Read the guidance on the Camera screen.
3. Open "Settings", choose "日本語", and go back to the "カメラ" tab.
4. Read the guidance.
5. Press "カメラを許可する" and allow the camera.

### Expected results
- Step 2: "The camera is not available. Allow camera access in Settings" with the button "Allow camera". The auto-capture controls and the photo button are not shown.
- Step 4: "カメラを使用できません。設定でカメラの権限を許可してください" with the button "カメラを許可する".
- Step 5: The picture appears, and the controls are in Japanese ("自動撮影", "対象を選ぶ", "撮影"). (The system permission window itself is written by Android in the phone's own language; it is not checked here.)

---

## ST-LANG-015 Auto-capture status and the message after a manual photo follow the chosen language

- **ID**: ST-LANG-015
- **Viewpoint**: Cross-feature consistency
- **Execution method**: maestro
- **Reason**: -
- **Requirement ID**: O-06, O-05, F-03

### Overview
Messages that appear while the user is using the camera (status line, result after a photo) are in the chosen language, and switch if the language is changed.

### Preconditions
- English device. App data cleared, set up as in ST-LANG-003 (target folder empty). Camera permission allowed. Auto-capture target "cat" chosen. The confidence threshold is left at 0.50, so that the emulator's room does not trigger an auto-capture (see `auto-capture.md`).

### Steps
1. Open the "Camera" tab and turn "Auto-capture" on. Read the status line.
2. Press "Take photo" and read the message at the top of the picture.
3. Open "Settings", choose "日本語", and return to the "カメラ" tab. Read the status line.
4. Press "撮影" and read the message at the top of the picture.
5. Delete the `SNAP_*.jpg` files from the target folder.

### Expected results
- Step 1: "Auto-capture: getting ready…" and then "Auto-capture: waiting for a target".
- Step 2: "Saved (classified and sent next time): SNAP_….jpg".
- Step 3: "自動撮影: 対象が写るのを待っています". The switch stays on (changing the language does not turn auto-capture off).
- Step 4: "保存しました（次回の処理で分類・送信します）: SNAP_….jpg". The file name has the same form in both languages.

---

## ST-LANG-016 The batch progress and the result text on Home follow the chosen language

- **ID**: ST-LANG-016
- **Viewpoint**: Cross-feature consistency
- **Execution method**: maestro
- **Reason**: -
- **Requirement ID**: O-06, F-02

### Overview
The progress shown while photos are processed, and the result after, are in the chosen language, in the app.

### Preconditions
- Japanese device. App data cleared, set up with the test destination (sub-prefix `st-lang-<run date and time>`). 60 copy photos in the target folder, as in `batch-classify-upload.md`. The network is available.

### Steps
1. Open "設定", choose "English", and open the "Home" tab.
2. Press "Start processing" and watch the progress.
3. Wait for the end and read the result and the "Last run" area.
4. Remove the uploaded objects and put the 60 photos back into the folder.
5. Choose "日本語" in Settings, go to "ホーム" and run "処理を開始" again.

### Expected results
- Step 2: "Classifying photos (n / 60)" with the counts "Sent", "Unknown" and "Failed", and a "Stop" button.
- Step 3: "Done. Sent 60 (X unknown), failed 0". The last-run box starts with "Last run (started …)".
- Step 5: "写真を分類しています（n / 60）", then "完了しました。送信 60 件（うち unknown X 件）、失敗 0 件", and the last-run box starts with "前回の結果（… 開始）". No English sentence is mixed in.
- Clean-up: remove the objects under the test base folder from S3.

---

## ST-LANG-017 Changing the language while a batch runs is allowed, and the progress text switches

- **ID**: ST-LANG-017
- **Viewpoint**: State consistency
- **Execution method**: maestro
- **Reason**: -
- **Requirement ID**: O-06, F-02

### Overview
While photos are being processed the other settings are locked, but the language only changes how the app is shown, so the user may change it. The progress text then switches language without stopping the run.

### Preconditions
- English device. 300 photos in the target folder (more than ST-LANG-016, so the run is still going when the language is changed), test destination. Settings saved.

### Steps
1. On Home press "Start processing". While the progress is shown, open "Settings".
2. Try to press "Save" or change the bucket name.
3. Press the option "日本語" in the Language row.
4. Open the "ホーム" tab and read the progress.
5. Wait for the end and read the result.

### Expected results
- Step 2: The other settings cannot be changed ("Settings cannot be changed while photos are being processed" is shown). This is the same as before O-06.
- Step 3: The language row can be used. The Settings screen turns to Japanese at once. The batch keeps running (it is not stopped).
- Step 4: The progress is written in Japanese: "写真を分類しています（n / 300）", and the number keeps going up.
- Step 5: The run ends normally with "完了しました。送信 300 件（うち unknown X 件）、失敗 0 件".
- Clean-up: remove the objects under the test base folder from S3.
- Note: 300 photos take about 75 seconds on the test emulator; 60 photos ended in about 15 seconds, before step 3 could be reached.

---

## ST-LANG-018 Choosing the language several times in a row ends on the last choice, and that choice is kept

- **ID**: ST-LANG-018
- **Viewpoint**: Boundary
- **Execution method**: maestro
- **Reason**: -
- **Requirement ID**: O-06

### Overview
A user who taps several options quickly must end up with the last option, on the screen and after a restart.

### Preconditions
- English device. App data cleared.

### Steps
1. Open "Settings".
2. Press "日本語", "English", "日本語" and "English" one after another as fast as possible, then press "日本語" last.
3. Wait two seconds and look at the screen.
4. Close the app completely and open it again.

### Expected results
- Step 3: The screen is in Japanese, and "日本語" is the selected option. It does not flip back to another language by itself.
- Step 4: The app opens in Japanese, and "日本語" is still selected.
- No error message is shown ("表示言語を保存できませんでした" does not appear).

---

## ST-LANG-019 The batch progress notification is in the chosen language (English and Japanese), and so is its channel name

- **ID**: ST-LANG-019
- **Viewpoint**: Notification
- **Execution method**: manual
- **Reason**: The notification is drawn by the Android system (notification shade), and Maestro cannot read it reliably: it depends on the system UI version and on timing, and the batch may finish before the shade is read
- **Requirement ID**: O-06, F-02

### Overview
Photos can be processed while the app is in the background, with a progress notification. Its text and the name of its notification channel follow the language in the app.

### Preconditions
- English device. Settings saved with the test destination. 60 photos in the target folder. The notification permission of the app is allowed.

### Steps
1. In the app choose "English" in Settings.
2. Start "Start processing" on Home, then at once pull down the notification shade. Read the notification of the app.
3. Wait for the end of the run. Open the system's notification settings of the app (Settings > Apps > snapsort > Notifications) and read the name of the category.
4. Put the 60 photos back and remove the uploaded objects. In the app choose "日本語".
5. Start the processing again and read the notification, then the category name again.
6. Repeat steps 1 to 3 on the Japanese-pinned emulator (set the app's language to Japanese with `APP_LOCALE=ja-JP` and choose "Auto") to see that Auto also follows the phone.

### Expected results
- Step 2: The notification title is "snapsort" and the text is "Classifying photos (n / 60)", with n going up. No Japanese is in it.
- Step 3: The category name is "Batch progress". The notification disappears when the run ends.
- Step 5: The text is "写真を分類しています（n / 60）" and the category name is "一括処理の進捗".
- Step 6: With Auto on a Japanese-set app, the notification is in Japanese.
- Clean-up: remove the objects under the test base folder from S3.

---

## ST-LANG-020 Changing the language while a batch runs: the running notification keeps its language, the next run uses the new one

- **ID**: ST-LANG-020
- **Viewpoint**: State consistency
- **Execution method**: manual
- **Reason**: The notification text can only be read from the notification shade while the run is going, which Maestro cannot do reliably (see ST-LANG-019)
- **Requirement ID**: O-06, F-02

### Overview
The design reads the language once at the start of a run. So a change during a run switches the text in the app (ST-LANG-017) but the notification of the run in progress keeps the language it started with; the next run uses the new language. This case confirms that nothing breaks (no mix, no crash, no stuck notification).

### Preconditions
- English device. Same data as ST-LANG-019. Language set to "English".

### Steps
1. Start the processing on Home and open the notification shade to confirm the notification is in English.
2. Without waiting, open "Settings" and choose "日本語".
3. Open the notification shade again and read the notification until the run ends.
4. Put the 60 photos back, remove the uploaded objects, and start the processing again. Read the notification.

### Expected results
- Step 3: The run goes on to the end. The notification is not duplicated, is not broken and is removed at the end. Its text stays in English for this run (it may also change to Japanese; record what was seen, but a mix of both languages in one text is a failure).
- Step 4: The new run's notification is in Japanese ("写真を分類しています（n / 60）") and its category is named "一括処理の進捗".
- Clean-up: remove the objects under the test base folder from S3.

---

## ST-LANG-021 Changing the app's language in Android "App languages" is followed when Auto is chosen

- **ID**: ST-LANG-021
- **Viewpoint**: State consistency
- **Execution method**: manual
- **Reason**: The Android system settings screen ("App languages") differs by system version and is not part of the app, so it is operated by a person
- **Requirement ID**: O-06

### Overview
On Android 13 and later, the user can set a language for one app in the system settings. The app must be listed there with Japanese and English, and must follow the choice when Auto is selected.

### Preconditions
- API 35 emulator or a device with Android 13 or later. The app is installed, with the app data cleared (language setting in the app = Auto).

### Steps
1. Open the system Settings > Apps > snapsort > Language (or "App languages").
2. Look at the list of languages.
3. Choose "日本語" (Japanese). Return to the app and look at it.
4. Open the app's Settings screen and look at the Language row.
5. Go back to the system's App languages and choose "English". Return to the app.
6. In the app choose "日本語" (a manual choice), then repeat step 5 with "English".

### Expected results
- Step 2: The app is listed, and the choices include 日本語 and English.
- Step 3: The app is shown in Japanese (it may reopen by itself; this is normal).
- Step 4: Auto is selected and reads "自動（端末の言語: 日本語）".
- Step 5: The app is shown in English, and Auto reads "Auto (device: English)".
- Step 6: The manual choice "日本語" wins: the app stays in Japanese, while the Auto option's label shows "English" as the device language.

---

## ST-LANG-022 A phone set to a language other than Japanese or English shows English

- **ID**: ST-LANG-022
- **Viewpoint**: Boundary
- **Execution method**: manual
- **Reason**: The app supports only Japanese and English, so a third language cannot be set with the app-language command of the runners; the phone's own language must be changed by a person
- **Requirement ID**: O-06

### Overview
Requirement: "Japanese on a Japanese phone, English otherwise". This checks the "otherwise".

### Preconditions
- Emulator or device whose system language can be changed. App data cleared (Auto). No per-app language set.

### Steps
1. Change the phone's system language to a language that is neither Japanese nor English (for example French or Chinese).
2. Open the app and look at the tabs and Home.
3. Open "Settings" and read the Language row.
4. Put the phone's language back to English.

### Expected results
- Step 2: The app is in English ("Home", "Camera", "Settings", "Start processing").
- Step 3: The first option reads "Auto (device: English)" and is selected.
- Japanese text does not appear anywhere unless the user chooses "日本語".

---

## ST-LANG-023 If the language cannot be saved, the screen goes back to the previous language and says "Could not save the language"

- **ID**: ST-LANG-023
- **Viewpoint**: Recovery guidance
- **Execution method**: manual
- **Reason**: A failure of saving the language cannot be caused from the screen in normal use; it needs a special build or a test tool that makes the save fail
- **Requirement ID**: O-06

### Overview
When the choice cannot be saved, the user must not be left thinking it was saved. The screen goes back to the language that was last saved, and a message says so.

### Preconditions
- Debug build in which the language save is made to fail (a test hook or a build with the storage blocked; prepared by the developer). English device. The saved language is Auto (English).

### Steps
1. Open "Settings" and press "日本語" while the save is made to fail.
2. Look at the screen for a few seconds.
3. Close the app completely and open it again.
4. Make the save work again, press "日本語" once more, and look at the screen.

### Expected results
- Step 2: The screen goes back to English (the last saved language), and the message "Could not save the language" appears. The first option (Auto) is selected again. The app does not close.
- Step 3: The app opens in English.
- Step 4: The screen turns to Japanese and no error message appears.
- Note: if this is shown in Japanese the message is "表示言語を保存できませんでした". The message is shown in the language the screen goes back to.

---

## Change history

- 2026-12-21: Created (ST-LANG-001 to 023). Added for requirement O-06 (UI language). maestro 18 cases, manual 5 cases, 23 in total.
