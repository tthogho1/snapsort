/** CameraPermissionPrompt. Spec: docs/tests/unit/camera-permission-prompt.md (UT-CPP-001..004). */
import { fireEvent, render, screen } from '@testing-library/react-native';
import React from 'react';
import { CameraPermissionPrompt } from '../src/components/CameraPermissionPrompt';
import { hasJapanese, inLanguage } from '../src/test/i18nContext';

const MSG_022 = 'カメラを使用できません。設定でカメラの権限を許可してください';
const onRequest = jest.fn();
const onOpenSettings = jest.fn();

beforeEach(() => {
  jest.clearAllMocks();
});

const prompt = (permission: 'checking' | 'denied' | 'blocked') => (
  <CameraPermissionPrompt permission={permission} onRequest={onRequest} onOpenSettings={onOpenSettings} />
);

describe('CameraPermissionPrompt', () => {
  it('UT-CPP-001 checking では何も表示しない', async () => {
    await render(prompt('checking'));
    expect(screen.toJSON()).toBeNull();
    for (const id of ['camera-permission', 'camera-request', 'camera-open-settings']) {
      expect(screen.queryByTestId(id)).toBeNull();
    }
  });

  it('UT-CPP-002 denied では説明と「カメラを許可する」ボタンを表示する', async () => {
    await render(prompt('denied'));
    expect(screen.getByText(MSG_022)).toBeOnTheScreen();
    expect(screen.getAllByRole('button')).toHaveLength(1);
    expect(screen.getByTestId('camera-request')).toHaveTextContent('カメラを許可する');
    expect(screen.queryByTestId('camera-open-settings')).toBeNull();
    await fireEvent.press(screen.getByTestId('camera-request'));
    expect(onRequest).toHaveBeenCalledTimes(1);
    expect(onOpenSettings).not.toHaveBeenCalled();
  });

  it('UT-CPP-003 blocked では説明と「設定を開く」ボタンを表示する', async () => {
    await render(prompt('blocked'));
    expect(screen.getByText(MSG_022)).toBeOnTheScreen();
    expect(screen.getAllByRole('button')).toHaveLength(1);
    expect(screen.getByTestId('camera-open-settings')).toHaveTextContent('設定を開く');
    expect(screen.queryByTestId('camera-request')).toBeNull();
    await fireEvent.press(screen.getByTestId('camera-open-settings'));
    expect(onOpenSettings).toHaveBeenCalledTimes(1);
    expect(onRequest).not.toHaveBeenCalled();
  });

  it('UT-CPP-004 描画しただけでは操作のコールバックを呼ばない', async () => {
    await render(prompt('denied'));
    expect(screen.getByTestId('camera-request')).toBeOnTheScreen();
    expect(screen.queryByTestId('camera-open-settings')).toBeNull();
    await screen.rerender(prompt('blocked'));
    expect(screen.getByTestId('camera-open-settings')).toBeOnTheScreen();
    expect(screen.queryByTestId('camera-request')).toBeNull();
    await screen.rerender(prompt('denied'));
    expect(screen.getByTestId('camera-request')).toBeOnTheScreen();
    expect(screen.queryByTestId('camera-open-settings')).toBeNull();
    expect(onRequest).not.toHaveBeenCalled();
    expect(onOpenSettings).not.toHaveBeenCalled();
  });
});

describe('CameraPermissionPrompt (UI language, O-06)', () => {
  const EN_MSG_022 = 'The camera is not available. Allow camera access in Settings';
  const noJapanese = () => expect(hasJapanese(JSON.stringify(screen.toJSON()))).toBe(false);

  it('UT-CPP-005 A: denied は英語の説明と「Allow camera」', async () => {
    await render(inLanguage('en', prompt('denied')));
    expect(screen.getByText(EN_MSG_022)).toBeOnTheScreen();
    expect(screen.getByTestId('camera-request')).toHaveTextContent('Allow camera');
    noJapanese();
    await fireEvent.press(screen.getByTestId('camera-request'));
    expect(onRequest).toHaveBeenCalledTimes(1);
    expect(onOpenSettings).not.toHaveBeenCalled();
  });

  it('UT-CPP-005 B: blocked は英語の説明と「Open Settings」', async () => {
    await render(inLanguage('en', prompt('blocked')));
    expect(screen.getByText(EN_MSG_022)).toBeOnTheScreen();
    expect(screen.getByTestId('camera-open-settings')).toHaveTextContent('Open Settings');
    noJapanese();
    await fireEvent.press(screen.getByTestId('camera-open-settings'));
    expect(onOpenSettings).toHaveBeenCalledTimes(1);
    expect(onRequest).not.toHaveBeenCalled();
  });

  it('UT-CPP-005 C: checking は何も表示しない', async () => {
    await render(inLanguage('en', prompt('checking')));
    expect(screen.toJSON()).toBeNull();
  });
});
