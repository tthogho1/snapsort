/**
 * SCR-02 カメラ画面 (basic-design SCR-02, detailed-design 1-6, 7-2): back-camera preview and a
 * shutter button. Photos are saved to the target folder; the next batch classifies and sends them.
 * The camera runs only while this tab is focused and the app is in the foreground.
 *
 * Auto-capture (O-05): with the switch on, the native view watches the preview for the chosen
 * labels and takes one photo each time one of them appears.
 */
import { useIsFocused, useNavigation } from '@react-navigation/native';
import { useCallback, useEffect, useRef, useState } from 'react';
import { StyleSheet, Switch, Text, View } from 'react-native';
import { Button } from '../components/Button';
import { CameraPermissionPrompt } from '../components/CameraPermissionPrompt';
import { LabelPicker } from '../components/LabelPicker';
import { SetupBanner } from '../components/SetupBanner';
import { colors, space } from '../components/theme';
import { Toast } from '../components/Toast';
import { useAutoCapture } from '../hooks/useAutoCapture';
import { useCameraPermission } from '../hooks/useCameraPermission';
import { useForeground } from '../hooks/useForeground';
import { useSettings } from '../hooks/useSettings';
import { useToast } from '../hooks/useToast';
import { THRESHOLD_DEFAULT } from '../constants';
import { useI18n } from '../i18n/useI18n';
import type { Messages } from '../i18n';
import { errorMessage } from '../messages';
import SnapCameraView, {
  Commands,
  type AutoCaptureStatus,
  type CameraError,
  type CameraReadyChange,
  type CaptureResult,
} from '../specs/SnapCameraViewNativeComponent';
import type { AutoCaptureState } from '../types';

type CameraRef = React.ElementRef<typeof SnapCameraView>;

/**
 * The native view answers every takePhoto with one onCaptureResult. This only frees the button if
 * that answer never comes (a capture should finish within 2 s).
 */
export const SAVING_TIMEOUT_MS = 15000;

/** Status line under the auto-capture switch, by AutoCaptureStatus.state. */
function autoStatusText(t: Messages, state: AutoCaptureState, errorCode: string | null): string | null {
  switch (state) {
    case 'loading':
      return t.MSG_026;
    case 'watching':
      return t.MSG_024;
    case 'waiting':
      return t.MSG_025;
    case 'saving':
      return t.MSG_029;
    case 'error':
      return errorMessage(t, errorCode);
    default:
      return null;
  }
}

