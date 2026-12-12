/**
 * SCR-02 カメラ画面 (basic-design SCR-02, detailed-design 1-6, 7-2): back-camera preview and a
 * shutter button. Photos are saved to the target folder; the next batch classifies and sends them.
 * The camera runs only while this tab is focused and the app is in the foreground.
 */
import { useIsFocused, useNavigation } from '@react-navigation/native';
import { useCallback, useEffect, useRef, useState } from 'react';
import { StyleSheet, View } from 'react-native';
import { Button } from '../components/Button';
import { CameraPermissionPrompt } from '../components/CameraPermissionPrompt';
import { SetupBanner } from '../components/SetupBanner';
import { colors, space } from '../components/theme';
import { Toast } from '../components/Toast';
import { useCameraPermission } from '../hooks/useCameraPermission';
import { useForeground } from '../hooks/useForeground';
import { useSettings } from '../hooks/useSettings';
import { useToast } from '../hooks/useToast';
import { MSG, savedPhotoMessage, errorMessage } from '../messages';
import SnapCameraView, {
  Commands,
  type CameraError,
  type CameraReadyChange,
  type CaptureResult,
} from '../specs/SnapCameraViewNativeComponent';

type CameraRef = React.ElementRef<typeof SnapCameraView>;

/**
 * The native view answers every takePhoto with one onCaptureResult. This only frees the button if
 * that answer never comes (a capture should finish within 2 s).
 */
export const SAVING_TIMEOUT_MS = 15000;

export function CameraScreen() {
  const navigation = useNavigation<{ navigate: (screen: 'Settings') => void }>();
  const focused = useIsFocused();
  const foreground = useForeground();
  const { permission, request, openSettings } = useCameraPermission();
  const { settings, loadError } = useSettings();
  const { toast, notify, hide } = useToast();
  const camera = useRef<CameraRef>(null);
  const [saving, setSaving] = useState(false);
  const [cameraFailed, setCameraFailed] = useState(false);
  // True only while the native camera is open (onCameraReadyChange): the shutter waits for it.
  const [cameraReady, setCameraReady] = useState(false);
  // Changing the key mounts a new native view, which starts the camera again.
  const [cameraKey, setCameraKey] = useState(0);

  const active = permission === 'granted' && focused && foreground;
  const loading = settings === null && loadError === null;
  const folderSet = !!settings?.targetFolderUri;

  // Each start of the camera (tab shown again, app back in front) gets a fresh chance; a new
  // failure is reported again through onCameraError.
  useEffect(() => {
    if (active) {
      setCameraFailed(false);
    } else {
      setCameraReady(false);
    }
  }, [active]);

  useEffect(() => {
    if (!saving) {
      return;
    }
    const t = setTimeout(() => setSaving(false), SAVING_TIMEOUT_MS);
    return () => clearTimeout(t);
  }, [saving]);

  const onShutter = useCallback(() => {
    if (!camera.current || saving) {
      return;
    }
    setSaving(true);
    Commands.takePhoto(camera.current);
  }, [saving]);

  const onCaptureResult = useCallback(
    (e: { nativeEvent: CaptureResult }) => {
      setSaving(false);
      const r = e.nativeEvent;
      if (r.ok && r.fileName) {
        notify(savedPhotoMessage(r.fileName));
      } else {
        notify(errorMessage(r.errorCode), 'error');
      }
    },
    [notify],
  );

  const onCameraError = useCallback(
    (e: { nativeEvent: CameraError }) => {
      setCameraFailed(true);
      setCameraReady(false);
      notify(errorMessage(e.nativeEvent.code), 'error');
    },
    [notify],
  );

  const onCameraReadyChange = useCallback((e: { nativeEvent: CameraReadyChange }) => {
    const ready = e.nativeEvent.ready;
    setCameraReady(ready);
    if (ready) {
      // The camera came back by itself after a failure.
      setCameraFailed(false);
    }
  }, []);

  const restartCamera = useCallback(() => {
    setCameraFailed(false);
    setCameraReady(false);
    setCameraKey(k => k + 1);
  }, []);

  if (permission !== 'granted') {
    return (
      <View style={[styles.screen, styles.centered]} testID="camera-screen">
        <CameraPermissionPrompt
          permission={permission}
          // request() handles its own failures (it settles as 'denied').
          onRequest={() => {
            request();
          }}
          onOpenSettings={openSettings}
        />
      </View>
    );
  }

  return (
    <View style={styles.screen} testID="camera-screen">
      {/* The toast floats over the preview, not the controls: it must never cover the shutter. */}
      <View style={styles.previewArea}>
        <SnapCameraView
          key={cameraKey}
          ref={camera}
          style={styles.preview}
          active={active}
          onCaptureResult={onCaptureResult}
          onCameraError={onCameraError}
          onCameraReadyChange={onCameraReadyChange}
          testID="camera-preview"
        />
        <Toast message={toast} onHide={hide} />
      </View>
      <View style={styles.controls}>
        {!loading && !folderSet ? (
          <SetupBanner
            message={MSG.MSG_002}
            actionLabel="設定を開く"
            onAction={() => navigation.navigate('Settings')}
            testID="camera-folder-banner"
          />
        ) : null}
        {cameraFailed ? (
          <Button title="カメラを再起動" variant="secondary" onPress={restartCamera} testID="camera-restart" />
        ) : null}
        <Button
          title={saving ? '保存しています…' : '撮影'}
          disabled={!active || !cameraReady || loading || !folderSet || saving || cameraFailed}
          onPress={onShutter}
          testID="shutter-button"
        />
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.background },
  centered: { alignItems: 'center', justifyContent: 'center', padding: space.xl },
  previewArea: { flex: 1 },
  preview: { flex: 1, backgroundColor: '#000' },
  controls: { padding: space.m, gap: space.s },
});
