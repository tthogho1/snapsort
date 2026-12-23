/**
 * Batch flow: HomeScreen <-> useBatch <-> mocked TurboModule (start / cancel / getBatchStatus /
 * onBatchProgress), rendered through the real <App />.
 * Spec: docs/tests/integration/batch-flow.md (IT-BAT-001..016).
 */
import { act, render, screen, waitFor } from '@testing-library/react-native';
import { DeviceEventEmitter, PermissionsAndroid } from 'react-native';
import App from '../../src/App';
import { colors } from '../../src/components/theme';
import { ja as MSG } from '../../src/i18n';
import NativeSnapSort from '../../src/specs/NativeSnapSort';
import { isDisabled, press, setPlatform, settled } from '../../src/test/flowHelpers';
import {
  COMPLETE_SETTINGS,
  createNativeMock,
  deferred,
  emitProgress,
  resetNativeMock,
  status,
} from '../../src/test/mockSnapSort';
import type { BatchStatus, Settings } from '../../src/types';

jest.mock('../../src/specs/NativeSnapSort', () => ({
  __esModule: true,
  default: require('../../src/test/mockSnapSort').createNativeMock(),
}));

const native = NativeSnapSort as unknown as ReturnType<typeof createNativeMock>;
const POST_NOTIFICATIONS = 'android.permission.POST_NOTIFICATIONS';

beforeEach(() => {
  resetNativeMock(native);
  native.getSettings.mockResolvedValue(COMPLETE_SETTINGS);
});

afterEach(() => {
  jest.restoreAllMocks();
});

/** Renders the app on Home and waits until settings and the first batch status have been read. */
async function openHome() {
  await render(<App />);
  await screen.findByTestId('home-screen');
  await settled();
}

const emit = (s: BatchStatus) => act(async () => emitProgress(s));
const startEnabled = () => waitFor(() => expect(isDisabled('start-button')).toBe(false));
const progressText = () => screen.getByTestId('progress-text');
/** The progress bar is a plain View with role progressbar (no testID). */
const progressBar = () => {
  const bars = screen.container.queryAll(el => el.props.accessibilityRole === 'progressbar');
  expect(bars).toHaveLength(1);
  return bars[0];
};

describe('IT-BAT 一括処理フロー（初期表示・案内）', () => {
  it('IT-BAT-001 履歴がないとき、前回の結果なしで表示され、設定が完全なら開始できる', async () => {
    native.getBatchStatus.mockResolvedValue(null);
    await openHome();

    expect(screen.queryByTestId('last-run')).toBeNull();
    expect(screen.queryByText(/前回の結果/)).toBeNull();
    expect(screen.queryByTestId('progress-panel')).toBeNull();
    expect(screen.queryByTestId('setup-banner')).toBeNull();
    expect(isDisabled('start-button')).toBe(false);
    expect(screen.getByTestId('home-folder-name')).toHaveTextContent('photos');
  });

  it('IT-BAT-002 設定不足のとき MSG-001 の案内が出て開始できず、案内から設定画面へ移れる', async () => {
    const settings = deferred<Settings>();
    native.getSettings.mockReturnValue(settings.promise);
    await render(<App />);
    await screen.findByTestId('home-screen');

    // Still loading: no banner yet.
    expect(screen.queryByTestId('setup-banner')).toBeNull();
    expect(isDisabled('start-button')).toBe(true);

    await act(async () => settings.resolve({ ...COMPLETE_SETTINGS, bucket: null }));

    expect(await screen.findByTestId('setup-banner')).toBeOnTheScreen();
    expect(screen.getByText(MSG.MSG_001)).toBeOnTheScreen();
    expect(isDisabled('start-button')).toBe(true);
    await press('start-button');
    expect(native.startBatch).not.toHaveBeenCalled();

    await press('setup-banner-action');
    expect(await screen.findByTestId('settings-screen')).toBeOnTheScreen();
  });
});

