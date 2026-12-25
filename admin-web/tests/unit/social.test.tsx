import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import SocialPage from '../../src/pages/SocialPage';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider } from '../../src/auth';
import { ApiException, type SocialAdminState, type SocialAnnouncement } from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;

const announcement = (over: Partial<SocialAnnouncement> = {}): SocialAnnouncement => ({
  titleVi: 'Tiêu đề VI',
  bodyVi: 'Nội dung VI',
  titleEn: 'Title EN',
  bodyEn: 'Body EN',
  ...over,
});

const EMPTY_EMAIL_STATUS = {
  mailAvailable: false,
  autoReleaseEmailEnabled: false,
  eligibleRecipientCount: 0,
  emailAnnouncedVersionCode: 0,
  emailAnnouncedAt: null,
  currentAppUpdate: null,
  history: [],
};

const socialState = (over: Partial<SocialAdminState> = {}): SocialAdminState => ({
  revision: 1,
  webEnabled: false,
  videoUploadsEnabled: false,
  draft: null,
  published: null,
  publishedAt: null,
  ...over,
});

function stubRoutes(options: {
  role?: 'ADMIN' | 'MODERATOR';
  state?: SocialAdminState;
  getError?: unknown;
} = {}) {
  const role = options.role ?? 'ADMIN';
  let current = options.state ?? socialState();
  apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
    if (path === '/api/v1/admin/me') {
      return Promise.resolve({ userId: 'staff-1', role, displayName: 'Staff QA' });
    }
    if (path === '/api/v1/admin/social/settings' && (!opts || opts.method === undefined)) {
      if (options.getError) return Promise.reject(options.getError);
      return Promise.resolve(current);
    }
    if (path.startsWith('/api/v1/admin/social/settings/email-broadcasts?')) {
      return Promise.resolve(EMPTY_EMAIL_STATUS);
    }
    return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
  });
  return {
    setState: (next: SocialAdminState) => {
      current = next;
    },
  };
}

function renderPage({ lang }: { lang?: 'en' | 'vi' } = {}) {
  sessionStorage.setItem('admin.accessToken', 'tok');
  if (lang) localStorage.setItem('admin.lang', lang);
  return render(
    <I18nProvider>
      <MemoryRouter initialEntries={['/social']}>
        <SessionProvider>
          <SocialPage />
        </SessionProvider>
      </MemoryRouter>
    </I18nProvider>,
  );
}

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
});

