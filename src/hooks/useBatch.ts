/**
 * Batch state (detailed-design 7-3): the latest run on mount, then live updates from
 * `onBatchProgress`. Start / cancel go to the native scheduler.
 */
import { useCallback, useEffect, useRef, useState } from 'react';
import { PermissionsAndroid, Platform } from 'react-native';
import { snapSort } from '../native/snapSort';
import type { BatchStatus } from '../types';

export function isRunActive(s: BatchStatus | null): boolean {
  return s != null && (s.state === 'QUEUED' || s.state === 'RUNNING');
}

/** Android 13+: asks for the notification permission; the batch runs whatever the answer. */
async function requestNotificationPermission(): Promise<void> {
  if (Platform.OS !== 'android' || (Platform.Version as number) < 33) {
    return;
  }
  try {
    await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.POST_NOTIFICATIONS);
  } catch {
    // A failed request only hides the progress notification.
  }
}

export function useBatch() {
  const [status, setStatus] = useState<BatchStatus | null>(null);
  const [loaded, setLoaded] = useState(false);
  /** Set once an event arrives, so a slower initial read cannot overwrite newer progress. */
  const gotEvent = useRef(false);

  useEffect(() => {
    let active = true;
    const unsubscribe = snapSort.onBatchProgress(s => {
      gotEvent.current = true;
      if (active) {
        setStatus(s);
        setLoaded(true);
      }
    });
    snapSort
      .getBatchStatus()
      .then(s => {
        if (active && !gotEvent.current) {
          setStatus(s);
        }
      })
      .catch(() => {
        // No status to show; the start button stays usable.
      })
      .finally(() => active && setLoaded(true));
    return () => {
      active = false;
      unsubscribe();
    };
  }, []);

  const start = useCallback(async () => {
    await requestNotificationPermission();
    await snapSort.startBatch();
    const s = await snapSort.getBatchStatus();
    setStatus(prev => (prev && s && prev.runId === s.runId && prev.processed > s.processed ? prev : s));
  }, []);

  const cancel = useCallback(() => snapSort.cancelBatch(), []);

  return { status, loaded, isRunning: isRunActive(status), start, cancel };
}