describe('IT-BAT 一括処理フロー（開始）', () => {
  it('IT-BAT-003 開始で通知許可 → startBatch → getBatchStatus の順に呼ばれ、ボタンが「処理中です」になる', async () => {
    setPlatform('android', 34);
    const request = jest.spyOn(PermissionsAndroid, 'request').mockResolvedValue('granted');
    native.getBatchStatus
      .mockResolvedValueOnce(null)
      .mockResolvedValue(status({ state: 'QUEUED', total: 0 }));
    await openHome();
    await startEnabled();

    await press('start-button');

    await waitFor(() => expect(screen.getByTestId('progress-panel')).toBeOnTheScreen());
    expect(request).toHaveBeenCalledTimes(1);
    expect(request).toHaveBeenCalledWith(POST_NOTIFICATIONS);
    expect(native.startBatch).toHaveBeenCalledTimes(1);
    expect(native.getBatchStatus).toHaveBeenCalledTimes(2);
    const requestOrder = request.mock.invocationCallOrder[0];
    const startOrder = native.startBatch.mock.invocationCallOrder[0];
    const refetchOrder = native.getBatchStatus.mock.invocationCallOrder[1];
    expect(requestOrder).toBeLessThan(startOrder);
    expect(startOrder).toBeLessThan(refetchOrder);
    expect(screen.getByTestId('start-button')).toHaveTextContent('処理中です');
    expect(isDisabled('start-button')).toBe(true);
  });

  it.each([
    ['(a) 許可要求が denied', 'android', 33, 'denied', 1],
    ['(b) 許可要求が例外', 'android', 33, 'throws', 1],
    ['(c) API 32（許可要求自体が呼ばれない）', 'android', 32, 'granted', 0],
  ] as const)('IT-BAT-004 通知許可なしでも開始される %s', async (_name, os, version, answer, requests) => {
    setPlatform(os, version);
    const request = jest.spyOn(PermissionsAndroid, 'request');
    if (answer === 'throws') {
      request.mockRejectedValue(new Error('boom'));
    } else {
      request.mockResolvedValue(answer);
    }
    await openHome();
    await startEnabled();

    await press('start-button');

    await waitFor(() => expect(native.startBatch).toHaveBeenCalledTimes(1));
    await settled();
    expect(request).toHaveBeenCalledTimes(requests);
    expect(screen.queryByTestId('toast')).toBeNull();
  });
});

