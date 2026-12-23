/**
 * Settings flow: SettingsScreen / HomeScreen <-> useSettings / useBatch <-> mocked TurboModule,
 * rendered through the real <App />. Spec: docs/tests/integration/settings-flow.md (IT-SET-001..024).
 */
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react-native';
import App from '../../src/App';
import { colors } from '../../src/components/theme';
import { ja as MSG } from '../../src/i18n';
import NativeSnapSort from '../../src/specs/NativeSnapSort';
import { asMock, goToTab, isDisabled, press, settled } from '../../src/test/flowHelpers';
import {
  COMPLETE_SETTINGS,
  EMPTY_SETTINGS,
  createNativeMock,
  deferred,
  emitProgress,
  resetNativeMock,
  status,
} from '../../src/test/mockSnapSort';
import type { Settings } from '../../src/types';

jest.mock('../../src/specs/NativeSnapSort', () => ({
  __esModule: true,
  default: require('../../src/test/mockSnapSort').createNativeMock(),
}));

// The native slider is replaced by a plain host view that receives the same props.
jest.mock('@react-native-community/slider', () => {
  const { View } = require('react-native');
  const { createElement } = require('react');
  return { __esModule: true, default: (props: object) => createElement(View, props) };
});

const native = NativeSnapSort as unknown as ReturnType<typeof createNativeMock>;

const SAVED: Settings = {
  targetFolderUri: 'content://test/tree/primary%3ATest',
  targetFolderName: 'Test',
  awsRegion: 'ap-northeast-1',
  bucket: 'snapsort-test',
  basePrefix: 'snapsort',
  identityPoolId: 'ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef',
  confidenceThreshold: 0.55,
};

const NOTE_SAVED_ONLY = '接続テストは、保存した設定で行います';

beforeEach(() => {
  resetNativeMock(native);
});

afterEach(() => {
  jest.restoreAllMocks();
});

async function openSettings() {
  await render(<App />);
  await goToTab('settings');
  await screen.findByTestId('settings-screen');
  await settled();
}

const value = (testID: string) => screen.getByTestId(testID).props.value;
const edit = (testID: string, text: string) => fireEvent.changeText(screen.getByTestId(testID), text);
const slide = (v: number) => fireEvent(screen.getByTestId('threshold-slider'), 'valueChange', v);
const saveErrors = (...errors: { field: string; code: string }[]) => ({ ok: false, errors });
const waitEnabled = (testID: string) => waitFor(() => expect(isDisabled(testID)).toBe(false));

/** A fake native side that keeps the saved settings: save merges the input, getSettings returns it. */
function statefulNative(initial: Settings) {
  const state = { current: initial };
  native.getSettings.mockImplementation(async () => state.current);
  asMock(native.saveSettings).mockImplementation(async (input: Partial<Settings>) => {
    state.current = { ...state.current, ...input };
    return { ok: true, errors: [] };
  });
  return state;
}

describe('IT-SET 設定フロー（表示・読込）', () => {
  it('IT-SET-001 保存済みの設定が入力欄・フォルダ名・しきい値に表示される', async () => {
    native.getSettings.mockResolvedValue(SAVED);
    await openSettings();

    await waitFor(() => expect(screen.getByTestId('folder-name')).toHaveTextContent('Test'));
    expect(value('input-region')).toBe('ap-northeast-1');
    expect(value('input-bucket')).toBe('snapsort-test');
    expect(value('input-prefix')).toBe('snapsort');
    expect(value('input-pool')).toBe(SAVED.identityPoolId);
    expect(screen.getByTestId('threshold-value')).toHaveTextContent('0.55');
    expect(screen.getByTestId('threshold-slider')).toHaveProp('value', 0.55);
    expect(isDisabled('save-button')).toBe(false);
    expect(isDisabled('test-button')).toBe(false);
    expect(screen.queryByText(NOTE_SAVED_ONLY)).toBeNull();
  });

  it('IT-SET-002 未設定のとき空欄・「未設定」・既定しきい値 0.50 が表示される', async () => {
    native.getSettings.mockResolvedValue(EMPTY_SETTINGS);
    await openSettings();

    expect(screen.getByTestId('folder-name')).toHaveTextContent('未設定');
    for (const id of ['input-region', 'input-bucket', 'input-prefix', 'input-pool']) {
      expect(value(id)).toBe('');
    }
    expect(screen.getByTestId('threshold-value')).toHaveTextContent('0.50');
    expect(isDisabled('test-button')).toBe(true);
    expect(screen.getByText(NOTE_SAVED_ONLY)).toBeOnTheScreen();
  });
});

