import { useCallback, useEffect, useRef, useState } from 'react';
import { api, ApiException, type SocialAdminState, type SocialAnnouncement } from '../api';
import { useSession } from '../auth';
import { useI18n } from '../i18n';
import { enumParam, useUrlState } from '../lib/url-state';
import {
  Chip,
  ConfirmDialog,
  ErrorBlock,
  Loading,
  Toast,
  fmtTime,
  useApiErrorMessage,
  useToast,
} from '../components/ui';

const TITLE_MAX = 100;
const BODY_MAX = 500;
const EMPTY_DRAFT: SocialAnnouncement = { titleVi: '', bodyVi: '', titleEn: '', bodyEn: '' };
const SOCIAL_URL_PARAMS = {
  preview: enumParam(['', 'vi', 'en'] as const, ''),
};

type PendingAction =
  | { kind: 'flags'; webEnabled: boolean; videoUploadsEnabled: boolean; shortVideosVisible?: boolean }
  | { kind: 'publish' }
  | { kind: 'unpublish' };

/**
 * ADMIN-only runtime controls for the web Social surface plus the live
 * announcement CMS. Every mutation sends the revision the page loaded; a
 * conflict means someone else saved first, so the page reloads instead of
 * overwriting. Flag flips take effect on the next API request — there is no
 * client-side cache to invalidate.
 */
