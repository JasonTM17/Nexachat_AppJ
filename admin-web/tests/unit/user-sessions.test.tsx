import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import UserSessions from '../../src/components/UserSessions';
import { I18nProvider } from '../../src/i18n';
import { ApiException, type ActiveSession } from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;

const sessions: ActiveSession[] = [
  {
    id: 's1',
    deviceLabel: 'Chrome on Windows',
    createdAt: '2026-12-21T08:00:00Z',
    expiresAt: '2027-01-04T08:00:00Z',
  },
  {
    id: 's2',
    deviceLabel: null,
    createdAt: '2026-12-20T08:00:00Z',
    expiresAt: '2027-01-03T08:00:00Z',
  },
];

const renderSessions = (onChanged = vi.fn()) =>
  render(
    <I18nProvider>
      <UserSessions userId="u-1" onChanged={onChanged} />
    </I18nProvider>,
  );

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
});

describe('UserSessions', () => {
  it('requires a purpose before requesting sessions', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue([]);
    renderSessions();

    const show = screen.getByRole('button', { name: 'View sessions' });
    expect(show).toBeDisabled();
    expect(apiMock).not.toHaveBeenCalled();

    await user.selectOptions(screen.getByLabelText('Choose a session reason'), 'FRAUD');
    await user.click(show);
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/users/u-1/sessions', {
        method: 'POST',
        body: { purpose: 'FRAUD' },
      }),
    );
    expect(await screen.findByText('No active sessions.')).toBeInTheDocument();
  });

  it('revokes one session with a required reason and refreshes the user detail', async () => {
    const user = userEvent.setup();
    const onChanged = vi.fn();
    apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
      if (path === '/api/v1/admin/users/u-1/sessions' && opts?.method === 'POST') {
        return Promise.resolve(sessions);
      }
      if (path === '/api/v1/admin/users/u-1/sessions/s1/revoke' && opts?.method === 'POST') {
        return Promise.resolve(undefined);
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderSessions(onChanged);

    await user.selectOptions(screen.getByLabelText('Choose a session reason'), 'SECURITY');
    await user.click(screen.getByRole('button', { name: 'View sessions' }));
    expect(await screen.findByText('Chrome on Windows')).toBeInTheDocument();
    expect(screen.getByText('Unknown device')).toBeInTheDocument();

    const first = screen.getByText('Chrome on Windows').closest('article') as HTMLElement;
    await user.click(within(first).getByRole('button', { name: 'Sign out session: Chrome on Windows' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Sign out this session?' });
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(within(dialog).getByText('A reason is required')).toBeInTheDocument();

    await user.type(within(dialog).getByLabelText(/Reason/), 'lost phone');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));

    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/users/u-1/sessions/s1/revoke', {
        method: 'POST',
        body: { purpose: 'SECURITY', reason: 'lost phone' },
      }),
    );
    expect(await screen.findByText('Session signed out')).toBeInTheDocument();
    expect(onChanged).toHaveBeenCalledTimes(1);
    await waitFor(() => expect(apiMock).toHaveBeenCalledTimes(3));
  });
});