describe('IT-BAT 一括処理フロー（進捗）', () => {
  it('IT-BAT-005 進捗イベントが、件数・進捗文言（MSG-003）・バーに反映される', async () => {
    native.getBatchStatus.mockResolvedValue(status({ state: 'RUNNING', total: 10, processed: 0 }));
    await openHome();
    expect(await screen.findByTestId('progress-panel')).toBeOnTheScreen();

    await emit(status({ total: 10, processed: 3, uploaded: 2, failed: 1, unknown: 1 }));
    expect(progressText()).toHaveTextContent('写真を分類しています（3 / 10）');
    expect(screen.getByTestId('count-uploaded')).toHaveTextContent('2');
    expect(screen.getByTestId('count-unknown')).toHaveTextContent('1');
    expect(screen.getByTestId('count-failed')).toHaveTextContent('1');
    const first = progressBar().props.accessibilityValue;
    expect(first.now / first.max).toBeCloseTo(0.3, 10);

    await emit(status({ total: 10, processed: 7, uploaded: 6, failed: 1, unknown: 2 }));
    expect(progressText()).toHaveTextContent('写真を分類しています（7 / 10）');
    expect(screen.getByTestId('count-uploaded')).toHaveTextContent('6');
    expect(screen.getByTestId('count-unknown')).toHaveTextContent('2');
    expect(screen.getByTestId('count-failed')).toHaveTextContent('1');
    const second = progressBar().props.accessibilityValue;
    expect(second.now / second.max).toBeCloseTo(0.7, 10);
    expect(screen.getByTestId('cancel-button')).toBeOnTheScreen();
  });

  it('IT-BAT-006 QUEUED のとき「開始しています…」が出て、RUNNING で進捗文言に切り替わる', async () => {
    native.getBatchStatus.mockResolvedValue(null);
    await openHome();

    await emit(status({ state: 'QUEUED', total: 0 }));
    expect(progressText()).toHaveTextContent('開始しています…');
    expect(screen.queryByText(/0 \/ 0/)).toBeNull();
    expect(progressBar().props.accessibilityValue.now).toBe(0);

    await emit(status({ state: 'RUNNING', total: 5, processed: 0 }));
    expect(progressText()).toHaveTextContent('写真を分類しています（0 / 5）');
  });

  it('IT-BAT-007 遅れて返った初回読込が、先に届いた進捗イベントを上書きしない', async () => {
    const initial = deferred<BatchStatus | null>();
    native.getBatchStatus.mockReturnValue(initial.promise);
    await render(<App />);
    await screen.findByTestId('home-screen');

    await emit(status({ total: 10, processed: 5, uploaded: 5 }));
    expect(progressText()).toHaveTextContent('写真を分類しています（5 / 10）');

    await act(async () => initial.resolve(status({ total: 10, processed: 1, uploaded: 1 })));

    expect(progressText()).toHaveTextContent('写真を分類しています（5 / 10）');
    expect(screen.getByTestId('count-uploaded')).toHaveTextContent('5');
  });

  it.each([
    ['(a) 同じ実行の古い取得結果は新しい進捗を巻き戻さない', 'run-1', 4, '写真を分類しています（4 / 10）'],
    ['(b) 別の実行の取得結果は置き換える', 'run-2', 0, '写真を分類しています（0 / 7）'],
  ] as const)('IT-BAT-008 開始直後の状態取得 %s', async (_name, refetchedRunId, refetchedProcessed, expectedText) => {
    const refetch = deferred<BatchStatus | null>();
    native.getBatchStatus.mockResolvedValueOnce(null).mockReturnValueOnce(refetch.promise);
    await openHome();
    await startEnabled();

    // Not awaited: the handler stays pending until the deferred is resolved.
    const pressing = press('start-button');
    await waitFor(() => expect(native.getBatchStatus).toHaveBeenCalledTimes(2));
    await emit(status({ runId: 'run-1', total: 10, processed: 4, uploaded: 4 }));
    expect(progressText()).toHaveTextContent('写真を分類しています（4 / 10）');

    await act(async () =>
      refetch.resolve(
        refetchedRunId === 'run-1'
          ? status({ runId: 'run-1', total: 10, processed: 1, uploaded: 1 })
          : status({ runId: refetchedRunId, total: 7, processed: refetchedProcessed }),
      ),
    );
    await pressing;

    expect(progressText()).toHaveTextContent(expectedText);
  });
});

