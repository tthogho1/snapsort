/** LastRunSummary / formatTime. Spec: docs/tests/unit/last-run-summary.md */
import { render, screen } from '@testing-library/react-native';
import React from 'react';
import { LastRunSummary, formatTime } from '../src/components/LastRunSummary';
import { hasJapanese, inLanguage } from '../src/test/i18nContext';
import { status } from '../src/test/mockSnapSort';

const RETRY = '失敗した写真は、次回の処理で再送します';
const ERROR_BG = '#ffebe9';
const NORMAL_BG = '#ffffff';
const ERROR_TEXT = '#cf222e';

describe('formatTime', () => {
  it.each([
    ['2026-12-05T10:15:30.123+09:00', '12/05 10:15'],
    ['2026-12-05T10:15:30+09:00', '12/05 10:15'],
    ['2026-12-05T01:15:30Z', '12/05 01:15'],
    ['2026-12-05T10:15:30-05:00', '12/05 10:15'],
    ['2026-01-02T03:04:05.000+00:00', '01/02 03:04'],
  ])('UT-LRS-001 %s → %s', (iso, expected) => {
    expect(formatTime(iso)).toBe(expected);
  });

  it.each([
    ['2026-12-31T23:59:59+09:00', '12/31 23:59'],
    ['2027-01-01T00:00:00+09:00', '01/01 00:00'],
    ['2026-02-28T00:00:00Z', '02/28 00:00'],
  ])('UT-LRS-002 %s → %s', (iso, expected) => {
    expect(formatTime(iso)).toBe(expected);
  });

  it.each([[''], ['not a date'], ['2026-12-05'], ['2026-12-05 10:15:30'], ['12/05 10:15'], ['26-12-05T10:15']])(
    'UT-LRS-003 解釈できない %j はそのまま返す',
    input => {
      expect(formatTime(input)).toBe(input);
    },
  );
});

describe('LastRunSummary', () => {
  it('UT-LRS-004 成功した実行の結果を、開始時刻付きの見出しと完了メッセージで表示する', async () => {
    await render(
      <LastRunSummary
        status={status({ state: 'SUCCEEDED', total: 10, processed: 10, uploaded: 10, unknown: 2, failed: 0 })}
      />,
    );
    expect(screen.getByTestId('last-run')).toBeOnTheScreen();
    expect(screen.getByText('前回の結果（12/06 10:15 開始）')).toBeOnTheScreen();
    expect(screen.getByText('完了しました。送信 10 件（うち unknown 2 件）、失敗 0 件')).toBeOnTheScreen();
    expect(screen.queryByText(RETRY)).toBeNull();
  });

  it('UT-LRS-005 A: 成功＋失敗ありは再送の案内を追加で表示する', async () => {
    await render(
      <LastRunSummary status={status({ state: 'SUCCEEDED', uploaded: 9, unknown: 1, failed: 1 })} />,
    );
    expect(screen.getByText('完了しました。送信 9 件（うち unknown 1 件）、失敗 1 件')).toBeOnTheScreen();
    expect(screen.getByText(RETRY)).toBeOnTheScreen();
  });

  it('UT-LRS-005 B: 中断＋失敗ありは再送の案内を追加で表示する', async () => {
    await render(<LastRunSummary status={status({ state: 'CANCELLED', uploaded: 3, failed: 2 })} />);
    expect(screen.getByText('中断しました。送信 3 件、失敗 2 件')).toBeOnTheScreen();
    expect(screen.getByText(RETRY)).toBeOnTheScreen();
  });

  it('UT-LRS-006 対象の写真がなかった実行は MSG-005 だけを表示する', async () => {
    await render(<LastRunSummary status={status({ state: 'SUCCEEDED', total: 0, uploaded: 0, failed: 0 })} />);
    expect(screen.getByText('未処理の写真はありませんでした')).toBeOnTheScreen();
    expect(screen.queryByText(/完了しました/)).toBeNull();
    expect(screen.getByText(/前回の結果/)).toBeOnTheScreen();
  });

  it('UT-LRS-007 中断した実行は MSG-006 を表示する', async () => {
    await render(<LastRunSummary status={status({ state: 'CANCELLED', uploaded: 3, failed: 0, total: 10 })} />);
    expect(screen.getByText('中断しました。送信 3 件、失敗 0 件')).toBeOnTheScreen();
    expect(screen.queryByText(RETRY)).toBeNull();
  });

  it.each([
    ['SETTINGS_INCOMPLETE', '設定が不足しているため、処理できませんでした'],
    ['FOLDER_PERMISSION_LOST', '対象フォルダにアクセスできません。設定画面でフォルダを選び直してください'],
    ['MODEL_INVALID', '分類モデルを読み込めませんでした。アプリを再インストールしてください'],
    [null, '予期しないエラーが発生しました'],
  ])('UT-LRS-008 FAILED errorCode=%p はエラー用の見た目で文言を表示する', async (errorCode, text) => {
    await render(<LastRunSummary status={status({ state: 'FAILED', errorCode })} />);
    expect(screen.getByText(text)).toBeOnTheScreen();
    expect(screen.getByText(text)).toHaveStyle({ color: ERROR_TEXT });
    expect(screen.getByTestId('last-run')).toHaveStyle({ backgroundColor: ERROR_BG });
  });

  it.each([
    ['SUCCEEDED', '完了しました。送信 0 件（うち unknown 0 件）、失敗 0 件'],
    ['CANCELLED', '中断しました。送信 0 件、失敗 0 件'],
  ] as const)('UT-LRS-008 %s のときは通常の見た目', async (state, text) => {
    await render(<LastRunSummary status={status({ state })} />);
    expect(screen.getByTestId('last-run')).toHaveStyle({ backgroundColor: NORMAL_BG });
    expect(screen.getByText(text)).not.toHaveStyle({ color: ERROR_TEXT });
  });

  it.each([['QUEUED'], ['RUNNING']] as const)('UT-LRS-009 %s は何も表示しない', async state => {
    await render(<LastRunSummary status={status({ state })} />);
    expect(screen.queryByTestId('last-run')).toBeNull();
    expect(screen.queryByText(/前回の結果/)).toBeNull();
  });

  it.each([
    ['2026-12-06T23:30:00+09:00', '前回の結果（12/06 23:30 開始）'],
    ['2026-12-06T14:30:00Z', '前回の結果（12/06 14:30 開始）'],
  ])('UT-LRS-010 startedAt=%s の見出しは %s', async (startedAt, heading) => {
    await render(<LastRunSummary status={status({ state: 'SUCCEEDED', startedAt })} />);
    expect(screen.getByText(heading)).toBeOnTheScreen();
  });

  it('UT-LRS-011 同じ文言の行があっても React の警告が出ない', async () => {
    const consoleError = jest.spyOn(console, 'error').mockImplementation(() => {});
    try {
      await render(<LastRunSummary status={status({ state: 'SUCCEEDED', uploaded: 9, unknown: 1, failed: 1 })} />);
      await render(<LastRunSummary status={status({ state: 'CANCELLED', uploaded: 3, failed: 2 })} />);
      expect(consoleError).not.toHaveBeenCalled();
    } finally {
      consoleError.mockRestore();
    }
  });
});

