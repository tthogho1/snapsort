/**
 * Auto-capture choices for the camera screen (O-05): whether it is on, which labels trigger it,
 * and the model's label list to choose from. Loaded when the screen gains focus; every change is
 * saved at once (natively, which drops labels the model does not have).
 */
import { useFocusEffect } from '@react-navigation/native';
import { useCallback, useRef, useState } from 'react';
import { snapSort } from '../native/snapSort';
import type { AutoCaptureSettings } from '../types';

const OFF: AutoCaptureSettings = { enabled: false, labels: [] };

export function useAutoCapture() {
  const [value, setShown] = useState<AutoCaptureSettings>(OFF);
  // What is shown, as of the last change: setEnabled and setLabels build on it, so two calls with
  // no render between them do not save over each other.
  const latest = useRef<AutoCaptureSettings>(OFF);
  const setValue = useCallback((next: AutoCaptureSettings) => {
    latest.current = next;
    setShown(next);
  }, []);
  const [modelLabels, setModelLabels] = useState<string[] | null>(null);
  const [loadError, setLoadError] = useState<unknown>(null);
  // The value the device last saved: a failed save goes back to it.
  const saved = useRef<AutoCaptureSettings>(OFF);
  // Only the newest save may write its answer back (quick taps on the switch).
  const saveSeq = useRef(0);
  // Saves run one after another, so the device ends up with the last one made (the native calls
  // run on a thread pool and could otherwise finish in any order).
  const queue = useRef<Promise<unknown>>(Promise.resolve());
  const mounted = useRef(true);

  useFocusEffect(
    useCallback(() => {
      mounted.current = true;
      // A change made while this loads is newer than what it reads.
      const seqAtStart = saveSeq.current;
      (async () => {
        try {
          const [labels, current] = await Promise.all([
            snapSort.getModelLabels(),
            snapSort.getAutoCaptureSettings(),
          ]);
          if (mounted.current) {
            setModelLabels(labels);
            setLoadError(null);
            if (saveSeq.current === seqAtStart) {
              saved.current = current;
              setValue(current);
            }
          }
        } catch (e) {
          if (mounted.current) {
            setLoadError(e);
          }
        }
      })();
      return () => {
        mounted.current = false;
      };
    }, [setValue]),
  );

  /** Shows `next` at once and saves it; resolves false (and goes back) if saving failed. */
  const save = useCallback(async (next: AutoCaptureSettings): Promise<boolean> => {
    const seq = ++saveSeq.current;
    setValue(next);
    const run = queue.current.then(() => snapSort.saveAutoCaptureSettings(next));
    queue.current = run.catch(() => undefined);
    try {
      const result = await run;
      // Saves finish in the order they were made, so each success is what the device now holds:
      // a later save that fails goes back to it.
      saved.current = result;
      if (seq === saveSeq.current) {
        setValue(result);
      }
      return true;
    } catch {
      if (seq === saveSeq.current) {
        setValue(saved.current);
      }
      return false;
    }
  }, [setValue]);

  const setEnabled = useCallback(
    (enabled: boolean) => save({ ...latest.current, enabled }),
    [save],
  );

  /** With no labels left, auto-capture is switched off too: it would have nothing to watch for. */
  const setLabels = useCallback(
    (labels: string[]) => save({ enabled: labels.length > 0 && latest.current.enabled, labels }),
    [save],
  );

  return { value, modelLabels, loadError, setEnabled, setLabels };
}
