/** useAutoCapture. Spec: docs/tests/unit/use-auto-capture.md (UT-UAC-001..022) */
import { act, renderHook } from '@testing-library/react-native';
import { useAutoCapture } from '../src/hooks/useAutoCapture';
import NativeSnapSort from '../src/specs/NativeSnapSort';
import type { AutoCaptureSettings } from '../src/types';
import { MODEL_LABELS, createNativeMock, deferred, resetNativeMock } from '../src/test/mockSnapSort';

jest.mock('../src/specs/NativeSnapSort', () => ({
  __esModule: true,
  default: require('../src/test/mockSnapSort').createNativeMock(),
}));

// useFocusEffect: run on mount, clean up on unmount; blur()/focus() replay a focus change.
const mockFocus: { cb: null | (() => void | (() => void)); cleanup: void | (() => void) } = {
  cb: null,
  cleanup: undefined,
};
jest.mock('@react-navigation/native', () => {
  const { useEffect } = require('react');
  return {
    useFocusEffect: (cb: () => void | (() => void)) => {
      mockFocus.cb = cb;
      useEffect(() => {
        mockFocus.cleanup = cb();
        return () => {
          if (typeof mockFocus.cleanup === 'function') {
            mockFocus.cleanup();
          }
          mockFocus.cleanup = undefined;
        };
      }, [cb]);
    },
  };
});

const native = NativeSnapSort as unknown as ReturnType<typeof createNativeMock>;

const OFF: AutoCaptureSettings = { enabled: false, labels: [] };
const ON: AutoCaptureSettings = { enabled: true, labels: ['dog'] };

const flush = () => act(async () => {});
const blur = () =>
  act(async () => {
    if (typeof mockFocus.cleanup === 'function') {
      mockFocus.cleanup();
    }
    mockFocus.cleanup = undefined;
  });
const focus = () =>
  act(async () => {
    mockFocus.cleanup = mockFocus.cb!();
  });

async function mount() {
  const hook = await renderHook(() => useAutoCapture());
  await flush();
  return hook;
}
const load = (s: AutoCaptureSettings) => native.getAutoCaptureSettings.mockResolvedValue(s);
const saveArg = (n: number) => native.saveAutoCaptureSettings.mock.calls[n][0];

let consoleError: jest.SpyInstance;

beforeEach(() => {
  jest.clearAllMocks();
  resetNativeMock(native);
  mockFocus.cb = null;
  mockFocus.cleanup = undefined;
  consoleError = jest.spyOn(console, 'error').mockImplementation(() => {});
});

afterEach(() => {
  consoleError.mockRestore();
});

