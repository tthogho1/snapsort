/** ProgressPanel. Spec: docs/tests/unit/progress-panel.md */
import { fireEvent, render, screen } from '@testing-library/react-native';
import React from 'react';
import { ProgressPanel } from '../src/components/ProgressPanel';
import type { BatchStatus } from '../src/types';
import { hasJapanese, inLanguage } from '../src/test/i18nContext';
import { status } from '../src/test/mockSnapSort';

const renderPanel = (s: BatchStatus, cancelling = false, onCancel = jest.fn()) =>
  render(<ProgressPanel status={s} onCancel={onCancel} cancelling={cancelling} />);

/** The bar View is not `accessible`, so role queries miss it: find it in the host tree. */
const bar = () => {
  const found = screen.container.queryAll(el => el.props.accessibilityRole === 'progressbar');
  expect(found).toHaveLength(1);
  return found[0];
};

describe('ProgressPanel', () => {
  it('UT-PRG-001 実行中は件数付きの進捗文言と 3 つの件数を表示する', async () => {
    await renderPanel(status({ state: 'RUNNING', total: 10, processed: 3, uploaded: 2, failed: 1, unknown: 1 }));
    expect(screen.getByTestId('progress-panel')).toBeOnTheScreen();
    expect(screen.getByTestId('progress-text')).toHaveTextContent('写真を分類しています（3 / 10）');
    expect(screen.getByTestId('count-uploaded')).toHaveTextContent('2');
    expect(screen.getByTestId('count-unknown')).toHaveTextContent('1');
    expect(screen.getByTestId('count-failed')).toHaveTextContent('1');
    expect(screen.getByText('送信')).toBeOnTheScreen();
    expect(screen.getByText('うち unknown')).toBeOnTheScreen();
    expect(screen.getByText('失敗')).toBeOnTheScreen();
  });

  it.each([
    ['A', status({ state: 'QUEUED', total: 0 })],
    ['B', status({ state: 'QUEUED', total: 10, processed: 3 })],
  ])('UT-PRG-002 QUEUED (%s) は「開始しています…」', async (_label, s) => {
    await renderPanel(s);
    expect(screen.getByTestId('progress-text')).toHaveTextContent('開始しています…');
  });

  it.each([
    [0, 10, '0%'],
    [3, 10, '30%'],
    [10, 10, '100%'],
    [11, 10, '100%'],
    [0, 0, '0%'],
    [5, 0, '0%'],
  ])('UT-PRG-003 (processed=%d, total=%d) の塗り幅は %s', async (processed, total, width) => {
    await renderPanel(status({ total, processed }));
    expect(bar().props.accessibilityValue).toEqual({ min: 0, max: total, now: processed });
    expect(widthOfFill()).toBe(width);
  });

  it('UT-PRG-004 件数が 0 でも表示される', async () => {
    await renderPanel(status({ total: 10, uploaded: 0, unknown: 0, failed: 0, processed: 0 }));
    expect(screen.getByTestId('count-uploaded')).toHaveTextContent('0');
    expect(screen.getByTestId('count-unknown')).toHaveTextContent('0');
    expect(screen.getByTestId('count-failed')).toHaveTextContent('0');
    expect(screen.getByTestId('progress-text')).toHaveTextContent('写真を分類しています（0 / 10）');
  });

  it('UT-PRG-005 大きな件数をそのまま表示する', async () => {
    await renderPanel(status({ total: 12000, processed: 1234, uploaded: 1200, unknown: 30, failed: 34 }));
    expect(screen.getByTestId('progress-text')).toHaveTextContent('写真を分類しています（1234 / 12000）');
    expect(screen.getByTestId('count-uploaded')).toHaveTextContent('1200');
    expect(screen.getByTestId('count-unknown')).toHaveTextContent('30');
    expect(screen.getByTestId('count-failed')).toHaveTextContent('34');
  });

  it('UT-PRG-006 中断ボタンを押すと onCancel が 1 回呼ばれる', async () => {
    const onCancel = jest.fn();
    await renderPanel(status(), false, onCancel);
    const button = screen.getByTestId('cancel-button');
    expect(button).toHaveTextContent('中断');
    expect(button.props.accessibilityState.disabled).toBe(false);
    await fireEvent.press(button);
    expect(onCancel).toHaveBeenCalledTimes(1);
  });

  it('UT-PRG-007 中断中はボタンが無効になり、押しても onCancel を呼ばない', async () => {
    const onCancel = jest.fn();
    await renderPanel(status(), true, onCancel);
    const button = screen.getByTestId('cancel-button');
    expect(button).toHaveTextContent('中断しています…');
    expect(button.props.accessibilityState.disabled).toBe(true);
    await fireEvent.press(button);
    expect(onCancel).not.toHaveBeenCalled();
  });

  it('UT-PRG-008 status が更新されたら表示も更新される', async () => {
    const onCancel = jest.fn();
    const { rerender } = await renderPanel(status({ state: 'QUEUED', total: 0 }), false, onCancel);
    expect(screen.getByTestId('progress-text')).toHaveTextContent('開始しています…');
    expect(widthOfFill()).toBe('0%');
    expect(screen.getByTestId('cancel-button')).toHaveTextContent('中断');

    const next = status({ state: 'RUNNING', total: 5, processed: 2, uploaded: 2 });
    await rerender(<ProgressPanel status={next} onCancel={onCancel} cancelling={false} />);
    expect(screen.getByTestId('progress-text')).toHaveTextContent('写真を分類しています（2 / 5）');
    expect(widthOfFill()).toBe('40%');

    await rerender(<ProgressPanel status={next} onCancel={onCancel} cancelling />);
    expect(screen.getByTestId('cancel-button')).toHaveTextContent('中断しています…');
  });
});

