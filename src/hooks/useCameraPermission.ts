/**
 * CAMERA permission for SCR-02 (basic-design SCR-02, requirements 権限): checked when the camera
 * screen is shown and requested if missing. Checked again when the app returns to the foreground,
 * so a permission granted in the OS settings takes effect without restarting.
 */
import { useCallback, useEffect, useRef, useState } from 'react';
import { Linking, PermissionsAndroid } from 'react-native';
import { useForeground } from './useForeground';

/** `blocked`: refused with "don't ask again"; only the OS settings can grant it now. */
export type CameraPermission = 'checking' | 'granted' | 'denied' | 'blocked';

const CAMERA = PermissionsAndroid.PERMISSIONS.CAMERA;

export function useCameraPermission() {
  const [state, setState] = useState<CameraPermission>('checking');
  const foreground = useForeground();
  const asked = useRef(false);

  const request = useCallback(async () => {
    try {
      const result = await PermissionsAndroid.request(CAMERA);
      setState(
        result === PermissionsAndroid.RESULTS.GRANTED
          ? 'granted'
          : result === PermissionsAndroid.RESULTS.NEVER_ASK_AGAIN
          ? 'blocked'
          : 'denied',
      );
    } catch {
      // No Activity to show the system dialog on (e.g. the app is closing): treat as not granted.
      setState('denied');
    }
  }, []);

  // First time: check, and ask if missing. Later, on each return to the foreground: check only
  // (the user may have granted it in the OS settings), never re-ask on their behalf.
  useEffect(() => {
    if (!foreground) {
      return;
    }
    PermissionsAndroid.check(CAMERA)
      .then(granted => {
        if (granted) {
          setState('granted');
        } else if (!asked.current) {
          asked.current = true;
          return request();
        }
      })
      .catch(() => setState('denied'));
  }, [foreground, request]);

  const openSettings = useCallback(() => {
    // Nothing to recover if the OS settings screen cannot be opened; the prompt stays visible.
    Linking.openSettings().catch(() => {});
  }, []);

  return { permission: state, request, openSettings };
}
