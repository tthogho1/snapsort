/**
 * App screens with the TurboModule mocked (detailed-design 8: RN screens and hooks — setup
 * banner, button states, progress, summaries, input errors).
 */
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react-native';
import { PermissionsAndroid } from 'react-native';
import { pinAppState, restoreAppState } from '../src/test/appState';
import App from '../src/App';
import NativeSnapSort from '../src/specs/NativeSnapSort';
import { COMPLETE_SETTINGS, createNativeMock, emitProgress, status } from '../src/test/mockSnapSort';

jest.mock('../src/specs/NativeSnapSort', () => ({
  __esModule: true,
  default: require('../src/test/mockSnapSort').createNativeMock(),
}));

const native = NativeSnapSort as unknown as ReturnType<typeof createNativeMock>;
const defaults = createNativeMock();

const isDisabled = (testID: string) =>
  screen.getByTestId(testID).props.accessibilityState?.disabled === true;

beforeEach(() => {
  jest.clearAllMocks();
  // Reset per-test overrides to the default behaviour.
  for (const key of Object.keys(defaults) as (keyof typeof defaults)[]) {
    (native[key] as jest.Mock).mockImplementation(defaults[key].getMockImplementation());
  }
});

describe('Home', () => {
  it('opens on Home with the setup banner and start disabled when settings are missing', async () => {
    await render(<App />);
    expect(await screen.findByTestId('setup-banner')).toBeTruthy();
    expect(screen.getByText('対象フォルダと S3 の設定を行ってください')).toBeTruthy();
    expect(screen.getByTestId('home-folder-name')).toHaveTextContent('未設定');
    expect(isDisabled('start-button')).toBe(true);
  });

  it('the banner action opens Settings', async () => {
    await render(<App />);
    await fireEvent.press(await screen.findByTestId('setup-banner-action'));
    expect(await screen.findByTestId('settings-screen')).toBeTruthy();
  });

  it('with complete settings, start runs the batch and progress events update the panel', async () => {
    native.getSettings.mockResolvedValue(COMPLETE_SETTINGS);
    native.getBatchStatus.mockResolvedValueOnce(null).mockResolvedValue(status({ state: 'QUEUED', total: 0 }));
    await render(<App />);
    await waitFor(() => expect(isDisabled('start-button')).toBe(false));
    expect(screen.queryByTestId('setup-banner')).toBeNull();
    expect(screen.getByTestId('home-folder-name')).toHaveTextContent('photos');

    await fireEvent.press(screen.getByTestId('start-button'));
    expect(native.startBatch).toHaveBeenCalledTimes(1);
    expect(await screen.findByText('開始しています…')).toBeTruthy();

    await act(async () => emitProgress(status({ total: 10, processed: 3, uploaded: 2, failed: 1, unknown: 1 })));
    expect(screen.getByTestId('progress-text')).toHaveTextContent('写真を分類しています（3 / 10）');
    expect(screen.getByTestId('count-uploaded')).toHaveTextContent('2');
    expect(screen.getByTestId('count-unknown')).toHaveTextContent('1');
    expect(screen.getByTestId('count-failed')).toHaveTextContent('1');
    expect(isDisabled('start-button')).toBe(true);

    await act(async () =>
      emitProgress(status({ state: 'SUCCEEDED', total: 10, processed: 10, uploaded: 9, failed: 1, unknown: 1 })),
    );
    expect(screen.queryByTestId('progress-panel')).toBeNull();
    expect(screen.getByText('完了しました。送信 9 件（うち unknown 1 件）、失敗 1 件')).toBeTruthy();
    expect(screen.getByText('失敗した写真は、次回の処理で再送します')).toBeTruthy();
    expect(isDisabled('start-button')).toBe(false);
  });

  it('cancel calls cancelBatch and disables itself', async () => {
    native.getSettings.mockResolvedValue(COMPLETE_SETTINGS);
    native.getBatchStatus.mockResolvedValue(status({ processed: 1 }));
    await render(<App />);
    await fireEvent.press(await screen.findByTestId('cancel-button'));
    expect(native.cancelBatch).toHaveBeenCalledTimes(1);
    expect(isDisabled('cancel-button')).toBe(true);
  });

  it('shows why the last run failed', async () => {
    native.getSettings.mockResolvedValue(COMPLETE_SETTINGS);
    native.getBatchStatus.mockResolvedValue(status({ state: 'FAILED', errorCode: 'FOLDER_PERMISSION_LOST' }));
    await render(<App />);
    expect(
      await screen.findByText('対象フォルダにアクセスできません。設定画面でフォルダを選び直してください'),
    ).toBeTruthy();
  });

  it('a rejected start shows a toast', async () => {
    native.getSettings.mockResolvedValue(COMPLETE_SETTINGS);
    native.startBatch.mockRejectedValueOnce({ code: 'E_UNEXPECTED' });
    await render(<App />);
    await waitFor(() => expect(isDisabled('start-button')).toBe(false));
    await fireEvent.press(screen.getByTestId('start-button'));
    expect(await screen.findByText('予期しないエラーが発生しました')).toBeTruthy();
  });
});

