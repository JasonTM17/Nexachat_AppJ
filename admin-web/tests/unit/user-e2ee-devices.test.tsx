import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import UserE2eeDevices from '../../src/components/UserE2eeDevices';
import { I18nProvider } from '../../src/i18n';
import { ApiException, type E2eeDeviceMetadata } from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;

const devicesFixture: E2eeDeviceMetadata[] = [
  {
    id: 'dev-v1',
    userId: 'u-1',
    fingerprint: 'AAAA:BBBB:CCCC:DDDD:EEEE:FFFF',
    signingKeyFingerprint: null,
    supportsV2: false,
    createdAt: '2026-12-20T08:00:00Z',
    revokedAt: null,
  },
  {
    id: 'dev-v2',
    userId: 'u-1',
    fingerprint: '1111:2222:3333:4444:5555:6666',
    signingKeyFingerprint: '9999:8888:7777:6666:5555:4444',
    supportsV2: true,
    createdAt: '2026-12-21T08:00:00Z',
    revokedAt: '2026-12-22T01:00:00Z',
  },
];

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
});

describe('UserE2eeDevices', () => {
  it('renders v1 device with null signingKeyFingerprint and v2 revoked device', async () => {
    apiMock.mockResolvedValue(devicesFixture);
    render(
      <I18nProvider>
        <UserE2eeDevices userId="u-1" />
      </I18nProvider>,
    );

    expect(await screen.findByText('AAAA:BBBB:CCCC:DDDD:EEEE:FFFF')).toBeInTheDocument();
    expect(screen.getByText('v1 legacy')).toBeInTheDocument();
    expect(screen.getByText('v2 signed')).toBeInTheDocument();
    expect(screen.getByText('9999:8888:7777:6666:5555:4444')).toBeInTheDocument();
    expect(screen.getAllByRole('button', { name: 'Revoke device' })).toHaveLength(1);
  });

  it('revokes an active device with mandatory reason and calls onChanged', async () => {
    const user = userEvent.setup();
    const onChanged = vi.fn();
    apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
      if (path === '/api/v1/admin/e2ee/users/u-1/devices') return Promise.resolve(devicesFixture);
      if (path === '/api/v1/admin/e2ee/devices/dev-v1/revoke' && opts?.method === 'POST') {
        return Promise.resolve(undefined);
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });

    render(
      <I18nProvider>
        <UserE2eeDevices userId="u-1" onChanged={onChanged} />
      </I18nProvider>,
    );

    await user.click(await screen.findByRole('button', { name: 'Revoke device' }));
    await user.type(await screen.findByLabelText(/Reason/i), 'Compromised phone');
    await user.click(screen.getByRole('button', { name: 'Confirm' }));

    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/e2ee/devices/dev-v1/revoke', {
        method: 'POST',
        body: { reason: 'Compromised phone' },
      }),
    );
    expect(await screen.findByText('E2EE device revoked')).toBeInTheDocument();
    expect(onChanged).toHaveBeenCalledTimes(1);
  });
});
