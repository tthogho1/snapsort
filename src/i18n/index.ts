/**
 * UI language (O-06): the two message tables and how the shown language is chosen.
 */
import { en } from './en';
import { ja, type Messages } from './ja';

export type { Messages };
export { en, ja };

/** A language the UI can be shown in. */
export type Language = 'ja' | 'en';
/** The saved setting: 'auto' follows the app's Android locale. */
export type LanguageSetting = 'auto' | Language;

export const LANGUAGE_SETTINGS: readonly LanguageSetting[] = ['auto', 'ja', 'en'];

export const MESSAGES: Record<Language, Messages> = { ja, en };

/** Each language's name in that language: the picker shows them the same in every UI language. */
export const LANGUAGE_NAMES: Record<Language, string> = { ja: '日本語', en: 'English' };

/**
 * Only Japanese and English exist: anything that is not Japanese is shown in English.
 * Same rule as `AppLanguage.of` on the native side: keep the two in step.
 */
export function toLanguage(value: string | null | undefined): Language {
  return value === 'ja' || value?.startsWith('ja-') ? 'ja' : 'en';
}

export function toSetting(value: string | null | undefined): LanguageSetting {
  return value === 'ja' || value === 'en' ? value : 'auto';
}

export function resolveLanguage(setting: LanguageSetting, device: Language): Language {
  return setting === 'auto' ? device : setting;
}

/** The JS runtime's locale: a fallback used only when the native call fails. */
export function runtimeLanguage(): Language {
  try {
    return toLanguage(Intl.DateTimeFormat().resolvedOptions().locale);
  } catch {
    return 'en';
  }
}
