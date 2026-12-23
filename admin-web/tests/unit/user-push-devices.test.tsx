import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import UserPushDevices from '../../src/components/UserPushDevices';
import { I18nProvider } from '../../src/i18n';
import { ApiException, type AdminUserDevice } from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;

const devices: AdminUserDevice[] = [
  {
    id: 'd1',
    platform: 'ANDROID',
    deviceLabel: 'Pixel 9',
    createdAt: '2026-12-20T08:00:00Z',
    updatedAt: '2026-12-21T08:00:00Z',
    lastUsedAt: '2026-12-22T09:00:00Z',
  },
  {
    id: 'd2',
    platform: 'IOS',
    deviceLabel: null,
    createdAt: '2026-12-18T08:00:00Z',
    updatedAt: '2026-12-18T08:00:00Z',
    lastUsedAt: null,
  },
];

const renderDevices = (onChanged = vi.fn()) =>
  render(
    <I18nProvider>
      <UserPushDevices userId="u-1" onChanged={onChanged} />
    </I18nProvider>,
  );

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
});

describe('UserPushDevices', () => {
  it('requires a purpose before listing devices and renders metadata', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(devices);
    renderDevices();

    const show = screen.getByRole('button', { name: 'View devices' });
    expect(show).toBeDisabled();
    expect(apiMock).not.toHaveBeenCalled();

    await user.selectOptions(screen.getByLabelText('Choose a device reason'), 'FRAUD');
    await user.click(show);
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/users/u-1/devices', {
        method: 'POST',
        body: { purpose: 'FRAUD' },
        noStore: true,
      }),
    );
    expect(await screen.findByText('Pixel 9')).toBeInTheDocument();
    expect(screen.getByText('ANDROID')).toBeInTheDocument();
    expect(screen.getByText('IOS')).toBeInTheDocument();
    expect(screen.getByText('Unnamed device')).toBeInTheDocument();
    expect(screen.getByText('Never used')).toBeInTheDocument();
    expect(screen.getAllByRole('button', { name: /Revoke device:/ })).toHaveLength(2);
  });

  it('revokes one device with a required reason under the selected purpose and refreshes', async () => {
    const user = userEvent.setup();
    const onChanged = vi.fn();
    let listCalls = 0;
    apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
      if (path === '/api/v1/admin/users/u-1/devices' && opts?.method === 'POST') {
        listCalls += 1;
        return Promise.resolve(listCalls === 1 ? devices : [devices[1]]);
      }
      if (path === '/api/v1/admin/users/u-1/devices/d1/revoke' && opts?.method === 'POST') {
        return Promise.resolve(undefined);
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderDevices(onChanged);

    await user.selectOptions(screen.getByLabelText('Choose a device reason'), 'SECURITY');
    await user.click(screen.getByRole('button', { name: 'View devices' }));
    await screen.findByText('Pixel 9');
    await user.click(screen.getByRole('button', { name: 'Revoke device: Pixel 9' }));

    const dialog = await screen.findByRole('alertdialog', { name: 'Revoke this push device?' });
    expect(dialog).toHaveTextContent('Pixel 9 · ANDROID');
    expect(dialog).toHaveTextContent('Purpose: Account security');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(within(dialog).getByText('A reason is required')).toBeInTheDocument();
    expect(apiMock).not.toHaveBeenCalledWith(
      '/api/v1/admin/users/u-1/devices/d1/revoke',
      expect.anything(),
    );

    await user.type(within(dialog).getByLabelText(/Reason/), 'lost phone');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/users/u-1/devices/d1/revoke', {
        method: 'POST',
        body: { purpose: 'SECURITY', reason: 'lost phone' },
      }),
    );
    expect(await screen.findByText('Push device revoked')).toBeInTheDocument();
    expect(onChanged).toHaveBeenCalledTimes(1);
    await waitFor(() => expect(listCalls).toBe(2));
    await waitFor(() => expect(screen.queryByText('Pixel 9')).toBeNull());
    expect(screen.getByText('Unnamed device')).toBeInTheDocument();
  });

  it('discards loaded devices when the purpose changes', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(devices);
    renderDevices();

    await user.selectOptions(screen.getByLabelText('Choose a device reason'), 'FRAUD');
    await user.click(screen.getByRole('button', { name: 'View devices' }));
    expect(await screen.findByText('Pixel 9')).toBeInTheDocument();

    await user.selectOptions(screen.getByLabelText('Choose a device reason'), 'HARASSMENT');
    expect(screen.queryByText('Pixel 9')).toBeNull();
    expect(screen.getByRole('button', { name: 'View devices' })).toBeEnabled();
    await user.click(screen.getByRole('button', { name: 'View devices' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenLastCalledWith('/api/v1/admin/users/u-1/devices', {
        method: 'POST',
        body: { purpose: 'HARASSMENT' },
        noStore: true,
      }),
    );
  });

  it('handles 429, 403 and 428 list failures gracefully with retry', async () => {
    const user = userEvent.setup();
    apiMock
      .mockRejectedValueOnce(new ApiException(429, 'RATE_LIMITED', 'slow', 17))
      .mockRejectedValueOnce(new ApiException(403, 'NOT_ADMIN', 'Admin role required'))
      .mockRejectedValueOnce(new ApiException(428, 'STEP_UP_REQUIRED', 'Step-up required'))
      .mockResolvedValueOnce(devices);
    renderDevices();

    await user.selectOptions(screen.getByLabelText('Choose a device reason'), 'FRAUD');
    await user.click(screen.getByRole('button', { name: 'View devices' }));
    expect(await screen.findByText('Too many requests. Wait 17 seconds and try again.')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText(
      'You do not have permission for this action. Contact an administrator if you need access.',
    )).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('Confirm your identity to continue.')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('Pixel 9')).toBeInTheDocument();
  });

  it('keeps the revoke dialog open with a localized rate-limit error', async () => {
    const user = userEvent.setup();
    let listCalls = 0;
    apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
      if (path === '/api/v1/admin/users/u-1/devices' && opts?.method === 'POST') {
        listCalls += 1;
        return Promise.resolve(devices);
      }
      if (path === '/api/v1/admin/users/u-1/devices/d1/revoke' && opts?.method === 'POST') {
        return Promise.reject(new ApiException(429, 'RATE_LIMITED', 'slow', 9));
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderDevices();

    await user.selectOptions(screen.getByLabelText('Choose a device reason'), 'FRAUD');
    await user.click(screen.getByRole('button', { name: 'View devices' }));
    await screen.findByText('Pixel 9');
    await user.click(screen.getByRole('button', { name: 'Revoke device: Pixel 9' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Revoke this push device?' });
    await user.type(within(dialog).getByLabelText(/Reason/), 'lost phone');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(await within(dialog).findByRole('alert')).toHaveTextContent(
      'Too many requests. Wait 9 seconds and try again.',
    );
    expect(screen.getByRole('alertdialog', { name: 'Revoke this push device?' })).toBeInTheDocument();
    expect(listCalls).toBe(1);
    await user.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    expect(screen.queryByRole('alertdialog')).toBeNull();
  });

  it('closes on a 404 revoke, refreshes the list and surfaces the error in the section', async () => {
    const user = userEvent.setup();
    let listCalls = 0;
    apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
      if (path === '/api/v1/admin/users/u-1/devices' && opts?.method === 'POST') {
        listCalls += 1;
        return Promise.resolve(listCalls === 1 ? devices : [devices[1]]);
      }
      if (path === '/api/v1/admin/users/u-1/devices/d1/revoke' && opts?.method === 'POST') {
        return Promise.reject(new ApiException(404, 'NOT_FOUND', 'Device not found'));
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderDevices();

    await user.selectOptions(screen.getByLabelText('Choose a device reason'), 'FRAUD');
    await user.click(screen.getByRole('button', { name: 'View devices' }));
    await screen.findByText('Pixel 9');
    await user.click(screen.getByRole('button', { name: 'Revoke device: Pixel 9' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Revoke this push device?' });
    await user.type(within(dialog).getByLabelText(/Reason/), 'lost phone');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));

    expect(await screen.findByRole('alert')).toHaveTextContent(
      'The item is no longer available. Refresh and try again.',
    );
    expect(screen.queryByRole('alertdialog')).toBeNull();
    await waitFor(() => expect(listCalls).toBe(2));
    await waitFor(() => expect(screen.queryByText('Pixel 9')).toBeNull());
  });
});
