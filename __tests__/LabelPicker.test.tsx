/** LabelPicker. Spec: docs/tests/unit/label-picker.md (UT-LP-001..018) */
import { act, fireEvent, render, screen } from '@testing-library/react-native';
import React from 'react';
import { StyleSheet } from 'react-native';
import * as SafeArea from 'react-native-safe-area-context';
import { LabelPicker } from '../src/components/LabelPicker';
import { space } from '../src/components/theme';
import { hasJapanese, inLanguage } from '../src/test/i18nContext';

const LABELS = ['person', 'bicycle', 'car', 'dog', 'cat'];
const onDone = jest.fn();
const onCancel = jest.fn();

type Props = { visible?: boolean; labels?: string[]; selected?: string[] };
const picker = ({ visible = true, labels = LABELS, selected = [] }: Props = {}) => (
  <LabelPicker visible={visible} labels={labels} selected={selected} onDone={onDone} onCancel={onCancel} />
);
const show = async (props: Props = {}) => {
  await render(picker(props));
};
const rerender = async (props: Props) => {
  await screen.rerender(picker(props));
};

const press = (label: string) => fireEvent.press(screen.getByTestId(`label-option-${label}`));
const filter = (text: string) => fireEvent.changeText(screen.getByTestId('label-filter'), text);
const rows = () => screen.queryAllByTestId(/^label-option-/).map(e => e.props.testID as string);
const rowNames = () => rows().map(id => id.replace('label-option-', ''));
const checked = (label: string) => screen.getByTestId(`label-option-${label}`).props.accessibilityState?.checked;
const count = () => screen.getByTestId('label-count');

beforeEach(() => {
  jest.clearAllMocks();
});

afterEach(() => {
  jest.restoreAllMocks();
});

describe('LabelPicker 表示', () => {
  it('UT-LP-001 閉じているときは何も表示しない', async () => {
    await show({ visible: false });
    for (const id of ['label-filter', 'label-done', 'label-option-dog']) {
      expect(screen.queryByTestId(id)).toBeNull();
    }
  });

  it('UT-LP-002 開くと、タイトル・絞り込み欄・全ラベル・件数・ボタンを表示する', async () => {
    await show();
    expect(screen.getByText('自動撮影する対象')).toBeOnTheScreen();
    expect(screen.getByTestId('label-filter')).toBeOnTheScreen();
    expect(screen.getByPlaceholderText('絞り込み（例: dog）')).toBeOnTheScreen();
    expect(rowNames()).toEqual(LABELS);
    expect(count()).toHaveTextContent('0 件選択');
    expect(screen.getByText('キャンセル')).toBeOnTheScreen();
    expect(screen.getByText('決定')).toBeOnTheScreen();
  });

  it('UT-LP-003 保存済みの選択が最初からチェックされ、件数に反映される', async () => {
    await show({ selected: ['dog', 'cat'] });
    expect(checked('dog')).toBe(true);
    expect(checked('cat')).toBe(true);
    for (const l of ['person', 'bicycle', 'car']) {
      expect(checked(l)).toBe(false);
    }
    expect(count()).toHaveTextContent('2 件選択');
    for (const l of LABELS) {
      expect(screen.getByTestId(`label-option-${l}`).props.accessibilityRole).toBe('checkbox');
    }
  });
});

