import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import OverviewPage from '../../src/pages/OverviewPage';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider } from '../../src/auth';
import { ApiException, type E2eeAdminSnapshot, type Overview } from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;

const overview = (over: Partial<Overview> = {}): Overview => ({
  kpis: {
    registrationsToday: 12,
    dau: 345,
    wau: 2100,
    messagesToday: 9876,
    activeCalls: 3,
    databaseBytes: 2 * 1024 * 1024,
    uploadsBytes: 512 * 1024,
    pendingAlerts: 7,
    errorRate: 0.015,
    queue: {
      depth: 4,
      dropped: 2,
      scanned: 300,
      alertsCreated: 7,
      enabled: true,
      dryRun: false,
    },
    contentSafetyQueue: {
      depth: 2,
      dropped: 1,
      scanned: 50,
      signalsChanged: 3,
      failures: 0,
      enabled: true,
      dryRun: false,
    },
    openSafetyReports: 3,
    openFeedReports: 2,
    overdueReports: 1,
    activeContentSignals: 5,
    activeSafetySignals: 4,
  },
  days: 14,
  series: [
    { date: '2026-11-04', registrations: 3, messages: 400 },
    { date: '2026-11-05', registrations: 9, messages: 650 },
  ],
  generatedAt: '2026-11-17T08:00:00Z',
  ...over,
});

const renderPage = () =>
  render(
    <MemoryRouter>
      <I18nProvider>
        <OverviewPage />
      </I18nProvider>
    </MemoryRouter>,
  );

const tile = (label: string) =>
  screen.getByText(label).closest('.kpi') as HTMLElement;

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
});

