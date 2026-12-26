import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import UserActivityHistory from '../../src/components/UserActivityHistory';
import { I18nProvider } from '../../src/i18n';
import { ApiException } from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;

const UID = '9f8e7d6c-5b4a-4321-8fed-0123456789ab';
const UID2 = '11111111-2222-4333-8444-555555555555';

type Activity = {
  id: string;
  kind: 'POST' | 'COMMENT' | 'MESSAGE' | 'FRIEND_REQUEST' | 'REPORT' | 'SAFETY_SIGNAL';
  createdAt: string;
  state: string;
  text: string | null;
  meta: Record<string, unknown>;
};

type ActivityPage = { items: Activity[]; page: number; size: number; total: number };

const activity = (over: Partial<Activity> = {}): Activity => ({
  id: 'evt-1',
  kind: 'POST',
  createdAt: '2026-12-18T10:00:00Z',
  state: 'VISIBLE',
  text: 'hello post',
  meta: {
    postId: 'post-1',
    audience: 'PUBLIC',
    commentCount: 3,
    hasImage: true,
  },
  ...over,
});

const activityPage = (
  items: Activity[],
  over: Partial<ActivityPage> = {},
): ActivityPage => ({
  items,
  page: 0,
  size: 25,
  total: items.length,
  ...over,
});

const renderHistory = (props: { userId?: string; initialUserId?: string } = {}) =>
  render(
    <I18nProvider>
      <UserActivityHistory {...props} />
    </I18nProvider>,
  );

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
});