describe('useAutoCapture 読み込み', () => {
  it('UT-UAC-001 フォーカスで、ラベル一覧と保存済みの設定を読み込む', async () => {
    const d = deferred<AutoCaptureSettings>();
    native.getAutoCaptureSettings.mockReturnValue(d.promise);
    const { result } = await renderHook(() => useAutoCapture());
    expect(result.current.value).toEqual(OFF);
    expect(result.current.modelLabels).toBeNull();
    expect(result.current.loadError).toBeNull();

    await act(async () => d.resolve(ON));
    expect(result.current.modelLabels).toEqual(MODEL_LABELS);
    expect(result.current.value).toEqual(ON);
    expect(result.current.loadError).toBeNull();
    expect(native.getModelLabels).toHaveBeenCalledTimes(1);
    expect(native.getAutoCaptureSettings).toHaveBeenCalledTimes(1);
  });

  it('UT-UAC-002 フォーカスが戻るたびに読み直す', async () => {
    native.getAutoCaptureSettings.mockResolvedValueOnce(OFF).mockResolvedValueOnce(ON);
    const { result } = await mount();
    expect(result.current.value).toEqual(OFF);
    await blur();
    await focus();
    expect(native.getModelLabels).toHaveBeenCalledTimes(2);
    expect(native.getAutoCaptureSettings).toHaveBeenCalledTimes(2);
    expect(result.current.value).toEqual(ON);
  });

  it('UT-UAC-003 読み込みに失敗したら loadError を持ち、一覧は null のまま', async () => {
    const err = { code: 'MODEL_INVALID' };
    native.getModelLabels.mockRejectedValue(err);
    load(ON);
    const { result } = await mount();
    expect(result.current.loadError).toBe(err);
    expect(result.current.modelLabels).toBeNull();
    expect(result.current.value).toEqual(OFF);
  });

  it('UT-UAC-004 設定の読み込みだけが失敗しても、どちらも反映しない', async () => {
    const err = { code: 'E_UNEXPECTED' };
    native.getAutoCaptureSettings.mockRejectedValue(err);
    const { result } = await mount();
    expect(result.current.loadError).toBe(err);
    expect(result.current.modelLabels).toBeNull();
    expect(result.current.value).toEqual(OFF);
  });

  it('UT-UAC-005 失敗の後、フォーカスが戻って読み込みに成功したら loadError を消す', async () => {
    native.getModelLabels.mockRejectedValueOnce({ code: 'MODEL_INVALID' });
    load(ON);
    const { result } = await mount();
    expect(result.current.loadError).not.toBeNull();
    await blur();
    await focus();
    expect(result.current.loadError).toBeNull();
    expect(result.current.modelLabels).toEqual(MODEL_LABELS);
    expect(result.current.value).toEqual(ON);
  });

  it('UT-UAC-006 読み込みの間に保存を行ったら、読んだ値で上書きしない', async () => {
    const d = deferred<AutoCaptureSettings>();
    native.getAutoCaptureSettings.mockReturnValue(d.promise);
    const { result } = await mount();

    let ok!: boolean;
    await act(async () => {
      ok = await result.current.setEnabled(true);
    });
    expect(ok).toBe(true);
    await act(async () => d.resolve(OFF));
    expect(result.current.value.enabled).toBe(true);
    expect(result.current.modelLabels).toEqual(MODEL_LABELS);

    // A failing save goes back to the saved value, not to the stale loaded one.
    native.saveAutoCaptureSettings.mockRejectedValueOnce(new Error('x'));
    await act(async () => {
      ok = await result.current.setEnabled(false);
    });
    expect(ok).toBe(false);
    expect(result.current.value).toEqual({ enabled: true, labels: [] });
  });

  it('UT-UAC-007 読み込みの前に行った保存は、読み込みを妨げない', async () => {
    const { result } = await mount();
    await act(async () => {
      await result.current.setEnabled(true);
    });
    load({ enabled: true, labels: ['cat'] });
    await blur();
    await focus();
    expect(result.current.value).toEqual({ enabled: true, labels: ['cat'] });
  });

  it.each([['resolve'], ['reject']])('UT-UAC-008 フォーカスを外した後に届いた読み込みの結果は反映しない（%s）', async kind => {
    const d = deferred<AutoCaptureSettings>();
    native.getAutoCaptureSettings.mockReturnValue(d.promise);
    const { unmount } = await mount();
    await unmount();
    await act(async () => {
      if (kind === 'resolve') {
        d.resolve(ON);
      } else {
        d.reject({ code: 'E_UNEXPECTED' });
      }
    });
    expect(consoleError).not.toHaveBeenCalled();
  });
});

