/**
 * @format
 * 単体テスト: docs/tests/unit/app.md (UT-APP-001〜011)
 */
import NativeSnapSort from '../src/specs/NativeSnapSort';
import {
  LOADING_TEXT,
  byTestId,
  deferred,
  errorText,
  flush,
  hasText,
  renderApp,
  rerenderApp,
  texts,
  unmountApp,
} from '../src/test/appTestUtils';

jest.mock('../src/specs/NativeSnapSort', () => ({
  __esModule: true,
  default: { getModelInfo: jest.fn() },
}));

const getModelInfo = NativeSnapSort.getModelInfo as jest.Mock;

// Node's process (no @types/node in tsconfig): typed via globalThis.
const nodeProcess = (
  globalThis as unknown as {
    process: {
      on(event: string, listener: (reason: unknown) => void): void;
      off(event: string, listener: (reason: unknown) => void): void;
    };
  }
).process;

const OK = { name: 'yolo26n-coco', version: '1', numClasses: 80, inputSize: 640 };

describe('App', () => {
  beforeEach(() => {
    jest.resetAllMocks();
  });
  afterEach(() => {
    jest.restoreAllMocks();
  });

  it('UT-APP-001 読み込み中はロード表示が出て、モデル情報・エラーは出ない', async () => {
    getModelInfo.mockReturnValue(new Promise(() => {}));

    const root = await renderApp();

    expect(hasText(root, 'snapsort')).toBe(true);
    expect(hasText(root, LOADING_TEXT)).toBe(true);
    expect(byTestId(root, 'model-info')).toHaveLength(0);
    expect(byTestId(root, 'model-error')).toHaveLength(0);
  });

  it('UT-APP-002 成功するとモデル名・バージョン・クラス数・入力サイズを表示する', async () => {
    getModelInfo.mockResolvedValue(OK);

    const root = await renderApp();

    expect(byTestId(root, 'model-info')).toHaveLength(1);
    expect(texts(root)).toEqual(
      expect.arrayContaining([
        'モデル: yolo26n-coco@1',
        'クラス数: 80',
        '入力サイズ: 640',
      ]),
    );
    expect(hasText(root, LOADING_TEXT)).toBe(false);
    expect(byTestId(root, 'model-error')).toHaveLength(0);
  });

  it('UT-APP-003 失敗するとエラーコード付きのエラー表示になる', async () => {
    getModelInfo.mockRejectedValue({ code: 'MODEL_INVALID' });

    const root = await renderApp();

    expect(byTestId(root, 'model-error')).toHaveLength(1);
    expect(hasText(root, errorText('MODEL_INVALID'))).toBe(true);
    expect(hasText(root, LOADING_TEXT)).toBe(false);
    expect(byTestId(root, 'model-info')).toHaveLength(0);
  });

  it.each(['MODEL_INVALID', 'E_UNEXPECTED', 'INFERENCE_ERROR', 'X'])(
    'UT-APP-004 いろいろなエラーコードをそのまま表示する (%s)',
    async code => {
      getModelInfo.mockRejectedValue({ code });

      const root = await renderApp();

      expect(texts(root).some(t => t.includes(`（${code}）`))).toBe(true);
      expect(hasText(root, errorText(code))).toBe(true);
    },
  );

  it.each<[string, unknown]>([
    ['Error(code なし)', new Error('x')],
    ['{}', {}],
    ['undefined', undefined],
    ['null', null],
    ['文字列', '文字列'],
    ['{ code: undefined }', { code: undefined }],
  ])(
    'UT-APP-005 code を持たないエラーは E_UNEXPECTED として表示する (%s)',
    async (_label, reason) => {
      getModelInfo.mockImplementation(() => Promise.reject(reason));

      const root = await renderApp();

      expect(hasText(root, errorText('E_UNEXPECTED'))).toBe(true);
      expect(byTestId(root, 'model-error')).toHaveLength(1);
    },
  );

  it('UT-APP-006 code が空文字のときは E_UNEXPECTED を表示する', async () => {
    getModelInfo.mockRejectedValue({ code: '' });

    const root = await renderApp();

    expect(byTestId(root, 'model-error')).toHaveLength(1);
    expect(hasText(root, errorText('E_UNEXPECTED'))).toBe(true);
  });

  it('UT-APP-007 getModelInfo はマウント時に 1 回だけ呼ばれる', async () => {
    getModelInfo.mockResolvedValue(OK);

    const root = await renderApp();
    const before = texts(root);
    await rerenderApp(root);
    await rerenderApp(root);

    expect(getModelInfo).toHaveBeenCalledTimes(1);
    expect(texts(root)).toEqual(before);
    expect(byTestId(root, 'model-info')).toHaveLength(1);
  });

  describe('UT-APP-008 アンマウント後に決着してもエラーや警告が出ない', () => {
    let unhandled: unknown[];
    const onUnhandled = (reason: unknown) => {
      unhandled.push(reason);
    };

    beforeEach(() => {
      unhandled = [];
      nodeProcess.on('unhandledRejection', onUnhandled);
    });
    afterEach(() => {
      nodeProcess.off('unhandledRejection', onUnhandled);
    });

    it('UT-APP-008 A: アンマウント後に resolve', async () => {
      const errorSpy = jest.spyOn(console, 'error').mockImplementation(() => {});
      const d = deferred<typeof OK>();
      getModelInfo.mockReturnValue(d.promise);

      const root = await renderApp();
      await unmountApp(root);
      await flush(() => d.resolve(OK));
      await new Promise<void>(r => setImmediate(r));

      expect(errorSpy).not.toHaveBeenCalled();
      expect(unhandled).toHaveLength(0);
    });

    it('UT-APP-008 B: アンマウント後に reject', async () => {
      const errorSpy = jest.spyOn(console, 'error').mockImplementation(() => {});
      const d = deferred<typeof OK>();
      getModelInfo.mockReturnValue(d.promise);

      const root = await renderApp();
      await unmountApp(root);
      await flush(() => d.reject({ code: 'MODEL_INVALID' }));
      await new Promise<void>(r => setImmediate(r));

      expect(errorSpy).not.toHaveBeenCalled();
      expect(unhandled).toHaveLength(0);
    });
  });

  it('UT-APP-009 成功とエラーは同時に表示されない', async () => {
    // 読み込み中
    const d = deferred<typeof OK>();
    getModelInfo.mockReturnValue(d.promise);
    const loading = await renderApp();
    expect(hasText(loading, LOADING_TEXT)).toBe(true);
    expect(byTestId(loading, 'model-info')).toHaveLength(0);
    expect(byTestId(loading, 'model-error')).toHaveLength(0);
    await unmountApp(loading);

    // 成功
    getModelInfo.mockResolvedValue(OK);
    const ready = await renderApp();
    expect(byTestId(ready, 'model-info')).toHaveLength(1);
    expect(hasText(ready, LOADING_TEXT)).toBe(false);
    expect(byTestId(ready, 'model-error')).toHaveLength(0);
    await unmountApp(ready);

    // エラー
    getModelInfo.mockRejectedValue({ code: 'MODEL_INVALID' });
    const failed = await renderApp();
    expect(byTestId(failed, 'model-error')).toHaveLength(1);
    expect(hasText(failed, LOADING_TEXT)).toBe(false);
    expect(byTestId(failed, 'model-info')).toHaveLength(0);
  });

  it('UT-APP-010 クラス数・入力サイズが 0 でも表示される', async () => {
    getModelInfo.mockResolvedValue({
      name: 'm',
      version: '0',
      numClasses: 0,
      inputSize: 0,
    });

    const root = await renderApp();

    expect(texts(root)).toEqual(
      expect.arrayContaining(['モデル: m@0', 'クラス数: 0', '入力サイズ: 0']),
    );
  });

  it('UT-APP-011 長いモデル名や特殊文字も表示できる', async () => {
    getModelInfo.mockResolvedValueOnce({
      name: '犬猫モデル<b>x</b>',
      version: '1.0-β',
      numClasses: 80,
      inputSize: 640,
    });
    const special = await renderApp();
    expect(hasText(special, 'モデル: 犬猫モデル<b>x</b>@1.0-β')).toBe(true);
    await unmountApp(special);

    const longName = 'a'.repeat(200);
    getModelInfo.mockResolvedValueOnce({
      name: longName,
      version: '1',
      numClasses: 80,
      inputSize: 640,
    });
    const long = await renderApp();
    expect(hasText(long, `モデル: ${longName}@1`)).toBe(true);
  });
});