describe('IT-SET 設定フロー（入力エラーの伝播）', () => {
  it('IT-SET-003 全項目が空のとき、各項目の下に MSG-040 とフォルダ欄に MSG-047 が出る', async () => {
    asMock(native.saveSettings).mockResolvedValueOnce(
      saveErrors(
        { field: 'awsRegion', code: 'V_REQUIRED' },
        { field: 'bucket', code: 'V_REQUIRED' },
        { field: 'basePrefix', code: 'V_REQUIRED' },
        { field: 'identityPoolId', code: 'V_REQUIRED' },
        { field: 'targetFolderUri', code: 'V_FOLDER_REQUIRED' },
      ),
    );
    await openSettings();
    const reloadsBefore = native.getSettings.mock.calls.length;

    await press('save-button');

    for (const id of ['input-region-error', 'input-bucket-error', 'input-prefix-error', 'input-pool-error']) {
      expect(await screen.findByTestId(id)).toHaveTextContent(MSG.MSG_040);
    }
    expect(screen.getByTestId('folder-error')).toHaveTextContent(MSG.MSG_047);
    expect(screen.queryByText(MSG.MSG_030)).toBeNull();
    expect(native.getSettings).toHaveBeenCalledTimes(reloadsBefore);
  });

  it('IT-SET-004 形式エラーが MSG-041〜044、リージョン不一致が MSG-045 だけとして出る', async () => {
    asMock(native.saveSettings)
      .mockResolvedValueOnce(
        saveErrors(
          { field: 'awsRegion', code: 'V_REGION_FORMAT' },
          { field: 'bucket', code: 'V_BUCKET_FORMAT' },
          { field: 'basePrefix', code: 'V_PREFIX_FORMAT' },
          { field: 'identityPoolId', code: 'V_POOL_FORMAT' },
        ),
      )
      .mockResolvedValueOnce(saveErrors({ field: 'identityPoolId', code: 'V_POOL_REGION_MISMATCH' }));
    await openSettings();

    await press('save-button');
    expect(await screen.findByTestId('input-region-error')).toHaveTextContent(MSG.MSG_041);
    expect(screen.getByTestId('input-bucket-error')).toHaveTextContent(MSG.MSG_042);
    expect(screen.getByTestId('input-prefix-error')).toHaveTextContent(MSG.MSG_043);
    expect(screen.getByTestId('input-pool-error')).toHaveTextContent(MSG.MSG_044);

    await waitEnabled('save-button');
    await press('save-button');
    await waitFor(() => expect(screen.getByTestId('input-pool-error')).toHaveTextContent(MSG.MSG_045));
    expect(screen.queryByTestId('input-region-error')).toBeNull();
    expect(screen.queryByTestId('input-bucket-error')).toBeNull();
    expect(screen.queryByTestId('input-prefix-error')).toBeNull();
  });

  it.each([
    ['V_REQUIRED', 'bucket', 'input-bucket-error', MSG.MSG_040],
    ['V_FOLDER_REQUIRED', 'targetFolderUri', 'folder-error', MSG.MSG_047],
    ['V_REGION_FORMAT', 'awsRegion', 'input-region-error', MSG.MSG_041],
    ['V_BUCKET_FORMAT', 'bucket', 'input-bucket-error', MSG.MSG_042],
    ['V_PREFIX_FORMAT', 'basePrefix', 'input-prefix-error', MSG.MSG_043],
    ['V_POOL_FORMAT', 'identityPoolId', 'input-pool-error', MSG.MSG_044],
    ['V_POOL_REGION_MISMATCH', 'identityPoolId', 'input-pool-error', MSG.MSG_045],
    ['V_THRESHOLD_RANGE', 'confidenceThreshold', 'threshold-error', MSG.MSG_046],
    ['V_X', 'bucket', 'input-bucket-error', MSG.MSG_099],
  ])('IT-SET-005 検証コード %s は該当項目の下に %s の文言で出る', async (code, field, errorId, message) => {
    asMock(native.saveSettings).mockResolvedValueOnce(saveErrors({ field, code }));
    await openSettings();

    await press('save-button');

    expect(await screen.findByTestId(errorId)).toHaveTextContent(message);
  });

  it('IT-SET-006 スライダーは 0.10〜0.95・0.05 刻みで、範囲外応答は MSG-046 としきい値の下に出る', async () => {
    native.getSettings.mockResolvedValue(SAVED);
    await openSettings();
    const slider = screen.getByTestId('threshold-slider');
    expect(slider).toHaveProp('minimumValue', 0.1);
    expect(slider).toHaveProp('maximumValue', 0.95);
    expect(slider).toHaveProp('step', 0.05);

    await slide(0.1);
    await press('save-button');
    await waitFor(() => expect(native.saveSettings).toHaveBeenCalledTimes(1));
    expect(asMock(native.saveSettings).mock.calls[0][0].confidenceThreshold).toBe(0.1);

    await waitEnabled('save-button');
    await slide(0.95);
    await press('save-button');
    await waitFor(() => expect(native.saveSettings).toHaveBeenCalledTimes(2));
    expect(asMock(native.saveSettings).mock.calls[1][0].confidenceThreshold).toBe(0.95);

    await waitEnabled('save-button');
    asMock(native.saveSettings).mockResolvedValueOnce(
      saveErrors({ field: 'confidenceThreshold', code: 'V_THRESHOLD_RANGE' }),
    );
    await press('save-button');
    expect(await screen.findByTestId('threshold-error')).toHaveTextContent(MSG.MSG_046);
  });

  it('IT-SET-007 フォルダ未設定が MSG-047 としてフォルダ欄に出て、フォルダ選択成功で消える', async () => {
    asMock(native.saveSettings).mockResolvedValueOnce(
      saveErrors({ field: 'targetFolderUri', code: 'V_FOLDER_REQUIRED' }),
    );
    native.pickTargetFolder.mockResolvedValue({ uri: 'content://test/tree/A', name: 'A' });
    await openSettings();

    await press('save-button');
    expect(await screen.findByTestId('folder-error')).toHaveTextContent(MSG.MSG_047);

    await waitEnabled('pick-folder-button');
    await press('pick-folder-button');
    await waitFor(() => expect(screen.queryByTestId('folder-error')).toBeNull());
    expect(native.pickTargetFolder).toHaveBeenCalledTimes(1);
  });

  it('IT-SET-008 項目を編集すると、その項目のエラーだけが消える', async () => {
    asMock(native.saveSettings).mockResolvedValueOnce(
      saveErrors(
        { field: 'awsRegion', code: 'V_REQUIRED' },
        { field: 'bucket', code: 'V_REQUIRED' },
        { field: 'basePrefix', code: 'V_REQUIRED' },
        { field: 'identityPoolId', code: 'V_REQUIRED' },
        { field: 'targetFolderUri', code: 'V_FOLDER_REQUIRED' },
      ),
    );
    await openSettings();
    await press('save-button');
    await screen.findByTestId('input-bucket-error');

    await edit('input-bucket', 'b');

    expect(screen.queryByTestId('input-bucket-error')).toBeNull();
    expect(screen.getByTestId('input-region-error')).toBeOnTheScreen();
    expect(screen.getByTestId('input-prefix-error')).toBeOnTheScreen();
    expect(screen.getByTestId('input-pool-error')).toBeOnTheScreen();
    expect(screen.getByTestId('folder-error')).toBeOnTheScreen();
  });
});

