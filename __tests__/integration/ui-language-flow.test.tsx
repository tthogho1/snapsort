/**
 * UI language flow (O-06): LanguageProvider <-> SettingsScreen language row <-> every screen <->
 * mocked TurboModule (getLanguageSettings / saveLanguage), rendered through the real <App />.
 * Spec: docs/tests/integration/ui-language-flow.md (IT-LANG-001..026, jest).
 */
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react-native';
import { AppState, PermissionsAndroid } from 'react-native';
import App from '../../src/App';
import NativeSnapSort from '../../src/specs/NativeSnapSort';
import { Commands } from '../../src/specs/SnapCameraViewNativeComponent';
import { pinAppState, restoreAppState } from '../../src/test/appState';
import { asMock, goToTab, isDisabled, press, settled } from '../../src/test/flowHelpers';
import { hasJapanese } from '../../src/test/i18nContext';
import {
  COMPLETE_SETTINGS,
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

type Option = 'auto' | 'ja' | 'en';

const SAVED: Settings = {
  targetFolderUri: 'content://test/tree/primary%3ATest',
  targetFolderName: 'Test',
  awsRegion: 'ap-northeast-1',
  bucket: 'snapsort-test',
  basePrefix: 'snapsort',
  identityPoolId: 'ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef',
  confidenceThreshold: 0.55,
};
const FILE = 'SNAP_20261221_101530.jpg';

let check: jest.SpyInstance;
let request: jest.SpyInstance;

beforeEach(() => {
  resetNativeMock(native);
  native.getSettings.mockResolvedValue(COMPLETE_SETTINGS);
  takePhoto.mockClear();
  pinAppState('active');
  jest.spyOn(AppState, 'addEventListener').mockImplementation((() => ({ remove: () => {} })) as never);
  check = jest.spyOn(PermissionsAndroid, 'check').mockResolvedValue(true);
  request = jest.spyOn(PermissionsAndroid, 'request').mockResolvedValue('granted');
});

afterEach(() => {
  jest.useRealTimers();
  jest.restoreAllMocks();
  restoreAppState();
});

// ---- helpers ---------------------------------------------------------------------------------

const withLanguage = (language: string, deviceLanguage: string) =>
  native.getLanguageSettings.mockResolvedValue({ language, deviceLanguage });

async function openApp() {
  const view = await render(<App />);
  await screen.findByTestId('home-screen');
  await settled();
  return view;
}

async function openSettings() {
  await goToTab('settings');
  await screen.findByTestId('settings-screen');
  await settled();
}

async function openCamera() {
  await goToTab('camera');
  await screen.findByTestId('camera-screen');
  await settled();
}

const preview = () => screen.getByTestId('camera-preview');
const sendReady = (ready: boolean) =>
  act(async () => {
    preview().props.onCameraReadyChange({ nativeEvent: { ready } });
  });
const emitResult = (r: object) =>
  act(async () => {
    preview().props.onCaptureResult({ nativeEvent: r });
  });
const readyCamera = async () => {
  await openCamera();
  await waitFor(() => expect(preview().props.active).toBe(true));
  await sendReady(true);
  await waitFor(() => expect(isDisabled('shutter-button')).toBe(false));
};

/** The visible text of the whole screen tree (props such as placeholders are not included). */
function screenText(): string {
  const walk = (node: unknown): string => {
    if (node == null) {
      return '';
    }
    if (typeof node === 'string') {
      return node;
    }
    if (Array.isArray(node)) {
      return node.map(walk).join(' ');
    }
    return walk((node as { children?: unknown }).children);
  };
  return walk(screen.toJSON());
}

/** No Japanese is left, apart from the option name 日本語 of the language row. */
const expectNoJapanese = () => expect(hasJapanese(screenText().split('日本語').join(''))).toBe(false);

const expectTabs = (home: string, camera: string, settings: string) => {
  expect(screen.getByTestId('tab-home')).toHaveTextContent(new RegExp(home));
  expect(screen.getByTestId('tab-camera')).toHaveTextContent(new RegExp(camera));
  expect(screen.getByTestId('tab-settings')).toHaveTextContent(new RegExp(settings));
};

const checkedOptions = () =>
  (['auto', 'ja', 'en'] as Option[]).filter(
    o => screen.getByTestId(`language-${o}`).props.accessibilityState?.checked === true,
  );

const value = (testID: string) => screen.getByTestId(testID).props.value;
const saveErrors = (...errors: { field: string; code: string }[]) => ({ ok: false, errors });

/** saveLanguage calls that wait for the test, in call order. */
function holdLanguageSaves() {
  const calls: { language: string; d: ReturnType<typeof deferred<undefined>> }[] = [];
  native.saveLanguage.mockImplementation((language: string) => {
    const d = deferred<undefined>();
    calls.push({ language, d });
    return d.promise;
  });
  return calls;
}

const EN_MSG_035 = 'Could not save the language';
const JA_MSG_035 = '表示言語を保存できませんでした';

// ---- start-up (IT-LANG-001..006) -------------------------------------------------------------

describe('IT-LANG 起動時の言語', () => {
  it('IT-LANG-001 設定 Auto・端末が英語のとき、全画面が英語', async () => {
    withLanguage('auto', 'en');
    await openApp();

    expectTabs('Home', 'Camera', 'Settings');
    expect(screen.getByText('Target folder')).toBeOnTheScreen();
    expect(screen.getByTestId('start-button')).toHaveTextContent('Start processing');
    expectNoJapanese();

    await readyCamera();
    expect(screen.getByText('Auto-capture')).toBeOnTheScreen();
    expect(screen.getByTestId('auto-capture-pick')).toHaveTextContent('Choose targets');
    expect(screen.getByTestId('shutter-button')).toHaveTextContent('Take photo');
    expectNoJapanese();

    await openSettings();
    expect(screen.getByText('Language')).toBeOnTheScreen();
    expect(screen.getByText('S3 destination')).toBeOnTheScreen();
    expect(screen.getByText('Classification')).toBeOnTheScreen();
    expect(screen.getByText('Model')).toBeOnTheScreen();
    expect(screen.getByTestId('pick-folder-button')).toHaveTextContent('Choose folder');
    expect(screen.getByTestId('save-button')).toHaveTextContent('Save');
    expect(screen.getByTestId('test-button')).toHaveTextContent('Test connection');
    expectNoJapanese();
  });

  it('IT-LANG-002 設定 Auto・端末が日本語のとき、全画面が日本語', async () => {
    withLanguage('auto', 'ja');
    await openApp();

    expectTabs('ホーム', 'カメラ', '設定');
    expect(screen.getByText('対象フォルダ')).toBeOnTheScreen();
    expect(screen.getByTestId('start-button')).toHaveTextContent('処理を開始');
    expect(screen.queryByText('Start processing')).toBeNull();

    await readyCamera();
    expect(screen.getByText('自動撮影')).toBeOnTheScreen();
    expect(screen.getByTestId('auto-capture-pick')).toHaveTextContent('対象を選ぶ');
    expect(screen.getByTestId('shutter-button')).toHaveTextContent('撮影');
    expect(screen.queryByText('Auto-capture')).toBeNull();

    await openSettings();
    expect(screen.getByText('表示言語')).toBeOnTheScreen();
    expect(screen.getByTestId('save-button')).toHaveTextContent('保存');
    expect(screen.getByTestId('test-button')).toHaveTextContent('接続テスト');
    for (const english of ['Save', 'Test connection', 'Choose folder', 'Language', 'Settings', 'Home', 'Camera']) {
      expect(screen.queryByText(english)).toBeNull();
    }
  });

  it('IT-LANG-003 (a) 保存が en・端末が ja のとき英語、(b) 保存が ja・端末が en のとき日本語', async () => {
    withLanguage('en', 'ja');
    const first = await openApp();
    expectTabs('Home', 'Camera', 'Settings');
    expect(screen.getByTestId('start-button')).toHaveTextContent('Start processing');
    await openSettings();
    expect(checkedOptions()).toEqual(['en']);
    expect(screen.getByTestId('language-auto')).toHaveTextContent('Auto (device: 日本語)');
    await first.unmount();

    withLanguage('ja', 'en');
    await openApp();
    expectTabs('ホーム', 'カメラ', '設定');
    expect(screen.getByTestId('start-button')).toHaveTextContent('処理を開始');
    await openSettings();
    expect(checkedOptions()).toEqual(['ja']);
    expect(screen.getByTestId('language-auto')).toHaveTextContent('自動（端末の言語: English）');
  });

  it('IT-LANG-004 言語が分かるまで何も描画せず、分かったら最初から英語で描画する', async () => {
    const d = deferred<{ language: string; deviceLanguage: string }>();
    native.getLanguageSettings.mockReturnValue(d.promise);
    await render(<App />);
    await settled();

    expect(screen.queryByTestId('tab-home')).toBeNull();
    expect(screen.queryByTestId('home-screen')).toBeNull();
    expect(screenText().trim()).toBe('');
    expect(native.getLanguageSettings).toHaveBeenCalledTimes(1);

    await act(async () => d.resolve({ language: 'en', deviceLanguage: 'ja' }));
    await screen.findByTestId('home-screen');
    expectTabs('Home', 'Camera', 'Settings');
    expectNoJapanese();
    expect(native.getLanguageSettings).toHaveBeenCalledTimes(1);
  });

  it.each([
    ['(a) ja-JP', 'ja-JP', ['ホーム', 'カメラ', '設定']],
    ['(b) en-US', 'en-US', ['Home', 'Camera', 'Settings']],
  ])('IT-LANG-005 %s: getLanguageSettings が失敗しても起動し、JS のロケールで Auto になる', async (_label, locale, tabs) => {
    const consoleError = jest.spyOn(console, 'error').mockImplementation(() => {});
    jest.spyOn(Intl, 'DateTimeFormat').mockImplementation((() => ({
      resolvedOptions: () => ({ locale }),
      format: () => '',
    })) as never);
    native.getLanguageSettings.mockRejectedValue({ code: 'E_UNEXPECTED' });

    await openApp();
    expectTabs(tabs[0], tabs[1], tabs[2]);
    await openSettings();
    expect(checkedOptions()).toEqual(['auto']);
    expect(consoleError).not.toHaveBeenCalled();
  });

  it('IT-LANG-006 (a) 未知の端末言語は英語、(b) 未知の保存値は Auto', async () => {
    withLanguage('auto', 'fr');
    const first = await openApp();
    expectTabs('Home', 'Camera', 'Settings');
    expect(screen.getByTestId('start-button')).toHaveTextContent('Start processing');
    await first.unmount();

    withLanguage('xx', 'ja');
    await openApp();
    expectTabs('ホーム', 'カメラ', '設定');
    expect(screen.getByTestId('start-button')).toHaveTextContent('処理を開始');
    await openSettings();
    expect(checkedOptions()).toEqual(['auto']);
  });
});

// ---- choosing a language (IT-LANG-007..014) --------------------------------------------------

describe('IT-LANG 設定画面の言語行', () => {
  it('IT-LANG-007 日本語の端末で English を選ぶと、全画面が即座に英語になり保存される', async () => {
    withLanguage('auto', 'ja');
    await openApp();
    await openSettings();
    expect(screen.getByText('表示言語')).toBeOnTheScreen();

    await press('language-en');

    expectTabs('Home', 'Camera', 'Settings');
    expect(screen.getByText('Language')).toBeOnTheScreen();
    expect(screen.getByTestId('save-button')).toHaveTextContent('Save');
    expect(checkedOptions()).toEqual(['en']);
    await waitFor(() => expect(native.saveLanguage).toHaveBeenCalledTimes(1));
    expect(native.saveLanguage).toHaveBeenCalledWith('en');
    expect(native.getLanguageSettings).toHaveBeenCalledTimes(1);

    await goToTab('home');
    expect(screen.getByText('Target folder')).toBeOnTheScreen();
    expect(screen.getByTestId('start-button')).toHaveTextContent('Start processing');
    await readyCamera();
    expect(screen.getByText('Auto-capture')).toBeOnTheScreen();
    expect(screen.getByTestId('shutter-button')).toHaveTextContent('Take photo');
  });

  it('IT-LANG-008 英語の端末で 日本語 を選ぶと、全画面が日本語になり saveLanguage("ja") が呼ばれる', async () => {
    withLanguage('auto', 'en');
    await openApp();
    await openSettings();

    await press('language-ja');

    expectTabs('ホーム', 'カメラ', '設定');
    expect(screen.getByText('表示言語')).toBeOnTheScreen();
    expect(checkedOptions()).toEqual(['ja']);
    await waitFor(() => expect(native.saveLanguage).toHaveBeenCalledTimes(1));
    expect(native.saveLanguage).toHaveBeenCalledWith('ja');

    await goToTab('home');
    expect(screen.getByTestId('start-button')).toHaveTextContent('処理を開始');
    await readyCamera();
    expect(screen.getByText('自動撮影')).toBeOnTheScreen();
    expect(screen.getByTestId('shutter-button')).toHaveTextContent('撮影');
  });

  it('IT-LANG-009 (a) Auto を選ぶと端末の言語（日本語）に戻り saveLanguage("auto") が呼ばれる', async () => {
    withLanguage('en', 'ja');
    await openApp();
    await openSettings();
    expect(screen.getByText('Language')).toBeOnTheScreen();

    await press('language-auto');

    expectTabs('ホーム', 'カメラ', '設定');
    expect(screen.getByText('表示言語')).toBeOnTheScreen();
    expect(checkedOptions()).toEqual(['auto']);
    await waitFor(() => expect(native.saveLanguage).toHaveBeenCalledTimes(1));
    expect(native.saveLanguage).toHaveBeenCalledWith('auto');
  });

  it('IT-LANG-009 (b) 端末が英語なら Auto を選んでも英語のままで、saveLanguage("auto") は呼ばれる', async () => {
    withLanguage('ja', 'en');
    await openApp();
    await openSettings();
    expect(screen.getByText('表示言語')).toBeOnTheScreen();

    await press('language-auto');

    expectTabs('Home', 'Camera', 'Settings');
    expect(checkedOptions()).toEqual(['auto']);
    await waitFor(() => expect(native.saveLanguage).toHaveBeenCalledTimes(1));
    expect(native.saveLanguage).toHaveBeenCalledWith('auto');
  });

  it.each([
    ['ja', 'ja', '自動（端末の言語: 日本語）'],
    ['ja', 'en', '自動（端末の言語: English）'],
    ['en', 'ja', 'Auto (device: 日本語)'],
    ['en', 'en', 'Auto (device: English)'],
  ])('IT-LANG-010 表示言語 %s・端末 %s の Auto の表記は「%s」', async (ui, device, autoLabel) => {
    withLanguage(ui, device);
    await openApp();
    await openSettings();

    expect(screen.getByTestId('language-ja')).toHaveTextContent('日本語');
    expect(screen.getByTestId('language-en')).toHaveTextContent('English');
    expect(screen.getByTestId('language-auto')).toHaveTextContent(autoLabel);
  });

  it('IT-LANG-011 3 つの選択肢のうちチェックされているのは常に 1 つで、選択に追従する', async () => {
    withLanguage('auto', 'ja');
    await openApp();
    await openSettings();

    expect(screen.getAllByRole('radio')).toHaveLength(3);
    expect(checkedOptions()).toEqual(['auto']);

    await press('language-en');
    expect(checkedOptions()).toEqual(['en']);
    await press('language-ja');
    expect(checkedOptions()).toEqual(['ja']);
    await press('language-auto');
    expect(checkedOptions()).toEqual(['auto']);
    expect(screen.getAllByRole('radio')).toHaveLength(3);
  });

  it('IT-LANG-012 選択中の選択肢をもう一度押しても何も起きない', async () => {
    withLanguage('en', 'ja');
    await openApp();
    await openSettings();

    await press('language-en');
    await press('language-en');
    await settled();

    expect(native.saveLanguage).not.toHaveBeenCalled();
    expect(screen.queryByTestId('toast')).toBeNull();
    expectTabs('Home', 'Camera', 'Settings');
    expect(checkedOptions()).toEqual(['en']);
  });

  it('IT-LANG-013 言語の変更は「保存」ボタンとは独立している', async () => {
    withLanguage('auto', 'ja');
    native.getSettings.mockResolvedValue(SAVED);
    await openApp();
    await openSettings();

    await press('language-en');
    await waitFor(() => expect(native.saveLanguage).toHaveBeenCalledTimes(1));
    expect(native.saveLanguage).toHaveBeenCalledWith('en');
    expect(native.saveSettings).not.toHaveBeenCalled();
    expect(screen.queryByText('Settings saved')).toBeNull();

    await press('save-button');
    await waitFor(() => expect(native.saveSettings).toHaveBeenCalledTimes(1));
    expect(asMock(native.saveSettings).mock.calls[0][0]).not.toHaveProperty('language');
    expect(native.saveLanguage).toHaveBeenCalledTimes(1);
  });

  it('IT-LANG-014 言語を変えても、保存前の入力とエラーは残り、注記は新しい言語になる', async () => {
    withLanguage('ja', 'ja');
    native.getSettings.mockResolvedValue(SAVED);
    asMock(native.saveSettings).mockResolvedValueOnce(saveErrors({ field: 'awsRegion', code: 'V_REGION_FORMAT' }));
    await openApp();
    await openSettings();
    await waitFor(() => expect(value('input-bucket')).toBe('snapsort-test'));

    await fireEvent.changeText(screen.getByTestId('input-bucket'), 'edited-bucket');
    await fireEvent(screen.getByTestId('threshold-slider'), 'valueChange', 0.7);
    await press('save-button');
    expect(await screen.findByTestId('input-region-error')).toHaveTextContent(
      'リージョンの形式が正しくありません（例: ap-northeast-1）',
    );

    await press('language-en');

    expect(value('input-bucket')).toBe('edited-bucket');
    expect(screen.getByTestId('threshold-value')).toHaveTextContent('0.70');
    // The error is still shown, now in the new language.
    expect(screen.getByTestId('input-region-error')).toHaveTextContent('Invalid region (e.g. ap-northeast-1)');
    expect(isDisabled('test-button')).toBe(true);
    expect(screen.getByText('The connection test uses the saved settings')).toBeOnTheScreen();
  });
});

// ---- failure and ordering (IT-LANG-015..019) -------------------------------------------------

describe('IT-LANG 保存の失敗と順序', () => {
  it('IT-LANG-015 (a) 日本語で English を選んで保存に失敗すると、日本語に戻り日本語の MSG-035 が出る', async () => {
    withLanguage('ja', 'ja');
    native.saveLanguage.mockRejectedValue({ code: 'E_UNEXPECTED' });
    await openApp();
    await openSettings();

    await press('language-en');

    expect(await screen.findByText(JA_MSG_035)).toBeOnTheScreen();
    expectTabs('ホーム', 'カメラ', '設定');
    expect(checkedOptions()).toEqual(['ja']);

    // The options can be tapped again.
    await press('language-en');
    await waitFor(() => expect(native.saveLanguage).toHaveBeenCalledTimes(2));
  });

  it('IT-LANG-015 (b) 英語で 日本語 を選んで保存に失敗すると、英語に戻り英語の MSG-035 が出る', async () => {
    withLanguage('en', 'en');
    native.saveLanguage.mockRejectedValue({ code: 'E_UNEXPECTED' });
    await openApp();
    await openSettings();

    await press('language-ja');

    expect(await screen.findByText(EN_MSG_035)).toBeOnTheScreen();
    expectTabs('Home', 'Camera', 'Settings');
    expect(checkedOptions()).toEqual(['en']);
  });

  it('IT-LANG-016 失敗すると、起動時の値ではなく最後に保存できた値に戻る', async () => {
    withLanguage('ja', 'ja');
    native.saveLanguage.mockResolvedValueOnce(undefined).mockRejectedValueOnce({ code: 'E_UNEXPECTED' });
    await openApp();
    await openSettings();

    await press('language-en');
    await waitFor(() => expect(native.saveLanguage).toHaveBeenCalledTimes(1));
    expectTabs('Home', 'Camera', 'Settings');

    await press('language-auto');

    expect(await screen.findByText(EN_MSG_035)).toBeOnTheScreen();
    expect(checkedOptions()).toEqual(['en']);
    expectTabs('Home', 'Camera', 'Settings');
  });

  it('IT-LANG-017 続けて選ぶと、保存は選んだ順に 1 つずつ行われる', async () => {
    withLanguage('ja', 'ja');
    const calls = holdLanguageSaves();
    await openApp();
    await openSettings();

    // The save is held: do not wait for the tap's handler, which waits for the save.
    await press('language-en');
    await press('language-ja');

    expectTabs('ホーム', 'カメラ', '設定');
    expect(checkedOptions()).toEqual(['ja']);
    expect(calls.map(c => c.language)).toEqual(['en']);

    await act(async () => calls[0].d.resolve(undefined));
    expect(calls.map(c => c.language)).toEqual(['en', 'ja']);

    await act(async () => calls[1].d.resolve(undefined));
    expectTabs('ホーム', 'カメラ', '設定');
    expect(checkedOptions()).toEqual(['ja']);
    expect(screen.queryByText(JA_MSG_035)).toBeNull();
  });

  it('IT-LANG-018 古い保存の失敗は、新しい選択を取り消さず、MSG-035 も出さない', async () => {
    withLanguage('ja', 'ja');
    const calls = holdLanguageSaves();
    await openApp();
    await openSettings();

    await press('language-en');
    await press('language-auto');

    await act(async () => calls[0].d.reject({ code: 'E_UNEXPECTED' }));
    await act(async () => calls[1].d.resolve(undefined));
    await settled();

    expect(calls.map(c => c.language)).toEqual(['en', 'auto']);
    expect(checkedOptions()).toEqual(['auto']);
    expectTabs('ホーム', 'カメラ', '設定');
    expect(screen.queryByTestId('toast')).toBeNull();
    expect(screen.queryByText(JA_MSG_035)).toBeNull();
    expect(screen.queryByText(EN_MSG_035)).toBeNull();
  });

  it('IT-LANG-019 一括処理の実行中でも言語を変えられ、進捗パネルも切り替わる', async () => {
    withLanguage('ja', 'ja');
    native.getBatchStatus.mockResolvedValue(status({ state: 'RUNNING', total: 10, processed: 3 }));
    await openApp();
    await openSettings();
    await waitFor(() => expect(isDisabled('save-button')).toBe(true));
    expect(isDisabled('pick-folder-button')).toBe(true);
    expect(screen.getByTestId('language-en').props.accessibilityState?.disabled).toBeFalsy();

    await press('language-en');

    await waitFor(() => expect(native.saveLanguage).toHaveBeenCalledWith('en'));
    expect(screen.queryByText(EN_MSG_035)).toBeNull();
    expect(isDisabled('save-button')).toBe(true);
    expect(isDisabled('pick-folder-button')).toBe(true);
    expect(screen.getByTestId('save-blocked')).toHaveTextContent(
      'Settings cannot be changed while photos are being processed',
    );

    await goToTab('home');
    expect(screen.getByTestId('progress-text')).toHaveTextContent('Classifying photos (3 / 10)');
    expect(screen.getByText('Sent')).toBeOnTheScreen();
    expect(screen.getByText('Unknown')).toBeOnTheScreen();
    expect(screen.getByText('Failed')).toBeOnTheScreen();
    expect(screen.getByTestId('cancel-button')).toHaveTextContent('Stop');

    await act(async () => emitProgress(status({ state: 'RUNNING', total: 10, processed: 4 })));
    expect(screen.getByTestId('progress-text')).toHaveTextContent('Classifying photos (4 / 10)');
    expect(native.cancelBatch).not.toHaveBeenCalled();
  });
});

// ---- text of the rest of the app (IT-LANG-020..024) ------------------------------------------

describe('IT-LANG 各機能の文言', () => {
  const ALL_ERRORS = saveErrors(
    { field: 'awsRegion', code: 'V_REGION_FORMAT' },
    { field: 'bucket', code: 'V_REQUIRED' },
    { field: 'basePrefix', code: 'V_PREFIX_FORMAT' },
    { field: 'identityPoolId', code: 'V_POOL_REGION_MISMATCH' },
    { field: 'confidenceThreshold', code: 'V_THRESHOLD_RANGE' },
    { field: 'targetFolderUri', code: 'V_FOLDER_REQUIRED' },
  );
  const EN_ERRORS: [string, string][] = [
    ['input-region-error', 'Invalid region (e.g. ap-northeast-1)'],
    ['input-bucket-error', 'Required'],
    ['input-prefix-error', 'Contains characters that are not allowed. Leave out the leading and trailing "/"'],
    ['input-pool-error', 'The identity pool region does not match the AWS region'],
    ['threshold-error', 'Enter a value from 0.10 to 0.95'],
    ['folder-error', 'Choose a target folder'],
  ];
  const JA_ERRORS: [string, string][] = [
    ['input-region-error', 'リージョンの形式が正しくありません（例: ap-northeast-1）'],
    ['input-bucket-error', '入力してください'],
    ['input-prefix-error', '使用できない文字が含まれています。先頭と末尾の「/」は不要です'],
    ['input-pool-error', 'ID プールのリージョンが、AWS リージョンと一致しません'],
    ['threshold-error', '0.10〜0.95 の範囲で指定してください'],
    ['folder-error', '対象フォルダを選択してください'],
  ];
  const expectErrors = (errors: [string, string][]) => {
    for (const [testID, text] of errors) {
      expect(screen.getByTestId(testID)).toHaveTextContent(text);
    }
  };

  it('IT-LANG-020 (a) 英語の UI で、入力エラーとフォームのラベルが英語', async () => {
    withLanguage('en', 'en');
    asMock(native.saveSettings).mockResolvedValueOnce(ALL_ERRORS);
    await openApp();
    await openSettings();

    await press('save-button');
    await screen.findByTestId('input-region-error');

    expectErrors(EN_ERRORS);
    expect(screen.getByText('AWS region')).toBeOnTheScreen();
    expect(screen.getByText('Confidence threshold')).toBeOnTheScreen();
    expect(
      screen.getByText('Photos whose detections are all below this confidence are classified as unknown'),
    ).toBeOnTheScreen();
    // An unknown code falls back to MSG-099 in English.
    asMock(native.saveSettings).mockResolvedValueOnce(saveErrors({ field: 'bucket', code: 'V_UNKNOWN' }));
    await press('save-button');
    await waitFor(() => expect(screen.getByTestId('input-bucket-error')).toHaveTextContent('An unexpected error occurred'));
  });

  it('IT-LANG-020 (b) 言語を切り替えると、表示中の入力エラーも日本語になり、英語の入力エラーは残らない', async () => {
    withLanguage('en', 'en');
    asMock(native.saveSettings).mockResolvedValueOnce(ALL_ERRORS);
    await openApp();
    await openSettings();
    await press('save-button');
    await screen.findByTestId('input-region-error');

    await press('language-ja');

    expectErrors(JA_ERRORS);
    for (const [, english] of EN_ERRORS) {
      expect(screen.queryByText(english)).toBeNull();
    }
  });

  it('IT-LANG-020 (c) 日本語に切り替えたあとの保存で出る入力エラー、ラベル、ヒントも日本語', async () => {
    withLanguage('en', 'en');
    await openApp();
    await openSettings();
    await press('language-ja');
    asMock(native.saveSettings).mockResolvedValueOnce(ALL_ERRORS);

    await press('save-button');
    await screen.findByTestId('input-region-error');

    expectErrors(JA_ERRORS);
    expect(screen.getByText('AWS リージョン')).toBeOnTheScreen();
    expect(screen.getByText('信頼度しきい値')).toBeOnTheScreen();
    expect(screen.getByText('この値より信頼度が低い検出だけのときは unknown に分類します')).toBeOnTheScreen();
  });

  it('IT-LANG-021 ネイティブのエラーとトーストが、その時点の言語で出る', async () => {
    withLanguage('en', 'en');
    native.getSettings.mockResolvedValue(SAVED);
    asMock(native.saveSettings).mockRejectedValue({ code: 'E_BATCH_RUNNING' });
    native.testConnection.mockResolvedValue({ ok: false, errorCode: 'CREDENTIALS_ERROR' });
    native.pickTargetFolder.mockRejectedValue({ code: 'E_PICK_FAILED' });
    native.startBatch.mockRejectedValue(new Error('boom'));
    await openApp();
    await openSettings();
    await waitFor(() => expect(isDisabled('test-button')).toBe(false));

    const run = async (texts: [string, string, string, string]) => {
      await press('save-button');
      expect(await screen.findByText(texts[0])).toBeOnTheScreen();
      await press('test-button');
      expect(await screen.findByText(texts[1])).toBeOnTheScreen();
      await press('pick-folder-button');
      expect(await screen.findByText(texts[2])).toBeOnTheScreen();
      await goToTab('home');
      await waitFor(() => expect(isDisabled('start-button')).toBe(false));
      await press('start-button');
      expect(await screen.findByText(texts[3])).toBeOnTheScreen();
    };

    await run([
      'Settings cannot be changed while photos are being processed',
      'Could not connect. Check the region and the identity pool ID',
      'Could not select the folder',
      'An unexpected error occurred',
    ]);

    await openSettings();
    await press('language-ja');
    await waitFor(() => expect(isDisabled('test-button')).toBe(false));

    await run([
      '処理中は設定を変更できません',
      '接続できませんでした。リージョンと ID プール ID を確認してください',
      'フォルダを選択できませんでした',
      '予期しないエラーが発生しました',
    ]);
  });

  it('IT-LANG-022 実行結果（進捗・完了・中断・前回の結果）が現在の言語で出て、言語を変えると描き直される', async () => {
    withLanguage('en', 'en');
    await openApp();
    const emit = (s: ReturnType<typeof status>) => act(async () => emitProgress(s));
    const succeeded = status({
      state: 'SUCCEEDED',
      total: 10,
      processed: 10,
      uploaded: 7,
      unknown: 2,
      failed: 1,
      finishedAt: '2026-12-06T10:20:00.000+09:00',
    });
    const cancelled = status({
      runId: 'run-2',
      state: 'CANCELLED',
      total: 10,
      processed: 5,
      uploaded: 4,
      unknown: 0,
      failed: 1,
      startedAt: '2026-12-07T09:30:00.000+09:00',
    });

    await emit(status({ state: 'RUNNING', total: 10, processed: 3 }));
    expect(screen.getByTestId('progress-text')).toHaveTextContent('Classifying photos (3 / 10)');

    await emit(succeeded);
    expect(screen.getByText('Last run (started 12/06 10:15)')).toBeOnTheScreen();
    expect(screen.getByText('Done. Sent 7 (2 unknown), failed 1')).toBeOnTheScreen();
    expect(screen.getByText('Photos that failed will be sent again next time')).toBeOnTheScreen();

    await emit(cancelled);
    expect(screen.getByText('Last run (started 12/07 09:30)')).toBeOnTheScreen();
    expect(screen.getByText('Stopped. Sent 4, failed 1')).toBeOnTheScreen();

    await openSettings();
    await press('language-ja');
    await goToTab('home');

    // The summary shown before the switch is re-drawn in the new language, with the same numbers.
    expect(screen.getByText('前回の結果（12/07 09:30 開始）')).toBeOnTheScreen();
    expect(screen.getByText('中断しました。送信 4 件、失敗 1 件')).toBeOnTheScreen();
    expect(screen.queryByText('Stopped. Sent 4, failed 1')).toBeNull();

    await emit(status({ state: 'RUNNING', total: 10, processed: 3 }));
    expect(screen.getByTestId('progress-text')).toHaveTextContent('写真を分類しています（3 / 10）');
    await emit(succeeded);
    expect(screen.getByText('前回の結果（12/06 10:15 開始）')).toBeOnTheScreen();
    expect(screen.getByText('完了しました。送信 7 件（うち unknown 2 件）、失敗 1 件')).toBeOnTheScreen();
    expect(screen.getByText('失敗した写真は、次回の処理で再送します')).toBeOnTheScreen();
  });

  it('IT-LANG-023 (a) カメラの権限がないとき、説明とボタンが現在の言語で出る', async () => {
    check.mockResolvedValue(false);
    request.mockResolvedValue('denied');
    withLanguage('auto', 'en');
    await openApp();
    await openCamera();

    expect(await screen.findByText('The camera is not available. Allow camera access in Settings')).toBeOnTheScreen();
    expect(screen.getByTestId('camera-request')).toHaveTextContent('Allow camera');

    await openSettings();
    await press('language-ja');
    await openCamera();

    expect(screen.getByText('カメラを使用できません。設定でカメラの権限を許可してください')).toBeOnTheScreen();
    expect(screen.getByTestId('camera-request')).toHaveTextContent('カメラを許可する');
  });

  const CAMERA_TEXT = {
    en: {
      device: 'en',
      title: 'Auto-capture',
      pick: 'Choose targets',
      shutter: 'Take photo',
      noTargets: 'Choose what to auto-capture',
      pickerTitle: 'What to auto-capture',
      filter: 'Filter (e.g. dog)',
      count0: '0 selected',
      count1: '1 selected',
      cancel: 'Cancel',
      done: 'Done',
      targets: 'Targets: cat',
      saved: `Saved (classified and sent next time): ${FILE}`,
      autoSaved: `Auto-captured (cat): ${FILE}`,
      msg021: 'Could not take the photo. Please try again',
      msg022: 'The camera is not available. Allow camera access in Settings',
      restart: 'Restart camera',
    },
    ja: {
      device: 'ja',
      title: '自動撮影',
      pick: '対象を選ぶ',
      shutter: '撮影',
      noTargets: '自動撮影する対象を選んでください',
      pickerTitle: '自動撮影する対象',
      filter: '絞り込み（例: dog）',
      count0: '0 件選択',
      count1: '1 件選択',
      cancel: 'キャンセル',
      done: '決定',
      targets: '対象: cat',
      saved: `保存しました（次回の処理で分類・送信します）: ${FILE}`,
      autoSaved: `自動で撮影しました（cat）: ${FILE}`,
      msg021: '撮影に失敗しました。もう一度お試しください',
      msg022: 'カメラを使用できません。設定でカメラの権限を許可してください',
      restart: 'カメラを再起動',
    },
  };

  it.each([['en'], ['ja']] as const)(
    'IT-LANG-023 (b) %s: カメラ画面のコントロール・ラベル選択・撮影のトーストが現在の言語で出る',
    async lang => {
      const x = CAMERA_TEXT[lang];
      withLanguage('auto', x.device);
      await openApp();
      await readyCamera();

      expect(screen.getByText(x.title)).toBeOnTheScreen();
      expect(screen.getByTestId('auto-capture-pick')).toHaveTextContent(x.pick);
      expect(screen.getByTestId('shutter-button')).toHaveTextContent(x.shutter);
      expect(screen.getByTestId('auto-capture-labels')).toHaveTextContent(x.noTargets);

      await waitFor(() => expect(isDisabled('auto-capture-pick')).toBe(false));
      await press('auto-capture-pick');
      await screen.findByTestId('label-picker');
      expect(screen.getByText(x.pickerTitle)).toBeOnTheScreen();
      expect(screen.getByPlaceholderText(x.filter)).toBeOnTheScreen();
      expect(screen.getByTestId('label-count')).toHaveTextContent(x.count0);
      expect(screen.getByText(x.cancel)).toBeOnTheScreen();
      expect(screen.getByText(x.done)).toBeOnTheScreen();
      await press('label-option-cat');
      expect(screen.getByTestId('label-count')).toHaveTextContent(x.count1);
      // YOLO labels do not change with the language.
      expect(screen.getByText('cat')).toBeOnTheScreen();
      await press('label-done');
      await waitFor(() => expect(screen.getByTestId('auto-capture-labels')).toHaveTextContent(x.targets));

      await press('shutter-button');
      expect(takePhoto).toHaveBeenCalledTimes(1);
      await emitResult({ ok: true, fileName: FILE, errorCode: null, trigger: 'manual', label: null });
      expect(await screen.findByText(x.saved)).toBeOnTheScreen();

      await emitResult({ ok: true, fileName: FILE, errorCode: null, trigger: 'auto', label: 'cat' });
      expect(await screen.findByText(x.autoSaved)).toBeOnTheScreen();

      await emitResult({ ok: false, fileName: null, errorCode: 'E_CAPTURE_FAILED', trigger: 'manual', label: null });
      expect(await screen.findByText(x.msg021)).toBeOnTheScreen();

      await act(async () => {
        preview().props.onCameraError({ nativeEvent: { code: 'E_CAMERA_UNAVAILABLE', message: 'no camera' } });
      });
      expect(await screen.findByText(x.msg022)).toBeOnTheScreen();
      expect(screen.getByTestId('camera-restart')).toHaveTextContent(x.restart);
    },
  );

  it('IT-LANG-024 ホームの案内（MSG-001）・リンク・モデル情報が現在の言語で出て、リンクは設定画面を開く', async () => {
    withLanguage('en', 'en');
    native.getSettings.mockResolvedValue({ ...COMPLETE_SETTINGS, targetFolderUri: null, targetFolderName: null });
    await openApp();

    expect(await screen.findByText('Set the target folder and the S3 settings')).toBeOnTheScreen();
    expect(screen.getByTestId('setup-banner-action')).toHaveTextContent('Open Settings');
    expect(screen.getByTestId('start-button')).toHaveTextContent('Start processing');
    expect(isDisabled('start-button')).toBe(true);

    await openSettings();
    expect(await screen.findByText('yolo26n-coco@1 (80 classes)')).toBeOnTheScreen();
    expect(screen.getByText('License: AGPL-3.0')).toBeOnTheScreen();

    await press('language-ja');
    expect(screen.getByText('yolo26n-coco@1（80 クラス）')).toBeOnTheScreen();
    expect(screen.getByText('ライセンス: AGPL-3.0')).toBeOnTheScreen();

    await goToTab('home');
    expect(screen.getByText('対象フォルダと S3 の設定を行ってください')).toBeOnTheScreen();
    expect(screen.getByTestId('setup-banner-action')).toHaveTextContent('設定を開く');

    await press('setup-banner-action');
    expect(await screen.findByTestId('settings-screen')).toBeOnTheScreen();
  });
});

// ---- restart and other tabs (IT-LANG-025..026) -----------------------------------------------

describe('IT-LANG 再起動とタブ', () => {
  it('IT-LANG-025 再起動（App を載せ直す）しても、保存した言語が読み直されて適用される', async () => {
    // A native side that keeps the saved language: saveLanguage(x) makes the next read return x.
    let savedLanguage = 'auto';
    native.getLanguageSettings.mockImplementation(async () => ({ language: savedLanguage, deviceLanguage: 'ja' }));
    native.saveLanguage.mockImplementation(async (language: string) => {
      savedLanguage = language;
      return undefined;
    });

    const first = await openApp();
    expect(native.getLanguageSettings).toHaveBeenCalledTimes(1);
    expectTabs('ホーム', 'カメラ', '設定');
    await openSettings();
    await press('language-en');
    await waitFor(() => expect(native.saveLanguage).toHaveBeenCalledWith('en'));
    await first.unmount();

    const second = await openApp();
    expect(native.getLanguageSettings).toHaveBeenCalledTimes(2);
    expectTabs('Home', 'Camera', 'Settings');
    await openSettings();
    expect(checkedOptions()).toEqual(['en']);
    await press('language-auto');
    await waitFor(() => expect(native.saveLanguage).toHaveBeenCalledWith('auto'));
    await second.unmount();

    await openApp();
    expect(native.getLanguageSettings).toHaveBeenCalledTimes(3);
    expectTabs('ホーム', 'カメラ', '設定');
    await openSettings();
    expect(checkedOptions()).toEqual(['auto']);
  });

  it('IT-LANG-026 他のタブも、まだ開いていないタブも、一斉に新しい言語になる', async () => {
    withLanguage('ja', 'ja');
    await openApp();
    expect(screen.getByTestId('start-button')).toHaveTextContent('処理を開始');

    await openSettings();
    await press('language-en');
    expectTabs('Home', 'Camera', 'Settings');

    await goToTab('home');
    expect(screen.getByTestId('start-button')).toHaveTextContent('Start processing');
    expect(screen.getByText('Target folder')).toBeOnTheScreen();

    // Camera is opened for the first time after the switch.
    await openCamera();
    expect(await screen.findByText('Auto-capture')).toBeOnTheScreen();
    expect(screen.getByTestId('auto-capture-pick')).toHaveTextContent('Choose targets');
    expect(screen.getByTestId('shutter-button')).toHaveTextContent('Take photo');
  });
});
