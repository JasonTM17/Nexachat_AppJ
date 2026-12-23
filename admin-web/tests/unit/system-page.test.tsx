import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import SystemPage from '../../src/pages/SystemPage';
import { I18nProvider } from '../../src/i18n';
import { ApiException, type RagStatsSnapshot, type SystemHealth } from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;

const health = (over: Partial<SystemHealth> = {}): SystemHealth => ({
  status: 'UP',
  checkedAt: '2026-11-17T08:00:00Z',
  uptimeSeconds: 190_000, // 2d 4h
  app: { name: 'nexachat', version: 'v1.2.101', build: 'abc1234def5' },
  storage: { provider: 'local', status: 'UP', detail: 'usable=63MiB', usableMiB: 63 },
  alertQueue: {
    depth: 1,
    dropped: 0,
    scanned: 300,
    alertsCreated: 7,
    optOutSkips: 2,
    failures: 0,
    enabled: true,
    dryRun: false,
  },
  contentSafetyQueue: {
    depth: 4,
    dropped: 1,
    scanned: 40,
    signalsChanged: 5,
    failures: 2,
    enabled: true,
    dryRun: true,
  },
  services: [
    { name: 'postgres', status: 'UP', detail: '12ms' },
    { name: 'redis', status: 'DEGRADED', detail: 'slow pings' },
    { name: 'scanner', status: 'FLAPPY', detail: '' },
  ],
  ...over,
});

const ragStats = (over: Partial<RagStatsSnapshot> = {}): RagStatsSnapshot => ({
  requests: 10,
  cacheHits: 4,
  notFound: 2,
  extractive: 3,
  llmCalls: 5,
  llmFallbackCalls: 1,
  llmFailures: 1,
  llmBulkheadRejections: 2,
  inputChars: 500,
  meanInputChars: 100,
  embeddingCalls: 7,
  embeddingFailures: 0,
  indexedMessages: 42,
  promptTokens: 1200,
  completionTokens: 300,
  totalTokens: 1500,
  totalLatencyMs: 2500,
  meanLatencyMs: 500,
  totalChunksRetrieved: 12,
  meanChunksRetrieved: 2.4,
  providerFirstRequests: 3,
  providerFirstRejected: 1,
  providerFirstAbstained: 1,
  providerFirstGroundingRejected: 0,
  providerFirstDegraded: 1,
  promptInjectionBlocked: 2,
  queryExpansionCalls: 4,
  queryExpansionFailures: 1,
  ...over,
});

const HEALTH_PATH = '/api/v1/admin/system/health';
const RAG_PATH = '/api/v1/admin/rag/stats';
const healthCalls = () =>
  apiMock.mock.calls.filter(([path]) => path === HEALTH_PATH).length;

const mockSuccess = (h: SystemHealth = health()) => {
  apiMock.mockImplementation((path: string) =>
    Promise.resolve(path === RAG_PATH ? ragStats() : h),
  );
};

const renderPage = () =>
  render(
    <I18nProvider>
      <SystemPage />
    </I18nProvider>,
  );

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
});

