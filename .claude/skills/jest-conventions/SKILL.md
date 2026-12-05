---
name: jest-conventions
description: 実行手段=jest のテスト実装プロファイル（配置・命名・トレーサビリティ・ネイティブモジュール/コンポーネントのモック方針・描画テスト・実行コマンド/レポート・Tの症状カタログ・診断方法）。test-to-code が jest（React Native の TypeScript＝画面・フック・コンポーネントのテスト）でコードを書くとき、test-runner が jest で診断するときに必ず参照する。Jest（preset `react-native`）+ React Native Testing Library を前提とし、端末・エミュレータは使わない。
---

# 実装プロファイル：jest（Jest + React Native Testing Library）

実行手段=jest のときの**ツール固有の作法**をまとめる。ループ・分類スキーム（T/I/E）・「assert を緩めない」「ID対応」などツール非依存の原則は [[test-loop]] / test-to-code / test-runner 側が持つ。本書はそれらを **jest で具体化**する。

## ディレクトリ・配置
- テストは対象の隣の `__tests__/` に置く: `src/**/__tests__/<対象>.test.ts`（関数・フック）/ `<対象>.test.tsx`（コンポーネント・画面）
- 共通の設定: `jest.setup.ts`（`@testing-library/react-native/extend-expect` の読み込み、ネイティブモジュールの既定モック）
- テスト用の補助（描画ヘルパー・モック工場）: `src/test/`
- 前提: `jest` / `@testing-library/react-native` / `react-test-renderer`（React と同一バージョン）を devDependencies に追加済み、`jest.config.js` が `preset: 'react-native'`・`setupFilesAfterEnv: ['./jest.setup.ts']` であること（未導入なら E）
- レポートの出力先: `reports/jest/junit.xml`（`jest-junit`）

## 命名・トレーサビリティ
- テスト名は「ケースID テスト内容」（例: `it('UT-OVERLAY-001 正規化座標を表示サイズに換算して配置する', ...)`）
- `describe` で対象（関数・コンポーネント・画面）単位にグルーピング
- **先頭のケースIDが仕様書との紐づけキー**。JUnit の `<testcase name>` で突合できるよう、`jest-junit` の `titleTemplate` は `{title}` にする

## モック・決定性方針（フレーキー禁止）
- **TurboModule** → Codegen 仕様をモックする: `jest.mock('../specs/NativeDetector', () => ({ __esModule: true, default: { init: jest.fn(), detectImage: jest.fn(), release: jest.fn() } }))`。Promise を手動で解決したいときは、テスト内で `let resolve!: () => void; init.mockReturnValue(new Promise(r => (resolve = r)))` とする
- **Fabric ネイティブコンポーネント** → `jest.mock('../specs/CameraPreviewNativeComponent', () => { const { View } = require('react-native'); return { __esModule: true, default: (props: any) => <View testID="camera-preview" {...props} /> }; })`。props は `screen.getByTestId('camera-preview').props` で検査し、`onDetections` は `fireEvent(el, 'detections', { nativeEvent: {...} })` で発火する
- **権限** → `jest.spyOn(PermissionsAndroid, 'request').mockResolvedValue(PermissionsAndroid.RESULTS.GRANTED)`。`Platform.OS` は jest の既定が `ios` のため、Android 前提のコードは `jest.replaceProperty(Platform, 'OS', 'android')` で固定する
- **設定画面への遷移** → `jest.spyOn(Linking, 'openSettings').mockResolvedValue()`
- 時刻 → `jest.useFakeTimers()`（使ったら `jest.useRealTimers()` で戻す）
- 各テスト後に `jest.clearAllMocks()` / `jest.restoreAllMocks()`（`jest.config.js` の `restoreMocks: true` でも可）
- **単体は対象の責務に閉じ依存をモックする**。実 Kotlin・実モデルでの推論は `junit` / `android-instrumented`、実アプリでの画面連携は `maestro` で確認する