export function CameraScreen() {
  const navigation = useNavigation<{ navigate: (screen: 'Settings') => void }>();
  const focused = useIsFocused();
  const foreground = useForeground();
  const { permission, request, openSettings } = useCameraPermission();
  const { settings, loadError } = useSettings();
  const { toast, notify, hide } = useToast();
  const { t } = useI18n();
  const auto = useAutoCapture();
  const [pickerOpen, setPickerOpen] = useState(false);
  const [autoStatus, setAutoStatus] = useState<{ state: AutoCaptureState; errorCode: string | null }>({
    state: 'off',
    errorCode: null,
  });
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
  const hasLabels = auto.value.labels.length > 0;
  // Saved photos need a folder; without labels there is nothing to watch for.
  const autoOn = auto.value.enabled && hasLabels && folderSet && !loading;
  const autoText = autoOn ? autoStatusText(t, autoStatus.state, autoStatus.errorCode) : null;
  // An auto capture is saving: a press now could only fail (one capture at a time).
  const autoSaving = autoOn && autoStatus.state === 'saving';

  // Each start of the camera (tab shown again, app back in front) gets a fresh chance; a new
  // failure is reported again through onCameraError.
  useEffect(() => {
    if (active) {
      setCameraFailed(false);
    } else {
      setCameraReady(false);
    }
  }, [active]);

  // The native view sends 'off' when it stops watching, but not when it is dropped (tab left).
  useEffect(() => {
    if (!active || !autoOn) {
      setAutoStatus({ state: 'off', errorCode: null });
    }
  }, [active, autoOn]);

  useEffect(() => {
    if (!saving) {
      return;
    }
    const timer = setTimeout(() => setSaving(false), SAVING_TIMEOUT_MS);
    return () => clearTimeout(timer);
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
      const r = e.nativeEvent;
      const isAuto = r.trigger === 'auto';
      if (!isAuto) {
        // Only the shutter's own answer ends its saving state.
        setSaving(false);
      }
      if (r.ok && r.fileName) {
        notify(isAuto ? t.autoSavedPhoto(r.label ?? '', r.fileName) : t.savedPhoto(r.fileName));
      } else {
        notify(errorMessage(t, r.errorCode), 'error');
      }
    },
    [notify, t],
  );

  const onAutoCaptureStatus = useCallback((e: { nativeEvent: AutoCaptureStatus }) => {
    setAutoStatus({ state: e.nativeEvent.state as AutoCaptureState, errorCode: e.nativeEvent.errorCode });
  }, []);

  const onToggleAuto = useCallback(
    async (on: boolean) => {
      if (!(await auto.setEnabled(on))) {
        notify(t.MSG_028, 'error');
      }
    },
    [auto, notify, t],
  );

  const onPickLabels = useCallback(
    async (labels: string[]) => {
      setPickerOpen(false);
      if (!(await auto.setLabels(labels))) {
        notify(t.MSG_028, 'error');
      }
    },
    [auto, notify, t],
  );

  const onCameraError = useCallback(
    (e: { nativeEvent: CameraError }) => {
      setCameraFailed(true);
      setCameraReady(false);
      notify(errorMessage(t, e.nativeEvent.code), 'error');
    },
    [notify, t],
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
          autoCapture={autoOn}
          targetLabels={auto.value.labels}
          threshold={settings?.confidenceThreshold ?? THRESHOLD_DEFAULT}
          onAutoCaptureStatus={onAutoCaptureStatus}
          testID="camera-preview"
        />
        <Toast message={toast} onHide={hide} />
      </View>
      <View style={styles.controls}>
        {!loading && !folderSet ? (
          <SetupBanner
            message={t.MSG_002}
            actionLabel={t.common.openSettings}
            onAction={() => navigation.navigate('Settings')}
            testID="camera-folder-banner"
          />
        ) : null}
        <View style={styles.autoRow}>
          <Text style={styles.autoTitle}>{t.camera.autoCapture}</Text>
          <Switch
            value={autoOn}
            onValueChange={onToggleAuto}
            disabled={loading || !folderSet || !hasLabels || auto.modelLabels === null}
            testID="auto-capture-switch"
          />
          <View style={styles.autoSpacer} />
          <Button
            title={t.camera.pickTargets}
            variant="secondary"
            onPress={() => setPickerOpen(true)}
            disabled={auto.modelLabels === null}
            testID="auto-capture-pick"
          />
        </View>
        <Text style={styles.autoLabels} numberOfLines={2} testID="auto-capture-labels">
          {auto.loadError
            ? errorMessage(t, (auto.loadError as { code?: string }).code)
            : hasLabels
              ? t.camera.targets(auto.value.labels.join(', '))
              : t.MSG_027}
        </Text>
        {autoText ? (
          <Text
            style={[styles.autoStatus, autoStatus.state === 'error' && styles.autoStatusError]}
            testID="auto-capture-status">
            {autoText}
          </Text>
        ) : null}
        {cameraFailed ? (
          <Button title={t.camera.restart} variant="secondary" onPress={restartCamera} testID="camera-restart" />
        ) : null}
        <Button
          title={saving ? t.common.saving : t.camera.shoot}
          disabled={!active || !cameraReady || loading || !folderSet || saving || autoSaving || cameraFailed}
          onPress={onShutter}
          testID="shutter-button"
        />
      </View>
      <LabelPicker
        visible={pickerOpen}
        labels={auto.modelLabels ?? []}
        selected={auto.value.labels}
        onDone={onPickLabels}
        onCancel={() => setPickerOpen(false)}
      />
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.background },
  centered: { alignItems: 'center', justifyContent: 'center', padding: space.xl },
  previewArea: { flex: 1 },
  preview: { flex: 1, backgroundColor: '#000' },
  controls: { padding: space.m, gap: space.s },
  autoRow: { flexDirection: 'row', alignItems: 'center', gap: space.s },
  autoTitle: { fontSize: 16, color: colors.text },
  autoSpacer: { flex: 1 },
  autoLabels: { color: colors.muted },
  autoStatus: { color: colors.success },
  autoStatusError: { color: colors.error },
});