describe('Settings', () => {
  const openSettings = async () => {
    await render(<App />);
    await fireEvent.press(await screen.findByTestId('tab-settings'));
    await screen.findByTestId('settings-screen');
  };

  it('fills the form with saved values and shows the model info', async () => {
    native.getSettings.mockResolvedValue(COMPLETE_SETTINGS);
    await openSettings();
    await waitFor(() => expect(screen.getByTestId('input-bucket').props.value).toBe('snapsort-photos'));
    expect(screen.getByTestId('folder-name')).toHaveTextContent('photos');
    expect(screen.getByTestId('threshold-value')).toHaveTextContent('0.50');
    expect(await screen.findByText('yolo26n-coco@1（80 クラス）')).toBeTruthy();
    expect(screen.getByText('ライセンス: AGPL-3.0')).toBeTruthy();
  });

  it('shows native field errors under each field', async () => {
    native.saveSettings.mockResolvedValueOnce({
      ok: false,
      errors: [
        { field: 'targetFolderUri', code: 'V_FOLDER_REQUIRED' },
        { field: 'awsRegion', code: 'V_REGION_FORMAT' },
        { field: 'identityPoolId', code: 'V_POOL_REGION_MISMATCH' },
      ],
    });
    await openSettings();
    await fireEvent.changeText(screen.getByTestId('input-region'), 'tokyo');
    await fireEvent.press(screen.getByTestId('save-button'));

    expect(native.saveSettings).toHaveBeenCalledWith(
      expect.objectContaining({ awsRegion: 'tokyo', confidenceThreshold: 0.5 }),
    );
    expect(await screen.findByTestId('input-region-error')).toHaveTextContent(
      'リージョンの形式が正しくありません（例: ap-northeast-1）',
    );
    expect(screen.getByTestId('folder-error')).toHaveTextContent('対象フォルダを選択してください');
    expect(screen.getByTestId('input-pool-error')).toHaveTextContent(
      'ID プールのリージョンが、AWS リージョンと一致しません',
    );
    expect(screen.queryByTestId('input-bucket-error')).toBeNull();
  });

  it('editing a field clears its error', async () => {
    native.saveSettings.mockResolvedValueOnce({ ok: false, errors: [{ field: 'bucket', code: 'V_REQUIRED' }] });
    await openSettings();
    await fireEvent.press(screen.getByTestId('save-button'));
    expect(await screen.findByTestId('input-bucket-error')).toBeTruthy();
    await fireEvent.changeText(screen.getByTestId('input-bucket'), 'b');
    expect(screen.queryByTestId('input-bucket-error')).toBeNull();
  });

  it('a successful save shows MSG-030', async () => {
    await openSettings();
    await fireEvent.press(screen.getByTestId('save-button'));
    expect(await screen.findByText('設定を保存しました')).toBeTruthy();
  });

  it('save is blocked while a batch runs', async () => {
    native.getSettings.mockResolvedValue(COMPLETE_SETTINGS);
    native.getBatchStatus.mockResolvedValue(status({ state: 'RUNNING' }));
    await openSettings();
    expect(await screen.findByTestId('save-blocked')).toHaveTextContent('処理中は設定を変更できません');
    expect(isDisabled('save-button')).toBe(true);
    // Changing folders would release the folder the batch is reading.
    expect(isDisabled('pick-folder-button')).toBe(true);
  });

  it('connection test uses saved settings and is disabled with unsaved edits', async () => {
    native.getSettings.mockResolvedValue(COMPLETE_SETTINGS);
    native.testConnection.mockResolvedValueOnce({ ok: false, errorCode: 'CREDENTIALS_ERROR' });
    await openSettings();
    await waitFor(() => expect(isDisabled('test-button')).toBe(false));
    await fireEvent.press(screen.getByTestId('test-button'));
    expect(
      await screen.findByText('接続できませんでした。リージョンと ID プール ID を確認してください'),
    ).toBeTruthy();

    await fireEvent.changeText(screen.getByTestId('input-bucket'), 'other');
    expect(isDisabled('test-button')).toBe(true);
  });

  it('picking a folder reloads the settings; a failure shows MSG-034', async () => {
    native.pickTargetFolder.mockResolvedValueOnce({ uri: 'content://tree/new', name: 'new' });
    await openSettings();
    native.getSettings.mockResolvedValue({ ...COMPLETE_SETTINGS, targetFolderName: 'new' });
    await fireEvent.press(screen.getByTestId('pick-folder-button'));
    await waitFor(() => expect(screen.getByTestId('folder-name')).toHaveTextContent('new'));

    native.pickTargetFolder.mockRejectedValueOnce({ code: 'E_PICK_FAILED' });
    await fireEvent.press(screen.getByTestId('pick-folder-button'));
    expect(await screen.findByText('フォルダを選択できませんでした')).toBeTruthy();
  });
});

describe('Camera tab', () => {
  afterEach(() => {
    jest.restoreAllMocks();
    restoreAppState();
  });

  it('shows the camera screen, not the old placeholder', async () => {
    pinAppState('active');
    jest.spyOn(PermissionsAndroid, 'check').mockResolvedValue(true);
    await render(<App />);
    await fireEvent.press(await screen.findByTestId('tab-camera'));
    expect(await screen.findByTestId('camera-preview')).toBeTruthy();
    expect(screen.getByTestId('shutter-button')).toBeTruthy();
    expect(screen.queryByText('カメラは準備中です')).toBeNull();
  });
});
