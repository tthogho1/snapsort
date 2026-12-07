/** useToast. Spec: docs/tests/unit/use-toast.md */
import { act, renderHook } from '@testing-library/react-native';
import { useToast } from '../src/hooks/useToast';

describe('useToast', () => {
  it('UT-UT-001 初期状態ではトーストは null', async () => {
    const { result } = await renderHook(() => useToast());
    expect(result.current.toast).toBeNull();
  });

  it('UT-UT-002 notify は文言と種類と ID を持つトーストを設定する', async () => {
    const { result } = await renderHook(() => useToast());

    await act(async () => result.current.notify('設定を保存しました'));
    expect(result.current.toast).toEqual({ text: '設定を保存しました', kind: 'info', id: expect.any(Number) });

    await act(async () => result.current.notify('接続できませんでした', 'error'));
    expect(result.current.toast).toEqual({ text: '接続できませんでした', kind: 'error', id: expect.any(Number) });
  });

  it('UT-UT-003 同じ文言でも通知のたびに ID が増える', async () => {
    const { result } = await renderHook(() => useToast());
    const ids: number[] = [];
    for (let i = 0; i < 3; i++) {
      await act(async () => result.current.notify('A'));
      expect(result.current.toast?.text).toBe('A');
      ids.push(result.current.toast!.id);
    }
    expect(ids[1]).toBeGreaterThan(ids[0]);
    expect(ids[2]).toBeGreaterThan(ids[1]);
  });

  it('UT-UT-004 新しい通知は前のトーストを置き換える', async () => {
    const { result } = await renderHook(() => useToast());
    await act(async () => result.current.notify('A'));
    await act(async () => result.current.notify('B', 'error'));
    expect(result.current.toast).toEqual({ text: 'B', kind: 'error', id: expect.any(Number) });
  });

  it('UT-UT-005 hide でトーストを消す（表示中）', async () => {
    const { result } = await renderHook(() => useToast());
    await act(async () => result.current.notify('A'));
    await act(async () => result.current.hide());
    expect(result.current.toast).toBeNull();
    await act(async () => result.current.hide());
    expect(result.current.toast).toBeNull();
  });

  it('UT-UT-005 hide でトーストを消す（何も通知していない）', async () => {
    const { result } = await renderHook(() => useToast());
    await act(async () => result.current.hide());
    expect(result.current.toast).toBeNull();
    await act(async () => result.current.hide());
    expect(result.current.toast).toBeNull();
  });

  it.each([
    [{ code: 'E_BATCH_RUNNING' }, '処理中は設定を変更できません'],
    [{ code: 'E_PICK_FAILED' }, 'フォルダを選択できませんでした'],
    [{ code: 'E_NO_ACTIVITY' }, 'フォルダを選択できませんでした'],
    [{ code: 'CREDENTIALS_ERROR' }, '接続できませんでした。リージョンと ID プール ID を確認してください'],
    [{ code: 'MODEL_INVALID' }, '分類モデルを読み込めませんでした。アプリを再インストールしてください'],
  ])('UT-UT-006 showError(%j) は code を文言にして error 種別で表示する', async (e, text) => {
    const { result } = await renderHook(() => useToast());
    await act(async () => result.current.showError(e));
    expect(result.current.toast?.kind).toBe('error');
    expect(result.current.toast?.text).toBe(text);
  });

  it.each([
    [{ code: 'UNKNOWN_CODE' }],
    [{ code: '' }],
    [{}],
    [new Error('x')],
    [null],
    [undefined],
    ['文字列'],
    [42],
  ])('UT-UT-007 showError(%p) は予期しないエラー', async e => {
    const { result } = await renderHook(() => useToast());
    await act(async () => result.current.showError(e));
    expect(result.current.toast).toMatchObject({ text: '予期しないエラーが発生しました', kind: 'error' });
  });

  it('UT-UT-008 showError もトーストの ID を進める', async () => {
    const { result } = await renderHook(() => useToast());
    await act(async () => result.current.showError({ code: 'E_BATCH_RUNNING' }));
    const first = result.current.toast!.id;
    await act(async () => result.current.showError({ code: 'E_BATCH_RUNNING' }));
    expect(result.current.toast!.id).not.toBe(first);
  });

  it('UT-UT-009 関数は状態が変わっても同じ参照', async () => {
    const { result, rerender } = await renderHook(() => useToast());
    const before = { ...result.current };
    await act(async () => result.current.notify('A'));
    await rerender({});
    expect(result.current.notify).toBe(before.notify);
    expect(result.current.showError).toBe(before.showError);
    expect(result.current.hide).toBe(before.hide);
  });

  it('UT-UT-010 複数のフックは状態を共有せず、ID は共通の連番', async () => {
    const a = await renderHook(() => useToast());
    const b = await renderHook(() => useToast());
    await act(async () => a.result.current.notify('A'));
    await act(async () => b.result.current.notify('B'));
    expect(a.result.current.toast?.text).toBe('A');
    expect(b.result.current.toast?.text).toBe('B');
    expect(b.result.current.toast!.id).toBeGreaterThan(a.result.current.toast!.id);
  });

  it.each([
    ['保存しました（次回の処理で分類・送信します）: 旅行 📷<b>.jpg'],
    ['あ'.repeat(500)],
    [''],
  ])('UT-UT-011 文言をそのまま保持する (%#)', async text => {
    const { result } = await renderHook(() => useToast());
    await act(async () => result.current.notify(text));
    expect(result.current.toast).not.toBeNull();
    expect(result.current.toast?.text).toBe(text);
  });
});
