import { describe, expect, it } from 'vitest';
import { ApiException } from '../../src/api';
import {
  expectPage,
  expectRecord,
  expectRecords,
  isRecord,
  malformedResponse,
} from '../../src/lib/shape';

const isMalformed = (error: unknown) =>
  error instanceof ApiException && error.status === 502 && error.code === 'MALFORMED_RESPONSE';

function expectMalformed(run: () => unknown): void {
  let caught: unknown;
  try {
    run();
  } catch (error) {
    caught = error;
  }
  expect(isMalformed(caught)).toBe(true);
}

describe('shape guards', () => {
  it('accepts a well-formed page and preserves its values', () => {
    const page = expectPage<{ id: string }>({
      items: [{ id: 'a' }, { id: 'b' }],
      page: 2,
      size: 25,
      total: 61,
      hasMore: true,
    });
    expect(page).toEqual({
      items: [{ id: 'a' }, { id: 'b' }],
      page: 2,
      size: 25,
      total: 61,
      hasMore: true,
    });
  });

  it('normalizes missing paging numbers instead of crashing the pager', () => {
    const page = expectPage<{ id: string }>({ items: [{ id: 'a' }] });
    expect(page.items).toEqual([{ id: 'a' }]);
    expect(page.page).toBe(0);
    expect(Number.isSafeInteger(page.size) && page.size > 0).toBe(true);
    expect(page.total).toBe(1);
    expect(typeof page.hasMore).toBe('boolean');
  });

  it.each([
    ['null', null],
    ['undefined', undefined],
    ['an array', [{ id: 'a' }]],
    ['a string', 'oops'],
    ['an error envelope', { error: { code: 'X' } }],
    ['items: null', { items: null }],
    ['items: object', { items: { 0: { id: 'a' } } }],
    ['items: string', { items: 'nope' }],
    ['a non-object row', { items: [{ id: 'a' }, null] }],
    ['a primitive row', { items: ['row'] }],
  ])('rejects a page whose payload is %s', (_label, value) => {
    expectMalformed(() => expectPage(value, 'widgets'));
  });

  it.each([
    ['null', null],
    ['an object', { items: [] }],
    ['a string', 'oops'],
    ['a null row', [{ id: 'a' }, null]],
    ['a primitive row', ['a']],
    ['a nested array row', [[]]],
  ])('rejects a list payload that is %s', (_label, value) => {
    expectMalformed(() => expectRecords(value, 'widgets'));
  });

  it('accepts an empty list and non-empty record lists', () => {
    expect(expectRecords([], 'widgets')).toEqual([]);
    expect(expectRecords([{ id: 'a' }], 'widgets')).toEqual([{ id: 'a' }]);
  });

  it.each([null, undefined, 'text', 42, [], [{ id: 'a' }]])(
    'rejects a detail envelope that is not an object: %j',
    (value) => {
      expectMalformed(() => expectRecord(value, 'widget'));
    },
  );

  it('accepts a plain object detail and exposes safe predicates', () => {
    const detail = expectRecord<{ user: { id: string } }>({ user: { id: 'u1' } }, 'widget');
    expect(detail.user.id).toBe('u1');
    expect(isRecord({})).toBe(true);
    expect(isRecord([])).toBe(false);
    expect(isRecord(null)).toBe(false);
  });

  it('builds a typed MALFORMED_RESPONSE ApiException with a 502 status', () => {
    const error = malformedResponse('widgets');
    expect(error).toBeInstanceOf(ApiException);
    expect(error.status).toBe(502);
    expect(error.code).toBe('MALFORMED_RESPONSE');
    expect(error.message).toContain('widgets');
  });
});
