/**
 * CameraScreen. Spec: docs/tests/unit/camera-screen.md (UT-CS-001..060).
 * Auto-capture (UT-CS-036..060) uses the real useAutoCapture and LabelPicker with the mocked TurboModule.
 * Permission / foreground / navigation hooks are replaced; settings use the real useSettings
 * with the mocked TurboModule; the preview is the host-element mock from jest.setup.js.
 */
import { useIsFocused, useNavigation } from '@react-navigation/native';
import { act, fireEvent, render, screen, within } from '@testing-library/react-native';
import React from 'react';
import { colors } from '../src/components/theme';
import { useCameraPermission, type CameraPermission } from '../src/hooks/useCameraPermission';
import { useForeground } from '../src/hooks/useForeground';
import { CameraScreen, SAVING_TIMEOUT_MS } from '../src/screens/CameraScreen';
import NativeSnapSort from '../src/specs/NativeSnapSort';
import { Commands } from '../src/specs/SnapCameraViewNativeComponent';
import { EMPTY_SETTINGS, MODEL_LABELS, createNativeMock, deferred, resetNativeMock } from '../src/test/mockSnapSort';
import type { Settings } from '../src/types';

jest.mock('../src/hooks/useCameraPermission');
jest.mock('../src/hooks/useForeground');
jest.mock('@react-navigation/native', () => {
  const { useEffect } = require('react');
  return {
    useIsFocused: jest.fn(),
    useNavigation: jest.fn(),
    // useSettings reloads on focus: run the effect on mount.
    useFocusEffect: (cb: () => void | (() => void)) => useEffect(cb, [cb]),
  };
});
jest.mock('../src/specs/NativeSnapSort', () => ({
  __esModule: true,
  default: require('../src/test/mockSnapSort').createNativeMock(),
}));

const native = NativeSnapSort as unknown as ReturnType<typeof createNativeMock>;
const takePhoto = Commands.takePhoto as unknown as jest.Mock;

const FOLDER_SET: Settings = {
  ...EMPTY_SETTINGS,
  targetFolderUri: 'content://example/tree/primary%3APictures',
  targetFolderName: 'Pictures',
};
const OK = { ok: true, fileName: 'SNAP_20261207_140509.jpg', errorCode: null };
const OK_TEXT = '保存しました（次回の処理で分類・送信します）: SNAP_20261207_140509.jpg';
const MSG_022 = 'カメラを使用できません。設定でカメラの権限を許可してください';
const MSG_099 = '予期しないエラーが発生しました';

let permission: CameraPermission;
let focused: boolean;
let foreground: boolean;
const request = jest.fn();
const openSettings = jest.fn();
const navigate = jest.fn();

beforeEach(() => {
  jest.useFakeTimers();
  jest.clearAllMocks();
  resetNativeMock(native);
  native.getSettings.mockResolvedValue(FOLDER_SET);
  permission = 'granted';
  focused = true;
  foreground = true;
  jest.mocked(useCameraPermission).mockImplementation(() => ({ permission, request, openSettings }));
  jest.mocked(useForeground).mockImplementation(() => foreground);
  jest.mocked(useIsFocused).mockImplementation(() => focused);
  jest.mocked(useNavigation).mockImplementation((() => ({ navigate })) as never);
});

afterEach(() => {
  jest.useRealTimers();
  jest.restoreAllMocks();
});

const settled = () => act(async () => {});
const advance = (ms: number) =>
  act(async () => {
    jest.advanceTimersByTime(ms);
  });

async function mount() {
  await render(<CameraScreen />);
  await settled();
}
const rerender = async () => {
  await screen.rerender(<CameraScreen />);
  await settled();
};

const preview = () => screen.getByTestId('camera-preview');
const shutter = () => screen.getByTestId('shutter-button');
const isDisabled = () => shutter().props.accessibilityState?.disabled === true;
const press = (testID: string) => fireEvent.press(screen.getByTestId(testID));
const emitResult = (r: { ok: boolean; fileName: string | null; errorCode: string | null }) =>
  act(async () => {
    preview().props.onCaptureResult({ nativeEvent: r });
  });
const emitError = (code: string) =>
  act(async () => {
    preview().props.onCameraError({ nativeEvent: { code, message: 'no camera' } });
  });
// Spec helper: onCameraReadyChange on the currently mounted preview (a restart mounts a new one).
const sendReady = (ready: boolean) =>
  act(async () => {
    preview().props.onCameraReadyChange({ nativeEvent: { ready } });
  });
// 撮影可能な標準状態: mounted, settings loaded, then ready=true.
async function mountReady() {
  await mount();
  await sendReady(true);
}
const savingButton = () => {
  expect(shutter()).toHaveTextContent('保存しています…');
  expect(isDisabled()).toBe(true);
};
const idleButton = () => {
  expect(shutter()).toHaveTextContent('撮影');
  expect(isDisabled()).toBe(false);
};

