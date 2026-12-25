import { useCallback, useEffect, useRef, useState } from 'react';
import { api, ApiException, type AlertRule } from '../api';
import {
  ALERT_CATEGORY_KEYS,
  RULE_TYPE_KEYS,
  SEVERITY_KEYS,
  labelFromMap,
  useI18n,
  type StringKey,
} from '../i18n';
import { useLatestRequest } from '../lib/async';
import { expectRecords } from '../lib/shape';
import { enumParam, textParam, useUrlDraft, useUrlState } from '../lib/url-state';
import { Chip, ConfirmDialog, Empty, ErrorBlock, Loading, Toast, useApiErrorMessage, useToast } from '../components/ui';
import { useConfirmDiscard } from '../components/UnsavedChangesGuard';
import { useSession } from '../auth';
import { useUnsavedChangesWarning } from '../hooks/useUnsavedChangesWarning';
import { canOperate } from '../lib/roles';

const SEVERITIES = ['LOW', 'MEDIUM', 'HIGH', 'CRITICAL'];
const CATEGORIES = [
  'SELF_HARM',
  'THREAT_VIOLENCE',
  'SCAM_PHISHING',
  'CREDENTIAL_SHARING',
  'ID_NUMBER',
  'MINOR_SOLICITATION',
  'DOXXING',
  'CUSTOM',
];
const TYPES = ['KEYWORD', 'REGEX', 'CARD'];
const LOCALES = ['any', 'en', 'vi'];

const LOCALE_KEYS: Partial<Record<string, StringKey>> = {
  any: 'rules.locale.any',
  en: 'rules.locale.en',
  vi: 'rules.locale.vi',
};

const FIELD_LABEL_KEYS: Record<string, StringKey> = {
  name: 'rules.field.name',
  category: 'rules.col.category',
  severity: 'rules.col.severity',
  patternType: 'rules.col.type',
  pattern: 'rules.field.pattern',
  locale: 'rules.field.locale',
  description: 'rules.field.description',
  reason: 'common.reason',
};

const RULES_URL_PARAMS = {
  q: textParam('', 200),
  category: enumParam(['', ...CATEGORIES] as const, ''),
  type: enumParam(['', ...TYPES] as const, ''),
  enabled: enumParam(['', 'on', 'off'] as const, ''),
};

function categoryLabel(
  category: string,
  t: (key: StringKey, vars?: Record<string, string | number>) => string,
): string {
  const key = ALERT_CATEGORY_KEYS[category];
  return key ? t(key) : category;
}

interface TestHit {
  offset: number;
  length: number;
  snippet: string;
}

interface RuleFormState {
  name: string;
  category: string;
  severity: string;
  patternType: string;
  pattern: string;
  locale: string;
  description: string;
}

const EMPTY_RULE_FORM: RuleFormState = {
  name: '',
  category: 'CUSTOM',
  severity: 'MEDIUM',
  patternType: 'KEYWORD',
  pattern: '',
  locale: 'any',
  description: '',
};

function buildEditBody(rule: AlertRule, form: RuleFormState): Record<string, unknown> {
  const body: Record<string, unknown> = {};
  const name = form.name.trim();
  if (name && name !== rule.name) body.name = name;
  if (form.category !== rule.category) body.category = form.category;
  if (form.severity !== rule.severity) body.severity = form.severity;
  if (form.patternType !== rule.patternType) body.patternType = form.patternType;
  if (form.patternType !== 'CARD') {
    const pattern = form.pattern.trim();
    const originalPattern = rule.patternType === 'CARD' ? '' : (rule.pattern ?? '');
    if (form.patternType !== rule.patternType || pattern !== originalPattern) {
      body.pattern = pattern;
    }
  }
  const locale = form.locale || 'any';
  if (locale !== (rule.locale || 'any')) body.locale = locale;
  const description = form.description.trim();
  if (description !== (rule.description ?? '')) body.description = description;
  return body;
}

