/** useCameraPermission. Spec: docs/tests/unit/use-camera-permission.md (UT-UCP-001..014). */
import { act, renderHook, waitFor } from '@testing-library/react-native';
import { Linking, PermissionsAndroid, type PermissionStatus } from 'react-native';
import { useCameraPermission } from '../src/hooks/useCameraPermission';
import { useForeground } from '../src/hooks/useForeground';
import { deferred } from '../src/test/mockSnapSort';

jest.mock('../src/hooks/useForeground');

const CAMERA = PermissionsAndroid.PERMISSIONS.CAMERA;
const R = PermissionsAndroid.RESULTS;

let foreground: boolean;
let check: jest.SpyInstance;
let request: jest.SpyInstance;
let consoleError: jest.SpyInstance;

beforeEach(() => {
  jest.clearAllMocks();
  foreground = true;
  jest.mocked(useForeground).mockImplementation(() => foreground);
  check = jest.spyOn(PermissionsAndroid, 'check').mockResolvedValue(true);
  request = jest.spyOn(PermissionsAndroid, 'request').mockResolvedValue(R.GRANTED);
  consoleError = jest.spyOn(console, 'error').mockImplementation(() => {});
});

afterEach(() => {
  jest.restoreAllMocks();
});

const hook = () => renderHook(() => useCameraPermission());
const permissionIs = (result: { current: { permission: string } }, p: string) =>
  waitFor(() => expect(result.current.permission).toBe(p));
const flush = () => act(async () => {});

async function toBackgroundAndBack(rerender: () => Promise<unknown>) {
  foreground = false;
  await rerender();
  foreground = true;
  await rerender();
}

