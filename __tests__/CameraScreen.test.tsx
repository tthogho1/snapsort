/**
 * CameraScreen. Spec: docs/tests/unit/camera-screen.md (UT-CS-001..035).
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
import { EMPTY_SETTINGS, createNativeMock, resetNativeMock } from '../src/test/mockSnapSort';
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