describe('CameraScreen 権限の状態ごとの表示', () => {
  it('UT-CS-001 権限を確認している間は何も操作できない', async () => {
    permission = 'checking';
    await mount();
    expect(screen.getByTestId('camera-screen')).toBeOnTheScreen();
    for (const id of ['camera-permission', 'camera-request', 'camera-open-settings', 'camera-preview', 'shutter-button']) {
      expect(screen.queryByTestId(id)).toBeNull();
    }
  });

  it('UT-CS-002 権限が拒否されたら説明と「カメラを許可する」を出す', async () => {
    permission = 'denied';
    await mount();
    expect(screen.getByText(MSG_022)).toBeOnTheScreen();
    expect(screen.queryByTestId('camera-preview')).toBeNull();
    expect(screen.queryByTestId('shutter-button')).toBeNull();
    await press('camera-request');
    expect(request).toHaveBeenCalledTimes(1);
    expect(openSettings).not.toHaveBeenCalled();
  });

  it('UT-CS-003 「今後は確認しない」で拒否されたら設定を開くボタンを出す', async () => {
    permission = 'blocked';
    await mount();
    expect(screen.getByText(MSG_022)).toBeOnTheScreen();
    expect(screen.queryByTestId('camera-request')).toBeNull();
    expect(screen.queryByTestId('camera-preview')).toBeNull();
    expect(screen.queryByTestId('shutter-button')).toBeNull();
    await press('camera-open-settings');
    expect(openSettings).toHaveBeenCalledTimes(1);
    expect(request).not.toHaveBeenCalled();
  });

  it('UT-CS-004 権限があればプレビューと撮影ボタンを表示し、案内は出さない', async () => {
    await mount();
    expect(preview()).toBeOnTheScreen();
    expect(shutter()).toBeOnTheScreen();
    expect(shutter()).toHaveTextContent('撮影');
    expect(screen.queryByTestId('camera-permission')).toBeNull();
    expect(screen.queryByTestId('camera-folder-banner')).toBeNull();
  });

  it('UT-CS-005 権限が後から許可されたらプレビューに切り替わる', async () => {
    permission = 'denied';
    await mount();
    expect(screen.getByTestId('camera-permission')).toBeOnTheScreen();
    permission = 'granted';
    await rerender();
    expect(screen.queryByTestId('camera-permission')).toBeNull();
    expect(preview()).toBeOnTheScreen();
    expect(shutter()).toBeOnTheScreen();
  });
});

describe('CameraScreen active の条件', () => {
  it.each([
    [true, true, true],
    [true, false, false],
    [false, true, false],
    [false, false, false],
  ])('UT-CS-006 active は権限・フォーカス・前面がそろったときだけ true（フォーカス %s, 前面 %s → %s）', async (f, fg, expected) => {
    focused = f;
    foreground = fg;
    await mount();
    expect(preview().props.active).toBe(expected);
  });

  it('UT-CS-007 タブを離れて戻ると active が false → true に変わる', async () => {
    await mount();
    const instance = preview();
    const seen: boolean[] = [instance.props.active];
    for (const [f, fg] of [
      [false, true],
      [true, true],
      [true, false],
      [true, true],
    ]) {
      focused = f;
      foreground = fg;
      await rerender();
      seen.push(preview().props.active);
      expect(preview()).toBe(instance);
    }
    expect(seen).toEqual([true, false, true, false, true]);
  });
});

describe('CameraScreen 撮影ボタン', () => {
  it('UT-CS-008 撮影ボタンは条件がそろえば押せる', async () => {
    await mountReady();
    expect(shutter()).toHaveTextContent('撮影');
    expect(isDisabled()).toBe(false);
  });

  const cases: { name: string; arrange: () => void; after?: () => Promise<void>; calls: number; noReady?: boolean }[] = [
    { name: 'カメラ準備完了前', arrange: () => {}, calls: 0, noReady: true },
    { name: '設定の読み込み中', arrange: () => native.getSettings.mockReturnValue(new Promise(() => {})), calls: 0 },
    { name: 'フォルダ未設定', arrange: () => native.getSettings.mockResolvedValue(EMPTY_SETTINGS), calls: 0 },
    { name: 'フォーカスなし', arrange: () => (focused = false), calls: 0 },
    { name: '前面でない', arrange: () => (foreground = false), calls: 0 },
    {
      name: '保存中',
      arrange: () => {},
      after: async () => {
        await press('shutter-button');
      },
      calls: 1,
    },
    { name: 'カメラの起動失敗', arrange: () => {}, after: () => emitError('E_CAMERA_UNAVAILABLE'), calls: 0 },
    {
      name: '自動撮影の保存中',
      arrange: () => native.getAutoCaptureSettings.mockResolvedValue({ enabled: true, labels: ['dog'] }),
      after: () => sendAuto('saving'),
      calls: 0,
    },
    {
      name: '設定の読み込みに失敗',
      arrange: () => native.getSettings.mockRejectedValue({ code: 'E_UNEXPECTED' }),
      calls: 0,
    },
  ];
  it.each(cases)('UT-CS-009 撮影ボタンは条件ごとに押せない（$name）', async ({ arrange, after, calls, noReady }) => {
    arrange();
    await mount();
    if (!noReady) {
      await sendReady(true);
    }
    await after?.();
    expect(isDisabled()).toBe(true);
    await press('shutter-button');
    expect(takePhoto).toHaveBeenCalledTimes(calls);
  });

  it('UT-CS-010 撮影ボタンを押すと takePhoto を呼び、保存中の表示にする', async () => {
    await mountReady();
    await press('shutter-button');
    expect(takePhoto).toHaveBeenCalledTimes(1);
    expect(takePhoto.mock.calls[0][0]).toBeTruthy();
    savingButton();
  });

  it('UT-CS-011 保存中の連打では takePhoto を 1 回しか呼ばない', async () => {
    await mountReady();
    // Real taps are separate events: React re-renders (disabling the button) after each one.
    await fireEvent.press(shutter());
    expect(isDisabled()).toBe(true);
    await fireEvent.press(shutter());
    await fireEvent.press(shutter());
    expect(takePhoto).toHaveBeenCalledTimes(1);
  });
});