describe('IT-BAT 一括処理フロー（完了・中断・失敗）', () => {
  const START = '2026-12-06T10:15:30.123+09:00';

  it.each([
    ['failed 0', 0],
    ['failed 3', 3],
  ])('IT-BAT-009 完了で進捗が前回の結果に切り替わる（%s）', async (_name, failed) => {
    native.getBatchStatus.mockResolvedValue(status({ state: 'RUNNING', total: 12, processed: 3 }));
    await openHome();
    expect(await screen.findByTestId('progress-panel')).toBeOnTheScreen();

    await emit(
      status({
        state: 'SUCCEEDED',
        total: 7 + failed,
        processed: 7 + failed,
        uploaded: 7,
        unknown: 2,
        failed,
        startedAt: START,
        finishedAt: '2026-12-06T10:20:00.000+09:00',
      }),
    );

    expect(screen.getByText('前回の結果（12/06 10:15 開始）')).toBeOnTheScreen();
    expect(
      screen.getByText(`完了しました。送信 7 件（うち unknown 2 件）、失敗 ${failed} 件`),
    ).toBeOnTheScreen();
    if (failed > 0) {
      expect(screen.getByText(MSG.MSG_007)).toBeOnTheScreen();
    } else {
      expect(screen.queryByText(MSG.MSG_007)).toBeNull();
    }
    expect(screen.queryByTestId('progress-panel')).toBeNull();
    expect(isDisabled('start-button')).toBe(false);
  });

  it('IT-BAT-010 対象 0 件で終了すると MSG-005 が出る', async () => {
    native.getBatchStatus.mockResolvedValue(status({ state: 'RUNNING', total: 0 }));
    await openHome();
    expect(await screen.findByTestId('progress-panel')).toBeOnTheScreen();

    await emit(status({ state: 'SUCCEEDED', total: 0, processed: 0, uploaded: 0, unknown: 0, failed: 0 }));

    expect(screen.getByText(MSG.MSG_005)).toBeOnTheScreen();
    expect(screen.queryByText(/完了しました/)).toBeNull();
  });

  it('IT-BAT-011 中断するとボタンが無効になり、CANCELLED が届くと結果が出て再開始できる', async () => {
    native.getBatchStatus.mockResolvedValue(
      status({ runId: 'run-1', state: 'RUNNING', total: 10, processed: 3, uploaded: 3 }),
    );
    await openHome();
    await screen.findByTestId('cancel-button');

    await press('cancel-button');
    await waitFor(() => expect(native.cancelBatch).toHaveBeenCalledTimes(1));
    await settled();
    expect(screen.getByTestId('cancel-button')).toHaveTextContent('中断しています…');
    expect(isDisabled('cancel-button')).toBe(true);
    await press('cancel-button');
    expect(native.cancelBatch).toHaveBeenCalledTimes(1);

    await emit(
      status({ runId: 'run-1', state: 'CANCELLED', total: 10, processed: 4, uploaded: 3, failed: 1 }),
    );
    expect(screen.getByText('中断しました。送信 3 件、失敗 1 件')).toBeOnTheScreen();
    expect(screen.getByText(MSG.MSG_007)).toBeOnTheScreen();
    expect(screen.queryByTestId('progress-panel')).toBeNull();
    expect(isDisabled('start-button')).toBe(false);

    // The next run (another run id) does not inherit the "cancelling" display.
    await emit(status({ runId: 'run-2', state: 'RUNNING', total: 5, processed: 0 }));
    expect(screen.getByTestId('cancel-button')).toHaveTextContent('中断');
    expect(screen.queryByText('中断しています…')).toBeNull();
    expect(isDisabled('cancel-button')).toBe(false);
  });

  it('IT-BAT-012 中断の呼び出しが失敗するとトーストが出て、中断を再度押せる', async () => {
    native.getBatchStatus.mockResolvedValue(status({ state: 'RUNNING', total: 10, processed: 2 }));
    native.cancelBatch.mockRejectedValueOnce({ code: 'E_UNEXPECTED' });
    await openHome();
    await screen.findByTestId('cancel-button');

    await press('cancel-button');

    expect(await screen.findByText(MSG.MSG_099)).toBeOnTheScreen();
    await waitFor(() => expect(isDisabled('cancel-button')).toBe(false));
    expect(screen.getByTestId('cancel-button')).toHaveTextContent('中断');
    expect(screen.queryByText('中断しています…')).toBeNull();
    expect(screen.getByTestId('progress-panel')).toBeOnTheScreen();
  });

  it.each([
    ['SETTINGS_INCOMPLETE', MSG.MSG_010],
    ['FOLDER_PERMISSION_LOST', MSG.MSG_011],
    ['MODEL_INVALID', MSG.MSG_012],
    ['E_UNEXPECTED', MSG.MSG_099],
    ['SOMETHING_UNKNOWN', MSG.MSG_099],
  ])('IT-BAT-013 全体失敗 %s が利用者向けの文言になる', async (errorCode, message) => {
    native.getBatchStatus.mockResolvedValue(status({ state: 'RUNNING', total: 0 }));
    await openHome();
    expect(await screen.findByTestId('progress-panel')).toBeOnTheScreen();

    await emit(status({ state: 'FAILED', total: 0, errorCode }));

    expect(screen.getByTestId('last-run')).toBeOnTheScreen();
    expect(screen.getByText(message)).toHaveStyle({ color: colors.error });
    expect(isDisabled('start-button')).toBe(false);
  });
});

