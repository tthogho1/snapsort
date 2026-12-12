/**
 * App root, tabs and the camera screen connection. Spec: docs/tests/unit/app.md (UT-APP-*).
 * (Screen flows live in App.test.tsx.)
 */
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react-native';
import React from 'react';
import { DeviceEventEmitter, PermissionsAndroid, StatusBar } from 'react-native';
import App from '../src/App';
import { pinAppState, restoreAppState } from '../src/test/appState';
import NativeSnapSort from '../src/specs/NativeSnapSort';
import type { BatchStatus, Settings } from '../src/types';
import { EMPTY_SETTINGS, createNativeMock, deferred, resetNativeMock } from '../src/test/mockSnapSort';

jest.mock('../src/specs/NativeSnapSort', () => ({
  __esModule: true,
  default: require('../src/test/mockSnapSort').createNativeMock(),
}));

const native = NativeSnapSort as unknown as ReturnType<typeof createNativeMock>;

let permCheck: jest.SpyInstance;
let permRequest: jest.SpyInstance;

beforeEach(() => {
  resetNativeMock(native);
  // The RN preset's AppState.currentState is a jest.fn: pin the app to the foreground.
  pinAppState('active');
  permCheck = jest.spyOn(PermissionsAndroid, 'check').mockResolvedValue(true);
  permRequest = jest.spyOn(PermissionsAndroid, 'request').mockResolvedValue('granted');
});

afterEach(() => {
  jest.restoreAllMocks();
  restoreAppState();
});

const press = (testID: string) => fireEvent.press(screen.getByTestId(testID));
const settled = () => act(async () => {});
const selected = (testID: string) => screen.getByTestId(testID).props.accessibilityState?.selected === true;