describe('CameraScreen 結果の表示と保存中の解除', () => {
  it('UT-CS-012 保存できたら MSG-020 とファイル名を表示し、ボタンを戻す', async () => {
    await mountReady();
    await press('shutter-button');
    await emitResult(OK);
    expect(screen.getByTestId('toast')).toHaveTextContent(OK_TEXT);
    expect(screen.getByTestId('toast')).toHaveStyle({ borderColor: colors.success });
    idleButton();
    await press('shutter-button');
    expect(takePhoto).toHaveBeenCalledTimes(2);
  });

  it.each([
    ['E_CAPTURE_FAILED', '撮影に失敗しました。もう一度お試しください'],
    ['E_CAMERA_UNAVAILABLE', MSG_022],
    ['E_FOLDER_NOT_SET', '撮影するには、設定画面で保存先フォルダを選んでください'],
    ['FOLDER_PERMISSION_LOST', '対象フォルダにアクセスできません。設定画面でフォルダを選び直してください'],
    [null, MSG_099],
    ['UNKNOWN_CODE', MSG_099],
  ])('UT-CS-013 失敗の結果はエラーコードに応じた文言をエラー表示で出す（%s）', async (errorCode, text) => {
    await mountReady();
    await press('shutter-button');
    savingButton();
    await emitResult({ ok: false, fileName: null, errorCode });
    expect(screen.getByTestId('toast')).toHaveTextContent(text);
    expect(screen.getByTestId('toast')).toHaveStyle({ borderColor: colors.error });
    idleButton();
  });

  it.each([null, ''])('UT-CS-014 ok なのにファイル名がない結果はエラーとして扱う（%p）', async fileName => {
    await mountReady();
    await press('shutter-button');
    await emitResult({ ok: true, fileName, errorCode: null });
    expect(screen.getByTestId('toast')).toHaveTextContent(MSG_099);
    expect(screen.getByTestId('toast')).toHaveStyle({ borderColor: colors.error });
    expect(screen.queryByText(/保存しました/)).toBeNull();
    idleButton();
  });

  it('UT-CS-015 結果が来なければ SAVING_TIMEOUT_MS で保存中を解除する', async () => {
    expect(SAVING_TIMEOUT_MS).toBe(15000);
    await mountReady();
    await press('shutter-button');
    await advance(SAVING_TIMEOUT_MS - 1);
    savingButton();
    await advance(1);
    idleButton();
    expect(screen.queryByTestId('toast')).toBeNull();
  });

  it('UT-CS-016 結果を受けたらタイムアウトの解除は働かない', async () => {
    await mountReady();
    await press('shutter-button');
    await advance(5000);
    await emitResult(OK);
    await press('shutter-button');
    expect(takePhoto).toHaveBeenCalledTimes(2);
    await advance(SAVING_TIMEOUT_MS - 1);
    savingButton();
    await advance(1);
    idleButton();
  });

  it('UT-CS-017 アンマウントしても警告が出ない', async () => {
    const consoleError = jest.spyOn(console, 'error').mockImplementation(() => {});
    const first = await render(<CameraScreen />);
    await settled();
    await sendReady(true);
    await press('shutter-button');
    await first.unmount();
    await advance(SAVING_TIMEOUT_MS);
    expect(consoleError).not.toHaveBeenCalled();

    const second = await render(<CameraScreen />);
    await settled();
    await sendReady(true);
    await press('shutter-button');
    await emitResult(OK);
    expect(screen.getByTestId('toast')).toBeOnTheScreen();
    await second.unmount();
    await advance(3000);
    expect(consoleError).not.toHaveBeenCalled();
  });

  it('UT-CS-018 結果のトーストは 3 秒で消える', async () => {
    await mountReady();
    await emitResult(OK);
    await advance(2999);
    expect(screen.getByTestId('toast')).toBeOnTheScreen();
    await advance(1);
    expect(screen.queryByTestId('toast')).toBeNull();
  });

  it('UT-CS-018 続けた結果では新しい文言に置き換わり、置き換えから 3 秒で消える', async () => {
    await mountReady();
    await emitResult({ ok: true, fileName: 'SNAP_20261207_140509_1.jpg', errorCode: null });
    await advance(1000);
    await emitResult({ ok: false, fileName: null, errorCode: 'E_CAPTURE_FAILED' });
    expect(screen.getByTestId('toast')).toHaveTextContent('撮影に失敗しました。もう一度お試しください');
    expect(screen.queryByText(/SNAP_20261207_140509_1\.jpg/)).toBeNull();
    await advance(2999);
    expect(screen.getByTestId('toast')).toBeOnTheScreen();
    await advance(1);
    expect(screen.queryByTestId('toast')).toBeNull();
  });
});

describe('CameraScreen カメラの起動失敗と再起動', () => {
  it.each([
    ['E_CAMERA_UNAVAILABLE', MSG_022],
    ['UNKNOWN_CODE', MSG_099],
  ])('UT-CS-019 onCameraError でエラー表示・再起動ボタン・撮影ボタンの無効化（%s）', async (code, text) => {
    await mountReady();
    idleButton();
    expect(screen.queryByTestId('camera-restart')).toBeNull();
    await emitError(code);
    expect(screen.getByTestId('toast')).toHaveTextContent(text);
    expect(screen.getByTestId('toast')).toHaveStyle({ borderColor: colors.error });
    expect(screen.getByTestId('camera-restart')).toHaveTextContent('カメラを再起動');
    expect(isDisabled()).toBe(true);
  });

  it('UT-CS-020 「カメラを再起動」でプレビューが作り直され、再起動ボタンが消える', async () => {
    await mountReady();
    for (let i = 0; i < 2; i++) {
      const before = preview();
      await emitError('E_CAMERA_UNAVAILABLE');
      await press('camera-restart');
      await settled();
      expect(screen.queryByTestId('camera-restart')).toBeNull();
      expect(preview()).not.toBe(before);
      expect(preview().props.active).toBe(true);
      expect(isDisabled()).toBe(true);
      await sendReady(true);
      idleButton();
    }
  });

  it.each(['focus', 'foreground'])('UT-CS-021 active が戻ったら失敗の表示を解除する（%s）', async kind => {
    const leave = () => (kind === 'focus' ? (focused = false) : (foreground = false));
    const back = () => (kind === 'focus' ? (focused = true) : (foreground = true));
    await mountReady();
    await emitError('E_CAMERA_UNAVAILABLE');
    expect(screen.getByTestId('camera-restart')).toBeOnTheScreen();

    leave();
    await rerender();
    expect(preview().props.active).toBe(false);
    expect(screen.getByTestId('camera-restart')).toBeOnTheScreen();
    expect(isDisabled()).toBe(true);

    back();
    await rerender();
    expect(screen.queryByTestId('camera-restart')).toBeNull();
    // active is back, but the shutter waits for ready=true (UT-CS-031).
    expect(isDisabled()).toBe(true);
    await sendReady(true);
    expect(isDisabled()).toBe(false);

    await emitError('E_CAMERA_UNAVAILABLE');
    expect(screen.getByTestId('camera-restart')).toBeOnTheScreen();
    expect(screen.getByTestId('toast')).toHaveStyle({ borderColor: colors.error });
  });

  it('UT-CS-022 起動に失敗していても再起動後の撮影結果は通常どおり扱う', async () => {
    await mountReady();
    await emitError('E_CAMERA_UNAVAILABLE');
    await press('camera-restart');
    await settled();
    await sendReady(true);
    await press('shutter-button');
    expect(takePhoto).toHaveBeenCalledTimes(1);
    expect(takePhoto.mock.calls[0][0]).toBeTruthy();
    await emitResult(OK);
    expect(screen.getByTestId('toast')).toHaveTextContent(OK_TEXT);
    expect(screen.queryByTestId('camera-restart')).toBeNull();
  });
});