describe('IT-SET 設定フロー（保存）', () => {
  it('IT-SET-009 保存成功で MSG-030、再読込、接続テストの有効化が起きる', async () => {
    statefulNative(SAVED);
    await openSettings();
    await waitFor(() => expect(value('input-bucket')).toBe('snapsort-test'));

    await edit('input-bucket', 'new-bucket');
    expect(isDisabled('test-button')).toBe(true);
    expect(screen.getByText(NOTE_SAVED_ONLY)).toBeOnTheScreen();
    const reloadsBefore = native.getSettings.mock.calls.length;

    await press('save-button');

    expect(await screen.findByText(MSG.MSG_030)).toBeOnTheScreen();
    expect(native.getSettings.mock.calls.length).toBeGreaterThan(reloadsBefore);
    await waitFor(() => expect(isDisabled('test-button')).toBe(false));
    expect(value('input-bucket')).toBe('new-bucket');
    expect(screen.queryByText(NOTE_SAVED_ONLY)).toBeNull();
  });

  it('IT-SET-010 保存はフォームの値を 5 項目だけ、加工せず（空白もしきい値の数値も）送る', async () => {
    native.getSettings.mockResolvedValue(EMPTY_SETTINGS);
    await openSettings();

    await edit('input-region', '  ap-northeast-1  ');
    await edit('input-bucket', '  snapsort-test  ');
    await edit('input-prefix', 'snapsort/ ');
    await edit('input-pool', ' ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef ');
    await slide(0.65);
    await press('save-button');

    await waitFor(() => expect(native.saveSettings).toHaveBeenCalledTimes(1));
    const arg = asMock(native.saveSettings).mock.calls[0][0];
    expect(arg).toEqual({
      awsRegion: '  ap-northeast-1  ',
      bucket: '  snapsort-test  ',
      basePrefix: 'snapsort/ ',
      identityPoolId: ' ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef ',
      confidenceThreshold: 0.65,
    });
    expect(typeof arg.confidenceThreshold).toBe('number');
    expect(Object.keys(arg).sort()).toEqual(
      ['awsRegion', 'basePrefix', 'bucket', 'confidenceThreshold', 'identityPoolId'],
    );
  });

  it('IT-SET-011 保存中は保存・接続テスト・フォルダ選択が無効で、saveSettings は 1 回だけ呼ばれる', async () => {
    native.getSettings.mockResolvedValue(SAVED);
    const d = deferred<{ ok: boolean; errors: { field: string; code: string }[] }>();
    asMock(native.saveSettings).mockReturnValueOnce(d.promise);
    await openSettings();
    await waitEnabled('test-button');

    // Not awaited: the handler stays pending until the deferred is resolved.
    const pressing = press('save-button');
    expect(await screen.findByText('保存しています…')).toBeOnTheScreen();
    await press('save-button');
    await press('test-button');
    await press('pick-folder-button');

    expect(native.saveSettings).toHaveBeenCalledTimes(1);
    expect(native.testConnection).not.toHaveBeenCalled();
    expect(native.pickTargetFolder).not.toHaveBeenCalled();
    expect(isDisabled('save-button')).toBe(true);
    expect(isDisabled('test-button')).toBe(true);
    expect(isDisabled('pick-folder-button')).toBe(true);

    await act(async () => d.resolve({ ok: true, errors: [] }));
    await pressing;

    await waitEnabled('save-button');
    expect(screen.getByTestId('save-button')).toHaveTextContent('保存');
    expect(screen.queryByText('保存しています…')).toBeNull();
    await waitEnabled('test-button');
    expect(isDisabled('pick-folder-button')).toBe(false);
  });

  it('IT-SET-012 一括処理中は保存・フォルダ選択が無効で MSG-031 が出て、終了イベントで戻る', async () => {
    native.getSettings.mockResolvedValue(SAVED);
    native.getBatchStatus.mockResolvedValue(status({ state: 'RUNNING' }));
    await openSettings();

    expect(await screen.findByTestId('save-blocked')).toHaveTextContent(MSG.MSG_031);
    expect(isDisabled('save-button')).toBe(true);
    expect(isDisabled('pick-folder-button')).toBe(true);
    await press('save-button');
    await press('pick-folder-button');
    expect(native.saveSettings).not.toHaveBeenCalled();
    expect(native.pickTargetFolder).not.toHaveBeenCalled();

    await act(async () => emitProgress(status({ state: 'SUCCEEDED', processed: 10, uploaded: 10 })));

    expect(screen.queryByTestId('save-blocked')).toBeNull();
    expect(isDisabled('save-button')).toBe(false);
    expect(isDisabled('pick-folder-button')).toBe(false);
  });

  it('IT-SET-013 保存が E_BATCH_RUNNING で拒否されると MSG-031 が出て、入力は残る', async () => {
    native.getSettings.mockResolvedValue(SAVED);
    asMock(native.saveSettings).mockRejectedValueOnce({ code: 'E_BATCH_RUNNING' });
    await openSettings();
    await waitFor(() => expect(value('input-bucket')).toBe('snapsort-test'));
    await edit('input-bucket', 'edited-bucket');

    await press('save-button');

    expect(await screen.findByText(MSG.MSG_031)).toBeOnTheScreen();
    expect(value('input-bucket')).toBe('edited-bucket');
    expect(screen.queryByText(MSG.MSG_030)).toBeNull();
    await waitEnabled('save-button');
  });

  it('IT-SET-014 保存が想定外の理由で拒否されると MSG-099 が出て、入力は残り、再度保存できる', async () => {
    native.getSettings.mockResolvedValue(SAVED);
    asMock(native.saveSettings).mockRejectedValueOnce(new Error('x'));
    await openSettings();
    await waitFor(() => expect(value('input-bucket')).toBe('snapsort-test'));
    await edit('input-bucket', 'edited-bucket');

    await press('save-button');

    expect(await screen.findByText(MSG.MSG_099)).toBeOnTheScreen();
    expect(value('input-bucket')).toBe('edited-bucket');
    await waitEnabled('save-button');
    await press('save-button');
    await waitFor(() => expect(native.saveSettings).toHaveBeenCalledTimes(2));
    expect(await screen.findByText(MSG.MSG_030)).toBeOnTheScreen();
  });
});

