/** messages.ts: code → text mapping and run summaries (detailed-design 5-3). Spec: docs/tests/unit/messages.md */
import { ja } from '../src/i18n';
import * as messages from '../src/messages';
import type { BatchStatus } from '../src/types';

// The cases below check the Japanese text: bind the mapping to the Japanese table (O-06).
const { codeOf } = messages;
const progressMessage = ja.progress;
const completedMessage = ja.completed;
const cancelledMessage = ja.cancelled;
const savedPhotoMessage = ja.savedPhoto;
const autoSavedPhotoMessage = ja.autoSavedPhoto;
const errorMessage = (code: string | null | undefined) => messages.errorMessage(ja, code);
const fieldErrorMessage = (code: string) => messages.fieldErrorMessage(ja, code);
const runSummary = (s: BatchStatus) => messages.runSummary(ja, s);
/** The message-ID entries of the table (the formatters and screen labels are checked elsewhere). */
const MSG = Object.fromEntries(Object.entries(ja).filter(([k]) => k.startsWith('MSG_')));
import { status } from '../src/test/mockSnapSort';

// Literals from detailed-design 5-3 (never reference the constants for expectations).
const MSG_099 = '予期しないエラーが発生しました';
const MSG_007 = '失敗した写真は、次回の処理で再送します';
const MSG_010 = '設定が不足しているため、処理できませんでした';
const MSG_011 = '対象フォルダにアクセスできません。設定画面でフォルダを選び直してください';
const MSG_012 = '分類モデルを読み込めませんでした。アプリを再インストールしてください';

describe('MSG constants', () => {
  const table: [string, string][] = [
    ['MSG_001', '対象フォルダと S3 の設定を行ってください'],
    ['MSG_002', '撮影するには、設定画面で保存先フォルダを選んでください'],
    ['MSG_005', '未処理の写真はありませんでした'],
    ['MSG_007', MSG_007],
    ['MSG_010', MSG_010],
    ['MSG_011', MSG_011],
    ['MSG_012', MSG_012],
    ['MSG_021', '撮影に失敗しました。もう一度お試しください'],
    ['MSG_022', 'カメラを使用できません。設定でカメラの権限を許可してください'],
    ['MSG_024', '自動撮影: 対象が写るのを待っています'],
    ['MSG_025', '自動撮影: 撮影しました。対象が画面から外れると、次の撮影を待ちます'],
    ['MSG_026', '自動撮影: 準備しています…'],
    ['MSG_027', '自動撮影する対象を選んでください'],
    ['MSG_028', '自動撮影の設定を保存できませんでした'],
    ['MSG_029', '自動撮影: 保存しています…'],
    ['MSG_030', '設定を保存しました'],
    ['MSG_031', '処理中は設定を変更できません'],
    ['MSG_032', '接続できました'],
    ['MSG_033', '接続できませんでした。リージョンと ID プール ID を確認してください'],
    ['MSG_034', 'フォルダを選択できませんでした'],
    ['MSG_035', '表示言語を保存できませんでした'],
    ['MSG_040', '入力してください'],
    ['MSG_041', 'リージョンの形式が正しくありません（例: ap-northeast-1）'],
    ['MSG_042', 'バケット名の形式が正しくありません'],
    ['MSG_043', '使用できない文字が含まれています。先頭と末尾の「/」は不要です'],
    ['MSG_044', 'ID プール ID の形式が正しくありません'],
    ['MSG_045', 'ID プールのリージョンが、AWS リージョンと一致しません'],
    ['MSG_046', '0.10〜0.95 の範囲で指定してください'],
    ['MSG_047', '対象フォルダを選択してください'],
    ['MSG_099', MSG_099],
  ];

  it.each(table)('UT-MSG-001 %s が設計書 5-3 の文言と一致する', (key, text) => {
    expect((MSG as Record<string, string>)[key]).toBe(text);
  });

  it('UT-MSG-001 MSG に設計書にないキーが含まれない（キー数 = 29）', () => {
    expect(table).toHaveLength(30);
    expect(Object.keys(MSG).sort()).toEqual(table.map(([k]) => k).sort());
  });
});

describe('progressMessage', () => {
  it.each([
    [0, 0, '写真を分類しています（0 / 0）'],
    [0, 10, '写真を分類しています（0 / 10）'],
    [3, 10, '写真を分類しています（3 / 10）'],
    [10, 10, '写真を分類しています（10 / 10）'],
    [12345, 99999, '写真を分類しています（12345 / 99999）'],
  ])('UT-MSG-002 (%d, %d) → %s', (processed, total, expected) => {
    expect(progressMessage(processed, total)).toBe(expected);
  });
});

describe('completedMessage', () => {
  it.each([
    [9, 1, 1, '完了しました。送信 9 件（うち unknown 1 件）、失敗 1 件'],
    [0, 0, 0, '完了しました。送信 0 件（うち unknown 0 件）、失敗 0 件'],
    [100, 100, 0, '完了しました。送信 100 件（うち unknown 100 件）、失敗 0 件'],
  ])('UT-MSG-003 (uploaded=%d, unknown=%d, failed=%d)', (u, k, f, expected) => {
    expect(completedMessage(u, k, f)).toBe(expected);
  });
});

