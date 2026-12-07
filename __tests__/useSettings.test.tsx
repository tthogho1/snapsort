/** useSettings / isSettingsComplete. Spec: docs/tests/unit/use-settings.md */
import { createBottomTabNavigator } from '@react-navigation/bottom-tabs';
import { NavigationContainer, createNavigationContainerRef } from '@react-navigation/native';
import { act, renderHook } from '@testing-library/react-native';
import React from 'react';
import { SafeAreaProvider } from 'react-native-safe-area-context';
import { isSettingsComplete, useSettings } from '../src/hooks/useSettings';
import NativeSnapSort from '../src/specs/NativeSnapSort';
import type { Settings, SettingsInput } from '../src/types';
import {
  COMPLETE_SETTINGS,
  EMPTY_SETTINGS,
  createNativeMock,
  deferred,
  resetNativeMock,
} from '../src/test/mockSnapSort';

jest.mock('../src/specs/NativeSnapSort', () => ({
  __esModule: true,
  default: require('../src/test/mockSnapSort').createNativeMock(),
}));

const native = NativeSnapSort as unknown as ReturnType<typeof createNativeMock>;

type Routes = { A: undefined; B: undefined };
const Tab = createBottomTabNavigator<Routes>();
let navRef = createNavigationContainerRef<Routes>();

/** Screen A hosts the hook under test; navigating to B blurs A, navigating back focuses it again. */
function Wrapper({ children }: { children: React.ReactNode }) {
  return (
    <SafeAreaProvider>
      <NavigationContainer ref={navRef}>
        <Tab.Navigator screenOptions={{ headerShown: false }}>
          <Tab.Screen name="A">{() => <>{children}</>}</Tab.Screen>
          <Tab.Screen name="B" component={() => null} />
        </Tab.Navigator>
      </NavigationContainer>
    </SafeAreaProvider>
  );
}

const setup = () => renderHook(() => useSettings(), { wrapper: Wrapper });
const flush = () => act(async () => {});
const goTo = (name: keyof Routes) => act(async () => navRef.navigate(name));

const input: SettingsInput = {
  awsRegion: 'ap-northeast-1',
  bucket: 'snapsort-photos',
  basePrefix: 'snapsort',
  identityPoolId: 'ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef',
  confidenceThreshold: 0.5,
} as SettingsInput;

let consoleError: jest.SpyInstance;

beforeEach(() => {
  navRef = createNavigationContainerRef<Routes>();
  resetNativeMock(native);
  consoleError = jest.spyOn(console, 'error').mockImplementation(() => {});
});

afterEach(() => {
  jest.restoreAllMocks();
});

describe('isSettingsComplete', () => {
  const without = (key: keyof Settings): Settings => ({ ...COMPLETE_SETTINGS, [key]: null });

  it.each([
    ['null', null, false],
    ['EMPTY_SETTINGS', EMPTY_SETTINGS, false],
    ['COMPLETE_SETTINGS', COMPLETE_SETTINGS, true],
    ['targetFolderUri が null', without('targetFolderUri'), false],
    ['awsRegion が null', without('awsRegion'), false],
    ['bucket が null', without('bucket'), false],
    ['basePrefix が null', without('basePrefix'), false],
    ['identityPoolId が null', without('identityPoolId'), false],
    [
      'しきい値と targetFolderName だけ',
      { ...EMPTY_SETTINGS, targetFolderName: 'photos', confidenceThreshold: 0.7 },
      false,
    ],
  ])('UT-US-001 %s → %s', (_name, settings, expected) => {
    expect(isSettingsComplete(settings as Settings | null)).toBe(expected);
  });

  it('UT-US-002 空文字は設定済みとして扱う', () => {
    expect(isSettingsComplete({ ...COMPLETE_SETTINGS, bucket: '' })).toBe(true);
  });
});

