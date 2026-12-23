import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import SystemPage from '../../src/pages/SystemPage';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider } from '../../src/auth';
import { ApiException, type RagStatsSnapshot, type SystemHealth } from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;
const adminMe = { userId: 'me-admin', role: 'ADMIN', displayName: 'Root' };
const modMe = { userId: 'mod-1', role: 'MODERATOR', displayName: 'Mod' };
const TARGET_USER = '11111111-1111-4111-8111-111111111111';

const health: SystemHealth = {
  status: 'UP',
  checkedAt: '2026-11-17T08:00:00Z',
  uptimeSeconds: 3600,
  services: [],
};

const ragStats = (): RagStatsSnapshot => ({
  requests: 0,
  cacheHits: 0,
  notFound: 0,
  extractive: 0,
  llmCalls: 0,
  llmFallbackCalls: 0,
  llmFailures: 0,
  llmBulkheadRejections: 0,
  inputChars: 0,
  meanInputChars: 0,
  embeddingCalls: 0,
  embeddingFailures: 0,
  indexedMessages: 0,
  promptTokens: 0,
  completionTokens: 0,
  totalTokens: 0,
  totalLatencyMs: 0,
  meanLatencyMs: 0,
  totalChunksRetrieved: 0,
  meanChunksRetrieved: 0,
  providerFirstRequests: 0,
  providerFirstRejected: 0,
  providerFirstAbstained: 0,
  providerFirstGroundingRejected: 0,
  providerFirstDegraded: 0,
  promptInjectionBlocked: 0,
  queryExpansionCalls: 0,
  queryExpansionFailures: 0,
});

function renderPage() {
  sessionStorage.setItem('admin.accessToken', 'tok');
  return render(
    <I18nProvider>
      <MemoryRouter>
        <SessionProvider>
          <SystemPage />
        </SessionProvider>
      </MemoryRouter>
    </I18nProvider>,
  );
}

const stub = (handlers: {
  me?: typeof adminMe | typeof modMe;
  push?: (body: unknown) => Promise<unknown>;
  history?: unknown[];
  preview?: () => Promise<unknown>;
} = {}) =>
  apiMock.mockImplementation((path: string, opts?: { method?: string; body?: unknown }) => {
    if (path === '/api/v1/admin/me') return Promise.resolve(handlers.me ?? adminMe);
    if (path === '/api/v1/admin/system/health') return Promise.resolve(health);
    if (path === '/api/v1/admin/rag/stats') return Promise.resolve(ragStats());
    if (path === '/api/v1/admin/notifications/test-push' && opts?.method === 'POST') {
      return handlers.push
        ? handlers.push(opts.body)
        : Promise.resolve({
            historyId: 'h1',
            status: 'SENT',
            deviceCount: 2,
            acceptedCount: 2,
            createdAt: '2026-11-17T08:00:00Z',
          });
    }
    if (path === '/api/v1/admin/notifications/history') {
      return Promise.resolve(handlers.history ?? [
        {
          id: 'h1',
          kind: 'TEST_PUSH',
          requestedBy: 'me-admin',
          targetUserId: TARGET_USER,
          title: 'Hello',
          body: 'Test push body',
          reason: 'smoke test',
          status: 'SENT',
          deviceCount: 2,
          acceptedCount: 2,
          detail: {},
          createdAt: '2026-11-17T08:00:00Z',
        },
      ]);
    }
    if (path === '/api/v1/admin/retention/preview') {
      return handlers.preview
        ? handlers.preview()
        : Promise.resolve({
            generatedAt: '2026-11-17T08:00:00Z',
            readOnly: true,
            note: 'dry run only',
            totalEligible: 5,
            jobs: [
              { job: 'messages', table: 'messages', enabled: true, eligibleRows: 3, error: null },
              { job: 'alerts', table: 'message_alerts', enabled: false, eligibleRows: 2, error: 'boom' },
            ],
          });
    }
    return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
  });

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
});