describe('cancelledMessage', () => {
  it.each([
    [3, 1, '中断しました。送信 3 件、失敗 1 件'],
    [0, 0, '中断しました。送信 0 件、失敗 0 件'],
  ])('UT-MSG-004 (uploaded=%d, failed=%d)', (u, f, expected) => {
    expect(cancelledMessage(u, f)).toBe(expected);
  });
});

describe('savedPhotoMessage', () => {
  it.each([
    ['SNAP_20261206_101530.jpg'],
    ['SNAP_20261206_101530_1.jpg'],
    ['旅行 📷<b>.jpg'],
    ['あ'.repeat(200)],
  ])('UT-MSG-005 ファイル名をそのまま埋める: %s', name => {
    expect(savedPhotoMessage(name)).toBe(`保存しました（次回の処理で分類・送信します）: ${name}`);
  });
});

describe('自動撮影のメッセージ（O-05）', () => {
  it.each([
    ['MSG_024', '自動撮影: 対象が写るのを待っています'],
    ['MSG_025', '自動撮影: 撮影しました。対象が画面から外れると、次の撮影を待ちます'],
    ['MSG_026', '自動撮影: 準備しています…'],
    ['MSG_027', '自動撮影する対象を選んでください'],
    ['MSG_028', '自動撮影の設定を保存できませんでした'],
    ['MSG_029', '自動撮影: 保存しています…'],
  ])('UT-MSG-019 %s が設計書 5-3 の文言と一致する', (key, text) => {
    expect((MSG as Record<string, string>)[key]).toBe(text);
  });

  it('UT-MSG-020 autoSavedPhotoMessage はラベルとファイル名を埋める（MSG-023）', () => {
    const name = 'SNAP_20261220_101500.jpg';
    expect(autoSavedPhotoMessage('cat', name)).toBe('自動で撮影しました（cat）: SNAP_20261220_101500.jpg');
    expect(autoSavedPhotoMessage('cat', name)).not.toBe(savedPhotoMessage(name));
  });

  it.each([
    ['猫', 'SNAP_20261220_101500.jpg'],
    ['traffic light', 'SNAP_20261220_101500_1.jpg'],
    ['$& {label} $1', '$&.jpg'],
    ['', 'a.jpg'],
    ['a'.repeat(80), 'SNAP_20261220_101500.jpg'],
  ])('UT-MSG-021 特殊文字・空文字・長い文字列でも崩れない (%j, %j)', (label, fileName) => {
    expect(autoSavedPhotoMessage(label, fileName)).toBe(`自動で撮影しました（${label}）: ${fileName}`);
  });

  it('UT-MSG-021 ラベルが空文字でも例外にならない', () => {
    expect(autoSavedPhotoMessage('', 'a.jpg')).toBe('自動で撮影しました（）: a.jpg');
  });

  it.each([
    ['MODEL_INVALID', MSG_012],
    [null, MSG_099],
    ['', MSG_099],
  ])('UT-MSG-022 errorMessage(%p) → 設計書の文言', (code, text) => {
    expect(errorMessage(code)).toBe(text);
  });
});

describe('fieldErrorMessage', () => {
  it.each([
    ['V_REQUIRED', '入力してください'],
    ['V_REGION_FORMAT', 'リージョンの形式が正しくありません（例: ap-northeast-1）'],
    ['V_BUCKET_FORMAT', 'バケット名の形式が正しくありません'],
    ['V_PREFIX_FORMAT', '使用できない文字が含まれています。先頭と末尾の「/」は不要です'],
    ['V_POOL_FORMAT', 'ID プール ID の形式が正しくありません'],
    ['V_POOL_REGION_MISMATCH', 'ID プールのリージョンが、AWS リージョンと一致しません'],
    ['V_THRESHOLD_RANGE', '0.10〜0.95 の範囲で指定してください'],
    ['V_FOLDER_REQUIRED', '対象フォルダを選択してください'],
  ])('UT-MSG-006 %s → MSG-04x', (code, text) => {
    expect(fieldErrorMessage(code)).toBe(text);
  });

  it.each([[''], ['V_UNKNOWN'], ['v_required'], ['E_UNEXPECTED'], ['toString']])(
    'UT-MSG-007 未知のコード %j は MSG-099',
    code => {
      expect(fieldErrorMessage(code)).toBe(MSG_099);
    },
  );
});

