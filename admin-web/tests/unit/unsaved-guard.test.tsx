import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, RouterProvider } from 'react-router-dom';
import App from '../../src/App';
import { SessionProvider } from '../../src/auth';
import { I18nProvider } from '../../src/i18n';
import {
  UnsavedChangesProvider,
  UnsavedChangesRouterBlocker,
} from '../../src/components/UnsavedChangesGuard';
import { ApiException, tokenStore, type AlertRule } from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;
const adminMe = { userId: 'me-admin', role: 'ADMIN', displayName: 'Root' };

const rule = (over: Partial<AlertRule> = {}): AlertRule => ({
  id: 'r1',
  name: 'phish-en',
  category: 'SCAM_PHISHING',
  severity: 'HIGH',
  patternType: 'KEYWORD',
  pattern: 'password',
  locale: 'en',
  builtIn: false,
  enabled: true,
  description: 'catches phishing',
  ...over,
});

const RULES: AlertRule[] = [
  rule(),
  rule({ id: 'r2', name: 'otp-rule', pattern: 'otp', description: 'catches otp sharing' }),
];

function Root() {
  return (
    <SessionProvider>
      <UnsavedChangesProvider>
        <App />
        <UnsavedChangesRouterBlocker />
      </UnsavedChangesProvider>
    </SessionProvider>
  );
}

function renderRouted(initialEntries: string[], initialIndex = initialEntries.length - 1) {
  sessionStorage.setItem('admin.accessToken', 'tok');
  const router = createMemoryRouter([{ path: '*', element: <Root /> }], {
    initialEntries,
    initialIndex,
  });
  const view = render(
    <I18nProvider>
      <RouterProvider router={router} />
    </I18nProvider>,
  );
  return { router, ...view };
}

const flush = async () => {
  await act(async () => {
    for (let i = 0; i < 8; i += 1) await Promise.resolve();
  });
};

afterEach(() => {
  vi.useRealTimers();
});

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
  apiMock.mockImplementation((path: string) => {
    if (path === '/api/v1/admin/me') return Promise.resolve(adminMe);
    if (path === '/api/v1/admin/rules') return Promise.resolve(RULES);
    if (path.startsWith('/api/v1/admin/users')) {
      return Promise.resolve({ items: [], page: 0, size: 25, total: 0, hasMore: false });
    }
    return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
  });
});

async function startDirtyEdit(user: ReturnType<typeof userEvent.setup>) {
  await screen.findByText('phish-en');
  const row = screen.getByText('phish-en').closest('tr') as HTMLElement;
  await user.click(within(row).getByRole('button', { name: 'Edit phish-en' }));
  const card = screen.getByRole('region', { name: 'Edit rule phish-en' });
  const description = within(card).getByLabelText('Description');
  await user.clear(description);
  await user.type(description, 'unsaved local edit');
  return { card, description };
}