describe('App shell', () => {
  it('UT-APP-001 起動時はホーム画面が表示される', async () => {
    await render(<App />);
    expect(await screen.findByTestId('home-screen')).toBeOnTheScreen();
    expect(screen.getAllByText('snapsort').length).toBeGreaterThan(0);
    expect(screen.queryByTestId('camera-screen')).toBeNull();
    expect(screen.queryByTestId('settings-screen')).toBeNull();
  });

  it('UT-APP-002 下部に 3 つのタブが、ホーム・カメラ・設定の順で並ぶ', async () => {
    await render(<App />);
    await screen.findByTestId('home-screen');
    // Tabs are not exposed with role "tab" here: walk the host tree (document order) by testID.
    const ids = screen.container
      .queryAll(el => typeof el.props.testID === 'string' && el.props.testID.startsWith('tab-'))
      .map(el => el.props.testID as string);
    expect([...new Set(ids)]).toEqual(['tab-home', 'tab-camera', 'tab-settings']);
    expect(screen.getByTestId('tab-home')).toHaveTextContent(/ホーム$/);
    expect(screen.getByTestId('tab-camera')).toHaveTextContent(/カメラ$/);
    expect(screen.getByTestId('tab-settings')).toHaveTextContent(/設定$/);
  });

  it('UT-APP-003 初期状態で選択されているのはホームのタブだけ', async () => {
    await render(<App />);
    await screen.findByTestId('home-screen');
    expect(selected('tab-home')).toBe(true);
    expect(selected('tab-camera')).toBe(false);
    expect(selected('tab-settings')).toBe(false);
  });

  it('UT-APP-004 カメラのタブを押すとカメラ画面が表示される', async () => {
    await render(<App />);
    await screen.findByTestId('home-screen');
    await press('tab-camera');
    expect(await screen.findByTestId('camera-screen')).toBeOnTheScreen();
    expect(await screen.findByTestId('camera-preview')).toBeOnTheScreen();
    expect(screen.getByTestId('shutter-button')).toHaveTextContent('撮影');
    expect(screen.queryByText('カメラは準備中です')).toBeNull();
    expect(
      screen.queryByText('撮影した写真を対象フォルダに保存する機能は、次のバージョンで追加します。'),
    ).toBeNull();
    // The header title and the tab label are both "カメラ".
    expect(screen.getAllByText('カメラ').length).toBeGreaterThanOrEqual(2);
    expect(selected('tab-camera')).toBe(true);
    expect(selected('tab-home')).toBe(false);
  });

  it('UT-APP-005 カメラ画面はタブを開いたときにだけカメラの権限を確認する', async () => {
    await render(<App />);
    await screen.findByTestId('home-screen');
    await settled();
    for (const key of ['startBatch', 'cancelBatch', 'saveSettings', 'pickTargetFolder', 'testConnection'] as const) {
      native[key].mockClear();
    }
    expect(permCheck).not.toHaveBeenCalled();
    expect(permRequest).not.toHaveBeenCalled();

    await press('tab-camera');
    await screen.findByTestId('camera-screen');
    await waitFor(() => expect(permCheck).toHaveBeenCalledTimes(1));
    expect(permCheck).toHaveBeenCalledWith(PermissionsAndroid.PERMISSIONS.CAMERA);
    expect(permRequest).not.toHaveBeenCalled();
    expect(native.startBatch).not.toHaveBeenCalled();
    expect(native.cancelBatch).not.toHaveBeenCalled();
    expect(native.saveSettings).not.toHaveBeenCalled();
    expect(native.pickTargetFolder).not.toHaveBeenCalled();
    expect(native.testConnection).not.toHaveBeenCalled();
  });

  it('UT-APP-005 権限がなければ案内が表示され、プレビューと撮影ボタンは表示されない', async () => {
    permCheck.mockResolvedValue(false);
    permRequest.mockResolvedValue('denied');
    await render(<App />);
    await screen.findByTestId('home-screen');
    await press('tab-camera');
    expect(await screen.findByTestId('camera-permission')).toBeOnTheScreen();
    expect(screen.queryByTestId('camera-preview')).toBeNull();
    expect(screen.queryByTestId('shutter-button')).toBeNull();
  });

  it('UT-APP-006 設定のタブを押すと設定画面が表示される', async () => {
    await render(<App />);
    await screen.findByTestId('home-screen');
    await press('tab-settings');
    expect(await screen.findByTestId('settings-screen')).toBeOnTheScreen();
    expect(screen.getAllByText('設定').length).toBeGreaterThanOrEqual(2); // header title + tab label
    expect(selected('tab-settings')).toBe(true);
  });

  it('UT-APP-007 タブを一巡してホームに戻れる', async () => {
    await render(<App />);
    await screen.findByTestId('home-screen');
    await settled();
    expect(native.getSettings).toHaveBeenCalledTimes(1);

    await press('tab-camera');
    expect(await screen.findByTestId('camera-screen')).toBeTruthy();
    await settled();
    // Home first load + Camera first load.
    expect(native.getSettings).toHaveBeenCalledTimes(2);
    await press('tab-settings');
    expect(await screen.findByTestId('settings-screen')).toBeTruthy();
    await settled();
    await press('tab-home');
    expect(await screen.findByTestId('home-screen')).toBeTruthy();
    await settled();

    // Home first + Camera first + Settings first + Home refocus.
    expect(native.getSettings).toHaveBeenCalledTimes(4);
    // Spec: each screen that uses batch state reads it once on mount (Home + Settings).
    expect(native.getBatchStatus).toHaveBeenCalledTimes(2);
  });

  it('UT-APP-008 現在のタブをもう一度押しても画面は変わらない', async () => {
    const consoleError = jest.spyOn(console, 'error').mockImplementation(() => {});
    await render(<App />);
    await screen.findByTestId('home-screen');
    for (let i = 0; i < 3; i++) {
      await press('tab-home');
    }
    expect(screen.getByTestId('home-screen')).toBeOnTheScreen();
    expect(selected('tab-home')).toBe(true);

    for (let i = 0; i < 2; i++) {
      await press('tab-camera');
    }
    expect(await screen.findByTestId('camera-screen')).toBeOnTheScreen();
    expect(selected('tab-camera')).toBe(true);
    expect(consoleError).not.toHaveBeenCalled();
  });

  it('UT-APP-009 ホームの設定を開くボタンから設定タブへ移動できる', async () => {
    native.getSettings.mockResolvedValue(EMPTY_SETTINGS);
    await render(<App />);
    await fireEvent.press(await screen.findByTestId('setup-banner-action'));
    expect(await screen.findByTestId('settings-screen')).toBeOnTheScreen();
    expect(selected('tab-settings')).toBe(true);
  });

  it('UT-APP-010 ネイティブの取得が失敗しても、アプリは表示とタブ移動を続けられる', async () => {
    const consoleError = jest.spyOn(console, 'error').mockImplementation(() => {});
    native.getSettings.mockRejectedValue({ code: 'E_UNEXPECTED' });
    native.getBatchStatus.mockRejectedValue({ code: 'E_UNEXPECTED' });
    await render(<App />);
    expect(await screen.findByTestId('home-screen')).toBeOnTheScreen();
    await settled();
    await press('tab-camera');
    expect(await screen.findByTestId('camera-screen')).toBeOnTheScreen();
    expect(consoleError).not.toHaveBeenCalled();
  });

  it('UT-APP-011 ステータスバーは dark-content で表示する', async () => {
    // <StatusBar> renders no host element; it registers its props via pushStackEntry on mount.
    const push = jest.spyOn(StatusBar, 'pushStackEntry');
    await render(<App />);
    await screen.findByTestId('home-screen');
    expect(push).toHaveBeenCalled();
    expect(push.mock.calls[0][0].barStyle).toBe('dark-content');
  });

  it('UT-APP-012 アンマウントしても警告や例外が出ない', async () => {
    const consoleError = jest.spyOn(console, 'error').mockImplementation(() => {});
    const settings = deferred<Settings>();
    const batch = deferred<BatchStatus | null>();
    native.getSettings.mockReturnValue(settings.promise);
    native.getBatchStatus.mockReturnValue(batch.promise);

    const { unmount } = await render(<App />);
    await unmount();
    await act(async () => {
      settings.resolve(EMPTY_SETTINGS);
      batch.resolve(null);
    });

    expect(consoleError).not.toHaveBeenCalled();
    expect(DeviceEventEmitter.listenerCount('onBatchProgress')).toBe(0);
  });
});
