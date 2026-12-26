import type { StringKey } from './en';

export type Dictionary = Record<StringKey, string>;
export type LazyLang = 'vi' | 'ja' | 'ko' | 'zh' | 'es';

// Non-English dictionaries are NOT part of the admin entry chunk: each lives
// in its own dynamically imported module (locales/<lang>.ts) and is cached once loaded.
const LOADERS: Record<LazyLang, () => Promise<{ default: Dictionary }>> = {
  vi: () => import('./vi'),
  ja: () => import('./ja'),
  ko: () => import('./ko'),
  zh: () => import('./zh'),
  es: () => import('./es'),
};

const cache: Partial<Record<LazyLang, Dictionary>> = {};
const inflight: Partial<Record<LazyLang, Promise<Dictionary>>> = {};

export function getLoadedDictionary(lang: LazyLang): Dictionary | null {
  return cache[lang] ?? null;
}

export function loadLocaleDictionary(lang: LazyLang): Promise<Dictionary> {
  const cached = cache[lang];
  if (cached) return Promise.resolve(cached);
  const existing = inflight[lang];
  if (existing) return existing;
  const promise = LOADERS[lang]()
    .then((module) => {
      const dictionary = module.default;
      cache[lang] = dictionary;
      return dictionary;
    })
    .catch((error: unknown) => {
      // Drop the rejected promise so a later switch can retry the fetch.
      delete inflight[lang];
      throw error;
    });
  inflight[lang] = promise;
  return promise;
}

export function getLoadedViDictionary(): Dictionary | null {
  return getLoadedDictionary('vi');
}

export function loadViDictionary(): Promise<Dictionary> {
  return loadLocaleDictionary('vi');
}

// Clears all in-memory lazy dictionary caches between unit tests.
export function resetViDictionaryCacheForTest(): void {
  for (const key of Object.keys(cache) as LazyLang[]) {
    delete cache[key];
  }
  for (const key of Object.keys(inflight) as LazyLang[]) {
    delete inflight[key];
  }
}

export const resetLocaleDictionaryCacheForTest = resetViDictionaryCacheForTest;