describe('useAutoCapture 保存', () => {
  it('UT-UAC-009 setEnabled は表示をすぐ切り替え、現在のラベルのまま保存する', async () => {
    load({ enabled: false, labels: ['dog', 'cat'] });
    const { result } = await mount();
    const d = deferred<AutoCaptureSettings>();
    native.saveAutoCaptureSettings.mockReturnValueOnce(d.promise);

    let p!: Promise<boolean>;
    await act(async () => {
      p = result.current.setEnabled(true);
    });
    expect(result.current.value).toEqual({ enabled: true, labels: ['dog', 'cat'] });
    expect(native.saveAutoCaptureSettings).toHaveBeenCalledTimes(1);
    expect(saveArg(0)).toEqual({ enabled: true, labels: ['dog', 'cat'] });

    await act(async () => d.resolve({ enabled: true, labels: ['dog', 'cat'] }));
    await expect(p).resolves.toBe(true);
    expect(result.current.value).toEqual({ enabled: true, labels: ['dog', 'cat'] });
  });

  it('UT-UAC-010 setEnabled(false) も同様に保存する', async () => {
    load(ON);
    const { result } = await mount();
    await act(async () => {
      await result.current.setEnabled(false);
    });
    expect(saveArg(0)).toEqual({ enabled: false, labels: ['dog'] });
    expect(result.current.value).toEqual({ enabled: false, labels: ['dog'] });
  });

  it.each([
    ['A', { enabled: true, labels: ['dog'] }, ['dog', 'cat'], { enabled: true, labels: ['dog', 'cat'] }],
    ['B', { enabled: false, labels: [] }, ['cat'], { enabled: false, labels: ['cat'] }],
  ])('UT-UAC-011 setLabels は有効・無効を保ったままラベルだけを保存する（%s）', async (_n, initial, labels, expected) => {
    load(initial);
    const { result } = await mount();
    await act(async () => {
      await result.current.setLabels(labels);
    });
    expect(saveArg(0)).toEqual(expected);
  });

  it.each([
    ['A', { enabled: true, labels: ['dog'] }],
    ['B', { enabled: false, labels: ['dog'] }],
  ])('UT-UAC-012 setLabels([]) は自動撮影もオフにする（%s）', async (_n, initial) => {
    load(initial);
    const { result } = await mount();
    await act(async () => {
      await result.current.setLabels([]);
    });
    expect(saveArg(0)).toEqual({ enabled: false, labels: [] });
    expect(result.current.value).toEqual({ enabled: false, labels: [] });
  });

  it('UT-UAC-013 ネイティブが返した値を反映する（一覧にないラベルは除かれる）', async () => {
    const { result } = await mount();
    native.saveAutoCaptureSettings.mockResolvedValueOnce({ enabled: true, labels: ['dog'] });
    await act(async () => {
      await result.current.setLabels(['unknown-thing', 'dog']);
    });
    expect(saveArg(0).labels).toEqual(['unknown-thing', 'dog']);
    expect(result.current.value.labels).toEqual(['dog']);
  });

  it('UT-UAC-014 保存に失敗したら false を返し、直前の保存値に戻す', async () => {
    const { result } = await mount();
    const d = deferred<AutoCaptureSettings>();
    native.saveAutoCaptureSettings.mockReturnValueOnce(d.promise);
    let p!: Promise<boolean>;
    await act(async () => {
      p = result.current.setEnabled(true);
    });
    expect(result.current.value.enabled).toBe(true);

    await act(async () => d.reject(new Error('save failed')));
    await expect(p).resolves.toBe(false);
    expect(result.current.value).toEqual(OFF);
    expect(result.current.loadError).toBeNull();
  });

  it('UT-UAC-015 戻る先は「表示していた値」ではなく「最後に保存できた値」', async () => {
    const { result } = await mount();
    await act(async () => {
      await result.current.setLabels(['dog']);
    });
    expect(result.current.value).toEqual({ enabled: false, labels: ['dog'] });
    native.saveAutoCaptureSettings.mockRejectedValueOnce(new Error('x'));
    await act(async () => {
      await result.current.setEnabled(true);
    });
    expect(result.current.value).toEqual({ enabled: false, labels: ['dog'] });
  });
});