describe('LabelPicker 選択', () => {
  it('UT-LP-004 行を押すとチェックのオン・オフが切り替わり、件数が変わる', async () => {
    await show();
    await press('cat');
    expect(checked('cat')).toBe(true);
    expect(count()).toHaveTextContent('1 件選択');
    await press('cat');
    expect(checked('cat')).toBe(false);
    expect(count()).toHaveTextContent('0 件選択');
  });

  it('UT-LP-004 同じ act の中で 2 回続けて押すと、オン → オフでオフのまま', async () => {
    await show();
    await act(async () => {
      await press('dog');
      await press('dog');
    });
    expect(checked('dog')).toBe(false);
    expect(count()).toHaveTextContent('0 件選択');
  });

  it('UT-LP-005 「決定」は選んだラベルをモデルの順で onDone に渡す', async () => {
    await show();
    await press('cat');
    await press('person');
    await press('dog');
    await fireEvent.press(screen.getByTestId('label-done'));
    expect(onDone).toHaveBeenCalledTimes(1);
    expect(onDone).toHaveBeenCalledWith(['person', 'dog', 'cat']);
    expect(onCancel).not.toHaveBeenCalled();
  });

  it('UT-LP-006 何も選ばずに「決定」すると空の配列を渡す', async () => {
    await show({ selected: ['dog'] });
    await press('dog');
    await fireEvent.press(screen.getByTestId('label-done'));
    expect(onDone).toHaveBeenCalledTimes(1);
    expect(onDone).toHaveBeenCalledWith([]);
  });

  it('UT-LP-007 「キャンセル」は何も渡さず onCancel を呼ぶ', async () => {
    await show({ selected: ['dog'] });
    await press('cat');
    await fireEvent.press(screen.getByTestId('label-cancel'));
    expect(onCancel).toHaveBeenCalledTimes(1);
    expect(onDone).not.toHaveBeenCalled();
  });

  it('UT-LP-008 Android の戻る操作（onRequestClose）は「キャンセル」と同じ', async () => {
    await show();
    await act(async () => {
      screen.getByTestId('label-picker').props.onRequestClose();
    });
    expect(onCancel).toHaveBeenCalledTimes(1);
    expect(onDone).not.toHaveBeenCalled();
  });
});

describe('LabelPicker 絞り込み', () => {
  it('UT-LP-009 絞り込みは大文字小文字を区別しない部分一致', async () => {
    await show({ labels: ['person', 'bicycle', 'car', 'dog', 'cat', 'Bird'] });
    await filter('CA');
    expect(rowNames()).toEqual(['car', 'cat']);
    await filter('ir');
    expect(rowNames()).toEqual(['Bird']);
    await filter('dog');
    expect(rowNames()).toEqual(['dog']);
  });

  it('UT-LP-010 絞り込みの前後の空白は無視し、空・空白だけなら全件を表示する', async () => {
    await show();
    await filter('  dog ');
    expect(rowNames()).toEqual(['dog']);
    await filter('   ');
    expect(rowNames()).toEqual(LABELS);
    await filter('');
    expect(rowNames()).toEqual(LABELS);
  });

  it('UT-LP-011 一致するラベルがなければ一覧は空になる', async () => {
    await show({ selected: ['dog'] });
    await filter('zzz');
    expect(rows()).toHaveLength(0);
    expect(count()).toHaveTextContent('1 件選択');
    expect(screen.getByTestId('label-done')).toBeOnTheScreen();
  });

  it('UT-LP-012 絞り込みで隠れたラベルの選択も、件数と「決定」に残る', async () => {
    await show({ selected: ['dog'] });
    await filter('cat');
    await press('cat');
    expect(count()).toHaveTextContent('2 件選択');
    await fireEvent.press(screen.getByTestId('label-done'));
    expect(onDone).toHaveBeenCalledWith(['dog', 'cat']);
  });

  it('UT-LP-013 日本語など、マルチバイトのラベルを絞り込み・選択できる', async () => {
    await show({ labels: ['猫', '犬', 'Bird'] });
    await filter('犬');
    expect(rowNames()).toEqual(['犬']);
    await press('犬');
    await fireEvent.press(screen.getByTestId('label-done'));
    expect(onDone).toHaveBeenCalledWith(['犬']);
  });
});