describe('IT-SET 設定フロー（フォルダ選択）', () => {
  it('IT-SET-015 フォルダ選択をキャンセル（null）しても何も変わらない', async () => {
    native.getSettings.mockResolvedValue(SAVED);
    native.pickTargetFolder.mockResolvedValue(null);
    await openSettings();
    await waitFor(() => expect(screen.getByTestId('folder-name')).toHaveTextContent('Test'));
    const reloadsBefore = native.getSettings.mock.calls.length;

    await press('pick-folder-button');
    await waitFor(() => expect(native.pickTargetFolder).toHaveBeenCalledTimes(1));
    await waitEnabled('pick-folder-button');

    expect(screen.getByTestId('folder-name')).toHaveTextContent('Test');
    expect(native.getSettings).toHaveBeenCalledTimes(reloadsBefore);
    expect(screen.queryByTestId('toast')).toBeNull();
    expect(screen.queryByTestId('folder-error')).toBeNull();
  });

  it('IT-SET-016 フォルダ選択に成功すると再読込され、新しいフォルダ名が表示される（未保存の入力は残る）', async () => {
    const state = statefulNative(SAVED);
    const pick = deferred<{ uri: string; name: string }>();
    native.pickTargetFolder.mockReturnValueOnce(pick.promise);
    await openSettings();
    await waitFor(() => expect(screen.getByTestId('folder-name')).toHaveTextContent('Test'));
    await edit('input-bucket', 'unsaved-bucket');

    // Not awaited: the handler stays pending until the deferred is resolved.
    const pressing = press('pick-folder-button');
    expect(await screen.findByText('選択しています…')).toBeOnTheScreen();
    state.current = { ...state.current, targetFolderUri: 'content://test/tree/Photos', targetFolderName: 'Photos' };
    await act(async () => pick.resolve({ uri: 'content://test/tree/Photos', name: 'Photos' }));
    await pressing;

    await waitFor(() => expect(screen.getByTestId('folder-name')).toHaveTextContent('Photos'));
    expect(value('input-bucket')).toBe('unsaved-bucket');
    await waitEnabled('pick-folder-button');
  });

  it('IT-SET-017 処理中のフォルダ選択が E_BATCH_RUNNING で拒否されると MSG-031 が出る', async () => {
    native.getSettings.mockResolvedValue(SAVED);
    native.pickTargetFolder.mockRejectedValueOnce({ code: 'E_BATCH_RUNNING' });
    await openSettings();
    await waitFor(() => expect(screen.getByTestId('folder-name')).toHaveTextContent('Test'));

    await press('pick-folder-button');

    expect(await screen.findByText(MSG.MSG_031)).toBeOnTheScreen();
    expect(screen.getByTestId('folder-name')).toHaveTextContent('Test');
    await waitEnabled('pick-folder-button');
  });

  it('IT-SET-018 フォルダ選択の失敗（E_PICK_FAILED / E_NO_ACTIVITY）が MSG-034 になる', async () => {
    native.getSettings.mockResolvedValue(SAVED);
    native.pickTargetFolder
      .mockRejectedValueOnce({ code: 'E_PICK_FAILED' })
      .mockRejectedValueOnce({ code: 'E_NO_ACTIVITY' });
    await openSettings();
    await waitFor(() => expect(screen.getByTestId('folder-name')).toHaveTextContent('Test'));

    await press('pick-folder-button');
    expect(await screen.findByText(MSG.MSG_034)).toBeOnTheScreen();
    expect(screen.getByTestId('folder-name')).toHaveTextContent('Test');
    await waitEnabled('pick-folder-button');

    await press('pick-folder-button');
    await waitFor(() => expect(native.pickTargetFolder).toHaveBeenCalledTimes(2));
    await waitEnabled('pick-folder-button');
    expect(screen.getByText(MSG.MSG_034)).toBeOnTheScreen();
    expect(screen.getByTestId('folder-name')).toHaveTextContent('Test');
  });
});

