import type { StringKey } from './en';

export type Dictionary = Record<StringKey, string>;

// Vietnamese is not part of the admin entry chunk: it lives in its own
// dynamically imported module (locales/vi.ts) and is cached once loaded.
let viDictionary: Dictionary | null = null;
let viLoad: Promise<Dictionary> | null = null;

export function getLoadedViDictionary(): Dictionary | null {
  return viDictionary;
}

export function loadViDictionary(): Promise<Dictionary> {
  if (viDictionary) return Promise.resolve(viDictionary);
  if (!viLoad) {
    viLoad = import('./vi')
      .then((module) => {
        const dictionary = module.default;
        viDictionary = dictionary;
        return dictionary;
      })
      .catch((error: unknown) => {
        // Drop the rejected promise so a later switch can retry the fetch.
        viLoad = null;
        throw error;
      });
  }
  return viLoad;
}

// Clears the in-memory Vietnamese chunk cache between unit tests.
export function resetViDictionaryCacheForTest(): void {
  viDictionary = null;
  viLoad = null;
}
