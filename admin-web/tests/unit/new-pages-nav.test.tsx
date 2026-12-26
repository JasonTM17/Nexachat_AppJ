import { describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import Layout from '../../src/components/Layout';
import { I18nProvider } from '../../src/i18n';
import { en as EN_STRINGS } from '../../src/locales/en';
import VI_STRINGS from '../../src/locales/vi';
import { SessionProvider } from '../../src/auth';
import { ADMIN_NAV, ROUTE_BLURBS, ROUTE_TITLES } from '../../src/lib/navigation';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;
const moderator = { userId: 'mod-1', role: 'MODERATOR', displayName: 'Mod' };

function renderShell(route: string) {
  sessionStorage.setItem('admin.accessToken', 'tok');
  apiMock.mockImplementation((path: string) => {
    if (path === '/api/v1/admin/me') return Promise.resolve(moderator);
    return Promise.reject(new Error(`unstubbed ${path}`));
  });
  return render(
    <MemoryRouter initialEntries={[route]}>
      <I18nProvider>
        <SessionProvider>
          <Routes>
            <Route element={<Layout />}>
              <Route path="/moderation" element={<div>moderation-page</div>} />
              <Route path="/ops" element={<div>ops-page</div>} />
            </Route>
          </Routes>
        </SessionProvider>
      </I18nProvider>
    </MemoryRouter>,
  );
}

describe('new staff pages navigation', () => {
  it('registers Moderation and Ops in shared navigation metadata and i18n', () => {
    const paths = ADMIN_NAV.map((item) => item.to);
    expect(paths).toContain('/moderation');
    expect(paths).toContain('/ops');
    expect(ROUTE_TITLES['/moderation']).toBe('nav.moderation');
    expect(ROUTE_TITLES['/ops']).toBe('nav.ops');
    expect(ROUTE_BLURBS['/moderation']).toBe('page.moderation');
    expect(ROUTE_BLURBS['/ops']).toBe('page.ops');
    expect(EN_STRINGS['nav.moderation']).toBe('Moderation');
    expect(EN_STRINGS['nav.ops']).toBe('Ops');
    expect(VI_STRINGS['nav.moderation']).toBe('Kiểm duyệt');
    expect(VI_STRINGS['nav.ops']).toBe('Vận hành');
    expect(VI_STRINGS['page.moderation']).toBeTruthy();
    expect(VI_STRINGS['page.ops']).toBeTruthy();
  });

  it('shows Moderation and Ops links to moderators and sets per-route titles', async () => {
    const user = userEvent.setup();
    const first = renderShell('/moderation');
    expect(await screen.findByText('moderation-page')).toBeInTheDocument();
    await waitFor(() => expect(document.title).toBe('Moderation · NexaChat Admin'));
    expect(screen.getByRole('link', { name: 'Moderation' })).toHaveAttribute('aria-current', 'page');
    await user.click(screen.getByRole('link', { name: 'Ops' }));
    expect(await screen.findByText('ops-page')).toBeInTheDocument();
    await waitFor(() => expect(document.title).toBe('Ops · NexaChat Admin'));
    first.unmount();

    renderShell('/ops');
    await screen.findByText('ops-page');
    await waitFor(() => expect(document.title).toBe('Ops · NexaChat Admin'));
    expect(screen.getByRole('link', { name: 'Ops' })).toHaveAttribute('aria-current', 'page');
  });
});
