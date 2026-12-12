/**
 * Camera capture flow: CameraScreen <-> useCameraPermission / useForeground / useSettings <->
 * PermissionsAndroid / Linking / AppState / SnapCameraView (host-element mock), rendered through
 * the real <App />. Spec: docs/tests/integration/camera-capture-flow.md (IT-CAM-001..018 and 046..050, jest).
 */
import { act, render, screen, waitFor } from '@testing-library/react-native';
import { AppState, Linking, PermissionsAndroid, type AppStateStatus, type PermissionStatus } from 'react-native';
import App from '../../src/App';
import NativeSnapSort from '../../src/specs/NativeSnapSort';
import { Commands } from '../../src/specs/SnapCameraViewNativeComponent';
import { pinAppState, restoreAppState } from '../../src/test/appState';
import { goToTab, isDisabled, press, settled } from '../../src/test/flowHelpers';
import {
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
jest.mock('@react-native-community/slider', () => {
  const { View } = require('react-native');
  const { createElement } = require('react');
  return { __esModule: true, default: (props: object) => createElement(View, props) };
});

const native = NativeSnapSort as unknown as ReturnType<typeof createNativeMock>;
const takePhoto = Commands.takePhoto as unknown as jest.Mock;

const SAVED: Settings = {
  targetFolderUri: 'content://test/tree/primary%3ATest',
  targetFolderName: 'Test',
  awsRegion: 'ap-northeast-1',
  bucket: 'snapsort-test',
  basePrefix: 'snapsort',
  identityPoolId: 'ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef',
  confidenceThreshold: 0.55,
};
const NO_FOLDER: Settings = { ...SAVED, targetFolderUri: null, targetFolderName: null };
const SAVED_NO_S3: Settings = { ...EMPTY_SETTINGS, targetFolderUri: SAVED.targetFolderUri, targetFolderName: 'Test' };

const OK = { ok: true, fileName: 'SNAP_20261207_103015.jpg', errorCode: null };
const OK_TEXT = '保存しました（次回の処理で分類・送信します）: SNAP_20261207_103015.jpg';
const MSG_002 = '撮影するには、設定画面で保存先フォルダを選んでください';
const MSG_022 = 'カメラを使用できません。設定でカメラの権限を許可してください';

let listeners: ((s: AppStateStatus) => void)[];
let check: jest.SpyInstance;
let request: jest.SpyInstance;

beforeEach(() => {
  resetNativeMock(native);
  native.getSettings.mockResolvedValue(SAVED);
  takePhoto.mockClear();
  listeners = [];
  pinAppState('active');
  jest.spyOn(AppState, 'addEventListener').mockImplementation(((type: string, l: (s: AppStateStatus) => void) => {
    if (type === 'change') {
      listeners.push(l);
    }
    return {
      remove: () => {
        listeners = listeners.filter(x => x !== l);
      },
    };
  }) as never);
  check = jest.spyOn(PermissionsAndroid, 'check').mockResolvedValue(true);
  request = jest.spyOn(PermissionsAndroid, 'request').mockResolvedValue('granted');
});

afterEach(() => {
  jest.useRealTimers();
  jest.restoreAllMocks();
  restoreAppState();
});

const setAppState = (s: AppStateStatus) =>
  act(async () => {
    [...listeners].forEach(l => l(s));
  });
const advance = (ms: number) =>
  act(async () => {
    jest.advanceTimersByTime(ms);
  });

async function openCamera() {
  await render(<App />);
  await goToTab('camera');
  await screen.findByTestId('camera-screen');
  await settled();
}
const preview = () => screen.getByTestId('camera-preview');
// Native onCameraReadyChange: the shutter stays disabled until the camera reports ready=true.
const sendReady = (ready: boolean) =>
  act(async () => {
    preview().props.onCameraReadyChange({ nativeEvent: { ready } });
  });
// Wait until the preview is active (a new camera start), then report it ready.
const cameraOpened = async () => {
  await waitFor(() => expect(preview().props.active).toBe(true));
  await sendReady(true);
};
const readyCamera = async () => {
  await openCamera();
  await cameraOpened();
  await waitFor(() => expect(isDisabled('shutter-button')).toBe(false));
};
const hiddenPreview = () => screen.queryByTestId('camera-preview', { includeHiddenElements: true });
const emitResult = (r: { ok: boolean; fileName: string | null; errorCode: string | null }) =>
  act(async () => {
    preview().props.onCaptureResult({ nativeEvent: r });
  });
const emitError = (code: string) =>
  act(async () => {
    preview().props.onCameraError({ nativeEvent: { code, message: 'no camera' } });
  });
const expectShutterLabel = (label: string) =>
  expect(screen.getByTestId('shutter-button')).toHaveTextContent(label);

describe('IT-CAM カメラ撮影フロー（権限・設定）', () => {
  it('IT-CAM-001 権限済み・フォルダ設定済みでの初期表示', async () => {
    await readyCamera();
    expect(preview().props.active).toBe(true);
    expectShutterLabel('撮影');
    expect(screen.queryByTestId('camera-folder-banner')).toBeNull();
    expect(screen.queryByTestId('camera-permission')).toBeNull();
    expect(screen.queryByTestId('camera-restart')).toBeNull();
    expect(request).not.toHaveBeenCalled();
  });

  it('IT-CAM-002 初回の権限要求と許可', async () => {
    check.mockResolvedValue(false);
    const d = deferred<PermissionStatus>();
    request.mockReturnValue(d.promise);
    await openCamera();
    expect(request).toHaveBeenCalledTimes(1);
    expect(screen.queryByTestId('camera-preview')).toBeNull();
    expect(screen.queryByTestId('camera-permission')).toBeNull();
    await act(async () => d.resolve('granted'));
    expect(await screen.findByTestId('camera-preview')).toBeOnTheScreen();
    expect(preview().props.active).toBe(true);
    await cameraOpened();
    await waitFor(() => expect(isDisabled('shutter-button')).toBe(false));
    expect(request).toHaveBeenCalledTimes(1);
  });

  it('IT-CAM-003 拒否と再要求', async () => {
    check.mockResolvedValue(false);
    request.mockResolvedValueOnce('denied').mockResolvedValueOnce('granted');
    await openCamera();
    expect(await screen.findByTestId('camera-permission')).toBeOnTheScreen();
    expect(screen.getByText(MSG_022)).toBeOnTheScreen();
    expect(screen.queryByTestId('camera-preview')).toBeNull();
    await press('camera-request');
    expect(await screen.findByTestId('camera-preview')).toBeOnTheScreen();
    expect(screen.getByTestId('shutter-button')).toBeOnTheScreen();
    expect(request).toHaveBeenCalledTimes(2);
  });

  it('IT-CAM-004 今後表示しない → 設定を開く', async () => {
    check.mockResolvedValue(false);
    request.mockResolvedValue('never_ask_again');
    const consoleError = jest.spyOn(console, 'error').mockImplementation(() => {});
    const open = jest.spyOn(Linking, 'openSettings').mockResolvedValue(undefined);
    await openCamera();
    expect(await screen.findByTestId('camera-open-settings')).toHaveTextContent('設定を開く');
    expect(screen.getByText(MSG_022)).toBeOnTheScreen();
    expect(screen.queryByTestId('camera-request')).toBeNull();
    await press('camera-open-settings');
    expect(open).toHaveBeenCalledTimes(1);

    open.mockRejectedValueOnce(new Error('cannot open'));
    await press('camera-open-settings');
    await settled();
    expect(open).toHaveBeenCalledTimes(2);
    expect(screen.getByTestId('camera-permission')).toBeOnTheScreen();
    expect(screen.getByText(MSG_022)).toBeOnTheScreen();
    expect(consoleError).not.toHaveBeenCalled();
  });

  it('IT-CAM-005 OS の設定で許可した後の復帰', async () => {
    check.mockResolvedValue(false);
    request.mockResolvedValue('never_ask_again');
    await openCamera();
    expect(await screen.findByTestId('camera-open-settings')).toBeOnTheScreen();
    check.mockResolvedValue(true);
    await setAppState('background');
    await setAppState('active');
    expect(await screen.findByTestId('camera-preview')).toBeOnTheScreen();
    expect(screen.getByTestId('shutter-button')).toBeOnTheScreen();
    expect(request).toHaveBeenCalledTimes(1);
  });

  it.each([
    ['S3 設定あり', NO_FOLDER],
    ['S3 設定なし', EMPTY_SETTINGS],
  ])('IT-CAM-006 フォルダ未設定の案内と設定画面への移動（%s）', async (_name, settings) => {
    const gate = deferred<Settings>();
    native.getSettings.mockImplementation(() => gate.promise);
    await openCamera();
    // Still loading: no banner flicker.
    expect(screen.queryByTestId('camera-folder-banner')).toBeNull();
    await act(async () => gate.resolve(settings));
    expect(await screen.findByTestId('camera-folder-banner')).toBeOnTheScreen();
    expect(screen.getByText(MSG_002)).toBeOnTheScreen();
    // Disabled even after the camera reports ready.
    await sendReady(true);
    expect(isDisabled('shutter-button')).toBe(true);
    await press('shutter-button');
    expect(takePhoto).not.toHaveBeenCalled();
    await press('camera-folder-banner-action');
    expect(await screen.findByTestId('settings-screen')).toBeOnTheScreen();
  });

  it('IT-CAM-006 保存先が設定済みで S3 設定が空なら、案内は出ず撮影できる', async () => {
    native.getSettings.mockResolvedValue(SAVED_NO_S3);
    await readyCamera();
    expect(screen.queryByTestId('camera-folder-banner')).toBeNull();
  });

  it('IT-CAM-007 フォルダを選んで戻ると撮影できる', async () => {
    let folderSet = false;
    native.getSettings.mockImplementation(async () => (folderSet ? SAVED : NO_FOLDER));
    native.pickTargetFolder.mockImplementation(async () => {
      folderSet = true;
      return { uri: SAVED.targetFolderUri!, name: 'Test' };
    });
    await openCamera();
    expect(await screen.findByTestId('camera-folder-banner')).toBeOnTheScreen();
    expect(isDisabled('shutter-button')).toBe(true);

    await goToTab('settings');
    await screen.findByTestId('settings-screen');
    await settled();
    await press('pick-folder-button');
    await settled();
    await goToTab('camera');
    await waitFor(() => expect(screen.queryByTestId('camera-folder-banner')).toBeNull());
    await cameraOpened();
    await waitFor(() => expect(isDisabled('shutter-button')).toBe(false));
  });

  it('IT-CAM-008 設定の読込失敗', async () => {
    jest.spyOn(console, 'error').mockImplementation(() => {});
    native.getSettings.mockRejectedValue({ code: 'E_UNEXPECTED' });
    await openCamera();
    expect(await screen.findByTestId('camera-folder-banner')).toBeOnTheScreen();
    expect(screen.getByText(MSG_002)).toBeOnTheScreen();
    expect(isDisabled('shutter-button')).toBe(true);
  });
});

describe('IT-CAM カメラ撮影フロー（撮影・結果）', () => {
  it('IT-CAM-009 撮影ボタンと保存中の状態', async () => {
    await readyCamera();
    await press('shutter-button');
    expect(takePhoto).toHaveBeenCalledTimes(1);
    expect(takePhoto.mock.calls[0][0]).toBeTruthy();
    expectShutterLabel('保存しています…');
    expect(isDisabled('shutter-button')).toBe(true);
    await press('shutter-button');
    expect(takePhoto).toHaveBeenCalledTimes(1);
  });

  it('IT-CAM-010 保存成功の表示', async () => {
    jest.useFakeTimers();
    await readyCamera();
    await press('shutter-button');
    await emitResult(OK);
    expect(screen.getByTestId('toast')).toHaveTextContent(OK_TEXT);
    expectShutterLabel('撮影');
    expect(isDisabled('shutter-button')).toBe(false);

    await press('shutter-button');
    expect(takePhoto).toHaveBeenCalledTimes(2);

    await advance(3000);
    expect(screen.queryByTestId('toast')).toBeNull();
  });

  it.each([
    ['E_FOLDER_NOT_SET', MSG_002],
    ['FOLDER_PERMISSION_LOST', '対象フォルダにアクセスできません。設定画面でフォルダを選び直してください'],
    ['E_CAPTURE_FAILED', '撮影に失敗しました。もう一度お試しください'],
    ['E_CAMERA_UNAVAILABLE', MSG_022],
    ['SOMETHING_ELSE', '予期しないエラーが発生しました'],
  ])('IT-CAM-011 エラー結果の文言（%s）', async (errorCode, text) => {
    await readyCamera();
    await press('shutter-button');
    await emitResult({ ok: false, fileName: null, errorCode });
    expect(screen.getByTestId('toast')).toHaveTextContent(text);
    expect(screen.queryByText(/保存しました/)).toBeNull();
    expectShutterLabel('撮影');
    expect(isDisabled('shutter-button')).toBe(false);
  });

  it('IT-CAM-012 結果が来ない場合の保険', async () => {
    jest.useFakeTimers();
    await readyCamera();
    await press('shutter-button');
    await advance(14000);
    expectShutterLabel('保存しています…');
    await advance(1000);
    expectShutterLabel('撮影');
    expect(isDisabled('shutter-button')).toBe(false);
    await press('shutter-button');
    expect(takePhoto).toHaveBeenCalledTimes(2);
  });
});

describe('IT-CAM カメラ撮影フロー（起動失敗・active）', () => {
  it('IT-CAM-013 起動失敗と再起動', async () => {
    await readyCamera();
    const before = preview();
    await emitError('E_CAMERA_UNAVAILABLE');
    expect(screen.getByTestId('toast')).toHaveTextContent(MSG_022);
    expect(screen.getByTestId('camera-restart')).toBeOnTheScreen();
    expect(isDisabled('shutter-button')).toBe(true);

    await press('camera-restart');
    await settled();
    expect(preview()).not.toBe(before);
    expect(preview().props.active).toBe(true);
    expect(screen.queryByTestId('camera-restart')).toBeNull();
    // Not ready again until the new view reports ready=true (see IT-CAM-048).
    expect(isDisabled('shutter-button')).toBe(true);
    await sendReady(true);
    expect(isDisabled('shutter-button')).toBe(false);
  });

  it('IT-CAM-014 起動失敗の状態の解除', async () => {
    await readyCamera();
    await emitError('E_CAMERA_UNAVAILABLE');
    expect(screen.getByTestId('camera-restart')).toBeOnTheScreen();

    await goToTab('home');
    await screen.findByTestId('home-screen');
    await goToTab('camera');
    await waitFor(() => expect(screen.queryByTestId('camera-restart')).toBeNull());
    await cameraOpened();
    await waitFor(() => expect(isDisabled('shutter-button')).toBe(false));

    await emitError('E_CAMERA_UNAVAILABLE');
    expect(screen.getByTestId('camera-restart')).toBeOnTheScreen();
    await setAppState('background');
    await setAppState('active');
    await waitFor(() => expect(screen.queryByTestId('camera-restart')).toBeNull());
    await cameraOpened();
    expect(isDisabled('shutter-button')).toBe(false);

    await emitError('E_CAMERA_UNAVAILABLE');
    expect(screen.getByTestId('camera-restart')).toBeOnTheScreen();
  });

  it('IT-CAM-015 タブ移動での active', async () => {
    await readyCamera();
    expect(preview().props.active).toBe(true);

    await goToTab('home');
    expect(await screen.findByTestId('home-screen')).toBeOnTheScreen();
    await settled();
    const away = hiddenPreview();
    expect(away === null || away.props.active === false).toBe(true);

    await goToTab('camera');
    await waitFor(() => expect(preview().props.active).toBe(true));
  });

  it('IT-CAM-016 バックグラウンドでの active', async () => {
    await readyCamera();
    await setAppState('background');
    expect(preview().props.active).toBe(false);
    await setAppState('active');
    await waitFor(() => expect(preview().props.active).toBe(true));
    expect(request).not.toHaveBeenCalled();
  });
});

describe('IT-CAM カメラ撮影フロー（一括処理との関係）', () => {
  const startRunningBatch = async () => {
    native.getBatchStatus.mockResolvedValueOnce(null).mockResolvedValue(status({ state: 'QUEUED', total: 0 }));
    await render(<App />);
    await waitFor(() => expect(isDisabled('start-button')).toBe(false));
    await press('start-button');
    await act(async () => emitProgress(status({ total: 10, processed: 3 })));
    expect(screen.getByTestId('progress-text')).toHaveTextContent('写真を分類しています（3 / 10）');
  };

  it('IT-CAM-017 一括処理の実行中の撮影', async () => {
    await startRunningBatch();
    await goToTab('camera');
    await screen.findByTestId('camera-screen');
    await cameraOpened();
    await waitFor(() => expect(isDisabled('shutter-button')).toBe(false));
    await press('shutter-button');
    await emitResult(OK);
    expect(screen.getByTestId('toast')).toHaveTextContent(OK_TEXT);

    await act(async () => emitProgress(status({ total: 10, processed: 5 })));
    await goToTab('home');
    await screen.findByTestId('home-screen');
    expect(screen.getByTestId('progress-text')).toHaveTextContent('写真を分類しています（5 / 10）');
    expect(screen.getByTestId('start-button')).toHaveTextContent('処理中です');
  });

  it('IT-CAM-018 撮影は一括処理・設定に触れない', async () => {
    await render(<App />);
    await screen.findByTestId('home-screen');
    await waitFor(() => expect(isDisabled('start-button')).toBe(false));
    const folderBefore = screen.getByTestId('home-folder-name').props.children;
    const startBefore = screen.getByTestId('start-button');
    const labelBefore = startBefore.props.accessibilityState;
    for (const key of ['startBatch', 'cancelBatch', 'saveSettings', 'pickTargetFolder'] as const) {
      native[key].mockClear();
    }

    await goToTab('camera');
    await screen.findByTestId('camera-screen');
    await cameraOpened();
    await waitFor(() => expect(isDisabled('shutter-button')).toBe(false));
    await press('shutter-button');
    await emitResult(OK);
    await goToTab('home');
    await screen.findByTestId('home-screen');
    await settled();

    expect(native.startBatch).not.toHaveBeenCalled();
    expect(native.cancelBatch).not.toHaveBeenCalled();
    expect(native.saveSettings).not.toHaveBeenCalled();
    expect(native.pickTargetFolder).not.toHaveBeenCalled();
    expect(screen.getByTestId('home-folder-name').props.children).toEqual(folderBefore);
    expect(screen.getByTestId('start-button')).toHaveTextContent('処理を開始');
    expect(screen.getByTestId('start-button').props.accessibilityState).toEqual(labelBefore);
  });
});

describe('IT-CAM カメラ撮影フロー（準備完了 onCameraReadyChange）', () => {
  it('IT-CAM-046 準備完了を受けるまで撮影ボタンは押せない', async () => {
    await openCamera();
    expect(preview().props.active).toBe(true);
    expectShutterLabel('撮影');
    expect(isDisabled('shutter-button')).toBe(true);
    await press('shutter-button');
    expect(takePhoto).not.toHaveBeenCalled();
    expectShutterLabel('撮影');
    expect(screen.queryByTestId('camera-folder-banner')).toBeNull();
    expect(screen.queryByTestId('camera-restart')).toBeNull();

    await sendReady(true);
    await waitFor(() => expect(isDisabled('shutter-button')).toBe(false));
    expectShutterLabel('撮影');
    await press('shutter-button');
    expect(takePhoto).toHaveBeenCalledTimes(1);
  });

  it('IT-CAM-047 準備完了の取り消しと再開', async () => {
    await readyCamera();
    expect(isDisabled('shutter-button')).toBe(false);

    await sendReady(false);
    expect(isDisabled('shutter-button')).toBe(true);
    await press('shutter-button');
    expect(takePhoto).not.toHaveBeenCalled();
    expect(preview()).toBeOnTheScreen();
    expect(screen.queryByTestId('camera-permission')).toBeNull();

    await sendReady(true);
    expect(isDisabled('shutter-button')).toBe(false);

    await sendReady(true);
    expect(isDisabled('shutter-button')).toBe(false);
    expectShutterLabel('撮影');
    expect(preview()).toBeOnTheScreen();
  });

  it('IT-CAM-048 起動失敗からの自然復帰と再起動後の待ち（a: ready=true で解除）', async () => {
    await readyCamera();
    await emitError('E_CAMERA_UNAVAILABLE');
    expect(screen.getByTestId('camera-restart')).toBeOnTheScreen();
    expect(isDisabled('shutter-button')).toBe(true);

    await sendReady(true);
    expect(screen.queryByTestId('camera-restart')).toBeNull();
    expect(isDisabled('shutter-button')).toBe(false);

    // A new failure shows the failed state again.
    await emitError('E_CAMERA_UNAVAILABLE');
    expect(screen.getByTestId('camera-restart')).toBeOnTheScreen();
  });

  it('IT-CAM-048 起動失敗からの自然復帰と再起動後の待ち（b: 再起動後は ready=true まで無効）', async () => {
    await readyCamera();
    const before = preview();
    await emitError('E_CAMERA_UNAVAILABLE');
    await press('camera-restart');
    await settled();

    expect(preview()).not.toBe(before);
    expect(screen.queryByTestId('camera-restart')).toBeNull();
    expect(isDisabled('shutter-button')).toBe(true);
    await press('shutter-button');
    expect(takePhoto).not.toHaveBeenCalled();

    await sendReady(true);
    expect(isDisabled('shutter-button')).toBe(false);
  });

  it('IT-CAM-049 タブ移動・バックグラウンド復帰での準備完了のやり直し', async () => {
    await readyCamera();

    // (a) leave the camera tab and come back
    await goToTab('home');
    await screen.findByTestId('home-screen');
    await goToTab('camera');
    await waitFor(() => expect(preview().props.active).toBe(true));
    expect(isDisabled('shutter-button')).toBe(true);
    await press('shutter-button');
    expect(takePhoto).not.toHaveBeenCalled();
    await sendReady(true);
    await waitFor(() => expect(isDisabled('shutter-button')).toBe(false));

    // (b) background -> foreground
    await setAppState('background');
    await setAppState('active');
    await waitFor(() => expect(preview().props.active).toBe(true));
    expect(isDisabled('shutter-button')).toBe(true);
    await press('shutter-button');
    expect(takePhoto).not.toHaveBeenCalled();
    await sendReady(true);
    expect(isDisabled('shutter-button')).toBe(false);
    expect(request).not.toHaveBeenCalled();
  });

  it('IT-CAM-050 準備完了と他の無効条件の組み合わせ', async () => {
    // (a) settings still loading: ready alone does not enable the shutter, and no banner flickers
    const gate = deferred<Settings>();
    native.getSettings.mockImplementation(() => gate.promise);
    await openCamera();
    await sendReady(true);
    expect(isDisabled('shutter-button')).toBe(true);
    expect(screen.queryByTestId('camera-folder-banner')).toBeNull();
    await act(async () => gate.resolve(SAVED));
    await waitFor(() => expect(isDisabled('shutter-button')).toBe(false));
    expect(screen.queryByTestId('camera-folder-banner')).toBeNull();

    // (c) saving: ready stays, but the shutter is disabled until the result arrives
    await press('shutter-button');
    expect(takePhoto).toHaveBeenCalledTimes(1);
    expectShutterLabel('保存しています…');
    expect(isDisabled('shutter-button')).toBe(true);

    // The save result does not affect the ready state.
    await emitResult(OK);
    expectShutterLabel('撮影');
    expect(isDisabled('shutter-button')).toBe(false);
  });

  it('IT-CAM-050 準備完了と他の無効条件の組み合わせ（b: フォルダ未設定）', async () => {
    native.getSettings.mockResolvedValue(NO_FOLDER);
    await openCamera();
    await sendReady(true);
    expect(await screen.findByTestId('camera-folder-banner')).toBeOnTheScreen();
    expect(screen.getByText(MSG_002)).toBeOnTheScreen();
    expect(isDisabled('shutter-button')).toBe(true);
    await press('shutter-button');
    expect(takePhoto).not.toHaveBeenCalled();
  });
});