export default function RulesPage() {
  const { t } = useI18n();
  const { isAdmin, me } = useSession();
  const canOperateUi = me === null ? true : canOperate(me.role);
  const [rules, setRules] = useState<AlertRule[] | null>(null);
  const [loadError, setLoadError] = useState<unknown>(null);
  const [refreshing, setRefreshing] = useState(false);
  const [showNew, setShowNew] = useState(false);
  const [confirmDelete, setConfirmDelete] = useState<AlertRule | null>(null);
  const [actionError, setActionError] = useState<unknown>(null);
  const [confirmCreate, setConfirmCreate] = useState(false);

  const [form, setForm] = useState<RuleFormState>({ ...EMPTY_RULE_FORM });
  const [formError, setFormError] = useState<unknown>(null);
  const [createBusy, setCreateBusy] = useState(false);

  const [editing, setEditing] = useState<AlertRule | null>(null);
  const [editForm, setEditForm] = useState<RuleFormState | null>(null);
  const [editError, setEditError] = useState<unknown>(null);
  const [pendingEdit, setPendingEdit] = useState<{
    rule: AlertRule;
    body: Record<string, unknown>;
  } | null>(null);
  const [editBusy, setEditBusy] = useState(false);

  const confirmDiscard = useConfirmDiscard();
  const editDraftBody = editing && editForm ? buildEditBody(editing, editForm) : null;
  const hasEditChanges = editDraftBody !== null && Object.keys(editDraftBody).length > 0;
  const newFormDirty = showNew && (
    form.name.trim() !== ''
    || form.category !== EMPTY_RULE_FORM.category
    || form.severity !== EMPTY_RULE_FORM.severity
    || form.patternType !== EMPTY_RULE_FORM.patternType
    || (form.patternType !== 'CARD' && form.pattern.trim() !== '')
    || form.locale !== EMPTY_RULE_FORM.locale
    || form.description.trim() !== ''
  );

  const [url, updateUrl] = useUrlState(RULES_URL_PARAMS);
  const commitSearch = useCallback(
    (value: string) => updateUrl({ q: value }, { replace: true }),
    [updateUrl],
  );
  const searchDraft = useUrlDraft(url.q, commitSearch, 0);
  const search = searchDraft.value;
  const setSearch = searchDraft.setValue;
  const categoryFilter = url.category;
  const typeFilter = url.type;
  const enabledFilter = url.enabled;

  const [testType, setTestType] = useState('KEYWORD');
  const [testPattern, setTestPattern] = useState('');
  const [testSample, setTestSample] = useState('');
  const [testResult, setTestResult] = useState<{ matched: boolean; matches: TestHit[] } | null>(
    null,
  );
  const [testError, setTestError] = useState<unknown>(null);
  const [testBusy, setTestBusy] = useState(false);
  const testCardRef = useRef<HTMLElement>(null);
  const latest = useLatestRequest();
  const formatError = useApiErrorMessage();
  const ruleErrorText = useCallback(
    (error: unknown) => {
      const base = formatError(error);
      if (error instanceof ApiException && error.code === 'VALIDATION_FAILED' && error.details) {
        const fields = Object.keys(error.details)
          .filter((key) => key in FIELD_LABEL_KEYS)
          .map((key) => t(FIELD_LABEL_KEYS[key]));
        if (fields.length > 0) {
          return `${base} ${t('rules.error.fields', { fields: fields.join(', ') })}`;
        }
      }
      return base;
    },
    [formatError, t],
  );
  const toast = useToast();
  const [pendingPatch, setPendingPatch] = useState<{
    rule: AlertRule;
    body: { enabled?: boolean; severity?: string };
    title: string;
  } | null>(null);
  const [patchBusy, setPatchBusy] = useState(false);
  const [deleteBusy, setDeleteBusy] = useState(false);

  const latestRules = useLatestRequest();

  const load = useCallback(() => {
    setLoadError(null);
    setRefreshing(true);
    latestRules(
      api<unknown>('/api/v1/admin/rules').then((res) => expectRecords<AlertRule>(res, 'rules')),
      (res, err) => {
        setRefreshing(false);
        if (res) setRules(res);
        else setLoadError(err ?? true);
      },
    );
  }, [latestRules]);

  useEffect(() => {
    load();
  }, [load]);

  // Rule mutations change safety-alert routing, so they go through the same
  // confirm-with-reason dialog as every other admin action.
  const applyPatch = async (reason: string) => {
    if (!pendingPatch) return;
    setPatchBusy(true);
    setActionError(null);
    try {
      await api(`/api/v1/admin/rules/${pendingPatch.rule.id}`, {
        method: 'PATCH',
        body: { ...pendingPatch.body, reason: reason || undefined },
      });
      setPendingPatch(null);
      toast.show(t('rules.success.updated'));
      load();
    } catch (err) {
      setActionError(err);
      setPendingPatch(null);
    } finally {
      setPatchBusy(false);
    }
  };

  const toggle = (rule: AlertRule) =>
    setPendingPatch({
      rule,
      body: { enabled: !rule.enabled },
      title: `${rule.name} — ${t('rules.col.enabled')}: ${rule.enabled ? t('common.off') : t('common.on')}`,
    });

  const changeSeverity = (rule: AlertRule, severity: string) => {
    if (severity === rule.severity) return;
    setPendingPatch({
      rule,
      body: { severity },
      title: `${rule.name} — ${t('rules.col.severity')}: ${labelFromMap(SEVERITY_KEYS, severity, t)}`,
    });
  };

  const closeEdit = () => {
    setEditing(null);
    setEditForm(null);
    setEditError(null);
    setPendingEdit(null);
  };

  const openEdit = async (rule: AlertRule) => {
    // Switching rules (or leaving a dirty New form) replaces the visible form:
    // never discard unsaved edits without confirming first.
    if ((hasEditChanges || newFormDirty) && !(await confirmDiscard())) return;
    setShowNew(false);
    if (newFormDirty) {
      setForm({ ...EMPTY_RULE_FORM });
    }
    setFormError(null);
    setEditError(null);
    setActionError(null);
    setEditing(rule);
    setEditForm({
      name: rule.name,
      category: rule.category,
      severity: rule.severity,
      patternType: rule.patternType,
      pattern: rule.patternType === 'CARD' ? '' : (rule.pattern ?? ''),
      locale: rule.locale || 'any',
      description: rule.description ?? '',
    });
  };

  const cancelEdit = async () => {
    if (hasEditChanges && !(await confirmDiscard())) return;
    closeEdit();
  };

  const cancelNew = async () => {
    if (createBusy) return;
    if (newFormDirty && !(await confirmDiscard())) return;
    setFormError(null);
    setShowNew(false);
    setForm({ ...EMPTY_RULE_FORM });
  };

  const toggleNew = async () => {
    if ((hasEditChanges || newFormDirty) && !(await confirmDiscard())) return;
    setFormError(null);
    if (editing) {
      closeEdit();
      setShowNew(true);
      return;
    }
    if (showNew) {
      setShowNew(false);
      setForm({ ...EMPTY_RULE_FORM });
    } else {
      setShowNew(true);
    }
  };

  const applyEdit = async (reason: string) => {
    if (!pendingEdit || editBusy) return;
    setEditBusy(true);
    setActionError(null);
    try {
      await api(`/api/v1/admin/rules/${pendingEdit.rule.id}`, {
        method: 'PATCH',
        body: { ...pendingEdit.body, reason: reason || undefined },
      });
      setPendingEdit(null);
      setEditing(null);
      setEditForm(null);
      setEditError(null);
      toast.show(t('rules.success.updated'));
      load();
    } catch (err) {
      // Keep the edit form open with the operator's values so the failure can
      // be corrected without retyping; surface it inside the form card.
      setPendingEdit(null);
      setEditError(err);
    } finally {
      setEditBusy(false);
    }
  };

  const create = async (reason: string) => {
    if (createBusy) return;
    setCreateBusy(true);
    setFormError(null);
    try {
      await api('/api/v1/admin/rules', {
        method: 'POST',
        body: {
          name: form.name.trim(),
          category: form.category,
          severity: form.severity,
          patternType: form.patternType,
          pattern: form.patternType === 'CARD' ? undefined : form.pattern.trim(),
          locale: form.locale || undefined,
          description: form.description.trim() || undefined,
          reason,
        },
      });
      setShowNew(false);
      setConfirmCreate(false);
      setForm({ ...EMPTY_RULE_FORM });
      toast.show(t('rules.success.created'));
      load();
    } catch (err) {
      // Close the confirmation so the typed failure is visible in the form
      // instead of hidden underneath the modal scrim.
      setConfirmCreate(false);
      setFormError(err);
    } finally {
      setCreateBusy(false);
    }
  };

  const remove = async (reason: string) => {
    if (!confirmDelete || deleteBusy) return;
    setDeleteBusy(true);
    setActionError(null);
    try {
      await api(`/api/v1/admin/rules/${confirmDelete.id}`, {
        method: 'DELETE',
        body: { reason: reason || undefined },
      });
      if (editing?.id === confirmDelete.id) closeEdit();
      setConfirmDelete(null);
      toast.show(t('rules.success.deleted'));
      load();
    } catch (err) {
      setActionError(err);
      setConfirmDelete(null);
    } finally {
      setDeleteBusy(false);
    }
  };

  const runTest = () => {
    if (testBusy) return;
    setTestBusy(true);
    setTestResult(null);
    setTestError(null);
    // Only the newest response may write state: a second click on Run must not
    // be overwritten by a slower earlier result.
    latest(api<{ matched: boolean; matches: TestHit[] }>('/api/v1/admin/rules/test', {
      method: 'POST',
      body: {
        patternType: testType,
        pattern: testType === 'CARD' ? undefined : testPattern.trim(),
        sampleText: testSample,
      },
    }), (res, err) => {
      setTestBusy(false);
      if (res) setTestResult(res);
      else setTestError(err ?? true);
    });
  };

  const prefillTest = (rule: AlertRule) => {
    // Invalidate any in-flight test from the previous rule so its late
    // response cannot render under the newly prefilled pattern.
    latest.cancel();
    setTestBusy(false);
    setTestType(rule.patternType);
    setTestPattern(rule.patternType === 'CARD' ? '' : (rule.pattern ?? ''));
    setTestResult(null);
    setTestError(null);
    testCardRef.current?.scrollIntoView?.({ block: 'center' });
    testCardRef.current?.focus?.({ preventScroll: true });
  };

  // Changing any test input invalidates both a pending request and the old
  // result; a stale "Matched" chip under edited inputs would be misleading.
  useEffect(() => {
    latest.cancel();
    setTestBusy(false);
    setTestResult(null);
    setTestError(null);
  }, [testType, testPattern, testSample, latest]);

  const clearFilters = () => {
    searchDraft.reset('');
    updateUrl({ q: '', category: '', type: '', enabled: '' }, { replace: true });
  };

  useUnsavedChangesWarning(hasEditChanges || newFormDirty);

  if (loadError !== null && !rules) return <ErrorBlock onRetry={load} error={loadError} retrying={refreshing} />;
  if (!rules) return <Loading />;

  const query = search.trim().toLowerCase();
  const filteredRules = rules.filter((rule) => {
    if (query) {
      const haystack = `${rule.name} ${rule.pattern ?? ''} ${rule.description ?? ''}`.toLowerCase();
      if (!haystack.includes(query)) return false;
    }
    if (categoryFilter && rule.category !== categoryFilter) return false;
    if (typeFilter && rule.patternType !== typeFilter) return false;
    if (enabledFilter === 'on' && !rule.enabled) return false;
    if (enabledFilter === 'off' && rule.enabled) return false;
    return true;
  });
  const filtersActive = query !== '' || categoryFilter !== '' || typeFilter !== '' || enabledFilter !== '';
  const localeOptions = (current: string) =>
    LOCALES.includes(current) ? LOCALES : [...LOCALES, current];

  const renderLocaleOptions = (current: string) =>
    localeOptions(current).map((locale) => (
      <option key={locale} value={locale}>{labelFromMap(LOCALE_KEYS, locale, t)}</option>
    ));

  return (
    <>
      {loadError !== null && (
        <div className="form-error" role="alert">
          <span>{formatError(loadError)}</span>{' '}
          <button type="button" className="btn ghost sm" onClick={load}>
            {t('common.retry')}
          </button>
        </div>
      )}
      {isAdmin && (
        <div className="filters">
          <button
            className="btn primary"
            aria-expanded={showNew}
            onClick={() => void toggleNew()}
          >
            {t('rules.new')}
          </button>
        </div>
      )}

      {actionError !== null && (
        <div className="form-error" role="alert">
          {formatError(actionError)}
        </div>
      )}

      {showNew && (
        <form
          className="card"
          style={{ marginBottom: 16 }}
          noValidate
          onSubmit={(e) => {
            e.preventDefault();
            if (createBusy || !form.name.trim() || (form.patternType !== 'CARD' && !form.pattern.trim())) return;
            setConfirmCreate(true);
          }}
        >
          {formError !== null && <div className="form-error" role="alert">{ruleErrorText(formError)}</div>}
          <div className="filters">
            <div className="field" style={{ minWidth: 200 }}>
              <label htmlFor="rule-name">{t('rules.field.name')}</label>
              <input
                id="rule-name"
                className="input"
                maxLength={200}
                value={form.name}
                onChange={(e) => setForm({ ...form, name: e.target.value })}
              />
            </div>
            <div className="field">
              <label htmlFor="rule-cat">{t('rules.col.category')}</label>
              <select
                id="rule-cat"
                className="select"
                value={form.category}
                onChange={(e) => setForm({ ...form, category: e.target.value })}
              >
                {CATEGORIES.map((c) => (
                  <option key={c} value={c}>{categoryLabel(c, t)}</option>
                ))}
              </select>
            </div>
            <div className="field">
              <label htmlFor="rule-sev">{t('rules.col.severity')}</label>
              <select
                id="rule-sev"
                className="select"
                value={form.severity}
                onChange={(e) => setForm({ ...form, severity: e.target.value })}
              >
                {SEVERITIES.map((s) => (
                  <option key={s} value={s}>{labelFromMap(SEVERITY_KEYS, s, t)}</option>
                ))}
              </select>
            </div>
            <div className="field">
              <label htmlFor="rule-type">{t('rules.col.type')}</label>
              <select
                id="rule-type"
                className="select"
                value={form.patternType}
                onChange={(e) => setForm({ ...form, patternType: e.target.value })}
              >
                {TYPES.map((tp) => (
                  <option key={tp} value={tp}>{labelFromMap(RULE_TYPE_KEYS, tp, t)}</option>
                ))}
              </select>
            </div>
            <div className="field">
              <label htmlFor="rule-locale">{t('rules.field.locale')}</label>
              <select
                id="rule-locale"
                className="select"
                value={form.locale}
                onChange={(e) => setForm({ ...form, locale: e.target.value })}
              >
                {renderLocaleOptions(form.locale)}
              </select>
            </div>
          </div>
          {form.patternType !== 'CARD' && (
            <div className="field">
              <label htmlFor="rule-pattern">{t('rules.field.pattern')}</label>
              <input
                id="rule-pattern"
                className="input mono"
                maxLength={200}
                value={form.pattern}
                onChange={(e) => setForm({ ...form, pattern: e.target.value })}
              />
            </div>
          )}
          <div className="field">
            <label htmlFor="rule-description">{t('rules.field.description')}</label>
            <input
              id="rule-description"
              className="input"
              maxLength={500}
              value={form.description}
              onChange={(e) => setForm({ ...form, description: e.target.value })}
            />
          </div>
          <div className="dialog-actions">
            <button
              type="button"
              className="btn ghost"
              onClick={() => void cancelNew()}
              disabled={createBusy}
            >
              {t('common.cancel')}
            </button>
            <button
              type="submit"
              className="btn primary"
              disabled={
                createBusy ||
                !form.name.trim() ||
                (form.patternType !== 'CARD' && !form.pattern.trim())
              }
            >
              {createBusy ? t('common.loading') : t('common.save')}
            </button>
          </div>
        </form>
      )}

      {editing && editForm && (
        <form
          className="card"
          role="region"
          aria-label={`${t('rules.edit')} ${editing.name}`}
          style={{ marginBottom: 16 }}
          noValidate
          onSubmit={(e) => {
            e.preventDefault();
            if (editBusy || !editForm.name.trim() || (editForm.patternType !== 'CARD' && !editForm.pattern.trim()) || !hasEditChanges) return;
            const body = buildEditBody(editing, editForm);
            if (Object.keys(body).length > 0) setPendingEdit({ rule: editing, body });
          }}
        >
          {editError !== null && (
            <div className="form-error" role="alert">{ruleErrorText(editError)}</div>
          )}
          <div className="filters">
            <div className="field" style={{ minWidth: 200 }}>
              <label htmlFor="rule-edit-name">{t('rules.field.name')}</label>
              <input
                id="rule-edit-name"
                className="input"
                maxLength={200}
                value={editForm.name}
                onChange={(e) => setEditForm({ ...editForm, name: e.target.value })}
              />
            </div>
            <div className="field">
              <label htmlFor="rule-edit-cat">{t('rules.col.category')}</label>
              <select
                id="rule-edit-cat"
                className="select"
                value={editForm.category}
                onChange={(e) => setEditForm({ ...editForm, category: e.target.value })}
              >
                {CATEGORIES.map((c) => (
                  <option key={c} value={c}>{categoryLabel(c, t)}</option>
                ))}
              </select>
            </div>
            <div className="field">
              <label htmlFor="rule-edit-sev">{t('rules.col.severity')}</label>
              <select
                id="rule-edit-sev"
                className="select"
                value={editForm.severity}
                onChange={(e) => setEditForm({ ...editForm, severity: e.target.value })}
              >
                {SEVERITIES.map((s) => (
                  <option key={s} value={s}>{labelFromMap(SEVERITY_KEYS, s, t)}</option>
                ))}
              </select>
            </div>
            <div className="field">
              <label htmlFor="rule-edit-type">{t('rules.col.type')}</label>
              <select
                id="rule-edit-type"
                className="select"
                value={editForm.patternType}
                onChange={(e) => setEditForm({ ...editForm, patternType: e.target.value })}
              >
                {TYPES.map((tp) => (
                  <option key={tp} value={tp}>{labelFromMap(RULE_TYPE_KEYS, tp, t)}</option>
                ))}
              </select>
            </div>
            <div className="field">
              <label htmlFor="rule-edit-locale">{t('rules.field.locale')}</label>
              <select
                id="rule-edit-locale"
                className="select"
                value={editForm.locale}
                onChange={(e) => setEditForm({ ...editForm, locale: e.target.value })}
              >
                {renderLocaleOptions(editForm.locale)}
              </select>
            </div>
          </div>
          {editForm.patternType !== 'CARD' && (
            <div className="field">
              <label htmlFor="rule-edit-pattern">{t('rules.field.pattern')}</label>
              <input
                id="rule-edit-pattern"
                className="input mono"
                maxLength={200}
                value={editForm.pattern}
                onChange={(e) => setEditForm({ ...editForm, pattern: e.target.value })}
              />
            </div>
          )}
          <div className="field">
            <label htmlFor="rule-edit-description">{t('rules.field.description')}</label>
            <input
              id="rule-edit-description"
              className="input"
              maxLength={500}
              value={editForm.description}
              onChange={(e) => setEditForm({ ...editForm, description: e.target.value })}
            />
          </div>
          <div className="dialog-actions">
            <button type="button" className="btn ghost" onClick={() => void cancelEdit()} disabled={editBusy}>
              {t('common.cancel')}
            </button>
            <button
              type="submit"
              className="btn primary"
              disabled={
                editBusy ||
                !editForm.name.trim() ||
                (editForm.patternType !== 'CARD' && !editForm.pattern.trim()) ||
                !hasEditChanges
              }
            >
              {editBusy ? t('common.loading') : t('common.save')}
            </button>
          </div>
        </form>
      )}

      <div className="filters" role="search" aria-label={t('rules.filter.search')}>
        <label className="filter-field">
          <span>{t('rules.filter.search')}</span>
          <input
            type="search"
            className="input"
            placeholder={t('rules.filter.search')}
            value={search}
            onChange={(e) => setSearch(e.target.value)}
          />
        </label>
        <label className="filter-field">
          <span>{t('rules.col.category')}</span>
          <select
            className="select"
            value={categoryFilter}
            onChange={(e) => updateUrl({ category: e.target.value })}
          >
            <option value="">{t('rules.filter.categoryAll')}</option>
            {CATEGORIES.map((c) => (
              <option key={c} value={c}>{categoryLabel(c, t)}</option>
            ))}
          </select>
        </label>
        <label className="filter-field">
          <span>{t('rules.col.type')}</span>
          <select
            className="select"
            value={typeFilter}
            onChange={(e) => updateUrl({ type: e.target.value })}
          >
            <option value="">{t('rules.filter.typeAll')}</option>
            {TYPES.map((tp) => (
              <option key={tp} value={tp}>{labelFromMap(RULE_TYPE_KEYS, tp, t)}</option>
            ))}
          </select>
        </label>
        <label className="filter-field">
          <span>{t('rules.col.enabled')}</span>
          <select
            className="select"
            value={enabledFilter}
            onChange={(e) => updateUrl({ enabled: e.target.value })}
          >
            <option value="">{t('rules.filter.enabledAll')}</option>
            <option value="on">{t('rules.filter.enabledOn')}</option>
            <option value="off">{t('rules.filter.enabledOff')}</option>
          </select>
        </label>
        {filtersActive && filteredRules.length > 0 && (
          <button type="button" className="btn ghost sm" onClick={clearFilters}>
            {t('common.filters.clear')}
          </button>
        )}
      </div>

      {rules.length === 0 ? (
        <Empty title={t('rules.empty.title')} hint={t('rules.empty.hint')} />
      ) : filteredRules.length === 0 ? (
        <Empty hint={t('common.empty.filtered')} onClearFilters={clearFilters} />
      ) : (
        <div className="table-wrap responsive-cards" style={{ marginBottom: 20 }}>
          <table>
            <thead>
              <tr>
                <th scope="col">{t('rules.col.name')}</th>
                <th scope="col" className="col-lo">{t('rules.col.category')}</th>
                <th scope="col" className="col-lo">{t('rules.col.severity')}</th>
                <th scope="col" className="col-lo">{t('rules.col.type')}</th>
                <th scope="col" className="col-lo">{t('rules.col.pattern')}</th>
                <th scope="col">{t('rules.col.enabled')}</th>
                <th scope="col" className="col-actions">
                  <span className="sr-only">{t('common.actions')}</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {filteredRules.map((r) => (
                <tr className="plain" key={r.id}>
                  <td data-label={t('rules.col.name')}>
                    <div>{r.name}</div>
                    {r.builtIn && <Chip tone="low">{t('rules.builtIn')}</Chip>}
                    {r.description && (
                      <div className="muted micro-copy">{r.description}</div>
                    )}
                  </td>
                  <td data-label={t('rules.col.category')} className="col-lo">{categoryLabel(r.category, t)}</td>
                  <td data-label={t('rules.col.severity')} className="col-lo">
                    {isAdmin ? (
                      <select
                        className="select"
                        style={{ width: 'auto' }}
                        aria-label={`${t('rules.col.severity')} ${r.name}`}
                        value={r.severity}
                        onChange={(e) => changeSeverity(r, e.target.value)}
                      >
                        {SEVERITIES.map((s) => (
                          <option key={s} value={s}>{labelFromMap(SEVERITY_KEYS, s, t)}</option>
                        ))}
                      </select>
                    ) : (
                      <Chip tone={r.severity.toLowerCase()}>{labelFromMap(SEVERITY_KEYS, r.severity, t)}</Chip>
                    )}
                  </td>
                  <td data-label={t('rules.col.type')} className="col-lo">
                    <div>{labelFromMap(RULE_TYPE_KEYS, r.patternType, t)}</div>
                    <div className="muted micro-copy">{labelFromMap(LOCALE_KEYS, r.locale, t)}</div>
                  </td>
                  <td data-label={t('rules.col.pattern')} className="mono truncate col-lo" title={r.pattern ?? undefined}>
                    {r.pattern ?? '—'}
                  </td>
                  <td data-label={t('rules.col.enabled')}>
                    <label className="check-hit">
                      <input
                        type="checkbox"
                        className="checkbox"
                        aria-label={`${t('rules.col.enabled')} ${r.name}`}
                        checked={r.enabled}
                        disabled={!isAdmin}
                        onChange={() => toggle(r)}
                      />
                    </label>
                  </td>
                  <td data-label={t('common.actions')} className="col-actions">
                    <div className="action-row">
                      {canOperateUi && (
                        <button
                          type="button"
                          className="btn ghost sm"
                          aria-label={`${t('rules.action.test')} ${r.name}`}
                          onClick={() => prefillTest(r)}
                        >
                          {t('rules.action.test')}
                        </button>
                      )}
                      {isAdmin && !r.builtIn && (
                        <>
                          <button
                            type="button"
                            className="btn ghost sm"
                            aria-label={`${t('rules.action.edit')} ${r.name}`}
                            onClick={() => void openEdit(r)}
                          >
                            {t('rules.action.edit')}
                          </button>
                          <button
                            type="button"
                            className="btn danger sm"
                            aria-label={`${t('common.delete')} ${r.name}`}
                            onClick={() => setConfirmDelete(r)}
                          >
                            {t('common.delete')}
                          </button>
                        </>
                      )}
                    </div>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      {canOperateUi && (
      <section
        ref={testCardRef}
        tabIndex={-1}
        className="card"
        aria-labelledby="rules-test-title"
      >
        <h2 id="rules-test-title" style={{ marginTop: 0, fontSize: '1rem' }}>{t('rules.test')}</h2>
        <div className="filters">
          <select
            className="select"
            aria-label={t('rules.col.type')}
            value={testType}
            onChange={(e) => setTestType(e.target.value)}
          >
            {TYPES.map((tp) => (
              <option key={tp} value={tp}>{labelFromMap(RULE_TYPE_KEYS, tp, t)}</option>
            ))}
          </select>
          {testType !== 'CARD' && (
            <input
              className="input mono"
              maxLength={200}
              placeholder={t('rules.field.pattern')}
              aria-label={t('rules.field.pattern')}
              value={testPattern}
              onChange={(e) => setTestPattern(e.target.value)}
            />
          )}
        </div>
        <div className="field">
          <textarea
            className="textarea"
            rows={3}
            maxLength={4000}
            placeholder={t('rules.test.sample')}
            aria-label={t('rules.test.sample')}
            value={testSample}
            onChange={(e) => setTestSample(e.target.value)}
          />
        </div>
        <button
          className="btn"
          onClick={runTest}
          disabled={
            testBusy || !testSample.trim() || (testType !== 'CARD' && !testPattern.trim())
          }
        >
          {testBusy ? t('common.loading') : t('rules.test.run')}
        </button>
        {testError != null && (
          <div className="form-error" role="alert" style={{ marginTop: 12 }}>
            {formatError(testError)}
          </div>
        )}
        {testResult && (
          <div style={{ marginTop: 12 }} role="status" aria-live="polite">
            <Chip tone={testResult.matched ? 'high' : 'success'}>
              {testResult.matched ? t('rules.test.matched') : t('rules.test.none')}
            </Chip>
            {testResult.matches.map((m, i) => (
              <div className="snippet" key={i}>
                {m.snippet}
                <div className="muted micro-copy">
                  {t('rules.test.hit', { offset: m.offset, length: m.length })}
                </div>
              </div>
            ))}
          </div>
        )}
      </section>
      )}

      {confirmDelete && (
        <ConfirmDialog
          title={`${t('common.delete')} ${confirmDelete.name}`}
          requireReason
          maxReasonLength={500}
          confirmDanger
          busy={deleteBusy}
          onConfirm={(reason) => void remove(reason)}
          onCancel={() => setConfirmDelete(null)}
        />
      )}

      {confirmCreate && (
        <ConfirmDialog
          title={t('rules.new')}
          requireReason
          maxReasonLength={500}
          busy={createBusy}
          onConfirm={(reason) => void create(reason)}
          onCancel={() => setConfirmCreate(false)}
        />
      )}

      {pendingEdit && (
        <ConfirmDialog
          title={`${t('rules.edit')} ${pendingEdit.rule.name}`}
          requireReason
          maxReasonLength={500}
          busy={editBusy}
          onConfirm={(reason) => void applyEdit(reason)}
          onCancel={() => setPendingEdit(null)}
        />
      )}

      {pendingPatch && (
        <ConfirmDialog
          title={pendingPatch.title}
          requireReason
          maxReasonLength={500}
          busy={patchBusy}
          onConfirm={(reason) => void applyPatch(reason)}
          onCancel={() => setPendingPatch(null)}
        />
      )}
      <Toast message={toast.message} />
    </>
  );
}
