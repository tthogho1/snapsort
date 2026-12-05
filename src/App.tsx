/**
 * Temporary screen for the classification-core feature: shows the bundled model's info
 * obtained through the SnapSort TurboModule. Replaced by the tab navigation later
 * (docs/specs/basic-design.md 2-1).
 */
import { useEffect, useState } from 'react';
import { StatusBar, StyleSheet, Text, View } from 'react-native';
import { SafeAreaProvider, SafeAreaView } from 'react-native-safe-area-context';
import NativeSnapSort, { type ModelInfo } from './specs/NativeSnapSort';

type State =
  | { kind: 'loading' }
  | { kind: 'ready'; info: ModelInfo }
  | { kind: 'error'; code: string };

function App() {
  const [state, setState] = useState<State>({ kind: 'loading' });

  useEffect(() => {
    let active = true;
    NativeSnapSort.getModelInfo()
      .then(info => active && setState({ kind: 'ready', info }))
      .catch((e: { code?: string }) =>
        active && setState({ kind: 'error', code: e?.code || 'E_UNEXPECTED' }),
      );
    return () => {
      active = false;
    };
  }, []);

  return (
    <SafeAreaProvider>
      <StatusBar barStyle="dark-content" />
      <SafeAreaView style={styles.container}>
        <Text style={styles.title}>snapsort</Text>
        {state.kind === 'loading' && <Text>モデル情報を読み込んでいます…</Text>}
        {state.kind === 'ready' && (
          <View testID="model-info">
            <Text>モデル: {state.info.name}@{state.info.version}</Text>
            <Text>クラス数: {state.info.numClasses}</Text>
            <Text>入力サイズ: {state.info.inputSize}</Text>
          </View>
        )}
        {state.kind === 'error' && (
          <Text testID="model-error">モデル情報を取得できませんでした（{state.code}）</Text>
        )}
      </SafeAreaView>
    </SafeAreaProvider>
  );
}

const styles = StyleSheet.create({
  container: { flex: 1, padding: 24, gap: 8 },
  title: { fontSize: 24, fontWeight: '600', marginBottom: 16 },
});

export default App;