describe('useAutoCapture 保存の順序', () => {
  it('UT-UAC-016 保存は呼んだ順に 1 件ずつネイティブへ送る', async () => {
    const { result } = await mount();
    const d1 = deferred<AutoCaptureSettings>();
    const d2 = deferred<AutoCaptureSettings>();
    native.saveAutoCaptureSettings.mockReturnValueOnce(d1.promise).mockReturnValueOnce(d2.promise);

    await act(async () => {
      void result.current.setEnabled(true);
    });
    await act(async () => {
      void result.current.setLabels(['cat']);
    });
    expect(native.saveAutoCaptureSettings).toHaveBeenCalledTimes(1);

    await act(async () => d1.resolve({ enabled: true, labels: [] }));
    expect(native.saveAutoCaptureSettings).toHaveBeenCalledTimes(2);
    expect(saveArg(0)).toEqual({ enabled: true, labels: [] });
    expect(saveArg(1)).toEqual({ enabled: true, labels: ['cat'] });

    await act(async () => d2.resolve({ enabled: true, labels: ['cat'] }));
    expect(result.current.value).toEqual({ enabled: true, labels: ['cat'] });
  });

  it('UT-UAC-017 最新の呼び出しの結果だけを画面に反映する', async () => {
    const { result } = await mount();
    const d1 = deferred<AutoCaptureSettings>();
    const d2 = deferred<AutoCaptureSettings>();
    native.saveAutoCaptureSettings.mockReturnValueOnce(d1.promise).mockReturnValueOnce(d2.promise);

    let p1!: Promise<boolean>;
    let p2!: Promise<boolean>;
    await act(async () => {
      p1 = result.current.setEnabled(true);
    });
    await act(async () => {
      p2 = result.current.setEnabled(false);
    });
    await act(async () => d1.resolve({ enabled: true, labels: [] }));
    expect(result.current.value.enabled).toBe(false);
    await act(async () => d2.resolve({ enabled: false, labels: [] }));
    expect(result.current.value).toEqual({ enabled: false, labels: [] });
    await expect(p1).resolves.toBe(true);
    await expect(p2).resolves.toBe(true);
  });

  it('UT-UAC-018 先の保存が失敗しても、後の保存は実行される', async () => {
    const { result } = await mount();
    const d1 = deferred<AutoCaptureSettings>();
    const d2 = deferred<AutoCaptureSettings>();
    native.saveAutoCaptureSettings.mockReturnValueOnce(d1.promise).mockReturnValueOnce(d2.promise);

    let p1!: Promise<boolean>;
    let p2!: Promise<boolean>;
    await act(async () => {
      p1 = result.current.setEnabled(true);
    });
    await act(async () => {
      p2 = result.current.setLabels(['dog']);
    });
    await act(async () => d1.reject(new Error('first failed')));
    expect(native.saveAutoCaptureSettings).toHaveBeenCalledTimes(2);
    await expect(p1).resolves.toBe(false);
    expect(result.current.value).toEqual({ enabled: true, labels: ['dog'] });

    await act(async () => d2.resolve({ enabled: true, labels: ['dog'] }));
    await expect(p2).resolves.toBe(true);
    expect(result.current.value).toEqual({ enabled: true, labels: ['dog'] });
  });

  it('UT-UAC-019 最新の保存が失敗したら、最後に成功した保存の値に戻す', async () => {
    const { result } = await mount();
    const d1 = deferred<AutoCaptureSettings>();
    const d2 = deferred<AutoCaptureSettings>();
    native.saveAutoCaptureSettings.mockReturnValueOnce(d1.promise).mockReturnValueOnce(d2.promise);

    let p2!: Promise<boolean>;
    await act(async () => {
      void result.current.setLabels(['dog']);
    });
    await act(async () => {
      p2 = result.current.setLabels(['dog', 'cat']);
    });
    await act(async () => d1.resolve({ enabled: false, labels: ['dog'] }));
    await act(async () => d2.reject(new Error('second failed')));
    await expect(p2).resolves.toBe(false);
    expect(result.current.value).toEqual({ enabled: false, labels: ['dog'] });
  });

  it('UT-UAC-020 読み込み前でも保存できる', async () => {
    native.getAutoCaptureSettings.mockReturnValue(new Promise(() => {}));
    const { result } = await mount();
    expect(result.current.modelLabels).toBeNull();
    await act(async () => {
      await result.current.setEnabled(true);
    });
    expect(saveArg(0)).toEqual({ enabled: true, labels: [] });
  });

  it.each([['resolve'], ['reject']])('UT-UAC-021 アンマウント後に保存が決着しても警告が出ない（%s）', async kind => {
    const { result, unmount } = await mount();
    const d = deferred<AutoCaptureSettings>();
    native.saveAutoCaptureSettings.mockReturnValueOnce(d.promise);
    let p!: Promise<boolean>;
    await act(async () => {
      p = result.current.setEnabled(true);
    });
    await unmount();
    await act(async () => {
      if (kind === 'resolve') {
        d.resolve({ enabled: true, labels: [] });
      } else {
        d.reject(new Error('x'));
      }
    });
    await expect(p).resolves.toBe(kind === 'resolve');
    expect(consoleError).not.toHaveBeenCalled();
  });

  it.each([
    ['ラベルを選んでからオン', ['cat', 'dog'], { enabled: true, labels: ['cat', 'dog'] }],
    ['オンにしてからラベルを空に', [], { enabled: false, labels: [] }],
  ])('UT-UAC-022 再描画を挟まずに続けて呼んでも、前の変更を消さない（%s）', async (name, labels, expected) => {
    load({ enabled: false, labels: ['cat'] });
    native.saveAutoCaptureSettings.mockImplementation(async (input: AutoCaptureSettings) => input);
    const { result } = await mount();
    const first = result.current;
    await act(async () => {
      if (name === 'ラベルを選んでからオン') {
        void first.setLabels(labels);
        void first.setEnabled(true);
      } else {
        void first.setEnabled(true);
        void first.setLabels(labels);
      }
    });
    await flush();
    await flush();
    expect(native.saveAutoCaptureSettings).toHaveBeenCalledTimes(2);
    expect(saveArg(1)).toEqual(expected);
    expect(result.current.value).toEqual(expected);
  });
});
