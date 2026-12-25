import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import Layout from '../../src/components/Layout';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider } from '../../src/auth';
import { ApiException } from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = vi.mocked(api);
const adminMe = { userId: 'me-admin', role: 'ADMIN', displayName: 'Root' };
const moderatorMe = { userId: 'me-mod', role: 'MODERATOR', displayName: 'Mod' };
const UUID = '11111111-1111-4111-8111-111111111111';

function LocationProbe() {
  const location = useLocation();
  return <span data-testid="location">{location.pathname + location.search}</span>;
}

const currentLocation = () => screen.getByTestId('location').textContent;

function renderShell(me: typeof adminMe | typeof moderatorMe = adminMe, entry = '/overview') {
  sessionStorage.setItem('admin.accessToken', 'tok');
  apiMock.mockReset();
  apiMock.mockImplementation((path: string) => {
    if (path === '/api/v1/admin/me') return Promise.resolve(me as never);
    return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
  });
  return render(
    <I18nProvider>
      <MemoryRouter initialEntries={[entry]}>
        <SessionProvider>
          <Routes>
            <Route element={<Layout />}>
              <Route path="/overview" element={<div>overview-page</div>} />
              <Route path="/users" element={<div>users-page</div>} />
              <Route path="/bots" element={<div>bots-page</div>} />
              <Route path="/alerts" element={<div>alerts-page</div>} />
              <Route path="/feed" element={<div>feed-page</div>} />
              <Route path="/reports" element={<div>reports-page</div>} />
              <Route path="/social" element={<div>social-page</div>} />
              <Route path="/e2ee" element={<div>e2ee-page</div>} />
              <Route path="/rules" element={<div>rules-page</div>} />
              <Route path="/audit" element={<div>audit-page</div>} />
              <Route path="/system" element={<div>system-page</div>} />
            </Route>
          </Routes>
          <LocationProbe />
        </SessionProvider>
      </MemoryRouter>
    </I18nProvider>,
  );
}

const openWithShortcut = () => {
  fireEvent.keyDown(window, { key: 'k', ctrlKey: true });
  return screen.getByRole('combobox', { name: 'Search pages or jump to an ID' });
};

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
});