describe('SystemPage admin tools', () => {
  it('validates and sends a test push, then shows the result and history', async () => {
    const user = userEvent.setup();
    let pushBody: unknown = null;
    stub({
      push: (body) => {
        pushBody = body;
        return Promise.resolve({
          historyId: 'h1',
          status: 'SENT',
          deviceCount: 2,
          acceptedCount: 2,
          createdAt: '2026-11-17T08:00:00Z',
        });
      },
    });
    renderPage();
    expect(await screen.findByRole('heading', { name: 'Test push' })).toBeInTheDocument();
    expect(apiMock).not.toHaveBeenCalledWith('/api/v1/admin/notifications/history');

    const userId = screen.getByLabelText('User ID');
    const title = screen.getByLabelText('Title');
    const body = screen.getByLabelText('Body');
    const reason = screen.getByLabelText('Reason');
    const send = screen.getByRole('button', { name: 'Send test push' });

    await user.type(userId, 'not-a-uuid');
    await user.click(send);
    expect(await screen.findByRole('alert')).toHaveTextContent('Enter a valid user ID.');
    expect(pushBody).toBeNull();

    await user.clear(userId);
    await user.type(userId, TARGET_USER);
    await user.click(send);
    expect(await screen.findByRole('alert')).toHaveTextContent('Title and body are required.');

    await user.type(title, 'Hello');
    await user.type(body, 'Test push body');
    await user.click(send);
    expect(await screen.findByRole('alert')).toHaveTextContent('A reason is required');

    await user.type(reason, 'smoke test');
    await user.click(send);
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/notifications/test-push', {
        method: 'POST',
        body: { userId: TARGET_USER, title: 'Hello', body: 'Test push body', reason: 'smoke test' },
      }),
    );
    expect(pushBody).toEqual({
      userId: TARGET_USER,
      title: 'Hello',
      body: 'Test push body',
      reason: 'smoke test',
    });
    expect(await screen.findByText('SENT · 2/2 devices accepted')).toBeInTheDocument();
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/notifications/history'),
    );
    expect(await screen.findByText('Test push body')).toBeInTheDocument();
    expect(screen.getByText(/smoke test/)).toBeInTheDocument();
  });

  it('maps push rate limits and loads history on demand', async () => {
    const user = userEvent.setup();
    stub({
      push: () => Promise.reject(new ApiException(429, 'RATE_LIMITED', 'slow', 30)),
    });
    renderPage();
    await screen.findByRole('heading', { name: 'Test push' });

    await user.click(screen.getByRole('button', { name: 'History' }));
    expect(await screen.findByText('Test push body')).toBeInTheDocument();
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/notifications/history');

    await user.type(screen.getByLabelText('User ID'), TARGET_USER);
    await user.type(screen.getByLabelText('Title'), 'Hello');
    await user.type(screen.getByLabelText('Body'), 'Body');
    await user.type(screen.getByLabelText('Reason'), 'test');
    await user.click(screen.getByRole('button', { name: 'Send test push' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(/Too many requests/);
  });

  it('previews retention counts, policies and errors', async () => {
    const user = userEvent.setup();
    stub();
    renderPage();
    expect(await screen.findByRole('heading', { name: 'Retention preview' })).toBeInTheDocument();
    expect(apiMock).not.toHaveBeenCalledWith('/api/v1/admin/retention/preview');

    await user.click(screen.getByRole('button', { name: 'Preview retention' }));
    await waitFor(() => expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/retention/preview'));
    expect(await screen.findByText(/5 rows eligible/)).toBeInTheDocument();
    expect(screen.getByText(/read-only/)).toBeInTheDocument();
    expect(screen.getByText('dry run only')).toBeInTheDocument();
    expect(screen.getAllByText('messages').length).toBeGreaterThanOrEqual(1);
    expect(screen.getAllByText('message_alerts').length).toBeGreaterThanOrEqual(1);
    expect(screen.getByText('boom')).toBeInTheDocument();
  });

  it('maps retention preview rate limits', async () => {
    const user = userEvent.setup();
    stub({ preview: () => Promise.reject(new ApiException(429, 'RATE_LIMITED', 'slow', 10)) });
    renderPage();
    await screen.findByRole('heading', { name: 'Retention preview' });
    await user.click(screen.getByRole('button', { name: 'Preview retention' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(/Too many requests/);
  });

  it('hides admin tools from moderators', async () => {
    stub({ me: modMe });
    renderPage();
    await waitFor(() => expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/me'));
    await waitFor(() =>
      expect(screen.queryByRole('heading', { name: 'Test push' })).toBeNull(),
    );
    expect(screen.queryByRole('heading', { name: 'Retention preview' })).toBeNull();
    expect(apiMock).not.toHaveBeenCalledWith('/api/v1/admin/retention/preview');
  });
});