describe('OverviewPage', () => {
  it('renders KPI tiles with formatted values and resolved labels', async () => {
    apiMock.mockResolvedValue(overview());
    const { container } = renderPage();

    expect(await screen.findByText('Signups today')).toBeInTheDocument();
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/overview');
    expect(tile('Signups today')).toHaveTextContent('12');
    expect(tile('Active today')).toHaveTextContent('345');
    expect(tile('Messages today')).toHaveTextContent('9,876');
    expect(tile('Open alerts')).toHaveTextContent('7');
    // bytes and rates are formatted, not raw numbers
    expect(tile('Database')).toHaveTextContent('2.0 MB');
    expect(tile('Uploads')).toHaveTextContent('512.0 KB');
    expect(tile('5xx since restart')).toHaveTextContent('1.50%');
    // queue depth uses the interpolated detail string
    expect(tile('Scan queue')).toHaveTextContent('4');
    expect(tile('Scan queue')).toHaveTextContent('2 dropped / 300 scanned');
    expect(tile('Content safety queue')).toHaveTextContent('2');
    expect(tile('Content safety queue')).toHaveTextContent('1 dropped / 50 scanned / 0 failed');
    expect(tile('Open safety reports')).toHaveTextContent('3');
    expect(tile('Open safety reports')).toHaveAttribute('href', '/reports');
    expect(tile('Open feed reports')).toHaveTextContent('2');
    expect(tile('Open feed reports')).toHaveAttribute('href', '/feed');
    expect(tile('Overdue reports (>24h)')).toHaveTextContent('1');
    expect(tile('Overdue reports (>24h)')).toHaveAttribute('href', '/reports?overdue=true');
    expect(tile('Active content signals (7d)')).toHaveTextContent('5');
    expect(tile('Active safety signals (7d)')).toHaveTextContent('4');
    // Linked KPI arrows stay glued to the label's last word on narrow tiles
    // (no-break space) so "→" never wraps onto a line by itself, and remain
    // decorative for assistive tech.
    const arrow = within(tile('Open safety reports')).getByText('→', { exact: false });
    expect(arrow).toHaveAttribute('aria-hidden', 'true');
    expect(arrow.textContent).toBe('\u00A0→');
    // i18n keys are resolved, not leaked raw
    expect(container.textContent).not.toMatch(/\b(kpi|chart|common)\.[a-z]/);
  });

  it('groups four headline KPIs above the compact counter strip while keeping all 16 metrics', async () => {
    apiMock.mockResolvedValue(overview());
    const { container } = renderPage();

    expect(await screen.findByText('Signups today')).toBeInTheDocument();
    const headline = container.querySelector('.overview-headline') as HTMLElement;
    const counters = container.querySelector('.overview-counters') as HTMLElement;
    expect(headline).not.toBeNull();
    expect(counters).not.toBeNull();
    expect(headline.querySelectorAll(':scope > .kpi')).toHaveLength(4);
    expect(counters.querySelectorAll(':scope > .kpi')).toHaveLength(12);
    for (const label of ['Signups today', 'Active today', 'Messages today', 'Open alerts']) {
      expect(headline).toHaveTextContent(label);
    }
    expect(headline).not.toHaveTextContent('Active 7 days');
    for (const label of ['Active 7 days', 'Database', 'Content safety queue']) {
      expect(counters).toHaveTextContent(label);
    }
    // Every tile is still rendered exactly once, with the intended weight class.
    expect(container.querySelectorAll('.overview-metrics .kpi')).toHaveLength(16);
    for (const tileEl of Array.from(headline.querySelectorAll(':scope > .kpi'))) {
      expect(tileEl).toHaveClass('kpi-hero');
      expect(tileEl).not.toHaveClass('kpi-compact');
    }
    for (const tileEl of Array.from(counters.querySelectorAll(':scope > .kpi'))) {
      expect(tileEl).toHaveClass('kpi-compact');
      expect(tileEl).not.toHaveClass('kpi-hero');
    }
    // Linked tiles keep their deep links inside whichever group they land in.
    expect(tile('Open alerts').closest('a')).toHaveAttribute('href', '/alerts');
    expect(tile('Open safety reports').closest('a')).toHaveAttribute('href', '/reports');
    expect(tile('Open safety reports')).toHaveClass('kpi-compact', 'kpi-link');
  });

  it('keeps the four headline KPIs and a shorter counter strip on older servers without optional metrics', async () => {
    const legacy = overview();
    delete legacy.kpis.openSafetyReports;
    delete legacy.kpis.openFeedReports;
    delete legacy.kpis.overdueReports;
    delete legacy.kpis.activeContentSignals;
    delete legacy.kpis.activeSafetySignals;
    apiMock.mockResolvedValue(legacy);
    const { container } = renderPage();

    expect(await screen.findByText('Signups today')).toBeInTheDocument();
    expect(container.querySelectorAll('.overview-headline > .kpi')).toHaveLength(4);
    expect(container.querySelectorAll('.overview-counters > .kpi')).toHaveLength(7);
    expect(container.querySelectorAll('.overview-metrics .kpi')).toHaveLength(11);
  });

  it('omits the workload KPI tiles when an older server does not return them', async () => {
    const legacy = overview();
    delete legacy.kpis.openSafetyReports;
    delete legacy.kpis.openFeedReports;
    delete legacy.kpis.overdueReports;
    delete legacy.kpis.activeContentSignals;
    delete legacy.kpis.activeSafetySignals;
    apiMock.mockResolvedValue(legacy);
    renderPage();

    expect(await screen.findByText('Open alerts')).toBeInTheDocument();
    for (const label of [
      'Open safety reports',
      'Open feed reports',
      'Overdue reports (>24h)',
      'Active content signals (7d)',
      'Active safety signals (7d)',
    ]) {
      expect(screen.queryByText(label)).toBeNull();
    }
  });

  it('keeps the newest E2EE snapshot when admin requests resolve out of order', async () => {
    sessionStorage.setItem('admin.accessToken', 'tok');
    const pending: Array<(snap: E2eeAdminSnapshot) => void> = [];
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'admin-1', role: 'ADMIN', displayName: 'Root' });
      }
      if (path === '/api/v1/admin/overview') return Promise.resolve(overview());
      if (path === '/api/v1/admin/e2ee') {
        return new Promise<E2eeAdminSnapshot>((resolve) => { pending.push(resolve); });
      }
      return Promise.reject(new Error(`unstubbed ${path}`));
    });
    const snapshot = (devices: number, chats: number): E2eeAdminSnapshot => ({
      settings: {
        revision: 1,
        activationEnabled: false,
        activationOverride: null,
        envActivationDefault: false,
        requireV2: false,
        settingsUiEnabled: false,
        settingsUiOverride: null,
        maxActiveDevices: 10,
        updatedBy: null,
        updatedAt: null,
      },
      overview: {
        activeDevices: devices,
        v2CapableDevices: devices,
        revokedDevices: 0,
        usersWithActiveDevice: devices,
        enabledConversations: chats,
        v2Conversations: chats,
        v1Conversations: 0,
        overCapUsers: 0,
      },
    });
    render(
      <MemoryRouter>
        <I18nProvider>
          <SessionProvider>
            <OverviewPage />
          </SessionProvider>
        </I18nProvider>
      </MemoryRouter>,
    );

    expect(await screen.findByText('Signups today')).toBeInTheDocument();
    await waitFor(() => expect(pending).toHaveLength(1));
    fireEvent.click(screen.getByRole('button', { name: 'Refresh' }));
    await waitFor(() => expect(pending).toHaveLength(2));

    await act(async () => {
      pending[1](snapshot(5, 2));
    });
    expect(await screen.findByText('5 active devices · 2 encrypted chats')).toBeInTheDocument();
    await act(async () => {
      pending[0](snapshot(99, 88));
    });
    await waitFor(() => expect(screen.queryByText(/99 active devices/)).toBeNull());
    expect(screen.getByText('5 active devices · 2 encrypted chats')).toBeInTheDocument();
  });

  it('keeps the last good E2EE card when an E2EE refresh fails', async () => {
    sessionStorage.setItem('admin.accessToken', 'tok');
    let failE2ee = false;
    const snapshot: E2eeAdminSnapshot = {
      settings: {
        revision: 1,
        activationEnabled: true,
        activationOverride: null,
        envActivationDefault: true,
        requireV2: false,
        settingsUiEnabled: false,
        settingsUiOverride: null,
        maxActiveDevices: 10,
        updatedBy: null,
        updatedAt: null,
      },
      overview: {
        activeDevices: 5,
        v2CapableDevices: 5,
        revokedDevices: 0,
        usersWithActiveDevice: 4,
        enabledConversations: 2,
        v2Conversations: 2,
        v1Conversations: 0,
        overCapUsers: 0,
      },
    };
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'admin-1', role: 'ADMIN', displayName: 'Root' });
      }
      if (path === '/api/v1/admin/overview') return Promise.resolve(overview());
      if (path === '/api/v1/admin/e2ee') {
        return failE2ee
          ? Promise.reject(new ApiException(503, 'DOWN', 'down'))
          : Promise.resolve(snapshot);
      }
      return Promise.reject(new Error(`unstubbed ${path}`));
    });
    render(
      <MemoryRouter>
        <I18nProvider>
          <SessionProvider>
            <OverviewPage />
          </SessionProvider>
        </I18nProvider>
      </MemoryRouter>,
    );
    expect(await screen.findByText('5 active devices · 2 encrypted chats')).toBeInTheDocument();

    failE2ee = true;
    fireEvent.click(screen.getByRole('button', { name: 'Refresh' }));
    await waitFor(() =>
      expect(apiMock.mock.calls.filter(([p]) => p === '/api/v1/admin/e2ee')).toHaveLength(2),
    );
    await act(async () => {
      for (let i = 0; i < 6; i += 1) await Promise.resolve();
    });
    expect(screen.getByText('5 active devices · 2 encrypted chats')).toBeInTheDocument();
    expect(screen.getByText('End-to-end encryption')).toBeInTheDocument();
  });

  it('deep-links the open-alerts KPI to /alerts while keeping the tile look', async () => {
    apiMock.mockResolvedValue(overview());
    renderPage();
    const tileEl = await screen.findByText('Open alerts');
    const link = tileEl.closest('a');
    expect(link).not.toBeNull();
    expect(link).toHaveAttribute('href', '/alerts');
    expect(link).toHaveClass('card', 'kpi', 'kpi-link');
    expect(link).toHaveTextContent('7');
    // other tiles stay plain cards
    expect(tile('Signups today').closest('a')).toBeNull();
  });

  it('switches the series window between 7, 30 and 90 days', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(overview({ days: 30 }));
    renderPage();
    await screen.findByText('Signups today');

    expect(screen.getByRole('button', { name: '7 days' })).toHaveAttribute('aria-pressed', 'true');
    await user.click(screen.getByRole('button', { name: '30 days' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/overview?days=30'),
    );
    expect(screen.getByRole('button', { name: '30 days' })).toHaveAttribute('aria-pressed', 'true');
    await user.click(screen.getByRole('button', { name: '90 days' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/overview?days=90'),
    );
  });

  it('renders the two series charts', async () => {
    apiMock.mockResolvedValue(overview());
    renderPage();
    expect(await screen.findByRole('img', { name: 'Signups' })).toBeInTheDocument();
    expect(screen.getByRole('img', { name: 'Messages' })).toBeInTheDocument();
  });

  it('marks a disabled queue and dry-run mode', async () => {
    apiMock.mockResolvedValue(
      overview({
        kpis: {
          ...overview().kpis,
          queue: { depth: 0, dropped: 0, scanned: 0, alertsCreated: 0, enabled: false, dryRun: true },
          contentSafetyQueue: {
            depth: 0,
            dropped: 0,
            scanned: 0,
            signalsChanged: 0,
            failures: 0,
            enabled: false,
            dryRun: true,
          },
        },
      }),
    );
    renderPage();
    expect(await screen.findByText('Scan queue')).toBeInTheDocument();
    expect(tile('Scan queue')).toHaveTextContent('off');
    expect(tile('Content safety queue')).toHaveTextContent('off');
    expect(tile('Open alerts')).toHaveTextContent('dry-run');
  });

  it('shows an error block and retries', async () => {
    const user = userEvent.setup();
    apiMock.mockRejectedValueOnce(new ApiException(500, 'X', 'boom'));
    renderPage();
    expect(await screen.findByRole('alert')).toHaveTextContent('NexaChat could not complete the request. Try again in a moment.');
    apiMock.mockResolvedValueOnce(overview());
    await user.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('Signups today')).toBeInTheDocument();
  });

  it('keeps the range selector usable when switching range fails', async () => {
    const user = userEvent.setup();
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/overview' || path === '/api/v1/admin/overview?days=7') {
        return Promise.resolve(overview());
      }
      if (path === '/api/v1/admin/overview?days=30') {
        return Promise.reject(new ApiException(500, 'X', 'boom'));
      }
      return Promise.reject(new ApiException(500, 'X', 'boom'));
    });
    renderPage();
    expect(await screen.findByText('Signups today')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: '30 days' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'NexaChat could not complete the request. Try again in a moment.',
    );
    expect(screen.queryByText('Signups today')).toBeNull();

    // The failed range must not trap the operator: switching back recovers.
    await user.click(screen.getByRole('button', { name: '7 days' }));
    expect(await screen.findByText('Signups today')).toBeInTheDocument();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('shows busy feedback on Retry and disables it while the initial load retries', async () => {
    const user = userEvent.setup();
    apiMock.mockRejectedValueOnce(new ApiException(500, 'X', 'boom'));
    renderPage();
    const retry = await screen.findByRole('button', { name: 'Retry' });
    expect(retry).toBeEnabled();

    let resolveRetry!: (value: Overview) => void;
    apiMock.mockImplementationOnce(
      () => new Promise<Overview>((resolve) => { resolveRetry = resolve; }),
    );
    await user.click(retry);

    expect(retry).toBeDisabled();
    expect(retry.closest('.error-block')).toHaveAttribute('aria-busy', 'true');

    await act(async () => {
      resolveRetry(overview());
    });
    expect(await screen.findByText('Signups today')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Retry' })).not.toBeInTheDocument();
  });

  it('keeps server codes and messages out of the localized reload error', async () => {
    localStorage.setItem('admin.lang', 'vi');
    apiMock.mockRejectedValueOnce(new ApiException(400, 'UNRECOGNIZED_FIXTURE_CODE', 'Internal fixture text'));
    renderPage();

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('Hãy kiểm tra thông tin đã nhập rồi thử lại.');
    expect(alert).not.toHaveTextContent(/UNRECOGNIZED_FIXTURE_CODE|Internal fixture text|400/);
    expect(screen.getByRole('button', { name: 'Thử lại' })).toBeEnabled();
  });
});

