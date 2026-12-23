/**
 * Maps native error / validation codes and run results to user-facing text (detailed-design 5-3).
 * The text itself lives in the language tables (src/i18n, O-06); every function here takes the
 * table of the language shown.
 */
import type { Messages } from './i18n';
import type { BatchStatus } from './types';

type MessageId = { [K in keyof Messages]: Messages[K] extends string ? K : never }[keyof Messages];

/** Validation code (V_*) → MSG-040..047. */
const FIELD_ERRORS: Record<string, MessageId> = {
  V_REQUIRED: 'MSG_040',
  V_REGION_FORMAT: 'MSG_041',
  V_BUCKET_FORMAT: 'MSG_042',
  V_PREFIX_FORMAT: 'MSG_043',
  V_POOL_FORMAT: 'MSG_044',
  V_POOL_REGION_MISMATCH: 'MSG_045',
  V_THRESHOLD_RANGE: 'MSG_046',
  V_FOLDER_REQUIRED: 'MSG_047',
};

/** Own entries only: a code such as `toString` must not hit Object.prototype. */
const lookup = (table: Record<string, MessageId>, code: string): MessageId | undefined =>
  Object.prototype.hasOwnProperty.call(table, code) ? table[code] : undefined;

export function fieldErrorMessage(t: Messages, code: string): string {
  return t[lookup(FIELD_ERRORS, code) ?? 'MSG_099'];
}

/** Native error code → message, for rejected calls and whole-run failures. */
const ERRORS: Record<string, MessageId> = {
  SETTINGS_INCOMPLETE: 'MSG_010',
  FOLDER_PERMISSION_LOST: 'MSG_011',
  MODEL_INVALID: 'MSG_012',
  E_CAPTURE_FAILED: 'MSG_021',
  E_CAMERA_UNAVAILABLE: 'MSG_022',
  E_BATCH_RUNNING: 'MSG_031',
  CREDENTIALS_ERROR: 'MSG_033',
  E_PICK_FAILED: 'MSG_034',
  E_NO_ACTIVITY: 'MSG_034',
  E_FOLDER_NOT_SET: 'MSG_002',
};

export function errorMessage(t: Messages, code: string | null | undefined): string {
  return t[(code && lookup(ERRORS, code)) || 'MSG_099'];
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
export function runSummary(t: Messages, s: BatchStatus): string[] {
  switch (s.state) {
    case 'SUCCEEDED':
      if (s.total === 0) {
        return [t.MSG_005];
      }
      return withRetryNote(t, t.completed(s.uploaded, s.unknown, s.failed), s.failed);
    case 'CANCELLED':
      return withRetryNote(t, t.cancelled(s.uploaded, s.failed), s.failed);
    case 'FAILED':
      return [errorMessage(t, s.errorCode)];
    default:
      return [];
  }
}

function withRetryNote(t: Messages, line: string, failed: number): string[] {
  return failed > 0 ? [line, t.MSG_007] : [line];
}
