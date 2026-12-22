import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import E2eePage from '../../src/pages/E2eePage';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider } from '../../src/auth';
import {
  ApiException,
  type E2eeAdminSnapshot,
  type E2eeConversationSummary,
  type Page,
} from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;

const snapshot = (over: Partial<E2eeAdminSnapshot['settings']> = {}): E2eeAdminSnapshot => ({
  settings: {
    revision: 3,
    activationEnabled: false,
    activationOverride: null,
    envActivationDefault: false,
    requireV2: false,
    settingsUiEnabled: false,
    settingsUiOverride: null,
    maxActiveDevices: 10,
    updatedBy: 'admin-1',
    updatedAt: '2026-12-22T08:00:00Z',
    ...over,
  },
  overview: {
    activeDevices: 12,
    v2CapableDevices: 9,
    revokedDevices: 2,
    usersWithActiveDevice: 7,
    enabledConversations: 4,
    v2Conversations: 3,
    v1Conversations: 1,
  },
});

const convPage = (items: E2eeConversationSummary[] = []): Page<E2eeConversationSummary> => ({
  items,
  page: 0,
  size: 25,
  total: items.length,
  hasMore: false,
});

const renderPage = ({ lang = 'en' }: { lang?: 'en' | 'vi' } = {}) => {
  sessionStorage.setItem('admin.accessToken', 'tok');
  localStorage.setItem('admin.lang', lang);
  return render(
    <MemoryRouter>
      <I18nProvider>
        <SessionProvider>
          <E2eePage />
        </SessionProvider>
      </I18nProvider>
    </MemoryRouter>,
  );
};

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
});

describe('E2eePage', () => {
  it('blocks MODERATOR without requesting E2EE endpoints', async () => {
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'mod-1', role: 'MODERATOR', displayName: 'Mod' });
      }
      return Promise.reject(new ApiException(403, 'FORBIDDEN', 'no'));
    });
    renderPage();

    expect(await screen.findByText('Admin access required')).toBeInTheDocument();
    expect(apiMock).not.toHaveBeenCalledWith('/api/v1/admin/e2ee');
  });

  it('shows zero-backdoor notice, KPIs, and updates policy with required reason', async () => {
    const user = userEvent.setup();
    let current = snapshot();
    apiMock.mockImplementation((path: string, opts?: { method?: string; body?: Record<string, unknown> }) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'admin-1', role: 'ADMIN', displayName: 'Root' });
      }
      if (path === '/api/v1/admin/e2ee') {
        return Promise.resolve(current);
      }
      if (path.startsWith('/api/v1/admin/e2ee/conversations?')) {
        return Promise.resolve(convPage());
      }
      if (path === '/api/v1/admin/e2ee/settings' && opts?.method === 'PATCH') {
        current = snapshot({
          revision: 4,
          activationEnabled: true,
          activationOverride: true,
          requireV2: true,
          settingsUiEnabled: true,
          settingsUiOverride: true,
          maxActiveDevices: 12,
        });
        return Promise.resolve(current);
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });

    renderPage();
    expect(await screen.findByText('Zero-backdoor end-to-end encryption')).toBeInTheDocument();
    expect(screen.getByText('75% of active devices')).toBeInTheDocument();
    expect(screen.getByText('3 v2 · 1 v1')).toBeInTheDocument();

    await user.selectOptions(screen.getByLabelText('Allow new E2EE activations'), 'on');
    await user.selectOptions(screen.getByLabelText('Android encryption settings UI'), 'on');
    await user.click(screen.getByRole('checkbox', { name: /Require signed E2EE v2/i }));
    const maxInput = screen.getByLabelText('Max active devices per user');
    await user.clear(maxInput);
    await user.type(maxInput, '12');
    await user.click(screen.getByRole('button', { name: 'Save policy' }));

    const reason = await screen.findByLabelText(/Reason/i);
    await user.type(reason, 'Enable signed v2 pilot');
    await user.click(screen.getByRole('button', { name: 'Confirm' }));

    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/e2ee/settings', {
        method: 'PATCH',
        body: {
          expectedRevision: 3,
          activationEnabled: true,
          requireV2: true,
          settingsUiEnabled: true,
          maxActiveDevices: 12,
          reason: 'Enable signed v2 pilot',
        },
      }),
    );
    expect(await screen.findByText('Encryption policy updated')).toBeInTheDocument();
    expect(screen.getByText('Revision #4')).toBeInTheDocument();
  });

  it('surfaces conflict banner and reloads on E2EE_SETTINGS_CONFLICT', async () => {
    const user = userEvent.setup();
    let getCount = 0;
    apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'admin-1', role: 'ADMIN', displayName: 'Root' });
      }
      if (path === '/api/v1/admin/e2ee') {
        getCount += 1;
        return Promise.resolve(getCount > 1 ? snapshot({ revision: 5 }) : snapshot({ revision: 3 }));
      }
      if (path.startsWith('/api/v1/admin/e2ee/conversations?')) {
        return Promise.resolve(convPage());
      }
      if (path === '/api/v1/admin/e2ee/settings' && opts?.method === 'PATCH') {
        return Promise.reject(new ApiException(409, 'E2EE_SETTINGS_CONFLICT', 'stale'));
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });

    renderPage();
    await screen.findByText('Revision #3');
    await user.click(screen.getByRole('checkbox', { name: /Require signed E2EE v2/i }));
    await user.click(screen.getByRole('button', { name: 'Save policy' }));
    await user.type(await screen.findByLabelText(/Reason/i), 'test conflict');
    await user.click(screen.getByRole('button', { name: 'Confirm' }));

    expect(await screen.findByText(/Another administrator updated encryption settings first/)).toBeInTheDocument();
    expect(await screen.findByText('Revision #5')).toBeInTheDocument();
  });

  it('disables an encrypted conversation with required reason', async () => {
    const user = userEvent.setup();
    const conv: E2eeConversationSummary = {
      conversationId: 'conv-1',
      members: [{ id: 'u1', displayName: 'An' }, { id: 'u2', displayName: 'Binh' }],
      e2eeEnabled: true,
      e2eeVersion: 2,
      encryptedMessageCount: 42,
      createdAt: '2026-12-20T00:00:00Z',
      lastMessageAt: '2026-12-22T07:00:00Z',
    };
    apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'admin-1', role: 'ADMIN', displayName: 'Root' });
      }
      if (path === '/api/v1/admin/e2ee') return Promise.resolve(snapshot());
      if (path.startsWith('/api/v1/admin/e2ee/conversations?')) {
        return Promise.resolve(convPage([conv]));
      }
      if (path === '/api/v1/admin/e2ee/conversations/conv-1/disable' && opts?.method === 'POST') {
        return Promise.resolve(undefined);
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });

    renderPage();
    expect(await screen.findByText('An · Binh')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Disable E2EE' }));
    await user.type(await screen.findByLabelText(/Reason/i), 'Emergency incident');
    await user.click(screen.getByRole('button', { name: 'Confirm' }));

    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/e2ee/conversations/conv-1/disable', {
        method: 'POST',
        body: { reason: 'Emergency incident' },
      }),
    );
    expect(await screen.findByText('Encryption disabled for conversation')).toBeInTheDocument();
  });
});