// jsdom keeps visibilityState on the prototype; shadow it per test so the
// polling tests can flip the tab between visible and hidden.
const setVisibility = (state: 'visible' | 'hidden') => {
  Object.defineProperty(document, 'visibilityState', {
    configurable: true,
    get: () => state,
  });
};

describe('OverviewPage live refresh', () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
    delete (document as unknown as Record<string, unknown>).visibilityState;
  });

  it('polls the overview endpoint every 60 seconds while visible', async () => {
    apiMock.mockResolvedValue(overview());
    renderPage();
    await act(async () => {});
    expect(apiMock).toHaveBeenCalledTimes(1);
    await act(async () => {
      vi.advanceTimersByTime(60_000);
    });
    expect(apiMock).toHaveBeenCalledTimes(2);
    await act(async () => {
      vi.advanceTimersByTime(120_000);
    });
    expect(apiMock).toHaveBeenCalledTimes(4);
    expect(apiMock).toHaveBeenLastCalledWith('/api/v1/admin/overview');
  });

  it('pauses polling while the tab is hidden and refreshes on return', async () => {
    apiMock.mockResolvedValue(overview());
    renderPage();
    await act(async () => {});
    expect(apiMock).toHaveBeenCalledTimes(1);
    setVisibility('hidden');
    await act(async () => {
      vi.advanceTimersByTime(300_000);
    });
    expect(apiMock).toHaveBeenCalledTimes(1);
    setVisibility('visible');
    await act(async () => {
      fireEvent(document, new Event('visibilitychange'));
    });
    expect(apiMock).toHaveBeenCalledTimes(2);
  });

  it('keeps the last good data when a poll fails and recovers on retry', async () => {
    apiMock.mockResolvedValueOnce(overview());
    renderPage();
    await act(async () => {});
    expect(screen.getByText('Signups today')).toBeInTheDocument();
    apiMock.mockRejectedValueOnce(new ApiException(500, 'X', 'boom'));
    await act(async () => {
      vi.advanceTimersByTime(60_000);
    });
    expect(apiMock).toHaveBeenCalledTimes(2);
    // stale data stays on screen; the error block does not replace it
    expect(screen.getByText('Signups today')).toBeInTheDocument();
    expect(screen.getByRole('alert')).toBeInTheDocument();
    expect(screen.getByText(/Refresh failed/)).toBeInTheDocument();
    // the manual refresh button is the retry affordance
    apiMock.mockResolvedValueOnce(
      overview({ kpis: { ...overview().kpis, registrationsToday: 20 } }),
    );
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'Refresh' }));
    });
    expect(apiMock).toHaveBeenCalledTimes(3);
    expect(tile('Signups today')).toHaveTextContent('20');
    expect(screen.queryByText(/Refresh failed/)).not.toBeInTheDocument();
  });

  it('refresh button triggers an immediate fetch', async () => {
    apiMock.mockResolvedValue(overview());
    renderPage();
    await act(async () => {});
    expect(apiMock).toHaveBeenCalledTimes(1);
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'Refresh' }));
    });
    expect(apiMock).toHaveBeenCalledTimes(2);
    expect(apiMock).toHaveBeenLastCalledWith('/api/v1/admin/overview');
  });

  it('shows when the data was last updated', async () => {
    apiMock.mockResolvedValue(overview());
    renderPage();
    await act(async () => {});
    expect(screen.getByText(/^Updated /)).toBeInTheDocument();
  });

  it('formats the updated stamp in the app locale, not the browser locale', async () => {
    localStorage.setItem('admin.lang', 'vi');
    apiMock.mockResolvedValue(overview());
    renderPage();
    await act(async () => {});
    const stamp = screen.getByText(/^Cập nhật /);
    // vi-VN has no AM/PM marker; the browser-locale fallback would render one
    expect(stamp.textContent).not.toMatch(/[AP]M/);
    expect(stamp.textContent).toMatch(/^Cập nhật \d{1,2}:\d{2}$/);
  });
});

