/**
 * @format
 * 結合テスト: docs/tests/integration/model-info-screen-flow.md (IT-UI-001〜007, jest 分)
 * 画面(App) と TurboModule(NativeSnapSort) の契約を、TurboModule をモックして確認する。
 */
import NativeSnapSort from '../../src/specs/NativeSnapSort';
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
} from '../../src/test/appTestUtils';

jest.mock('../../src/specs/NativeSnapSort', () => ({
  __esModule: true,
  default: { getModelInfo: jest.fn() },
}));

const getModelInfo = NativeSnapSort.getModelInfo as jest.Mock;

const OK = { name: 'yolo26n-coco', version: '1', numClasses: 80, inputSize: 640 };

describe('モデル情報表示フロー（画面 → TurboModule）', () => {
  beforeEach(() => {
    jest.resetAllMocks();
  });
  afterEach(() => {
    jest.restoreAllMocks();
  });

  it('IT-UI-001 取得中は「読み込み中」の文言が出る', async () => {
    getModelInfo.mockReturnValue(new Promise(() => {}));

    const root = await renderApp();

    expect(hasText(root, LOADING_TEXT)).toBe(true);
    expect(byTestId(root, 'model-info')).toHaveLength(0);
    expect(byTestId(root, 'model-error')).toHaveLength(0);
  });

  it('IT-UI-002 成功時にモデル名・クラス数・入力サイズが表示される', async () => {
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
  });

  it('IT-UI-003 MODEL_INVALID で reject されるとコード付きのエラー文言が表示される', async () => {
    getModelInfo.mockRejectedValue({ code: 'MODEL_INVALID' });

    const root = await renderApp();

    expect(byTestId(root, 'model-error')).toHaveLength(1);
    expect(hasText(root, errorText('MODEL_INVALID'))).toBe(true);
    expect(byTestId(root, 'model-info')).toHaveLength(0);
  });

  it('IT-UI-004 code のない例外では E_UNEXPECTED が表示される', async () => {
    getModelInfo.mockRejectedValue(new Error('x'));

    const root = await renderApp();

    expect(byTestId(root, 'model-error')).toHaveLength(1);
    expect(hasText(root, errorText('E_UNEXPECTED'))).toBe(true);
  });

  describe('IT-UI-005 取得完了前にアンマウントしても状態更新が起きない', () => {
    it('IT-UI-005 resolve', async () => {
      const errorSpy = jest.spyOn(console, 'error').mockImplementation(() => {});
      const d = deferred<typeof OK>();
      getModelInfo.mockReturnValue(d.promise);

      const root = await renderApp();
      await unmountApp(root);
      await flush(() => d.resolve(OK));
      await new Promise<void>(r => setImmediate(r));

      expect(errorSpy).not.toHaveBeenCalled();
    });

    it('IT-UI-005 reject', async () => {
      const errorSpy = jest.spyOn(console, 'error').mockImplementation(() => {});
      const d = deferred<typeof OK>();
      getModelInfo.mockReturnValue(d.promise);

      const root = await renderApp();
      await unmountApp(root);
      await flush(() => d.reject({ code: 'MODEL_INVALID' }));
      await new Promise<void>(r => setImmediate(r));

      expect(errorSpy).not.toHaveBeenCalled();
    });
  });

  it('IT-UI-006 表示時に getModelInfo が 1 回だけ呼ばれる', async () => {
    getModelInfo.mockResolvedValue(OK);

    const root = await renderApp();
    expect(byTestId(root, 'model-info')).toHaveLength(1);
    await rerenderApp(root);

    expect(getModelInfo).toHaveBeenCalledTimes(1);
  });

  it('IT-UI-007 版つきのモデル名が 名前@版 形式で、数値が整数表記で表示される', async () => {
    getModelInfo.mockResolvedValue({
      name: 'custom-model',
      version: '2',
      numClasses: 1,
      inputSize: 320,
    });

    const root = await renderApp();

    expect(texts(root)).toEqual(
      expect.arrayContaining([
        'モデル: custom-model@2',
        'クラス数: 1',
        '入力サイズ: 320',
      ]),
    );
    expect(texts(root).some(t => t.includes('.0'))).toBe(false);
  });
});
