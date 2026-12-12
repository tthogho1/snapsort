/**
 * useForeground. Spec: docs/tests/unit/use-foreground.md (UT-UFG-001..004).
 * AppState.currentState is a plain jest.fn in the RN preset mock, so it is replaced with
 * jest.replaceProperty (a getter spy is not possible).
 */
import { act, renderHook } from '@testing-library/react-native';
import { AppState, type AppStateStatus } from 'react-native';
import { useForeground } from '../src/hooks/useForeground';
import { pinAppState, restoreAppState } from '../src/test/appState';

let listeners: ((s: AppStateStatus) => void)[];
let remove: jest.Mock;
let addListener: jest.SpyInstance;

beforeEach(() => {
  listeners = [];
  remove = jest.fn();
  pinAppState('active');
  addListener = jest.spyOn(AppState, 'addEventListener').mockImplementation(((type: string, l: (s: AppStateStatus) => void) => {
    if (type === 'change') {
      listeners.push(l);
    }
    return { remove };
  }) as never);
  // addEventListener is already a jest.fn in the RN preset, so spyOn returns the same mock and
  // restoreAllMocks does not clear it: count only the calls made by this test.
  addListener.mockClear();
});

afterEach(() => {
  jest.restoreAllMocks();
  restoreAppState();
});

const emit = (s: AppStateStatus) =>
  act(async () => {
    listeners.forEach(l => l(s));
  });

describe('useForeground', () => {
  it.each([
    ['active', true],
    ['background', false],
    ['inactive', false],
    ['unknown', false],
  ] as const)('UT-UFG-001 初期状態は AppState.currentState から決まる（%s → %s）', async (state, expected) => {
    pinAppState(state);
    const values: boolean[] = [];
    await renderHook(() => {
      const v = useForeground();
      values.push(v);
      return v;
    });
    expect(values[0]).toBe(expected);
  });

  it('UT-UFG-002 変化イベントに追従する', async () => {
    const consoleError = jest.spyOn(console, 'error').mockImplementation(() => {});
    const { result } = await renderHook(() => useForeground());
    const seen: boolean[] = [];
    for (const s of ['background', 'active', 'inactive', 'active'] as const) {
      await emit(s);
      seen.push(result.current);
    }
    expect(seen).toEqual([false, true, false, true]);
    expect(consoleError).not.toHaveBeenCalled();
  });

  it('UT-UFG-003 同じ状態の通知を繰り返しても変わらない', async () => {
    let renders = 0;
    const { result } = await renderHook(() => {
      renders += 1;
      return useForeground();
    });
    const base = renders;
    for (let i = 0; i < 3; i++) {
      await emit('active');
      expect(result.current).toBe(true);
    }
    expect(renders).toBe(base);
    for (let i = 0; i < 3; i++) {
      await emit('background');
      expect(result.current).toBe(false);
    }
    // One real change. React may render the component once more before bailing out of an
    // equal-value setState, so an exact count is not guaranteed: allow that one extra render.
    expect(renders).toBeGreaterThanOrEqual(base + 1);
    expect(renders).toBeLessThanOrEqual(base + 2);
    // Further identical notifications must not keep re-rendering.
    const settledRenders = renders;
    for (let i = 0; i < 3; i++) {
      await emit('background');
    }
    expect(renders).toBe(settledRenders);
    expect(result.current).toBe(false);
  });

  it('UT-UFG-004 イベントの購読は 1 回だけ行い、アンマウントで解除する', async () => {
    const consoleError = jest.spyOn(console, 'error').mockImplementation(() => {});
    const { rerender, unmount } = await renderHook(() => useForeground());
    await rerender({});
    await rerender({});
    expect(addListener).toHaveBeenCalledTimes(1);
    expect(addListener).toHaveBeenCalledWith('change', expect.any(Function));
    expect(remove).not.toHaveBeenCalled();
    await unmount();
    expect(remove).toHaveBeenCalledTimes(1);
    await emit('background');
    expect(consoleError).not.toHaveBeenCalled();
  });
});