describe('errorMessage', () => {
  it.each([
    ['SETTINGS_INCOMPLETE', MSG_010],
    ['FOLDER_PERMISSION_LOST', MSG_011],
    ['MODEL_INVALID', MSG_012],
    ['E_CAPTURE_FAILED', '撮影に失敗しました。もう一度お試しください'],
    ['E_CAMERA_UNAVAILABLE', 'カメラを使用できません。設定でカメラの権限を許可してください'],
    ['E_BATCH_RUNNING', '処理中は設定を変更できません'],
    ['CREDENTIALS_ERROR', '接続できませんでした。リージョンと ID プール ID を確認してください'],
    ['E_PICK_FAILED', 'フォルダを選択できませんでした'],
    ['E_NO_ACTIVITY', 'フォルダを選択できませんでした'],
    ['E_FOLDER_NOT_SET', '撮影するには、設定画面で保存先フォルダを選んでください'],
  ])('UT-MSG-008 %s → 設計書の文言', (code, text) => {
    expect(errorMessage(code)).toBe(text);
  });

  it.each([
    [null],
    [undefined],
    [''],
    ['E_UNEXPECTED'],
    ['UPLOAD_FORBIDDEN'],
    ['DECODE_ERROR'],
    ['toString'],
  ])('UT-MSG-009 %p は MSG-099', code => {
    expect(errorMessage(code)).toBe(MSG_099);
  });
});

describe('codeOf', () => {
  it.each([
    [{ code: 'E_BATCH_RUNNING' }, 'E_BATCH_RUNNING'],
    [{ code: 'X', message: 'm' }, 'X'],
    [Object.assign(new Error('x'), { code: 'MODEL_INVALID' }), 'MODEL_INVALID'],
  ])('UT-MSG-010 reject された値から code を取り出す (%#)', (e, expected) => {
    expect(codeOf(e)).toBe(expected);
  });

  it.each([
    [new Error('x')],
    [{}],
    [{ code: '' }],
    [{ code: null }],
    [{ code: undefined }],
    [{ code: 42 }],
    [{ code: {} }],
    [null],
    [undefined],
    ['文字列'],
    [42],
  ])('UT-MSG-011 code がない・文字列でないとき E_UNEXPECTED (%#)', e => {
    expect(codeOf(e)).toBe('E_UNEXPECTED');
  });
});

describe('runSummary', () => {
  const MSG_004_10_2_0 = '完了しました。送信 10 件（うち unknown 2 件）、失敗 0 件';

  it('UT-MSG-012 成功した実行は MSG-004 を 1 行返す', () => {
    expect(
      runSummary(status({ state: 'SUCCEEDED', total: 10, processed: 10, uploaded: 10, unknown: 2, failed: 0 })),
    ).toEqual([MSG_004_10_2_0]);
  });

  it('UT-MSG-013 SUCCEEDED で failed > 0 なら MSG-007 を添える', () => {
    expect(
      runSummary(status({ state: 'SUCCEEDED', uploaded: 9, unknown: 1, failed: 1, total: 10 })),
    ).toEqual(['完了しました。送信 9 件（うち unknown 1 件）、失敗 1 件', MSG_007]);
  });

  it('UT-MSG-013 CANCELLED で failed > 0 なら MSG-007 を添える', () => {
    expect(runSummary(status({ state: 'CANCELLED', uploaded: 3, failed: 1, total: 10 }))).toEqual([
      '中断しました。送信 3 件、失敗 1 件',
      MSG_007,
    ]);
  });

  it('UT-MSG-013 CANCELLED で failed = 0 なら MSG-007 なし', () => {
    expect(runSummary(status({ state: 'CANCELLED', uploaded: 3, failed: 0 }))).toEqual([
      '中断しました。送信 3 件、失敗 0 件',
    ]);
  });

  it('UT-MSG-014 対象がなかった成功は MSG-005 だけ', () => {
    expect(runSummary(status({ state: 'SUCCEEDED', total: 0, uploaded: 0, failed: 0 }))).toEqual([
      '未処理の写真はありませんでした',
    ]);
  });

  it('UT-MSG-015 total = 0 の取り消しも MSG-006', () => {
    expect(runSummary(status({ state: 'CANCELLED', total: 0, uploaded: 0, failed: 0 }))).toEqual([
      '中断しました。送信 0 件、失敗 0 件',
    ]);
  });

  it.each([
    ['SETTINGS_INCOMPLETE', MSG_010],
    ['FOLDER_PERMISSION_LOST', MSG_011],
    ['MODEL_INVALID', MSG_012],
    ['E_UNEXPECTED', MSG_099],
    [null, MSG_099],
    ['UNKNOWN_CODE', MSG_099],
  ])('UT-MSG-016 FAILED errorCode=%p はエラー文言 1 行', (errorCode, text) => {
    expect(runSummary(status({ state: 'FAILED', errorCode, processed: 5, failed: 2 }))).toEqual([text]);
  });

  it.each([
    ['QUEUED', 0],
    ['QUEUED', 2],
    ['RUNNING', 0],
    ['RUNNING', 2],
  ] as const)('UT-MSG-017 %s（failed=%d）は空', (state, failed) => {
    expect(runSummary(status({ state, failed }))).toEqual([]);
  });

  it.each([['PAUSED'], ['']])('UT-MSG-018 未知の state %j は空', state => {
    expect(runSummary(status({ state: state as unknown as BatchStatus['state'] }))).toEqual([]);
  });
});
