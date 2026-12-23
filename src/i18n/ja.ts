/**
 * Japanese UI text (O-06; detailed-design 5-3). The message IDs (MSG_xxx) match the message list;
 * the grouped entries are screen labels. `en.ts` must have exactly the same shape ([Messages]).
 */
export const ja = {
  MSG_001: '対象フォルダと S3 の設定を行ってください',
  MSG_002: '撮影するには、設定画面で保存先フォルダを選んでください',
  MSG_005: '未処理の写真はありませんでした',
  MSG_007: '失敗した写真は、次回の処理で再送します',
  MSG_010: '設定が不足しているため、処理できませんでした',
  MSG_011: '対象フォルダにアクセスできません。設定画面でフォルダを選び直してください',
  MSG_012: '分類モデルを読み込めませんでした。アプリを再インストールしてください',
  MSG_021: '撮影に失敗しました。もう一度お試しください',
  MSG_022: 'カメラを使用できません。設定でカメラの権限を許可してください',
  MSG_024: '自動撮影: 対象が写るのを待っています',
  MSG_025: '自動撮影: 撮影しました。対象が画面から外れると、次の撮影を待ちます',
  MSG_026: '自動撮影: 準備しています…',
  MSG_027: '自動撮影する対象を選んでください',
  MSG_028: '自動撮影の設定を保存できませんでした',
  MSG_029: '自動撮影: 保存しています…',
  MSG_030: '設定を保存しました',
  MSG_031: '処理中は設定を変更できません',
  MSG_032: '接続できました',
  MSG_033: '接続できませんでした。リージョンと ID プール ID を確認してください',
  MSG_034: 'フォルダを選択できませんでした',
  MSG_035: '表示言語を保存できませんでした',
  MSG_040: '入力してください',
  MSG_041: 'リージョンの形式が正しくありません（例: ap-northeast-1）',
  MSG_042: 'バケット名の形式が正しくありません',
  MSG_043: '使用できない文字が含まれています。先頭と末尾の「/」は不要です',
  MSG_044: 'ID プール ID の形式が正しくありません',
  MSG_045: 'ID プールのリージョンが、AWS リージョンと一致しません',
  MSG_046: '0.10〜0.95 の範囲で指定してください',
  MSG_047: '対象フォルダを選択してください',
  MSG_099: '予期しないエラーが発生しました',

  /** MSG-003: progress while a batch runs. */
  progress: (processed: number, total: number) => `写真を分類しています（${processed} / ${total}）`,
  /** MSG-004 */
  completed: (uploaded: number, unknown: number, failed: number) =>
    `完了しました。送信 ${uploaded} 件（うち unknown ${unknown} 件）、失敗 ${failed} 件`,
  /** MSG-006 */
  cancelled: (uploaded: number, failed: number) => `中断しました。送信 ${uploaded} 件、失敗 ${failed} 件`,
  /** MSG-020: a camera photo was saved to the target folder (classified and sent by the next batch). */
  savedPhoto: (fileName: string) => `保存しました（次回の処理で分類・送信します）: ${fileName}`,
  /** MSG-023: an auto-capture photo was saved (O-05). */
  autoSavedPhoto: (label: string, fileName: string) => `自動で撮影しました（${label}）: ${fileName}`,

  common: {
    notSet: '未設定',
    openSettings: '設定を開く',
    saving: '保存しています…',
    starting: '開始しています…',
  },
  tabs: {
    home: 'ホーム',
    camera: 'カメラ',
    settings: '設定',
  },
  home: {
    targetFolder: '対象フォルダ',
    running: '処理中です',
    start: '処理を開始',
  },
  progressPanel: {
    uploaded: '送信',
    unknown: 'うち unknown',
    failed: '失敗',
    cancel: '中断',
    cancelling: '中断しています…',
  },
  lastRun: {
    heading: (startedAt: string) => `前回の結果（${startedAt} 開始）`,
  },
  camera: {
    allowCamera: 'カメラを許可する',
    autoCapture: '自動撮影',
    pickTargets: '対象を選ぶ',
    targets: (labels: string) => `対象: ${labels}`,
    restart: 'カメラを再起動',
    shoot: '撮影',
  },
  labelPicker: {
    title: '自動撮影する対象',
    filter: '絞り込み（例: dog）',
    selected: (count: number) => `${count} 件選択`,
    cancel: 'キャンセル',
    done: '決定',
  },
  settings: {
    folderSection: '対象フォルダ',
    pickFolder: 'フォルダを選択',
    picking: '選択しています…',
    s3Section: 'S3 の送信先',
    region: 'AWS リージョン',
    bucket: 'バケット名',
    prefix: 'ベースフォルダ',
    pool: 'Cognito ID プール ID',
    classifySection: '分類',
    threshold: '信頼度しきい値',
    thresholdHint: 'この値より信頼度が低い検出だけのときは unknown に分類します',
    save: '保存',
    test: '接続テスト',
    testing: '確認しています…',
    testNote: '接続テストは、保存した設定で行います',
    languageSection: '表示言語',
    /** "Auto" option; [device] is the language it resolves to, in its own name (日本語 / English). */
    languageAuto: (device: string) => `自動（端末の言語: ${device}）`,
    modelSection: 'モデル情報',
    model: (name: string, version: string, classes: number) => `${name}@${version}（${classes} クラス）`,
    license: (name: string) => `ライセンス: ${name}`,
  },
};

/** The shape every language table has. */
export type Messages = typeof ja;