describe('SocialPage', () => {
  it('renders localized EN admin-only notice for MODERATOR without requesting settings', async () => {
    stubRoutes({ role: 'MODERATOR' });
    const { container } = renderPage({ lang: 'en' });

    expect(await screen.findByText('Admin access required')).toBeInTheDocument();
    expect(
      screen.getByText('Only administrators can view or manage Web Social settings and announcements.'),
    ).toBeInTheDocument();
    await waitFor(() => expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/me'));
    expect(apiMock).not.toHaveBeenCalledWith('/api/v1/admin/social/settings');
    expect(apiMock).not.toHaveBeenCalledWith('/api/v1/admin/social/settings', expect.anything());
    expect(screen.queryByRole('button', { name: 'Retry' })).toBeNull();
    expect(screen.queryByText('Something went wrong')).toBeNull();
    expect(container.textContent).not.toMatch(/\b(social|common)\.[a-z]/);
  });

  it('renders localized VI admin-only notice for MODERATOR without requesting settings', async () => {
    stubRoutes({ role: 'MODERATOR' });
    const { container } = renderPage({ lang: 'vi' });

    expect(await screen.findByText('Cần quyền quản trị viên')).toBeInTheDocument();
    expect(
      screen.getByText('Chỉ quản trị viên mới có thể xem hoặc quản lý cài đặt và thông báo Mạng xã hội web.'),
    ).toBeInTheDocument();
    await waitFor(() => expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/me'));
    expect(apiMock).not.toHaveBeenCalledWith('/api/v1/admin/social/settings');
    expect(screen.queryByRole('button', { name: 'Thử lại' })).toBeNull();
    expect(container.textContent).not.toMatch(/\b(social|common)\.[a-z]/);
  });

  it('loads settings for ADMIN and retries on initial failure', async () => {
    const user = userEvent.setup();
    let fail = true;
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'staff-1', role: 'ADMIN', displayName: 'Admin QA' });
      }
      if (path === '/api/v1/admin/social/settings') {
        return fail
          ? Promise.reject(new ApiException(500, 'SERVER_ERROR', 'boom'))
          : Promise.resolve(socialState({ webEnabled: true }));
      }
      if (path.startsWith('/api/v1/admin/social/settings/email-broadcasts?')) {
        return Promise.resolve(EMPTY_EMAIL_STATUS);
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });
    renderPage();

    expect(await screen.findByRole('alert')).toHaveTextContent('NexaChat could not complete the request. Try again in a moment.');
    expect(screen.getByRole('button', { name: 'Retry' })).toBeEnabled();
    fail = false;
    await user.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByRole('heading', { name: 'Feature switches' })).toBeInTheDocument();
    expect(screen.getByRole('checkbox', { name: /Web Social feed/ })).toBeChecked();
  });

  it('toggles flags, supports cancel, and saves while preserving unsaved draft edits', async () => {
    const user = userEvent.setup();
    stubRoutes({ state: socialState({ draft: announcement() }) });
    renderPage();

    await screen.findByRole('heading', { name: 'Feature switches' });
    const saveFlagsBtn = screen.getByRole('button', { name: 'Save switches' });
    expect(saveFlagsBtn).toBeDisabled();

    const viGroup = screen.getByRole('group', { name: 'Tiếng Việt' });
    const viTitle = viGroup.querySelector('input') as HTMLInputElement;
    await user.clear(viTitle);
    await user.type(viTitle, 'Bản nháp chưa lưu');

    await user.click(screen.getByRole('checkbox', { name: /Web Social feed/ }));
    expect(saveFlagsBtn).toBeEnabled();

    // Cancel does not fire PATCH
    await user.click(saveFlagsBtn);
    const cancelDialog = screen.getByRole('alertdialog', { name: 'Apply these switches?' });
    await user.click(within(cancelDialog).getByRole('button', { name: 'Cancel' }));
    expect(screen.queryByRole('alertdialog')).toBeNull();
    expect(apiMock).not.toHaveBeenCalledWith(
      '/api/v1/admin/social/settings/flags',
      expect.anything(),
    );

    // Confirm sends PATCH and preserves unsaved draft edits
    await user.click(saveFlagsBtn);
    const confirmDialog = screen.getByRole('alertdialog', { name: 'Apply these switches?' });
    apiMock.mockResolvedValueOnce(
      socialState({ revision: 2, webEnabled: true, draft: announcement() }),
    );
    await user.click(within(confirmDialog).getByRole('button', { name: 'Confirm' }));

    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/social/settings/flags', {
        method: 'PATCH',
        body: { expectedRevision: 1, webEnabled: true, videoUploadsEnabled: false },
      }),
    );
    expect(await screen.findByRole('status')).toHaveTextContent('Switches updated');
    expect(viTitle).toHaveValue('Bản nháp chưa lưu');
  });

  it('validates whitespace and over-limit draft fields with aria-invalid and toggles preview language', async () => {
    const user = userEvent.setup();
    stubRoutes({
      state: socialState({
        draft: announcement(),
        published: announcement({
          titleVi: 'Đang chạy VI',
          bodyVi: 'Nội dung live VI',
          titleEn: 'Live EN',
          bodyEn: 'Live body EN',
        }),
      }),
    });
    renderPage();

    await screen.findByRole('heading', { name: 'Live announcement' });
    const viGroup = screen.getByRole('group', { name: 'Tiếng Việt' });
    const enGroup = screen.getByRole('group', { name: 'English' });
    const viTitle = viGroup.querySelector('input') as HTMLInputElement;
    const enBody = enGroup.querySelector('textarea') as HTMLTextAreaElement;
    const saveDraftBtn = screen.getByRole('button', { name: 'Save draft' });

    // Preview defaults to the console locale (en) and toggles between EN and VI
    const previewCard = document.querySelector('.social-preview-card') as HTMLElement;
    const liveCard = document.querySelector('.social-live') as HTMLElement;
    expect(previewCard).toHaveTextContent('Title EN');
    expect(liveCard).toHaveTextContent('Live EN — Live body EN');

    await user.selectOptions(screen.getByLabelText('Preview language'), 'vi');
    expect(previewCard).toHaveTextContent('Tiêu đề VI');
    expect(liveCard).toHaveTextContent('Đang chạy VI — Nội dung live VI');

    // Whitespace-only disables Save draft
    await user.clear(viTitle);
    await user.type(viTitle, '   ');
    expect(saveDraftBtn).toBeDisabled();
    expect(viTitle).not.toHaveAttribute('aria-invalid');

    // Over-limit title sets aria-invalid and inline hint
    fireEvent.change(viTitle, { target: { value: 'x'.repeat(105) } });
    expect(viTitle).toHaveAttribute('aria-invalid', 'true');
    expect(within(viGroup).getByText('Exceeds the 100-character limit')).toBeInTheDocument();
    expect(saveDraftBtn).toBeDisabled();

    // Restore valid title and test over-limit body
    fireEvent.change(viTitle, { target: { value: 'Hợp lệ' } });
    expect(viTitle).not.toHaveAttribute('aria-invalid');

    fireEvent.change(enBody, { target: { value: 'b'.repeat(505) } });
    expect(enBody).toHaveAttribute('aria-invalid', 'true');
    expect(within(enGroup).getByText('Exceeds the 500-character limit')).toBeInTheDocument();
    expect(saveDraftBtn).toBeDisabled();
  });

  it('saveDraft 409 conflict preserves unsaved edits when state.draft was non-null and retries with new revision', async () => {
    const user = userEvent.setup();
    const initialDraft = announcement();
    const { setState } = stubRoutes({ state: socialState({ revision: 1, draft: initialDraft }) });
    renderPage();

    await screen.findByRole('heading', { name: 'Live announcement' });
    const viTitle = screen.getByRole('group', { name: 'Tiếng Việt' }).querySelector('input') as HTMLInputElement;
    const enBody = screen.getByRole('group', { name: 'English' }).querySelector('textarea') as HTMLTextAreaElement;

    await user.clear(viTitle);
    await user.type(viTitle, 'Tiêu đề mới chưa lưu');
    await user.clear(enBody);
    await user.type(enBody, 'Unsaved English body');

    // Simulate another admin toggling a flag (revision 1 -> 2, draft unchanged)
    setState(socialState({ revision: 2, webEnabled: true, draft: initialDraft }));
    apiMock.mockRejectedValueOnce(new ApiException(409, 'SOCIAL_SETTINGS_CONFLICT', 'stale'));
    await user.click(screen.getByRole('button', { name: 'Save draft' }));

    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Another admin saved changes first. The page reloaded the latest state — review and retry.',
    );
    expect(viTitle).toHaveValue('Tiêu đề mới chưa lưu');
    expect(enBody).toHaveValue('Unsaved English body');

    // Retry uses refreshed revision 2 and clears the conflict banner
    const savedDraft = announcement({ titleVi: 'Tiêu đề mới chưa lưu', bodyEn: 'Unsaved English body' });
    apiMock.mockResolvedValueOnce(
      socialState({ revision: 3, webEnabled: true, draft: savedDraft }),
    );
    await user.click(screen.getByRole('button', { name: 'Save draft' }));

    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/social/settings/announcement/draft', {
        method: 'PUT',
        body: {
          expectedRevision: 2,
          titleVi: 'Tiêu đề mới chưa lưu',
          bodyVi: 'Nội dung VI',
          titleEn: 'Title EN',
          bodyEn: 'Unsaved English body',
        },
      }),
    );
    expect(screen.queryByRole('alert')).toBeNull();
    expect(await screen.findByRole('status')).toHaveTextContent('Draft saved');
  });

  it('saveDraft 409 conflict preserves unsaved edits when state.draft was null', async () => {
    const user = userEvent.setup();
    const { setState } = stubRoutes({ state: socialState({ revision: 1, draft: null }) });
    renderPage();

    await screen.findByRole('heading', { name: 'Live announcement' });
    const viGroup = screen.getByRole('group', { name: 'Tiếng Việt' });
    const enGroup = screen.getByRole('group', { name: 'English' });
    await user.type(viGroup.querySelector('input') as HTMLInputElement, 'Nháp đầu tiên');
    await user.type(viGroup.querySelector('textarea') as HTMLTextAreaElement, 'Nội dung đầu tiên');
    await user.type(enGroup.querySelector('input') as HTMLInputElement, 'First draft');
    await user.type(enGroup.querySelector('textarea') as HTMLTextAreaElement, 'First body');

    setState(socialState({ revision: 2, webEnabled: true, draft: null }));
    apiMock.mockRejectedValueOnce(new ApiException(409, 'SOCIAL_SETTINGS_CONFLICT', 'stale'));
    await user.click(screen.getByRole('button', { name: 'Save draft' }));

    expect(await screen.findByRole('alert')).toHaveTextContent(/Another admin saved changes first/);
    expect(viGroup.querySelector('input')).toHaveValue('Nháp đầu tiên');
    expect(enGroup.querySelector('textarea')).toHaveValue('First body');
  });

  it('saveDraft 409 retains local draft edit even when another admin changed the server draft', async () => {
    const user = userEvent.setup();
    const { setState } = stubRoutes({ state: socialState({ revision: 1, draft: announcement() }) });
    renderPage();

    await screen.findByRole('heading', { name: 'Live announcement' });
    const viTitle = screen.getByRole('group', { name: 'Tiếng Việt' }).querySelector('input') as HTMLInputElement;
    await user.clear(viTitle);
    await user.type(viTitle, 'Local edit');

    setState(
      socialState({
        revision: 2,
        draft: announcement({ titleVi: 'Server authoritative title' }),
      }),
    );
    apiMock.mockRejectedValueOnce(new ApiException(409, 'SOCIAL_SETTINGS_CONFLICT', 'stale'));
    await user.click(screen.getByRole('button', { name: 'Save draft' }));

    expect(await screen.findByRole('alert')).toHaveTextContent(/Another admin saved changes first/);
    await waitFor(() => expect(viTitle).toHaveValue('Local edit'));
  });

  it('saveFlags 409 adopts authoritative server draft when local draft is untouched', async () => {
    const user = userEvent.setup();
    const { setState } = stubRoutes({ state: socialState({ revision: 1, draft: announcement() }) });
    renderPage();

    await screen.findByRole('heading', { name: 'Live announcement' });
    const viTitle = screen.getByRole('group', { name: 'Tiếng Việt' }).querySelector('input') as HTMLInputElement;

    setState(
      socialState({
        revision: 2,
        draft: announcement({ titleVi: 'Server authoritative title' }),
      }),
    );
    await user.click(screen.getByRole('checkbox', { name: /Web Social feed/ }));
    await user.click(screen.getByRole('button', { name: 'Save switches' }));
    apiMock.mockRejectedValueOnce(new ApiException(409, 'SOCIAL_SETTINGS_CONFLICT', 'stale'));
    await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'Confirm' }));

    expect(await screen.findByRole('alert')).toHaveTextContent(/Another admin saved changes first/);
    await waitFor(() => expect(viTitle).toHaveValue('Server authoritative title'));
  });

  it('publishes, unpublishes, and handles 409 conflicts on flags/publish/unpublish', async () => {
    const user = userEvent.setup();
    const draft = announcement();
    const { setState } = stubRoutes({ state: socialState({ revision: 1, draft }) });
    renderPage();

    await screen.findByRole('heading', { name: 'Live announcement' });
    const viTitle = screen.getByRole('group', { name: 'Tiếng Việt' }).querySelector('input') as HTMLInputElement;
    await user.clear(viTitle);
    await user.type(viTitle, 'Unsaved local edit');

    // saveFlags 409 preserves draft
    setState(socialState({ revision: 2, webEnabled: true, draft }));
    await user.click(screen.getByRole('checkbox', { name: /Web Social feed/ }));
    await user.click(screen.getByRole('button', { name: 'Save switches' }));
    apiMock.mockRejectedValueOnce(new ApiException(409, 'SOCIAL_SETTINGS_CONFLICT', 'stale'));
    await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'Confirm' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(/Another admin saved changes first/);
    expect(viTitle).toHaveValue('Unsaved local edit');

    // Publish stays disabled until the visible edits are saved.
    expect(screen.getByRole('button', { name: 'Publish' })).toBeDisabled();
    const editedDraft = announcement({ titleVi: 'Unsaved local edit' });
    setState(socialState({ revision: 3, webEnabled: true, draft }));
    apiMock.mockResolvedValueOnce(
      socialState({ revision: 3, webEnabled: true, draft: editedDraft }),
    );
    await user.click(screen.getByRole('button', { name: 'Save draft' }));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Publish' })).toBeEnabled());
    expect(viTitle).toHaveValue('Unsaved local edit');

    // Publish 409 reloads the saved draft, then happy-path publish succeeds.
    setState(socialState({ revision: 4, webEnabled: true, draft: editedDraft }));
    await user.click(screen.getByRole('button', { name: 'Publish' }));
    apiMock.mockRejectedValueOnce(new ApiException(409, 'SOCIAL_SETTINGS_CONFLICT', 'stale'));
    await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(viTitle).toHaveValue('Unsaved local edit');

    await user.click(screen.getByRole('button', { name: 'Publish' }));
    apiMock.mockResolvedValueOnce(
      socialState({ revision: 5, webEnabled: true, draft: editedDraft, published: editedDraft }),
    );
    await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'Confirm' }));
    await user.selectOptions(screen.getByLabelText('Preview language'), 'vi');
    expect(await screen.findByText(/Unsaved local edit — Nội dung VI/)).toBeInTheDocument();
    expect(viTitle).toHaveValue('Unsaved local edit');

    // Take down (unpublish) opens danger confirm and succeeds
    await user.click(screen.getByRole('button', { name: 'Take down' }));
    const unpublishDialog = screen.getByRole('alertdialog', { name: 'Take the live announcement down?' });
    const unpublishConfirm = within(unpublishDialog).getByRole('button', { name: 'Confirm' });
    expect(unpublishConfirm).toHaveClass('btn danger');
    apiMock.mockResolvedValueOnce(
      socialState({ revision: 6, webEnabled: true, draft: editedDraft, published: null }),
    );
    await user.click(unpublishConfirm);
    expect(await screen.findByText('Nothing is live right now.')).toBeInTheDocument();
  });

  it('keeps unsaved draft text across Refresh and blocks publishing stale text', async () => {
    const user = userEvent.setup();
    stubRoutes({ state: socialState({ revision: 1, draft: announcement() }) });
    renderPage();

    await screen.findByRole('heading', { name: 'Live announcement' });
    const viTitle = screen.getByRole('group', { name: 'Tiếng Việt' }).querySelector('input') as HTMLInputElement;
    await user.clear(viTitle);
    await user.type(viTitle, 'My unsaved edit');
    await user.click(screen.getByRole('button', { name: 'Refresh' }));

    await waitFor(() => expect(screen.getByRole('button', { name: 'Refresh' })).toBeEnabled());
    expect(viTitle).toHaveValue('My unsaved edit');
    expect(screen.getByRole('button', { name: 'Publish' })).toBeDisabled();
  });

  it('adopts a newer server draft on Refresh after a local draft save', async () => {
    const user = userEvent.setup();
    const saved = socialState({ revision: 2, draft: announcement({ titleVi: 'Saved VI' }) });
    const newer = socialState({ revision: 3, draft: announcement({ titleVi: 'Other admin VI' }) });
    let gets = 0;
    apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'staff-1', role: 'ADMIN', displayName: 'Staff QA' });
      }
      if (path === '/api/v1/admin/social/settings' && (!opts || opts.method === undefined)) {
        gets += 1;
        return Promise.resolve(
          gets === 1 ? socialState({ revision: 1, draft: announcement() }) : newer,
        );
      }
      if (path.startsWith('/api/v1/admin/social/settings/email-broadcasts?')) {
        return Promise.resolve(EMPTY_EMAIL_STATUS);
      }
      if (path === '/api/v1/admin/social/settings/announcement/draft' && opts?.method === 'PUT') {
        return Promise.resolve(saved);
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });
    renderPage();
    await screen.findByRole('heading', { name: 'Live announcement' });
    const viTitle = screen.getByRole('group', { name: 'Tiếng Việt' }).querySelector('input') as HTMLInputElement;
    await user.clear(viTitle);
    await user.type(viTitle, 'Saved VI');
    await user.click(screen.getByRole('button', { name: 'Save draft' }));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Save draft' })).toBeDisabled());
    expect(viTitle).toHaveValue('Saved VI');

    await user.click(screen.getByRole('button', { name: 'Refresh' }));
    await waitFor(() => expect(viTitle).toHaveValue('Other admin VI'));
  });

  it('shows non-409 mutation errors without reloading settings or emitting raw i18n keys', async () => {
    const user = userEvent.setup();
    stubRoutes({ state: socialState({ draft: announcement() }) });
    const { container } = renderPage();

    await screen.findByRole('heading', { name: 'Live announcement' });
    const initialGets = apiMock.mock.calls.filter(([p]) => p === '/api/v1/admin/social/settings').length;
    const viTitle = screen.getByRole('group', { name: 'Tiếng Việt' }).querySelector('input') as HTMLInputElement;
    expect(screen.getByRole('button', { name: 'Save draft' })).toBeDisabled();
    await user.type(viTitle, ' edited');
    expect(screen.getByRole('button', { name: 'Save draft' })).toBeEnabled();

    apiMock.mockRejectedValueOnce(new ApiException(500, 'SERVER_ERROR', 'boom'));
    await user.click(screen.getByRole('button', { name: 'Save draft' }));

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('NexaChat could not complete the request. Try again in a moment.');
    expect(apiMock.mock.calls.filter(([p]) => p === '/api/v1/admin/social/settings').length).toBe(
      initialGets,
    );
    expect(container.textContent).not.toMatch(/\b(social|common)\.[a-z]/);
  });

  it('merges 409 conflict per field so untouched fields adopt server edits while edited fields stay local', async () => {
    const user = userEvent.setup();
    const { setState } = stubRoutes({ state: socialState({ revision: 1, draft: announcement() }) });
    renderPage();

    await screen.findByRole('heading', { name: 'Live announcement' });
    const viGroup = screen.getByRole('group', { name: 'Tiếng Việt' });
    const enGroup = screen.getByRole('group', { name: 'English' });
    const viTitle = viGroup.querySelector('input') as HTMLInputElement;
    const viBody = viGroup.querySelector('textarea') as HTMLTextAreaElement;
    const enTitle = enGroup.querySelector('input') as HTMLInputElement;
    const enBody = enGroup.querySelector('textarea') as HTMLTextAreaElement;

    // Edit only viTitle locally; another admin concurrently updates titleEn and bodyVi.
    await user.clear(viTitle);
    await user.type(viTitle, 'Local VI title');

    setState(
      socialState({
        revision: 2,
        draft: announcement({
          titleEn: 'Server EN title',
          bodyVi: 'Server VI body',
        }),
      }),
    );
    apiMock.mockRejectedValueOnce(new ApiException(409, 'SOCIAL_SETTINGS_CONFLICT', 'stale'));
    await user.click(screen.getByRole('button', { name: 'Save draft' }));

    expect(await screen.findByRole('alert')).toHaveTextContent(/Another admin saved changes first/);
    await waitFor(() => expect(enTitle).toHaveValue('Server EN title'));
    expect(viBody).toHaveValue('Server VI body');
    expect(viTitle).toHaveValue('Local VI title');
    expect(enBody).toHaveValue('Body EN');

    apiMock.mockResolvedValueOnce(
      socialState({
        revision: 3,
        draft: announcement({
          titleVi: 'Local VI title',
          bodyVi: 'Server VI body',
          titleEn: 'Server EN title',
          bodyEn: 'Body EN',
        }),
      }),
    );
    await user.click(screen.getByRole('button', { name: 'Save draft' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/social/settings/announcement/draft', {
        method: 'PUT',
        body: {
          expectedRevision: 2,
          titleVi: 'Local VI title',
          bodyVi: 'Server VI body',
          titleEn: 'Server EN title',
          bodyEn: 'Body EN',
        },
      }),
    );
  });

  it('merges 409 conflict per field when before.draft was null and server created a draft', async () => {
    const user = userEvent.setup();
    const { setState } = stubRoutes({ state: socialState({ revision: 1, draft: null }) });
    renderPage();

    await screen.findByRole('heading', { name: 'Live announcement' });
    const viGroup = screen.getByRole('group', { name: 'Tiếng Việt' });
    const enGroup = screen.getByRole('group', { name: 'English' });
    const viTitle = viGroup.querySelector('input') as HTMLInputElement;
    const viBody = viGroup.querySelector('textarea') as HTMLTextAreaElement;
    const enTitle = enGroup.querySelector('input') as HTMLInputElement;
    const enBody = enGroup.querySelector('textarea') as HTMLTextAreaElement;

    // Fill all four so Save draft is enabled, then change only viTitle? Wait: from null,
    // any non-empty field differs from EMPTY_DRAFT; test editing viTitle + viBody while
    // server created enTitle + enBody (or simulate 409 via flags/publish or saveDraft).
    // Here we fill viTitle, enTitle, viBody, enBody? Wait: if we fill all 4, all 4 differ from EMPTY_DRAFT.
    // To have untouched fields with before.draft === null, trigger 409 from Save switches (flags) after typing only viTitle!
    await user.type(viTitle, 'My new VI title');
    await user.click(screen.getByRole('checkbox', { name: /Web Social feed/ }));
    setState(
      socialState({
        revision: 2,
        draft: {
          titleVi: 'Server VI title',
          bodyVi: 'Server VI body',
          titleEn: 'Server EN title',
          bodyEn: 'Server EN body',
        },
      }),
    );
    await user.click(screen.getByRole('button', { name: 'Save switches' }));
    apiMock.mockRejectedValueOnce(new ApiException(409, 'SOCIAL_SETTINGS_CONFLICT', 'stale'));
    await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'Confirm' }));

    expect(await screen.findByRole('alert')).toHaveTextContent(/Another admin saved changes first/);
    await waitFor(() => expect(viBody).toHaveValue('Server VI body'));
    expect(enTitle).toHaveValue('Server EN title');
    expect(enBody).toHaveValue('Server EN body');
    expect(viTitle).toHaveValue('My new VI title');
  });

  it('preserves unsaved flag checkboxes across saveDraft, publish, and unpublish', async () => {
    const user = userEvent.setup();
    const draft = announcement();
    stubRoutes({ state: socialState({ revision: 1, draft }) });
    renderPage();

    await screen.findByRole('heading', { name: 'Live announcement' });
    const webCheckbox = screen.getByRole('checkbox', { name: /Web Social feed/ });
    const videoCheckbox = screen.getByRole('checkbox', { name: /Video uploads/ });
    const saveFlagsBtn = screen.getByRole('button', { name: 'Save switches' });

    await user.click(webCheckbox);
    expect(webCheckbox).toBeChecked();
    expect(saveFlagsBtn).toBeEnabled();

    const viTitle = screen.getByRole('group', { name: 'Tiếng Việt' }).querySelector('input') as HTMLInputElement;
    await user.clear(viTitle);
    await user.type(viTitle, 'Updated VI');

    const updatedDraft = announcement({ titleVi: 'Updated VI' });
    apiMock.mockResolvedValueOnce(
      socialState({ revision: 2, webEnabled: false, videoUploadsEnabled: false, draft: updatedDraft }),
    );
    await user.click(screen.getByRole('button', { name: 'Save draft' }));
    expect(await screen.findByRole('status')).toHaveTextContent('Draft saved');
    expect(webCheckbox).toBeChecked();
    expect(saveFlagsBtn).toBeEnabled();

    await user.click(videoCheckbox);
    expect(videoCheckbox).toBeChecked();

    await user.click(screen.getByRole('button', { name: 'Publish' }));
    apiMock.mockResolvedValueOnce(
      socialState({ revision: 3, webEnabled: false, videoUploadsEnabled: false, draft: updatedDraft, published: updatedDraft }),
    );
    await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'Confirm' }));
    await user.selectOptions(screen.getByLabelText('Preview language'), 'vi');
    expect(await screen.findByText(/Updated VI — Nội dung VI/)).toBeInTheDocument();
    expect(webCheckbox).toBeChecked();
    expect(videoCheckbox).toBeChecked();

    await user.click(screen.getByRole('button', { name: 'Take down' }));
    apiMock.mockResolvedValueOnce(
      socialState({ revision: 4, webEnabled: false, videoUploadsEnabled: false, draft: updatedDraft, published: null }),
    );
    await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'Confirm' }));
    expect(await screen.findByText('Nothing is live right now.')).toBeInTheDocument();
    expect(webCheckbox).toBeChecked();
    expect(videoCheckbox).toBeChecked();
  });

  it('displays trimmed character counts matching validation parity', async () => {
    stubRoutes({ state: socialState({ draft: announcement() }) });
    renderPage();

    await screen.findByRole('heading', { name: 'Live announcement' });
    const viGroup = screen.getByRole('group', { name: 'Tiếng Việt' });
    const viTitle = viGroup.querySelector('input') as HTMLInputElement;
    const viBody = viGroup.querySelector('textarea') as HTMLTextAreaElement;
    const saveDraftBtn = screen.getByRole('button', { name: 'Save draft' });

    fireEvent.change(viTitle, { target: { value: `  ${'a'.repeat(99)}  ` } });
    expect(within(viGroup).getByText('Title — 99/100')).toBeInTheDocument();
    expect(viTitle).not.toHaveAttribute('aria-invalid');
    expect(saveDraftBtn).toBeEnabled();

    fireEvent.change(viBody, { target: { value: `  ${'b'.repeat(501)}  ` } });
    expect(within(viGroup).getByText('Body — 501/500')).toBeInTheDocument();
    expect(viBody).toHaveAttribute('aria-invalid', 'true');
    expect(within(viGroup).getByText('Exceeds the 500-character limit')).toBeInTheDocument();
    expect(saveDraftBtn).toBeDisabled();
  });

  it('disables Refresh while settingsBusy mutation is in flight (WD-19)', async () => {
    const user = userEvent.setup();
    let resolvePut!: (value: unknown) => void;
    apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'staff-1', role: 'ADMIN', displayName: 'Staff QA' });
      }
      if (path === '/api/v1/admin/social/settings' && (!opts?.method || opts.method === 'GET')) {
        return Promise.resolve(socialState({ draft: announcement() }));
      }
      if (path === '/api/v1/admin/social/settings/announcement/draft' && opts?.method === 'PUT') {
        return new Promise((resolve) => {
          resolvePut = resolve;
        });
      }
      if (path.startsWith('/api/v1/admin/social/settings/email-broadcasts?')) {
        return Promise.resolve(EMPTY_EMAIL_STATUS);
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });
    renderPage();

    const refreshBtn = await screen.findByRole('button', { name: 'Refresh' });
    const viGroup = screen.getByRole('group', { name: 'Tiếng Việt' });
    const viTitle = viGroup.querySelector('input') as HTMLInputElement;
    fireEvent.change(viTitle, { target: { value: 'Updated VI' } });
    await user.click(screen.getByRole('button', { name: 'Save draft' }));

    expect(refreshBtn).toBeDisabled();

    resolvePut(socialState({ revision: 2, draft: announcement({ titleVi: 'Updated VI' }) }));
    await waitFor(() => expect(refreshBtn).toBeEnabled());
  });

  it('renders release email broadcast card, sends test email, and triggers release broadcast', async () => {
    const user = userEvent.setup();
    apiMock.mockImplementation((path: string, opts?: { method?: string; body?: unknown }) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'staff-1', role: 'ADMIN', displayName: 'Admin QA' });
      }
      if (path === '/api/v1/admin/social/settings' && (!opts?.method || opts.method === 'GET')) {
        return Promise.resolve(socialState({ revision: 3, draft: announcement() }));
      }
      if (path.startsWith('/api/v1/admin/social/settings/email-broadcasts?')) {
        return Promise.resolve({
          mailAvailable: true,
          autoReleaseEmailEnabled: true,
          eligibleRecipientCount: 42,
          emailAnnouncedVersionCode: 1002102,
          emailAnnouncedAt: '2026-12-23T10:00:00Z',
          currentAppUpdate: {
            latestVersionCode: 1002103,
            latestVersionName: '1.2.103',
            minSupportedVersionCode: 1002050,
            releasedAt: '2026-12-23T11:00:00Z',
            gracePeriodDays: 15,
            apkUrl: 'https://github.com/JasonTM17/Nexachat_AppJ/releases/download/v1.2.103/app.apk',
            sha256: 'a'.repeat(64),
            releaseNotes: '- Faster sync',
          },
          history: [
            {
              id: 'b-1',
              sourceType: 'APP_RELEASE_AUTO',
              releaseKey: 'release-v1002102',
              category: 'APP_UPDATE',
              versionCode: 1002102,
              versionName: '1.2.102',
              status: 'COMPLETED',
              totalCount: 40,
              sentCount: 40,
              failedCount: 0,
              skippedCount: 0,
              startedAt: '2026-12-23T10:00:00Z',
              completedAt: '2026-12-23T10:01:00Z',
            },
          ],
        });
      }
      if (path === '/api/v1/admin/social/settings/email-broadcasts/test' && opts?.method === 'POST') {
        return Promise.resolve({ sent: true, category: 'APP_UPDATE' });
      }
      if (path === '/api/v1/admin/social/settings/email-broadcasts/release' && opts?.method === 'POST') {
        return Promise.resolve({ accepted: true, versionCode: 1002103, versionName: '1.2.103', alreadyAnnounced: false });
      }
      if (path === '/api/v1/admin/social/settings/announcement/publish' && opts?.method === 'POST') {
        return Promise.resolve(socialState({ revision: 4, draft: announcement(), published: announcement() }));
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });

    renderPage();

    expect(await screen.findByRole('heading', { name: 'Release email notifications' })).toBeInTheDocument();
    expect(screen.getByText('release-v1002102')).toBeInTheDocument();
    expect(within(screen.getByRole('table')).getByText('App update')).toBeInTheDocument();
    expect(screen.getByText('40 / 40')).toBeInTheDocument();

    // Send release test email
    await user.click(screen.getByRole('button', { name: 'Send release test email' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith(
        '/api/v1/admin/social/settings/email-broadcasts/test',
        expect.objectContaining({ method: 'POST', body: { useDraft: false } }),
      ),
    );
    expect(await screen.findByRole('status')).toHaveTextContent('Test email sent to your verified address.');

    // Trigger release broadcast
    await user.click(screen.getByRole('button', { name: 'Broadcast current release' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Email all verified users about this release?' });
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith(
        '/api/v1/admin/social/settings/email-broadcasts/release',
        expect.objectContaining({ method: 'POST', body: { force: false } }),
      ),
    );
    expect(await screen.findByRole('status')).toHaveTextContent('Release email broadcast queued for v1.2.103.');

    // CMS publish carries sendEmail + emailCategory
    await user.selectOptions(screen.getByLabelText('Email category'), 'SECURITY');
    await user.click(screen.getByRole('button', { name: 'Publish' }));
    await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith(
        '/api/v1/admin/social/settings/announcement/publish',
        expect.objectContaining({
          method: 'POST',
          body: { expectedRevision: 3, sendEmail: true, emailCategory: 'SECURITY' },
        }),
      ),
    );
  });

  it('requires explicit force resend confirmation when the current version was already emailed', async () => {
    const user = userEvent.setup();
    apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'staff-1', role: 'ADMIN', displayName: 'Admin QA' });
      }
      if (path === '/api/v1/admin/social/settings' && (!opts?.method || opts.method === 'GET')) {
        return Promise.resolve(socialState({ revision: 3, draft: announcement() }));
      }
      if (path.startsWith('/api/v1/admin/social/settings/email-broadcasts?')) {
        return Promise.resolve({
          ...EMPTY_EMAIL_STATUS,
          mailAvailable: true,
          eligibleRecipientCount: 5,
          emailAnnouncedVersionCode: 1002103,
          emailAnnouncedAt: '2026-12-23T10:00:00Z',
          currentAppUpdate: {
            latestVersionCode: 1002103,
            latestVersionName: '1.2.103',
            minSupportedVersionCode: 1002050,
            releasedAt: '2026-12-23T11:00:00Z',
            gracePeriodDays: 15,
            apkUrl: 'https://example.test/app.apk',
            sha256: 'a'.repeat(64),
            releaseNotes: '',
          },
        });
      }
      if (path === '/api/v1/admin/social/settings/email-broadcasts/release' && opts?.method === 'POST') {
        return Promise.resolve({ accepted: true, versionCode: 1002103, versionName: '1.2.103', alreadyAnnounced: false });
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });

    renderPage();

    await screen.findByRole('heading', { name: 'Release email notifications' });
    await user.click(screen.getByRole('button', { name: 'Broadcast current release' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Email all verified users about this release?' });
    const confirm = within(dialog).getByRole('button', { name: 'Confirm' });
    expect(confirm).toBeDisabled();
    const checkbox = within(dialog).getByRole('checkbox');
    expect(checkbox).not.toBeChecked();

    await user.click(checkbox);
    expect(confirm).toBeEnabled();
    await user.click(confirm);
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith(
        '/api/v1/admin/social/settings/email-broadcasts/release',
        expect.objectContaining({ method: 'POST', body: { force: true } }),
      ),
    );
  });

  it('surfaces a retryable error when the email broadcast status fails to load', async () => {
    const user = userEvent.setup();
    let fail = true;
    apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'staff-1', role: 'ADMIN', displayName: 'Admin QA' });
      }
      if (path === '/api/v1/admin/social/settings' && (!opts?.method || opts.method === 'GET')) {
        return Promise.resolve(socialState());
      }
      if (path.startsWith('/api/v1/admin/social/settings/email-broadcasts?')) {
        return fail
          ? Promise.reject(new ApiException(503, 'UNAVAILABLE', 'mail status down'))
          : Promise.resolve(EMPTY_EMAIL_STATUS);
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });

    renderPage();

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('NexaChat could not complete the request. Try again in a moment.');
    fail = false;
    await user.click(within(alert).getByRole('button', { name: 'Retry' }));
    expect(await screen.findByRole('heading', { name: 'Release email notifications' })).toBeInTheDocument();
    expect(screen.queryByRole('alert')).toBeNull();
  });
});
