/**
 * Settings state (detailed-design 7-3): reloaded every time the screen gains focus, so a
 * change made on the settings tab shows on the home tab.
 */
import { useFocusEffect } from '@react-navigation/native';
import { useCallback, useRef, useState } from 'react';
import { snapSort } from '../native/snapSort';
import type { ConnectionResult, FolderInfo, SaveResult, Settings, SettingsInput } from '../types';

/** Everything a batch needs is set. Folder permission is checked natively when the run starts. */
export function isSettingsComplete(s: Settings | null): boolean {
  return (
    s != null &&
    s.targetFolderUri != null &&
    s.awsRegion != null &&
    s.bucket != null &&
    s.basePrefix != null &&
    s.identityPoolId != null
  );
}

export function useSettings() {
  const [settings, setSettings] = useState<Settings | null>(null);
  const [loadError, setLoadError] = useState<unknown>(null);
  const mounted = useRef(true);

  const reload = useCallback(async () => {
    try {
      const s = await snapSort.getSettings();
      if (mounted.current) {
        setSettings(s);
        setLoadError(null);
      }
      return s;
    } catch (e) {
      if (mounted.current) {
        setLoadError(e);
      }
      return null;
    }
  }, []);

  useFocusEffect(
    useCallback(() => {
      mounted.current = true;
      reload();
      return () => {
        mounted.current = false;
      };
    }, [reload]),
  );

  const save = useCallback(
    async (input: SettingsInput): Promise<SaveResult> => {
      const result = await snapSort.saveSettings(input);
      if (result.ok) {
        await reload();
      }
      return result;
    },
    [reload],
  );

  const pickFolder = useCallback(async (): Promise<FolderInfo | null> => {
    const folder = await snapSort.pickTargetFolder();
    if (folder) {
      await reload();
    }
    return folder;
  }, [reload]);

  const testConnection = useCallback(
    (): Promise<ConnectionResult> => snapSort.testConnection(),
    [],
  );

  return {
    settings,
    loadError,
    isComplete: isSettingsComplete(settings),
    reload,
    save,
    pickFolder,
    testConnection,
  };
}
