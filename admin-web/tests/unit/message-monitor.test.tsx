import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import MessageMonitor from '../../src/components/MessageMonitor';
import { I18nProvider } from '../../src/i18n';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;

const row = (over: Record<string, unknown> = {}) => ({
  id: 'm1',
  seq: '42',
  conversationId: 'c1',
  conversationType: 'DIRECT',
  type: 'TEXT',
  state: 'AVAILABLE',
  createdAt: '2026-12-24T08:00:00Z',
  ...over,
});

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
});

afterEach(() => {
  vi.restoreAllMocks();
});

describe('MessageMonitor focus management', () => {
  it('moves focus into the reveal form and keeps it on a stable anchor while paging', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue({ items: [row()], hasMore: true });
    render(
      <I18nProvider>
        <MessageMonitor userId="u1" />
      </I18nProvider>,
    );

    await user.selectOptions(screen.getByLabelText('Investigation purpose'), 'FRAUD');
    await user.click(screen.getByRole('button', { name: 'Monitor' }));
    await screen.findByRole('button', { name: 'Review message' });

    await user.click(screen.getByRole('button', { name: 'Review message' }));
    const reason = await screen.findByLabelText(/Reason for access/);
    expect(reason).toHaveFocus();

    await user.click(screen.getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Review message' })).toHaveFocus());

    await user.click(screen.getByRole('button', { name: 'Older messages' }));
    await waitFor(() => {
      const active = document.activeElement as HTMLElement | null;
      expect(active).not.toBe(document.body);
      expect(active).toHaveAttribute('aria-label', 'Sent messages');
    });
    expect(await screen.findByRole('button', { name: 'Review message' })).toBeInTheDocument();
  });
});
