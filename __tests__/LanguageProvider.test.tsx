/** LanguageProvider / useI18n. Spec: docs/tests/unit/language-provider.md (UT-LPV-001..017) */
import { act, render, renderHook, screen } from '@testing-library/react-native';
import React from 'react';
import { Text } from 'react-native';
import { en } from '../src/i18n';
import { LanguageProvider } from '../src/i18n/LanguageProvider';
import { I18nContext, useI18n, type I18n } from '../src/i18n/useI18n';
import NativeSnapSort from '../src/specs/NativeSnapSort';
import { createNativeMock, deferred, resetNativeMock } from '../src/test/mockSnapSort';

jest.mock('../src/specs/NativeSnapSort', () => ({
  __esModule: true,
  default: require('../src/test/mockSnapSort').createNativeMock(),
}));

const native = NativeSnapSort as unknown as ReturnType<typeof createNativeMock>;

let latest: I18n | null = null;
let probeRenders = 0;

/** Reads the context into `latest` on every render. */
function Probe() {
  latest = useI18n();
  probeRenders += 1;
  return <Text testID="probe">{latest.t.tabs.settings}</Text>;
}

const ctx = (): I18n => {
  expect(latest).not.toBeNull();
  return latest as I18n;
};

const tree = (children: React.ReactNode = <Probe />) => <LanguageProvider>{children}</LanguageProvider>;

async function mount(language: string, deviceLanguage: string) {
  native.getLanguageSettings.mockResolvedValue({ language, deviceLanguage });
  const result = await render(tree());
  await screen.findByTestId('probe');
  return result;
}

/**
 * Calls setLanguage inside act without waiting for the save. The pending promise is wrapped in an
 * object so that awaiting `choose` does not wait for the save itself.
 */
async function choose(next: 'auto' | 'ja' | 'en') {
  let result!: Promise<boolean>;
  await act(async () => {
    result = ctx().setLanguage(next);
  });
  return { result };
}

/** Waits for a promise inside act and returns its value. */
async function settle<T>(p: Promise<T>): Promise<T> {
  let value!: T;
  await act(async () => {
    value = await p;
  });
  return value;
}

const stubRuntimeLocale = (locale: string) =>
  jest.spyOn(Intl, 'DateTimeFormat').mockImplementation((() => ({ resolvedOptions: () => ({ locale }) })) as never);

beforeEach(() => {
  resetNativeMock(native);
  latest = null;
  probeRenders = 0;
});

afterEach(() => {
  jest.restoreAllMocks();
});

describe('LanguageProvider 読み込み', () => {
  it('UT-LPV-001 設定を読み込むまで何も描画しない', async () => {
    const d = deferred<{ language: string; deviceLanguage: string }>();
    native.getLanguageSettings.mockReturnValue(d.promise);
    await render(tree());
    expect(screen.toJSON()).toBeNull();
    expect(probeRenders).toBe(0);
    expect(native.getLanguageSettings).toHaveBeenCalledTimes(1);

    await act(async () => d.resolve({ language: 'auto', deviceLanguage: 'en' }));
    expect(await screen.findByTestId('probe')).toBeOnTheScreen();
    expect(probeRenders).toBeGreaterThan(0);
  });

  it.each([
    ['auto', 'ja', 'ja', '設定'],
    ['auto', 'en', 'en', 'Settings'],
    ['ja', 'en', 'ja', '設定'],
    ['en', 'ja', 'en', 'Settings'],
  ])('UT-LPV-002 (setting=%s, device=%s) → lang=%s', async (language, device, lang, tabSettings) => {
    await mount(language, device);
    expect(ctx().lang).toBe(lang);
    expect(ctx().setting).toBe(language);
    expect(ctx().deviceLanguage).toBe(device);
    expect(ctx().t.tabs.settings).toBe(tabSettings);
  });

  it.each([
    [{ language: 'fr', deviceLanguage: 'fr-FR' }, 'auto', 'en', 'en'],
    [{ language: '', deviceLanguage: '' }, 'auto', 'en', 'en'],
    [{ language: 'ja-JP', deviceLanguage: 'ja-JP' }, 'auto', 'ja', 'ja'],
  ])('UT-LPV-003 ネイティブの未知の値 %j を正規化する', async (value, setting, device, lang) => {
    await mount(value.language, value.deviceLanguage);
    expect(ctx().setting).toBe(setting);
    expect(ctx().deviceLanguage).toBe(device);
    expect(ctx().lang).toBe(lang);
  });

  it.each([
    ['A', 'ja-JP', 'ja'],
    ['B', 'en-US', 'en'],
  ])('UT-LPV-004 %s: 読み込みに失敗したら JS のロケール (%s) を使って描画する', async (_label, locale, lang) => {
    stubRuntimeLocale(locale);
    native.getLanguageSettings.mockRejectedValue({ code: 'E_UNEXPECTED' });
    await render(tree());
    expect(await screen.findByTestId('probe')).toBeOnTheScreen();
    expect(ctx().setting).toBe('auto');
    expect(ctx().deviceLanguage).toBe(lang);
    expect(ctx().lang).toBe(lang);
  });

  it('UT-LPV-004 C: Intl が例外を投げても en で描画する', async () => {
    jest.spyOn(Intl, 'DateTimeFormat').mockImplementation((() => {
      throw new Error('no Intl');
    }) as never);
    native.getLanguageSettings.mockRejectedValue({ code: 'E_UNEXPECTED' });
    await render(tree());
    expect(await screen.findByTestId('probe')).toBeOnTheScreen();
    expect(ctx().setting).toBe('auto');
    expect(ctx().deviceLanguage).toBe('en');
    expect(ctx().lang).toBe('en');
  });
});

