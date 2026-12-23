import { describe, expect, it, vi, afterEach } from 'vitest';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter, useLocation, useNavigate } from 'react-router-dom';
import {
  applyUrlPatch,
  dateTimeLocalParam,
  enumParam,
  pageParam,
  parseUrlState,
  textParam,
  useUrlDraft,
  useUrlState,
  uuidParam,
} from '../../src/lib/url-state';

const SPECS = {
  status: enumParam(['', 'OPEN', 'CLOSED'] as const, ''),
  page: pageParam(),
  q: textParam('', 10),
  user: uuidParam(),
};

const UUID = '11111111-1111-4111-8111-111111111111';

function Probe() {
  const [state, update] = useUrlState(SPECS);
  const location = useLocation();
  const navigate = useNavigate();
  const draft = useUrlDraft(state.q, (value) => update({ q: value }, { replace: true }), 300);
  return (
    <div>
      <span data-testid="location">{location.pathname + location.search}</span>
      <span data-testid="status">{state.status}</span>
      <span data-testid="page">{state.page}</span>
      <span data-testid="q">{state.q}</span>
      <span data-testid="user">{state.user}</span>
      <input aria-label="draft" value={draft.value} onChange={(e) => draft.setValue(e.target.value)} />
      <button type="button" onClick={() => update({ status: 'OPEN' })}>push-open</button>
      <button type="button" onClick={() => update({ status: 'CLOSED' })}>push-closed</button>
      <button type="button" onClick={() => update({ status: 'CLOSED' }, { replace: true })}>replace-closed</button>
      <button type="button" onClick={() => update({ status: '' })}>clear-status</button>
      <button type="button" onClick={() => update({ q: 'abc', page: '0' })}>atomic-filter</button>
      <button type="button" onClick={() => update({ user: UUID })}>open-user</button>
      <button type="button" onClick={() => update({ user: '' })}>close-user</button>
      <button type="button" onClick={() => navigate(-1)}>history-back</button>
      <button type="button" onClick={() => navigate(1)}>history-forward</button>
    </div>
  );
}

const renderProbe = (entry: string | string[], index?: number) =>
  render(
    <MemoryRouter initialEntries={Array.isArray(entry) ? entry : [entry]} initialIndex={index}>
      <Probe />
    </MemoryRouter>,
  );

const location = () => screen.getByTestId('location').textContent;

afterEach(() => {
  vi.useRealTimers();
});

describe('url-state helpers', () => {
  it('validates params and falls back safely on invalid values', () => {
    const params = new URLSearchParams('status=BOGUS&page=-3&q=abcdefghijklmnop&user=not-a-uuid');
    expect(parseUrlState(params, SPECS)).toEqual({
      status: '',
      page: '0',
      q: 'abcdefghij',
      user: '',
    });
    expect(parseUrlState(new URLSearchParams(`user=${UUID.toUpperCase()}`), SPECS).user).toBe(UUID);
    expect(dateTimeLocalParam().parse?.('garbage')).toBe('');
    expect(dateTimeLocalParam().parse?.('2026-12-23T10:30')).toBe('2026-12-23T10:30');
    expect(dateTimeLocalParam().parse?.('2026-12-23T10:30:15')).toBe('2026-12-23T10:30:15');
    expect(dateTimeLocalParam().parse?.('2026-02-31T10:30')).toBe('');
    expect(dateTimeLocalParam().parse?.('2026-13-01T10:30')).toBe('');
  });

  it('applies patches atomically, removes defaults, preserves unrelated params, and skips no-ops', () => {
    const specs = {
      status: enumParam(['', 'OPEN', 'CLOSED'] as const, ''),
      page: pageParam(),
      user: uuidParam(),
    };
    const current = new URLSearchParams('page=2&keep=1');
    const next = applyUrlPatch(current, specs, { status: 'OPEN', page: '0' });
    expect(next?.toString()).toBe('keep=1&status=OPEN');
    expect(applyUrlPatch(new URLSearchParams('keep=1'), specs, { status: 'ignored', page: '0' })).toBeNull();
    expect(applyUrlPatch(new URLSearchParams('keep=1'), specs, { user: 'bad' })).toBeNull();
  });
});