describe('CameraScreen フォルダ未設定の案内', () => {
  const MSG_002 = '撮影するには、設定画面で保存先フォルダを選んでください';

  it.each([
    ['フォルダ未設定', () => native.getSettings.mockResolvedValue(EMPTY_SETTINGS), true],
    ['設定済み', () => native.getSettings.mockResolvedValue(FOLDER_SET), false],
    ['読み込み中', () => native.getSettings.mockReturnValue(new Promise(() => {})), false],
    ['読み込み失敗', () => native.getSettings.mockRejectedValue({ code: 'E_UNEXPECTED' }), true],
  ])('UT-CS-023 フォルダ未設定なら MSG-002 の案内と「設定を開く」を表示する（%s）', async (_name, arrange, shown) => {
    arrange();
    await mount();
    if (shown) {
      expect(screen.getByTestId('camera-folder-banner')).toBeOnTheScreen();
      expect(screen.getByText(MSG_002)).toBeOnTheScreen();
      expect(screen.getByTestId('camera-folder-banner-action')).toHaveTextContent('設定を開く');
      expect(isDisabled()).toBe(true);
    } else {
      expect(screen.queryByTestId('camera-folder-banner')).toBeNull();
    }
  });

  it('UT-CS-024 「設定を開く」で設定画面へ移動する', async () => {
    native.getSettings.mockResolvedValue(EMPTY_SETTINGS);
    await mount();
    await press('camera-folder-banner-action');
    expect(navigate).toHaveBeenCalledTimes(1);
    expect(navigate).toHaveBeenCalledWith('Settings');
  });
});

describe('CameraScreen レイアウト', () => {
  it('UT-CS-025 トーストはプレビュー領域の中にあり、撮影ボタンの領域にはない', async () => {
    await mountReady();
    await press('shutter-button');
    await emitResult(OK);
    const area = preview().parent!;
    expect(within(area).getByTestId('toast')).toBeOnTheScreen();
    expect(within(area).getByTestId('camera-preview')).toBeOnTheScreen();
    expect(within(area).queryByTestId('shutter-button')).toBeNull();
    expect(screen.getByTestId('toast')).toBeOnTheScreen();
    expect(isDisabled()).toBe(false);
    await press('shutter-button');
    expect(takePhoto).toHaveBeenCalledTimes(2);
  });

  it.each(['checking', 'denied', 'blocked'] as const)(
    'UT-CS-026 権限のない画面ではプレビューもトーストも出さない（%s）',
    async p => {
      permission = p;
      await mount();
      expect(screen.container.queryAll(el => String(el.type) === 'SnapCameraView')).toHaveLength(0);
      expect(screen.queryByTestId('camera-preview')).toBeNull();
      expect(screen.queryByTestId('toast')).toBeNull();
    },
  );
});

