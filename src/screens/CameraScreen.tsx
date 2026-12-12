/**
 * SCR-02 カメラ画面: placeholder until the camera-capture feature (SnapCameraView, CameraX).
 */
import { StyleSheet, Text, View } from 'react-native';
import { colors, space } from '../components/theme';

export function CameraScreen() {
  return (
    <View style={styles.container} testID="camera-screen">
      <Text style={styles.title}>カメラは準備中です</Text>
      <Text style={styles.text}>
        撮影した写真を対象フォルダに保存する機能は、次のバージョンで追加します。
      </Text>
    </View>
  );
}

const styles = StyleSheet.create({
  container: {
    flex: 1,
    alignItems: 'center',
    justifyContent: 'center',
    padding: space.xl,
    gap: space.s,
    backgroundColor: colors.background,
  },
  title: { fontSize: 17, fontWeight: '600', color: colors.text },
  text: { fontSize: 14, color: colors.muted, textAlign: 'center' },
});