describe('LabelPicker 開閉と初期化', () => {
  it('UT-LP-014 開き直すと、保存済みの選択から始め、絞り込みを消す', async () => {
    await show({ selected: ['dog'] });
    await press('cat');
    await filter('ca');
    await rerender({ visible: false, selected: ['dog'] });
    await rerender({ visible: true, selected: ['dog'] });
    expect(checked('dog')).toBe(true);
    expect(checked('cat')).toBe(false);
    expect(count()).toHaveTextContent('1 件選択');
    expect(screen.getByTestId('label-filter').props.value).toBe('');
    expect(rowNames()).toEqual(LABELS);
  });

  it('UT-LP-015 A 開いている間に保存値（selected）が変わっても、選択と絞り込みを消さない', async () => {
    await show({ selected: ['dog'] });
    await press('cat');
    await filter('c');
    for (const selected of [['dog'], ['person']]) {
      await rerender({ selected });
      expect(checked('cat')).toBe(true);
      expect(count()).toHaveTextContent('2 件選択');
      expect(screen.getByTestId('label-filter').props.value).toBe('c');
    }
    await fireEvent.press(screen.getByTestId('label-done'));
    expect(onDone).toHaveBeenCalledWith(['dog', 'cat']);
  });

  it('UT-LP-015 B 閉じている間に変わった値は、次に開いたときに反映される', async () => {
    await show({ selected: ['dog'] });
    await rerender({ visible: false, selected: ['dog'] });
    await rerender({ visible: false, selected: ['person'] });
    await rerender({ visible: true, selected: ['person'] });
    expect(checked('person')).toBe(true);
    expect(checked('dog')).toBe(false);
    expect(count()).toHaveTextContent('1 件選択');
  });

  it('UT-LP-016 上下の余白はシステムバーの領域を空ける', async () => {
    jest.spyOn(SafeArea, 'useSafeAreaInsets').mockReturnValue({ top: 24, bottom: 16, left: 0, right: 0 });
    await show();
    const screens = screen.container.queryAll(el => {
      const s = StyleSheet.flatten(el.props.style) as { paddingTop?: number; paddingBottom?: number } | undefined;
      return s?.paddingTop === 24 + space.l && s?.paddingBottom === 16 + space.l;
    });
    expect(screens.length).toBeGreaterThan(0);
  });
});

describe('LabelPicker 防御的ケース', () => {
  it('UT-LP-017 保存済みの選択に、一覧にないラベルがあっても落ちない', async () => {
    await show({ selected: ['giraffe', 'dog'] });
    expect(count()).toHaveTextContent('2 件選択');
    await fireEvent.press(screen.getByTestId('label-done'));
    expect(onDone).toHaveBeenCalledWith(['dog']);
  });

  it('UT-LP-018 ラベル一覧が空（未読み込み）でも落ちず、「決定」は空の配列を渡す', async () => {
    await show({ labels: [], selected: ['dog'] });
    expect(rows()).toHaveLength(0);
    await fireEvent.press(screen.getByTestId('label-done'));
    expect(onDone).toHaveBeenCalledWith([]);
  });
});

describe('LabelPicker (UI language, O-06)', () => {
  const englishPicker = () =>
    inLanguage('en', picker({ labels: ['person', 'cat', 'dog'], selected: ['cat'] }));

  it('UT-LP-019 英語の文脈で、タイトル・絞り込み・件数・ボタンが英語で、動作は変わらない', async () => {
    await render(englishPicker());
    expect(screen.getByText('What to auto-capture')).toBeOnTheScreen();
    expect(screen.getByPlaceholderText('Filter (e.g. dog)')).toBeOnTheScreen();
    expect(count()).toHaveTextContent('1 selected');
    expect(screen.getByText('Cancel')).toBeOnTheScreen();
    expect(screen.getByText('Done')).toBeOnTheScreen();
    expect(rowNames()).toEqual(['person', 'cat', 'dog']);

    await press('dog');
    expect(count()).toHaveTextContent('2 selected');
    expect(hasJapanese(JSON.stringify(screen.toJSON()))).toBe(false);

    await fireEvent.press(screen.getByTestId('label-done'));
    expect(onDone).toHaveBeenCalledTimes(1);
    expect(onDone).toHaveBeenCalledWith(['cat', 'dog']);
    expect(onCancel).not.toHaveBeenCalled();
  });

  it('UT-LP-019 英語の文脈で「Cancel」は onCancel だけを呼ぶ', async () => {
    await render(englishPicker());
    await fireEvent.press(screen.getByTestId('label-cancel'));
    expect(onCancel).toHaveBeenCalledTimes(1);
    expect(onDone).not.toHaveBeenCalled();
  });
});
