/** useBatch / isRunActive. Spec: docs/tests/unit/use-batch.md */
import { act, renderHook } from '@testing-library/react-native';
import { DeviceEventEmitter, PermissionsAndroid, Platform } from 'react-native';
import { isRunActive, useBatch } from '../src/hooks/useBatch';
import NativeSnapSort from '../src/specs/NativeSnapSort';
import type { BatchStatus } from '../src/types';
import {
  createNativeMock,
  deferred,
  emitProgress,
  resetNativeMock,
  status,
} from '../src/test/mockSnapSort';

jest.mock('../src/specs/NativeSnapSort', () => ({
  __esModule: true,
  default: require('../src/test/mockSnapSort').createNativeMock(),
}));

const native = NativeSnapSort as unknown as ReturnType<typeof createNativeMock>;
const PROGRESS = 'onBatchProgress';
const POST_NOTIFICATIONS = 'android.permission.POST_NOTIFICATIONS';

let consoleError: jest.SpyInstance;

beforeEach(() => {
  resetNativeMock(native);
  consoleError = jest.spyOn(console, 'error').mockImplementation(() => {});
});

afterEach(() => {
  jest.restoreAllMocks();
});

const flush = () => act(async () => {});

function setPlatform(os: 'android' | 'ios', version: number) {
  jest.replaceProperty(Platform, 'OS', os);
  jest.spyOn(Platform, 'Version', 'get').mockReturnValue(version as never);
}

describe('mount', () => {
  it('UT-UB-001 マウント時に最新の実行を取得して status と loaded を設定する', async () => {
    const d = deferred<BatchStatus | null>();
    native.getBatchStatus.mockReturnValue(d.promise);
    const { result } = await renderHook(() => useBatch());

    expect(result.current.status).toBeNull();
    expect(result.current.loaded).toBe(false);
    expect(result.current.isRunning).toBe(false);

    const s = status({ state: 'RUNNING', processed: 3 });
    await act(async () => d.resolve(s));
    expect(result.current.status).toEqual(s);
    expect(result.current.loaded).toBe(true);
    expect(result.current.isRunning).toBe(true);
  });

  it('UT-UB-002 実行記録がなければ status は null のまま loaded になる', async () => {
    native.getBatchStatus.mockResolvedValue(null);
    const { result } = await renderHook(() => useBatch());
    await flush();
    expect(result.current.status).toBeNull();
    expect(result.current.loaded).toBe(true);
    expect(result.current.isRunning).toBe(false);
  });

  it('UT-UB-003 初期取得に失敗しても loaded になり、例外は出ない', async () => {
    native.getBatchStatus.mockRejectedValue({ code: 'E_UNEXPECTED' });
    const { result } = await renderHook(() => useBatch());
    await flush();
    expect(result.current.status).toBeNull();
    expect(result.current.loaded).toBe(true);
    expect(consoleError).not.toHaveBeenCalled();
  });

  it('UT-UB-004 購読してから初期取得を呼ぶ', async () => {
    const addListener = jest.spyOn(DeviceEventEmitter, 'addListener');
    await renderHook(() => useBatch());
    await flush();

    const subscribed = addListener.mock.calls
      .map((c, i) => ({ event: c[0], order: addListener.mock.invocationCallOrder[i] }))
      .filter(c => c.event === PROGRESS);
    expect(subscribed).toHaveLength(1);
    expect(native.getBatchStatus).toHaveBeenCalledTimes(1);
    expect(subscribed[0].order).toBeLessThan(native.getBatchStatus.mock.invocationCallOrder[0]);
  });
});

describe('events', () => {
  it('UT-UB-005 進捗イベントで status が更新され loaded になる', async () => {
    const d = deferred<BatchStatus | null>();
    native.getBatchStatus.mockReturnValue(d.promise);
    const { result } = await renderHook(() => useBatch());
    await act(async () => d.resolve(null));

    const events = [
      status({ state: 'QUEUED', total: 0 }),
      status({ state: 'RUNNING', processed: 3 }),
      status({ state: 'SUCCEEDED', processed: 10, finishedAt: '2026-12-06T10:20:00.000+09:00' }),
    ];
    const running: boolean[] = [];
    for (const e of events) {
      await act(async () => emitProgress(e));
      expect(result.current.status).toEqual(e);
      expect(result.current.loaded).toBe(true);
      running.push(result.current.isRunning);
    }
    expect(running).toEqual([true, true, false]);
  });

  it('UT-UB-006 初期取得より先にイベントを受けたら、遅れて届いた初期取得は無視する', async () => {
    const d = deferred<BatchStatus | null>();
    native.getBatchStatus.mockReturnValue(d.promise);
    const { result } = await renderHook(() => useBatch());

    await act(async () => emitProgress(status({ processed: 5, uploaded: 5 })));
    expect(result.current.status?.processed).toBe(5);
    expect(result.current.loaded).toBe(true);

    await act(async () => d.resolve(status({ processed: 1 })));
    expect(result.current.status?.processed).toBe(5);
  });

  it('UT-UB-007 初期取得が先に届いても、後のイベントで上書きされる', async () => {
    native.getBatchStatus.mockResolvedValue(status({ processed: 1 }));
    const { result } = await renderHook(() => useBatch());
    await flush();
    expect(result.current.status?.processed).toBe(1);

    await act(async () => emitProgress(status({ processed: 4 })));
    expect(result.current.status?.processed).toBe(4);
  });

  it('UT-UB-008 イベントを先に受け、初期取得が失敗しても status を保つ', async () => {
    const d = deferred<BatchStatus | null>();
    native.getBatchStatus.mockReturnValue(d.promise);
    const { result } = await renderHook(() => useBatch());

    await act(async () => emitProgress(status({ processed: 2 })));
    await act(async () => d.reject({ code: 'E_UNEXPECTED' }));
    expect(result.current.status?.processed).toBe(2);
    expect(result.current.loaded).toBe(true);
    expect(consoleError).not.toHaveBeenCalled();
  });
});

