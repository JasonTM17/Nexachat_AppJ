import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import FeedPage from '../../src/pages/FeedPage';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider } from '../../src/auth';
import {
  ApiException,
  feedReportsPath,
  feedResolvePath,
  feedTargetPath,
  type FeedReport,
  type Page,
} from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;

const report = (over: Partial<FeedReport> = {}): FeedReport => ({
  id: 'r1',
  targetType: 'POST',
  targetId: 'p1',
  reason: 'SPAM',
  details: 'looks like an ad',
  messageSnapshot: 'Buy now '.repeat(20),
  status: 'OPEN',
  createdAt: '2026-11-17T08:00:00Z',
  reporterId: 'u-reporter',
  reporterName: 'Quân',
  authorId: 'u-author',
  authorName: 'Mai',
  targetBody: 'Buy now '.repeat(20),
  targetDeleted: false,
  targetHidden: false,
  targetCreatedAt: '2026-11-17T07:00:00Z',
  ...over,
});

const page = (items: FeedReport[]): Page<FeedReport> => ({
  items,
  page: 0,
  size: 25,
  total: items.length,
  hasMore: false,
});

const renderPage = () =>
  render(
    <MemoryRouter>
      <I18nProvider>
        <FeedPage />
      </I18nProvider>
    </MemoryRouter>,
  );

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
});

describe('feed api helpers', () => {
  it('builds the report list query', () => {
    expect(feedReportsPath('OPEN', 2, 25)).toBe(
      '/api/v1/admin/feed/reports?status=OPEN&page=2&size=25',
    );
  });

  it('routes hide/unhide to posts or comments', () => {
    expect(feedTargetPath('POST', 'p1', 'hide')).toBe('/api/v1/admin/feed/posts/p1/hide');
    expect(feedTargetPath('COMMENT', 'c1', 'unhide')).toBe(
      '/api/v1/admin/feed/comments/c1/unhide',
    );
    expect(feedResolvePath('r1')).toBe('/api/v1/admin/feed/reports/r1/resolve');
  });
});

