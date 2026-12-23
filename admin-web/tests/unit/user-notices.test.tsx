import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import UserNotices from '../../src/components/UserNotices';
import { I18nProvider } from '../../src/i18n';
import { ApiException, type AdminNotice, type Page } from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;

const notice = (over: Partial<AdminNotice> = {}): AdminNotice => ({
  id: 'n1',
  kind: 'WARNING',
  body: 'Your messages violated the community rules (spam farm)',
  alertId: 'a1',
  createdBy: 'u-admin',
  createdByName: 'Root Admin',
  createdAt: '2026-12-20T08:00:00Z',
  readAt: null,
  ...over,
});

const page = (items: AdminNotice[]): Page<AdminNotice> => ({
  items,
  page: 0,
  size: 10,
  total: items.length,
  hasMore: false,
});

const renderNotices = () =>
  render(
    <I18nProvider>
      <UserNotices userId="u-1" />
    </I18nProvider>,
  );

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
});

describe('UserNotices', () => {
  it('lists warnings with read/unread state and sender', async () => {
    apiMock.mockResolvedValue(page([
      notice(),
      notice({
        id: 'n2',
        body: 'Second warning',
        createdByName: null,
        createdAt: '2026-12-19T08:00:00Z',
        readAt: '2026-12-19T10:00:00Z',
      }),
    ]));
    renderNotices();

    expect(await screen.findByText(/spam farm/)).toBeInTheDocument();
    expect(screen.getByText('Unread')).toBeInTheDocument();
    expect(screen.getByText('Read')).toBeInTheDocument();
    expect(screen.getByText('Second warning')).toBeInTheDocument();
    expect(screen.getByText('Sent by Root Admin')).toBeInTheDocument();
    expect(apiMock).toHaveBeenCalledWith(
      '/api/v1/admin/users/u-1/notices?page=0&size=10&lang=en',
    );
  });

  it('shows notice category and custom-message chips and requests notices in the active language', async () => {
    localStorage.setItem('admin.lang', 'vi');
    apiMock.mockResolvedValue(page([
      notice({
        id: 'n1',
        category: 'MESSAGE',
        custom: true,
        body: 'Custom warning text',
      }),
      notice({
        id: 'n2',
        category: 'ACCOUNT',
        custom: false,
        body: 'Standard account warning',
      }),
    ]));
    renderNotices();

    expect(await screen.findByText('Custom warning text')).toBeInTheDocument();
    expect(screen.getByText('Cảnh cáo tin nhắn')).toBeInTheDocument();
    expect(screen.getByText('Lời nhắn tùy chỉnh')).toBeInTheDocument();
    expect(screen.getByText('Cảnh cáo tài khoản')).toBeInTheDocument();
    expect(apiMock).toHaveBeenCalledWith(
      '/api/v1/admin/users/u-1/notices?page=0&size=10&lang=vi',
    );
  });

  it('shows the empty state when no notices were sent', async () => {
    apiMock.mockResolvedValue(page([]));
    renderNotices();
    expect(
      await screen.findByText('No moderation notices have been sent to this account.'),
    ).toBeInTheDocument();
  });

  it('retries after an initial load failure', async () => {
    const user = userEvent.setup();
    apiMock
      .mockRejectedValueOnce(new ApiException(500, 'X', 'boom'))
      .mockResolvedValueOnce(page([notice()]));
    renderNotices();

    expect(await screen.findByRole('alert')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Retry' }));
    await waitFor(() => expect(screen.getByText(/spam farm/)).toBeInTheDocument());
  });

  it('shows ErrorBlock instead of stale page rows when a page turn fails', async () => {
    const user = userEvent.setup();
    apiMock
      .mockResolvedValueOnce({ items: [notice()], page: 0, size: 10, total: 15, hasMore: true })
      .mockRejectedValueOnce(new ApiException(500, 'X', 'page fail'));
    renderNotices();

    expect(await screen.findByText(/spam farm/)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Next' }));
    expect(await screen.findByRole('alert')).toBeInTheDocument();
    expect(screen.queryByText(/spam farm/)).not.toBeInTheDocument();
  });
});