describe('SystemPage', () => {
  it('renders the status card, uptime and service list', async () => {
    mockSuccess();
    const { container } = renderPage();

    expect(await screen.findByText('Services')).toBeInTheDocument();
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/system/health');
    expect(screen.getByText('Status')).toBeInTheDocument();
    expect(screen.getByText('Uptime')).toBeInTheDocument();
    // 190_000s formats as days+hours
    expect(screen.getByText('2d 4h')).toBeInTheDocument();
    // service names and per-service statuses resolve through i18n
    expect(screen.getByText('postgres')).toBeInTheDocument();
    expect(screen.getByText('redis')).toBeInTheDocument();
    expect(screen.getByText('scanner')).toBeInTheDocument();
    expect(screen.getAllByText('UP').length).toBeGreaterThanOrEqual(2);
    expect(screen.getByText('Degraded')).toBeInTheDocument();
    // unknown service status must not render as healthy
    expect(screen.getByText('Unknown')).toBeInTheDocument();
    expect(screen.getByText('slow pings')).toBeInTheDocument();
    expect(container.textContent).not.toMatch(/\b(system|common)\.[a-z]/);
    expect(await screen.findByText('Tokens & latency')).toBeInTheDocument();
    expect(screen.getByText('Prompt tokens')).toBeInTheDocument();
    expect(screen.getByText('Prompt-injection blocked')).toBeInTheDocument();
    expect(screen.getByText('Provider-first requests')).toBeInTheDocument();
  });

  it('renders app version, build, provider-aware storage and scan queues', async () => {
    mockSuccess(
      health({
        storage: {
          provider: 's3',
          status: 'UNPROBED',
          detail: 'provider=s3 probe=skipped',
          usableMiB: null,
        },
      }),
    );
    renderPage();

    expect(await screen.findByText('Version')).toBeInTheDocument();
    expect(screen.getByText('Build')).toBeInTheDocument();
    expect(screen.getByText('v1.2.101')).toBeInTheDocument();
    expect(screen.getByText('abc1234def5')).toBeInTheDocument();
    expect(screen.getByText('Provider: s3')).toBeInTheDocument();
    const storageSection = screen
      .getByRole('heading', { name: 'Storage' })
      .closest('section') as HTMLElement;
    expect(within(storageSection).getByText('Not probed')).toBeInTheDocument();
    expect(within(storageSection).getByText('provider=s3 probe=skipped')).toBeInTheDocument();

    const queueSection = screen
      .getByRole('heading', { name: 'Scan queues' })
      .closest('section') as HTMLElement;
    expect(within(queueSection).getByText('Alert scan queue')).toBeInTheDocument();
    expect(within(queueSection).getByText('Content safety queue')).toBeInTheDocument();
    expect(within(queueSection).getByText('Alerts created')).toBeInTheDocument();
    expect(within(queueSection).getByText('Opt-out skips')).toBeInTheDocument();
    expect(within(queueSection).getByText('Signals changed')).toBeInTheDocument();
    expect(within(queueSection).getByText('Dry run')).toBeInTheDocument();
    expect(within(queueSection).getAllByText('Failures')).toHaveLength(2);
    // Dropped work and failures are flagged, not buried as plain numbers.
    const contentCard = within(queueSection)
      .getByText('Content safety queue')
      .closest('.card') as HTMLElement;
    expect(within(contentCard).getAllByText('1')[0].closest('.chip.critical')).not.toBeNull();
    expect(within(contentCard).getByText('2').closest('.chip.critical')).not.toBeNull();
  });

  it('renders a DOWN overall status with the localized label', async () => {
    mockSuccess(health({ status: 'OUTAGE' }));
    renderPage();
    expect(await screen.findByText('DOWN')).toBeInTheDocument();
  });

  it('shows an error block and retries', async () => {
    const user = userEvent.setup();
    apiMock.mockImplementation((path: string) =>
      path === RAG_PATH
        ? Promise.resolve(ragStats())
        : Promise.reject(new ApiException(500, 'X', 'boom')),
    );
    renderPage();
    expect(await screen.findByRole('alert')).toHaveTextContent('NexaChat could not complete the request. Try again in a moment.');
    apiMock.mockImplementation((path: string) =>
      Promise.resolve(path === RAG_PATH ? ragStats() : health()),
    );
    await user.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('Services')).toBeInTheDocument();
    expect(healthCalls()).toBe(2);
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

describe('SystemPage live refresh', () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
    delete (document as unknown as Record<string, unknown>).visibilityState;
  });

  it('polls every 30 seconds while visible and backs off after failures', async () => {
    mockSuccess();
    renderPage();
    await act(async () => {});
    expect(healthCalls()).toBe(1);

    await act(async () => {
      vi.advanceTimersByTime(30_000);
    });
    expect(healthCalls()).toBe(2);

    apiMock.mockRejectedValue(new ApiException(500, 'X', 'boom'));
    await act(async () => {
      vi.advanceTimersByTime(30_000);
    });
    expect(healthCalls()).toBe(3);
    // one consecutive failure → the next poll waits 60s
    await act(async () => {
      vi.advanceTimersByTime(30_000);
    });
    expect(healthCalls()).toBe(3);
    await act(async () => {
      vi.advanceTimersByTime(30_000);
    });
    expect(healthCalls()).toBe(4);
    // two consecutive failures → the next poll waits 120s
    await act(async () => {
      vi.advanceTimersByTime(60_000);
    });
    expect(healthCalls()).toBe(4);
    await act(async () => {
      vi.advanceTimersByTime(60_000);
    });
    expect(healthCalls()).toBe(5);
  });

  it('pauses polling while the tab is hidden and refreshes on return', async () => {
    mockSuccess();
    renderPage();
    await act(async () => {});
    expect(healthCalls()).toBe(1);

    setVisibility('hidden');
    await act(async () => {
      vi.advanceTimersByTime(300_000);
    });
    expect(healthCalls()).toBe(1);

    setVisibility('visible');
    await act(async () => {
      fireEvent(document, new Event('visibilitychange'));
    });
    expect(healthCalls()).toBe(2);
  });
});