describe('CameraScreen 撮影ボタンと cameraReady', () => {
  it('UT-CS-027 カメラ準備完了を受けるまで撮影ボタンは無効で、押しても撮影しない', async () => {
    await mount();
    expect(preview()).toBeOnTheScreen();
    expect(preview().props.active).toBe(true);
    expect(isDisabled()).toBe(true);
    expect(shutter()).toHaveTextContent('撮影');
    await press('shutter-button');
    expect(takePhoto).not.toHaveBeenCalled();
    expect(screen.queryByTestId('toast')).toBeNull();
  });

  it('UT-CS-028 ready=true を受けたら撮影ボタンが有効になり、押せる', async () => {
    await mount();
    await sendReady(true);
    expect(isDisabled()).toBe(false);
    await press('shutter-button');
    expect(takePhoto).toHaveBeenCalledTimes(1);
    savingButton();
  });

  it('UT-CS-029 ready=false を受けたら撮影ボタンが無効に戻る', async () => {
    await mountReady();
    idleButton();
    const instance = preview();
    await sendReady(false);
    expect(isDisabled()).toBe(true);
    await press('shutter-button');
    expect(takePhoto).not.toHaveBeenCalled();
    expect(preview()).toBe(instance);
    expect(screen.queryByTestId('camera-restart')).toBeNull();
    await sendReady(true);
    expect(isDisabled()).toBe(false);
  });

  it.each([true, false])('UT-CS-030 ready=true を受けたら起動失敗の表示を解除し、再起動ボタンを消す（ready=%s）', async ready => {
    await mount();
    const instance = preview();
    await emitError('E_CAMERA_UNAVAILABLE');
    expect(screen.getByTestId('camera-restart')).toBeOnTheScreen();
    expect(isDisabled()).toBe(true);
    await sendReady(ready);
    if (ready) {
      expect(screen.queryByTestId('camera-restart')).toBeNull();
      expect(isDisabled()).toBe(false);
    } else {
      expect(screen.getByTestId('camera-restart')).toBeOnTheScreen();
      expect(isDisabled()).toBe(true);
    }
    expect(preview()).toBe(instance);
  });

  it.each(['focus', 'foreground'])(
    'UT-CS-031 active が false になったら撮影ボタンを無効に戻し、戻っても ready を受けるまで無効（%s）',
    async kind => {
      const set = (v: boolean) => (kind === 'focus' ? (focused = v) : (foreground = v));
      await mountReady();
      idleButton();
      const instance = preview();

      set(false);
      await rerender();
      expect(isDisabled()).toBe(true);

      set(true);
      await rerender();
      expect(isDisabled()).toBe(true);
      await press('shutter-button');
      expect(takePhoto).not.toHaveBeenCalled();

      await sendReady(true);
      expect(isDisabled()).toBe(false);
      expect(preview()).toBe(instance);
    },
  );

  it('UT-CS-032 onCameraError を受けたら撮影ボタンが無効になり、ready で戻る', async () => {
    await mountReady();
    idleButton();
    await emitError('E_CAMERA_UNAVAILABLE');
    expect(isDisabled()).toBe(true);
    expect(screen.getByTestId('camera-restart')).toBeOnTheScreen();
    await sendReady(true);
    expect(screen.queryByTestId('camera-restart')).toBeNull();
    expect(isDisabled()).toBe(false);
  });

  it('UT-CS-033 「カメラを再起動」を押すと撮影ボタンが無効に戻り、新しいプレビューの ready で有効になる', async () => {
    await mountReady();
    const before = preview();
    await emitError('E_CAMERA_UNAVAILABLE');
    await press('camera-restart');
    await settled();
    expect(screen.queryByTestId('camera-restart')).toBeNull();
    expect(preview()).not.toBe(before);
    expect(isDisabled()).toBe(true);
    await press('shutter-button');
    expect(takePhoto).not.toHaveBeenCalled();

    await sendReady(true);
    expect(isDisabled()).toBe(false);
    await press('shutter-button');
    expect(takePhoto).toHaveBeenCalledTimes(1);
    expect(takePhoto.mock.calls[0][0]).toBe(preview());
  });

  const blocked: { name: string; arrange: () => void; saving?: boolean }[] = [
    { name: '設定の読み込み中', arrange: () => native.getSettings.mockReturnValue(new Promise(() => {})) },
    { name: 'フォルダ未設定', arrange: () => native.getSettings.mockResolvedValue(EMPTY_SETTINGS) },
    { name: '設定の読み込みに失敗', arrange: () => native.getSettings.mockRejectedValue({ code: 'E_UNEXPECTED' }) },
    { name: '保存中', arrange: () => {}, saving: true },
  ];
  it.each(blocked)('UT-CS-034 ready=true でも、他の無効条件があれば撮影ボタンは無効のまま（$name）', async ({ arrange, saving }) => {
    arrange();
    await mount();
    if (saving) {
      await sendReady(true);
      await press('shutter-button');
      expect(takePhoto).toHaveBeenCalledTimes(1);
    }
    await sendReady(true);
    expect(isDisabled()).toBe(true);
    if (saving) {
      expect(shutter()).toHaveTextContent('保存しています…');
    }
    await press('shutter-button');
    expect(takePhoto).toHaveBeenCalledTimes(saving ? 1 : 0);
  });

  it('UT-CS-035 同じ ready の繰り返しでも状態が変わらない', async () => {
    await mount();
    const instance = preview();
    await sendReady(true);
    await sendReady(true);
    expect(isDisabled()).toBe(false);
    await press('shutter-button');
    expect(takePhoto).toHaveBeenCalledTimes(1);
    savingButton();

    await sendReady(true);
    expect(shutter()).toHaveTextContent('保存しています…');
    await sendReady(false);
    await sendReady(false);
    expect(isDisabled()).toBe(true);
    expect(screen.queryByTestId('camera-restart')).toBeNull();
    expect(preview()).toBe(instance);
  });
});

// ---- 自動撮影（O-05。UT-CS-036..060） ----

const AUTO_ON = { enabled: true, labels: ['dog'] };
const MSG_023_DOG = '自動で撮影しました（dog）: SNAP_20261220_101500.jpg';
const MSG_027 = '自動撮影する対象を選んでください';
const MSG_028 = '自動撮影の設定を保存できませんでした';
const MSG_012 = '分類モデルを読み込めませんでした。アプリを再インストールしてください';
const MSG_002 = '撮影するには、設定画面で保存先フォルダを選んでください';
const AUTO_OK = { ok: true, fileName: 'SNAP_20261220_101500.jpg', errorCode: null, trigger: 'auto', label: 'dog' };

const autoSwitch = () => screen.getByTestId('auto-capture-switch');
const switchDisabled = () => autoSwitch().props.disabled === true;
const pickDisabled = () => screen.getByTestId('auto-capture-pick').props.accessibilityState?.disabled === true;
const labelsText = () => screen.getByTestId('auto-capture-labels');
const statusEl = () => screen.queryByTestId('auto-capture-status');
const toggle = (on: boolean) => fireEvent(autoSwitch(), 'valueChange', on);
const sendAuto = (state: string, errorCode: string | null = null) =>
  act(async () => {
    preview().props.onAutoCaptureStatus({ nativeEvent: { state, errorCode } });
  });
const emitAny = (r: Record<string, unknown>) =>
  act(async () => {
    preview().props.onCaptureResult({ nativeEvent: r });
  });
const saveArgs = () => native.saveAutoCaptureSettings.mock.calls.map(c => c[0]);

/** autoOn state with a ready camera (preview, shutter and settings all loaded). */
async function mountAuto(auto: { enabled: boolean; labels: string[] } = AUTO_ON, settings: Settings = FOLDER_SET) {
  native.getAutoCaptureSettings.mockResolvedValue(auto);
  native.getSettings.mockResolvedValue(settings);
  await mount();
  await sendReady(true);
}