describe('OverviewPage trend chips', () => {
  it('renders delta chips vs yesterday on the signups and messages tiles', async () => {
    apiMock.mockResolvedValue(overview());
    renderPage();
    // series is [3, 9] so yesterday is 3: signups 12 -> +9, messages 9876 vs 400 -> +9,476
    expect(await screen.findByText('Signups today')).toBeInTheDocument();
    expect(tile('Signups today').querySelector('.chip.success')).toHaveTextContent('+9');
    expect(tile('Messages today').querySelector('.chip.success')).toHaveTextContent('+9,476');
  });

  it('renders a negative delta with the down tone', async () => {
    apiMock.mockResolvedValue(
      overview({ kpis: { ...overview().kpis, registrationsToday: 1 } }),
    );
    renderPage();
    expect(await screen.findByText('Signups today')).toBeInTheDocument();
    expect(tile('Signups today').querySelector('.chip.critical')).toHaveTextContent('-2');
  });

  it('renders no delta chip when the series is too short', async () => {
    apiMock.mockResolvedValue(
      overview({ series: [{ date: '2026-11-17', registrations: 12, messages: 9876 }] }),
    );
    renderPage();
    expect(await screen.findByText('Signups today')).toBeInTheDocument();
    expect(tile('Signups today').querySelector('.chip')).toBeNull();
    expect(tile('Messages today').querySelector('.chip')).toBeNull();
  });

  it('renders a single-point sparkline circle and shows zero max on flat-zero series', async () => {
    apiMock.mockResolvedValue(
      overview({ series: [{ date: '2026-11-17', registrations: 0, messages: 0 }] }),
    );
    renderPage();
    expect(await screen.findByText('Signups today')).toBeInTheDocument();
    const spark = document.querySelector('svg.spark');
    expect(spark?.querySelector('circle')).not.toBeNull();
    expect(spark?.querySelector('title')?.textContent).toContain('0');
    expect(spark?.querySelector('title')?.textContent).not.toContain('0–1');
  });
});
