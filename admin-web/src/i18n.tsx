import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from 'react';
import { setTimeLang } from './lib/locale';
import { safeStorageGet, safeStorageSet } from './lib/storage';
import { en, type StringKey } from './locales/en';
import {
  getLoadedViDictionary,
  loadViDictionary,
  type Dictionary,
} from './locales/loader';

export type { StringKey } from './locales/en';

export type Lang = 'en' | 'vi';

// English ships inline in the entry chunk as the default and fallback locale.
// Vietnamese lives in its own chunk (locales/vi.ts) and is imported on demand
// so first paint does not download and parse a second dictionary.
const EN_DICTIONARY = en as unknown as Dictionary;

// Server category enums are stable machine values; rendering them raw reads
// like developer jargon, especially in Vietnamese. Unknown future values fall
// back to the raw enum at the call site rather than being mislabeled.
export const ALERT_CATEGORY_KEYS: Partial<Record<string, StringKey>> = {
  SELF_HARM: 'category.selfHarm',
  THREAT_VIOLENCE: 'category.threatViolence',
  SCAM_PHISHING: 'category.scamPhishing',
  CREDENTIAL_SHARING: 'category.credentialSharing',
  ID_NUMBER: 'category.idNumber',
  MINOR_SOLICITATION: 'category.minorSolicitation',
  DOXXING: 'category.doxxing',
  CUSTOM: 'category.custom',
};

export const ROLE_KEYS: Partial<Record<string, StringKey>> = {
  USER: 'role.USER',
  MODERATOR: 'role.MODERATOR',
  ADMIN: 'role.ADMIN',
  AUDITOR: 'role.AUDITOR',
  SUPPORT: 'role.SUPPORT',
};

export const SEVERITY_KEYS: Partial<Record<string, StringKey>> = {
  LOW: 'severity.LOW',
  MEDIUM: 'severity.MEDIUM',
  HIGH: 'severity.HIGH',
  CRITICAL: 'severity.CRITICAL',
};

export const RULE_TYPE_KEYS: Partial<Record<string, StringKey>> = {
  KEYWORD: 'ruleType.KEYWORD',
  REGEX: 'ruleType.REGEX',
  CARD: 'ruleType.CARD',
};

export const FEED_REASON_KEYS: Partial<Record<string, StringKey>> = {
  SPAM: 'feedReason.SPAM',
  HARASSMENT: 'feedReason.HARASSMENT',
  HATE: 'feedReason.HATE',
  HATE_SPEECH: 'feedReason.HATE_SPEECH',
  SCAM: 'feedReason.SCAM',
  VIOLENCE: 'feedReason.VIOLENCE',
  SEXUAL: 'feedReason.SEXUAL',
  NUDITY: 'feedReason.NUDITY',
  SELF_HARM: 'feedReason.SELF_HARM',
  MISINFORMATION: 'feedReason.MISINFORMATION',
  OTHER: 'feedReason.OTHER',
};

export function labelFromMap(
  map: Partial<Record<string, StringKey>>,
  raw: string,
  t: (key: StringKey) => string,
): string {
  const key = map[raw];
  return key ? t(key) : raw;
}

type I18nContextValue = {
  lang: Lang;
  setLang: (lang: Lang) => void;
  t: (key: StringKey, vars?: Record<string, string | number>) => string;
  pendingLang: Lang | null;
  errorLang: Lang | null;
};

const LangContext = createContext<I18nContextValue>({
  lang: 'en',
  setLang: () => {},
  t: (key) => key,
  pendingLang: null,
  errorLang: null,
});

// Explicit choice (admin.lang) wins; otherwise follow the browser's primary
// language. Auto-detected values are not persisted — only setLang writes
// localStorage.
function initialLang(stored: string | null): Lang {
  if (stored === 'vi' || stored === 'en') return stored;
  const primary =
    (navigator.languages && navigator.languages[0]) || navigator.language || '';
  return primary.toLowerCase().startsWith('vi') ? 'vi' : 'en';
}

type I18nState = {
  lang: Lang;
  dictionary: Dictionary;
  ready: boolean;
  pendingLang: Lang | null;
  errorLang: Lang | null;
};