describe('CameraScreen 自動撮影: SnapCameraView へ渡す props', () => {
  it('UT-CS-036 autoCapture・targetLabels・threshold をネイティブビューへ渡す', async () => {
    const settings = deferred<Settings>();
    const auto = deferred<{ enabled: boolean; labels: string[] }>();
    native.getSettings.mockReturnValue(settings.promise);
    native.getAutoCaptureSettings.mockReturnValue(auto.promise);
    await mount();
    expect(preview().props.autoCapture).toBe(false);
    expect(preview().props.targetLabels).toEqual([]);
    expect(preview().props.threshold).toBe(0.5);

    await act(async () => {
      settings.resolve({ ...FOLDER_SET, confidenceThreshold: 0.7 });
      auto.resolve({ enabled: true, labels: ['dog', 'cat'] });
    });
    expect(preview().props.autoCapture).toBe(true);
    expect(preview().props.targetLabels).toEqual(['dog', 'cat']);
    expect(preview().props.threshold).toBe(0.7);
  });

  it.each([
    ['A すべてそろう', 'A'],
    ['B enabled=false', 'B'],
    ['C ラベルなし', 'C'],
    ['D フォルダ未設定', 'D'],
    ['E 設定の読み込み中', 'E'],
  ])('UT-CS-037 autoOn は 4 条件がそろったときだけ true（%s）', async (_name, kind) => {
    const saved = { A: AUTO_ON, B: { enabled: false, labels: ['dog'] }, C: { enabled: true, labels: [] }, D: AUTO_ON, E: AUTO_ON }[
      kind as 'A'
    ];
    native.getAutoCaptureSettings.mockResolvedValue(saved);
    if (kind === 'D') {
      native.getSettings.mockResolvedValue(EMPTY_SETTINGS);
    } else if (kind === 'E') {
      native.getSettings.mockReturnValue(new Promise(() => {}));
    }
    await mount();
    expect(preview().props.autoCapture).toBe(kind === 'A');
    expect(preview().props.targetLabels).toEqual(saved.labels);
  });

  it.each([
    ['A', 0.1, 0.1],
    ['B', 0.95, 0.95],
    ['C', null, 0.5],
  ])('UT-CS-038 しきい値は設定の値を渡し、読めなかったときは既定値（%s）', async (_n, threshold, expected) => {
    if (threshold === null) {
      native.getSettings.mockRejectedValue({ code: 'E_UNEXPECTED' });
    } else {
      native.getSettings.mockResolvedValue({ ...FOLDER_SET, confidenceThreshold: threshold });
    }
    await mount();
    expect(preview().props.threshold).toBe(expected);
  });
});

describe('CameraScreen 自動撮影: スイッチ・対象ラベル・保存', () => {
  it.each([
    ['A すべてそろう', 'A'],
    ['B 設定の読み込み中', 'B'],
    ['C フォルダ未設定', 'C'],
    ['D ラベルなし', 'D'],
    ['E getModelLabels 未決着', 'E'],
  ])('UT-CS-039 スイッチの有効・無効（%s）', async (_name, kind) => {
    native.getAutoCaptureSettings.mockResolvedValue(kind === 'D' ? { enabled: true, labels: [] } : AUTO_ON);
    if (kind === 'B') {
      native.getSettings.mockReturnValue(new Promise(() => {}));
    } else if (kind === 'C') {
      native.getSettings.mockResolvedValue(EMPTY_SETTINGS);
    } else if (kind === 'E') {
      native.getModelLabels.mockReturnValue(new Promise(() => {}));
    }
    await mount();
    if (kind === 'A') {
      expect(switchDisabled()).toBe(false);
      expect(autoSwitch().props.value).toBe(true);
    } else {
      expect(switchDisabled()).toBe(true);
    }
    if (kind === 'D') {
      expect(autoSwitch().props.value).toBe(false);
    }
  });

  it('UT-CS-040 スイッチを操作すると、表示をすぐ切り替えて設定を保存する', async () => {
    await mountAuto({ enabled: false, labels: ['dog'] });
    await toggle(true);
    await settled();
    expect(saveArgs()[0]).toEqual({ enabled: true, labels: ['dog'] });
    expect(preview().props.autoCapture).toBe(true);
    await toggle(false);
    await settled();
    expect(saveArgs()[1]).toEqual({ enabled: false, labels: ['dog'] });
    expect(preview().props.autoCapture).toBe(false);
    expect(screen.queryByTestId('toast')).toBeNull();
  });

  it('UT-CS-041 スイッチの保存に失敗したら MSG-028 を出し、スイッチを元に戻す', async () => {
    native.saveAutoCaptureSettings.mockRejectedValue(new Error('save failed'));
    await mountAuto({ enabled: false, labels: ['dog'] });
    await toggle(true);
    await settled();
    expect(screen.getByTestId('toast')).toHaveTextContent(MSG_028);
    expect(screen.getByTestId('toast')).toHaveStyle({ borderColor: colors.error });
    expect(autoSwitch().props.value).toBe(false);
    expect(preview().props.autoCapture).toBe(false);
  });

  it('UT-CS-042 「対象を選ぶ」はラベル一覧の読み込み後に押せ、選択画面を開く', async () => {
    native.getModelLabels.mockReturnValueOnce(new Promise(() => {}));
    await mountAuto({ enabled: true, labels: ['dog'] });
    expect(pickDisabled()).toBe(true);

    await screen.unmount();
    resetNativeMock(native);
    await mountAuto({ enabled: true, labels: ['dog'] });
    expect(pickDisabled()).toBe(false);
    await press('auto-capture-pick');
    expect(screen.getByTestId('label-picker')).toBeOnTheScreen();
    expect(screen.getByTestId('label-option-dog').props.accessibilityState.checked).toBe(true);
    expect(screen.queryAllByTestId(/^label-option-/)).toHaveLength(MODEL_LABELS.length);
  });

  it('UT-CS-043 選択画面で「決定」すると、閉じて対象を保存し、表示を更新する', async () => {
    await mountAuto();
    await press('auto-capture-pick');
    await press('label-option-cat');
    await press('label-done');
    await settled();
    expect(screen.queryByTestId('label-picker')).toBeNull();
    expect(saveArgs()[0]).toEqual({ enabled: true, labels: ['dog', 'cat'] });
    expect(labelsText()).toHaveTextContent('対象: dog, cat');
    expect(preview().props.targetLabels).toEqual(['dog', 'cat']);
    expect(preview().props.autoCapture).toBe(true);
  });

  it('UT-CS-044 対象を 0 件にして決定すると、自動撮影はオフになり案内を出す', async () => {
    await mountAuto();
    await press('auto-capture-pick');
    await press('label-option-dog');
    await press('label-done');
    await settled();
    expect(saveArgs()[0]).toEqual({ enabled: false, labels: [] });
    expect(labelsText()).toHaveTextContent(MSG_027);
    expect(switchDisabled()).toBe(true);
    expect(autoSwitch().props.value).toBe(false);
    expect(preview().props.autoCapture).toBe(false);
    expect(statusEl()).toBeNull();
  });

  it('UT-CS-045 選択画面で「キャンセル」すると、何も保存しない', async () => {
    await mountAuto();
    await press('auto-capture-pick');
    await press('label-option-cat');
    await press('label-cancel');
    await settled();
    expect(screen.queryByTestId('label-picker')).toBeNull();
    expect(native.saveAutoCaptureSettings).not.toHaveBeenCalled();
    expect(labelsText()).toHaveTextContent('対象: dog');
  });

  it('UT-CS-046 対象の保存に失敗したら MSG-028 を出し、表示を元に戻す', async () => {
    native.saveAutoCaptureSettings.mockRejectedValue(new Error('save failed'));
    await mountAuto();
    await press('auto-capture-pick');
    await press('label-option-cat');
    await press('label-done');
    await settled();
    expect(screen.getByTestId('toast')).toHaveTextContent(MSG_028);
    expect(screen.getByTestId('toast')).toHaveStyle({ borderColor: colors.error });
    expect(labelsText()).toHaveTextContent('対象: dog');
    expect(preview().props.targetLabels).toEqual(['dog']);
    expect(screen.queryByTestId('label-picker')).toBeNull();
  });

  it.each([
    ['A ラベルなし', MSG_027, 'A'],
    ['B 複数', '対象: dog, cat', 'B'],
    ['C MODEL_INVALID', MSG_012, 'C'],
    ['D コードなしの Error', MSG_099, 'D'],
  ])('UT-CS-047 対象ラベルの表示（%s）', async (_name, text, kind) => {
    native.getAutoCaptureSettings.mockResolvedValue(
      kind === 'A' ? { enabled: false, labels: [] } : kind === 'B' ? { enabled: true, labels: ['dog', 'cat'] } : AUTO_ON,
    );
    if (kind === 'C') {
      native.getModelLabels.mockRejectedValue({ code: 'MODEL_INVALID' });
    } else if (kind === 'D') {
      native.getModelLabels.mockRejectedValue(new Error('boom'));
    }
    await mount();
    expect(labelsText()).toHaveTextContent(text);
    if (kind === 'C' || kind === 'D') {
      expect(pickDisabled()).toBe(true);
      expect(switchDisabled()).toBe(true);
    }
  });
});

