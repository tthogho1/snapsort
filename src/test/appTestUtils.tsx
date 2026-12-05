/**
 * Test helpers for rendering App with react-test-renderer (shared by unit/integration tests).
 */
import ReactTestRenderer from 'react-test-renderer';
import App from '../App';

export type Root = ReactTestRenderer.ReactTestRenderer;

/** Flattens the rendered text of an element (children may be split into several strings). */
export function textOf(node: ReactTestRenderer.ReactTestInstance): string {
  return node.children
    .map(c => (typeof c === 'string' ? c : textOf(c)))
    .join('');
}

/** Host (native) elements with the given testID; composite wrappers carry the same prop. */
export function byTestId(root: Root, testID: string) {
  return root.root.findAll(
    n => typeof n.type === 'string' && n.props.testID === testID,
  );
}

/** Text of every host Text element on the screen. */
export function texts(root: Root): string[] {
  return root.root
    .findAll(n => (n.type as unknown) === 'Text')
    .map(n => textOf(n));
}

export function hasText(root: Root, text: string): boolean {
  return texts(root).includes(text);
}

export const LOADING_TEXT = 'モデル情報を読み込んでいます…';

export function errorText(code: string): string {
  return `モデル情報を取得できませんでした（${code}）`;
}

export async function renderApp(): Promise<Root> {
  let root!: Root;
  await ReactTestRenderer.act(async () => {
    root = ReactTestRenderer.create(<App />);
  });
  return root;
}

export async function rerenderApp(root: Root): Promise<void> {
  await ReactTestRenderer.act(async () => {
    root.update(<App />);
  });
}

export async function unmountApp(root: Root): Promise<void> {
  await ReactTestRenderer.act(async () => {
    root.unmount();
  });
}

export async function flush(fn: () => void): Promise<void> {
  await ReactTestRenderer.act(async () => {
    fn();
  });
}

/** A promise settled from outside. */
export function deferred<T>() {
  let resolve!: (v: T) => void;
  let reject!: (e: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}
