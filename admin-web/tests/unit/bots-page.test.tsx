import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import BotsPage from '../../src/pages/BotsPage';
import { I18nProvider } from '../../src/i18n';
import { en as EN_STRINGS } from '../../src/locales/en';
import VI_STRINGS from '../../src/locales/vi';
import { SessionProvider } from '../../src/auth';
import { ADMIN_NAV, ROUTE_BLURBS, ROUTE_TITLES } from '../../src/lib/navigation';
import { ApiException, stepUpPurposeFor, type AdminBotDetail, type AdminBotPage } from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;
const adminMe = { userId: 'admin-1', role: 'ADMIN', displayName: 'Root' };
const moderatorMe = { userId: 'mod-1', role: 'MODERATOR', displayName: 'Mod' };
const BOT_ID = '11111111-1111-4111-8111-111111111111';

function LocationProbe() {
  const location = useLocation();
  return <span data-testid="location">{location.pathname + location.search}</span>;
}

const externalBot: AdminBotPage['items'][number] = {
  id: BOT_ID,
  username: 'alpha_bot',
  displayName: 'Alpha Bot',
  description: 'Answers support questions',
  kind: 'EXTERNAL',
  enabled: true,
  adminDisabled: false,
  deleted: false,
  adminDisabledAt: null,
  adminDisabledReason: null,
  ownerId: 'owner-1',
  ownerDisplayName: 'Owner One',
  ownerEmail: 'owner@example.test',
  createdAt: '2026-12-23T10:00:00Z',
  commandCount: 2,
  installCount: 3,
  credentialActive: true,
  credentialGeneration: 1,
  delivery: {
    mode: 'WEBHOOK',
    webhookEndpoint: 'https://bot.example.test/hook',
    secretConfigured: true,
    pendingUpdateCount: 2,
    inFlightUpdateCount: 0,
    lastSuccessAt: '2026-12-23T09:55:00Z',
    lastErrorAt: '2026-12-23T09:58:00Z',
    lastErrorCode: 'RECEIVER_TIMEOUT',
    nextRetryAt: '2026-12-23T10:05:00Z',
    generation: 4,
  },
};

const blockedBot: AdminBotPage['items'][number] = {
  ...externalBot,
  id: '22222222-2222-4222-8222-222222222222',
  username: 'blocked_bot',
  displayName: 'Blocked Bot',
  ownerId: 'owner-2',
  ownerDisplayName: 'Owner Two',
  ownerEmail: 'owner2@example.test',
  enabled: false,
  adminDisabled: true,
  adminDisabledAt: '2026-12-23T11:00:00Z',
  adminDisabledReason: 'Abuse investigation',
  credentialActive: false,
  credentialGeneration: 3,
  delivery: {
    ...externalBot.delivery,
    mode: 'POLLING',
    webhookEndpoint: null,
    secretConfigured: false,
    pendingUpdateCount: 0,
    lastErrorAt: null,
    lastErrorCode: null,
  },
};

const listPage: AdminBotPage = {
  items: [externalBot, blockedBot],
  page: 0,
  size: 25,
  total: 2,
  hasMore: false,
  summary: {
    total: 4,
    builtin: 2,
    external: 2,
    enabled: 2,
    disabled: 0,
    adminDisabled: 1,
    deleted: 0,
    webhook: 1,
    polling: 3,
    pendingUpdates: 2,
    inFlightUpdates: 0,
    deliveryErrors: 1,
  },
};

const externalDetail: AdminBotDetail = {
  bot: externalBot,
  adminDisabledBy: null,
  adminDisabledByName: null,
  metadataVersion: 2,
  commands: [
    { command: 'help', description: 'Show help', usageSuffix: null, position: 0 },
    { command: 'ping', description: 'Ping the bot', usageSuffix: ' <text>', position: 1 },
  ],
};

const disabledDetail: AdminBotDetail = {
  ...externalDetail,
  bot: {
    ...externalBot,
    enabled: false,
    adminDisabled: true,
    adminDisabledAt: '2026-12-23T12:00:00Z',
    adminDisabledReason: 'Abuse investigation',
    delivery: { ...externalBot.delivery, pendingUpdateCount: 0 },
  },
  adminDisabledBy: 'admin-1',
  adminDisabledByName: 'Root',
};

