import { describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useState } from 'react';
import { ConfirmDialog, Drawer, Toast } from '../../src/components/ui';
import { I18nProvider } from '../../src/i18n';

describe('ConfirmDialog focus', () => {
  it('focuses the reason field when a reason is required', () => {
    render(
      <I18nProvider>
        <ConfirmDialog title="Suspend user" requireReason onConfirm={vi.fn()} onCancel={vi.fn()} />
      </I18nProvider>,
    );
    expect(screen.getByLabelText(/Reason/)).toHaveFocus();
  });

  it('moves focus into the dialog when no reason is required', () => {
    // Reason-less dialogs have no textarea, so focus must land on the dialog
    // container instead of staying outside the modal.
    render(
      <I18nProvider>
        <ConfirmDialog
          title="Delete rule"
          requireReason={false}
          onConfirm={vi.fn()}
          onCancel={vi.fn()}
        />
      </I18nProvider>,
    );
    expect(screen.getByRole('alertdialog', { name: 'Delete rule' })).toHaveFocus();
  });

  it('clears a stale reason-required error when the reason becomes optional', async () => {
    const user = userEvent.setup();
    const { rerender } = render(
      <I18nProvider>
        <ConfirmDialog title="Resolve report" requireReason onConfirm={vi.fn()} onCancel={vi.fn()} />
      </I18nProvider>,
    );
    await user.click(screen.getByRole('button', { name: 'Confirm' }));
    expect(screen.getByText('A reason is required')).toBeInTheDocument();
    expect(screen.getByLabelText(/Reason/)).toHaveAttribute('aria-invalid', 'true');

    rerender(
      <I18nProvider>
        <ConfirmDialog
          title="Resolve report"
          requireReason={false}
          allowReason
          onConfirm={vi.fn()}
          onCancel={vi.fn()}
        />
      </I18nProvider>,
    );
    expect(screen.queryByText('A reason is required')).toBeNull();
    expect(screen.getByLabelText(/Reason/)).not.toHaveAttribute('aria-invalid');
  });

  it('restores focus one layer at a time when a confirmation sits over a drawer', async () => {
    function Example() {
      const [drawerOpen, openDrawer] = useState(false);
      const [confirmOpen, openConfirm] = useState(false);
      return (
        <>
          <button onClick={() => openDrawer(true)}>Open user</button>
          {drawerOpen && (
            <Drawer title="User details" onClose={() => openDrawer(false)}>
              <button onClick={() => openConfirm(true)}>Suspend</button>
            </Drawer>
          )}
          {confirmOpen && (
            <ConfirmDialog
              title="Suspend user"
              requireReason
              onConfirm={vi.fn()}
              onCancel={() => openConfirm(false)}
            />
          )}
        </>
      );
    }

    const user = userEvent.setup();
    render(<I18nProvider><Example /></I18nProvider>);
    const opener = screen.getByRole('button', { name: 'Open user' });
    await user.click(opener);
    const suspend = screen.getByRole('button', { name: /^Suspend$/ });
    await user.click(suspend);
    expect(screen.getByLabelText(/Reason/)).toHaveFocus();

    await user.keyboard('{Escape}');
    expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument();
    expect(screen.getByRole('dialog', { name: 'User details' })).toBeInTheDocument();
    expect(suspend).toHaveFocus();

    await user.keyboard('{Escape}');
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(opener).toHaveFocus();
  });

  it('keeps focus on the dialog and skips disabled textarea when Tab is pressed in a busy ConfirmDialog', async () => {
    const user = userEvent.setup();
    render(
      <I18nProvider>
        <ConfirmDialog title="Suspend user" requireReason busy onConfirm={vi.fn()} onCancel={vi.fn()} />
      </I18nProvider>,
    );

    const dialog = screen.getByRole('alertdialog', { name: 'Suspend user' });
    const textarea = screen.getByLabelText(/Reason/);
    expect(textarea).toBeDisabled();
    expect(dialog).toHaveFocus();

    await user.tab();
    expect(textarea).not.toHaveFocus();
    expect(dialog).toHaveFocus();
  });

  it('wraps Shift+Tab from the dialog container to the last focusable button', async () => {
    const user = userEvent.setup();
    const rectsSpy = vi
      .spyOn(HTMLElement.prototype, 'getClientRects')
      .mockReturnValue([{}] as unknown as DOMRectList);
    try {
      render(
        <I18nProvider>
          <ConfirmDialog
            title="Delete rule"
            requireReason={false}
            onConfirm={vi.fn()}
            onCancel={vi.fn()}
          />
        </I18nProvider>,
      );
      const dialog = screen.getByRole('alertdialog', { name: 'Delete rule' });
      expect(dialog).toHaveFocus();
      await user.tab({ shift: true });
      expect(screen.getByRole('button', { name: 'Confirm' })).toHaveFocus();
    } finally {
      rectsSpy.mockRestore();
    }
  });

  it('makes the page behind a drawer inert and restores it on close', async () => {
    function Example() {
      const [open, setOpen] = useState(false);
      return (
        <>
          <main>
            <button onClick={() => setOpen(true)}>Open user</button>
            <p>Page content</p>
          </main>
          {open && (
            <Drawer title="User details" onClose={() => setOpen(false)}>
              <p>Drawer content</p>
            </Drawer>
          )}
        </>
      );
    }
    const user = userEvent.setup();
    const { container } = render(<I18nProvider><Example /></I18nProvider>);
    const main = container.querySelector('main')!;
    const background = main.parentElement!;
    expect(background.inert).toBeFalsy();
    await user.click(screen.getByRole('button', { name: 'Open user' }));
    expect(background.inert).toBe(true);
    expect(main.closest('[inert]')).toBe(background);
    expect(background).toHaveAttribute('aria-hidden', 'true');
    expect(document.body.style.overflow).toBe('hidden');
    expect(screen.getByRole('dialog', { name: 'User details' }).inert).toBeFalsy();
    await user.keyboard('{Escape}');
    expect(background.inert).toBe(false);
    expect(main.closest('[inert]')).toBeNull();
    expect(background).not.toHaveAttribute('aria-hidden');
    expect(document.body.style.overflow).toBe('');
  });

  it('keeps the toast live region outside the inert background while a drawer is open', async () => {
    const user = userEvent.setup();
    function Example() {
      const [open, setOpen] = useState(false);
      return (
        <>
          <main>
            <button onClick={() => setOpen(true)}>Open user</button>
          </main>
          <Toast message="Saved" />
          {open && (
            <Drawer title="User details" onClose={() => setOpen(false)}>
              <p>Drawer content</p>
            </Drawer>
          )}
        </>
      );
    }
    render(<I18nProvider><Example /></I18nProvider>);
    const region = screen.getByRole('status');
    expect(region).toHaveTextContent('Saved');
    await user.click(screen.getByRole('button', { name: 'Open user' }));
    expect(screen.getByRole('dialog', { name: 'User details' })).toBeInTheDocument();
    expect(region.inert).toBeFalsy();
    expect(region).not.toHaveAttribute('aria-hidden');
  });

  it('restores background inert and overflow cleanly when stacked Drawer and ConfirmDialog unmount together', async () => {
    function Example() {
      const [show, setShow] = useState(true);
      return (
        <>
          <main><button onClick={() => setShow(false)}>Reset</button></main>
          {show && (
            <Drawer title="User" onClose={() => setShow(false)}>
              <ConfirmDialog
                title="Confirm action"
                onConfirm={() => setShow(false)}
                onCancel={() => setShow(false)}
              />
            </Drawer>
          )}
        </>
      );
    }
    const { container, unmount } = render(<I18nProvider><Example /></I18nProvider>);
    const bg = container.querySelector('main')!.parentElement!;
    expect(bg.inert).toBe(true);
    expect(document.body.style.overflow).toBe('hidden');
    unmount();
    expect(bg.inert).toBe(false);
    expect(bg).not.toHaveAttribute('aria-hidden');
    expect(document.body.style.overflow).toBe('');
  });
});
