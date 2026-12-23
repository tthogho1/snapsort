/** ThresholdSlider / snapThreshold. Spec: docs/tests/unit/threshold-slider.md */
import { fireEvent, render, screen } from '@testing-library/react-native';
import React from 'react';
import { ThresholdSlider, snapThreshold } from '../src/components/ThresholdSlider';
import { hasJapanese, inLanguage } from '../src/test/i18nContext';

// The native slider is replaced by a plain host view that receives the same props.
jest.mock('@react-native-community/slider', () => {
  const { View } = require('react-native');
  const { createElement } = require('react');
  return { __esModule: true, default: (props: object) => createElement(View, props) };
});

const slider = () => screen.getByTestId('threshold-slider');
const drag = (v: number) => fireEvent(slider(), 'valueChange', v);

describe('snapThreshold', () => {
  it.each([
    [0.1, 0.1],
    [0.12, 0.1],
    [0.13, 0.15],
    [0.5, 0.5],
    [0.52, 0.5],
    [0.53, 0.55],
    [0.94, 0.95],
    [0.95, 0.95],
  ])('UT-SLD-001 snapThreshold(%d) ≈ %d', (input, expected) => {
    expect(snapThreshold(input)).toBeCloseTo(expected, 10);
  });

  it.each([
    [0, 0],
    [0.02, 0],
    [0.98, 1.0],
    [1.0, 1.0],
    [-0.2, -0.2],
  ])('UT-SLD-002 範囲外 %d もクランプしない（≈ %d）', (input, expected) => {
    expect(() => snapThreshold(input)).not.toThrow();
    expect(snapThreshold(input)).toBeCloseTo(expected, 10);
  });
});

describe('ThresholdSlider', () => {
  it('UT-SLD-003 全 18 段階で onChange には 2 桁の正確な値が渡る', async () => {
    const onChange = jest.fn();
    await render(<ThresholdSlider value={0.5} onChange={onChange} />);
    const expected = [
      0.1, 0.15, 0.2, 0.25, 0.3, 0.35, 0.4, 0.45, 0.5, 0.55, 0.6, 0.65, 0.7, 0.75, 0.8, 0.85, 0.9, 0.95,
    ];
    for (let n = 0; n < 18; n++) {
      await drag(0.1 + 0.05 * n);
      expect(onChange).toHaveBeenCalledTimes(n + 1);
      const arg = onChange.mock.calls[n][0];
      expect(arg).toBe(expected[n]);
      expect((String(arg).split('.')[1] ?? '').length).toBeLessThanOrEqual(2);
    }
  });

  it.each([
    [0.524, 0.5],
    [0.526, 0.55],
    [0.499, 0.5],
    [0.501, 0.5],
    [0.374, 0.35],
    [0.376, 0.4],
  ])('UT-SLD-004 ドラッグ中の %d は %d にして渡す', async (input, expected) => {
    const onChange = jest.fn();
    await render(<ThresholdSlider value={0.5} onChange={onChange} />);
    await drag(input);
    expect(onChange).toHaveBeenCalledTimes(1);
    expect(onChange).toHaveBeenCalledWith(expected);
    expect(onChange.mock.calls[0][0]).toBe(expected);
  });

  it.each([
    [0.5, '0.50'],
    [0.1, '0.10'],
    [0.95, '0.95'],
    [0.55, '0.55'],
    [0.1 + 0.05 * 3, '0.25'],
  ])('UT-SLD-005 value=%d は %s と表示する', async (value, text) => {
    await render(<ThresholdSlider value={value} onChange={jest.fn()} />);
    expect(screen.getByTestId('threshold-value')).toHaveTextContent(text);
  });

  it('UT-SLD-006 スライダーに範囲・刻み・現在値・ラベルを渡す', async () => {
    await render(<ThresholdSlider value={0.5} onChange={jest.fn()} />);
    expect(slider()).toHaveProp('minimumValue', 0.1);
    expect(slider()).toHaveProp('maximumValue', 0.95);
    expect(slider()).toHaveProp('step', 0.05);
    expect(slider()).toHaveProp('value', 0.5);
    expect(slider()).toHaveProp('accessibilityLabel', '信頼度しきい値');
    expect(slider()).toHaveProp('disabled', false);
  });

  it.each([
    ['true', true, true],
    ['false', false, false],
    ['指定なし', undefined, false],
  ])('UT-SLD-007 disabled=%s のとき slider.disabled は %s', async (_label, disabled, expected) => {
    await render(<ThresholdSlider value={0.5} onChange={jest.fn()} disabled={disabled} />);
    expect(slider()).toHaveProp('disabled', expected);
  });

  it('UT-SLD-008 error があれば表示する', async () => {
    const message = '0.10〜0.95 の範囲で指定してください';
    await render(<ThresholdSlider value={0.5} onChange={jest.fn()} error={message} />);
    expect(screen.getByTestId('threshold-error')).toHaveTextContent(message);
  });

  it.each([
    ['空文字', ''],
    ['null', null],
    ['指定なし', undefined],
  ])('UT-SLD-008 error が %s なら表示しない', async (_label, error) => {
    await render(<ThresholdSlider value={0.5} onChange={jest.fn()} error={error} />);
    expect(screen.queryByTestId('threshold-error')).toBeNull();
  });

  it('UT-SLD-009 ラベルと説明文を表示する', async () => {
    await render(<ThresholdSlider value={0.5} onChange={jest.fn()} />);
    expect(screen.getByText('信頼度しきい値')).toBeOnTheScreen();
    expect(
      screen.getByText('この値より信頼度が低い検出だけのときは unknown に分類します'),
    ).toBeOnTheScreen();
  });

  it('UT-SLD-010 描画しただけでは onChange を呼ばない', async () => {
    const onChange = jest.fn();
    const { rerender } = await render(<ThresholdSlider value={0.5} onChange={onChange} />);
    await rerender(<ThresholdSlider value={0.7} onChange={onChange} />);
    expect(onChange).toHaveBeenCalledTimes(0);
    expect(screen.getByTestId('threshold-value')).toHaveTextContent('0.70');
  });
});

describe('ThresholdSlider (UI language, O-06)', () => {
  it('UT-SLD-011 英語の文脈で、ラベル・説明・アクセシビリティラベルが英語で、数値と動作は変わらない', async () => {
    const onChange = jest.fn();
    await render(inLanguage('en', <ThresholdSlider value={0.55} onChange={onChange} />));
    expect(screen.getByText('Confidence threshold')).toBeOnTheScreen();
    expect(slider()).toHaveProp('accessibilityLabel', 'Confidence threshold');
    expect(
      screen.getByText('Photos whose detections are all below this confidence are classified as unknown'),
    ).toBeOnTheScreen();
    expect(screen.getByTestId('threshold-value')).toHaveTextContent('0.55');

    await drag(0.6);
    expect(onChange).toHaveBeenCalledTimes(1);
    expect(onChange).toHaveBeenCalledWith(0.6);
    expect(hasJapanese(JSON.stringify(screen.toJSON()))).toBe(false);
  });
});
