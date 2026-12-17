import { ApiException, type Page } from '../api';

export function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

export function malformedResponse(what = 'response'): ApiException {
  return new ApiException(502, 'MALFORMED_RESPONSE', `Unexpected ${what} response`);
}

/** Validate an object payload (e.g. a detail envelope) before reading fields. */
export function expectRecord<T extends object>(value: unknown, what = 'response'): T {
  if (!isRecord(value)) throw malformedResponse(what);
  return value as T;
}

/**
 * Validate a list payload before any caller maps over it. Non-array values or
 * non-object rows become a typed MALFORMED_RESPONSE error that the page's
 * existing ErrorBlock path renders instead of throwing during render.
 */
export function expectRecords<T extends object>(value: unknown, what = 'list'): T[] {
  if (!Array.isArray(value) || value.some((item) => !isRecord(item))) {
    throw malformedResponse(what);
  }
  return value as T[];
}

/**
 * Validate and normalize a paged server envelope. Only `items` is strictly
 * required to be an array of objects; paging numbers fall back to safe values
 * so an older or partially populated server cannot crash the table/pager.
 */
export function expectPage<T extends object>(value: unknown, what = 'list'): Page<T> {
  if (!isRecord(value) || !Array.isArray(value.items) || value.items.some((item) => !isRecord(item))) {
    throw malformedResponse(what);
  }
  const items = value.items as T[];
  const size = positiveInteger(value.size, items.length || 25);
  const page = nonNegativeInteger(value.page, 0);
  const total = nonNegativeInteger(value.total, items.length);
  const totalPages = Math.max(1, Math.ceil(total / size));
  const hasMore = typeof value.hasMore === 'boolean' ? value.hasMore : page < totalPages - 1;
  return { items, page, size, total, hasMore };
}

function positiveInteger(value: unknown, fallback: number): number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value > 0 ? value : fallback;
}

function nonNegativeInteger(value: unknown, fallback: number): number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0 ? value : fallback;
}