describe('FeedPage', () => {
  it('lists reports for the OPEN status with author name and no contact data', async () => {
    apiMock.mockResolvedValue(page([report()]));
    const { container } = renderPage();
    expect(await screen.findByText('Mai')).toBeInTheDocument();
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/feed/reports?status=OPEN&page=0&size=25&content=ALL');
    expect(container.querySelector('.table-wrap.feed-table')).not.toBeNull();
    expect(container.querySelector('tbody td.col-time')).not.toBeNull();
    // Reason renders once without duplicate mobile-only meta block (WD-11).
    expect(screen.getAllByText('SPAM')).toHaveLength(1);
    expect(screen.getByRole('button', { name: 'Hide' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Dismiss' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Mark reviewed' })).toBeInTheDocument();
  });

  it('keeps the assignee-load error outside the select label and retries loading assignees', async () => {
    const user = userEvent.setup();
    sessionStorage.setItem('admin.accessToken', 'tok');
    let failAssignees = true;
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'admin-1', role: 'ADMIN', displayName: 'Root' });
      }
      if (path === '/api/v1/admin/feed/assignees') {
        return failAssignees
          ? Promise.reject(new ApiException(500, 'X', 'boom'))
          : Promise.resolve([{ userId: 'mod-1', displayName: 'Mod', role: 'MODERATOR' }]);
      }
      if (path.startsWith('/api/v1/admin/feed/reports?')) return Promise.resolve(page([report()]));
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    render(
      <MemoryRouter>
        <I18nProvider>
          <SessionProvider>
            <FeedPage />
          </SessionProvider>
        </I18nProvider>
      </MemoryRouter>,
    );

    const alert = await screen.findByRole('alert');
    expect(alert.closest('label')).toBeNull();
    expect(screen.getByLabelText('Assignee')).toBeInTheDocument();

    failAssignees = false;
    await user.click(within(alert).getByRole('button', { name: 'Retry' }));
    await waitFor(() => expect(screen.queryByRole('alert')).toBeNull());
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/feed/assignees');
  });

  it('falls back to the author id when there is no display name', async () => {
    apiMock.mockResolvedValue(page([report({ authorName: null })]));
    renderPage();
    expect(await screen.findByText('u-author')).toBeInTheDocument();
  });

  it('links author and reporter to the user page and exposes a copyable target id', async () => {
    const user = userEvent.setup();
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: { writeText },
    });
    apiMock.mockResolvedValue(page([report()]));
    renderPage();

    const author = await screen.findByRole('link', { name: 'Mai' });
    expect(author).toHaveAttribute('href', '/users?userId=u-author');
    const reporter = screen.getByRole('link', { name: 'Quân' });
    expect(reporter).toHaveAttribute('href', '/users?userId=u-reporter');
    expect(screen.getByText('p1')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Copy p1' }));
    await waitFor(() => expect(writeText).toHaveBeenCalledWith('p1'));
    expect(await screen.findByRole('status')).toHaveTextContent('Target ID copied');
  });

  it('removes the copy fallback field and restores focus even when execCommand throws', async () => {
    const user = userEvent.setup();
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: undefined });
    const execCommand = vi.fn(() => { throw new Error('copy blocked'); });
    Object.defineProperty(document, 'execCommand', { configurable: true, value: execCommand });
    apiMock.mockResolvedValue(page([report()]));
    renderPage();

    const button = await screen.findByRole('button', { name: 'Copy p1' });
    button.focus();
    await user.click(button);

    expect(execCommand).toHaveBeenCalledWith('copy');
    expect(document.querySelector('textarea')).toBeNull();
    expect(button).toHaveFocus();
    expect(await screen.findByRole('status')).toHaveTextContent('Could not copy the target ID');
  });

  it('uses the reporter id when there is no reporter display name and renders an unlinked author without id', async () => {
    apiMock.mockResolvedValue(
      page([report({ reporterName: null, authorId: null, authorName: 'Guest' })]),
    );
    renderPage();

    const reporter = await screen.findByRole('link', { name: 'u-reporter' });
    expect(reporter).toHaveAttribute('href', '/users?userId=u-reporter');
    expect(screen.getByText('Guest')).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Guest' })).toBeNull();
  });

  it('falls back to the target body when the snapshot is missing', async () => {
    apiMock.mockResolvedValue(
      page([report({ messageSnapshot: null, targetBody: 'live body' })]),
    );
    renderPage();
    expect(await screen.findByText('live body')).toBeInTheDocument();
  });

  it('shows the empty state', async () => {
    apiMock.mockResolvedValue(page([]));
    renderPage();
    expect(await screen.findByText('No open reports')).toBeInTheDocument();
  });

  it('shows an error block and retries', async () => {
    const user = userEvent.setup();
    apiMock.mockRejectedValueOnce(new ApiException(500, 'X', 'boom'));
    renderPage();
    expect(await screen.findByRole('alert')).toHaveTextContent('NexaChat could not complete the request. Try again in a moment.');
    apiMock.mockResolvedValueOnce(page([report()]));
    await user.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('Mai')).toBeInTheDocument();
  });

  it('expands and collapses the full snapshot', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(page([report()]));
    renderPage();
    const toggle = await screen.findByRole('button', { name: 'Show full' });
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    await user.click(toggle);
    expect(screen.getByRole('button', { name: 'Show less' })).toHaveAttribute(
      'aria-expanded',
      'true',
    );
    expect(screen.getByText('looks like an ad')).toBeInTheDocument();
  });

  it('hides a post with a required reason, then reloads', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(page([report()]));
    renderPage();
    await user.click(await screen.findByRole('button', { name: 'Hide' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Hide post' });
    expect(within(dialog).getByLabelText(/Reason/)).toHaveAttribute('maxlength', '500');

    // empty reason is rejected locally
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(apiMock).toHaveBeenCalledTimes(1);

    await user.type(within(dialog).getByLabelText(/Reason/), 'spam ad');
    apiMock.mockResolvedValue(undefined);
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/feed/posts/p1/hide', {
        method: 'POST',
        body: { reason: 'spam ad' },
      }),
    );
    await waitFor(() => expect(apiMock).toHaveBeenCalledTimes(3));
    expect(screen.queryByRole('alertdialog')).toBeNull();
  });

  it('hides a comment through the comments endpoint', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(
      page([report({ targetType: 'COMMENT', targetId: 'c9' })]),
    );
    renderPage();
    await user.click(await screen.findByRole('button', { name: 'Hide' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Hide comment' });
    await user.type(within(dialog).getByLabelText(/Reason/), 'abuse');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/feed/comments/c9/hide', {
        method: 'POST',
        body: { reason: 'abuse' },
      }),
    );
  });

  it('confirms before unhiding a hidden target', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(page([report({ targetHidden: true })]));
    renderPage();
    await user.click(await screen.findByRole('button', { name: 'Unhide' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Unhide' });
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/feed/posts/p1/unhide', {
        method: 'POST',
      }),
    );
    expect(screen.queryByRole('button', { name: 'Hide' })).toBeNull();
  });

  it('offers no hide action for a deleted target and none once resolved', async () => {
    apiMock.mockResolvedValue(
      page([report({ targetDeleted: true, status: 'REVIEWED' })]),
    );
    renderPage();
    await screen.findByText('Mai');
    expect(screen.queryByRole('button', { name: 'Hide' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Unhide' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Dismiss' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Mark reviewed' })).toBeNull();
  });

  it('resolves a report as reviewed and as dismissed after confirmation', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(page([report()]));
    renderPage();
    await user.click(await screen.findByRole('button', { name: 'Mark reviewed' }));
    // the irreversible status change asks first
    const reviewDialog = screen.getByRole('alertdialog', { name: 'Mark reviewed' });
    await user.click(within(reviewDialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/feed/reports/r1/resolve', {
        method: 'POST',
        body: { status: 'REVIEWED', expectedStatus: 'OPEN' },
      }),
    );

    await user.click(await screen.findByRole('button', { name: 'Dismiss' }));
    const dismissDialog = screen.getByRole('alertdialog', { name: 'Dismiss' });
    expect(
      within(dismissDialog).getByRole('button', { name: 'Confirm' }),
    ).toHaveClass('btn danger');
    await user.click(within(dismissDialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/feed/reports/r1/resolve', {
        method: 'POST',
        body: { status: 'DISMISSED', expectedStatus: 'OPEN' },
      }),
    );
  });

  it('allows an optional audit reason when resolving a post or comment', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(page([report({ targetType: 'COMMENT', targetId: 'c1', id: 'r-comment' })]));
    renderPage();
    await user.click(await screen.findByRole('button', { name: 'Dismiss' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Dismiss' });
    const reason = within(dialog).getByLabelText('Reason');
    expect(reason).not.toBeRequired();
    await user.type(reason, 'duplicate of another report');
    apiMock.mockResolvedValueOnce(undefined);
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/feed/reports/r-comment/resolve', {
        method: 'POST',
        body: { status: 'DISMISSED', reason: 'duplicate of another report', expectedStatus: 'OPEN' },
      }),
    );
  });

  it('still requires a reason when resolving a note report', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(
      page([report({ id: 'r-note', targetType: 'NOTE', targetId: 'n1', status: 'OPEN' })]),
    );
    renderPage();
    await user.click(await screen.findByRole('button', { name: 'Mark reviewed' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Mark reviewed' });
    const reason = within(dialog).getByLabelText(/Reason/);
    expect(reason).toBeRequired();
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(within(dialog).getByText('A reason is required')).toBeInTheDocument();
    expect(apiMock).not.toHaveBeenCalledWith(
      '/api/v1/admin/feed/reports/r-note/resolve',
      expect.anything(),
    );
  });

  it('cancelling the resolve confirmation sends no request', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(page([report()]));
    renderPage();
    await user.click(await screen.findByRole('button', { name: 'Dismiss' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Dismiss' });
    await user.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    expect(screen.queryByRole('alertdialog')).toBeNull();
    expect(apiMock).not.toHaveBeenCalledWith(
      '/api/v1/admin/feed/reports/r1/resolve',
      expect.anything(),
    );
  });

  it('shows an error when an action fails', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValueOnce(page([report()]));
    renderPage();
    apiMock.mockRejectedValueOnce(new ApiException(404, 'POST_NOT_FOUND', 'gone'));
    await user.click(await screen.findByRole('button', { name: 'Mark reviewed' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Mark reviewed' });
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('The item is no longer available. Refresh and try again.');
  });

  it('clamps the pager back when hiding the last report of a page', async () => {
    const user = userEvent.setup();
    let hidden = false;
    apiMock.mockImplementation((path: string) => {
      if (path === feedTargetPath('POST', 'p2', 'hide')) {
        hidden = true;
        return Promise.resolve(undefined);
      }
      if (path.startsWith('/api/v1/admin/feed/reports?')) {
        if (path.includes('page=1')) {
          // after the hide, the last page is gone: 25 remain on page 0
          if (hidden) {
            return Promise.resolve({ items: [], page: 1, size: 25, total: 25, hasMore: false });
          }
          return Promise.resolve({
            items: [report({ id: 'r2', targetId: 'p2' })],
            page: 1,
            size: 25,
            total: 26,
            hasMore: false,
          });
        }
        return Promise.resolve({
          items: [report()],
          page: 0,
          size: 25,
          total: hidden ? 25 : 26,
          hasMore: false,
        });
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });
    renderPage();
    await screen.findByText('Mai');

    await user.click(screen.getByRole('button', { name: 'Next' }));
    await user.click(await screen.findByRole('button', { name: 'Hide' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Hide post' });
    await user.type(within(dialog).getByLabelText(/Reason/), 'spam');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));

    // the emptied page=1 response clamps the pager to page 0 and refetches
    await waitFor(() => {
      const page0Calls = apiMock.mock.calls.filter(
        ([p]) => p === '/api/v1/admin/feed/reports?status=OPEN&page=0&size=25&content=ALL',
      );
      expect(page0Calls.length).toBe(2);
    });
    expect(await screen.findByText('Mai')).toBeInTheDocument();
    expect(screen.queryByRole('navigation', { name: 'Pagination' })).toBeNull();
  });

  it('clears the action error banner after a successful reload', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValueOnce(page([report()]));
    renderPage();
    expect(await screen.findByText('Mai')).toBeInTheDocument();

    apiMock.mockRejectedValueOnce(new ApiException(500, 'X', 'boom'));
    await user.click(screen.getByRole('button', { name: 'Mark reviewed' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Mark reviewed' });
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('NexaChat could not complete the request. Try again in a moment.');

    // The next successful list load means the banner no longer describes the
    // view on screen, so it must not linger over fresh data.
    apiMock.mockResolvedValue(page([report({ status: 'DISMISSED', authorName: 'Lan' })]));
    await user.selectOptions(screen.getByLabelText('Status'), 'DISMISSED');
    expect(await screen.findByText('Lan')).toBeInTheDocument();
    await act(async () => {
      await new Promise((r) => setTimeout(r, 0));
    });
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('switches the status filter and reloads from page 0', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(page([report()]));
    renderPage();
    await screen.findByText('Mai');
    await user.selectOptions(screen.getByLabelText('Status'), 'DISMISSED');
    await waitFor(() =>
      expect(apiMock).toHaveBeenLastCalledWith(
        '/api/v1/admin/feed/reports?status=DISMISSED&page=0&size=25&content=ALL',
      ),
    );
  });

  it('keeps the stale list while a filter refetch is in flight', async () => {
    const user = userEvent.setup();
    let resolveSecond: (value: Page<FeedReport>) => void = () => {};
    apiMock.mockImplementationOnce(() => Promise.resolve(page([report()])));
    apiMock.mockImplementationOnce(
      () => new Promise<Page<FeedReport>>((res) => (resolveSecond = res)),
    );
    renderPage();
    await screen.findByText('Mai');

    await user.selectOptions(screen.getByLabelText('Status'), 'DISMISSED');
    // the previous list stays instead of flashing the loading state
    expect(screen.getByText('Mai')).toBeInTheDocument();
    expect(screen.queryByText('Loading…')).toBeNull();

    resolveSecond(page([report({ id: 'r2', status: 'DISMISSED', authorName: 'Lan' })]));
    expect(await screen.findByText('Lan')).toBeInTheDocument();
  });

  it('keeps the freshest status results when an older response resolves late', async () => {
    const user = userEvent.setup();
    const stale: { resolve?: (value: Page<FeedReport>) => void } = {};
    apiMock.mockImplementation((path: string) => {
      if (path.startsWith('/api/v1/admin/feed/reports?')) {
        return path.includes('status=DISMISSED')
          ? Promise.resolve(page([report({ id: 'r2', authorName: 'Lan' })]))
          : new Promise<Page<FeedReport>>((resolve) => {
              stale.resolve = resolve;
            });
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });
    renderPage();

    // The OPEN request is still in flight when the status changes; the
    // DISMISSED response must win even though it lands first.
    await user.selectOptions(screen.getByLabelText('Status'), 'DISMISSED');
    expect(await screen.findByText('Lan')).toBeInTheDocument();

    // Let the stale response land and any wrong re-render settle first.
    stale.resolve?.(page([report()]));
    await act(async () => {
      await new Promise((r) => setTimeout(r, 0));
    });
    expect(screen.queryByText('Mai')).toBeNull();
    expect(screen.getByText('Lan')).toBeInTheDocument();
  });

  it('closes the expanded detail of a same-id report after the status filter changes', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValueOnce(page([report({ id: 'r1', details: 'open-view details' })]));
    renderPage();
    const toggle = await screen.findByRole('button', { name: 'Show full' });
    await user.click(toggle);
    expect(screen.getByRole('button', { name: 'Show less' })).toHaveAttribute(
      'aria-expanded',
      'true',
    );
    expect(screen.getByText('open-view details')).toBeInTheDocument();

    apiMock.mockResolvedValue(
      page([
        report({
          id: 'r1',
          status: 'DISMISSED',
          details: 'dismissed-view details',
          authorName: 'Lan',
        }),
      ]),
    );
    await user.selectOptions(screen.getByLabelText('Status'), 'DISMISSED');
    await screen.findByText('Lan');
    const nextToggle = screen.getByRole('button', { name: 'Show full' });
    expect(nextToggle).toHaveAttribute('aria-expanded', 'false');
    expect(screen.queryByRole('button', { name: 'Show less' })).toBeNull();
    expect(screen.queryByText('dismissed-view details')).toBeNull();
  });

  it('closes the expanded detail of a same-id report after the page changes', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValueOnce({ ...page([report({ id: 'r1' })]), total: 50 });
    renderPage();
    const toggle = await screen.findByRole('button', { name: 'Show full' });
    await user.click(toggle);
    expect(screen.getByRole('button', { name: 'Show less' })).toHaveAttribute(
      'aria-expanded',
      'true',
    );

    apiMock.mockResolvedValue({
      ...page([
        report({ id: 'r1', details: 'page-two details', authorName: 'Lan' }),
      ]),
      page: 1,
      total: 50,
    });
    await user.click(screen.getByRole('button', { name: 'Next' }));
    await screen.findByText('Lan');
    const nextToggle = screen.getByRole('button', { name: 'Show full' });
    expect(nextToggle).toHaveAttribute('aria-expanded', 'false');
    expect(screen.queryByRole('button', { name: 'Show less' })).toBeNull();
    expect(screen.queryByText('page-two details')).toBeNull();
  });

  it('steps back to the last non-empty page when the current page empties', async () => {
    const user = userEvent.setup();
    // Two pages of open reports; resolving the last one on the final page
    // shrinks the list while the pager sits on that now-empty page.
    apiMock.mockImplementation((path: string) =>
      Promise.resolve(
        path.includes('page=1')
          ? { ...page([]), total: 25 }
          : { ...page([report()]), total: 26 },
      ),
    );
    renderPage();
    await screen.findByText('Mai');
    await user.click(screen.getByRole('button', { name: 'Next' }));

    // page 1 came back empty: the clamp reloads page 0 instead of stranding
    // the pager on an empty "Nothing here" screen.
    await waitFor(() =>
      expect(apiMock).toHaveBeenLastCalledWith(
        '/api/v1/admin/feed/reports?status=OPEN&page=0&size=25&content=ALL',
      ),
    );
    expect(await screen.findByText('Mai')).toBeInTheDocument();
  });

  it('keeps the queue visible with an inline banner when an action fails', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValueOnce(page([report()]));
    renderPage();
    await screen.findByText('Mai');

    apiMock.mockRejectedValueOnce(new ApiException(500, 'X', 'boom'));
    await user.click(screen.getByRole('button', { name: 'Mark reviewed' }));
    const reviewDialog = screen.getByRole('alertdialog', { name: 'Mark reviewed' });
    await user.click(within(reviewDialog).getByRole('button', { name: 'Confirm' }));

    // the action failure gets a banner, not a full-screen block
    expect(await screen.findAllByRole('alert')).toHaveLength(1);
    expect(screen.getByRole('table')).toBeInTheDocument();
    expect(screen.getByText('Mai')).toBeInTheDocument();

    // A failed refetch for a NEW filter must not leave the previous filter's
    // rows actionable under the new dropdown; it shows the full error block.
    apiMock.mockRejectedValueOnce(new ApiException(500, 'X', 'boom'));
    await user.selectOptions(screen.getByLabelText('Status'), 'DISMISSED');
    await waitFor(() => expect(screen.queryByText('Mai')).toBeNull());
    expect(screen.getByRole('alert')).toHaveTextContent(
      'NexaChat could not complete the request. Try again in a moment.',
    );
  });

  it('keeps loaded rows with a stale marker when a same-view poll fails', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValueOnce(page([report()]));
    renderPage();
    await screen.findByText('Mai');
    apiMock.mockRejectedValueOnce(new ApiException(500, 'X', 'boom'));
    await user.click(screen.getByRole('button', { name: 'Refresh' }));
    expect(await screen.findByText('Mai')).toBeInTheDocument();
    expect(screen.getByText('Refresh failed \u2014 showing older data')).toBeInTheDocument();
  });

  it('renders ReportVideoPreview only when targetHasVideo is true and targetDeleted is false', async () => {
    apiMock.mockResolvedValueOnce(
      page([
        report({ id: 'r-vid', targetBody: 'clip', messageSnapshot: 'clip', targetHasVideo: true }),
        report({
          id: 'r-del',
          targetBody: 'deleted clip',
          messageSnapshot: 'deleted clip',
          targetHasVideo: true,
          targetDeleted: true,
        }),
        report({ id: 'r-txt', targetBody: 'plain text', messageSnapshot: 'plain text', targetHasVideo: false }),
      ]),
    );
    renderPage();
    await screen.findByText('clip');

    const videoRow = screen.getByText('clip').closest('tr') as HTMLElement;
    const deletedRow = screen.getByText('deleted clip').closest('tr') as HTMLElement;
    const textRow = screen.getByText('plain text').closest('tr') as HTMLElement;

    expect(within(videoRow).getByRole('button', { name: 'Load reported video' })).toBeInTheDocument();
    expect(within(deletedRow).queryByRole('button', { name: 'Load reported video' })).toBeNull();
    expect(within(textRow).queryByRole('button', { name: 'Load reported video' })).toBeNull();
  });

  it('renders status and metadata once without mobile duplicate blocks (WD-11)', async () => {
    apiMock.mockResolvedValue(page([report()]));
    const { container } = renderPage();
    const row = (await screen.findByText('Mai')).closest('tr') as HTMLElement;

    expect(container.querySelector('.feed-mobile-state')).toBeNull();
    expect(container.querySelector('.feed-mobile-meta')).toBeNull();
    expect(within(row).getAllByText('Mai')).toHaveLength(1);
    expect(within(row).getAllByText('SPAM')).toHaveLength(1);
    expect(within(row).getAllByText('Visible')).toHaveLength(1);
  });

  it('renders the server SEXUAL report reason with localized labels', async () => {
    apiMock.mockResolvedValue(page([report({ reason: 'SEXUAL' })]));
    renderPage();
    expect(await screen.findByText('Sexual content')).toBeInTheDocument();
    expect(screen.queryByText('SEXUAL')).toBeNull();
  });
});