describe('load on focus', () => {
  it('UT-US-003 フォーカスを得たら getSettings を呼んで settings と isComplete を設定する', async () => {
    const d = deferred<Settings>();
    native.getSettings.mockReturnValue(d.promise);
    const { result } = await setup();

    expect(result.current.settings).toBeNull();
    expect(result.current.isComplete).toBe(false);
    expect(result.current.loadError).toBeNull();

    await act(async () => d.resolve(COMPLETE_SETTINGS));
    expect(result.current.settings).toEqual(COMPLETE_SETTINGS);
    expect(result.current.isComplete).toBe(true);
    expect(result.current.loadError).toBeNull();
    expect(native.getSettings).toHaveBeenCalledTimes(1);
  });

  it('UT-US-004 設定がそろっていなければ isComplete は false', async () => {
    native.getSettings.mockResolvedValue(EMPTY_SETTINGS);
    const { result } = await setup();
    await flush();
    expect(result.current.settings).toEqual(EMPTY_SETTINGS);
    expect(result.current.isComplete).toBe(false);
  });

  it('UT-US-005 getSettings が失敗したら loadError を設定し、settings は null のまま', async () => {
    native.getSettings.mockRejectedValue({ code: 'E_UNEXPECTED' });
    const { result } = await setup();
    await flush();
    expect(result.current.loadError).toEqual({ code: 'E_UNEXPECTED' });
    expect(result.current.settings).toBeNull();
    expect(result.current.isComplete).toBe(false);

    let returned: Settings | null | undefined;
    await act(async () => {
      returned = await result.current.reload();
    });
    expect(returned).toBeNull();
    expect(consoleError).not.toHaveBeenCalled();
  });

  it('UT-US-006 失敗のあとに成功したら loadError を消す', async () => {
    native.getSettings.mockRejectedValueOnce({ code: 'E_UNEXPECTED' }).mockResolvedValue(COMPLETE_SETTINGS);
    const { result } = await setup();
    await flush();
    expect(result.current.loadError).not.toBeNull();

    let returned: Settings | null | undefined;
    await act(async () => {
      returned = await result.current.reload();
    });
    expect(result.current.loadError).toBeNull();
    expect(result.current.settings).toEqual(COMPLETE_SETTINGS);
    expect(returned).toEqual(COMPLETE_SETTINGS);
  });

  it('UT-US-007 フォーカスを得るたびに読み直す', async () => {
    native.getSettings.mockResolvedValueOnce(EMPTY_SETTINGS).mockResolvedValue(COMPLETE_SETTINGS);
    const { result } = await setup();
    await flush();
    expect(result.current.isComplete).toBe(false);

    await goTo('B');
    await goTo('A');
    await flush();

    expect(native.getSettings).toHaveBeenCalledTimes(2);
    expect(result.current.settings).toEqual(COMPLETE_SETTINGS);
    expect(result.current.isComplete).toBe(true);
  });

  it.each([['resolve'], ['reject']] as const)(
    'UT-US-008 フォーカスを失った後に決着した取得（%s）は状態を更新しない',
    async mode => {
      const d = deferred<Settings>();
      native.getSettings.mockReturnValue(d.promise);
      const { result } = await setup();

      await goTo('B');
      await act(async () => (mode === 'resolve' ? d.resolve(COMPLETE_SETTINGS) : d.reject({ code: 'E_UNEXPECTED' })));

      expect(result.current.settings).toBeNull();
      expect(result.current.loadError).toBeNull();
      expect(consoleError).not.toHaveBeenCalled();
    },
  );
});

describe('save', () => {
  it('UT-US-009 save は saveSettings を呼び、成功したら読み直して結果を返す', async () => {
    native.getSettings.mockResolvedValueOnce(EMPTY_SETTINGS).mockResolvedValue(COMPLETE_SETTINGS);
    native.saveSettings.mockResolvedValue({ ok: true, errors: [] });
    const { result } = await setup();
    await flush();

    let returned: unknown;
    await act(async () => {
      returned = await result.current.save(input);
    });

    expect(native.saveSettings).toHaveBeenCalledTimes(1);
    expect(native.saveSettings).toHaveBeenCalledWith(input);
    expect(native.getSettings).toHaveBeenCalledTimes(2);
    expect(returned).toEqual({ ok: true, errors: [] });
    expect(result.current.settings).toEqual(COMPLETE_SETTINGS);
  });

  it('UT-US-010 入力エラーのときは読み直さず、エラーをそのまま返す', async () => {
    const failure = { ok: false, errors: [{ field: 'bucket', code: 'V_REQUIRED' }] };
    native.saveSettings.mockResolvedValue(failure);
    const { result } = await setup();
    await flush();

    let returned: unknown;
    await act(async () => {
      returned = await result.current.save(input);
    });
    expect(returned).toEqual(failure);
    expect(native.getSettings).toHaveBeenCalledTimes(1);
  });

  it('UT-US-011 save の reject（E_BATCH_RUNNING など）はそのまま伝える', async () => {
    native.saveSettings.mockRejectedValue({ code: 'E_BATCH_RUNNING' });
    const { result } = await setup();
    await flush();

    await act(async () => {
      await expect(result.current.save(input)).rejects.toEqual({ code: 'E_BATCH_RUNNING' });
    });
    expect(native.getSettings).toHaveBeenCalledTimes(1);
  });

  it('UT-US-012 保存は成功したが読み直しに失敗しても、保存結果は返る', async () => {
    native.getSettings.mockResolvedValueOnce(EMPTY_SETTINGS).mockRejectedValue({ code: 'E_UNEXPECTED' });
    native.saveSettings.mockResolvedValue({ ok: true, errors: [] });
    const { result } = await setup();
    await flush();

    let returned: unknown;
    await act(async () => {
      returned = await result.current.save(input);
    });
    expect(returned).toEqual({ ok: true, errors: [] });
    expect(result.current.loadError).toEqual({ code: 'E_UNEXPECTED' });
  });
});

