import { StyleSheet, Text, View } from 'react-native';
import type { CameraPermission } from '../hooks/useCameraPermission';
import { MSG } from '../messages';
import { Button } from './Button';
import { colors, space } from './theme';

type Props = {
  permission: Exclude<CameraPermission, 'granted'>;
  onRequest: () => void;
  onOpenSettings: () => void;
};

/** SCR-02 without the CAMERA permission: the reason (MSG-022) and the way to grant it. */
export function CameraPermissionPrompt({ permission, onRequest, onOpenSettings }: Props) {
  if (permission === 'checking') {
    return null;
  }
  const blocked = permission === 'blocked';
  return (
    <View style={styles.prompt} testID="camera-permission">
      <Text style={styles.text}>{MSG.MSG_022}</Text>
      <Button
        title={blocked ? '設定を開く' : 'カメラを許可する'}
        onPress={blocked ? onOpenSettings : onRequest}
        testID={blocked ? 'camera-open-settings' : 'camera-request'}
      />
    </View>
  );
}

const styles = StyleSheet.create({
  prompt: { gap: space.m, alignSelf: 'stretch' },
  text: { fontSize: 15, color: colors.text, textAlign: 'center' },
});
