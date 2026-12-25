import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import {
  api,
  auditExportDownloadPath,
  type AuditArchiveBatch,
  type AuditArchivePreview,
  type AuditArchiveRunResult,
  type AuditChainVerifyResult,
  type AuditExportJob,
  type AuditGovernancePolicy,
  type AuditSavedView,
} from '../api';
import { useI18n, type StringKey } from '../i18n';
import { expectRecords, isRecord, malformedResponse } from '../lib/shape';
import {
  Chip,
  ConfirmDialog,
  fmtNum,
  fmtTime,
  useApiErrorMessage,
} from './ui';

const POLL_MS = 4_000;

function downloadBlob(blob: Blob, filename: string) {
  const href = URL.createObjectURL(blob);
  try {
    const link = document.createElement('a');
    link.href = href;
    link.download = filename;
    document.body.appendChild(link);
    link.click();
    link.remove();
  } finally {
    URL.revokeObjectURL(href);
  }
}

function exportTone(status: string): string {
  switch (status) {
    case 'READY':
      return 'success';
    case 'FAILED':
      return 'high';
    case 'EXPIRED':
      return 'low';
    default:
      return 'medium';
  }
}

const EXPORT_STATUS_KEYS: Partial<Record<string, StringKey>> = {
  QUEUED: 'audit.exports.status.QUEUED',
  RUNNING: 'audit.exports.status.RUNNING',
  READY: 'audit.exports.status.READY',
  FAILED: 'audit.exports.status.FAILED',
  EXPIRED: 'audit.exports.status.EXPIRED',
};

// ---- Async audit exports (ADMIN) ----

