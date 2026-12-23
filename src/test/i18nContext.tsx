/**
 * Test helper: shows a component in a given UI language without LanguageProvider (no native module).
 * Components rendered with no wrapper at all are Japanese (the useI18n fallback).
 */
import type { ReactNode } from 'react';
import { en, ja } from '../i18n';
import { I18nContext, type I18n } from '../i18n/useI18n';

export const i18nValue = (lang: 'ja' | 'en'): I18n => ({
  lang,
  t: lang === 'ja' ? ja : en,
  setting: lang,
  deviceLanguage: lang,
  setLanguage: async () => true,
});

const VALUES = { ja: i18nValue('ja'), en: i18nValue('en') };

export const inLanguage = (lang: 'ja' | 'en', node: ReactNode) => (
  <I18nContext.Provider value={VALUES[lang]}>{node}</I18nContext.Provider>
);

/** True when the text contains Japanese characters (punctuation, kana, CJK ideographs, full-width forms). */
export const hasJapanese = (text: string) =>
  /[\u3000-\u303F\u3040-\u309F\u30A0-\u30FF\u4E00-\u9FFF\uFF00-\uFFEF]/.test(text);