describe('CommandPalette', () => {
  it('opens from the header trigger, traps focus, lists shortcuts, and closes with Escape restoring focus', async () => {
    const user = userEvent.setup();
    renderShell();
    await screen.findByText('overview-page');

    const trigger = screen.getByRole('button', { name: 'Search or jump to…' });
    await user.click(trigger);
    const dialog = screen.getByRole('dialog', { name: 'Command palette' });
    expect(dialog).toHaveAttribute('aria-modal', 'true');
    const input = within(dialog).getByRole('combobox', { name: 'Search pages or jump to an ID' });
    expect(input).toHaveFocus();
    expect(within(dialog).getByRole('listbox', { name: 'Results' })).toBeInTheDocument();
    expect(within(dialog).getByRole('option', { name: /Users/ })).toBeInTheDocument();
    // Every page is searchable.
    const options = within(dialog).getAllByRole('option');
    expect(options).toHaveLength(14);
    expect(options.map((o) => o.textContent)).toEqual(
      expect.arrayContaining([
        expect.stringContaining('Overview'),
        expect.stringContaining('Bots'),
        expect.stringContaining('Moderation'),
        expect.stringContaining('Audit'),
        expect.stringContaining('System'),
        expect.stringContaining('Ops'),
      ]),
    );
    expect(dialog).toHaveTextContent('Move');
    expect(dialog).toHaveTextContent('Open');
    expect(dialog).toHaveTextContent('Close');
    expect(dialog.querySelectorAll('kbd').length).toBeGreaterThan(0);

    // Tab focus stays inside the modal dialog (never escapes to the page).
    const close = within(dialog).getByRole('button', { name: 'Close command palette' });
    await user.tab();
    expect(dialog.contains(document.activeElement)).toBe(true);
    expect(close).toBeInTheDocument();
    input.focus();
    await user.tab({ shift: true });
    expect(dialog.contains(document.activeElement)).toBe(true);

    await user.keyboard('{Escape}');
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(trigger).toHaveFocus();
  });

  it('opens with Ctrl+K from anywhere, navigates with arrow keys + Enter, and closes on backdrop click', async () => {
    const user = userEvent.setup();
    renderShell();
    await screen.findByText('overview-page');

    const input = openWithShortcut();
    expect(input).toHaveFocus();
    const first = screen.getAllByRole('option')[0];
    expect(first).toHaveAttribute('aria-selected', 'true');
    expect(first).toHaveTextContent('Overview');

    await user.keyboard('{ArrowDown}');
    expect(screen.getAllByRole('option')[1]).toHaveAttribute('aria-selected', 'true');
    expect(input).toHaveAttribute(
      'aria-activedescendant',
      screen.getAllByRole('option')[1].id,
    );
    await user.keyboard('{Enter}');
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(screen.getByText('users-page')).toBeInTheDocument();
    expect(currentLocation()).toBe('/users');

    // ArrowUp wraps to the last option.
    const input2 = openWithShortcut();
    await user.keyboard('{ArrowUp}');
    expect(screen.getAllByRole('option')[13]).toHaveAttribute('aria-selected', 'true');
    expect(screen.getAllByRole('option')[13]).toHaveTextContent('Ops');
    // Backdrop click closes without navigating.
    const backdrop = screen.getByRole('dialog').parentElement as HTMLElement;
    fireEvent.mouseDown(backdrop);
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(currentLocation()).toBe('/users');
    expect(input2).not.toBeInTheDocument();
  });

  it('searches pages and filters by label, path, and blurb', async () => {
    const user = userEvent.setup();
    renderShell();
    await screen.findByText('overview-page');
    const input = openWithShortcut();
    await user.type(input, 'audit');
    let options = screen.getAllByRole('option');
    expect(options).toHaveLength(1);
    expect(options[0]).toHaveTextContent('Audit');
    await user.clear(input);
    await user.type(input, 'e2ee');
    options = screen.getAllByRole('option');
    expect(options).toHaveLength(1);
    expect(options[0]).toHaveTextContent('Encryption');
    await user.clear(input);
    await user.type(input, 'zzzz-nothing');
    expect(screen.queryByRole('listbox')).toBeNull();
    expect(screen.getByRole('status')).toHaveTextContent('No matching pages or IDs.');
  });

  it('jumps to prefixed entity IDs and offers all destinations for a bare UUID', async () => {
    const user = userEvent.setup();
    renderShell();
    await screen.findByText('overview-page');

    let input = openWithShortcut();
    await user.type(input, `user:${UUID}`);
    let options = screen.getAllByRole('option');
    expect(options).toHaveLength(1);
    expect(options[0]).toHaveTextContent(`Open user ${UUID}`);
    await user.keyboard('{Enter}');
    expect(currentLocation()).toBe(`/users?user=${UUID}`);
    expect(screen.getByText('users-page')).toBeInTheDocument();

    input = openWithShortcut();
    await user.type(input, `bot:${UUID}`);
    expect(screen.getAllByRole('option')).toHaveLength(1);
    expect(screen.getByRole('option')).toHaveTextContent(`Open bot ${UUID}`);
    await user.keyboard('{Enter}');
    expect(currentLocation()).toBe(`/bots?bot=${UUID}`);
    expect(screen.getByText('bots-page')).toBeInTheDocument();

    input = openWithShortcut();
    await user.type(input, `alert:${UUID}`);
    expect(screen.getAllByRole('option')).toHaveLength(1);
    expect(screen.getByRole('option')).toHaveTextContent(`Open alert ${UUID}`);
    await user.keyboard('{Enter}');
    expect(currentLocation()).toBe(`/alerts?alert=${UUID}`);
    expect(screen.getByText('alerts-page')).toBeInTheDocument();

    input = openWithShortcut();
    await user.type(input, `report:${UUID}`);
    expect(screen.getByRole('option')).toHaveTextContent(`Open safety report ${UUID}`);
    await user.keyboard('{Enter}');
    expect(currentLocation()).toBe(`/reports?report=${UUID}`);
    expect(screen.getByText('reports-page')).toBeInTheDocument();

    // Bare UUID lists all five destinations; arrow navigation picks the fourth.
    input = openWithShortcut();
    await user.type(input, UUID);
    options = screen.getAllByRole('option');
    expect(options).toHaveLength(5);
    expect(options.map((o) => o.textContent)).toEqual([
      expect.stringContaining(`Open user ${UUID}`),
      expect.stringContaining(`Open bot ${UUID}`),
      expect.stringContaining(`Open alert ${UUID}`),
      expect.stringContaining(`Open feed report ${UUID}`),
      expect.stringContaining(`Open safety report ${UUID}`),
    ]);
    await user.keyboard('{ArrowDown}{ArrowDown}{ArrowDown}{Enter}');
    expect(currentLocation()).toBe(`/feed?report=${UUID}`);
    expect(screen.getByText('feed-page')).toBeInTheDocument();
  });

  it('shows a clear no-results hint for malformed entity IDs and handles invalid input safely', async () => {
    const user = userEvent.setup();
    renderShell();
    await screen.findByText('overview-page');
    const input = openWithShortcut();
    await user.type(input, 'user:not-a-uuid');
    expect(screen.queryByRole('listbox')).toBeNull();
    const empty = screen.getByRole('status');
    expect(empty).toHaveTextContent('No matching pages or IDs.');
    expect(empty).toHaveTextContent('user:, bot:, alert:, report:, or feed:');
    await user.keyboard('{Enter}');
    expect(screen.getByRole('dialog', { name: 'Command palette' })).toBeInTheDocument();
    expect(currentLocation()).toBe('/overview');

    await user.keyboard('{Escape}');
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('offers mouse selection and the close button restores focus to the trigger', async () => {
    const user = userEvent.setup();
    renderShell();
    await screen.findByText('overview-page');
    const trigger = screen.getByRole('button', { name: 'Search or jump to…' });
    await user.click(trigger);
    await user.click(screen.getByRole('option', { name: /System/ }));
    expect(screen.getByText('system-page')).toBeInTheDocument();
    expect(currentLocation()).toBe('/system');

    await user.click(trigger);
    await user.click(screen.getByRole('button', { name: 'Close command palette' }));
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(trigger).toHaveFocus();
  });

  it('hides admin-only pages from moderators', async () => {
    const user = userEvent.setup();
    renderShell(moderatorMe);
    await screen.findByText('overview-page');
    const input = openWithShortcut();
    expect(screen.getAllByRole('option')).toHaveLength(11);
    expect(screen.getByRole('option', { name: /Moderation/ })).toBeInTheDocument();
    expect(screen.getByRole('option', { name: /Ops/ })).toBeInTheDocument();
    expect(screen.getByRole('option', { name: /Security/ })).toBeInTheDocument();
    expect(screen.queryByRole('option', { name: /Social/ })).toBeNull();
    expect(screen.queryByRole('option', { name: /E2EE/ })).toBeNull();
    expect(screen.queryByRole('option', { name: /^Bots/ })).toBeNull();
    await user.type(input, 'social');
    expect(screen.queryByRole('listbox')).toBeNull();
    expect(screen.getByRole('status')).toHaveTextContent('No matching pages or IDs.');

    await user.clear(input);
    await user.type(input, `bot:${UUID}`);
    expect(screen.queryByRole('listbox')).toBeNull();
    expect(screen.getByRole('status')).toHaveTextContent('No matching pages or IDs.');

    await user.clear(input);
    await user.type(input, UUID);
    const bareOptions = screen.getAllByRole('option');
    expect(bareOptions).toHaveLength(4);
    expect(bareOptions.map((o) => o.textContent)).not.toEqual(
      expect.arrayContaining([expect.stringContaining(`Open bot ${UUID}`)]),
    );
  });

  it('renders the palette and entity labels in Vietnamese', async () => {
    localStorage.setItem('admin.lang', 'vi');
    const user = userEvent.setup();
    renderShell();
    await screen.findByText('overview-page');
    fireEvent.keyDown(window, { key: 'k', metaKey: true });
    const dialog = screen.getByRole('dialog', { name: 'Bảng lệnh' });
    const input = within(dialog).getByRole('combobox', { name: 'Tìm trang hoặc mở theo ID' });
    expect(input).toHaveFocus();
    await user.type(input, `report:${UUID}`);
    expect(screen.getByRole('option')).toHaveTextContent(`Mở báo cáo an toàn ${UUID}`);
    await user.clear(input);
    await user.type(input, 'khong-co-gi');
    await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent('Không có trang hoặc ID nào phù hợp.'));
  });
});
