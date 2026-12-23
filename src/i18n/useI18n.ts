/**
 * The UI language as seen by screens and components (O-06). Kept apart from LanguageProvider so
 * that using the text does not load the native module.
 */
import { createContext, useContext } from 'react';
import { ja, type Language, type LanguageSetting, type Messages } from './index';

export type I18n = {
  /** The language shown. */
  lang: Language;
  /** The text of [lang]. */
  t: Messages;
  /** The saved setting. */
  setting: LanguageSetting;
  /** What 'auto' resolves to. */
  deviceLanguage: Language;
  /**
   * Shows [next] at once and saves it; resolves false (and goes back) if saving failed. A failed
   * save that a newer choice has already replaced resolves true: only the latest choice is reported.
   */
  setLanguage: (next: LanguageSetting) => Promise<boolean>;
};

/**
 * Outside a provider (single-component tests) the UI is Japanese, the language the app was
 * written in; the app itself always has a provider.
 */
const fallback: I18n = {
  lang: 'ja',
  t: ja,
  setting: 'ja',
  deviceLanguage: 'ja',
  setLanguage: async () => false,
};

export const I18nContext = createContext<I18n>(fallback);

export function useI18n(): I18n {
  return useContext(I18nContext);
}
