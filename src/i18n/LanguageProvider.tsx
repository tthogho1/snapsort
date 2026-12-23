/**
 * Provides the UI language to every screen (O-06). Loads the saved setting once at start; until
 * then nothing is drawn, so the app never flashes in the wrong language. Changing the setting
 * switches every screen at once and is saved on the device.
 */
import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { snapSort } from '../native/snapSort';
import {
  MESSAGES,
  resolveLanguage,
  runtimeLanguage,
  toLanguage,
  toSetting,
  type Language,
  type LanguageSetting,
} from './index';
import { I18nContext, type I18n } from './useI18n';

export function LanguageProvider({ children }: { children: ReactNode }) {
  const [loaded, setLoaded] = useState(false);
  const [setting, setSetting] = useState<LanguageSetting>('auto');
  const [deviceLanguage, setDeviceLanguage] = useState<Language>('en');
  // Saves run one after another, so the device ends with the last choice made.
  const queue = useRef<Promise<unknown>>(Promise.resolve());
  // Number of the latest choice: only a failed save of the latest choice reverts the screen, so an
  // older failure never undoes a newer choice.
  const seq = useRef(0);
  // The last setting saved on the device: what a failed save goes back to.
  const saved = useRef<LanguageSetting>('auto');

  useEffect(() => {
    let alive = true;
    (async () => {
      try {
        const s = await snapSort.getLanguageSettings();
        if (alive) {
          saved.current = toSetting(s.language);
          setSetting(saved.current);
          setDeviceLanguage(toLanguage(s.deviceLanguage));
        }
      } catch {
        if (alive) {
          setDeviceLanguage(runtimeLanguage());
        }
      } finally {
        if (alive) {
          setLoaded(true);
        }
      }
    })();
    return () => {
      alive = false;
    };
  }, []);

  const setLanguage = useCallback(async (next: LanguageSetting): Promise<boolean> => {
    const mine = ++seq.current;
    setSetting(next);
    const run = queue.current.then(() => snapSort.saveLanguage(next));
    queue.current = run.catch(() => undefined);
    try {
      await run;
      saved.current = next;
      return true;
    } catch {
      if (mine !== seq.current) {
        // A newer choice replaced this one: its own save decides what is shown and reported.
        return true;
      }
      setSetting(saved.current);
      return false;
    }
  }, []);

  const value = useMemo<I18n>(() => {
    const lang = resolveLanguage(setting, deviceLanguage);
    return { lang, t: MESSAGES[lang], setting, deviceLanguage, setLanguage };
  }, [setting, deviceLanguage, setLanguage]);

  return loaded ? <I18nContext.Provider value={value}>{children}</I18nContext.Provider> : null;
}
