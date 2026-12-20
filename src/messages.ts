/**
 * Message list (detailed-design 5-3): the single source of user-facing text, and the mapping
 * from native error / validation codes to it.
 */
import type { BatchStatus } from './types';

export const MSG = {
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
  MSG_040: '入力してください',
  MSG_041: 'リージョンの形式が正しくありません（例: ap-northeast-1）',
  MSG_042: 'バケット名の形式が正しくありません',
  MSG_043: '使用できない文字が含まれています。先頭と末尾の「/」は不要です',
  MSG_044: 'ID プール ID の形式が正しくありません',
  MSG_045: 'ID プールのリージョンが、AWS リージョンと一致しません',
  MSG_046: '0.10〜0.95 の範囲で指定してください',
  MSG_047: '対象フォルダを選択してください',
  MSG_099: '予期しないエラーが発生しました',
} as const;

/** MSG-003: progress while a batch runs. */
export const progressMessage = (processed: number, total: number) =>
  `写真を分類しています（${processed} / ${total}）`;

/** MSG-004 */
export const completedMessage = (uploaded: number, unknown: number, failed: number) =>
  `完了しました。送信 ${uploaded} 件（うち unknown ${unknown} 件）、失敗 ${failed} 件`;

/** MSG-006 */
export const cancelledMessage = (uploaded: number, failed: number) =>
  `中断しました。送信 ${uploaded} 件、失敗 ${failed} 件`;

/** MSG-020: a camera photo was saved to the target folder (classified and sent by the next batch). */
export const savedPhotoMessage = (fileName: string) =>
  `保存しました（次回の処理で分類・送信します）: ${fileName}`;

/** MSG-023: an auto-capture photo was saved (O-05). */
export const autoSavedPhotoMessage = (label: string, fileName: string) =>
  `自動で撮影しました（${label}）: ${fileName}`;

/** Validation code (V_*) → MSG-040..047. */
const FIELD_ERRORS: Record<string, string> = {
  V_REQUIRED: MSG.MSG_040,
  V_REGION_FORMAT: MSG.MSG_041,
  V_BUCKET_FORMAT: MSG.MSG_042,
  V_PREFIX_FORMAT: MSG.MSG_043,
  V_POOL_FORMAT: MSG.MSG_044,
  V_POOL_REGION_MISMATCH: MSG.MSG_045,
  V_THRESHOLD_RANGE: MSG.MSG_046,
  V_FOLDER_REQUIRED: MSG.MSG_047,
};

/** Own entries only: a code such as `toString` must not hit Object.prototype. */
const lookup = (table: Record<string, string>, code: string): string | undefined =>
  Object.prototype.hasOwnProperty.call(table, code) ? table[code] : undefined;

export function fieldErrorMessage(code: string): string {
  return lookup(FIELD_ERRORS, code) ?? MSG.MSG_099;
}

/** Native error code → message, for rejected calls and whole-run failures. */
const ERRORS: Record<string, string> = {
  SETTINGS_INCOMPLETE: MSG.MSG_010,
  FOLDER_PERMISSION_LOST: MSG.MSG_011,
  MODEL_INVALID: MSG.MSG_012,
  E_CAPTURE_FAILED: MSG.MSG_021,
  E_CAMERA_UNAVAILABLE: MSG.MSG_022,
  E_BATCH_RUNNING: MSG.MSG_031,
  CREDENTIALS_ERROR: MSG.MSG_033,
  E_PICK_FAILED: MSG.MSG_034,
  E_NO_ACTIVITY: MSG.MSG_034,
  E_FOLDER_NOT_SET: MSG.MSG_002,
};

export function errorMessage(code: string | null | undefined): string {
  return (code && lookup(ERRORS, code)) || MSG.MSG_099;
}

/** Error code of a rejected native call (`{ code }`), or E_UNEXPECTED. */
export function codeOf(e: unknown): string {
  const code = (e as { code?: unknown } | null)?.code;
  return typeof code === 'string' && code !== '' ? code : 'E_UNEXPECTED';
}

/**
 * Lines describing a finished run (LastRunSummary): MSG-004/005/006 (+007 when something
 * failed), or MSG-010/011/012 for a run that could not proceed. Empty while running.
 */
export function runSummary(s: BatchStatus): string[] {
  switch (s.state) {
    case 'SUCCEEDED':
      if (s.total === 0) {
        return [MSG.MSG_005];
      }
      return withRetryNote(completedMessage(s.uploaded, s.unknown, s.failed), s.failed);
    case 'CANCELLED':
      return withRetryNote(cancelledMessage(s.uploaded, s.failed), s.failed);
    case 'FAILED':
      return [errorMessage(s.errorCode)];
    default:
      return [];
  }
}

function withRetryNote(line: string, failed: number): string[] {
  return failed > 0 ? [line, MSG.MSG_007] : [line];
}