describe('UserActivityHistory', () => {
  it('validates the user id and requires a purpose before loading', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(activityPage([activity()]));
    renderHistory();

    const input = screen.getByLabelText('User ID');
    const show = screen.getByRole('button', { name: 'View activity' });
    const start = screen.getByRole('button', { name: 'Start' });
    expect(start).toBeDisabled();

    await user.click(show);
    expect(
      await screen.findByText('Enter a full 36-character UUID to load user activity.'),
    ).toBeInTheDocument();
    expect(input).toHaveAttribute('aria-invalid', 'true');
    expect(apiMock).not.toHaveBeenCalled();

    await user.type(input, 'not-a-uuid');
    await user.click(show);
    expect(apiMock).not.toHaveBeenCalled();
    expect(input).toHaveAttribute('aria-invalid', 'true');

    await user.clear(input);
    await user.type(input, UID);
    await user.click(show);
    // Valid UUID without an investigation purpose stays gated.
    expect(apiMock).not.toHaveBeenCalled();
    expect(await screen.findByText('Choose a purpose first.')).toBeInTheDocument();
    expect(start).toBeDisabled();

    await user.selectOptions(screen.getByLabelText('Activity review purpose'), 'FRAUD');
    expect(screen.queryByText('Choose a purpose first.')).toBeNull();
    expect(input).not.toHaveAttribute('aria-invalid');
    expect(start).toBeEnabled();

    await user.click(start);
    expect(apiMock).toHaveBeenCalledWith(
      `/api/v1/admin/users/${UID}/activity?purpose=FRAUD&kind=ALL&page=0&size=25`,
      expect.objectContaining({ signal: expect.anything() }),
    );
    expect(await screen.findByText('hello post')).toBeInTheDocument();
  });

  it('loads a fixed user only after a purpose is chosen and Start is pressed', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(activityPage([activity()]));
    renderHistory({ userId: 'u-1' });

    expect(screen.queryByLabelText('User ID')).toBeNull();
    expect(screen.queryByRole('button', { name: 'View activity' })).toBeNull();
    const start = screen.getByRole('button', { name: 'Start' });
    expect(start).toBeDisabled();
    expect(apiMock).not.toHaveBeenCalled();

    await user.selectOptions(screen.getByLabelText('Activity review purpose'), 'HARASSMENT');
    await user.click(start);
    expect(apiMock).toHaveBeenCalledWith(
      '/api/v1/admin/users/u-1/activity?purpose=HARASSMENT&kind=ALL&page=0&size=25',
      expect.objectContaining({ signal: expect.anything() }),
    );
    expect(await screen.findByText('hello post')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Stop' })).toHaveAttribute(
      'aria-expanded',
      'true',
    );

    await user.click(screen.getByRole('button', { name: 'Stop' }));
    expect(screen.queryByText('hello post')).toBeNull();
    expect(screen.getByRole('button', { name: 'Start' })).toBeInTheDocument();
  });

  it('renders structured timelines and never exposes message content', async () => {
    const user = userEvent.setup();
    const items: Activity[] = [
      activity({
        id: 'a-post',
        text: '<b>hello</b> post',
      }),
      activity({
        id: 'a-comment',
        kind: 'COMMENT',
        state: 'HIDDEN',
        text: 'comment text',
        meta: { commentId: 'c-1', postId: 'post-22222222' },
      }),
      activity({
        id: 'a-msg',
        kind: 'MESSAGE',
        state: 'ENCRYPTED',
        // Defensive: even if a server sent body text for a message row, the
        // client must never render it.
        text: 'secret message body',
        meta: {
          messageId: 'msg-1',
          conversationId: 'conv-1234',
          conversationType: 'GROUP',
          type: 'TEXT',
          seq: 7,
          editedAt: '2026-12-18T10:03:00Z',
        },
      }),
      activity({
        id: 'a-fr',
        kind: 'FRIEND_REQUEST',
        state: 'PENDING',
        text: null,
        meta: { peerId: 'peer-1', peerName: 'Lan', direction: 'RECEIVED', status: 'PENDING' },
      }),
      activity({
        id: 'a-rep',
        kind: 'REPORT',
        state: 'OPEN',
        text: 'report detail text',
        meta: {
          reportId: 'rep-1',
          targetType: 'USER',
          targetId: 'target-1',
          reason: 'spam',
          direction: 'FILED',
        },
      }),
      activity({
        id: 'a-rep-unknown',
        kind: 'REPORT',
        state: 'ESCALATED',
        text: null,
        meta: { reportId: 'rep-2', targetType: 'POST', reason: 'other', direction: 'AGAINST' },
      }),
      activity({
        id: 'a-sig-pub',
        kind: 'SAFETY_SIGNAL',
        state: 'ACTIVE',
        text: null,
        meta: {
          reference: 'ref-public',
          category: 'SCAM_PHISHING',
          sourceType: 'POST',
          sourceId: 'post-9',
          snippet: 'buy crypto now',
        },
      }),
      activity({
        id: 'a-sig-msg',
        kind: 'SAFETY_SIGNAL',
        state: 'ACTIVE',
        text: null,
        meta: {
          reference: 'ref-private',
          category: 'THREAT_VIOLENCE',
          sourceType: 'MESSAGE',
          sourceId: 'msg-9',
          conversationId: 'conv-9',
          snippet: 'private message text should stay hidden',
        },
      }),
    ];
    apiMock.mockResolvedValue(activityPage(items));
    const { container } = renderHistory({ userId: 'u-1' });

    await user.selectOptions(screen.getByLabelText('Activity review purpose'), 'FRAUD');
    await user.click(screen.getByRole('button', { name: 'Start' }));
    expect(await screen.findByText('<b>hello</b> post')).toBeInTheDocument();
    expect(container.querySelector('article b')).toBeNull();

    const cardOf = (text: string) =>
      screen.getByText(text).closest('article') as HTMLElement;

    const post = cardOf('<b>hello</b> post');
    expect(within(post).getByText('Posts')).toBeInTheDocument();
    expect(within(post).getByText('Visible')).toBeInTheDocument();
    expect(within(post).getByText('PUBLIC')).toBeInTheDocument();
    expect(within(post).getByText('3')).toBeInTheDocument();
    expect(within(post).getByText('Yes')).toBeInTheDocument();

    const comment = cardOf('comment text');
    expect(within(comment).getByText('Comments')).toBeInTheDocument();
    expect(within(comment).getByText('Hidden')).toBeInTheDocument();
    expect(within(comment).getAllByText('post-22222222').length).toBeGreaterThan(0);

    const message = cardOf('End-to-end encrypted — content hidden');
    expect(within(message).getByText('Messages')).toBeInTheDocument();
    expect(within(message).getByText('Group')).toBeInTheDocument();
    expect(within(message).getAllByText('conv-1234').length).toBeGreaterThan(0);
    expect(within(message).getByText('TEXT')).toBeInTheDocument();
    expect(within(message).getByText('#7')).toBeInTheDocument();
    expect(within(message).getByText('Edited')).toBeInTheDocument();
    // Raw ids are tucked into the details disclosure.
    expect(within(message).getByText('IDs')).toBeInTheDocument();
    expect(within(message).getByText('msg-1')).toBeInTheDocument();
    expect(screen.queryByText('secret message body')).toBeNull();

    const friend = cardOf('Lan');
    expect(within(friend).getByText('Friend requests')).toBeInTheDocument();
    expect(within(friend).getByText('Pending')).toBeInTheDocument();
    expect(within(friend).getByText('Received')).toBeInTheDocument();

    const report = cardOf('report detail text');
    expect(within(report).getByText('Open')).toBeInTheDocument();
    expect(within(report).getByText('USER')).toBeInTheDocument();
    expect(within(report).getByText('spam')).toBeInTheDocument();
    expect(within(report).getByText('Filed')).toBeInTheDocument();
    expect(within(report).getAllByText('target-1').length).toBeGreaterThan(0);

    // Unknown report statuses are shown raw instead of crashing the card.
    const unknownReport = cardOf('ESCALATED');
    expect(within(unknownReport).getByText('Against')).toBeInTheDocument();

    const publicSignal = cardOf('buy crypto now');
    expect(within(publicSignal).getByText('Safety signals')).toBeInTheDocument();
    expect(within(publicSignal).getByText('Scams & phishing')).toBeInTheDocument();
    expect(within(publicSignal).getByText('Post')).toBeInTheDocument();
    expect(within(publicSignal).getAllByText('ref-public').length).toBeGreaterThan(0);

    const privateSignal = screen
      .getByText('Message signal — reference only')
      .closest('article') as HTMLElement;
    expect(within(privateSignal).getByText('Threats & violence')).toBeInTheDocument();
    expect(within(privateSignal).getByText('Message')).toBeInTheDocument();
    expect(within(privateSignal).getAllByText('ref-private').length).toBeGreaterThan(0);
    expect(screen.queryByText('private message text should stay hidden')).toBeNull();
  });

  it('filters by kind via the server query, paginates, and refreshes preserving filters', async () => {
    const user = userEvent.setup();
    apiMock.mockImplementation((path: string) => {
      const p = new URLSearchParams(path.split('?')[1]);
      const pageNum = Number(p.get('page') || 0);
      if (p.get('kind') === 'MESSAGE') {
        return Promise.resolve(
          activityPage(
            [
              activity({
                id: 'msg-1',
                kind: 'MESSAGE',
                state: 'ENCRYPTED',
                text: null,
                meta: {
                  conversationId: 'c1',
                  conversationType: 'DIRECT',
                  type: 'TEXT',
                  seq: 1,
                },
              }),
            ],
            { page: pageNum, total: 30 },
          ),
        );
      }
      return Promise.resolve(
        activityPage([activity({ id: `p-${pageNum}`, text: `page ${pageNum} post` })], {
          page: pageNum,
          total: 60,
        }),
      );
    });
    renderHistory({ userId: 'u-1' });

    await user.selectOptions(screen.getByLabelText('Activity review purpose'), 'FRAUD');
    await user.click(screen.getByRole('button', { name: 'Start' }));
    expect(await screen.findByText('page 0 post')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'All' })).toHaveAttribute(
      'aria-pressed',
      'true',
    );

    await user.click(screen.getByRole('button', { name: 'Next' }));
    expect(await screen.findByText('page 1 post')).toBeInTheDocument();
    expect(apiMock).toHaveBeenLastCalledWith(
      '/api/v1/admin/users/u-1/activity?purpose=FRAUD&kind=ALL&page=1&size=25',
      expect.anything(),
    );
    expect(screen.getByText('Page 2')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Previous' }));
    expect(await screen.findByText('page 0 post')).toBeInTheDocument();
    expect(apiMock).toHaveBeenLastCalledWith(
      '/api/v1/admin/users/u-1/activity?purpose=FRAUD&kind=ALL&page=0&size=25',
      expect.anything(),
    );

    // Advance again, then a kind filter must reset to page 0.
    await user.click(screen.getByRole('button', { name: 'Next' }));
    await screen.findByText('page 1 post');
    await user.click(screen.getByRole('button', { name: 'Messages' }));
    expect(
      await screen.findByText('End-to-end encrypted — content hidden'),
    ).toBeInTheDocument();
    expect(apiMock).toHaveBeenLastCalledWith(
      '/api/v1/admin/users/u-1/activity?purpose=FRAUD&kind=MESSAGE&page=0&size=25',
      expect.anything(),
    );
    expect(screen.getByRole('button', { name: 'Messages' })).toHaveAttribute(
      'aria-pressed',
      'true',
    );
    expect(screen.getByRole('button', { name: 'All' })).toHaveAttribute(
      'aria-pressed',
      'false',
    );

    const callsBefore = apiMock.mock.calls.length;
    await user.click(screen.getByRole('button', { name: 'Refresh' }));
    await waitFor(() => expect(apiMock.mock.calls.length).toBe(callsBefore + 1));
    expect(apiMock).toHaveBeenLastCalledWith(
      '/api/v1/admin/users/u-1/activity?purpose=FRAUD&kind=MESSAGE&page=0&size=25',
      expect.anything(),
    );
  });

  it('clamps the page back when the total shrinks', async () => {
    const user = userEvent.setup();
    let page0Calls = 0;
    apiMock.mockImplementation((path: string) => {
      const p = new URLSearchParams(path.split('?')[1]);
      const pageNum = Number(p.get('page') || 0);
      if (pageNum === 1) {
        return Promise.resolve(activityPage([], { page: 1, total: 10 }));
      }
      page0Calls += 1;
      if (page0Calls === 1) {
        return Promise.resolve(
          activityPage([activity({ text: 'page zero row' })], { page: 0, total: 60 }),
        );
      }
      return Promise.resolve(
        activityPage([activity({ id: 'clamped', text: 'clamped row' })], {
          page: 0,
          total: 10,
        }),
      );
    });
    renderHistory({ userId: 'u-1' });

    await user.selectOptions(screen.getByLabelText('Activity review purpose'), 'FRAUD');
    await user.click(screen.getByRole('button', { name: 'Start' }));
    await screen.findByText('page zero row');
    await user.click(screen.getByRole('button', { name: 'Next' }));

    expect(await screen.findByText('clamped row')).toBeInTheDocument();
    expect(apiMock).toHaveBeenLastCalledWith(
      '/api/v1/admin/users/u-1/activity?purpose=FRAUD&kind=ALL&page=0&size=25',
      expect.anything(),
    );
    expect(screen.queryByRole('navigation', { name: 'Pagination' })).toBeNull();
  });

  it('shows an error with retry and recovers to empty states', async () => {
    const user = userEvent.setup();
    apiMock
      .mockRejectedValueOnce(new ApiException(500, 'X', 'boom'))
      .mockResolvedValue(activityPage([]));
    renderHistory({ userId: 'u-1' });

    await user.selectOptions(screen.getByLabelText('Activity review purpose'), 'SECURITY');
    await user.click(screen.getByRole('button', { name: 'Start' }));
    expect(
      await screen.findByText(
        'NexaChat could not complete the request. Try again in a moment.',
      ),
    ).toBeInTheDocument();
    expect(screen.getByText('Something went wrong')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('No activity found.')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Reports' }));
    expect(
      await screen.findByText('No activity matches the current filters.'),
    ).toBeInTheDocument();
  });

  it.each([
    ['items is not an array', { items: 'nope', page: 0, size: 25, total: 1 }],
    ['a row misses required strings', { items: [{ id: 'x' }], page: 0, size: 25, total: 1 }],
    ['a row is null', { items: [null], page: 0, size: 25, total: 1 }],
  ])('rejects a malformed activity payload when %s', async (_label, payload) => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(payload);
    renderHistory({ userId: 'u-1' });

    await user.selectOptions(screen.getByLabelText('Activity review purpose'), 'FRAUD');
    await user.click(screen.getByRole('button', { name: 'Start' }));
    expect(
      await screen.findByText(
        'NexaChat returned an unexpected response. Refresh and try again.',
      ),
    ).toBeInTheDocument();
    expect(screen.getByText('Something went wrong')).toBeInTheDocument();
  });

  it('aborts the in-flight request and clears rows on user switch and unmount', async () => {
    const user = userEvent.setup();
    const pending: Array<{
      path: string;
      signal?: AbortSignal;
      resolve: (value: ActivityPage) => void;
    }> = [];
    apiMock.mockImplementation(
      (path: string, options?: { signal?: AbortSignal }) =>
        new Promise<ActivityPage>((resolve) => {
          pending.push({ path, signal: options?.signal, resolve });
        }),
    );
    const { rerender, unmount } = render(
      <I18nProvider>
        <UserActivityHistory userId="u-1" />
      </I18nProvider>,
    );
    await user.selectOptions(screen.getByLabelText('Activity review purpose'), 'FRAUD');
    await user.click(screen.getByRole('button', { name: 'Start' }));
    await waitFor(() => expect(pending.length).toBe(1));
    expect(pending[0].path).toBe(
      '/api/v1/admin/users/u-1/activity?purpose=FRAUD&kind=ALL&page=0&size=25',
    );
    expect(pending[0].signal?.aborted).toBe(false);

    // Switching accounts stops the timeline immediately: the old request is
    // aborted and the new account is not fetched until Start is pressed.
    rerender(
      <I18nProvider>
        <UserActivityHistory userId="u-2" />
      </I18nProvider>,
    );
    expect(pending[0].signal?.aborted).toBe(true);
    expect(apiMock).toHaveBeenCalledTimes(1);

    await act(async () => {
      pending[0].resolve(activityPage([activity({ text: 'stale u-1 row' })]));
      await Promise.resolve();
    });
    expect(screen.queryByText('stale u-1 row')).toBeNull();

    await user.click(screen.getByRole('button', { name: 'Start' }));
    await waitFor(() => expect(pending.length).toBe(2));
    expect(pending[1].path).toBe(
      '/api/v1/admin/users/u-2/activity?purpose=FRAUD&kind=ALL&page=0&size=25',
    );
    await act(async () => {
      pending[1].resolve(activityPage([activity({ id: 'u2', text: 'u-2 row' })]));
    });
    expect(await screen.findByText('u-2 row')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Refresh' }));
    await waitFor(() => expect(pending.length).toBe(3));
    expect(pending[2].signal?.aborted).toBe(false);
    unmount();
    expect(pending[2].signal?.aborted).toBe(true);
  });

  it('clears loaded history when the user id input changes and loads the next id on demand', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(activityPage([activity({ id: 'u1', text: 'u1 feed post' })]));
    renderHistory();

    await user.type(screen.getByLabelText('User ID'), UID);
    await user.selectOptions(screen.getByLabelText('Activity review purpose'), 'FRAUD');
    await user.click(screen.getByRole('button', { name: 'View activity' }));
    expect(await screen.findByText('u1 feed post')).toBeInTheDocument();
    expect(apiMock).toHaveBeenCalledWith(
      `/api/v1/admin/users/${UID}/activity?purpose=FRAUD&kind=ALL&page=0&size=25`,
      expect.objectContaining({ signal: expect.anything() }),
    );

    await user.clear(screen.getByLabelText('User ID'));
    await user.type(screen.getByLabelText('User ID'), UID2);
    expect(screen.queryByText('u1 feed post')).toBeNull();
    expect(screen.getByRole('button', { name: 'Start' })).toBeDisabled();

    apiMock.mockResolvedValue(activityPage([activity({ id: 'u2', text: 'u2 feed post' })]));
    await user.click(screen.getByRole('button', { name: 'View activity' }));
    expect(apiMock).toHaveBeenLastCalledWith(
      `/api/v1/admin/users/${UID2}/activity?purpose=FRAUD&kind=ALL&page=0&size=25`,
      expect.objectContaining({ signal: expect.anything() }),
    );
    expect(await screen.findByText('u2 feed post')).toBeInTheDocument();
    expect(screen.queryByText('u1 feed post')).toBeNull();
  });

  it('uses the Vietnamese labels for the gate and encrypted state', async () => {
    localStorage.setItem('admin.lang', 'vi');
    const user = userEvent.setup();
    apiMock.mockResolvedValue(
      activityPage([
        activity({
          id: 'm',
          kind: 'MESSAGE',
          state: 'ENCRYPTED',
          text: null,
          meta: { conversationType: 'DIRECT', conversationId: 'c1', type: 'TEXT', seq: 1 },
        }),
      ]),
    );
    renderHistory({ userId: 'u-1' });

    await user.selectOptions(await screen.findByLabelText('Mục đích tra cứu hoạt động'), 'FRAUD');
    await user.click(screen.getByRole('button', { name: 'Bắt đầu' }));
    expect(
      await screen.findByText('Mã hóa đầu cuối — không hiển thị nội dung'),
    ).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Lịch sử người dùng' })).toBeInTheDocument();
  });

  it('keeps keyboard focus on a stable anchor while paging replaces the list', async () => {
    const user = userEvent.setup();
    apiMock.mockImplementation((path: string) => {
      const p = new URLSearchParams(path.split('?')[1]);
      const pageNum = Number(p.get('page') || 0);
      return Promise.resolve(activityPage(
        [activity({ id: `p-${pageNum}`, text: `page ${pageNum} post` })],
        { page: pageNum, total: 60 },
      ));
    });
    renderHistory({ userId: 'u-1' });
    await user.selectOptions(screen.getByLabelText('Activity review purpose'), 'FRAUD');
    await user.click(screen.getByRole('button', { name: 'Start' }));
    await screen.findByText('page 0 post');
    await user.click(screen.getByRole('button', { name: 'Next' }));
    expect(document.activeElement).not.toBe(document.body);
    expect(document.activeElement).toHaveAttribute('aria-label', 'User history');
    expect(await screen.findByText('page 1 post')).toBeInTheDocument();
  });
});
