/**
 * Auto-capture flow (O-05): CameraScreen <-> useAutoCapture <-> LabelPicker <-> TurboModule
 * (getModelLabels / getAutoCaptureSettings / saveAutoCaptureSettings) <-> SnapCameraView (host-element
 * mock), rendered through the real <App />. Spec: docs/tests/integration/auto-capture-flow.md
 * (IT-AUTO-001..016, jest).
 */
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react-native';
import { AppState, PermissionsAndroid, type AppStateStatus } from 'react-native';
import App from '../../src/App';
import { ja as MSG } from '../../src/i18n';
import NativeSnapSort from '../../src/specs/NativeSnapSort';
import { Commands } from '../../src/specs/SnapCameraViewNativeComponent';
import { pinAppState, restoreAppState } from '../../src/test/appState';
import { goToTab, isDisabled, press, settled } from '../../src/test/flowHelpers';
import {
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

type Auto = { enabled: boolean; labels: string[] };

const LABELS = ['person', 'bicycle', 'car', 'bus', 'cat', 'dog'];
const SAVED: Settings = {
  targetFolderUri: 'content://test/tree/primary%3ATest',
  targetFolderName: 'Test',
  awsRegion: 'ap-northeast-1',
  bucket: 'snapsort-test',
  basePrefix: 'snapsort',
  identityPoolId: 'ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef',
  confidenceThreshold: 0.6,
};
const NO_FOLDER: Settings = { ...SAVED, targetFolderUri: null, targetFolderName: null };

const FILE = 'SNAP_20261220_103015.jpg';
const AUTO_OK = { ok: true, fileName: FILE, errorCode: null, trigger: 'auto', label: 'person' };
const MANUAL_OK = { ok: true, fileName: FILE, errorCode: null, trigger: 'manual', label: null };

type Result = {
  ok: boolean;
  fileName: string | null;
  errorCode: string | null;
  trigger: string;
  label: string | null;
};

let listeners: ((s: AppStateStatus) => void)[];
let check: jest.SpyInstance;
let request: jest.SpyInstance;

beforeEach(() => {
  resetNativeMock(native);
  native.getSettings.mockResolvedValue(SAVED);
  native.getModelLabels.mockResolvedValue(LABELS);
  native.getAutoCaptureSettings.mockResolvedValue({ enabled: false, labels: [] });
  native.saveAutoCaptureSettings.mockImplementation(async (input: Auto) => input);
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

const preview = () => screen.getByTestId('camera-preview');
const hiddenPreview = () => screen.queryByTestId('camera-preview', { includeHiddenElements: true });
const sw = () => screen.getByTestId('auto-capture-switch');
const switchOn = () => sw().props.value === true;
const switchDisabled = () => sw().props.disabled === true || sw().props.accessibilityState?.disabled === true;
const labelsText = () => screen.getByTestId('auto-capture-labels');
const statusText = () => screen.queryByTestId('auto-capture-status');
const toggle = async (on: boolean) => {
  // Do not await the handler's promise: it waits for the (possibly held) save.
  await act(async () => {
    fireEvent(sw(), 'valueChange', on);
  });
};
const setFilter = (text: string) =>
  act(async () => {
    fireEvent.changeText(screen.getByTestId('label-filter'), text);
  });
const optionChecked = (label: string) =>
  screen.getByTestId(`label-option-${label}`).props.accessibilityState?.checked === true;
const expectShutterLabel = (label: string) =>
  expect(screen.getByTestId('shutter-button')).toHaveTextContent(label);

const sendReady = (ready: boolean) =>
  act(async () => {
    preview().props.onCameraReadyChange({ nativeEvent: { ready } });
  });
const emitStatus = (state: string, errorCode: string | null = null) =>
  act(async () => {
    preview().props.onAutoCaptureStatus({ nativeEvent: { state, errorCode } });
  });
const emitResult = (r: Result) =>
  act(async () => {
    preview().props.onCaptureResult({ nativeEvent: r });
  });

async function openCamera() {
  await render(<App />);
  await goToTab('camera');
  await screen.findByTestId('camera-screen');
  await settled();
}
const cameraOpened = async () => {
  await waitFor(() => expect(preview().props.active).toBe(true));
  await sendReady(true);
};
const readyCamera = async () => {
  await openCamera();
  await cameraOpened();
  await waitFor(() => expect(isDisabled('shutter-button')).toBe(false));
};
const withAuto = (a: Auto) => native.getAutoCaptureSettings.mockResolvedValue(a);
/** Makes every saveAutoCaptureSettings call wait for the test; returns the calls so far. */
function holdSaves() {
  const calls: { input: Auto; d: ReturnType<typeof deferred<Auto>> }[] = [];
  native.saveAutoCaptureSettings.mockImplementation((input: Auto) => {
    const d = deferred<Auto>();
    calls.push({ input, d });
    return d.promise;
  });
  return calls;
}
const openPicker = async () => {
  await press('auto-capture-pick');
  await screen.findByTestId('label-picker');
};

describe('IT-AUTO 自動撮影フロー（設定・表示）', () => {
  it('IT-AUTO-001 初期読み込みと表示', async () => {
    const gate = deferred<Auto>();
    native.getAutoCaptureSettings.mockImplementation(() => gate.promise);
    await openCamera();
    // Before the load finishes: off and not pressable (no flicker of "on").
    expect(switchOn()).toBe(false);
    expect(switchDisabled()).toBe(true);

    await act(async () => gate.resolve({ enabled: true, labels: ['person', 'dog'] }));
    await waitFor(() => expect(switchOn()).toBe(true));
    expect(native.getModelLabels).toHaveBeenCalledTimes(1);
    expect(native.getAutoCaptureSettings).toHaveBeenCalledTimes(1);
    expect(labelsText()).toHaveTextContent('対象: person, dog');
    expect(preview().props.autoCapture).toBe(true);
    expect(preview().props.targetLabels).toEqual(['person', 'dog']);
  });

  it('IT-AUTO-002 スイッチの無効条件（a: フォルダ未設定）', async () => {
    native.getSettings.mockResolvedValue(NO_FOLDER);
    withAuto({ enabled: true, labels: ['person'] });
    await openCamera();
    expect(await screen.findByTestId('camera-folder-banner')).toBeOnTheScreen();
    expect(screen.getByText(MSG.MSG_002)).toBeOnTheScreen();
    expect(switchDisabled()).toBe(true);
    expect(switchOn()).toBe(false);
    expect(native.saveAutoCaptureSettings).not.toHaveBeenCalled();
  });

  it('IT-AUTO-002 スイッチの無効条件（b: 対象ラベル 0 件）', async () => {
    withAuto({ enabled: false, labels: [] });
    await openCamera();
    await waitFor(() => expect(native.getAutoCaptureSettings).toHaveBeenCalled());
    expect(switchDisabled()).toBe(true);
    expect(switchOn()).toBe(false);
    expect(labelsText()).toHaveTextContent(MSG.MSG_027);
    expect(native.saveAutoCaptureSettings).not.toHaveBeenCalled();
  });

  it('IT-AUTO-002 スイッチの無効条件（c: ラベル一覧の読み込み前）', async () => {
    const gate = deferred<string[]>();
    native.getModelLabels.mockImplementation(() => gate.promise);
    withAuto({ enabled: false, labels: ['person'] });
    await openCamera();
    expect(switchDisabled()).toBe(true);
    expect(switchOn()).toBe(false);
    expect(native.saveAutoCaptureSettings).not.toHaveBeenCalled();

    await act(async () => gate.resolve(LABELS));
    await waitFor(() => expect(switchDisabled()).toBe(false));
  });

  it('IT-AUTO-003 オンにする操作と props', async () => {
    withAuto({ enabled: false, labels: ['person', 'dog'] });
    await openCamera();
    await waitFor(() => expect(switchDisabled()).toBe(false));
    expect(preview().props.autoCapture).toBe(false);
    const calls = holdSaves();

    await toggle(true);
    expect(switchOn()).toBe(true);
    expect(calls).toHaveLength(1);
    expect(calls[0].input).toEqual({ enabled: true, labels: ['person', 'dog'] });
    expect(preview().props.autoCapture).toBe(true);
    expect(preview().props.targetLabels).toEqual(['person', 'dog']);
    expect(preview().props.threshold).toBeCloseTo(0.6);

    await act(async () => calls[0].d.resolve(calls[0].input));
    expect(switchOn()).toBe(true);
    expect(screen.queryByText(MSG.MSG_028)).toBeNull();
    expect(native.saveAutoCaptureSettings).toHaveBeenCalledTimes(1);
  });

  it('IT-AUTO-004 保存失敗の巻き戻し', async () => {
    withAuto({ enabled: false, labels: ['person', 'dog'] });
    await openCamera();
    await waitFor(() => expect(switchDisabled()).toBe(false));
    native.saveAutoCaptureSettings.mockRejectedValue({ code: 'E_UNEXPECTED' });

    await toggle(true);
    await waitFor(() => expect(switchOn()).toBe(false));
    expect(preview().props.autoCapture).toBe(false);
    expect(screen.getByTestId('toast')).toHaveTextContent(MSG.MSG_028);
    expect(switchDisabled()).toBe(false);

    await toggle(true);
    expect(native.saveAutoCaptureSettings).toHaveBeenCalledTimes(2);
  });

  it('IT-AUTO-005 ラベルの選択と決定・キャンセル', async () => {
    withAuto({ enabled: true, labels: ['person'] });
    await openCamera();
    await waitFor(() => expect(switchOn()).toBe(true));

    // Filter: case-insensitive partial match; the count shows what is chosen.
    await openPicker();
    expect(screen.getByTestId('label-count')).toHaveTextContent('1 件選択');
    await setFilter('D');
    await waitFor(() => expect(screen.queryByTestId('label-option-person')).toBeNull());
    expect(screen.getByTestId('label-option-dog')).toBeOnTheScreen();
    expect(screen.getByTestId('label-count')).toHaveTextContent('1 件選択');
    await setFilter('');
    await screen.findByTestId('label-option-person');

    // Chosen as dog, bus; saved in the model's order.
    await press('label-option-dog');
    await press('label-option-bus');
    expect(screen.getByTestId('label-count')).toHaveTextContent('3 件選択');
    await press('label-done');
    await waitFor(() => expect(native.saveAutoCaptureSettings).toHaveBeenCalledTimes(1));
    expect(native.saveAutoCaptureSettings).toHaveBeenCalledWith({ enabled: true, labels: ['person', 'bus', 'dog'] });
    expect(screen.queryByTestId('label-picker')).toBeNull();
    expect(labelsText()).toHaveTextContent('対象: person, bus, dog');
    expect(preview().props.targetLabels).toEqual(['person', 'bus', 'dog']);

    // Cancel: nothing is saved or changed.
    await openPicker();
    await press('label-option-cat');
    await press('label-cancel');
    expect(screen.queryByTestId('label-picker')).toBeNull();
    expect(native.saveAutoCaptureSettings).toHaveBeenCalledTimes(1);
    expect(labelsText()).toHaveTextContent('対象: person, bus, dog');
    expect(preview().props.targetLabels).toEqual(['person', 'bus', 'dog']);

    // Back (system back closes the modal): same.
    await openPicker();
    await press('label-option-car');
    await fireEvent(screen.getByTestId('label-picker'), 'requestClose');
    expect(screen.queryByTestId('label-picker')).toBeNull();
    expect(native.saveAutoCaptureSettings).toHaveBeenCalledTimes(1);
    expect(labelsText()).toHaveTextContent('対象: person, bus, dog');

    // The next opening starts from what is saved, not from the discarded ticks.
    await openPicker();
    expect(optionChecked('car')).toBe(false);
    expect(optionChecked('cat')).toBe(false);
    expect(optionChecked('dog')).toBe(true);
  });

  it('IT-AUTO-006 対象を 0 件にしたときの自動オフ', async () => {
    withAuto({ enabled: true, labels: ['person'] });
    await openCamera();
    await waitFor(() => expect(switchOn()).toBe(true));

    await openPicker();
    await press('label-option-person');
    await press('label-done');
    await waitFor(() => expect(native.saveAutoCaptureSettings).toHaveBeenCalledTimes(1));
    expect(native.saveAutoCaptureSettings).toHaveBeenCalledWith({ enabled: false, labels: [] });
    expect(switchOn()).toBe(false);
    expect(switchDisabled()).toBe(true);
    expect(labelsText()).toHaveTextContent(MSG.MSG_027);
    expect(preview().props.autoCapture).toBe(false);
    expect(preview().props.targetLabels).toEqual([]);
  });

  describe('IT-AUTO-007 保存の順序', () => {
    const threeOps = async () => {
      withAuto({ enabled: false, labels: ['person'] });
      await openCamera();
      await waitFor(() => expect(switchDisabled()).toBe(false));
      const calls = holdSaves();
      await toggle(true);
      await toggle(false);
      await openPicker();
      await press('label-option-dog');
      await act(async () => {
        fireEvent.press(screen.getByTestId('label-done'));
      });
      await settled();
      return calls;
    };

    it('IT-AUTO-007 同時に 2 件以上保留されず、最後の操作の結果が残る', async () => {
      const calls = await threeOps();
      expect(calls).toHaveLength(1);
      expect(calls[0].input).toEqual({ enabled: true, labels: ['person'] });

      await act(async () => calls[0].d.resolve(calls[0].input));
      await settled();
      expect(calls).toHaveLength(2);
      expect(calls[1].input).toEqual({ enabled: false, labels: ['person'] });
      expect(labelsText()).toHaveTextContent('対象: person, dog');

      await act(async () => calls[1].d.resolve(calls[1].input));
      await settled();
      expect(calls).toHaveLength(3);
      expect(calls[2].input).toEqual({ enabled: false, labels: ['person', 'dog'] });

      await act(async () => calls[2].d.resolve(calls[2].input));
      await settled();
      expect(switchOn()).toBe(false);
      expect(labelsText()).toHaveTextContent('対象: person, dog');
      expect(preview().props.targetLabels).toEqual(['person', 'dog']);
      expect(native.saveAutoCaptureSettings).toHaveBeenCalledTimes(3);
    });

    it('IT-AUTO-007 1 件目が失敗しても、後続の結果が表示に残る', async () => {
      const calls = await threeOps();
      await act(async () => calls[0].d.reject({ code: 'E_UNEXPECTED' }));
      await settled();
      await act(async () => calls[1].d.resolve(calls[1].input));
      await settled();
      expect(calls).toHaveLength(3);
      await act(async () => calls[2].d.resolve(calls[2].input));
      await settled();
      expect(switchOn()).toBe(false);
      expect(labelsText()).toHaveTextContent('対象: person, dog');
      expect(preview().props.targetLabels).toEqual(['person', 'dog']);
    });
  });

  describe('IT-AUTO-008 読み込みと保存の競合', () => {
    it('IT-AUTO-008 遅れて返った読込結果が、行った保存を上書きしない', async () => {
      withAuto({ enabled: true, labels: ['person'] });
      await openCamera();
      await waitFor(() => expect(switchOn()).toBe(true));

      // Reload on returning to the tab; hold the read back (the screen is still usable meanwhile).
      const gate = deferred<Auto>();
      native.getAutoCaptureSettings.mockImplementation(() => gate.promise);
      await goToTab('home');
      await screen.findByTestId('home-screen');
      await goToTab('camera');
      await waitFor(() => expect(native.getAutoCaptureSettings).toHaveBeenCalledTimes(2));

      await toggle(false);
      await waitFor(() => expect(native.saveAutoCaptureSettings).toHaveBeenCalledTimes(1));
      expect(switchOn()).toBe(false);

      await act(async () => gate.resolve({ enabled: true, labels: ['person'] }));
      await settled();
      expect(switchOn()).toBe(false);
      expect(preview().props.autoCapture).toBe(false);
    });

    it('IT-AUTO-008 ラベル選択画面を開いている間に保存値が変わっても、選択が消えない', async () => {
      withAuto({ enabled: true, labels: ['person'] });
      await openCamera();
      await waitFor(() => expect(switchOn()).toBe(true));

      await openPicker();
      await press('label-option-dog');
      expect(optionChecked('dog')).toBe(true);

      // A reload with a new array lands while the picker is open.
      withAuto({ enabled: true, labels: ['person'] });
      await goToTab('home');
      await goToTab('camera');
      await waitFor(() => expect(native.getAutoCaptureSettings).toHaveBeenCalledTimes(2));
      await settled();
      expect(screen.getByTestId('label-picker')).toBeOnTheScreen();
      expect(optionChecked('dog')).toBe(true);
      expect(optionChecked('person')).toBe(true);

      await press('label-done');
      await waitFor(() => expect(native.saveAutoCaptureSettings).toHaveBeenCalledTimes(1));
      expect(native.saveAutoCaptureSettings).toHaveBeenCalledWith({ enabled: true, labels: ['person', 'dog'] });
    });
  });

  it('IT-AUTO-009 しきい値の反映', async () => {
    native.getSettings.mockResolvedValue({ ...SAVED, confidenceThreshold: 0.7 });
    await openCamera();
    await waitFor(() => expect(preview().props.threshold).toBeCloseTo(0.7));

    native.getSettings.mockResolvedValue({ ...SAVED, confidenceThreshold: 0.3 });
    await goToTab('home');
    await screen.findByTestId('home-screen');
    await goToTab('camera');
    await waitFor(() => expect(preview().props.threshold).toBeCloseTo(0.3));
  });

  it('IT-AUTO-009 しきい値が未保存なら既定 0.5', async () => {
    native.getSettings.mockResolvedValue({ ...SAVED, confidenceThreshold: undefined } as unknown as Settings);
    await openCamera();
    await waitFor(() => expect(native.getSettings).toHaveBeenCalled());
    await settled();
    expect(preview().props.threshold).toBeCloseTo(0.5);
  });
});

describe('IT-AUTO 自動撮影フロー（状態・結果）', () => {
  it('IT-AUTO-010 状態の表示', async () => {
    withAuto({ enabled: true, labels: ['person'] });
    await readyCamera();
    await waitFor(() => expect(switchOn()).toBe(true));

    const cases: [string, string | null, string][] = [
      ['loading', null, MSG.MSG_026],
      ['watching', null, MSG.MSG_024],
      ['saving', null, MSG.MSG_029],
      ['waiting', null, MSG.MSG_025],
      ['error', 'MODEL_INVALID', MSG.MSG_012],
    ];
    for (const [state, code, text] of cases) {
      await emitStatus(state, code);
      expect(statusText()).toHaveTextContent(text);
    }
    await emitStatus('off');
    expect(statusText()).toBeNull();

    // With the switch off nothing is shown, whatever the native view says.
    await emitStatus('watching');
    expect(statusText()).toHaveTextContent(MSG.MSG_024);
    await toggle(false);
    await waitFor(() => expect(switchOn()).toBe(false));
    expect(statusText()).toBeNull();
    await emitStatus('watching');
    expect(statusText()).toBeNull();
  });

  it('IT-AUTO-011 自動撮影の保存中の撮影ボタン', async () => {
    withAuto({ enabled: true, labels: ['person'] });
    await readyCamera();
    await waitFor(() => expect(switchOn()).toBe(true));

    await emitStatus('saving');
    expect(isDisabled('shutter-button')).toBe(true);
    await press('shutter-button');
    expect(takePhoto).not.toHaveBeenCalled();

    await emitStatus('waiting');
    expect(isDisabled('shutter-button')).toBe(false);
    await press('shutter-button');
    expect(takePhoto).toHaveBeenCalledTimes(1);
  });

  it('IT-AUTO-012 自動撮影の成功結果', async () => {
    jest.useFakeTimers();
    withAuto({ enabled: true, labels: ['person'] });
    await readyCamera();
    await emitResult(AUTO_OK);
    expect(screen.getByTestId('toast')).toHaveTextContent(`自動で撮影しました（person）: ${FILE}`);
    expectShutterLabel('撮影');
    await advance(3000);
    expect(screen.queryByTestId('toast')).toBeNull();
  });

  it('IT-AUTO-012 手動撮影の保存中に自動の結果が届いても、保存中は解除されない', async () => {
    withAuto({ enabled: true, labels: ['person'] });
    await readyCamera();
    await press('shutter-button');
    expectShutterLabel('保存しています…');

    await emitResult(AUTO_OK);
    expect(screen.getByTestId('toast')).toHaveTextContent(`自動で撮影しました（person）: ${FILE}`);
    expectShutterLabel('保存しています…');
    expect(isDisabled('shutter-button')).toBe(true);

    await emitResult(MANUAL_OK);
    expectShutterLabel('撮影');
    expect(isDisabled('shutter-button')).toBe(false);
  });

  it.each([
    ['E_FOLDER_NOT_SET', MSG.MSG_002],
    ['FOLDER_PERMISSION_LOST', MSG.MSG_011],
    ['E_CAPTURE_FAILED', MSG.MSG_021],
    ['SOMETHING_ELSE', MSG.MSG_099],
  ])('IT-AUTO-013 自動撮影の失敗結果の文言（%s）', async (errorCode, text) => {
    withAuto({ enabled: true, labels: ['person'] });
    await readyCamera();
    await press('shutter-button');
    expectShutterLabel('保存しています…');

    await emitResult({ ok: false, fileName: null, errorCode, trigger: 'auto', label: 'dog' });
    expect(screen.getByTestId('toast')).toHaveTextContent(text);
    expect(screen.queryByText(/自動で撮影しました/)).toBeNull();
    expect(screen.queryByText(/保存しました/)).toBeNull();
    // The manual capture's own saving state is untouched.
    expectShutterLabel('保存しています…');
  });

  it.each([
    ['getModelLabels', () => native.getModelLabels.mockRejectedValue({ code: 'E_UNEXPECTED' })],
    ['getAutoCaptureSettings', () => native.getAutoCaptureSettings.mockRejectedValue({ code: 'E_UNEXPECTED' })],
  ])('IT-AUTO-014 読込失敗でも手動撮影は使える（%s）', async (_name, fail) => {
    jest.spyOn(console, 'error').mockImplementation(() => {});
    fail();
    await readyCamera();
    await waitFor(() => expect(native.getAutoCaptureSettings).toHaveBeenCalled());
    await settled();
    expect(screen.getByTestId('camera-screen')).toBeOnTheScreen();
    expect(switchDisabled()).toBe(true);
    expect(switchOn()).toBe(false);
    expect(preview().props.autoCapture).toBe(false);
    expect(native.saveAutoCaptureSettings).not.toHaveBeenCalled();

    expect(isDisabled('shutter-button')).toBe(false);
    await press('shutter-button');
    expect(takePhoto).toHaveBeenCalledTimes(1);
  });

  it('IT-AUTO-015 タブ移動・バックグラウンドでの停止と復帰', async () => {
    withAuto({ enabled: true, labels: ['person'] });
    await readyCamera();
    await waitFor(() => expect(switchOn()).toBe(true));
    expect(preview().props.active).toBe(true);
    expect(preview().props.autoCapture).toBe(true);
    expect(preview().props.targetLabels).toEqual(['person']);
    const readsBefore = native.getAutoCaptureSettings.mock.calls.length;

    await goToTab('home');
    expect(await screen.findByTestId('home-screen')).toBeOnTheScreen();
    await settled();
    const away = hiddenPreview();
    expect(away === null || away.props.active === false).toBe(true);

    await goToTab('camera');
    await waitFor(() => expect(preview().props.active).toBe(true));
    await waitFor(() => expect(native.getAutoCaptureSettings.mock.calls.length).toBeGreaterThan(readsBefore));
    expect(preview().props.autoCapture).toBe(true);
    expect(preview().props.targetLabels).toEqual(['person']);

    await setAppState('background');
    expect(preview().props.active).toBe(false);
    await setAppState('active');
    await waitFor(() => expect(preview().props.active).toBe(true));
    expect(preview().props.autoCapture).toBe(true);
    expect(preview().props.targetLabels).toEqual(['person']);
    expect(request).not.toHaveBeenCalled();
    expect(check).toHaveBeenCalled();
  });

  it('IT-AUTO-016 一括処理・設定への非干渉', async () => {
    withAuto({ enabled: true, labels: ['person'] });
    native.getBatchStatus.mockResolvedValueOnce(null).mockResolvedValue(status({ state: 'QUEUED', total: 0 }));
    await render(<App />);
    await waitFor(() => expect(isDisabled('start-button')).toBe(false));
    await press('start-button');
    await act(async () => emitProgress(status({ total: 10, processed: 3 })));
    expect(screen.getByTestId('progress-text')).toHaveTextContent('写真を分類しています（3 / 10）');
    for (const key of ['startBatch', 'cancelBatch', 'saveSettings', 'pickTargetFolder'] as const) {
      native[key].mockClear();
    }

    await goToTab('camera');
    await screen.findByTestId('camera-screen');
    await cameraOpened();
    await waitFor(() => expect(switchOn()).toBe(true));
    await toggle(false);
    await waitFor(() => expect(native.saveAutoCaptureSettings).toHaveBeenCalledTimes(1));
    await openPicker();
    await press('label-option-dog');
    await press('label-done');
    await waitFor(() => expect(native.saveAutoCaptureSettings).toHaveBeenCalledTimes(2));
    await emitResult(AUTO_OK);
    expect(screen.getByTestId('toast')).toHaveTextContent(`自動で撮影しました（person）: ${FILE}`);

    await act(async () => emitProgress(status({ total: 10, processed: 5 })));
    await goToTab('home');
    await screen.findByTestId('home-screen');
    await settled();

    expect(native.startBatch).not.toHaveBeenCalled();
    expect(native.cancelBatch).not.toHaveBeenCalled();
    expect(native.saveSettings).not.toHaveBeenCalled();
    expect(native.pickTargetFolder).not.toHaveBeenCalled();
    expect(screen.getByTestId('progress-text')).toHaveTextContent('写真を分類しています（5 / 10）');
    expect(screen.getByTestId('start-button')).toHaveTextContent('処理中です');
  });
});