export function AuditExportsPanel({
  filterParams,
  purpose,
  dateRangeInvalid,
}: {
  filterParams: URLSearchParams;
  purpose: string;
  dateRangeInvalid: boolean;
}) {
  const { t } = useI18n();
  const formatError = useApiErrorMessage();
  const [open, setOpen] = useState(false);
  const [loaded, setLoaded] = useState(false);
  const [jobs, setJobs] = useState<AuditExportJob[] | null>(null);
  const [listBusy, setListBusy] = useState(false);
  const [listError, setListError] = useState<unknown>(null);
  const [creating, setCreating] = useState(false);
  const [createError, setCreateError] = useState<unknown>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [downloadId, setDownloadId] = useState<string | null>(null);
  const [downloadError, setDownloadError] = useState<unknown>(null);
  const seqRef = useRef(0);

  useEffect(() => () => {
    seqRef.current += 1;
  }, []);

  const loadJobs = useCallback(async () => {
    const seq = ++seqRef.current;
    setListBusy(true);
    try {
      const res = await api<unknown>('/api/v1/admin/audit/exports');
      const rows = expectRecords<AuditExportJob>(res, 'audit exports');
      if (seq === seqRef.current) {
        setJobs(rows);
        setListError(null);
      }
    } catch (err) {
      if (seq === seqRef.current) setListError(err);
    } finally {
      if (seq === seqRef.current) setListBusy(false);
    }
  }, []);

  const onToggle = (nextOpen: boolean) => {
    setOpen(nextOpen);
    if (nextOpen && !loaded) {
      setLoaded(true);
      void loadJobs();
    }
  };

  const active = Boolean(jobs?.some((job) => job.status === 'QUEUED' || job.status === 'RUNNING'));
  useEffect(() => {
    if (!open || !active) return;
    const timer = window.setInterval(() => {
      if (document.visibilityState === 'visible') void loadJobs();
    }, POLL_MS);
    return () => window.clearInterval(timer);
  }, [open, active, loadJobs]);

  const createExport = async () => {
    if (creating || dateRangeInvalid) return;
    setCreating(true);
    setCreateError(null);
    setNotice(null);
    const body: Record<string, unknown> = { purpose };
    for (const key of ['actorId', 'action', 'targetType', 'targetId', 'ip', 'from', 'to']) {
      const value = filterParams.get(key);
      if (value) body[key] = value;
    }
    try {
      const res = await api<unknown>('/api/v1/admin/audit/exports', { method: 'POST', body });
      if (!isRecord(res) || typeof res.id !== 'string') {
        throw malformedResponse('audit export job');
      }
      const job = res as unknown as AuditExportJob;
      setJobs((prev) => [job, ...(prev ?? []).filter((item) => item.id !== job.id)]);
      setNotice(t('audit.exports.queued'));
    } catch (err) {
      setCreateError(err);
    } finally {
      setCreating(false);
    }
  };

  const download = async (job: AuditExportJob) => {
    if (downloadId) return;
    setDownloadId(job.id);
    setDownloadError(null);
    try {
      const blob = await api<Blob>(auditExportDownloadPath(job.id), { asBlob: true });
      downloadBlob(blob, `admin-audit-export-${job.id}.csv`);
    } catch (err) {
      setDownloadError(err);
    } finally {
      setDownloadId(null);
    }
  };

  return (
    <details className="card audit-panel" onToggle={(e) => onToggle(e.currentTarget.open)}>
      <summary>{t('audit.exports.title')}</summary>
      <div className="action-row audit-panel-actions">
        <button
          type="button"
          className="btn primary sm"
          disabled={creating || dateRangeInvalid}
          aria-busy={creating || undefined}
          onClick={() => void createExport()}
        >
          {t('audit.exports.create')}
        </button>
        <button
          type="button"
          className="btn ghost sm"
          disabled={listBusy}
          onClick={() => void loadJobs()}
        >
          {t('audit.exports.refresh')}
        </button>
      </div>
      {createError !== null && (
        <div className="form-error" role="alert">{formatError(createError)}</div>
      )}
      {notice && <p className="muted meta-copy" role="status">{notice}</p>}
      {listError !== null && (
        <div className="form-error" role="alert">{formatError(listError)}</div>
      )}
      {downloadError !== null && (
        <div className="form-error" role="alert">{formatError(downloadError)}</div>
      )}
      {jobs === null ? (
        listBusy ? <p className="muted meta-copy" role="status">{t('common.loading')}</p> : null
      ) : jobs.length === 0 ? (
        <p className="muted meta-copy">{t('audit.exports.empty')}</p>
      ) : (
        <div className="table-wrap responsive-cards">
          <table>
            <thead>
              <tr>
                <th scope="col">{t('audit.exports.col.created')}</th>
                <th scope="col">{t('audit.exports.col.status')}</th>
                <th scope="col">{t('audit.exports.col.progress')}</th>
                <th scope="col">{t('audit.exports.col.expires')}</th>
                <th scope="col" className="col-actions">{t('common.actions')}</th>
              </tr>
            </thead>
            <tbody>
              {jobs.map((job) => (
                <tr className="plain" key={job.id}>
                  <td data-label={t('audit.exports.col.created')} className="col-time">{fmtTime(job.createdAt)}</td>
                  <td data-label={t('audit.exports.col.status')}>
                    <Chip tone={exportTone(job.status)}>
                      {EXPORT_STATUS_KEYS[job.status] ? t(EXPORT_STATUS_KEYS[job.status]!) : job.status}
                    </Chip>
                    {job.error && <div className="form-error">{job.error}</div>}
                  </td>
                  <td data-label={t('audit.exports.col.progress')} className="meta-copy">
                    {t('audit.exports.progress', {
                      done: fmtNum(job.processedRows),
                      total: fmtNum(job.totalRows || job.rowCount),
                      max: fmtNum(job.maxRows),
                    })}
                  </td>
                  <td data-label={t('audit.exports.col.expires')} className="col-time">{fmtTime(job.expiresAt)}</td>
                  <td data-label={t('common.actions')} className="col-actions">
                    {job.status === 'READY' && (
                      <button
                        type="button"
                        className="btn ghost sm"
                        disabled={downloadId === job.id}
                        aria-busy={downloadId === job.id || undefined}
                        onClick={() => void download(job)}
                      >
                        {t('audit.exports.download')}
                      </button>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </details>
  );
}

// ---- Saved audit filter views ----

export function AuditSavedViewsPanel({
  currentFilters,
  onApply,
  canMutate = true,
}: {
  currentFilters: Record<string, string>;
  onApply: (filters: Record<string, unknown>) => void;
  /** Saved-view writes are limited to ADMIN/MODERATOR; read-only staff apply only. */
  canMutate?: boolean;
}) {
  const { t } = useI18n();
  const formatError = useApiErrorMessage();
  const [loaded, setLoaded] = useState(false);
  const [views, setViews] = useState<AuditSavedView[] | null>(null);
  const [listError, setListError] = useState<unknown>(null);
  const [listBusy, setListBusy] = useState(false);
  const [name, setName] = useState('');
  const [selectedId, setSelectedId] = useState('');
  const [busy, setBusy] = useState(false);
  const [actionError, setActionError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [deleteTarget, setDeleteTarget] = useState<AuditSavedView | null>(null);
  const viewsSeqRef = useRef(0);

  useEffect(() => () => {
    viewsSeqRef.current += 1;
  }, []);

  const loadViews = useCallback(async () => {
    const seq = ++viewsSeqRef.current;
    setListBusy(true);
    setListError(null);
    try {
      const res = await api<unknown>('/api/v1/admin/audit/views');
      const rows = expectRecords<AuditSavedView>(res, 'saved views');
      if (seq === viewsSeqRef.current) {
        setViews(rows);
        setListError(null);
      }
    } catch (err) {
      if (seq === viewsSeqRef.current) setListError(err);
    } finally {
      if (seq === viewsSeqRef.current) setListBusy(false);
    }
  }, []);

  const errorText = (err: unknown, conflictKey: 'audit.views.conflict') => {
    if (isRecord(err) && 'status' in err && (err as { status?: number }).status === 409) {
      return t(conflictKey);
    }
    return formatError(err);
  };

  const onToggle = (nextOpen: boolean) => {
    if (nextOpen && !loaded) {
      setLoaded(true);
      void loadViews();
    }
  };

  const save = async (e: FormEvent) => {
    e.preventDefault();
    if (busy) return;
    const clean = name.trim();
    if (!clean) {
      setActionError(t('audit.views.name.required'));
      return;
    }
    setBusy(true);
    setActionError(null);
    setNotice(null);
    try {
      const res = await api<unknown>('/api/v1/admin/audit/views', {
        method: 'POST',
        body: { name: clean, filters: currentFilters },
      });
      if (!isRecord(res) || typeof res.id !== 'string') throw malformedResponse('saved view');
      setNotice(t('audit.views.saved'));
      setSelectedId(res.id as string);
      await loadViews();
    } catch (err) {
      setActionError(errorText(err, 'audit.views.conflict'));
    } finally {
      setBusy(false);
    }
  };

  const update = async () => {
    if (busy || !selectedId) return;
    const clean = name.trim();
    if (!clean) {
      setActionError(t('audit.views.name.required'));
      return;
    }
    setBusy(true);
    setActionError(null);
    setNotice(null);
    try {
      await api(`/api/v1/admin/audit/views/${encodeURIComponent(selectedId)}`, {
        method: 'PUT',
        body: { name: clean, filters: currentFilters },
      });
      setNotice(t('audit.views.updated'));
      await loadViews();
    } catch (err) {
      setActionError(errorText(err, 'audit.views.conflict'));
    } finally {
      setBusy(false);
    }
  };

  const remove = async (view: AuditSavedView) => {
    if (busy) return;
    setBusy(true);
    setActionError(null);
    setNotice(null);
    try {
      await api(`/api/v1/admin/audit/views/${encodeURIComponent(view.id)}`, { method: 'DELETE' });
      setNotice(t('audit.views.deleted'));
      if (selectedId === view.id) {
        setSelectedId('');
        setName('');
      }
      setDeleteTarget(null);
      await loadViews();
    } catch (err) {
      setActionError(formatError(err));
      setDeleteTarget(null);
    } finally {
      setBusy(false);
    }
  };

  const applySelected = () => {
    const view = views?.find((item) => item.id === selectedId);
    if (!view) return;
    setActionError(null);
    setNotice(null);
    onApply(view.filters ?? {});
  };

  return (
    <details className="card audit-panel" onToggle={(e) => onToggle(e.currentTarget.open)}>
      <summary>{t('audit.views.title')}</summary>
      {listError !== null && (
        <div className="form-error" role="alert">
          {formatError(listError)}{' '}
          <button
            type="button"
            className="btn ghost sm"
            onClick={() => void loadViews()}
            disabled={listBusy}
          >
            {t('common.retry')}
          </button>
        </div>
      )}
      {actionError && <div className="form-error" role="alert">{actionError}</div>}
      {notice && <p className="muted meta-copy" role="status">{notice}</p>}
      {views && views.length === 0 && (
        <p className="muted meta-copy">{t('audit.views.empty')}</p>
      )}
      {views && views.length > 0 && (
        <div className="action-row audit-panel-actions">
          <label className="filter-field">
            <span>{t('audit.views.select')}</span>
            <select
              className="select"
              aria-label={t('audit.views.select')}
              value={selectedId}
              disabled={busy}
              onChange={(e) => {
                setSelectedId(e.target.value);
                const view = views.find((item) => item.id === e.target.value);
                setName(view?.name ?? '');
              }}
            >
              <option value="">{t('audit.views.selectPlaceholder')}</option>
              {views.map((view) => (
                <option key={view.id} value={view.id}>{view.name}</option>
              ))}
            </select>
          </label>
          <button
            type="button"
            className="btn ghost sm"
            disabled={busy || !selectedId}
            onClick={applySelected}
          >
            {t('audit.views.apply')}
          </button>
          {canMutate && (
            <>
              <button
                type="button"
                className="btn ghost sm"
                disabled={busy || !selectedId}
                onClick={() => void update()}
              >
                {t('audit.views.update')}
              </button>
              <button
                type="button"
                className="btn danger sm"
                disabled={busy || !selectedId}
                onClick={() => {
                  const view = views.find((item) => item.id === selectedId);
                  if (view) setDeleteTarget(view);
                }}
              >
                {t('common.delete')}
              </button>
            </>
          )}
        </div>
      )}
      {canMutate && (
        <form className="action-row audit-panel-actions" onSubmit={(e) => void save(e)}>
          <label className="filter-field">
            <span>{t('audit.views.name')}</span>
            <input
              className="input"
              maxLength={100}
              value={name}
              disabled={busy}
              onChange={(e) => setName(e.target.value)}
            />
          </label>
          <button type="submit" className="btn primary sm" disabled={busy} aria-busy={busy || undefined}>
            {t('audit.views.save')}
          </button>
          {listBusy && <span className="muted meta-copy">{t('common.loading')}</span>}
        </form>
      )}
      {!canMutate && listBusy && <span className="muted meta-copy">{t('common.loading')}</span>}
      {canMutate && deleteTarget && (
        <ConfirmDialog
          title={t('audit.views.deleteTitle')}
          busy={busy}
          confirmDanger
          onConfirm={() => void remove(deleteTarget)}
          onCancel={() => setDeleteTarget(null)}
        >
          <p className="muted meta-copy">{deleteTarget.name}</p>
        </ConfirmDialog>
      )}
    </details>
  );
}

// ---- Governance, archive and chain verification (ADMIN) ----

function normalizePolicy(value: unknown): AuditGovernancePolicy {
  if (!isRecord(value)) throw malformedResponse('governance policy');
  return {
    retentionDays: typeof value.retentionDays === 'number' ? value.retentionDays : 0,
    archiveEnabled: value.archiveEnabled === true,
    archiveAfterDays: typeof value.archiveAfterDays === 'number' ? value.archiveAfterDays : 0,
    revision: typeof value.revision === 'number' ? value.revision : 0,
    updatedBy: typeof value.updatedBy === 'string' ? value.updatedBy : null,
    updatedAt: typeof value.updatedAt === 'string' ? value.updatedAt : null,
  };
}

function normalizeBatches(value: unknown): AuditArchiveBatch[] {
  return expectRecords<AuditArchiveBatch>(value, 'archive batches');
}

export function AuditGovernancePanel({ defaultPurpose }: { defaultPurpose: string }) {
  const { t } = useI18n();
  const formatError = useApiErrorMessage();
  const [loaded, setLoaded] = useState(false);
  const [policy, setPolicy] = useState<AuditGovernancePolicy | null>(null);
  const [retentionDays, setRetentionDays] = useState('');
  const [archiveAfterDays, setArchiveAfterDays] = useState('');
  const [archiveEnabled, setArchiveEnabled] = useState(false);
  const [policyReason, setPolicyReason] = useState('');
  const [loadError, setLoadError] = useState<unknown>(null);
  const [policyBusy, setPolicyBusy] = useState(false);
  const [batchesBusy, setBatchesBusy] = useState(false);
  const [confirmArchive, setConfirmArchive] = useState(false);
  const [saveBusy, setSaveBusy] = useState(false);
  const [saveError, setSaveError] = useState<string | null>(null);
  const [saveNotice, setSaveNotice] = useState<string | null>(null);

  const [archiveReason, setArchiveReason] = useState('');
  const [maxRows, setMaxRows] = useState('');
  const [archiveBusy, setArchiveBusy] = useState(false);
  const [archiveError, setArchiveError] = useState<string | null>(null);
  const [preview, setPreview] = useState<AuditArchivePreview | null>(null);
  const [runResult, setRunResult] = useState<AuditArchiveRunResult | null>(null);
  const [batches, setBatches] = useState<AuditArchiveBatch[] | null>(null);
  const [batchesError, setBatchesError] = useState<unknown>(null);

  const [chainFrom, setChainFrom] = useState('');
  const [chainTo, setChainTo] = useState('');
  const [chainPurpose, setChainPurpose] = useState(defaultPurpose);
  const chainPurposeEditedRef = useRef(false);
  const [chainBusy, setChainBusy] = useState(false);
  const [chainError, setChainError] = useState<string | null>(null);
  const [chainResult, setChainResult] = useState<AuditChainVerifyResult | null>(null);
  const policySeqRef = useRef(0);
  const batchesSeqRef = useRef(0);

  useEffect(() => () => {
    policySeqRef.current += 1;
    batchesSeqRef.current += 1;
  }, []);

  // Follow the page's purpose filter until the operator types a dedicated
  // verification purpose, so a mount-time default never verifies the wrong
  // audit scope after the page purpose changes.
  useEffect(() => {
    if (!chainPurposeEditedRef.current) setChainPurpose(defaultPurpose);
  }, [defaultPurpose]);

  // Any change to the verification scope makes the previous verdict stale.
  useEffect(() => {
    setChainResult(null);
  }, [chainFrom, chainTo, chainPurpose]);

  const applyPolicy = (next: AuditGovernancePolicy) => {
    setPolicy(next);
    setRetentionDays(String(next.retentionDays));
    setArchiveAfterDays(String(next.archiveAfterDays));
    setArchiveEnabled(next.archiveEnabled);
  };

  const loadPolicy = useCallback(async () => {
    const seq = ++policySeqRef.current;
    setPolicyBusy(true);
    setLoadError(null);
    try {
      const res = await api<unknown>('/api/v1/admin/audit/governance');
      const next = normalizePolicy(res);
      if (seq === policySeqRef.current) {
        applyPolicy(next);
        setLoadError(null);
      }
    } catch (err) {
      if (seq === policySeqRef.current) setLoadError(err);
    } finally {
      if (seq === policySeqRef.current) setPolicyBusy(false);
    }
  }, []);

  const loadBatches = useCallback(async () => {
    const seq = ++batchesSeqRef.current;
    setBatchesBusy(true);
    setBatchesError(null);
    try {
      const res = await api<unknown>('/api/v1/admin/audit/archive/batches?limit=25');
      const rows = normalizeBatches(res);
      if (seq === batchesSeqRef.current) {
        setBatches(rows);
        setBatchesError(null);
      }
    } catch (err) {
      if (seq === batchesSeqRef.current) setBatchesError(err);
    } finally {
      if (seq === batchesSeqRef.current) setBatchesBusy(false);
    }
  }, []);

  const onToggle = (nextOpen: boolean) => {
    if (nextOpen && !loaded) {
      setLoaded(true);
      void loadPolicy();
      void loadBatches();
    }
  };

  const savePolicy = async (e: FormEvent) => {
    e.preventDefault();
    if (saveBusy || !policy) return;
    setSaveError(null);
    setSaveNotice(null);
    const retention = Number(retentionDays);
    const archiveAfter = Number(archiveAfterDays);
    if (
      !/^\d+$/.test(retentionDays.trim())
      || retention < 1
      || retention > 3650
      || !/^\d+$/.test(archiveAfterDays.trim())
      || archiveAfter < 1
      || archiveAfter > 3650
      || archiveAfter > retention
    ) {
      setSaveError(t('audit.gov.dayInvalid'));
      return;
    }
    if (!policyReason.trim()) {
      setSaveError(t('common.reason.required'));
      return;
    }
    setSaveBusy(true);
    try {
      const res = await api<unknown>('/api/v1/admin/audit/governance', {
        method: 'PUT',
        body: {
          retentionDays: retention,
          archiveEnabled,
          archiveAfterDays: archiveAfter,
          expectedRevision: policy.revision,
          reason: policyReason.trim(),
        },
      });
      applyPolicy(normalizePolicy(res));
      setPolicyReason('');
      setSaveNotice(t('audit.gov.saved'));
    } catch (err) {
      const status = isRecord(err) && typeof (err as { status?: unknown }).status === 'number'
        ? (err as { status: number }).status
        : 0;
      if (status === 409) {
        setSaveError(t('audit.gov.conflict'));
        void loadPolicy();
      } else {
        setSaveError(formatError(err));
      }
    } finally {
      setSaveBusy(false);
    }
  };

  const archiveBody = (): { reason: string; maxRows?: number } | null => {
    if (!archiveReason.trim()) {
      setArchiveError(t('common.reason.required'));
      return null;
    }
    if (maxRows.trim()) {
      if (!/^\d+$/.test(maxRows.trim())) {
        setArchiveError(t('audit.gov.maxRowsInvalid'));
        return null;
      }
      const value = Number(maxRows.trim());
      if (value < 1 || value > 100000) {
        setArchiveError(t('audit.gov.maxRowsInvalid'));
        return null;
      }
      return { reason: archiveReason.trim(), maxRows: value };
    }
    return { reason: archiveReason.trim() };
  };

  const runPreview = async () => {
    if (archiveBusy) return;
    setArchiveError(null);
    // The preview endpoint only takes a reason; Max rows applies to the run
    // request, so an invalid run value must not block previewing.
    const reason = archiveReason.trim();
    if (!reason) {
      setArchiveError(t('common.reason.required'));
      return;
    }
    setArchiveBusy(true);
    try {
      const res = await api<AuditArchivePreview>('/api/v1/admin/audit/archive/preview', {
        method: 'POST',
        body: { reason },
      });
      if (!isRecord(res)) throw malformedResponse('archive preview');
      setPreview(res);
    } catch (err) {
      setArchiveError(formatError(err));
    } finally {
      setArchiveBusy(false);
    }
  };

  const requestArchive = () => {
    if (archiveBusy) return;
    setArchiveError(null);
    if (!archiveBody()) return;
    setConfirmArchive(true);
  };

  const runArchive = async () => {
    if (archiveBusy) return;
    setArchiveError(null);
    const body = archiveBody();
    if (!body) {
      setConfirmArchive(false);
      return;
    }
    setArchiveBusy(true);
    try {
      const res = await api<unknown>('/api/v1/admin/audit/archive', { method: 'POST', body });
      if (!isRecord(res)) throw malformedResponse('archive result');
      setRunResult(res as unknown as AuditArchiveRunResult);
      setArchiveReason('');
      setConfirmArchive(false);
      void loadBatches();
    } catch (err) {
      setConfirmArchive(false);
      setArchiveError(formatError(err));
    } finally {
      setArchiveBusy(false);
    }
  };

  const verifyChain = async (e: FormEvent) => {
    e.preventDefault();
    if (chainBusy) return;
    setChainError(null);
    setChainResult(null);
    const purpose = chainPurpose.trim();
    if (!purpose) {
      setChainError(t('audit.chain.purposeRequired'));
      return;
    }
    const from = chainFrom.trim();
    const to = chainTo.trim();
    if ((from && !/^\d+$/.test(from)) || (to && !/^\d+$/.test(to))) {
      setChainError(t('audit.chain.rangeInvalid'));
      return;
    }
    if (from && to && Number(from) > Number(to)) {
      setChainError(t('audit.chain.rangeInvalid'));
      return;
    }
    const q = new URLSearchParams({ purpose });
    if (from) q.set('fromId', from);
    if (to) q.set('toId', to);
    setChainBusy(true);
    try {
      const res = await api<unknown>(`/api/v1/admin/audit/chain/verify?${q.toString()}`);
      if (!isRecord(res) || typeof res.valid !== 'boolean') {
        throw malformedResponse('chain verification');
      }
      setChainResult(res as unknown as AuditChainVerifyResult);
    } catch (err) {
      setChainError(formatError(err));
    } finally {
      setChainBusy(false);
    }
  };

  return (
    <details className="card audit-panel" onToggle={(e) => onToggle(e.currentTarget.open)}>
      <summary>{t('audit.gov.title')}</summary>
      {loadError !== null && (
        <div className="form-error" role="alert">
          {formatError(loadError)}{' '}
          <button
            type="button"
            className="btn ghost sm"
            onClick={() => void loadPolicy()}
            disabled={policyBusy}
          >
            {t('common.retry')}
          </button>
        </div>
      )}
      {!policy && loadError === null && loaded && (
        <p className="muted meta-copy" role="status">{t('common.loading')}</p>
      )}
      {policy && (
        <form onSubmit={(e) => void savePolicy(e)} className="audit-gov-section">
          <h3>{t('audit.gov.policy')}</h3>
          <div className="filters">
            <label className="filter-field">
              <span>{t('audit.gov.retentionDays')}</span>
              <input
                className="input"
                type="number"
                min={1}
                max={3650}
                value={retentionDays}
                disabled={saveBusy}
                onChange={(e) => setRetentionDays(e.target.value)}
              />
            </label>
            <label className="filter-field">
              <span>{t('audit.gov.archiveAfterDays')}</span>
              <input
                className="input"
                type="number"
                min={1}
                max={3650}
                value={archiveAfterDays}
                disabled={saveBusy}
                onChange={(e) => setArchiveAfterDays(e.target.value)}
              />
            </label>
            <label className="check-row filter-check">
              <input
                type="checkbox"
                checked={archiveEnabled}
                disabled={saveBusy}
                onChange={(e) => setArchiveEnabled(e.target.checked)}
              />
              <span>{t('audit.gov.archiveEnabled')}</span>
            </label>
            <label className="filter-field">
              <span>{t('common.reason')}</span>
              <input
                className="input"
                maxLength={500}
                value={policyReason}
                disabled={saveBusy}
                onChange={(e) => setPolicyReason(e.target.value)}
              />
            </label>
            <button
              type="submit"
              className="btn primary"
              disabled={saveBusy}
              aria-busy={saveBusy || undefined}
            >
              {t('common.save')}
            </button>
          </div>
          <p className="muted meta-copy">
            {t('audit.gov.revision', { n: policy.revision })}
            {policy.updatedAt ? ` · ${fmtTime(policy.updatedAt)}` : ''}
          </p>
          {saveError && <div className="form-error" role="alert">{saveError}</div>}
          {saveNotice && <p className="muted meta-copy" role="status">{saveNotice}</p>}
        </form>
      )}

      <section className="audit-gov-section">
        <h3>{t('audit.archive.title')}</h3>
        <div className="filters">
          <label className="filter-field">
            <span>{t('common.reason')}</span>
            <input
              className="input"
              maxLength={500}
              value={archiveReason}
              disabled={archiveBusy}
              onChange={(e) => setArchiveReason(e.target.value)}
            />
          </label>
          <label className="filter-field">
            <span>{t('audit.archive.maxRows')}</span>
            <input
              className="input"
              type="number"
              min={1}
              max={100000}
              style={{ width: 120 }}
              value={maxRows}
              disabled={archiveBusy}
              onChange={(e) => setMaxRows(e.target.value)}
            />
          </label>
          <button
            type="button"
            className="btn ghost"
            disabled={archiveBusy}
            onClick={() => void runPreview()}
          >
            {t('audit.archive.preview')}
          </button>
          <button
            type="button"
            className="btn danger"
            disabled={archiveBusy}
            onClick={requestArchive}
          >
            {t('audit.archive.run')}
          </button>
        </div>
        {archiveError && <div className="form-error" role="alert">{archiveError}</div>}
        {preview && (
          <div className="card status-item">
            <div>
              <div>{t('audit.archive.previewResult', { n: fmtNum(preview.eligibleRows) })}</div>
              <div className="muted meta-copy">
                {t('audit.archive.cutoff', { time: fmtTime(preview.cutoff) })}
                {' · '}
                {t('audit.archive.range', {
                  from: preview.minId ?? '—',
                  to: preview.maxId ?? '—',
                })}
              </div>
              <div className="muted meta-copy">{preview.sourceRetentionNote}</div>
            </div>
            <Chip tone={preview.archiveEnabled ? 'success' : 'medium'}>
              {t(preview.archiveEnabled ? 'audit.gov.archiveOn' : 'audit.gov.archiveOff')}
            </Chip>
          </div>
        )}
        {runResult && (
          <p className="muted meta-copy" role="status">
            {t('audit.archive.runResult', { n: runResult.rowCount })} {runResult.note}
          </p>
        )}
        {batchesError !== null && (
          <div className="form-error" role="alert">
            {formatError(batchesError)}{' '}
            <button
              type="button"
              className="btn ghost sm"
              onClick={() => void loadBatches()}
              disabled={batchesBusy}
            >
              {t('common.retry')}
            </button>
          </div>
        )}
        {batches && batches.length > 0 && (
          <div className="table-wrap responsive-cards">
            <table>
              <thead>
                <tr>
                  <th scope="col">{t('audit.archive.col.created')}</th>
                  <th scope="col">{t('audit.archive.col.range')}</th>
                  <th scope="col">{t('audit.archive.col.rows')}</th>
                  <th scope="col">{t('audit.archive.col.manifest')}</th>
                </tr>
              </thead>
              <tbody>
                {batches.map((batch) => (
                  <tr className="plain" key={batch.id}>
                    <td data-label={t('audit.archive.col.created')} className="col-time">{fmtTime(batch.createdAt)}</td>
                    <td data-label={t('audit.archive.col.range')} className="mono micro-copy">{batch.fromId}-{batch.toId}</td>
                    <td data-label={t('audit.archive.col.rows')}>{fmtNum(batch.rowCount)}</td>
                    <td data-label={t('audit.archive.col.manifest')} className="mono micro-copy" style={{ overflowWrap: 'anywhere' }}>
                      {typeof batch.manifestHash === 'string' && batch.manifestHash
                        ? `${batch.manifestHash.slice(0, 16)}…`
                        : '—'}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>

      <section className="audit-gov-section">
        <h3>{t('audit.chain.title')}</h3>
        <form className="filters" onSubmit={(e) => void verifyChain(e)}>
          <label className="filter-field">
            <span>{t('audit.chain.fromId')}</span>
            <input
              className="input mono"
              inputMode="numeric"
              value={chainFrom}
              disabled={chainBusy}
              onChange={(e) => setChainFrom(e.target.value)}
            />
          </label>
          <label className="filter-field">
            <span>{t('audit.chain.toId')}</span>
            <input
              className="input mono"
              inputMode="numeric"
              value={chainTo}
              disabled={chainBusy}
              onChange={(e) => setChainTo(e.target.value)}
            />
          </label>
          <label className="filter-field">
            <span>{t('audit.chain.purpose')}</span>
            <input
              className="input"
              maxLength={200}
              value={chainPurpose}
              disabled={chainBusy}
              onChange={(e) => {
                chainPurposeEditedRef.current = true;
                setChainPurpose(e.target.value);
              }}
            />
          </label>
          <button
            type="submit"
            className="btn primary"
            disabled={chainBusy}
            aria-busy={chainBusy || undefined}
          >
            {t('audit.chain.verify')}
          </button>
        </form>
        {chainError && <div className="form-error" role="alert">{chainError}</div>}
        {chainResult && (
          <div className="card status-item" role="status">
            <div>
              <div>
                <Chip tone={chainResult.valid ? 'success' : 'high'}>
                  {t(chainResult.valid ? 'audit.chain.valid' : 'audit.chain.invalid')}
                </Chip>{' '}
                {t('audit.chain.checked', { n: fmtNum(chainResult.checked) })}
              </div>
              {!chainResult.valid && (
                <div className="form-error">
                  {t('audit.chain.break', { id: chainResult.breakId ?? '—' })}
                  {chainResult.reason ? ` · ${chainResult.reason}` : ''}
                </div>
              )}
            </div>
          </div>
        )}
      </section>
      {confirmArchive && (
        <ConfirmDialog
          title={t('audit.archive.confirmTitle')}
          confirmDanger
          busy={archiveBusy}
          onConfirm={() => void runArchive()}
          onCancel={() => setConfirmArchive(false)}
        >
          <p className="muted meta-copy">{t('audit.archive.confirmHint')}</p>
          {preview && (
            <p className="muted meta-copy">
              {t('audit.archive.previewResult', { n: fmtNum(preview.eligibleRows) })}
            </p>
          )}
        </ConfirmDialog>
      )}
    </details>
  );
}