describe('LanguageProvider setLanguage', () => {
  it('UT-LPV-005 保存を待たずに切り替わり、保存が成功したら true', async () => {
    await mount('auto', 'en');
    const d = deferred<undefined>();
    native.saveLanguage.mockReturnValue(d.promise);

    const { result } = await choose('ja');
    expect(ctx().lang).toBe('ja');
    expect(ctx().setting).toBe('ja');
    expect(ctx().t.tabs.settings).toBe('設定');
    expect(native.saveLanguage).toHaveBeenCalledTimes(1);
    expect(native.saveLanguage).toHaveBeenCalledWith('ja');

    d.resolve(undefined);
    await expect(settle(result)).resolves.toBe(true);
    expect(ctx().lang).toBe('ja');
  });

  it('UT-LPV-006 auto / ja / en の 3 つを選べる', async () => {
    await mount('en', 'ja');
    const results: boolean[] = [];

    results.push(await settle((await choose('auto')).result));
    expect(ctx().setting).toBe('auto');
    expect(ctx().lang).toBe('ja');

    results.push(await settle((await choose('ja')).result));
    expect(ctx().lang).toBe('ja');

    results.push(await settle((await choose('en')).result));
    expect(ctx().lang).toBe('en');

    expect(native.saveLanguage.mock.calls.map(c => c[0])).toEqual(['auto', 'ja', 'en']);
    expect(results).toEqual([true, true, true]);
  });

  it('UT-LPV-007 保存に失敗したら保存済みの設定に戻り、false を返す', async () => {
    await mount('en', 'ja');
    const d = deferred<undefined>();
    native.saveLanguage.mockReturnValue(d.promise);

    const { result } = await choose('ja');
    expect(ctx().lang).toBe('ja');

    d.reject({ code: 'E_UNEXPECTED' });
    await expect(settle(result)).resolves.toBe(false);
    expect(ctx().setting).toBe('en');
    expect(ctx().lang).toBe('en');
  });

  it('UT-LPV-008 保存に成功したあとの失敗は、その保存値に戻る', async () => {
    await mount('auto', 'en');

    await expect(settle((await choose('ja')).result)).resolves.toBe(true);
    expect(ctx().setting).toBe('ja');

    native.saveLanguage.mockRejectedValue({ code: 'E_UNEXPECTED' });
    await expect(settle((await choose('en')).result)).resolves.toBe(false);
    expect(ctx().setting).toBe('ja');
  });

  it('UT-LPV-009 続けて 2 回選ぶと、保存は順番に 1 つずつ行われ、最後の選択が残る', async () => {
    await mount('auto', 'en');
    const d1 = deferred<undefined>();
    const d2 = deferred<undefined>();
    native.saveLanguage.mockReturnValueOnce(d1.promise).mockReturnValueOnce(d2.promise);

    let a!: Promise<boolean>;
    let b!: Promise<boolean>;
    await act(async () => {
      a = ctx().setLanguage('ja');
      b = ctx().setLanguage('en');
    });
    expect(native.saveLanguage).toHaveBeenCalledTimes(1);
    expect(native.saveLanguage).toHaveBeenLastCalledWith('ja');
    expect(ctx().setting).toBe('en');

    await act(async () => d1.resolve(undefined));
    expect(native.saveLanguage).toHaveBeenCalledTimes(2);
    expect(native.saveLanguage).toHaveBeenLastCalledWith('en');

    await act(async () => d2.resolve(undefined));
    await expect(settle(a)).resolves.toBe(true);
    await expect(settle(b)).resolves.toBe(true);
    expect(native.saveLanguage.mock.calls.map(c => c[0])).toEqual(['ja', 'en']);
    expect(ctx().setting).toBe('en');
  });

  it('UT-LPV-010 1 回目が失敗し 2 回目が成功しても、元には戻らない', async () => {
    await mount('auto', 'en');
    const d1 = deferred<undefined>();
    const d2 = deferred<undefined>();
    native.saveLanguage.mockReturnValueOnce(d1.promise).mockReturnValueOnce(d2.promise);

    let a!: Promise<boolean>;
    let b!: Promise<boolean>;
    await act(async () => {
      a = ctx().setLanguage('ja');
      b = ctx().setLanguage('en');
    });

    await act(async () => d1.reject({ code: 'E_UNEXPECTED' }));
    expect(ctx().setting).toBe('en');
    await act(async () => d2.resolve(undefined));

    await expect(settle(a)).resolves.toBe(true);
    await expect(settle(b)).resolves.toBe(true);
    expect(ctx().setting).toBe('en');
    expect(native.saveLanguage.mock.calls.map(c => c[0])).toEqual(['ja', 'en']);
  });

  it('UT-LPV-011 1 回目が成功し 2 回目が失敗したら、1 回目の値に戻る', async () => {
    await mount('auto', 'en');
    const d1 = deferred<undefined>();
    const d2 = deferred<undefined>();
    native.saveLanguage.mockReturnValueOnce(d1.promise).mockReturnValueOnce(d2.promise);

    let a!: Promise<boolean>;
    let b!: Promise<boolean>;
    await act(async () => {
      a = ctx().setLanguage('ja');
      b = ctx().setLanguage('en');
    });

    await act(async () => d1.resolve(undefined));
    await act(async () => d2.reject({ code: 'E_UNEXPECTED' }));

    await expect(settle(a)).resolves.toBe(true);
    await expect(settle(b)).resolves.toBe(false);
    expect(ctx().setting).toBe('ja');
  });

  it('UT-LPV-012 2 回とも失敗したら、読み込み時の設定に戻る', async () => {
    await mount('en', 'ja');
    const d1 = deferred<undefined>();
    const d2 = deferred<undefined>();
    native.saveLanguage.mockReturnValueOnce(d1.promise).mockReturnValueOnce(d2.promise);

    let a!: Promise<boolean>;
    let b!: Promise<boolean>;
    await act(async () => {
      a = ctx().setLanguage('ja');
      b = ctx().setLanguage('auto');
    });

    await act(async () => d1.reject({ code: 'E_UNEXPECTED' }));
    await act(async () => d2.reject({ code: 'E_UNEXPECTED' }));

    // A's failure was already replaced by B: not reported (detailed-design 1-9).
    await expect(settle(a)).resolves.toBe(true);
    await expect(settle(b)).resolves.toBe(false);
    expect(ctx().setting).toBe('en');
    expect(ctx().lang).toBe('en');
  });

  it('UT-LPV-013 setLanguage は描画をまたいで同じ関数で、言語が変わらなければ t も同じ', async () => {
    const { rerender } = await mount('auto', 'en');
    const before = ctx();

    await rerender(tree(<Probe />));
    expect(ctx().setLanguage).toBe(before.setLanguage);
    expect(ctx().t).toBe(before.t);
    expect(ctx()).toBe(before);

    await expect(settle((await choose('ja')).result)).resolves.toBe(true);
    expect(ctx().setLanguage).toBe(before.setLanguage);
  });

  it('UT-LPV-014 設定の読み込みは 1 回だけ', async () => {
    const { rerender } = await mount('auto', 'en');

    await rerender(tree(<Text testID="other">x</Text>));
    expect(await screen.findByTestId('other')).toBeOnTheScreen();
    await rerender(tree(<Probe />));
    await screen.findByTestId('probe');
    await settle((await choose('ja')).result);

    expect(native.getLanguageSettings).toHaveBeenCalledTimes(1);
  });

  it.each([
    ['A: resolve', true],
    ['B: reject', false],
  ])('UT-LPV-015 %s: 読み込み前にアンマウントしても状態更新も警告もない', async (_label, resolves) => {
    const consoleError = jest.spyOn(console, 'error').mockImplementation(() => {});
    const d = deferred<{ language: string; deviceLanguage: string }>();
    native.getLanguageSettings.mockReturnValue(d.promise);
    const { unmount } = await render(tree());

    await unmount();
    await act(async () => {
      if (resolves) {
        d.resolve({ language: 'ja', deviceLanguage: 'ja' });
      } else {
        d.reject({ code: 'E_UNEXPECTED' });
      }
    });

    expect(consoleError).not.toHaveBeenCalled();
  });
});