const blockedDetail: AdminBotDetail = {
  bot: blockedBot,
  adminDisabledBy: 'admin-1',
  adminDisabledByName: 'Root',
  metadataVersion: 3,
  commands: [],
};

function mockApi(me: typeof adminMe | typeof moderatorMe = adminMe) {
  apiMock.mockReset();
  // Stateful disable so a polled list/detail after the action reflects the
  // server's new state instead of replaying the original fixture.
  let alphaDisabled = false;
  const currentAlpha = () => (alphaDisabled
    ? {
      ...externalBot,
      enabled: false,
      adminDisabled: true,
      adminDisabledAt: '2026-12-23T12:00:00Z',
      adminDisabledReason: 'Abuse investigation',
      delivery: { ...externalBot.delivery, pendingUpdateCount: 0 },
    }
    : externalBot);
  const currentDetail = (): AdminBotDetail => (alphaDisabled
    ? { ...disabledDetail, bot: { ...disabledDetail.bot, ...currentAlpha() } }
    : externalDetail);
  apiMock.mockImplementation((path: string, init?: RequestInit) => {
    if (path === '/api/v1/admin/me') return Promise.resolve(me);
    if (path.startsWith('/api/v1/admin/bots?')) {
      if (path.includes('status=ADMIN_DISABLED')) {
        return Promise.resolve({ ...listPage, items: [blockedBot], total: 1 });
      }
      return Promise.resolve({ ...listPage, items: [currentAlpha(), blockedBot] });
    }
    if (path === `/api/v1/admin/bots/${BOT_ID}`) return Promise.resolve(currentDetail());
    if (path === `/api/v1/admin/bots/${blockedBot.id}`) return Promise.resolve(blockedDetail);
    if (path === `/api/v1/admin/bots/${BOT_ID}/disable` && init?.method === 'POST') {
      alphaDisabled = true;
      return Promise.resolve(currentDetail());
    }
    return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
  });
}

function renderPage(entry = '/bots') {
  sessionStorage.setItem('admin.accessToken', 'tok');
  return render(
    <I18nProvider>
      <MemoryRouter initialEntries={[entry]}>
        <SessionProvider>
          <Routes>
            <Route path="/bots" element={<BotsPage />} />
            <Route path="/users" element={<div>users-page</div>} />
          </Routes>
          <LocationProbe />
        </SessionProvider>
      </MemoryRouter>
    </I18nProvider>,
  );
}

beforeEach(() => {
  localStorage.clear();
  sessionStorage.clear();
});