describe('unsaved changes guard', () => {
  it('blocks sidebar navigation while a rule edit is dirty and keeps the draft when staying', async () => {
    const user = userEvent.setup();
    const { router } = renderRouted(['/rules']);
    const { card, description } = await startDirtyEdit(user);

    await user.click(screen.getByRole('link', { name: 'Users' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Discard unsaved changes?' });
    expect(dialog).toHaveTextContent('Your unsaved edits will be lost if you leave this page.');
    expect(screen.getByRole('button', { name: 'Keep editing' })).toHaveFocus();
    expect(router.state.location.pathname).toBe('/rules');

    await user.click(within(dialog).getByRole('button', { name: 'Keep editing' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(router.state.location.pathname).toBe('/rules');
    expect(within(card).getByLabelText('Description')).toHaveValue('unsaved local edit');
    expect(description).toBeInTheDocument();

    await user.click(screen.getByRole('link', { name: 'Users' }));
    const again = await screen.findByRole('alertdialog', { name: 'Discard unsaved changes?' });
    await user.click(within(again).getByRole('button', { name: 'Discard changes' }));
    await waitFor(() => expect(router.state.location.pathname).toBe('/users'));
  });

  it('blocks browser Back (POP) while dirty, stays on cancel, and goes back on discard', async () => {
    const user = userEvent.setup();
    const { router } = renderRouted(['/overview', '/rules']);
    const { card } = await startDirtyEdit(user);

    await act(async () => {
      void router.navigate(-1);
    });
    await flush();
    const dialog = await screen.findByRole('alertdialog', { name: 'Discard unsaved changes?' });
    expect(router.state.location.pathname).toBe('/rules');

    await user.click(within(dialog).getByRole('button', { name: 'Keep editing' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(router.state.location.pathname).toBe('/rules');
    expect(within(card).getByLabelText('Description')).toHaveValue('unsaved local edit');

    await act(async () => {
      void router.navigate(-1);
    });
    await flush();
    const retry = await screen.findByRole('alertdialog', { name: 'Discard unsaved changes?' });
    await user.click(within(retry).getByRole('button', { name: 'Discard changes' }));
    await waitFor(() => expect(router.state.location.pathname).toBe('/overview'));
  });

  it('warns before switching to another rule and keeps the first edit when cancelled', async () => {
    const user = userEvent.setup();
    renderRouted(['/rules']);
    const { card } = await startDirtyEdit(user);

    const otpRow = screen.getByText('otp-rule').closest('tr') as HTMLElement;
    await user.click(within(otpRow).getByRole('button', { name: 'Edit otp-rule' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Discard unsaved changes?' });
    await user.click(within(dialog).getByRole('button', { name: 'Keep editing' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(screen.getByRole('region', { name: 'Edit rule phish-en' })).toBeInTheDocument();
    expect(within(card).getByLabelText('Description')).toHaveValue('unsaved local edit');

    await user.click(within(otpRow).getByRole('button', { name: 'Edit otp-rule' }));
    const retry = await screen.findByRole('alertdialog', { name: 'Discard unsaved changes?' });
    await user.click(within(retry).getByRole('button', { name: 'Discard changes' }));
    const nextCard = await screen.findByRole('region', { name: 'Edit rule otp-rule' });
    expect(within(nextCard).getByLabelText('Description')).toHaveValue('catches otp sharing');
  });

  it('guards the New rule form against discard and keeps it out of the dirty state when closed cleanly', async () => {
    const user = userEvent.setup();
    renderRouted(['/rules']);
    await screen.findByText('phish-en');

    await user.click(screen.getByRole('button', { name: 'New rule' }));
    const formCard = screen.getByLabelText('Name').closest('.card') as HTMLElement;
    await user.type(within(formCard).getByLabelText('Name'), 'draft-rule');

    // Toggling the form closed asks first; cancelling keeps the draft visible.
    await user.click(screen.getByRole('button', { name: 'New rule' }));
    let dialog = await screen.findByRole('alertdialog', { name: 'Discard unsaved changes?' });
    await user.click(within(dialog).getByRole('button', { name: 'Keep editing' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(screen.getByLabelText('Name')).toHaveValue('draft-rule');

    // Confirming discard closes and clears the create form.
    await user.click(screen.getByRole('button', { name: 'New rule' }));
    dialog = await screen.findByRole('alertdialog', { name: 'Discard unsaved changes?' });
    await user.click(within(dialog).getByRole('button', { name: 'Discard changes' }));
    await waitFor(() => expect(screen.queryByLabelText('Name')).toBeNull());
    await user.click(screen.getByRole('button', { name: 'New rule' }));
    expect(screen.getByLabelText('Name')).toHaveValue('');
  });

  it('warns before manual sign-out discards a dirty draft', async () => {
    const user = userEvent.setup();
    const { router } = renderRouted(['/rules']);
    await startDirtyEdit(user);

    await user.click(screen.getByRole('button', { name: 'Sign out' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Discard unsaved changes?' });
    await user.click(within(dialog).getByRole('button', { name: 'Keep editing' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(screen.getByRole('region', { name: 'Edit rule phish-en' })).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Sign out' }));
    const retry = await screen.findByRole('alertdialog', { name: 'Discard unsaved changes?' });
    await user.click(within(retry).getByRole('button', { name: 'Discard changes' }));
    expect(await screen.findByLabelText('Email or phone')).toBeInTheDocument();
    await waitFor(() => expect(router.state.location.pathname).toBe('/login'));
  });

  it('never lets a dirty draft block the idle auto sign-out and routes to login', async () => {
    vi.useFakeTimers();
    sessionStorage.setItem('admin.accessToken', 'tok');
    const settle = async () => {
      await act(async () => {
        for (let i = 0; i < 12; i += 1) await Promise.resolve();
      });
    };
    const advance = async (ms: number) => {
      await act(async () => {
        await vi.advanceTimersByTimeAsync(ms);
      });
    };
    const router = createMemoryRouter(
      [{
        path: '*',
        element: (
          <SessionProvider idleTimeoutMs={3_000} idleWarningMs={1_000}>
            <UnsavedChangesProvider>
              <App />
              <UnsavedChangesRouterBlocker />
            </UnsavedChangesProvider>
          </SessionProvider>
        ),
      }],
      { initialEntries: ['/rules'] },
    );
    render(
      <I18nProvider>
        <RouterProvider router={router} />
      </I18nProvider>,
    );
    await settle();
    await advance(20);
    await settle();
    expect(screen.getByText('phish-en')).toBeInTheDocument();

    const row = screen.getByText('phish-en').closest('tr') as HTMLElement;
    fireEvent.click(within(row).getByRole('button', { name: 'Edit phish-en' }));
    const description = screen.getByLabelText('Description');
    fireEvent.change(description, { target: { value: 'dirty before idle lock' } });
    await settle();

    // Idle warning appears; letting it lapse signs the operator out even
    // though the edit form is still dirty, and the login route is not blocked.
    await advance(2_200);
    await settle();
    expect(screen.getByRole('alertdialog', { name: 'Still there?' })).toBeInTheDocument();
    await advance(1_500);
    await settle();
    await advance(20);
    await settle();

    expect(screen.queryByRole('alertdialog', { name: 'Discard unsaved changes?' })).toBeNull();
    expect(screen.queryByRole('region', { name: 'Edit rule phish-en' })).toBeNull();
    expect(tokenStore.access).toBeNull();
    expect(router.state.location.pathname).toBe('/login');
    expect(screen.getByRole('status')).toHaveTextContent(
      'You were signed out automatically after a period of inactivity.',
    );
  });
});