describe('IT-BAT 一括処理フロー（復元・失敗・後始末）', () => {
  it('IT-BAT-014 (a) 画面を開き直すと前回の結果が復元される', async () => {
    native.getBatchStatus.mockResolvedValue(
      status({ state: 'CANCELLED', total: 5, processed: 3, uploaded: 2, failed: 1 }),
    );
    await openHome();

    expect(await screen.findByText('中断しました。送信 2 件、失敗 1 件')).toBeOnTheScreen();
    expect(screen.queryByTestId('progress-panel')).toBeNull();
  });

  it('IT-BAT-014 (b) 画面を開き直すと実行中の進捗が復元され、以降のイベントで更新される', async () => {
    native.getBatchStatus.mockResolvedValue(status({ state: 'RUNNING', total: 9, processed: 4, uploaded: 4 }));
    await openHome();

    expect(await screen.findByTestId('progress-panel')).toBeOnTheScreen();
    expect(progressText()).toHaveTextContent('写真を分類しています（4 / 9）');
    expect(screen.getByTestId('start-button')).toHaveTextContent('処理中です');
    expect(isDisabled('start-button')).toBe(true);

    await emit(status({ total: 9, processed: 6, uploaded: 6 }));
    expect(progressText()).toHaveTextContent('写真を分類しています（6 / 9）');
  });

  it('IT-BAT-015 開始の失敗がトーストになり、開始中の二重押下で startBatch は 1 回だけ呼ばれる', async () => {
    const start = deferred<string>();
    native.startBatch.mockReturnValueOnce(start.promise);
    await openHome();
    await startEnabled();

    // Not awaited: the handler stays pending until the deferred settles.
    const pressing = press('start-button');
    await waitFor(() => expect(native.startBatch).toHaveBeenCalledTimes(1));
    expect(await screen.findByText('開始しています…')).toBeOnTheScreen();
    expect(isDisabled('start-button')).toBe(true);
    await press('start-button');
    expect(native.startBatch).toHaveBeenCalledTimes(1);

    await act(async () => start.reject({ code: 'E_UNEXPECTED' }));
    await pressing;

    expect(await screen.findByText(MSG.MSG_099)).toBeOnTheScreen();
    await startEnabled();
    expect(screen.getByTestId('start-button')).toHaveTextContent('処理を開始');
  });

  it('IT-BAT-016 アンマウント後にイベントや初回読込が届いても警告が出ず、購読が解除される', async () => {
    const consoleError = jest.spyOn(console, 'error').mockImplementation(() => {});
    const batch = deferred<BatchStatus | null>();
    const settings = deferred<Settings>();
    native.getBatchStatus.mockReturnValue(batch.promise);
    native.getSettings.mockReturnValue(settings.promise);
    const { unmount } = await render(<App />);
    await screen.findByTestId('home-screen');
    expect(DeviceEventEmitter.listenerCount('onBatchProgress')).toBe(1);

    await unmount();
    expect(DeviceEventEmitter.listenerCount('onBatchProgress')).toBe(0);

    await act(async () => {
      emitProgress(status({ processed: 2 }));
      batch.resolve(status({ processed: 1 }));
      settings.resolve(COMPLETE_SETTINGS);
    });

    expect(consoleError).not.toHaveBeenCalled();
  });
});