describe('pickFolder', () => {
  it('UT-US-013 pickFolder は選んだら読み直す', async () => {
    const folder = { uri: 'content://tree/new', name: 'new' };
    native.pickTargetFolder.mockResolvedValue(folder);
    const { result } = await setup();
    await flush();

    let returned: unknown;
    await act(async () => {
      returned = await result.current.pickFolder();
    });
    expect(returned).toEqual(folder);
    expect(native.getSettings).toHaveBeenCalledTimes(2);
  });

  it('UT-US-013 pickFolder は取り消しなら読み直さない', async () => {
    native.pickTargetFolder.mockResolvedValue(null);
    const { result } = await setup();
    await flush();

    let returned: unknown = 'unset';
    await act(async () => {
      returned = await result.current.pickFolder();
    });
    expect(returned).toBeNull();
    expect(native.getSettings).toHaveBeenCalledTimes(1);
  });

  it.each([[{ code: 'E_PICK_FAILED' }], [{ code: 'E_BATCH_RUNNING' }]])(
    'UT-US-014 pickFolder の reject %j はそのまま伝え、読み直さない',
    async rejection => {
      native.pickTargetFolder.mockRejectedValue(rejection);
      const { result } = await setup();
      await flush();

      await act(async () => {
        await expect(result.current.pickFolder()).rejects.toEqual(rejection);
      });
      expect(native.getSettings).toHaveBeenCalledTimes(1);
    },
  );
});

describe('testConnection', () => {
  it.each([
    [{ ok: true, errorCode: null }],
    [{ ok: false, errorCode: 'CREDENTIALS_ERROR' }],
  ])('UT-US-015 testConnection は結果 %j をそのまま返し、設定を読み直さない', async res => {
    native.testConnection.mockResolvedValue(res);
    const { result } = await setup();
    await flush();

    let returned: unknown;
    await act(async () => {
      returned = await result.current.testConnection();
    });
    expect(returned).toEqual(res);
    expect(native.getSettings).toHaveBeenCalledTimes(1);
  });

  it('UT-US-015 testConnection の reject は同じ値で reject され、設定を読み直さない', async () => {
    native.testConnection.mockRejectedValue({ code: 'E_UNEXPECTED' });
    const { result } = await setup();
    await flush();

    await act(async () => {
      await expect(result.current.testConnection()).rejects.toEqual({ code: 'E_UNEXPECTED' });
    });
    expect(native.getSettings).toHaveBeenCalledTimes(1);
  });
});

describe('stability', () => {
  it('UT-US-016 関数は再描画しても同じ参照', async () => {
    native.getSettings.mockResolvedValueOnce(EMPTY_SETTINGS).mockResolvedValue(COMPLETE_SETTINGS);
    const { result, rerender } = await setup();
    await flush();
    const before = {
      reload: result.current.reload,
      save: result.current.save,
      pickFolder: result.current.pickFolder,
      testConnection: result.current.testConnection,
    };

    await rerender({});
    await act(async () => {
      await result.current.reload(); // updates settings
    });
    expect(result.current.settings).toEqual(COMPLETE_SETTINGS);

    expect(result.current.reload).toBe(before.reload);
    expect(result.current.save).toBe(before.save);
    expect(result.current.pickFolder).toBe(before.pickFolder);
    expect(result.current.testConnection).toBe(before.testConnection);
    // 1 (focus) + 1 (explicit reload above); no extra calls caused by identity changes.
    expect(native.getSettings).toHaveBeenCalledTimes(2);
  });
});