describe('useCameraPermission', () => {
  it('UT-UCP-001 最初の状態は checking', async () => {
    check.mockReturnValue(new Promise(() => {}));
    const { result } = await hook();
    expect(result.current.permission).toBe('checking');
    expect(check).toHaveBeenCalledTimes(1);
    expect(check).toHaveBeenCalledWith(CAMERA);
    expect(request).not.toHaveBeenCalled();
  });

  it('UT-UCP-002 許可済みなら granted になり、要求しない', async () => {
    const { result } = await hook();
    await permissionIs(result, 'granted');
    expect(request).not.toHaveBeenCalled();
  });

  it('UT-UCP-003 未許可なら 1 回だけ要求し、許可されれば granted', async () => {
    check.mockResolvedValue(false);
    request.mockResolvedValue(R.GRANTED);
    const { result } = await hook();
    await permissionIs(result, 'granted');
    expect(request).toHaveBeenCalledTimes(1);
    expect(request).toHaveBeenCalledWith(CAMERA);
  });

  it.each([
    [R.GRANTED, 'granted'],
    [R.DENIED, 'denied'],
    [R.NEVER_ASK_AGAIN, 'blocked'],
    ['unknown' as PermissionStatus, 'denied'],
  ])('UT-UCP-004 要求の結果 %s は %s になる', async (status, expected) => {
    check.mockResolvedValue(false);
    request.mockResolvedValue(status);
    const { result } = await hook();
    await permissionIs(result, expected);
  });

  it('UT-UCP-005 request が失敗したら denied になる', async () => {
    check.mockResolvedValue(false);
    request.mockRejectedValue(new Error('no activity'));
    const { result } = await hook();
    await permissionIs(result, 'denied');
    await act(async () => {
      await expect(result.current.request()).resolves.toBeUndefined();
    });
    expect(result.current.permission).toBe('denied');
    expect(consoleError).not.toHaveBeenCalled();
  });

  it('UT-UCP-006 check が失敗したら denied になる', async () => {
    check.mockRejectedValue(new Error('check failed'));
    const { result } = await hook();
    await permissionIs(result, 'denied');
    expect(request).not.toHaveBeenCalled();
    expect(consoleError).not.toHaveBeenCalled();
  });

  it('UT-UCP-007 前面に戻ったときは確認だけ行い、勝手に再要求しない', async () => {
    check.mockResolvedValue(false);
    request.mockResolvedValue(R.DENIED);
    const { result, rerender } = await hook();
    await permissionIs(result, 'denied');
    for (let i = 1; i <= 2; i++) {
      await toBackgroundAndBack(() => rerender({}));
      await waitFor(() => expect(check).toHaveBeenCalledTimes(1 + i));
      await flush();
    }
    expect(check).toHaveBeenCalledTimes(3);
    expect(request).toHaveBeenCalledTimes(1);
    expect(result.current.permission).toBe('denied');
  });

  it.each([
    [R.NEVER_ASK_AGAIN, 'blocked'],
    [R.DENIED, 'denied'],
  ])('UT-UCP-008 OS の設定で許可して戻ると granted になる（%s から）', async (status, state) => {
    check.mockResolvedValue(false);
    request.mockResolvedValue(status);
    const { result, rerender } = await hook();
    await permissionIs(result, state);
    check.mockResolvedValue(true);
    await toBackgroundAndBack(() => rerender({}));
    await permissionIs(result, 'granted');
    expect(request).toHaveBeenCalledTimes(1);
  });

  it('UT-UCP-009 バックグラウンドの間は確認しない', async () => {
    foreground = false;
    const { result, rerender } = await hook();
    await flush();
    expect(check).not.toHaveBeenCalled();
    expect(request).not.toHaveBeenCalled();
    expect(result.current.permission).toBe('checking');
    foreground = true;
    await rerender({});
    await permissionIs(result, 'granted');
    expect(check).toHaveBeenCalledTimes(1);
  });

  it('UT-UCP-010 前面のままの再描画では確認を繰り返さない', async () => {
    const { result, rerender } = await hook();
    await permissionIs(result, 'granted');
    for (let i = 0; i < 3; i++) {
      await rerender({});
    }
    await flush();
    expect(check).toHaveBeenCalledTimes(1);
    expect(result.current.permission).toBe('granted');
  });

  it('UT-UCP-011 request を呼ぶと画面から再要求できる', async () => {
    check.mockResolvedValue(false);
    request.mockResolvedValueOnce(R.DENIED).mockResolvedValueOnce(R.GRANTED);
    const { result } = await hook();
    await permissionIs(result, 'denied');
    await act(() => result.current.request());
    expect(request).toHaveBeenCalledTimes(2);
    expect(result.current.permission).toBe('granted');
  });

  it('UT-UCP-012 granted の後に取り消されて戻ったときの扱い', async () => {
    const { result, rerender } = await hook();
    await permissionIs(result, 'granted');
    expect(request).not.toHaveBeenCalled();
    check.mockResolvedValue(false);
    request.mockResolvedValue(R.DENIED);
    await toBackgroundAndBack(() => rerender({}));
    await permissionIs(result, 'denied');
    expect(check).toHaveBeenCalledTimes(2);
    expect(request).toHaveBeenCalledTimes(1);
  });

  it.each([
    ['resolve', () => Promise.resolve()],
    ['reject', () => Promise.reject(new Error('cannot open'))],
  ])('UT-UCP-013 openSettings は OS の設定画面を開く（%s）', async (_name, impl) => {
    const open = jest.spyOn(Linking, 'openSettings').mockImplementation(impl as never);
    const { result, rerender } = await hook();
    await permissionIs(result, 'granted');
    const { openSettings, request: req } = result.current;
    await act(async () => {
      result.current.openSettings();
    });
    expect(open).toHaveBeenCalledTimes(1);
    expect(result.current.permission).toBe('granted');
    expect(consoleError).not.toHaveBeenCalled();
    await rerender({});
    expect(result.current.openSettings).toBe(openSettings);
    expect(result.current.request).toBe(req);
  });

  it('UT-UCP-014 アンマウント後に結果が届いても警告が出ない', async () => {
    const c = deferred<boolean>();
    const r = deferred<PermissionStatus>();
    check.mockReturnValue(c.promise);
    request.mockReturnValue(r.promise);
    const { unmount } = await hook();
    await unmount();
    await act(async () => c.resolve(false));
    await act(async () => r.resolve(R.GRANTED));
    expect(consoleError).not.toHaveBeenCalled();
  });
});