describe('useUrlState', () => {
  it('reads validated values, clears drawer params, and pushes/pops history for filters', () => {
    renderProbe(`/users?status=OPEN&page=2&keep=1&user=${UUID}`);
    expect(screen.getByTestId('status')).toHaveTextContent('OPEN');
    expect(screen.getByTestId('page')).toHaveTextContent('2');
    expect(screen.getByTestId('user')).toHaveTextContent(UUID);

    // Closing the drawer removes only its param and preserves unrelated ones.
    fireEvent.click(screen.getByRole('button', { name: 'close-user' }));
    expect(screen.getByTestId('user')).toHaveTextContent('');
    expect(location()).toBe('/users?status=OPEN&page=2&keep=1');

    // Push filters, then move back and forward through history.
    fireEvent.click(screen.getByRole('button', { name: 'push-closed' }));
    expect(location()).toBe('/users?status=CLOSED&page=2&keep=1');
    fireEvent.click(screen.getByRole('button', { name: 'history-back' }));
    expect(screen.getByTestId('status')).toHaveTextContent('OPEN');
    expect(screen.getByTestId('user')).toHaveTextContent('');
    fireEvent.click(screen.getByRole('button', { name: 'history-forward' }));
    expect(screen.getByTestId('status')).toHaveTextContent('CLOSED');
  });

  it('replaces instead of stacking history and skips no-op updates', () => {
    renderProbe('/users?page=2');
    fireEvent.click(screen.getByRole('button', { name: 'atomic-filter' }));
    expect(location()).toBe('/users?q=abc');
    // q + page reset landed as a single history entry: Back returns to page=2.
    fireEvent.click(screen.getByRole('button', { name: 'history-back' }));
    expect(screen.getByTestId('page')).toHaveTextContent('2');
    expect(screen.getByTestId('q')).toHaveTextContent('');

    // Replace overwrites the current entry rather than adding one: Back
    // returns to the pre-push entry, not to the replaced OPEN filter.
    renderProbe(['/prev', '/users'], 1);
    fireEvent.click(screen.getAllByRole('button', { name: 'push-open' })[1]);
    fireEvent.click(screen.getAllByRole('button', { name: 'replace-closed' })[1]);
    expect(screen.getAllByTestId('location')[1]).toHaveTextContent('/users?status=CLOSED');
    fireEvent.click(screen.getAllByRole('button', { name: 'history-back' })[1]);
    expect(screen.getAllByTestId('location')[1]).toHaveTextContent('/users');
    fireEvent.click(screen.getAllByRole('button', { name: 'history-forward' })[1]);
    expect(screen.getAllByTestId('location')[1]).toHaveTextContent('/users?status=CLOSED');
  });

  it('does not create a history entry for a no-op update', () => {
    renderProbe(['/prev', '/users'], 1);
    fireEvent.click(screen.getAllByRole('button', { name: 'clear-status' })[0]);
    expect(screen.getByTestId('location')).toHaveTextContent('/users');
    fireEvent.click(screen.getByRole('button', { name: 'history-back' }));
    expect(location()).toBe('/prev');
  });

  it('debounces text drafts into replace updates and adopts history changes without reverting them', () => {
    vi.useFakeTimers();
    renderProbe(['/users?status=OPEN', '/users'], 1);
    const input = screen.getByLabelText('draft');
    fireEvent.change(input, { target: { value: 'mai' } });
    expect(input).toHaveValue('mai');
    expect(location()).toBe('/users');
    act(() => {
      vi.advanceTimersByTime(300);
    });
    expect(location()).toBe('/users?q=mai');
    expect(screen.getByTestId('q')).toHaveTextContent('mai');

    // Back restores the previous entry; the local draft adopts the URL value
    // and a still-pending local edit cannot overwrite it.
    fireEvent.change(input, { target: { value: 'pending' } });
    fireEvent.click(screen.getByRole('button', { name: 'history-back' }));
    expect(location()).toBe('/users?status=OPEN');
    expect(input).toHaveValue('');
    act(() => {
      vi.advanceTimersByTime(1000);
    });
    expect(location()).toBe('/users?status=OPEN');
  });
});
