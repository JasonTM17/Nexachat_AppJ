import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import SafetySignalsPanel from '../../src/components/SafetySignalsPanel';
import { I18nProvider } from '../../src/i18n';
import { ApiException, type AdminSafetySignal, type Page } from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;

const signal = (over: Partial<AdminSafetySignal> = {}): AdminSafetySignal => ({
  reference: '11111111-1111-4111-8111-111111111111',
  category: 'SCAM_PHISHING',
  createdAt: '2026-12-22T08:00:00Z',
  expiresAt: '2026-12-29T08:00:00Z',
  ...over,
});

const page = (
  items: AdminSafetySignal[],
  over: Partial<Page<AdminSafetySignal>> = {},
): Page<AdminSafetySignal> => ({
  items,
  page: 0,
  size: 25,
  total: items.length,
  hasMore: false,
  ...over,
});

const renderPanel = () =>
  render(
    <I18nProvider>
      <SafetySignalsPanel />
    </I18nProvider>,
  );

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
});

describe('SafetySignalsPanel', () => {
  it('stays collapsed without fetching, then loads reference-only signals when opened', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(page([signal()]));
    renderPanel();

    expect(screen.getByText('Browse safety signals')).toBeInTheDocument();
    expect(apiMock).not.toHaveBeenCalled();

    await user.click(screen.getByText('Browse safety signals'));
    expect(await screen.findByText('11111111-1111-4111-8111-111111111111')).toBeInTheDocument();
    expect(apiMock).toHaveBeenCalledWith(
      '/api/v1/admin/safety-signals?page=0&size=25',
      { noStore: true },
    );
    expect(screen.getAllByText('Scams & phishing').length).toBeGreaterThanOrEqual(1);
    expect(screen.getByText(/Reference-only view/)).toHaveTextContent(
      'never message content, sender, or message IDs',
    );
    expect(document.querySelector('time[datetime="2026-12-22T08:00:00Z"]')).not.toBeNull();
    expect(document.querySelector('time[datetime="2026-12-29T08:00:00Z"]')).not.toBeNull();
    expect(document.querySelector('table')).toBeInTheDocument();
  });

  it('applies category and date filters, paginates, blocks inverted ranges and shows empty state', async () => {
    const user = userEvent.setup();
    const calls: string[] = [];
    let current = page([signal()], { total: 30, hasMore: true });
    apiMock.mockImplementation((path: string) => {
      calls.push(path);
      return Promise.resolve(current);
    });
    renderPanel();
    await user.click(screen.getByText('Browse safety signals'));
    await screen.findByText('11111111-1111-4111-8111-111111111111');
    expect(calls[0]).toBe('/api/v1/admin/safety-signals?page=0&size=25');
    expect(screen.getByText('1 / 2')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Next' }));
    await waitFor(() =>
      expect(calls[calls.length - 1]).toBe('/api/v1/admin/safety-signals?page=1&size=25'),
    );

    await user.selectOptions(screen.getByLabelText('Signal category'), 'SCAM_PHISHING');
    await waitFor(() =>
      expect(calls[calls.length - 1]).toBe(
        '/api/v1/admin/safety-signals?page=0&size=25&category=SCAM_PHISHING',
      ),
    );

    const from = screen.getByLabelText('Signal from');
    const to = screen.getByLabelText('Signal to');
    fireEvent.change(from, { target: { value: '2026-12-20T08:00' } });
    fireEvent.change(to, { target: { value: '2026-12-21T09:00' } });
    const expectedFrom = new Date(2026, 11, 20, 8, 0, 0).toISOString();
    const expectedTo = new Date(2026, 11, 21, 9, 0, 0).toISOString();
    await waitFor(() => {
      const query = new URL(calls[calls.length - 1], 'https://admin.test').searchParams;
      expect(query.get('category')).toBe('SCAM_PHISHING');
      expect(query.get('from')).toBe(expectedFrom);
      expect(query.get('to')).toBe(expectedTo);
      expect(query.get('page')).toBe('0');
    });

    fireEvent.change(to, { target: { value: '2026-12-19T09:00' } });
    expect(await screen.findByRole('alert')).toHaveTextContent('Check the date range.');
    expect(screen.getByText('Invalid date range')).toBeInTheDocument();

    fireEvent.change(from, { target: { value: '' } });
    fireEvent.change(to, { target: { value: '' } });
    await waitFor(() => {
      const query = new URL(calls[calls.length - 1], 'https://admin.test').searchParams;
      expect(query.get('from')).toBeNull();
      expect(query.get('to')).toBeNull();
      expect(query.get('category')).toBe('SCAM_PHISHING');
    });

    current = page([]);
    await user.click(screen.getByRole('button', { name: 'Refresh signals' }));
    expect(await screen.findByText('No active safety signals')).toBeInTheDocument();
    expect(screen.getByText('No results match the current filters.')).toBeInTheDocument();
  });

  it('replaces rows with a loading state while paging instead of labelling old rows as the new page', async () => {
    const user = userEvent.setup();
    let resolvePage1!: (value: Page<AdminSafetySignal>) => void;
    apiMock.mockImplementation((path: string) => {
      if (path.includes('page=1')) {
        return new Promise<Page<AdminSafetySignal>>((resolve) => {
          resolvePage1 = resolve;
        });
      }
      return Promise.resolve(page([signal({ reference: 'page-0-ref' })], { total: 30, hasMore: true }));
    });
    renderPanel();
    await user.click(screen.getByText('Browse safety signals'));
    expect(await screen.findByText('page-0-ref')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Next' }));
    expect(screen.queryByText('page-0-ref')).toBeNull();
    expect(screen.getByText('Loading…')).toBeInTheDocument();

    resolvePage1(page([signal({ reference: 'page-1-ref' })], { page: 1, total: 30 }));
    expect(await screen.findByText('page-1-ref')).toBeInTheDocument();
  });

  it('shows loading, maps 400 and 403 errors, and recovers on retry', async () => {
    const user = userEvent.setup();
    let settle!: (value: unknown) => void;
    apiMock
      .mockRejectedValueOnce(new ApiException(400, 'VALIDATION_FAILED', 'Unknown alert category'))
      .mockImplementationOnce(() => new Promise((resolve) => { settle = resolve; }))
      .mockRejectedValueOnce(new ApiException(403, 'NOT_ADMIN', 'Admin role required'))
      .mockResolvedValueOnce(page([signal()]));
    renderPanel();

    await user.click(screen.getByText('Browse safety signals'));
    expect(await screen.findByText(
      'Check the information you entered and try again.',
    )).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Retry' }));
    expect(screen.getByText('Loading…')).toBeInTheDocument();
    await act(async () => {
      settle(page([signal()]));
    });
    expect(await screen.findByText('11111111-1111-4111-8111-111111111111')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Refresh signals' }));
    expect(await screen.findByText(
      'You do not have permission for this action. Contact an administrator if you need access.',
    )).toBeInTheDocument();
    expect(screen.getByText('11111111-1111-4111-8111-111111111111')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Retry' }));
    await waitFor(() => expect(screen.queryByRole('alert')).toBeNull());
    expect(apiMock).toHaveBeenCalledTimes(4);
  });
});