describe('isRunActive', () => {
  it.each([
    [null, false],
    [status({ state: 'QUEUED' }), true],
    [status({ state: 'RUNNING' }), true],
    [status({ state: 'SUCCEEDED' }), false],
    [status({ state: 'FAILED' }), false],
    [status({ state: 'CANCELLED' }), false],
  ])('UT-UB-009 isRunActive(%j)', (s, expected) => {
    expect(isRunActive(s)).toBe(expected);
  });

  it.each([
    ['QUEUED', true],
    ['FAILED', false],
  ] as const)('UT-UB-009 フック経由でも %s の isRunning は %s', async (state, expected) => {
    native.getBatchStatus.mockResolvedValue(status({ state }));
    const { result } = await renderHook(() => useBatch());
    await flush();
    expect(result.current.isRunning).toBe(expected);
  });
});

describe('unmount', () => {
  it('UT-UB-010 アンマウント後は購読を解除し、状態を更新しない', async () => {
    const d = deferred<BatchStatus | null>();
    native.getBatchStatus.mockReturnValue(d.promise);
    const { unmount } = await renderHook(() => useBatch());
    expect(DeviceEventEmitter.listenerCount(PROGRESS)).toBe(1);

    await unmount();
    expect(DeviceEventEmitter.listenerCount(PROGRESS)).toBe(0);

    await act(async () => d.resolve(status()));
    await act(async () => emitProgress(status()));
    expect(consoleError).not.toHaveBeenCalled();
  });
});