describe('LastRunSummary (UI language, O-06)', () => {
  const STARTED = '2026-12-05T10:15:30.123+09:00';
  const A = status({
    state: 'SUCCEEDED',
    total: 10,
    processed: 10,
    uploaded: 9,
    unknown: 1,
    failed: 1,
    startedAt: STARTED,
  });
  const noJapanese = () => expect(hasJapanese(JSON.stringify(screen.toJSON()))).toBe(false);

  it('UT-LRS-012 A: 成功＋失敗ありの英語の見出しと行', async () => {
    await render(inLanguage('en', <LastRunSummary status={A} />));
    expect(screen.getByText('Last run (started 12/05 10:15)')).toBeOnTheScreen();
    expect(screen.getByText('Done. Sent 9 (1 unknown), failed 1')).toBeOnTheScreen();
    expect(screen.getByText('Photos that failed will be sent again next time')).toBeOnTheScreen();
    noJapanese();
  });

  it('UT-LRS-012 B: 対象なしの成功は英語の MSG-005', async () => {
    await render(
      inLanguage('en', <LastRunSummary status={status({ state: 'SUCCEEDED', total: 0, startedAt: STARTED })} />),
    );
    expect(screen.getByText('There were no unprocessed photos')).toBeOnTheScreen();
    noJapanese();
  });

  it('UT-LRS-012 C: 中断は英語の MSG-006', async () => {
    await render(
      inLanguage(
        'en',
        <LastRunSummary status={status({ state: 'CANCELLED', uploaded: 3, failed: 0, startedAt: STARTED })} />,
      ),
    );
    expect(screen.getByText('Stopped. Sent 3, failed 0')).toBeOnTheScreen();
    noJapanese();
  });

  it('UT-LRS-012 D: FAILED は英語のエラー文言とエラー用の見た目', async () => {
    await render(
      inLanguage(
        'en',
        <LastRunSummary status={status({ state: 'FAILED', errorCode: 'SETTINGS_INCOMPLETE', startedAt: STARTED })} />,
      ),
    );
    const text = 'Could not run because some settings are missing';
    expect(screen.getByText(text)).toBeOnTheScreen();
    expect(screen.getByText(text)).toHaveStyle({ color: ERROR_TEXT });
    expect(screen.getByTestId('last-run')).toHaveStyle({ backgroundColor: ERROR_BG });
    noJapanese();
  });

  it('UT-LRS-012 E: RUNNING は何も表示しない', async () => {
    await render(inLanguage('en', <LastRunSummary status={status({ state: 'RUNNING', startedAt: STARTED })} />));
    expect(screen.queryByTestId('last-run')).toBeNull();
  });

  it('UT-LRS-012 F: 文脈を ja から en に変えると、再マウントなしで英語になる', async () => {
    const { rerender } = await render(inLanguage('ja', <LastRunSummary status={A} />));
    expect(screen.getByText('前回の結果（12/05 10:15 開始）')).toBeOnTheScreen();
    expect(screen.getByText(/完了しました/)).toBeOnTheScreen();
    expect(screen.getByText(RETRY)).toBeOnTheScreen();

    await rerender(inLanguage('en', <LastRunSummary status={A} />));
    expect(screen.getByText('Last run (started 12/05 10:15)')).toBeOnTheScreen();
    expect(screen.getByText('Done. Sent 9 (1 unknown), failed 1')).toBeOnTheScreen();
    expect(screen.getByText('Photos that failed will be sent again next time')).toBeOnTheScreen();
    expect(screen.queryByText(/完了しました/)).toBeNull();
  });
});
