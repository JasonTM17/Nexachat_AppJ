import { useCallback, useEffect, useRef, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { parseDateTimeLocal } from './datetime';

// Validated, shareable URL query state for queue pages. Every page declares
// its owned keys with a parser + default; defaults are never written to the
// URL so clean deep links stay canonical and invalid values fall back safely.

export const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export function isValidUuid(value: string | null | undefined): value is string {
  return typeof value === 'string' && UUID_RE.test(value);
}

export interface UrlParamSpec<T extends string = string> {
  fallback: T;
  parse?: (raw: string | null) => T;
}

export type UrlSpecs<S extends Record<string, UrlParamSpec<string>>> = S;
export type UrlStateOf<S extends Record<string, UrlParamSpec<string>>> = {
  [K in keyof S]: S[K] extends UrlParamSpec<infer V> ? V : string;
};

export function enumParam<T extends string>(values: readonly T[], fallback: T): UrlParamSpec<T> {
  const allowed = new Set<string>(values);
  return {
    fallback,
    parse: (raw) => (raw !== null && allowed.has(raw) ? (raw as T) : fallback),
  };
}

export function textParam(fallback = '', maxLength = 200): UrlParamSpec<string> {
  return {
    fallback,
    parse: (raw) => {
      if (raw === null) return fallback;
      const clipped = raw.slice(0, maxLength);
      return clipped === '' ? fallback : clipped;
    },
  };
}

export function uuidParam(fallback = ''): UrlParamSpec<string> {
  return {
    fallback,
    parse: (raw) => (raw && UUID_RE.test(raw) ? raw.toLowerCase() : fallback),
  };
}

export function pageParam(fallback = '0'): UrlParamSpec<string> {
  return {
    fallback,
    parse: (raw) => {
      if (raw === null || !/^\d{1,6}$/.test(raw)) return fallback;
      const value = Number(raw);
      return Number.isFinite(value) && value >= 0 ? String(value) : fallback;
    },
  };
}

export function dateTimeLocalParam(): UrlParamSpec<string> {
  return {
    fallback: '',
    parse: (raw) => {
      if (!raw) return '';
      // Shape-only checks let impossible calendar values (e.g. 2026-02-31)
      // through, which every queue then rejects as an invalid range forever.
      return parseDateTimeLocal(raw).invalid ? '' : raw;
    },
  };
}

/** Patch values accept any string; each spec's parser validates/normalizes. */
export type UrlPatch<T> = { [K in keyof T]?: T[K] | string };
export type UrlUpdate<T> = (
  patch: UrlPatch<T> | ((current: T) => UrlPatch<T>),
  options?: { replace?: boolean },
) => void;

export function parseUrlState<S extends Record<string, UrlParamSpec<string>>>(
  params: URLSearchParams,
  specs: S,
): UrlStateOf<S> {
  const out: Record<string, string> = {};
  for (const key of Object.keys(specs)) {
    const spec = specs[key] as UrlParamSpec<string>;
    const raw = params.get(key);
    out[key] = spec.parse ? spec.parse(raw) : raw ?? spec.fallback;
  }
  return out as UrlStateOf<S>;
}

/**
 * Apply a partial patch to the search params. Returns null when nothing
 * changed so callers never create no-op history entries.
 */
export function applyUrlPatch<S extends Record<string, UrlParamSpec<string>>>(
  current: URLSearchParams,
  specs: S,
  patch: Record<string, string | undefined>,
): URLSearchParams | null {
  const next = new URLSearchParams(current);
  let changed = false;
  for (const key of Object.keys(specs)) {
    if (!(key in patch)) continue;
    const spec = specs[key] as UrlParamSpec<string>;
    const rawValue = String(patch[key] ?? '');
    const normalized = spec.parse ? spec.parse(rawValue) : rawValue;
    const before = next.get(key);
    if (normalized === spec.fallback) next.delete(key);
    else next.set(key, normalized);
    if (next.get(key) !== before) changed = true;
  }
  return changed ? next : null;
}

/**
 * Two-way binding between validated URL query params and React state.
 * `update` merges a partial patch atomically (filters + page reset in one
 * navigation), preserves unrelated params, skips no-op writes, and defaults
 * to push history (pass `replace: true` for debounced text typing or
 * corrections).
 */
export function useUrlState<const S extends Record<string, UrlParamSpec<string>>>(
  specs: S,
): [UrlStateOf<S>, UrlUpdate<UrlStateOf<S>>] {
  const [searchParams, setSearchParams] = useSearchParams();
  const specsRef = useRef(specs);
  specsRef.current = specs;
  const setRef = useRef(setSearchParams);
  setRef.current = setSearchParams;

  // Keep an immediately-updated copy so two updates in the same tick build on
  // each other instead of clobbering the first navigation.
  const renderedParamsRef = useRef(searchParams);
  const pendingParamsRef = useRef(searchParams);
  if (renderedParamsRef.current !== searchParams) {
    renderedParamsRef.current = searchParams;
    pendingParamsRef.current = searchParams;
  }

  const state = parseUrlState(searchParams, specs);

  const update = useCallback<UrlUpdate<UrlStateOf<S>>>((patch, options) => {
    const currentParams = pendingParamsRef.current;
    const current = parseUrlState(currentParams, specsRef.current);
    const changes = typeof patch === 'function' ? patch(current) : patch;
    const next = applyUrlPatch(
      currentParams,
      specsRef.current,
      changes as Record<string, string | undefined>,
    );
    if (!next) return;
    pendingParamsRef.current = next;
    setRef.current(next, { replace: options?.replace ?? false });
  }, []);

  return [state, update];
}

export interface UrlDraft {
  /** Immediate local value for controlled inputs (before debounce commit). */
  value: string;
  /** Update local input; commits to the URL after `delayMs` (0 = immediate). */
  setValue: (next: string) => void;
  /** Overwrite local value without writing the URL (e.g. Clear filters). */
  reset: (next: string) => void;
}

/**
 * Controlled text field bound to a URL param. Local typing stays responsive;
 * debounced commits go through `commit` (normally replace + page reset).
 * External URL changes (back/forward, deep links) are adopted and cancel any
 * pending local commit so history navigation is never reverted.
 */
export function useUrlDraft(
  remote: string,
  commit: (value: string) => void,
  delayMs = 0,
): UrlDraft {
  const [value, setValueState] = useState(remote);
  const lastPushedRef = useRef(remote);
  const commitRef = useRef(commit);
  commitRef.current = commit;
  const timerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const delayRef = useRef(delayMs);
  delayRef.current = delayMs;

  const clearTimer = useCallback(() => {
    if (timerRef.current !== null) {
      clearTimeout(timerRef.current);
      timerRef.current = null;
    }
  }, []);

  useEffect(() => {
    if (remote !== lastPushedRef.current) {
      // Back/forward or an external deep link changed the URL: adopt it and
      // drop any queued local commit for the previous value.
      clearTimer();
      lastPushedRef.current = remote;
      setValueState(remote);
    }
  }, [remote, clearTimer]);

  useEffect(() => clearTimer, [clearTimer]);

  const setValue = useCallback((next: string) => {
    setValueState(next);
    const commitNow = () => {
      if (next === lastPushedRef.current) return;
      lastPushedRef.current = next;
      commitRef.current(next);
    };
    if (delayRef.current <= 0) {
      clearTimer();
      commitNow();
      return;
    }
    clearTimer();
    timerRef.current = setTimeout(() => {
      timerRef.current = null;
      commitNow();
    }, delayRef.current);
  }, [clearTimer]);

  const reset = useCallback((next: string) => {
    clearTimer();
    lastPushedRef.current = next;
    setValueState(next);
  }, [clearTimer]);

  return { value, setValue, reset };
}
