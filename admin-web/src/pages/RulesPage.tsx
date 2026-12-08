import { useCallback, useEffect, useState } from 'react';
import { api, type AlertRule } from '../api';
import {
  ALERT_CATEGORY_KEYS,
  RULE_TYPE_KEYS,
  SEVERITY_KEYS,
  labelFromMap,
  useI18n,
  type StringKey,
} from '../i18n';
import { useLatestRequest } from '../lib/async';
import { Chip, ConfirmDialog, Empty, ErrorBlock, Loading, Toast, useApiErrorMessage, useToast } from '../components/ui';
import { useSession } from '../auth';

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

export default function RulesPage() {
  const { t } = useI18n();
  const { isAdmin } = useSession();
  const [rules, setRules] = useState<AlertRule[] | null>(null);
  const [loadError, setLoadError] = useState<unknown>(null);
  const [showNew, setShowNew] = useState(false);
  const [confirmDelete, setConfirmDelete] = useState<AlertRule | null>(null);
  const [actionError, setActionError] = useState<unknown>(null);
  const [confirmCreate, setConfirmCreate] = useState(false);

  const [form, setForm] = useState({
    name: '',
    category: 'CUSTOM',
    severity: 'MEDIUM',
    patternType: 'KEYWORD',
    pattern: '',
    locale: 'any',
    description: '',
  });
  const [formError, setFormError] = useState<unknown>(null);
  const [createBusy, setCreateBusy] = useState(false);

  const [testType, setTestType] = useState('KEYWORD');
  const [testPattern, setTestPattern] = useState('');
  const [testSample, setTestSample] = useState('');
  const [testResult, setTestResult] = useState<{ matched: boolean; matches: TestHit[] } | null>(
    null,
  );
  const [testError, setTestError] = useState<unknown>(null);
  const [testBusy, setTestBusy] = useState(false);
  const latest = useLatestRequest();
  const formatError = useApiErrorMessage();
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
    latestRules(api<AlertRule[]>('/api/v1/admin/rules'), (res, err) => {
      if (res) setRules(res);
      else setLoadError(err ?? true);
    });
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
          description: form.description || undefined,
          reason,
        },
      });
      setShowNew(false);
      setConfirmCreate(false);
      setForm({ ...form, name: '', pattern: '', description: '' });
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

  if (loadError !== null && !rules) return <ErrorBlock onRetry={load} error={loadError} />;
  if (!rules) return <Loading />;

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
            onClick={() => {
              setFormError(null);
              setShowNew((v) => !v);
            }}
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
        <div className="card" style={{ marginBottom: 16 }}>
          {formError !== null && <div className="form-error" role="alert">{formatError(formError)}</div>}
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
          <div className="dialog-actions">
            <button
              className="btn ghost"
              onClick={() => {
                setFormError(null);
                setShowNew(false);
              }}
              disabled={createBusy}
            >
              {t('common.cancel')}
            </button>
            <button
              className="btn primary"
              onClick={() => setConfirmCreate(true)}
              disabled={
                createBusy ||
                !form.name.trim() ||
                (form.patternType !== 'CARD' && !form.pattern.trim())
              }
            >
              {createBusy ? t('common.loading') : t('common.save')}
            </button>
          </div>
        </div>
      )}

      {rules.length === 0 ? (
        <Empty title={t('rules.empty.title')} hint={t('rules.empty.hint')} />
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
                {isAdmin && <th scope="col" className="col-actions" aria-label={t('common.actions')} />}
              </tr>
            </thead>
            <tbody>
              {rules.map((r) => (
                <tr className="plain" key={r.id}>
                  <td data-label={t('rules.col.name')}>
                    <div>{r.name}</div>
                    {r.builtIn && <Chip tone="low">{t('rules.builtIn')}</Chip>}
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
                  <td data-label={t('rules.col.type')} className="col-lo">{labelFromMap(RULE_TYPE_KEYS, r.patternType, t)}</td>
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
                  {isAdmin && (
                    <td data-label={t('common.actions')} className="col-actions">
                      {!r.builtIn && (
                        <button className="btn danger sm" onClick={() => setConfirmDelete(r)}>
                          {t('common.delete')}
                        </button>
                      )}
                    </td>
                  )}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      <section className="card" aria-labelledby="rules-test-title">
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
          <div style={{ marginTop: 12 }}>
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
