/** messages.ts with the English / Japanese tables (O-06). Spec: docs/tests/unit/messages.md "2026-12-21 additions" (UT-MSG-023..028) */
import { en, ja } from '../src/i18n';
import { errorMessage, fieldErrorMessage, runSummary } from '../src/messages';
import { status } from '../src/test/mockSnapSort';
import type { BatchStatus } from '../src/types';

const JAPANESE = /[\u3000-\u303F\u3040-\u309F\u30A0-\u30FF\u4E00-\u9FFF\uFF00-\uFFEF]/;

describe('errorMessage / fieldErrorMessage / runSummary (English)', () => {
  it.each([
    ['SETTINGS_INCOMPLETE', 'Could not run because some settings are missing'],
    ['FOLDER_PERMISSION_LOST', 'Cannot access the target folder. Choose the folder again in Settings'],
    ['MODEL_INVALID', 'Could not load the classification model. Please reinstall the app'],
    ['E_CAPTURE_FAILED', 'Could not take the photo. Please try again'],
    ['E_CAMERA_UNAVAILABLE', 'The camera is not available. Allow camera access in Settings'],
    ['E_BATCH_RUNNING', 'Settings cannot be changed while photos are being processed'],
    ['CREDENTIALS_ERROR', 'Could not connect. Check the region and the identity pool ID'],
    ['E_PICK_FAILED', 'Could not select the folder'],
    ['E_NO_ACTIVITY', 'Could not select the folder'],
    ['E_FOLDER_NOT_SET', 'To take photos, choose a save folder in Settings'],
  ])('UT-MSG-023 errorMessage(en, %s) は英語の文言', (code, text) => {
    const result = errorMessage(en, code);
    expect(result).toBe(text);
    expect(JAPANESE.test(result)).toBe(false);
  });

  it.each([
    ['V_REQUIRED', 'Required'],
    ['V_REGION_FORMAT', 'Invalid region (e.g. ap-northeast-1)'],
    ['V_BUCKET_FORMAT', 'Invalid bucket name'],
    ['V_PREFIX_FORMAT', 'Contains characters that are not allowed. Leave out the leading and trailing "/"'],
    ['V_POOL_FORMAT', 'Invalid identity pool ID'],
    ['V_POOL_REGION_MISMATCH', 'The identity pool region does not match the AWS region'],
    ['V_THRESHOLD_RANGE', 'Enter a value from 0.10 to 0.95'],
    ['V_FOLDER_REQUIRED', 'Choose a target folder'],
  ])('UT-MSG-024 fieldErrorMessage(en, %s) は英語の文言', (code, text) => {
    expect(fieldErrorMessage(en, code)).toBe(text);
  });

  it.each([[null], [undefined], [''], ['UNKNOWN_CODE'], ['E_UNEXPECTED'], ['toString']])(
    'UT-MSG-025 errorMessage に %p を渡すと、渡した表の MSG-099',
    code => {
      expect(errorMessage(en, code)).toBe('An unexpected error occurred');
      expect(errorMessage(ja, code)).toBe('予期しないエラーが発生しました');
    },
  );

  it.each([[''], ['V_UNKNOWN'], ['toString']])(
    'UT-MSG-025 fieldErrorMessage に %j を渡すと、渡した表の MSG-099',
    code => {
      expect(fieldErrorMessage(en, code)).toBe('An unexpected error occurred');
      expect(fieldErrorMessage(ja, code)).toBe('予期しないエラーが発生しました');
    },
  );

  it.each([
    [
      'SUCCEEDED 9/1/1',
      status({ state: 'SUCCEEDED', total: 10, processed: 10, uploaded: 9, unknown: 1, failed: 1 }),
      ['Done. Sent 9 (1 unknown), failed 1', 'Photos that failed will be sent again next time'],
    ],
    [
      'SUCCEEDED 10/2/0',
      status({ state: 'SUCCEEDED', total: 10, processed: 10, uploaded: 10, unknown: 2, failed: 0 }),
      ['Done. Sent 10 (2 unknown), failed 0'],
    ],
    [
      'SUCCEEDED total 0',
      status({ state: 'SUCCEEDED', total: 0, uploaded: 0, unknown: 0, failed: 0 }),
      ['There were no unprocessed photos'],
    ],
    [
      'CANCELLED 3/1',
      status({ state: 'CANCELLED', uploaded: 3, failed: 1 }),
      ['Stopped. Sent 3, failed 1', 'Photos that failed will be sent again next time'],
    ],
    ['CANCELLED 3/0', status({ state: 'CANCELLED', uploaded: 3, failed: 0 }), ['Stopped. Sent 3, failed 0']],
    [
      'FAILED MODEL_INVALID',
      status({ state: 'FAILED', errorCode: 'MODEL_INVALID' }),
      ['Could not load the classification model. Please reinstall the app'],
    ],
    ['FAILED null', status({ state: 'FAILED', errorCode: null }), ['An unexpected error occurred']],
    ['QUEUED', status({ state: 'QUEUED' }), []],
    ['RUNNING', status({ state: 'RUNNING' }), []],
  ] as [string, BatchStatus, string[]][])('UT-MSG-026 runSummary(en, %s)', (_label, s, expected) => {
    expect(runSummary(en, s)).toEqual(expected);
  });

  it.each([
    ['SUCCEEDED 9/1/1', status({ state: 'SUCCEEDED', total: 10, uploaded: 9, unknown: 1, failed: 1 })],
    ['SUCCEEDED 10/2/0', status({ state: 'SUCCEEDED', total: 10, uploaded: 10, unknown: 2, failed: 0 })],
    ['SUCCEEDED total 0', status({ state: 'SUCCEEDED', total: 0, uploaded: 0, unknown: 0, failed: 0 })],
    ['CANCELLED 3/1', status({ state: 'CANCELLED', uploaded: 3, failed: 1 })],
    ['CANCELLED 3/0', status({ state: 'CANCELLED', uploaded: 3, failed: 0 })],
    ['FAILED MODEL_INVALID', status({ state: 'FAILED', errorCode: 'MODEL_INVALID' })],
    ['FAILED null', status({ state: 'FAILED', errorCode: null })],
    ['QUEUED', status({ state: 'QUEUED' })],
    ['RUNNING', status({ state: 'RUNNING' })],
  ])('UT-MSG-027 %s は en と ja で同じ構造', (_label, s) => {
    const english = runSummary(en, s);
    const japanese = runSummary(ja, s);
    expect(english).toHaveLength(japanese.length);
    if (english.length > 0) {
      expect(english).not.toEqual(japanese);
    }
    if (s.state === 'SUCCEEDED' && s.total > 0) {
      for (const line of [english[0], japanese[0]]) {
        for (const n of [s.uploaded, s.unknown, s.failed]) {
          expect(line).toContain(String(n));
        }
      }
    }
    if (s.state === 'CANCELLED') {
      for (const line of [english[0], japanese[0]]) {
        for (const n of [s.uploaded, s.failed]) {
          expect(line).toContain(String(n));
        }
      }
    }
  });

  it('UT-MSG-028 表を ja → en → ja と切り替えても、毎回その言語の文言になる', () => {
    expect(errorMessage(ja, 'MODEL_INVALID')).toBe('分類モデルを読み込めませんでした。アプリを再インストールしてください');
    expect(errorMessage(en, 'MODEL_INVALID')).toBe('Could not load the classification model. Please reinstall the app');
    expect(errorMessage(ja, 'MODEL_INVALID')).toBe('分類モデルを読み込めませんでした。アプリを再インストールしてください');
  });
});