describe('IT-SET 設定フロー（接続テスト）', () => {
  it('IT-SET-019 接続テスト成功で MSG-032 が出る', async () => {
    native.getSettings.mockResolvedValue(SAVED);
    const d = deferred<{ ok: boolean; errorCode: string | null }>();
    native.testConnection.mockReturnValueOnce(d.promise);
    await openSettings();
    await waitEnabled('test-button');

    // Not awaited: the handler stays pending until the deferred is resolved.
    const pressing = press('test-button');
    expect(await screen.findByText('確認しています…')).toBeOnTheScreen();
    await act(async () => d.resolve({ ok: true, errorCode: null }));
    await pressing;

    expect(await screen.findByText(MSG.MSG_032)).toBeOnTheScreen();
    expect(native.testConnection).toHaveBeenCalledTimes(1);
  });

  it('IT-SET-020 接続テストの失敗は ok=false・CREDENTIALS_ERROR の reject が MSG-033、その他は MSG-099', async () => {
    native.getSettings.mockResolvedValue(SAVED);
    native.testConnection
      .mockResolvedValueOnce({ ok: false, errorCode: 'CREDENTIALS_ERROR' })
      .mockRejectedValueOnce({ code: 'CREDENTIALS_ERROR' })
      .mockRejectedValueOnce(new Error('x'));
    await openSettings();
    await waitEnabled('test-button');

    // (a) ok=false
    await press('test-button');
    const a = await screen.findByText(MSG.MSG_033);
    expect(a).toHaveStyle({ color: colors.error });
    await waitEnabled('test-button');

    // (b) reject CREDENTIALS_ERROR
    await press('test-button');
    await waitFor(() => expect(native.testConnection).toHaveBeenCalledTimes(2));
    await waitEnabled('test-button');
    expect(screen.getByText(MSG.MSG_033)).toBeOnTheScreen();

    // (c) any other rejection
    await press('test-button');
    expect(await screen.findByText(MSG.MSG_099)).toBeOnTheScreen();
    await waitEnabled('test-button');
    expect(native.testConnection).toHaveBeenCalledTimes(3);
  });

  it('IT-SET-021 接続テストは保存済み設定で行われ、未保存の編集があると無効になる', async () => {
    statefulNative(SAVED);
    await openSettings();
    await waitFor(() => expect(value('input-region')).toBe('ap-northeast-1'));
    await waitEnabled('test-button');

    await edit('input-region', 'us-east-1');
    expect(isDisabled('test-button')).toBe(true);
    expect(screen.getByText(NOTE_SAVED_ONLY)).toBeOnTheScreen();

    await press('save-button');
    await waitEnabled('test-button');
    expect(native.saveSettings).toHaveBeenCalledTimes(1);

    await press('test-button');
    await waitFor(() => expect(native.testConnection).toHaveBeenCalledTimes(1));
    expect(native.testConnection).toHaveBeenCalledWith();
    expect(native.saveSettings).toHaveBeenCalledTimes(1);
  });
});