export function I18nProvider({ children }: { children: ReactNode }) {
  const initialPreferenceRef = useRef<Lang | null>(null);
  const requestRef = useRef(0);
  const [state, setState] = useState<I18nState>(() => {
    const preferred = initialLang(safeStorageGet('local', 'admin.lang'));
    initialPreferenceRef.current = preferred;
    if (preferred === 'vi') {
      const cached = getLoadedViDictionary();
      if (cached) {
        setTimeLang('vi');
        return {
          lang: 'vi',
          dictionary: cached,
          ready: true,
          pendingLang: null,
          errorLang: null,
        };
      }
      // Hold the first render until the Vietnamese chunk resolves so a stored
      // or browser-selected Vietnamese locale never flashes English first.
      return {
        lang: 'en',
        dictionary: EN_DICTIONARY,
        ready: false,
        pendingLang: 'vi',
        errorLang: null,
      };
    }
    setTimeLang('en');
    return {
      lang: 'en',
      dictionary: EN_DICTIONARY,
      ready: true,
      pendingLang: null,
      errorLang: null,
    };
  });

  // Load an auto-detected Vietnamese preference (not persisted until chosen).
  useEffect(() => {
    if (state.ready || initialPreferenceRef.current !== 'vi') return;
    let cancelled = false;
    const token = ++requestRef.current;
    loadViDictionary()
      .then((dictionary) => {
        if (cancelled || requestRef.current !== token) return;
        setTimeLang('vi');
        setState({
          lang: 'vi',
          dictionary,
          ready: true,
          pendingLang: null,
          errorLang: null,
        });
      })
      .catch(() => {
        if (cancelled || requestRef.current !== token) return;
        setTimeLang('en');
        setState({
          lang: 'en',
          dictionary: EN_DICTIONARY,
          ready: true,
          pendingLang: null,
          errorLang: 'vi',
        });
      });
    return () => {
      cancelled = true;
    };
  }, [state.ready]);

  // Keep <html lang> in sync so assistive tech reads the right language,
  // and keep pure formatters (fmtTime) on the same display locale.
  useEffect(() => {
    if (!state.ready) return;
    document.documentElement.lang = state.lang;
    setTimeLang(state.lang);
  }, [state.ready, state.lang]);

  const setLang = useCallback((next: Lang) => {
    if (next === 'en') {
      requestRef.current += 1;
      safeStorageSet('local', 'admin.lang', 'en');
      setTimeLang('en');
      setState({
        lang: 'en',
        dictionary: EN_DICTIONARY,
        ready: true,
        pendingLang: null,
        errorLang: null,
      });
      return;
    }
    const loaded = getLoadedViDictionary();
    if (loaded) {
      requestRef.current += 1;
      safeStorageSet('local', 'admin.lang', 'vi');
      setTimeLang('vi');
      setState({
        lang: 'vi',
        dictionary: loaded,
        ready: true,
        pendingLang: null,
        errorLang: null,
      });
      return;
    }
    // Keep the current locale rendered while the Vietnamese chunk loads. The
    // saved preference changes only once the dictionary is actually available,
    // so a failed fetch leaves the previous preference and locale intact.
    const token = ++requestRef.current;
    setState((current) => (
      current.ready
        ? { ...current, pendingLang: 'vi', errorLang: null }
        : current
    ));
    loadViDictionary()
      .then((dictionary) => {
        if (requestRef.current !== token) return;
        safeStorageSet('local', 'admin.lang', 'vi');
        setTimeLang('vi');
        setState({
          lang: 'vi',
          dictionary,
          ready: true,
          pendingLang: null,
          errorLang: null,
        });
      })
      .catch(() => {
        if (requestRef.current !== token) return;
        setState((current) => ({
          ...current,
          pendingLang: null,
          errorLang: 'vi',
        }));
      });
  }, []);

  const t = useCallback(
    (key: StringKey, vars?: Record<string, string | number>) => {
      let out: string = state.dictionary[key] ?? key;
      for (const [name, val] of Object.entries(vars ?? {})) {
        out = out.replaceAll(`{${name}}`, () => String(val));
      }
      return out;
    },
    [state.dictionary],
  );

  const value = useMemo(
    () => ({
      lang: state.lang,
      setLang,
      t,
      pendingLang: state.pendingLang,
      errorLang: state.errorLang,
    }),
    [state.lang, state.pendingLang, state.errorLang, setLang, t],
  );

  if (!state.ready) {
    return (
      <div className="admin-boot" role="status" aria-live="polite">
        {EN_DICTIONARY['common.loading']}
      </div>
    );
  }
  return <LangContext.Provider value={value}>{children}</LangContext.Provider>;
}

export function useI18n() {
  return useContext(LangContext);
}