describe('CameraScreen 自動撮影: 状態の表示', () => {
  it.each([
    ['loading', null, '自動撮影: 準備しています…'],
    ['watching', null, '自動撮影: 対象が写るのを待っています'],
    ['waiting', null, '自動撮影: 撮影しました。対象が画面から外れると、次の撮影を待ちます'],
    ['saving', null, '自動撮影: 保存しています…'],
    ['error', 'MODEL_INVALID', MSG_012],
    ['error', null, MSG_099],
    ['off', null, null],
  ])('UT-CS-048 自動撮影の状態に応じた文言を出す（%s, %s）', async (state, errorCode, text) => {
    await mountAuto();
    await sendAuto(state, errorCode);
    if (text === null) {
      expect(statusEl()).toBeNull();
    } else {
      expect(statusEl()).toHaveTextContent(text);
    }
  });

  it.each([
    ['A enabled=false', { enabled: false, labels: ['dog'] }, FOLDER_SET],
    ['B フォルダ未設定', AUTO_ON, EMPTY_SETTINGS],
  ])('UT-CS-049 autoOn でないなら、状態を受けても表示しない（%s）', async (_n, auto, settings) => {
    await mountAuto(auto, settings);
    await sendAuto('watching');
    expect(statusEl()).toBeNull();
  });

  it.each([
    ['A スイッチ off → on', 'A'],
    ['B フォーカスを離れて戻る', 'B'],
    ['C 前面を離れて戻る', 'C'],
  ])('UT-CS-050 オフ・離脱で状態を off に戻し、古い文言を残さない（%s）', async (_n, kind) => {
    await mountAuto();
    await sendAuto('watching');
    expect(statusEl()).toHaveTextContent('自動撮影: 対象が写るのを待っています');

    if (kind === 'A') {
      await toggle(false);
      await settled();
      expect(statusEl()).toBeNull();
      await toggle(true);
      await settled();
    } else {
      if (kind === 'B') {
        focused = false;
      } else {
        foreground = false;
      }
      await rerender();
      expect(statusEl()).toBeNull();
      if (kind === 'B') {
        focused = true;
      } else {
        foreground = true;
      }
      await rerender();
    }
    expect(statusEl()).toBeNull();
    await sendAuto('loading');
    expect(statusEl()).toHaveTextContent('自動撮影: 準備しています…');
  });
});