describe('IT-SET 設定フロー（タブ・ホームとの連携）', () => {
  it('IT-SET-022 未保存の編集がタブを切り替えても保たれ、保存後は再読込される', async () => {
    const state = statefulNative(SAVED);
    await openSettings();
    await waitFor(() => expect(value('input-bucket')).toBe('snapsort-test'));
    await edit('input-bucket', 'edited-bucket');

    // Home and back.
    const reloadsBefore = native.getSettings.mock.calls.length;
    await goToTab('home');
    await screen.findByTestId('home-screen');
    expect(screen.getByTestId('home-folder-name')).toHaveTextContent('Test');
    await goToTab('settings');
    await settled();
    expect(native.getSettings.mock.calls.length).toBeGreaterThan(reloadsBefore);
    expect(value('input-bucket')).toBe('edited-bucket');
    expect(isDisabled('test-button')).toBe(true);

    // Camera and back.
    await goToTab('camera');
    await screen.findByTestId('camera-screen');
    await goToTab('settings');
    await settled();
    expect(value('input-bucket')).toBe('edited-bucket');
    expect(isDisabled('test-button')).toBe(true);

    // Saving releases the edit state: the saved value is reloaded...
    await press('save-button');
    await waitEnabled('test-button');
    expect(value('input-bucket')).toBe('edited-bucket');
    expect(state.current.bucket).toBe('edited-bucket');

    // ...and later reloads overwrite the form again.
    state.current = { ...state.current, bucket: 'server-bucket' };
    await goToTab('home');
    await screen.findByTestId('home-screen');
    await goToTab('settings');
    await waitFor(() => expect(value('input-bucket')).toBe('server-bucket'));
  });

  it('IT-SET-023 設定画面で完全になると、ホームの案内が消えて開始できる', async () => {
    const incomplete: Settings = { ...COMPLETE_SETTINGS, targetFolderUri: null, targetFolderName: null };
    let current = incomplete;
    native.getSettings.mockImplementation(async () => current);
    native.pickTargetFolder.mockImplementation(async () => {
      current = COMPLETE_SETTINGS;
      return { uri: COMPLETE_SETTINGS.targetFolderUri as string, name: 'photos' };
    });
    await render(<App />);

    expect(await screen.findByText(MSG.MSG_001)).toBeOnTheScreen();
    expect(isDisabled('start-button')).toBe(true);

    await press('setup-banner-action');
    expect(await screen.findByTestId('settings-screen')).toBeOnTheScreen();

    await press('pick-folder-button');
    await waitFor(() => expect(screen.getByTestId('folder-name')).toHaveTextContent('photos'));

    await goToTab('home');
    await screen.findByTestId('home-screen');
    await waitFor(() => expect(screen.queryByText(MSG.MSG_001)).toBeNull());
    expect(isDisabled('start-button')).toBe(false);
    expect(screen.getByTestId('home-folder-name')).toHaveTextContent('photos');
  });

  it('IT-SET-024 設定の読込に失敗してもホームが壊れず、案内と開始ボタン無効が出る', async () => {
    const consoleError = jest.spyOn(console, 'error').mockImplementation(() => {});
    native.getSettings.mockRejectedValue({ code: 'E_UNEXPECTED' });
    await render(<App />);

    expect(await screen.findByText(MSG.MSG_001)).toBeOnTheScreen();
    expect(screen.getByTestId('home-folder-name')).toHaveTextContent('未設定');
    expect(isDisabled('start-button')).toBe(true);

    await goToTab('settings');
    expect(await screen.findByTestId('settings-screen')).toBeOnTheScreen();
    await settled();
    expect(screen.getByTestId('folder-name')).toHaveTextContent('未設定');
    for (const id of ['input-region', 'input-bucket', 'input-prefix', 'input-pool']) {
      expect(value(id)).toBe('');
    }
    expect(screen.getByTestId('threshold-value')).toHaveTextContent('0.50');
    expect(consoleError).not.toHaveBeenCalled();
  });
});