## 描画テストの書き方
- 描画は `render`、要素の取得は `screen.getByRole` / `getByText` / `getByLabelText` を優先し、識別できない要素だけ `getByTestId` を使う
- ユーザー操作は `userEvent.setup()`（v12.4 以降）か `fireEvent.press` を使う
- 非同期の表示は `findBy*` / `waitFor` で待つ（固定時間の待機は禁止）。Promise の解決で state が変わる場合は `await act(async () => resolve())` で包む
- アサーションは RNTL のマッチャー（`toBeOnTheScreen`、`toHaveTextContent`、`toHaveStyle`、`toHaveProp` など）を使う

## 実行コマンド・レポート（結果の正本）
- 実行はプロジェクトルートで `npx jest`（`package.json` の `"test": "jest"` 経由で `npm test` でも可）
- 単一: `npx jest -t "UT-OVERLAY-001"`
- JUnit: `npx jest --ci --reporters=default --reporters=jest-junit`（`JEST_JUNIT_OUTPUT_DIR=reports/jest`）
- 結果は仕様書に書き戻さず、JUnit を正本とする

## 雛形
```tsx
import React from 'react';
import { act, render, screen } from '@testing-library/react-native';
import { Platform, PermissionsAndroid } from 'react-native';
import App from '../../App';
import NativeDetector from '../../specs/NativeDetector';

jest.mock('../../specs/NativeDetector', () => ({
  __esModule: true,
  default: { init: jest.fn(), detectImage: jest.fn(), release: jest.fn() },
}));
jest.mock('../../specs/CameraPreviewNativeComponent', () => {
  const { View } = require('react-native');
  return { __esModule: true, default: (props: any) => <View testID="camera-preview" {...props} /> };
});

describe('App', () => {
  beforeEach(() => {
    jest.replaceProperty(Platform, 'OS', 'android');
    jest.spyOn(PermissionsAndroid, 'request').mockResolvedValue(PermissionsAndroid.RESULTS.GRANTED);
  });
  afterEach(() => jest.restoreAllMocks());

  it('IT-SCREEN-001 初期化完了まではカメラを起動しない', async () => {
    let resolve!: () => void;
    jest.mocked(NativeDetector.init).mockReturnValue(new Promise<void>(r => (resolve = r)));

    render(<App initialTab="camera" />);
    expect(await screen.findByTestId('camera-preview')).toHaveProp('active', false);
    expect(screen.getByText('モデルを読み込んでいます…')).toBeOnTheScreen();

    await act(async () => resolve());
    expect(screen.getByTestId('camera-preview')).toHaveProp('active', true);
    expect(NativeDetector.init).toHaveBeenCalledTimes(1);
  });
});
```

## test-runner 向け：Tの症状カタログと診断方法
失敗時、**出力のアサーション差分・スタックトレース・収集エラーを読んで**分類する（端末・実画面の確認は不要）。

| 症状 | 分類 | 例 |
|---|---|---|
| ネイティブモジュール・コンポーネントをモックしていない | **T** | `TurboModuleRegistry.getEnforcing(...): 'Detector' could not be found`、`Invariant Violation: requireNativeComponent` → `jest.mock` を追加 |
| Platform が ios のまま | **T** | Android 分岐（権限要求）が実行されない → `jest.replaceProperty(Platform, 'OS', 'android')` |
| 非同期の更新を待たずに検査している | **T** | `act(...)` 警告、`getBy*` が見つからない → `findBy*` / `waitFor` / `await act(async ...)` にする |
| モックの後始末漏れで、別テストの結果に依存する | **T** | 単独では通るが一括実行で落ちる → `restoreAllMocks` / `clearAllMocks` |
| 取得方法が実際の要素と合わない | **T** | role・テキストの推測違い → 対象コンポーネントの JSX を読んで合わせる |
| 仕様書の期待値と実装の挙動が食い違う | **I** | 仕様は権限拒否時に MSG-003 を期待するが、実装は何も表示しない |
| 変換・収集エラー、依存の欠落 | **E** | `SyntaxError: Cannot use import statement outside a module`（`transformIgnorePatterns` 不足）、`react-test-renderer` のバージョン不一致、`jest-junit` 未導入 |

T の直し方（test-to-code 向け）：**期待値（expect）は変えず、テスト側の前提（モック・待ち方・取得方法）を直す**。