describe('ProgressPanel (UI language, O-06)', () => {
  const RUNNING = status({ state: 'RUNNING', total: 10, processed: 3, uploaded: 2, failed: 1, unknown: 1 });
  const panel = (s: BatchStatus, cancelling = false) => (
    <ProgressPanel status={s} onCancel={jest.fn()} cancelling={cancelling} />
  );
  const noJapanese = () => expect(hasJapanese(JSON.stringify(screen.toJSON()))).toBe(false);

  it('UT-PRG-009 A: 実行中は英語の進捗文言・ラベル・中断ボタン・件数', async () => {
    await render(inLanguage('en', panel(RUNNING)));
    expect(screen.getByTestId('progress-text')).toHaveTextContent('Classifying photos (3 / 10)');
    expect(screen.getByText('Sent')).toBeOnTheScreen();
    expect(screen.getByText('Unknown')).toBeOnTheScreen();
    expect(screen.getByText('Failed')).toBeOnTheScreen();
    expect(screen.getByTestId('cancel-button')).toHaveTextContent('Stop');
    expect(screen.getByTestId('count-uploaded')).toHaveTextContent('2');
    expect(screen.getByTestId('count-unknown')).toHaveTextContent('1');
    expect(screen.getByTestId('count-failed')).toHaveTextContent('1');
    noJapanese();
  });

  it('UT-PRG-009 B: 中断中は「Stopping…」で無効', async () => {
    await render(inLanguage('en', panel(RUNNING, true)));
    const button = screen.getByTestId('cancel-button');
    expect(button).toHaveTextContent('Stopping…');
    expect(button.props.accessibilityState.disabled).toBe(true);
    noJapanese();
  });

  it('UT-PRG-009 C: QUEUED は「Starting…」', async () => {
    await render(inLanguage('en', panel(status({ state: 'QUEUED' }))));
    expect(screen.getByTestId('progress-text')).toHaveTextContent('Starting…');
    noJapanese();
  });

  it('UT-PRG-009 D: 文脈を ja から en に変えると、再マウントなしで英語になる', async () => {
    const { rerender } = await render(inLanguage('ja', panel(RUNNING)));
    expect(screen.getByTestId('progress-text')).toHaveTextContent('写真を分類しています（3 / 10）');

    await rerender(inLanguage('en', panel(RUNNING)));
    expect(screen.getByTestId('progress-text')).toHaveTextContent('Classifying photos (3 / 10)');
  });
});

function flattenStyle(style: unknown): Record<string, unknown> {
  if (Array.isArray(style)) {
    return Object.assign({}, ...style.map(flattenStyle));
  }
  return (style as Record<string, unknown>) ?? {};
}

function widthOfFill(): unknown {
  // The bar's only child is the fill <View>.
  const fill = bar().children.find(c => typeof c !== 'string');
  expect(fill).toBeDefined();
  return flattenStyle((fill as unknown as { props: { style: unknown } }).props.style).width;
}