describe('start', () => {
  it('UT-UB-011 start は通知の権限を要求してから開始し、状態を取り直す', async () => {
    setPlatform('android', 33);
    const request = jest.spyOn(PermissionsAndroid, 'request').mockResolvedValue('granted');
    native.getBatchStatus
      .mockResolvedValueOnce(null)
      .mockResolvedValue(status({ state: 'QUEUED', total: 0 }));
    const { result } = await renderHook(() => useBatch());
    await flush();

    await act(async () => result.current.start());

    expect(request).toHaveBeenCalledWith(POST_NOTIFICATIONS);
    expect(native.startBatch).toHaveBeenCalledTimes(1);
    expect(native.getBatchStatus).toHaveBeenCalledTimes(2);
    const reqOrder = request.mock.invocationCallOrder[0];
    const startOrder = native.startBatch.mock.invocationCallOrder[0];
    const refetchOrder = native.getBatchStatus.mock.invocationCallOrder[1];
    expect(reqOrder).toBeLessThan(startOrder);
    expect(startOrder).toBeLessThan(refetchOrder);
    expect(result.current.status?.state).toBe('QUEUED');
    expect(result.current.isRunning).toBe(true);
  });

  it.each([
    ['android', 32, 0],
    ['android', 33, 1],
    ['android', 34, 1],
    ['ios', 17, 0],
  ] as const)('UT-UB-012 (%s, %d) の権限要求は %d 回で、startBatch は 1 回', async (os, version, calls) => {
    setPlatform(os, version);
    const request = jest.spyOn(PermissionsAndroid, 'request').mockResolvedValue('granted');
    const { result } = await renderHook(() => useBatch());
    await flush();

    await act(async () => result.current.start());

    expect(request).toHaveBeenCalledTimes(calls);
    expect(native.startBatch).toHaveBeenCalledTimes(1);
  });

  it.each([
    ['denied', 'resolve'],
    ['never_ask_again', 'resolve'],
    ['x', 'reject'],
  ] as const)('UT-UB-013 権限が %s（%s）でも開始する', async (value, mode) => {
    setPlatform('android', 33);
    const request = jest.spyOn(PermissionsAndroid, 'request');
    if (mode === 'resolve') {
      request.mockResolvedValue(value as never);
    } else {
      request.mockRejectedValue(new Error('boom'));
    }
    const { result } = await renderHook(() => useBatch());
    await flush();

    await act(async () => {
      await expect(result.current.start()).resolves.toBeUndefined();
    });
    expect(native.startBatch).toHaveBeenCalledTimes(1);
  });

  it('UT-UB-014 startBatch が失敗したら start も失敗し、状態は変えない', async () => {
    setPlatform('ios', 17);
    const succeeded = status({ state: 'SUCCEEDED', processed: 10 });
    native.getBatchStatus.mockResolvedValue(succeeded);
    native.startBatch.mockRejectedValue({ code: 'E_UNEXPECTED' });
    const { result } = await renderHook(() => useBatch());
    await flush();

    await act(async () => {
      await expect(result.current.start()).rejects.toEqual({ code: 'E_UNEXPECTED' });
    });
    expect(native.getBatchStatus).toHaveBeenCalledTimes(1);
    expect(result.current.status).toEqual(succeeded);
  });

  it.each([
    ['A 古い（同じ runId・processed 3）', status({ runId: 'run-1', processed: 3 }), 'prev'],
    ['B 同じ値（processed 5）', status({ runId: 'run-1', processed: 5, uploaded: 4 }), 'refetched'],
    ['C 新しい（processed 8）', status({ runId: 'run-1', processed: 8 }), 'refetched'],
    ['D 別の実行（run-2）', status({ runId: 'run-2', processed: 0 }), 'refetched'],
  ] as const)('UT-UB-015 開始直後の取り直し %s', async (_name, refetched, expected) => {
    setPlatform('ios', 17);
    native.getBatchStatus.mockResolvedValueOnce(null).mockResolvedValue(refetched);
    const { result } = await renderHook(() => useBatch());
    await flush();
    const prev = status({ runId: 'run-1', processed: 5 });
    await act(async () => emitProgress(prev));
    expect(result.current.status).toEqual(prev);

    await act(async () => result.current.start());

    expect(result.current.status).toEqual(expected === 'prev' ? prev : refetched);
  });

  it('UT-UB-016 開始直後の取り直しで null が返ると status は null になる', async () => {
    setPlatform('ios', 17);
    native.getBatchStatus.mockResolvedValueOnce(status({ processed: 2 })).mockResolvedValue(null);
    const { result } = await renderHook(() => useBatch());
    await flush();
    expect(result.current.status).not.toBeNull();

    await act(async () => result.current.start());
    expect(result.current.status).toBeNull();
  });
});

describe('cancel', () => {
  it('UT-UB-017 cancel（成功）は cancelBatch を呼び、resolve する', async () => {
    const { result } = await renderHook(() => useBatch());
    await flush();
    const before = result.current.status;

    await act(async () => {
      await expect(result.current.cancel()).resolves.toBeUndefined();
    });
    expect(native.cancelBatch).toHaveBeenCalledTimes(1);
    expect(result.current.status).toBe(before);
  });

  it('UT-UB-017 cancel（失敗）は同じ値で reject される', async () => {
    native.cancelBatch.mockRejectedValue({ code: 'E_UNEXPECTED' });
    const { result } = await renderHook(() => useBatch());
    await flush();
    const before = result.current.status;

    await act(async () => {
      await expect(result.current.cancel()).rejects.toEqual({ code: 'E_UNEXPECTED' });
    });
    expect(native.cancelBatch).toHaveBeenCalledTimes(1);
    expect(result.current.status).toBe(before);
  });
});

describe('stability', () => {
  it('UT-UB-018 start と cancel は再描画しても同じ関数', async () => {
    const { result, rerender } = await renderHook(() => useBatch());
    await flush();
    const { start, cancel } = result.current;

    await rerender({});
    expect(result.current.start).toBe(start);
    expect(result.current.cancel).toBe(cancel);

    await act(async () => emitProgress(status({ processed: 2 })));
    expect(result.current.start).toBe(start);
    expect(result.current.cancel).toBe(cancel);
  });

  it('UT-UB-019 getBatchStatus はマウント時に 1 回だけ呼ばれる', async () => {
    const addListener = jest.spyOn(DeviceEventEmitter, 'addListener');
    const { rerender } = await renderHook(() => useBatch());
    await flush();

    await rerender({});
    await rerender({});
    await act(async () => emitProgress(status({ processed: 1 })));
    await act(async () => emitProgress(status({ processed: 2 })));

    expect(native.getBatchStatus).toHaveBeenCalledTimes(1);
    expect(addListener.mock.calls.filter(c => c[0] === PROGRESS)).toHaveLength(1);
  });
});