describe('useI18n', () => {
  it('UT-LPV-016 プロバイダーの外では日本語を返す', async () => {
    const { result } = await renderHook(() => useI18n());
    expect(result.current.lang).toBe('ja');
    expect(result.current.setting).toBe('ja');
    expect(result.current.deviceLanguage).toBe('ja');
    expect(result.current.t.tabs.settings).toBe('設定');

    let saved: boolean | undefined;
    await act(async () => {
      saved = await result.current.setLanguage('en');
    });
    expect(saved).toBe(false);
    expect(result.current.lang).toBe('ja');
    expect(native.saveLanguage).not.toHaveBeenCalled();
    expect(native.getLanguageSettings).not.toHaveBeenCalled();
  });

  it('UT-LPV-017 I18nContext の値がそのまま子に渡る', async () => {
    const value: I18n = {
      lang: 'en',
      t: en,
      setting: 'en',
      deviceLanguage: 'en',
      setLanguage: jest.fn(async () => true),
    };
    const wrapper = ({ children }: { children: React.ReactNode }) => (
      <I18nContext.Provider value={value}>{children}</I18nContext.Provider>
    );
    const { result } = await renderHook(() => useI18n(), { wrapper });
    expect(result.current).toBe(value);
    expect(result.current.t.tabs.settings).toBe('Settings');
    expect(native.getLanguageSettings).not.toHaveBeenCalled();
  });
});
