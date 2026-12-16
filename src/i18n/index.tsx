import React, { createContext, useCallback, useContext, useEffect, useMemo } from 'react';
import { NativeModules, Platform } from 'react-native';
import en from './locales/en.json';
import tr from './locales/tr.json';

export type SupportedLocale = 'en' | 'tr';
export type LanguageMode = 'system' | SupportedLocale;

export type TranslationDict = Record<string, string>;

const DICTS: Record<SupportedLocale, TranslationDict> = {
  en: en as TranslationDict,
  tr: tr as TranslationDict,
};

export function detectSystemLocale(): SupportedLocale {
  try {
    let raw = '';
    if (Platform.OS === 'android') {
      raw =
        NativeModules?.I18nManager?.localeIdentifier ||
        (typeof Intl !== 'undefined'
          ? Intl.DateTimeFormat().resolvedOptions().locale
          : '') ||
        '';
    } else if (typeof Intl !== 'undefined') {
      raw = Intl.DateTimeFormat().resolvedOptions().locale || '';
    }
    const lower = String(raw).toLowerCase();
    if (lower.startsWith('tr')) return 'tr';
  } catch {}
  return 'en';
}

export function resolveLocale(mode: LanguageMode): SupportedLocale {
  if (mode === 'en' || mode === 'tr') return mode;
  return detectSystemLocale();
}

export function translate(
  locale: SupportedLocale,
  key: string,
  params?: Record<string, string | number>,
): string {
  const dict = DICTS[locale] || DICTS.en;
  const template = Object.prototype.hasOwnProperty.call(dict, key)
    ? dict[key]
    : Object.prototype.hasOwnProperty.call(DICTS.en, key)
      ? DICTS.en[key]
      : key;
  if (!params) return template;
  // Single-pass substitution prevents earlier param values containing "{other}" from re-interpolating
  return template.replace(/\{([^{}]+)\}/g, (match, k) =>
    Object.prototype.hasOwnProperty.call(params, k) ? String(params[k]) : match,
  );
}

export interface I18nContextValue {
  locale: SupportedLocale;
  languageMode: LanguageMode;
  setLanguageMode: (mode: LanguageMode) => void;
  t: (key: string, params?: Record<string, string | number>) => string;
}

const I18nContext = createContext<I18nContextValue>({
  locale: 'en',
  languageMode: 'system',
  setLanguageMode: () => {},
  t: (key, params) => translate('en', key, params),
});

export const I18nProvider: React.FC<{
  languageMode: LanguageMode;
  onChangeLanguageMode: (mode: LanguageMode) => void;
  children: React.ReactNode;
}> = ({ languageMode, onChangeLanguageMode, children }) => {
  const locale = useMemo(() => resolveLocale(languageMode), [languageMode]);

  useEffect(() => {
    try {
      NativeModules?.XHermesModule?.setAppLanguage?.(languageMode);
    } catch {}
  }, [languageMode]);

  const t = useCallback(
    (key: string, params?: Record<string, string | number>) => translate(locale, key, params),
    [locale],
  );

  const value = useMemo<I18nContextValue>(
    () => ({
      locale,
      languageMode,
      setLanguageMode: onChangeLanguageMode,
      t,
    }),
    [locale, languageMode, onChangeLanguageMode, t],
  );

  return <I18nContext.Provider value={value}>{children}</I18nContext.Provider>;
};

export function useI18n(): I18nContextValue {
  return useContext(I18nContext);
}
