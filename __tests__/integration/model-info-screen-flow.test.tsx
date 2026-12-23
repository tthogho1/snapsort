/**
 * Model info flow: the model information section of SettingsScreen <-> mocked TurboModule
 * (getModelInfo), rendered through the real <App />.
 * Spec: docs/tests/integration/model-info-screen-flow.md (IT-MI-001..007).
 */
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react-native';
import { Linking } from 'react-native';
import App from '../../src/App';
import { ja as MSG } from '../../src/i18n';
import NativeSnapSort from '../../src/specs/NativeSnapSort';
import { goToTab, isDisabled, press, settled } from '../../src/test/flowHelpers';
import {
  COMPLETE_SETTINGS,
  createNativeMock,
  deferred,
  resetNativeMock,
} from '../../src/test/mockSnapSort';
import type { ModelInfo } from '../../src/types';

jest.mock('../../src/specs/NativeSnapSort', () => ({
  __esModule: true,
  default: require('../../src/test/mockSnapSort').createNativeMock(),
}));

const native = NativeSnapSort as unknown as ReturnType<typeof createNativeMock>;

const MODEL: ModelInfo = { name: 'yolo26n-coco', version: '1', numClasses: 80, inputSize: 640 };
const SOURCE_URL = 'https://github.com/tthogho1/snapsort';

beforeEach(() => {
  resetNativeMock(native);
  native.getModelInfo.mockResolvedValue(MODEL);
});

afterEach(() => {
  jest.restoreAllMocks();
});

async function openSettings() {
  const view = await render(<App />);
  await goToTab('settings');
  await screen.findByTestId('settings-screen');
  return view;
}

const modelInfo = () => screen.getByTestId('model-info');

describe('IT-MI モデル情報表示フロー', () => {
  it('IT-MI-001 成功時に「名前@版（N クラス）」とライセンス・ソース URL が表示される', async () => {
    await openSettings();

    expect(await screen.findByText('yolo26n-coco@1（80 クラス）')).toBeOnTheScreen();
    expect(screen.getByText('ライセンス: AGPL-3.0')).toBeOnTheScreen();
    expect(screen.getByText(SOURCE_URL)).toBeOnTheScreen();
    expect(screen.queryByText(/640/)).toBeNull();
  });

  it('IT-MI-002 取得中は「—」が出て、ライセンスと URL は出ており、入力と保存が使える', async () => {
    native.getModelInfo.mockReturnValue(new Promise<ModelInfo>(() => {}));
    await openSettings();
    await waitFor(() => expect(native.getModelInfo).toHaveBeenCalledTimes(1));

    expect(modelInfo()).toHaveTextContent('—');
    expect(screen.getByText('ライセンス: AGPL-3.0')).toBeOnTheScreen();
    expect(screen.getByText(SOURCE_URL)).toBeOnTheScreen();

    await fireEvent.changeText(screen.getByTestId('input-bucket'), 'typed-bucket');
    expect(screen.getByTestId('input-bucket').props.value).toBe('typed-bucket');
    expect(isDisabled('save-button')).toBe(false);
    await press('save-button');
    await waitFor(() => expect(native.saveSettings).toHaveBeenCalledTimes(1));
    expect(modelInfo()).toHaveTextContent('—');
  });

  it.each([
    ['(a) MODEL_INVALID', { code: 'MODEL_INVALID' }],
    ['(b) code のない例外', new Error('x')],
  ])('IT-MI-003 取得に失敗すると「—」のままで、エラー表示も他機能の阻害もない %s', async (_name, error) => {
    const consoleError = jest.spyOn(console, 'error').mockImplementation(() => {});
    native.getModelInfo.mockRejectedValue(error);
    native.getSettings.mockResolvedValue(COMPLETE_SETTINGS);
    await openSettings();
    await waitFor(() => expect(native.getModelInfo).toHaveBeenCalledTimes(1));
    await settled();

    expect(modelInfo()).toHaveTextContent('—');
    expect(screen.queryByTestId('toast')).toBeNull();
    expect(screen.queryByText(MSG.MSG_012)).toBeNull();
    expect(screen.queryByText(MSG.MSG_099)).toBeNull();

    // Connection test (saved settings) and save keep working.
    await waitFor(() => expect(isDisabled('test-button')).toBe(false));
    await press('test-button');
    expect(await screen.findByText(MSG.MSG_032)).toBeOnTheScreen();
    await fireEvent.changeText(screen.getByTestId('input-bucket'), 'other');
    await waitFor(() => expect(isDisabled('save-button')).toBe(false));
    await press('save-button');
    expect(await screen.findByText(MSG.MSG_030)).toBeOnTheScreen();
    expect(modelInfo()).toHaveTextContent('—');
    expect(consoleError).not.toHaveBeenCalled();
  });

  it('IT-MI-004 取得は設定画面の表示時に 1 回だけで、再描画・タブ切替・保存で再取得しない', async () => {
    const { rerender } = await openSettings();
    expect(await screen.findByText('yolo26n-coco@1（80 クラス）')).toBeOnTheScreen();

    await rerender(<App />);
    await goToTab('home');
    await screen.findByTestId('home-screen');
    await goToTab('settings');
    await settled();
    await press('save-button');
    expect(await screen.findByText(MSG.MSG_030)).toBeOnTheScreen();

    expect(native.getModelInfo).toHaveBeenCalledTimes(1);
    expect(screen.getByText('yolo26n-coco@1（80 クラス）')).toBeOnTheScreen();
  });

  it.each([
    ['解決', 'resolve'],
    ['reject', 'reject'],
  ] as const)('IT-MI-005 取得完了前にアンマウントしても、%s されたときに状態更新が起きない', async (_name, mode) => {
    const consoleError = jest.spyOn(console, 'error').mockImplementation(() => {});
    const d = deferred<ModelInfo>();
    native.getModelInfo.mockReturnValue(d.promise);
    const { unmount } = await openSettings();
    await waitFor(() => expect(native.getModelInfo).toHaveBeenCalledTimes(1));

    await unmount();
    await act(async () => {
      if (mode === 'resolve') {
        d.resolve(MODEL);
      } else {
        d.reject({ code: 'MODEL_INVALID' });
      }
    });

    expect(consoleError).not.toHaveBeenCalled();
  });

  it.each([
    ['(a) version 2・1 クラス', { name: 'm-one', version: '2', numClasses: 1, inputSize: 640 }, 'm-one@2（1 クラス）'],
    [
      '(b) 1000 クラス・記号入りの名前',
      { name: 'yolo-v8.n_x', version: '12', numClasses: 1000, inputSize: 640 },
      'yolo-v8.n_x@12（1000 クラス）',
    ],
  ])('IT-MI-006 表記は「名前@版（N クラス）」で、クラス数は整数 %s', async (_name, info, expected) => {
    native.getModelInfo.mockResolvedValue(info);
    await openSettings();

    expect(await screen.findByText(expected)).toBeOnTheScreen();
    expect(modelInfo()).not.toHaveTextContent(/\d[.,]\d/);
  });

  it('IT-MI-007 ソースコードの URL を押すと、そのリンクが開かれる', async () => {
    const openURL = jest.spyOn(Linking, 'openURL').mockResolvedValue(undefined);
    await openSettings();

    const link = screen.getByText(SOURCE_URL);
    expect(link).toHaveProp('accessibilityRole', 'link');
    expect(screen.getByRole('link', { name: SOURCE_URL })).toBeOnTheScreen();
    await fireEvent.press(link);

    expect(openURL).toHaveBeenCalledTimes(1);
    expect(openURL).toHaveBeenCalledWith(SOURCE_URL);
  });
});
