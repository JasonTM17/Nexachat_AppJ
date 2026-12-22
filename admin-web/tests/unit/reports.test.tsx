import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import ReportsPage from '../../src/pages/ReportsPage';
import { I18nProvider } from '../../src/i18n';
import {
  safetyReportsPath,
  safetyResolvePath,
  type Page,
  type SafetyReport,
} from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;

const report = (over: Partial<SafetyReport> = {}): SafetyReport => ({
  id: 'r1',
  targetType: 'MESSAGE',
  targetId: 'm1',
  reason: 'HARASSMENT',
  details: 'unwanted messages',
  messageSnapshot: 'stop messaging me '.repeat(6),
  snapshotReporterProvided: false,
  status: 'OPEN',
  createdAt: '2026-11-17T08:00:00Z',
  reporterId: 'u-reporter',
  reporterName: 'Mai',
  assigneeId: null,
  assigneeName: null,
  assignmentRevision: 0,
  targetUserId: 'u-sender',
  targetUserName: 'Nam',
  targetUserDeleted: false,
  targetUserSuspended: false,
  conversationId: 'c-123456789',
  conversationType: null,
  conversationName: null,
  senderId: 'u-sender',
  senderName: 'Nam',
  messageType: 'TEXT',
  messageSeq: 42,
  targetCreatedAt: '2026-11-17T07:00:00Z',
  targetDeleted: false,
  targetExpired: false,
  ...over,
});

const page = (items: SafetyReport[]): Page<SafetyReport> => ({
  items,
  page: 0,
  size: 25,
  total: items.length,
  hasMore: false,
});

const renderPage = () =>
  render(
    <I18nProvider>
      <MemoryRouter>
        <ReportsPage />
      </MemoryRouter>
    </I18nProvider>,
  );

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
});

describe('safety reports api helpers', () => {
  it('builds the list path with optional target type', () => {
    expect(safetyReportsPath('OPEN', '', 0, 25)).toBe(
      '/api/v1/admin/reports?status=OPEN&page=0&size=25',
    );
    expect(safetyReportsPath('OPEN', 'USER', 2, 25)).toBe(
      '/api/v1/admin/reports?status=OPEN&page=2&size=25&targetType=USER',
    );
    expect(safetyResolvePath('r1')).toBe('/api/v1/admin/reports/r1/resolve');
  });
});

describe('ReportsPage', () => {
  it('lists message reports with sender, reason and open-user link', async () => {
    apiMock.mockResolvedValue(page([report()]));
    renderPage();

    expect(await screen.findByText(/Nam/)).toBeInTheDocument();
    expect(apiMock).toHaveBeenCalledWith(
      '/api/v1/admin/reports?status=OPEN&page=0&size=25',
    );
    expect(screen.getAllByText('HARASSMENT').length).toBe(1);
    expect(screen.getByText('Mai')).toBeInTheDocument();
    const link = screen.getByRole('link', { name: 'Open user' });
    expect(link).toHaveAttribute('href', '/users?userId=u-sender');
    expect(screen.getByRole('button', { name: 'Dismiss' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Mark reviewed' })).toBeInTheDocument();
  });

  it('labels reporter-provided E2EE snapshots and target state', async () => {
    apiMock.mockResolvedValue(
      page([
        report({ snapshotReporterProvided: true, targetDeleted: true }),
        report({
          id: 'r2',
          targetType: 'USER',
          targetId: 'u-target',
          targetUserId: 'u-target',
          targetUserName: 'Lan',
          senderId: null,
          senderName: null,
          targetDeleted: false,
          targetUserSuspended: true,
        }),
      ]),
    );
    renderPage();

    expect(await screen.findByText('Lan')).toBeInTheDocument();
    expect(screen.getByText('Suspended')).toBeInTheDocument();
    expect(screen.getByText('Deleted')).toBeInTheDocument();
    expect(
      screen.getByText('Reporter-provided snapshot (not server-verified).'),
    ).toBeInTheDocument();
  });

  it('filters by target type and resets the page', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(page([]));
    renderPage();
    await screen.findByText('No open reports');

    await user.selectOptions(screen.getByLabelText('Target type'), 'CONVERSATION');
    expect(apiMock).toHaveBeenLastCalledWith(
      '/api/v1/admin/reports?status=OPEN&page=0&size=25&targetType=CONVERSATION',
    );
  });

  it('requires a reason before dismissing and posts the resolution', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(page([report()]));
    renderPage();

    await user.click(await screen.findByRole('button', { name: 'Dismiss' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Dismiss' });
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(apiMock).toHaveBeenCalledTimes(1);

    await user.type(within(dialog).getByLabelText(/Reason/), 'duplicate report');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/reports/r1/resolve', {
      method: 'POST',
      body: { status: 'DISMISSED', reason: 'duplicate report' },
    });
  });

  it('allows marking reviewed without a reason', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(page([report()]));
    renderPage();

    await user.click(await screen.findByRole('button', { name: 'Mark reviewed' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Mark reviewed' });
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/reports/r1/resolve', {
      method: 'POST',
      body: { status: 'REVIEWED' },
    });
  });
});