export default function SocialPage() {
  const { t, lang } = useI18n();
  const { isAdmin, loading: sessionLoading } = useSession();
  const formatError = useApiErrorMessage();
  const toast = useToast();

  const [state, setState] = useState<SocialAdminState | null>(null);
  const [loadError, setLoadError] = useState<unknown>(null);
  const [refreshing, setRefreshing] = useState(false);
  const [conflict, setConflict] = useState(false);
  const [actionError, setActionError] = useState<unknown>(null);

  const [webEnabled, setWebEnabled] = useState(false);
  const [videoEnabled, setVideoEnabled] = useState(false);
  const [shortVideosVisible, setShortVideosVisible] = useState(true);
  const [flagsBusy, setFlagsBusy] = useState(false);

  const [draftForm, setDraftForm] = useState(EMPTY_DRAFT);
  const [draftBusy, setDraftBusy] = useState(false);
  // The preview language is shareable; the draft itself never goes in the URL.
  const [url, updateUrl] = useUrlState(SOCIAL_URL_PARAMS);
  const previewLang = (url.preview || lang) as 'vi' | 'en';

  const [pending, setPending] = useState<PendingAction | null>(null);
  const [pendingBusy, setPendingBusy] = useState(false);

  const refreshRequest = useRef(0);
  const conflictBaseline = useRef<SocialAdminState | null>(null);
  const stateRef = useRef<SocialAdminState | null>(null);

  useEffect(() => {
    stateRef.current = state;
  }, [state]);

  const updateSettings = useCallback((next: SocialAdminState) => {
    setState(next);
    setWebEnabled(next.webEnabled);
    setVideoEnabled(next.videoUploadsEnabled);
    setShortVideosVisible(next.shortVideosVisible ?? true);
    stateRef.current = next;
  }, []);

  const adopt = useCallback((next: SocialAdminState) => {
    updateSettings(next);
    const draft = next.draft ?? EMPTY_DRAFT;
    setDraftForm({ titleVi: draft.titleVi, bodyVi: draft.bodyVi, titleEn: draft.titleEn, bodyEn: draft.bodyEn });
  }, [updateSettings]);

  // Conflict reloads must never throw away input the admin is still
  // editing. Per field: whenever the local value differs from the pre-
  // mutation baseline it carries admin intent and is kept; untouched fields
  // adopt the authoritative server value so the console never drifts stale.
  const load = useCallback(() => {
    const request = ++refreshRequest.current;
    // Merge against the last rendered server state too, so a manual Refresh
    // keeps unsaved draft text and switch flips instead of discarding them.
    const before = conflictBaseline.current || stateRef.current;
    setLoadError(null);
    setRefreshing(true);
    api<SocialAdminState>('/api/v1/admin/social/settings')
      .then((next) => {
        if (request !== refreshRequest.current) return;
        if (!before) {
          adopt(next);
          return;
        }
        setState(next);
        stateRef.current = next;
        setWebEnabled((latest) => latest === before.webEnabled ? next.webEnabled : latest);
        setVideoEnabled((latest) => latest === before.videoUploadsEnabled ? next.videoUploadsEnabled : latest);
        setShortVideosVisible((latest) => latest === (before.shortVideosVisible ?? true)
          ? next.shortVideosVisible ?? true
          : latest);
        const baseDraft = before.draft ?? EMPTY_DRAFT;
        const nextDraft = next.draft ?? EMPTY_DRAFT;
        setDraftForm((latest) => ({
          titleVi: latest.titleVi === baseDraft.titleVi ? nextDraft.titleVi : latest.titleVi,
          bodyVi: latest.bodyVi === baseDraft.bodyVi ? nextDraft.bodyVi : latest.bodyVi,
          titleEn: latest.titleEn === baseDraft.titleEn ? nextDraft.titleEn : latest.titleEn,
          bodyEn: latest.bodyEn === baseDraft.bodyEn ? nextDraft.bodyEn : latest.bodyEn,
        }));
        conflictBaseline.current = null;
      })
      .catch((error) => {
        if (request === refreshRequest.current) setLoadError(error ?? true);
      })
      .finally(() => {
        if (request === refreshRequest.current) setRefreshing(false);
      });
  }, [adopt]);

  useEffect(() => {
    conflictBaseline.current = null;
    if (!sessionLoading && isAdmin) load();
    return () => {
      refreshRequest.current += 1;
    };
  }, [sessionLoading, isAdmin, load]);

  // A stale revision means another admin saved first: never overwrite their
  // change — surface the conflict and reload the authoritative state.
  const handleMutationError = useCallback((err: unknown, before: SocialAdminState) => {
    if (err instanceof ApiException && err.code === 'SOCIAL_SETTINGS_CONFLICT') {
      // Keep the baseline until a refresh succeeds so Retry can still merge edits.
      conflictBaseline.current = before;
      setConflict(true);
      load();
      return;
    }
    setActionError(err);
  }, [load]);

  const saveFlags = async ({ webEnabled, videoUploadsEnabled, shortVideosVisible }: Extract<PendingAction, { kind: 'flags' }>) => {
    if (!state) return;
    setFlagsBusy(true);
    setActionError(null);
    try {
      updateSettings(await api<SocialAdminState>('/api/v1/admin/social/settings/flags', {
        method: 'PATCH',
        body: {
          expectedRevision: state.revision, webEnabled, videoUploadsEnabled,
          ...(shortVideosVisible !== undefined && { shortVideosVisible }),
        },
      }));
      setConflict(false);
      toast.show(t('social.flags.saved'));
    } catch (err) {
      handleMutationError(err, state);
    } finally {
      setFlagsBusy(false);
      setPendingBusy(false);
      setPending(null);
    }
  };

  const saveDraft = async () => {
    if (!state || draftBusy || settingsBusy) return;
    setDraftBusy(true);
    setActionError(null);
    const sentDraft = { ...draftForm };
    try {
      const next = await api<SocialAdminState>('/api/v1/admin/social/settings/announcement/draft', {
        method: 'PUT',
        body: { expectedRevision: state.revision, ...sentDraft },
      });
      setState(next);
      const nextDraft = next.draft ?? EMPTY_DRAFT;
      setDraftForm((latest) => ({
        titleVi: latest.titleVi === sentDraft.titleVi ? nextDraft.titleVi : latest.titleVi,
        bodyVi: latest.bodyVi === sentDraft.bodyVi ? nextDraft.bodyVi : latest.bodyVi,
        titleEn: latest.titleEn === sentDraft.titleEn ? nextDraft.titleEn : latest.titleEn,
        bodyEn: latest.bodyEn === sentDraft.bodyEn ? nextDraft.bodyEn : latest.bodyEn,
      }));
      setConflict(false);
      toast.show(t('social.cms.draftSaved'));
    } catch (err) {
      handleMutationError(err, state);
    } finally {
      setDraftBusy(false);
    }
  };

  const runPending = async () => {
    if (!state || !pending) return;
    setPendingBusy(true);
    setActionError(null);
    const body = { expectedRevision: state.revision };
    try {
      if (pending.kind === 'flags') {
        await saveFlags(pending);
        return;
      }
      setState(await api<SocialAdminState>(
        `/api/v1/admin/social/settings/announcement/${pending.kind}`,
        { method: 'POST', body },
      ));
      setConflict(false);
      toast.show(t(pending.kind === 'publish' ? 'social.cms.published' : 'social.cms.unpublished'));
    } catch (err) {
      handleMutationError(err, state);
    } finally {
      setPendingBusy(false);
      setPending(null);
    }
  };

  if (sessionLoading) return <Loading />;
  if (!isAdmin) {
    return (
      <div className="empty" role="status">
        <div className="state-icon" aria-hidden="true">!</div>
        <p className="state-title">{t('social.adminOnly.title')}</p>
        <p className="state-hint">{t('social.adminOnly.hint')}</p>
      </div>
    );
  }
  if (loadError !== null && !state) return <ErrorBlock onRetry={load} error={loadError} />;
  if (!state) return <Loading />;

  const settingsBusy = refreshing || flagsBusy || draftBusy || pendingBusy;
  const supportsClipVisibility = state.shortVideosVisible !== undefined;
  const flagsDirty = webEnabled !== state.webEnabled || videoEnabled !== state.videoUploadsEnabled
    || (supportsClipVisibility && shortVideosVisible !== state.shortVideosVisible);
  const draftValid = Boolean(
    draftForm.titleVi.trim() && draftForm.bodyVi.trim()
    && draftForm.titleEn.trim() && draftForm.bodyEn.trim()
    && draftForm.titleVi.trim().length <= TITLE_MAX && draftForm.titleEn.trim().length <= TITLE_MAX
    && draftForm.bodyVi.trim().length <= BODY_MAX && draftForm.bodyEn.trim().length <= BODY_MAX,
  );
  const previewTitle = previewLang === 'vi' ? draftForm.titleVi : draftForm.titleEn;
  const previewBody = previewLang === 'vi' ? draftForm.bodyVi : draftForm.bodyEn;
  const savedDraft = state.draft ?? EMPTY_DRAFT;
  const draftDirty = (
    draftForm.titleVi.trim() !== savedDraft.titleVi.trim()
    || draftForm.bodyVi.trim() !== savedDraft.bodyVi.trim()
    || draftForm.titleEn.trim() !== savedDraft.titleEn.trim()
    || draftForm.bodyEn.trim() !== savedDraft.bodyEn.trim()
  );

  return (
    <>
      <div className="social-stack" aria-busy={refreshing}>
        <div style={{ display: 'flex', justifyContent: 'flex-end' }}>
          <button
            type="button"
            className="btn ghost sm"
            onClick={load}
            disabled={settingsBusy}
          >
            {t('common.refresh')}
          </button>
        </div>
        {loadError !== null && (
          <div className="social-banner is-error" role="alert">
            <span>{formatError(loadError)}</span>{' '}
            <button type="button" className="btn ghost sm" onClick={load} disabled={settingsBusy}>
              {t('common.retry')}
            </button>
          </div>
        )}
        {conflict && !refreshing && (
          <div className="social-banner is-warn" role="alert">
            {t('social.conflict')}
          </div>
        )}
        {actionError != null && (
          <div className="social-banner is-error" role="alert">
            {formatError(actionError)}
          </div>
        )}

        <section className="card" aria-labelledby="social-flags-title">
          <h2 id="social-flags-title">{t('social.flags.title')}</h2>
          <p className="page-blurb">{t('social.flags.blurb')}</p>
          <label className="check-row">
            <input
              type="checkbox"
              checked={webEnabled}
              disabled={settingsBusy}
              onChange={(e) => setWebEnabled(e.target.checked)}
            />
            <span>
              {t('social.flags.web')}
              <Chip tone={state.webEnabled ? 'success' : undefined}>
                {state.webEnabled ? t('common.on') : t('common.off')}
              </Chip>
            </span>
          </label>
          <label className="check-row">
            <input
              type="checkbox"
              checked={videoEnabled}
              disabled={settingsBusy}
              onChange={(e) => setVideoEnabled(e.target.checked)}
            />
            <span>
              {t('social.flags.video')}
              <Chip tone={state.videoUploadsEnabled ? 'success' : undefined}>
                {state.videoUploadsEnabled ? t('common.on') : t('common.off')}
              </Chip>
            </span>
          </label>
          {supportsClipVisibility && (
            <label className="check-row">
              <input
                type="checkbox"
                checked={shortVideosVisible}
                disabled={settingsBusy}
                aria-label={t('social.flags.clips')}
                aria-describedby="social-clips-visibility-hint"
                onChange={(e) => setShortVideosVisible(e.target.checked)}
              />
              <span>
                {t('social.flags.clips')}
                <Chip tone={state.shortVideosVisible ? 'success' : 'high'}>
                  {state.shortVideosVisible ? t('common.on') : t('social.flags.clipsPaused')}
                </Chip>
                <span className="state-hint social-flag-hint" id="social-clips-visibility-hint">{t('social.flags.clipsHint')}</span>
              </span>
            </label>
          )}
          <button
            className="btn primary"
            disabled={!flagsDirty || settingsBusy}
            onClick={() => setPending({
              kind: 'flags', webEnabled, videoUploadsEnabled: videoEnabled,
              shortVideosVisible: supportsClipVisibility ? shortVideosVisible : undefined,
            })}
          >
            {t('social.flags.save')}
          </button>
        </section>

        <section className="card" aria-labelledby="social-cms-title">
          <h2 id="social-cms-title">{t('social.cms.title')}</h2>
          <p className="page-blurb">{t('social.cms.blurb')}</p>

          {state.published ? (
            <div className="social-live">
              <h3>{t('social.cms.liveNow')}</h3>
              {state.publishedAt && (
                <div className="muted meta-copy" style={{ marginBottom: 4 }}>
                  {fmtTime(state.publishedAt)}
                </div>
              )}
              <p className="state-hint">
                {previewLang === 'vi' ? state.published.titleVi : state.published.titleEn}
                {' — '}
                {previewLang === 'vi' ? state.published.bodyVi : state.published.bodyEn}
              </p>
              <button
                className="btn ghost"
                disabled={settingsBusy}
                onClick={() => setPending({ kind: 'unpublish' })}
              >
                {t('social.cms.unpublish')}
              </button>
            </div>
          ) : (
            <p className="state-hint">{t('social.cms.nothingLive')}</p>
          )}

          <div className="social-draft-grid">
            {(['Vi', 'En'] as const).map((suffix) => {
              const titleValue = draftForm[`title${suffix}`] as string;
              const bodyValue = draftForm[`body${suffix}`] as string;
              const titleTooLong = titleValue.trim().length > TITLE_MAX;
              const bodyTooLong = bodyValue.trim().length > BODY_MAX;
              const titleErrorId = `social-title-${suffix}-error`;
              const bodyErrorId = `social-body-${suffix}-error`;
              return (
                <fieldset key={suffix} className="social-draft-lang">
                  <legend>{suffix === 'Vi' ? 'Tiếng Việt' : 'English'}</legend>
                  <label className="field">
                    <span>
                      {t('social.cms.fieldTitle')} — {titleValue.trim().length}/{TITLE_MAX}
                    </span>
                    <input
                      className="input"
                      maxLength={TITLE_MAX + 20}
                      value={titleValue}
                      disabled={settingsBusy}
                      required
                      aria-invalid={titleTooLong || undefined}
                      aria-describedby={titleTooLong ? titleErrorId : undefined}
                      onChange={(e) => setDraftForm((prev) => ({ ...prev, [`title${suffix}`]: e.target.value }))}
                    />
                    {titleTooLong && (
                      <span id={titleErrorId} className="form-error" role="alert">
                        {t('social.cms.tooLong', { max: TITLE_MAX })}
                      </span>
                    )}
                  </label>
                  <label className="field">
                    <span>
                      {t('social.cms.fieldBody')} — {bodyValue.trim().length}/{BODY_MAX}
                    </span>
                    <textarea
                      className="input"
                      rows={3}
                      maxLength={BODY_MAX + 50}
                      value={bodyValue}
                      disabled={settingsBusy}
                      required
                      aria-invalid={bodyTooLong || undefined}
                      aria-describedby={bodyTooLong ? bodyErrorId : undefined}
                      onChange={(e) => setDraftForm((prev) => ({ ...prev, [`body${suffix}`]: e.target.value }))}
                    />
                    {bodyTooLong && (
                      <span id={bodyErrorId} className="form-error" role="alert">
                        {t('social.cms.tooLong', { max: BODY_MAX })}
                      </span>
                    )}
                  </label>
                </fieldset>
              );
            })}
          </div>

          <div className="social-preview">
            <div className="social-preview-head">
              <h3>{t('social.cms.preview')}</h3>
              <select
                className="select"
                aria-label={t('social.cms.previewLang')}
                value={previewLang}
                onChange={(e) => updateUrl({ preview: e.target.value })}
              >
                <option value="vi">VI</option>
                <option value="en">EN</option>
              </select>
            </div>
            <div className="social-preview-card">
              <strong>{previewTitle.trim() || '—'}</strong>
              <p>{previewBody.trim() || '—'}</p>
            </div>
          </div>

          {!draftValid && (
            <p className="state-hint">{t('social.cms.requiredHint')}</p>
          )}
          {draftDirty && (
            <p className="state-hint">{t('social.cms.unsavedHint')}</p>
          )}
          <div className="social-cms-actions">
            <button
              className="btn ghost"
              disabled={!draftValid || !draftDirty || settingsBusy}
              onClick={() => void saveDraft()}
            >
              {t('social.cms.saveDraft')}
            </button>
            <button
              className="btn primary"
              disabled={!state.draft || settingsBusy || draftDirty}
              onClick={() => setPending({ kind: 'publish' })}
            >
              {t('social.cms.publish')}
            </button>
          </div>
        </section>
      </div>

      {pending && (
        <ConfirmDialog
          title={
            pending.kind === 'flags'
              ? t('social.confirm.flags')
              : pending.kind === 'publish'
                ? t('social.confirm.publish')
                : t('social.confirm.unpublish')
          }
          confirmDanger={pending.kind === 'unpublish' || (pending.kind === 'flags'
            && state.shortVideosVisible === true && pending.shortVideosVisible === false)}
          busy={settingsBusy}
          onConfirm={() => void runPending()}
          onCancel={() => setPending(null)}
        >
          {pending.kind === 'flags' && (
            <p>
              {t('social.flags.web')}: {pending.webEnabled ? t('common.on') : t('common.off')}
              {' · '}
              {t('social.flags.video')}: {pending.videoUploadsEnabled ? t('common.on') : t('common.off')}
              {pending.shortVideosVisible !== undefined && (
                <>{' · '}{t('social.flags.clips')}: {pending.shortVideosVisible ? t('common.on') : t('social.flags.clipsPaused')}</>
              )}
            </p>
          )}
          {pending.kind === 'publish' && draftDirty && (
            <p className="muted meta-copy">{t('social.cms.unsavedHint')}</p>
          )}
        </ConfirmDialog>
      )}
      <Toast message={toast.message} />
    </>
  );
}