describe('BotsPage', () => {
  it('registers the admin-only Bots page in navigation, copy, and step-up mapping', () => {
    const nav = ADMIN_NAV.find((item) => item.to === '/bots');
    expect(nav).toMatchObject({ key: 'nav.bots', icon: 'bots', adminOnly: true });
    expect(ROUTE_TITLES['/bots']).toBe('nav.bots');
    expect(ROUTE_BLURBS['/bots']).toBe('page.bots');
    expect(EN_STRINGS['nav.bots']).toBe('Bots');
    expect(VI_STRINGS['nav.bots']).toBe('Bot');
    expect(EN_STRINGS['stepUp.purpose.BOT_GOVERNANCE']).toBeTruthy();
    expect(VI_STRINGS['stepUp.purpose.BOT_GOVERNANCE']).toBeTruthy();
    expect(stepUpPurposeFor('POST', `/api/v1/admin/bots/${BOT_ID}/disable`)).toBe('BOT_GOVERNANCE');
    expect(stepUpPurposeFor('POST', `/api/v1/admin/bots/${BOT_ID}/enable`)).toBe('BOT_GOVERNANCE');
    expect(stepUpPurposeFor('POST', `/api/v1/admin/bots/${BOT_ID}/revoke-credentials`))
      .toBe('BOT_GOVERNANCE');
    expect(stepUpPurposeFor('GET', `/api/v1/admin/bots/${BOT_ID}`)).toBeNull();
  });

  it('shows an administrator-only state to non-admin staff without calling bot routes', async () => {
    mockApi(moderatorMe);
    renderPage();
    expect(await screen.findByText('Administrator access required')).toBeInTheDocument();
    expect(screen.getByText('Bot governance is restricted to administrators.')).toBeInTheDocument();
    expect(apiMock.mock.calls.some(([path]) => String(path).startsWith('/api/v1/admin/bots')))
      .toBe(false);
  });

  it('renders summary cards, rows, and a deep-linked detail drawer with commands and delivery health', async () => {
    mockApi();
    const user = userEvent.setup();
    renderPage();
    expect(await screen.findByText('Alpha Bot')).toBeInTheDocument();
    expect(apiMock).toHaveBeenCalledWith(
      expect.stringContaining('/api/v1/admin/bots?page=0&size=25'),
    );

    const kpis = document.querySelector('.bot-kpis') as HTMLElement;
    expect(within(kpis).getByText('Total bots').closest('.bot-kpi')).toHaveTextContent('4');
    expect(within(kpis).getByText('Admin blocked').closest('.bot-kpi')).toHaveTextContent('1');
    expect(within(kpis).getByText('Delivery errors').closest('.bot-kpi')).toHaveTextContent('1');
    expect(within(kpis).getByText('Pending updates').closest('.bot-kpi')).toHaveTextContent('2');
    expect(screen.getAllByText('Webhook · 2 pending').length).toBeGreaterThanOrEqual(1);
    expect(screen.getByText('Last error: RECEIVER_TIMEOUT')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Owner One' })).toHaveAttribute(
      'href',
      '/users?userId=owner-1',
    );
    const alphaRow = screen.getByText('Alpha Bot').closest('tr') as HTMLElement;
    expect(within(alphaRow).getByText('@alpha_bot')).toBeInTheDocument();
    expect(within(alphaRow).getByText('3 installs · 2 commands')).toBeInTheDocument();
    await user.click(within(alphaRow).getByRole('button', { name: 'Inspect' }));
    const drawer = await screen.findByRole('dialog', { name: 'Alpha Bot' });
    expect(apiMock).toHaveBeenCalledWith(`/api/v1/admin/bots/${BOT_ID}`);
    expect(within(drawer).getByText('@alpha_bot · External')).toBeInTheDocument();
    expect(within(drawer).getByText('Answers support questions')).toBeInTheDocument();
    expect(within(drawer).getByText('owner@example.test')).toBeInTheDocument();
    expect(within(drawer).getByText('/ping <text>')).toBeInTheDocument();
    expect(within(drawer).getByText('Ping the bot')).toBeInTheDocument();
    expect(within(drawer).getByText('https://bot.example.test/hook')).toBeInTheDocument();
    expect(within(drawer).getAllByText(/RECEIVER_TIMEOUT/).length).toBeGreaterThanOrEqual(1);
    expect(within(drawer).getByRole('button', { name: 'Disable bot' })).toBeInTheDocument();
    expect(within(drawer).getByRole('button', { name: 'Revoke credentials' })).toBeInTheDocument();
    expect(screen.getByTestId('location')).toHaveTextContent(`/bots?bot=${BOT_ID}`);
  });

  it('shows the error state instead of previous rows when a new filter fails', async () => {
    const user = userEvent.setup();
    let failBlocked = false;
    apiMock.mockReset();
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(adminMe);
      if (path.startsWith('/api/v1/admin/bots?')) {
        if (failBlocked && path.includes('status=ADMIN_DISABLED')) {
          return Promise.reject(new ApiException(500, 'X', 'boom'));
        }
        if (path.includes('status=ADMIN_DISABLED')) {
          return Promise.resolve({ ...listPage, items: [blockedBot], total: 1 });
        }
        return Promise.resolve(listPage);
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });
    renderPage();
    expect(await screen.findByText('Alpha Bot')).toBeInTheDocument();

    failBlocked = true;
    await user.selectOptions(screen.getByLabelText('Status'), 'ADMIN_DISABLED');
    expect(await screen.findByText('Something went wrong')).toBeInTheDocument();
    expect(screen.queryByText('Alpha Bot')).toBeNull();
    expect(screen.getByRole('button', { name: 'Retry' })).toBeInTheDocument();
  });

  it('ignores stale delivery errors on polling bots and warns on secretless webhooks', async () => {
    const pollingWithStaleError: AdminBotPage['items'][number] = {
      ...externalBot,
      id: '33333333-3333-4333-8333-333333333333',
      username: 'polling_stale_bot',
      displayName: 'Polling Stale Bot',
      delivery: {
        ...externalBot.delivery,
        mode: 'POLLING',
        webhookEndpoint: null,
        secretConfigured: false,
      },
    };
    const secretlessWebhook: AdminBotPage['items'][number] = {
      ...externalBot,
      id: '44444444-4444-4444-8444-444444444444',
      username: 'paused_hook_bot',
      displayName: 'Paused Hook Bot',
      delivery: {
        ...externalBot.delivery,
        mode: 'WEBHOOK',
        webhookEndpoint: 'https://paused.example.test/hook',
        secretConfigured: false,
        lastErrorAt: null,
        lastErrorCode: null,
      },
    };
    apiMock.mockImplementation(async (path: string) => {
      if (path === '/api/v1/admin/me') return adminMe;
      if (path.startsWith('/api/v1/admin/bots?')) {
        return { ...listPage, items: [pollingWithStaleError, secretlessWebhook], total: 2 };
      }
      if (path === `/api/v1/admin/bots/${secretlessWebhook.id}`) {
        return { ...externalDetail, bot: secretlessWebhook };
      }
      throw new Error(`Unexpected ${path}`);
    });

    const user = userEvent.setup();
    renderPage();
    expect(await screen.findByText('Polling Stale Bot')).toBeInTheDocument();
    const pollingRow = screen.getByText('Polling Stale Bot').closest('tr') as HTMLElement;
    expect(within(pollingRow).queryByText(/Last error:/)).not.toBeInTheDocument();

    const pausedRow = screen.getByText('Paused Hook Bot').closest('tr') as HTMLElement;
    await user.click(within(pausedRow).getByRole('button', { name: 'Inspect' }));
    const drawer = await screen.findByRole('dialog', { name: 'Paused Hook Bot' });
    expect(within(drawer).getByText('Webhook delivery is paused (fail-closed) until a signing secret is set.')).toBeInTheDocument();
  });

  it('filters by admin-blocked status and applies an audited, reasoned disable action', async () => {
    mockApi();
    const user = userEvent.setup();
    renderPage('/bots?status=ADMIN_DISABLED');
    expect(await screen.findByText('Blocked Bot')).toBeInTheDocument();
    expect(screen.queryByText('Alpha Bot')).toBeNull();
    expect(apiMock).toHaveBeenCalledWith(
      expect.stringContaining('/api/v1/admin/bots?status=ADMIN_DISABLED&page=0&size=25'),
    );

    let blockedRow = screen.getByText('Blocked Bot').closest('tr') as HTMLElement;
    await user.click(within(blockedRow).getByRole('button', { name: 'Inspect' }));
    let drawer = await screen.findByRole('dialog', { name: 'Blocked Bot' });
    expect(within(drawer).getByText('Administrative block')).toBeInTheDocument();
    expect(within(drawer).getByText('Abuse investigation')).toBeInTheDocument();
    expect(within(drawer).getByText('Root')).toBeInTheDocument();
    expect(within(drawer).getByRole('button', { name: 'Enable bot' })).toBeInTheDocument();
    expect(within(drawer).queryByRole('button', { name: 'Revoke credentials' })).toBeNull();
    await user.click(within(drawer).getByRole('button', { name: 'Close' }));

    await user.click(screen.getByRole('button', { name: 'Clear filters' }));
    expect(await screen.findByText('Alpha Bot')).toBeInTheDocument();
    blockedRow = screen.getByText('Alpha Bot').closest('tr') as HTMLElement;
    await user.click(within(blockedRow).getByRole('button', { name: 'Inspect' }));
    drawer = await screen.findByRole('dialog', { name: 'Alpha Bot' });
    await user.click(within(drawer).getByRole('button', { name: 'Disable bot' }));

    const dialog = await screen.findByRole('alertdialog', { name: 'Disable @alpha_bot?' });
    const confirm = within(dialog).getByRole('button', { name: 'Confirm' });
    await user.click(confirm);
    expect(within(dialog).getByRole('alert')).toHaveTextContent('A reason is required');
    expect(apiMock.mock.calls.some(([path]) => String(path).endsWith('/disable'))).toBe(false);

    const reason = within(dialog).getByLabelText('Reason *');
    await user.type(reason, 'Abuse investigation');
    await user.click(confirm);

    await waitFor(() => {
      expect(apiMock).toHaveBeenCalledWith(
        `/api/v1/admin/bots/${BOT_ID}/disable`,
        expect.objectContaining({
          method: 'POST',
          body: { reason: 'Abuse investigation' },
        }),
      );
    });
    expect(await screen.findByText('Bot @alpha_bot disabled')).toBeInTheDocument();
    expect(screen.queryByRole('alertdialog')).toBeNull();
    const updatedDrawer = await screen.findByRole('dialog', { name: 'Alpha Bot' });
    await waitFor(() => {
      expect(within(updatedDrawer).getByRole('button', { name: 'Enable bot' })).toBeInTheDocument();
    });
    expect(within(updatedDrawer).getByText('Administrative block')).toBeInTheDocument();
  });

  it('keeps the confirmation dialog open with a localized error when an action fails', async () => {
    mockApi();
    const user = userEvent.setup();
    const base = apiMock.getMockImplementation() as (path: string, init?: RequestInit) => Promise<unknown>;
    apiMock.mockImplementation((path: string, init?: RequestInit) => {
      if (path === `/api/v1/admin/bots/${BOT_ID}/disable`) {
        return Promise.reject(new ApiException(403, 'NOT_ADMIN', 'Admin role required'));
      }
      return base(path, init);
    });
    renderPage();
    expect(await screen.findByText('Alpha Bot')).toBeInTheDocument();
    const row = screen.getByText('Alpha Bot').closest('tr') as HTMLElement;
    await user.click(within(row).getByRole('button', { name: 'Inspect' }));
    const drawer = await screen.findByRole('dialog', { name: 'Alpha Bot' });
    await user.click(within(drawer).getByRole('button', { name: 'Disable bot' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Disable @alpha_bot?' });
    await user.type(within(dialog).getByLabelText('Reason *'), 'Test');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(await within(dialog).findByRole('alert')).toHaveTextContent(
      'You do not have permission for this action',
    );
    expect(screen.getByRole('alertdialog', { name: 'Disable @alpha_bot?' })).toBeInTheDocument();
  });

  it('ignores stale detail and error state when the selected bot changes mid-mutation', async () => {
    mockApi();
    const user = userEvent.setup();
    let rejectDisable!: (err: unknown) => void;
    const base = apiMock.getMockImplementation() as (path: string, init?: RequestInit) => Promise<unknown>;
    apiMock.mockImplementation((path: string, init?: RequestInit) => {
      if (path === `/api/v1/admin/bots/${BOT_ID}/disable`) {
        return new Promise((_resolve, reject) => { rejectDisable = reject; });
      }
      return base(path, init);
    });
    renderPage(`/bots?bot=${BOT_ID}`);
    const drawer = await screen.findByRole('dialog', { name: 'Alpha Bot' });
    await user.click(within(drawer).getByRole('button', { name: 'Disable bot' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Disable @alpha_bot?' });
    await user.type(within(dialog).getByLabelText('Reason *'), 'Race check');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(rejectDisable).toBeTypeOf('function'));

    // Close the drawer (URL bot param cleared) before the mutation rejects.
    // While ConfirmDialog is open the Drawer is inert; fireEvent simulates the
    // URL-driven close (e.g. browser Back).
    fireEvent.click(within(drawer).getByRole('button', { name: 'Close', hidden: true }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    rejectDisable(new ApiException(403, 'NOT_ADMIN', 'denied'));

    // Reopen the drawer for a fresh state; no stale error alert should leak in.
    await user.click(within(screen.getByText('Alpha Bot').closest('tr') as HTMLElement).getByRole('button', { name: 'Inspect' }));
    const reopened = await screen.findByRole('dialog', { name: 'Alpha Bot' });
    await user.click(within(reopened).getByRole('button', { name: 'Disable bot' }));
    expect(within(await screen.findByRole('alertdialog')).queryByRole('alert')).toBeNull();
  });

  it('refreshes the open drawer with the list poll and keeps the last good detail on a failed refresh', async () => {
    Object.defineProperty(document, 'visibilityState', { configurable: true, get: () => 'visible' });
    try {
      mockApi();
      const user = userEvent.setup();
      let detail: AdminBotDetail = externalDetail;
      let failDetail = false;
      let detailCalls = 0;
      let list: AdminBotPage = listPage;
      const base = apiMock.getMockImplementation() as (path: string, init?: RequestInit) => Promise<unknown>;
      apiMock.mockImplementation((path: string, init?: RequestInit) => {
        if (path.startsWith('/api/v1/admin/bots?')) return Promise.resolve(list);
        if (path === `/api/v1/admin/bots/${BOT_ID}`) {
          detailCalls += 1;
          if (failDetail) return Promise.reject(new ApiException(503, 'DOWN', 'down'));
          return Promise.resolve(detail);
        }
        return base(path, init);
      });
      renderPage();
      expect(await screen.findByText('Alpha Bot')).toBeInTheDocument();
      const alphaRow = screen.getByText('Alpha Bot').closest('tr') as HTMLElement;
      await user.click(within(alphaRow).getByRole('button', { name: 'Inspect' }));
      const drawer = await screen.findByRole('dialog', { name: 'Alpha Bot' });
      expect(await within(drawer).findByRole('button', { name: 'Disable bot' })).toBeInTheDocument();
      const callsAfterOpen = detailCalls;

      // Another admin blocks the bot and revokes its credential: the list poll
      // refreshes both the list and the open drawer's badges/actions.
      detail = {
        ...disabledDetail,
        bot: { ...disabledDetail.bot, credentialActive: false, credentialGeneration: 3 },
      };
      list = {
        ...listPage,
        items: [
          {
            ...externalBot,
            enabled: false,
            adminDisabled: true,
            adminDisabledAt: '2026-12-23T12:00:00Z',
            adminDisabledReason: 'Abuse investigation',
            credentialActive: false,
            credentialGeneration: 3,
          },
          blockedBot,
        ],
      };
      act(() => {
        document.dispatchEvent(new Event('visibilitychange'));
      });
      await waitFor(() => expect(within(drawer).getByRole('button', { name: 'Enable bot' })).toBeInTheDocument());
      expect(detailCalls).toBeGreaterThan(callsAfterOpen);
      expect(within(drawer).queryByRole('button', { name: 'Disable bot' })).toBeNull();
      expect(within(drawer).queryByRole('button', { name: 'Revoke credentials' })).toBeNull();
      expect(within(drawer).getByText('Administrative block')).toBeInTheDocument();
      expect(within(drawer).getAllByText('Revoked or missing').length).toBeGreaterThanOrEqual(1);

      // A transient failure during the background refresh keeps the drawer
      // usable and offers an inline retry instead of wiping it.
      failDetail = true;
      const callsBeforeFailure = detailCalls;
      act(() => {
        document.dispatchEvent(new Event('visibilitychange'));
      });
      await waitFor(() => expect(detailCalls).toBeGreaterThan(callsBeforeFailure));
      expect(await within(drawer).findByRole('button', { name: 'Retry' })).toBeInTheDocument();
      expect(within(drawer).getByRole('button', { name: 'Enable bot' })).toBeInTheDocument();
      expect(within(drawer).queryByRole('button', { name: 'Disable bot' })).toBeNull();
    } finally {
      delete (document as unknown as Record<string, unknown>).visibilityState;
    }
  });
});