describe('CameraScreen 自動撮影: 結果と撮影ボタン', () => {
  it('UT-CS-051 自動撮影の保存結果は「自動で撮影しました（ラベル）: ファイル名」を表示する', async () => {
    await mountAuto();
    await emitAny(AUTO_OK);
    expect(screen.getByTestId('toast')).toHaveTextContent(MSG_023_DOG);
    expect(screen.getByTestId('toast')).toHaveStyle({ borderColor: colors.success });
    expect(screen.queryByText(/保存しました（次回の処理で分類・送信します）/)).toBeNull();
  });

  it.each([
    ['E_CAPTURE_FAILED', { ok: false, fileName: null, errorCode: 'E_CAPTURE_FAILED' }, '撮影に失敗しました。もう一度お試しください'],
    [
      'FOLDER_PERMISSION_LOST',
      { ok: false, fileName: null, errorCode: 'FOLDER_PERMISSION_LOST' },
      '対象フォルダにアクセスできません。設定画面でフォルダを選び直してください',
    ],
    ['ファイル名なし', { ok: true, fileName: null, errorCode: null }, MSG_099],
  ])('UT-CS-052 自動撮影の失敗は、エラーコードに応じた文言をエラー表示する（%s）', async (_n, result, text) => {
    await mountAuto();
    await emitAny({ ...result, trigger: 'auto', label: 'dog' });
    expect(screen.getByTestId('toast')).toHaveTextContent(text);
    expect(screen.getByTestId('toast')).toHaveStyle({ borderColor: colors.error });
  });

  it('UT-CS-053 自動撮影の結果は、手動撮影の「保存しています…」を解除しない', async () => {
    await mountReady();
    await press('shutter-button');
    savingButton();
    await emitAny(AUTO_OK);
    savingButton();
    expect(screen.getByTestId('toast')).toHaveTextContent(MSG_023_DOG);

    await emitAny({ ...OK, trigger: 'manual', label: null });
    idleButton();
    expect(screen.getByTestId('toast')).toHaveTextContent(OK_TEXT);
  });

  it.each([
    ['A trigger なし', OK],
    ['B trigger=other', { ...OK, trigger: 'other', label: null }],
  ])('UT-CS-054 trigger がない・不明な結果は手動の結果として扱う（%s）', async (_n, result) => {
    await mountReady();
    await press('shutter-button');
    savingButton();
    await emitAny(result);
    idleButton();
    expect(screen.getByTestId('toast')).toHaveTextContent(OK_TEXT);
  });

  it('UT-CS-054 C 自動撮影で label が null でも例外にならない', async () => {
    await mountReady();
    await emitAny({ ...OK, fileName: 'SNAP_20261220_101500.jpg', trigger: 'auto', label: null });
    expect(screen.getByTestId('toast')).toHaveTextContent('自動で撮影しました（）: SNAP_20261220_101500.jpg');
  });

  it('UT-CS-055 自動撮影の保存中は撮影ボタンを押せず、文言は「撮影」のまま', async () => {
    await mountAuto();
    await sendAuto('saving');
    expect(isDisabled()).toBe(true);
    expect(shutter()).toHaveTextContent('撮影');
    await press('shutter-button');
    expect(takePhoto).not.toHaveBeenCalled();

    await sendAuto('waiting');
    expect(isDisabled()).toBe(false);
    await press('shutter-button');
    expect(takePhoto).toHaveBeenCalledTimes(1);
  });

  it('UT-CS-056 自動撮影がオフなら、状態が saving でも撮影ボタンは無効にならない', async () => {
    await mountAuto();
    await sendAuto('saving');
    expect(isDisabled()).toBe(true);
    await toggle(false);
    await settled();
    expect(isDisabled()).toBe(false);
    await press('shutter-button');
    expect(takePhoto).toHaveBeenCalledTimes(1);
  });

  it.each(['watching', 'waiting', 'loading'])(
    'UT-CS-057 自動撮影中（%s）も、手動の撮影ボタンで撮影できる',
    async state => {
      await mountAuto();
      await sendAuto(state);
      expect(isDisabled()).toBe(false);
      await press('shutter-button');
      expect(takePhoto).toHaveBeenCalledTimes(1);
      savingButton();
    },
  );

  it('UT-CS-058 フォルダ未設定のときは、自動撮影の保存値がオンでも監視せず、案内を出す', async () => {
    await mountAuto(AUTO_ON, EMPTY_SETTINGS);
    expect(preview().props.autoCapture).toBe(false);
    expect(switchDisabled()).toBe(true);
    expect(autoSwitch().props.value).toBe(false);
    expect(screen.getByText(MSG_002)).toBeOnTheScreen();
    expect(statusEl()).toBeNull();
  });

  it('UT-CS-059 権限がないときは、自動撮影の操作を出さない', async () => {
    permission = 'denied';
    native.getModelLabels.mockRejectedValue({ code: 'MODEL_INVALID' });
    await mount();
    for (const id of ['auto-capture-switch', 'auto-capture-pick', 'label-picker']) {
      expect(screen.queryByTestId(id)).toBeNull();
    }
    expect(screen.getByTestId('camera-permission')).toBeOnTheScreen();
  });

  it.each(['resolve', 'reject'])('UT-CS-060 アンマウント後に読み込みが決着しても警告が出ない（%s）', async kind => {
    const consoleError = jest.spyOn(console, 'error').mockImplementation(() => {});
    const labels = deferred<string[]>();
    const auto = deferred<{ enabled: boolean; labels: string[] }>();
    native.getModelLabels.mockReturnValue(labels.promise);
    native.getAutoCaptureSettings.mockReturnValue(auto.promise);
    const r = await render(<CameraScreen />);
    await settled();
    await r.unmount();
    await act(async () => {
      if (kind === 'resolve') {
        labels.resolve(MODEL_LABELS);
        auto.resolve(AUTO_ON);
      } else {
        labels.reject({ code: 'MODEL_INVALID' });
        auto.reject(new Error('x'));
      }
    });
    expect(consoleError).not.toHaveBeenCalled();
  });

  it.each(['resolve', 'reject'])('UT-CS-060 アンマウント後に保存が決着しても警告が出ない（%s）', async kind => {
    const consoleError = jest.spyOn(console, 'error').mockImplementation(() => {});
    const save = deferred<{ enabled: boolean; labels: string[] }>();
    native.saveAutoCaptureSettings.mockReturnValue(save.promise);
    native.getAutoCaptureSettings.mockResolvedValue({ enabled: false, labels: ['dog'] });
    const r = await render(<CameraScreen />);
    await settled();
    // Do not await the handler's Promise: it is the pending save.
    await act(async () => {
      void toggle(true);
    });
    await settled();
    await r.unmount();
    await act(async () => {
      if (kind === 'resolve') {
        save.resolve(AUTO_ON);
      } else {
        save.reject(new Error('x'));
      }
    });
    expect(consoleError).not.toHaveBeenCalled();
  });
});
