import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import RulesPage from '../../src/pages/RulesPage';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider } from '../../src/auth';
import { ApiException, type AlertRule } from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;

const me = { userId: 'me-admin', role: 'ADMIN', displayName: 'Root' };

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

// Route api calls by path + method so reads and writes to the same endpoint
// can be stubbed independently of call order.
const stubRoutes = (rules: AlertRule[] = [rule()]) =>
  apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
    if (path === '/api/v1/admin/me') return Promise.resolve(me);
    if (path === '/api/v1/admin/rules' && (!opts || opts.method === undefined)) {
      return Promise.resolve(rules);
    }
    return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
  });

const renderPage = ({ withSession = true } = {}) => {
  if (withSession) sessionStorage.setItem('admin.accessToken', 'tok');
  return render(
    <I18nProvider>
      <MemoryRouter initialEntries={['/rules']}>
        <SessionProvider>
          <RulesPage />
        </SessionProvider>
      </MemoryRouter>
    </I18nProvider>,
  );
};

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
});

describe('RulesPage', () => {
  it('lists rules with category, type, pattern and enabled state', async () => {
    stubRoutes([rule(), rule({ id: 'r2', name: 'self-harm-vi', builtIn: true, enabled: false })]);
    const { container } = renderPage();

    expect(await screen.findByText('phish-en')).toBeInTheDocument();
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/rules');
    const row = screen.getByText('phish-en').closest('tr') as HTMLElement;
    expect(within(row).getByText('Scams & phishing')).toBeInTheDocument();
    expect(within(row).getByText('KEYWORD')).toBeInTheDocument();
    expect(within(row).getByText('password')).toBeInTheDocument();
    expect(
      screen.getByRole('checkbox', { name: 'Enabled phish-en' }),
    ).toBeChecked();
    expect(screen.getByRole('checkbox', { name: 'Enabled self-harm-vi' })).not.toBeChecked();
    // built-in marker resolves through i18n
    expect(screen.getByText('Built-in')).toBeInTheDocument();
    expect(container.textContent).not.toMatch(/\b(rules|common)\.[a-z]/);
    // The actions column header has no visible caption but must still expose
    // an accessible name instead of shipping an empty <th>.
    const actionsHeader = screen.getByRole('columnheader', { name: 'Actions' });
    expect(actionsHeader).toHaveClass('col-actions');
    expect(within(actionsHeader).getByText('Actions')).toHaveClass('sr-only');
  });

  it('shows the empty state', async () => {
    stubRoutes([]);
    renderPage();
    expect(await screen.findByText('No rules yet')).toBeInTheDocument();
  });

  it('disables a rule after confirmation and reloads', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();

    await user.click(await screen.findByRole('checkbox', { name: 'Enabled phish-en' }));
    const dialog = await screen.findByRole('alertdialog', {
      name: 'phish-en — Enabled: off',
    });

    apiMock.mockResolvedValueOnce(undefined);
    await user.type(within(dialog).getByLabelText(/Reason/), 'disable noisy rule');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith(
        '/api/v1/admin/rules/r1',
        expect.objectContaining({
          method: 'PATCH',
          body: expect.objectContaining({ enabled: false, reason: 'disable noisy rule' }),
        }),
      ),
    );
    // reload after the PATCH
    await waitFor(() =>
      expect(apiMock.mock.calls.filter(([p]) => p === '/api/v1/admin/rules').length).toBe(2),
    );
  });

  it('changes severity after confirmation', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();

    await user.selectOptions(await screen.findByLabelText('Severity phish-en'), 'CRITICAL');
    const dialog = await screen.findByRole('alertdialog', {
      name: 'phish-en — Severity: CRITICAL',
    });

    apiMock.mockResolvedValueOnce(undefined);
    await user.type(within(dialog).getByLabelText(/Reason/), 'raise severity');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith(
        '/api/v1/admin/rules/r1',
        expect.objectContaining({
          method: 'PATCH',
          body: expect.objectContaining({ severity: 'CRITICAL', reason: 'raise severity' }),
        }),
      ),
    );
  });

  it('requires a reason before patching a rule', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();

    await user.click(await screen.findByRole('checkbox', { name: 'Enabled phish-en' }));
    const dialog = await screen.findByRole('alertdialog', {
      name: 'phish-en — Enabled: off',
    });
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));

    expect(within(dialog).getByText('A reason is required')).toBeInTheDocument();
    expect(apiMock).not.toHaveBeenCalledWith(
      '/api/v1/admin/rules/r1',
      expect.anything(),
    );
  });

  it('creates a rule from the form', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();
    await screen.findByText('phish-en');

    await user.click(screen.getByRole('button', { name: 'New rule' }));
    const nameInput = screen.getByLabelText('Name');
    const formCard = nameInput.closest('.card') as HTMLElement;
    const save = within(formCard).getByRole('button', { name: 'Save' });
    expect(save).toBeDisabled();

    await user.type(nameInput, 'my-rule');
    await user.type(within(formCard).getByLabelText('Pattern'), 'seed phrase');
    expect(save).toBeEnabled();

    apiMock.mockResolvedValueOnce(rule({ id: 'r9', name: 'my-rule' }));
    await user.click(save);
    const dialog = screen.getByRole('alertdialog', { name: 'New rule' });
    await user.type(within(dialog).getByLabelText(/Reason/), 'tuning coverage');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith(
        '/api/v1/admin/rules',
        expect.objectContaining({
          method: 'POST',
          body: expect.objectContaining({
            name: 'my-rule',
            category: 'CUSTOM',
            severity: 'MEDIUM',
            patternType: 'KEYWORD',
            pattern: 'seed phrase',
            reason: 'tuning coverage',
          }),
        }),
      ),
    );
  });

  it('deletes a non-built-in rule after confirmation', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();
    await screen.findByText('phish-en');

    await user.click(screen.getByRole('button', { name: 'Delete phish-en' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Delete phish-en' });
    apiMock.mockResolvedValueOnce(undefined);
    await user.type(within(dialog).getByLabelText(/Reason/), 'obsolete rule');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/rules/r1', {
        method: 'DELETE',
        body: { reason: 'obsolete rule' },
      }),
    );
  });

  it('ignores a double-click on save while the create is in flight', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();
    await screen.findByText('phish-en');

    await user.click(screen.getByRole('button', { name: 'New rule' }));
    const nameInput = screen.getByLabelText('Name');
    const formCard = nameInput.closest('.card') as HTMLElement;
    await user.type(nameInput, 'my-rule');
    await user.type(within(formCard).getByLabelText('Pattern'), 'seed phrase');

    let resolveCreate!: () => void;
    apiMock.mockImplementationOnce(() => new Promise<void>((res) => { resolveCreate = res; }));
    const save = within(formCard).getByRole('button', { name: 'Save' });
    await user.dblClick(save);
    const dialogs = screen.getAllByRole('alertdialog', { name: 'New rule' });
    expect(dialogs).toHaveLength(1);
    await user.type(within(dialogs[0]).getByLabelText(/Reason/), 'tuning coverage');
    await user.click(within(dialogs[0]).getByRole('button', { name: 'Confirm' }));

    resolveCreate();
    await waitFor(() => {
      const posts = apiMock.mock.calls.filter(
        ([p, o]) => p === '/api/v1/admin/rules' && o?.method === 'POST',
      );
      expect(posts).toHaveLength(1);
    });
  });

  it('ignores a double-confirm while the delete is in flight', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();
    await screen.findByText('phish-en');

    await user.click(screen.getByRole('button', { name: 'Delete phish-en' }));
    let resolveDelete!: () => void;
    const dialog = screen.getByRole('alertdialog', { name: 'Delete phish-en' });
    await user.type(within(dialog).getByLabelText(/Reason/), 'obsolete rule');
    apiMock.mockImplementationOnce(() => new Promise<void>((res) => { resolveDelete = res; }));
    const confirm = within(screen.getByRole('alertdialog')).getByRole('button', { name: 'Confirm' });
    await user.dblClick(confirm);
    expect(confirm).toBeDisabled();

    resolveDelete();
    await waitFor(() => {
      const deletes = apiMock.mock.calls.filter(
        ([p, o]) => p === '/api/v1/admin/rules/r1' && o?.method === 'DELETE',
      );
      expect(deletes).toHaveLength(1);
    });
  });

  it('runs a pattern test and shows the match snippet', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();
    await screen.findByText('phish-en');

    const card = screen.getByText('Test pattern').closest('.card') as HTMLElement;
    const run = within(card).getByRole('button', { name: 'Run' });
    expect(run).toBeDisabled();

    await user.type(within(card).getByLabelText('Pattern'), 'password');
    await user.type(within(card).getByLabelText('Sample text'), 'give me your password now');
    expect(run).toBeEnabled();

    apiMock.mockResolvedValueOnce({
      matched: true,
      matches: [{ offset: 14, length: 8, snippet: 'your password now' }],
    });
    await user.click(run);
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/rules/test', {
        method: 'POST',
        body: { patternType: 'KEYWORD', pattern: 'password', sampleText: 'give me your password now' },
      }),
    );
    expect(await within(card).findByText('Matched')).toBeInTheDocument();
    expect(within(card).getByText('your password now')).toBeInTheDocument();
  });

  it('ignores an in-flight test result after prefilling another rule and clears stale results on edit', async () => {
    const user = userEvent.setup();
    stubRoutes([
      rule(),
      rule({ id: 'r2', name: 'otp-rule', pattern: 'otp' }),
    ]);
    renderPage();
    await screen.findByText('phish-en');

    const card = screen.getByText('Test pattern').closest('.card') as HTMLElement;
    await user.click(screen.getByRole('button', { name: 'Test phish-en' }));
    await user.type(within(card).getByLabelText('Sample text'), 'give otp now');

    let resolveOld!: (value: { matched: boolean; matches: unknown[] }) => void;
    apiMock.mockImplementationOnce(() => new Promise((resolve) => { resolveOld = resolve; }));
    await user.click(within(card).getByRole('button', { name: 'Run' }));
    expect(within(card).getByRole('button', { name: 'Loading…' })).toBeDisabled();

    await user.click(screen.getByRole('button', { name: 'Test otp-rule' }));
    expect(within(card).getByLabelText('Pattern')).toHaveValue('otp');
    expect(within(card).getByRole('button', { name: 'Run' })).toBeEnabled();

    resolveOld({ matched: true, matches: [{ offset: 0, length: 2, snippet: 'ot' }] });
    await waitFor(() => expect(within(card).queryByText('Matched')).toBeNull());

    // A completed result is also invalidated when the operator edits inputs.
    apiMock.mockResolvedValueOnce({ matched: true, matches: [{ offset: 0, length: 3, snippet: 'otp' }] });
    await user.click(within(card).getByRole('button', { name: 'Run' }));
    expect(await within(card).findByText('Matched')).toBeInTheDocument();
    await user.type(within(card).getByLabelText('Sample text'), '!');
    expect(within(card).queryByText('Matched')).toBeNull();
  });

  it('keeps the table read-only for non-admin moderators', async () => {
    stubRoutes();
    renderPage({ withSession: false });

    await screen.findByText('phish-en');
    expect(screen.queryByRole('button', { name: 'New rule' })).toBeNull();
    expect(screen.getByRole('checkbox', { name: 'Enabled phish-en' })).toBeDisabled();
    expect(screen.queryByLabelText('Severity phish-en')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Delete' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Edit phish-en' })).toBeNull();
    expect(screen.getByRole('button', { name: 'Test phish-en' })).toBeInTheDocument();
  });

  it('creates a rule with locale and description', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();
    await screen.findByText('phish-en');

    await user.click(screen.getByRole('button', { name: 'New rule' }));
    const formCard = screen.getByLabelText('Name').closest('.card') as HTMLElement;
    await user.type(within(formCard).getByLabelText('Name'), 'vn-rule');
    await user.type(within(formCard).getByLabelText('Pattern'), 'mã otp');
    await user.selectOptions(within(formCard).getByLabelText('Locale'), 'vi');
    const description = within(formCard).getByLabelText('Description');
    expect(description).toHaveAttribute('maxLength', '500');
    await user.type(description, '  catches OTP sharing  ');

    apiMock.mockResolvedValueOnce(rule({ id: 'r9', name: 'vn-rule' }));
    await user.click(within(formCard).getByRole('button', { name: 'Save' }));
    const dialog = screen.getByRole('alertdialog', { name: 'New rule' });
    await user.type(within(dialog).getByLabelText(/Reason/), 'add vn coverage');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));

    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith(
        '/api/v1/admin/rules',
        expect.objectContaining({
          method: 'POST',
          body: expect.objectContaining({
            name: 'vn-rule',
            locale: 'vi',
            description: 'catches OTP sharing',
            reason: 'add vn coverage',
          }),
        }),
      ),
    );
  });

  it('edits a custom rule and only patches the changed fields', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();
    const row = (await screen.findByText('phish-en')).closest('tr') as HTMLElement;

    await user.click(within(row).getByRole('button', { name: 'Edit phish-en' }));
    const card = screen.getByRole('region', { name: 'Edit rule phish-en' });
    expect(within(card).getByLabelText('Name')).toHaveValue('phish-en');
    expect(within(card).getByLabelText('Category')).toHaveValue('SCAM_PHISHING');
    expect(within(card).getByLabelText('Locale')).toHaveValue('en');
    expect(within(card).getByLabelText('Description')).toHaveValue('catches phishing');
    expect(within(card).getByLabelText('Pattern')).toHaveValue('password');
    const save = within(card).getByRole('button', { name: 'Save' });
    expect(save).toBeDisabled();

    const name = within(card).getByLabelText('Name');
    await user.clear(name);
    await user.type(name, 'phish-vn');
    await user.selectOptions(within(card).getByLabelText('Category'), 'CUSTOM');
    await user.selectOptions(within(card).getByLabelText('Type'), 'REGEX');
    const pattern = within(card).getByLabelText('Pattern');
    await user.clear(pattern);
    await user.type(pattern, 'pass(word)?');
    await user.selectOptions(within(card).getByLabelText('Locale'), 'vi');
    const description = within(card).getByLabelText('Description');
    await user.clear(description);
    await user.type(description, '  updated description  ');
    expect(save).toBeEnabled();

    await user.click(save);
    const dialog = screen.getByRole('alertdialog', { name: 'Edit rule phish-en' });
    apiMock.mockResolvedValueOnce(undefined);
    await user.type(within(dialog).getByLabelText(/Reason/), 'retune');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));

    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/rules/r1', {
        method: 'PATCH',
        body: {
          name: 'phish-vn',
          category: 'CUSTOM',
          patternType: 'REGEX',
          pattern: 'pass(word)?',
          locale: 'vi',
          description: 'updated description',
          reason: 'retune',
        },
      }),
    );
    await waitFor(() =>
      expect(screen.queryByRole('region', { name: 'Edit rule phish-en' })).toBeNull(),
    );
  });

  it('keeps the edit form on failure and maps field validation details without raw server text', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();
    const row = (await screen.findByText('phish-en')).closest('tr') as HTMLElement;

    await user.click(within(row).getByRole('button', { name: 'Edit phish-en' }));
    const card = screen.getByRole('region', { name: 'Edit rule phish-en' });
    const description = within(card).getByLabelText('Description');
    await user.clear(description);
    await user.type(description, 'valid local edit');
    await user.click(within(card).getByRole('button', { name: 'Save' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Edit rule phish-en' });
    apiMock.mockRejectedValueOnce(
      new ApiException(400, 'VALIDATION_FAILED', 'Internal regex detail', undefined, {
        description: 'size must be between 0 and 500',
      }),
    );
    await user.type(within(dialog).getByLabelText(/Reason/), 'test');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));

    const alert = await within(card).findByRole('alert');
    expect(alert).toHaveTextContent('Check the information you entered and try again.');
    expect(alert).toHaveTextContent('Check: Description.');
    expect(alert).not.toHaveTextContent(
      /VALIDATION_FAILED|Internal regex detail|size must be/,
    );
    expect(within(card).getByLabelText('Description')).toHaveValue('valid local edit');
  });

  it('hides Edit for built-in rules while keeping the per-row Test action', async () => {
    stubRoutes([rule({ id: 'b1', name: 'built-in-rule', builtIn: true })]);
    renderPage();
    const row = (await screen.findByText('built-in-rule')).closest('tr') as HTMLElement;
    expect(within(row).getByRole('button', { name: 'Test built-in-rule' })).toBeInTheDocument();
    expect(within(row).queryByRole('button', { name: 'Edit built-in-rule' })).toBeNull();
    expect(within(row).queryByRole('button', { name: 'Delete' })).toBeNull();
  });

  it('pre-fills and focuses the test card from a rule row', async () => {
    const user = userEvent.setup();
    stubRoutes([rule({ patternType: 'REGEX', pattern: 'pass(word)?', locale: 'vi' })]);
    renderPage();
    await screen.findByText('phish-en');

    await user.click(screen.getByRole('button', { name: 'Test phish-en' }));
    const card = screen.getByRole('region', { name: 'Test pattern' });
    expect(card).toHaveFocus();
    expect(within(card).getByLabelText('Type')).toHaveValue('REGEX');
    expect(within(card).getByLabelText('Pattern')).toHaveValue('pass(word)?');

    const row = screen.getByText('phish-en').closest('tr') as HTMLElement;
    expect(within(row).getByText('Vietnamese')).toBeInTheDocument();
    expect(within(row).getByText('catches phishing')).toBeInTheDocument();
  });

  it('pre-fills a CARD rule without showing a pattern input in the test card', async () => {
    const user = userEvent.setup();
    stubRoutes([rule({ patternType: 'CARD', pattern: 'card-detector' })]);
    renderPage();
    await screen.findByText('phish-en');

    await user.click(screen.getByRole('button', { name: 'Test phish-en' }));
    const card = screen.getByRole('region', { name: 'Test pattern' });
    expect(within(card).getByLabelText('Type')).toHaveValue('CARD');
    expect(within(card).queryByLabelText('Pattern')).toBeNull();
  });

  it('filters rules by search, category, type and enabled state', async () => {
    const user = userEvent.setup();
    stubRoutes([
      rule(),
      rule({
        id: 'r2',
        name: 'self-harm-vi',
        category: 'SELF_HARM',
        patternType: 'REGEX',
        pattern: 'tu.*sat',
        locale: 'vi',
        description: 'vi rule',
        enabled: false,
        builtIn: true,
      }),
    ]);
    renderPage();
    await screen.findByText('phish-en');
    const filters = screen.getByRole('search', { name: 'Search rules' });

    await user.type(within(filters).getByLabelText('Search rules'), 'self-harm');
    expect(screen.getByText('self-harm-vi')).toBeInTheDocument();
    expect(screen.queryByText('phish-en')).toBeNull();

    await user.selectOptions(within(filters).getByLabelText('Category'), 'SCAM_PHISHING');
    expect(screen.getByText('No results match the current filters.')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Clear filters' }));
    expect(screen.getByText('phish-en')).toBeInTheDocument();
    expect(screen.getByText('self-harm-vi')).toBeInTheDocument();
    expect(within(filters).getByLabelText('Search rules')).toHaveValue('');

    await user.selectOptions(within(filters).getByLabelText('Type'), 'REGEX');
    expect(screen.queryByText('phish-en')).toBeNull();
    expect(screen.getByText('self-harm-vi')).toBeInTheDocument();

    await user.selectOptions(within(filters).getByLabelText('Type'), '');
    await user.selectOptions(within(filters).getByLabelText('Enabled'), 'off');
    expect(screen.getByText('self-harm-vi')).toBeInTheDocument();
    expect(screen.queryByText('phish-en')).toBeNull();

    await user.selectOptions(within(filters).getByLabelText('Enabled'), 'on');
    expect(screen.getByText('phish-en')).toBeInTheDocument();
    expect(screen.queryByText('self-harm-vi')).toBeNull();

    await user.selectOptions(within(filters).getByLabelText('Enabled'), '');
    await user.selectOptions(within(filters).getByLabelText('Category'), 'SELF_HARM');
    expect(screen.getByText('self-harm-vi')).toBeInTheDocument();
    expect(screen.queryByText('phish-en')).toBeNull();
  });

  it('renders formatted API error when pattern test fails and enforces maxLength bounds', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();
    await screen.findByText('phish-en');

    await user.click(screen.getByRole('button', { name: 'New rule' }));
    expect(screen.getByLabelText('Name')).toHaveAttribute('maxLength', '200');
    const formCard = screen.getByLabelText('Name').closest('.card') as HTMLElement;
    expect(within(formCard).getByLabelText('Pattern')).toHaveAttribute('maxLength', '200');

    const card = screen.getByText('Test pattern').closest('.card') as HTMLElement;
    const testPatternInput = within(card).getByLabelText('Pattern');
    const sampleTextarea = within(card).getByLabelText('Sample text');
    expect(testPatternInput).toHaveAttribute('maxLength', '200');
    expect(sampleTextarea).toHaveAttribute('maxLength', '4000');

    await user.type(testPatternInput, 'bad-regex');
    await user.type(sampleTextarea, 'sample');
    apiMock.mockRejectedValueOnce(new ApiException(400, 'VALIDATION_FAILED', 'Internal regex detail'));
    await user.click(within(card).getByRole('button', { name: 'Run' }));

    const alert = await within(card).findByRole('alert');
    expect(alert).toHaveTextContent('Check the information you entered and try again.');
    expect(alert).not.toHaveTextContent(/VALIDATION_FAILED|Internal regex detail/);
    expect(testPatternInput).toHaveValue('bad-regex');
  });
});
