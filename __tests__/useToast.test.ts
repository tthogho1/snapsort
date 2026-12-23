/** useToast. Spec: docs/tests/unit/use-toast.md */
import { act, renderHook } from '@testing-library/react-native';
import { createElement, type ReactNode } from 'react';
import { useToast } from '../src/hooks/useToast';
import { en, ja, type Messages } from '../src/i18n';
import { I18nContext, type I18n } from '../src/i18n/useI18n';

/** A wrapper that gives the hook the table of a language (no native module). */
const contextValue = (lang: 'ja' | 'en', t: Messages): I18n => ({
  lang,
  t,
  setting: lang,
  deviceLanguage: lang,
  setLanguage: async () => true,
});
const JA_CONTEXT = contextValue('ja', ja);
const EN_CONTEXT = contextValue('en', en);
const wrapperOf = (value: () => I18n) =>
  function Wrapper({ children }: { children: ReactNode }) {
    return createElement(I18nContext.Provider, { value: value() }, children);
  };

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

describe('useToast (UI language, O-06)', () => {
  it.each([
    [{ code: 'E_BATCH_RUNNING' }, 'Settings cannot be changed while photos are being processed'],
    [{ code: 'E_PICK_FAILED' }, 'Could not select the folder'],
    [{ code: 'E_NO_ACTIVITY' }, 'Could not select the folder'],
    [{ code: 'CREDENTIALS_ERROR' }, 'Could not connect. Check the region and the identity pool ID'],
    [{ code: 'MODEL_INVALID' }, 'Could not load the classification model. Please reinstall the app'],
  ])('UT-UT-012 英語の文脈で showError(%j) は英語の文言', async (e, text) => {
    const { result } = await renderHook(() => useToast(), { wrapper: wrapperOf(() => EN_CONTEXT) });
    await act(async () => result.current.showError(e));
    expect(result.current.toast?.kind).toBe('error');
    expect(result.current.toast?.text).toBe(text);
  });

  it.each([
    [{ code: 'UNKNOWN_CODE' }],
    [{}],
    [new Error('x')],
    [null],
    [undefined],
    [42],
  ])('UT-UT-013 英語の文脈で showError(%p) は英語の MSG-099', async e => {
    const { result } = await renderHook(() => useToast(), { wrapper: wrapperOf(() => EN_CONTEXT) });
    await act(async () => result.current.showError(e));
    expect(result.current.toast).toMatchObject({ text: 'An unexpected error occurred', kind: 'error' });
  });

  it('UT-UT-014 文脈の言語が変わると、次の showError は新しい言語になる', async () => {
    let current = JA_CONTEXT;
    const { result, rerender } = await renderHook(() => useToast(), { wrapper: wrapperOf(() => current) });
    await act(async () => result.current.showError({ code: 'E_BATCH_RUNNING' }));
    expect(result.current.toast?.text).toBe('処理中は設定を変更できません');
    const before = { ...result.current };

    // No language change: the functions keep their references across renders.
    await rerender({});
    expect(result.current.showError).toBe(before.showError);

    current = EN_CONTEXT;
    await rerender({});
    await act(async () => result.current.showError({ code: 'E_BATCH_RUNNING' }));
    expect(result.current.toast?.text).toBe('Settings cannot be changed while photos are being processed');
    expect(result.current.notify).toBe(before.notify);
    expect(result.current.hide).toBe(before.hide);
    expect(result.current.showError).not.toBe(before.showError);
  });

  it.each([
    ['英語の文脈で日本語の文言', EN_CONTEXT, '設定を保存しました'],
    ['日本語の文脈で英語の文言', JA_CONTEXT, 'Settings saved'],
  ])('UT-UT-015 notify は渡された文言をそのまま表示する (%s)', async (_label, context, text) => {
    const { result } = await renderHook(() => useToast(), { wrapper: wrapperOf(() => context) });
    await act(async () => result.current.notify(text));
    expect(result.current.toast?.text).toBe(text);
  });
});
