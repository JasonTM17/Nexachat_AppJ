import { useCallback, useEffect, useRef, useState } from 'react';
import {
  api,
  ApiException,
  type EmailBroadcastStatus,
  type EmailCategory,
  type ReleaseBroadcastResult,
  type SocialAdminState,
  type SocialAnnouncement,
  type TestEmailResult,
} from '../api';
import { useSession } from '../auth';
import { useI18n } from '../i18n';
import { enumParam, useUrlState } from '../lib/url-state';
import { useUnsavedChangesWarning } from '../hooks/useUnsavedChangesWarning';
import {
  Chip,
  ConfirmDialog,
  ErrorBlock,
  Loading,
  Toast,
  fmtNum,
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
  | { kind: 'unpublish' }
  | { kind: 'releaseBroadcast' };

type CategoryChoice = 'AUTO' | EmailCategory;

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
  const [sendEmailOnPublish, setSendEmailOnPublish] = useState(true);
  const [emailCategory, setEmailCategory] = useState<CategoryChoice>('AUTO');
  const [emailStatus, setEmailStatus] = useState<EmailBroadcastStatus | null>(null);
  const [emailError, setEmailError] = useState<unknown>(null);
  const [emailBusy, setEmailBusy] = useState(false);
  const [forceResend, setForceResend] = useState(false);
  // The preview language is shareable; the draft itself never goes in the URL.
  const [url, updateUrl] = useUrlState(SOCIAL_URL_PARAMS);
  const previewLang = (url.preview || lang) as 'vi' | 'en';

  const [pending, setPending] = useState<PendingAction | null>(null);
  const [pendingBusy, setPendingBusy] = useState(false);

  const refreshRequest = useRef(0);
  const emailRequest = useRef(0);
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
  const loadEmailStatus = useCallback(() => {
    const request = ++emailRequest.current;
    setEmailError(null);
    api<EmailBroadcastStatus>('/api/v1/admin/social/settings/email-broadcasts?limit=10')
      .then((next) => {
        if (request !== emailRequest.current) return;
        if (next && typeof next === 'object' && 'mailAvailable' in next) {
          setEmailStatus(next);
        }
      })
      .catch((error) => {
        if (request === emailRequest.current) setEmailError(error ?? true);
      });
  }, []);

  const load = useCallback(() => {
    const request = ++refreshRequest.current;
    // Merge against the last rendered server state too, so a manual Refresh
    // keeps unsaved draft text and switch flips instead of discarding them.
    const before = conflictBaseline.current || stateRef.current;
    setLoadError(null);
    setRefreshing(true);
    loadEmailStatus();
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
  }, [adopt, loadEmailStatus]);

  useEffect(() => {
    conflictBaseline.current = null;
    if (!sessionLoading && isAdmin) load();
    return () => {
      refreshRequest.current += 1;
      emailRequest.current += 1;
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
      // Refresh merges against this ref: keep it on the newest server
      // snapshot so a later reload compares edits against what was actually
      // saved instead of an older revision that makes untouched fields look
      // locally modified.
      stateRef.current = next;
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

  const sendTestEmail = async (useDraft: boolean) => {
    if (emailBusy || settingsBusy) return;
    setEmailBusy(true);
    setActionError(null);
    try {
      await api<TestEmailResult>('/api/v1/admin/social/settings/email-broadcasts/test', {
        method: 'POST',
        body: {
          useDraft,
          ...(emailCategory !== 'AUTO' ? { category: emailCategory } : {}),
        },
      });
      toast.show(t('social.email.testSent'));
      loadEmailStatus();
    } catch (err) {
      setActionError(err);
    } finally {
      setEmailBusy(false);
    }
  };

  const runPending = async () => {
    if (!state || !pending) return;
    setPendingBusy(true);
    setActionError(null);
    try {
      if (pending.kind === 'flags') {
        await saveFlags(pending);
        return;
      }
      if (pending.kind === 'releaseBroadcast') {
        const result = await api<ReleaseBroadcastResult>(
          '/api/v1/admin/social/settings/email-broadcasts/release',
          { method: 'POST', body: { force: forceResend } },
        );
        const version = result.versionName || String(result.versionCode);
        toast.show(
          result.accepted
            ? t('social.email.broadcastAccepted', { version })
            : t('social.email.broadcastAlready', { version }),
        );
        setForceResend(false);
        loadEmailStatus();
        return;
      }
      const body = pending.kind === 'publish'
        ? {
          expectedRevision: state.revision,
          sendEmail: sendEmailOnPublish,
          ...(emailCategory !== 'AUTO' ? { emailCategory } : {}),
        }
        : { expectedRevision: state.revision };
      const next = await api<SocialAdminState>(
        `/api/v1/admin/social/settings/announcement/${pending.kind}`,
        { method: 'POST', body },
      );
      setState(next);
      stateRef.current = next;
      setConflict(false);
      toast.show(t(pending.kind === 'publish' ? 'social.cms.published' : 'social.cms.unpublished'));
      if (pending.kind === 'publish') loadEmailStatus();
    } catch (err) {
      handleMutationError(err, state);
    } finally {
      setPendingBusy(false);
      setPending(null);
    }
  };

  const hasUnsavedSocial = state
    ? (webEnabled !== state.webEnabled
      || videoEnabled !== state.videoUploadsEnabled
      || (state.shortVideosVisible !== undefined && shortVideosVisible !== state.shortVideosVisible)
      || draftForm.titleVi.trim() !== (state.draft ?? EMPTY_DRAFT).titleVi.trim()
      || draftForm.bodyVi.trim() !== (state.draft ?? EMPTY_DRAFT).bodyVi.trim()
      || draftForm.titleEn.trim() !== (state.draft ?? EMPTY_DRAFT).titleEn.trim()
      || draftForm.bodyEn.trim() !== (state.draft ?? EMPTY_DRAFT).bodyEn.trim())
    : false;
  useUnsavedChangesWarning(hasUnsavedSocial);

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

  const settingsBusy = refreshing || flagsBusy || draftBusy || pendingBusy || emailBusy;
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
  const sourceLabel = (sourceType: string): string => {
    switch (sourceType) {
      case 'APP_RELEASE_AUTO': return t('social.email.source.APP_RELEASE_AUTO');
      case 'APP_RELEASE_ADMIN': return t('social.email.source.APP_RELEASE_ADMIN');
      case 'ANNOUNCEMENT': return t('social.email.source.ANNOUNCEMENT');
      case 'TEST_SEND': return t('social.email.source.TEST_SEND');
      default: return sourceType;
    }
  };
  const statusLabel = (status: string): string => {
    switch (status) {
      case 'IN_PROGRESS': return t('social.email.status.IN_PROGRESS');
      case 'COMPLETED': return t('social.email.status.COMPLETED');
      case 'PARTIAL': return t('social.email.status.PARTIAL');
      case 'FAILED': return t('social.email.status.FAILED');
      case 'SKIPPED': return t('social.email.status.SKIPPED');
      default: return status;
    }
  };
  const categoryLabel = (category: string): string => {
    switch (category) {
      case 'AUTO': return t('social.cms.category.AUTO');
      case 'IMPORTANT': return t('social.cms.category.IMPORTANT');
      case 'APP_UPDATE': return t('social.cms.category.APP_UPDATE');
      case 'SECURITY': return t('social.cms.category.SECURITY');
      default: return category;
    }
  };
  const broadcastAlready = Boolean(
    emailStatus?.currentAppUpdate
    && emailStatus.emailAnnouncedVersionCode >= emailStatus.currentAppUpdate.latestVersionCode,
  );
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
        {emailError !== null && (
          <div className="social-banner is-error" role="alert">
            <span>{formatError(emailError)}</span>{' '}
            <button type="button" className="btn ghost sm" onClick={loadEmailStatus} disabled={settingsBusy}>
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
          <div className="social-email-options">
            <label className="check-row">
              <input
                type="checkbox"
                checked={sendEmailOnPublish}
                disabled={settingsBusy}
                onChange={(e) => setSendEmailOnPublish(e.target.checked)}
              />
              <span>{t('social.cms.sendEmail')}</span>
            </label>
            <label className="social-email-category">
              <span>{t('social.cms.emailCategory')}</span>
              <select
                className="select"
                aria-label={t('social.cms.emailCategory')}
                value={emailCategory}
                disabled={settingsBusy || !sendEmailOnPublish}
                onChange={(e) => setEmailCategory(e.target.value as CategoryChoice)}
              >
                <option value="AUTO">{t('social.cms.category.AUTO')}</option>
                <option value="IMPORTANT">{t('social.cms.category.IMPORTANT')}</option>
                <option value="APP_UPDATE">{t('social.cms.category.APP_UPDATE')}</option>
                <option value="SECURITY">{t('social.cms.category.SECURITY')}</option>
              </select>
            </label>
          </div>
          <div className="social-cms-actions">
            <button
              className="btn ghost"
              disabled={!state.draft || settingsBusy || draftDirty || !emailStatus?.mailAvailable}
              onClick={() => void sendTestEmail(true)}
            >
              {t('social.cms.testDraft')}
            </button>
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

        {emailStatus && (
          <section className="card" aria-labelledby="social-email-title">
            <h2 id="social-email-title">{t('social.email.title')}</h2>
            <p className="page-blurb">{t('social.email.blurb')}</p>

            <div className="social-email-stats">
              <div className="social-email-stat">
                <span className="muted meta-copy">{t('social.email.provider')}</span>
                <Chip tone={emailStatus.mailAvailable ? 'success' : 'high'}>
                  {emailStatus.mailAvailable ? t('common.on') : t('common.off')}
                </Chip>
              </div>
              <div className="social-email-stat">
                <span className="muted meta-copy">{t('social.email.autoEnabled')}</span>
                <Chip tone={emailStatus.autoReleaseEmailEnabled ? 'success' : undefined}>
                  {emailStatus.autoReleaseEmailEnabled ? t('common.on') : t('common.off')}
                </Chip>
              </div>
              <div className="social-email-stat">
                <span className="muted meta-copy">{t('social.email.recipients')}</span>
                <strong>{fmtNum(emailStatus.eligibleRecipientCount)}</strong>
              </div>
              <div className="social-email-stat">
                <span className="muted meta-copy">{t('social.email.lastVersion')}</span>
                <strong>
                  {emailStatus.emailAnnouncedVersionCode > 0
                    ? `#${emailStatus.emailAnnouncedVersionCode}`
                    : t('social.email.noneYet')}
                </strong>
                {emailStatus.emailAnnouncedAt && (
                  <span className="muted meta-copy">{fmtTime(emailStatus.emailAnnouncedAt)}</span>
                )}
              </div>
            </div>

            {emailStatus.currentAppUpdate ? (
              <div className="social-live">
                <h3>
                  {t('social.email.currentRelease')}: v{emailStatus.currentAppUpdate.latestVersionName}
                  {' '}({emailStatus.currentAppUpdate.latestVersionCode})
                </h3>
                {emailStatus.currentAppUpdate.releaseNotes && (
                  <p className="state-hint">{emailStatus.currentAppUpdate.releaseNotes}</p>
                )}
                <div className="social-cms-actions" style={{ justifyContent: 'flex-start', marginTop: 12 }}>
                  <button
                    type="button"
                    className="btn ghost"
                    disabled={settingsBusy || !emailStatus.mailAvailable}
                    onClick={() => void sendTestEmail(false)}
                  >
                    {t('social.email.sendTest')}
                  </button>
                  <button
                    type="button"
                    className="btn primary"
                    disabled={settingsBusy || !emailStatus.mailAvailable}
                    onClick={() => {
                      setForceResend(false);
                      setPending({ kind: 'releaseBroadcast' });
                    }}
                  >
                    {t('social.email.broadcast')}
                  </button>
                </div>
              </div>
            ) : (
              <p className="state-hint">{t('social.email.noRelease')}</p>
            )}

            <div className="social-preview">
              <div className="social-preview-head">
                <h3>{t('social.email.historyTitle')}</h3>
              </div>
              {emailStatus.history.length === 0 ? (
                <p className="state-hint">{t('social.email.historyEmpty')}</p>
              ) : (
                <div className="table-wrap responsive-cards">
                  <table className="table">
                    <thead>
                      <tr>
                        <th scope="col">{t('social.email.colSource')}</th>
                        <th scope="col">{t('social.email.colKey')}</th>
                        <th scope="col">{t('social.email.colCategory')}</th>
                        <th scope="col">{t('social.email.colStatus')}</th>
                        <th scope="col">{t('social.email.colCounts')}</th>
                        <th scope="col">{t('social.email.colFailed')}</th>
                        <th scope="col">{t('social.email.colStarted')}</th>
                      </tr>
                    </thead>
                    <tbody>
                      {emailStatus.history.map((row) => (
                        <tr key={row.id} className="plain">
                          <td data-label={t('social.email.colSource')}>{sourceLabel(row.sourceType)}</td>
                          <td data-label={t('social.email.colKey')}><code>{row.releaseKey}</code></td>
                          <td data-label={t('social.email.colCategory')}>{categoryLabel(row.category)}</td>
                          <td data-label={t('social.email.colStatus')}>
                            <Chip
                              tone={
                                row.status === 'COMPLETED'
                                  ? 'success'
                                  : row.status === 'FAILED'
                                    ? 'high'
                                    : undefined
                              }
                            >
                              {statusLabel(row.status)}
                            </Chip>
                          </td>
                          <td data-label={t('social.email.colCounts')}>{fmtNum(row.sentCount)} / {fmtNum(row.totalCount)}</td>
                          <td data-label={t('social.email.colFailed')}>{fmtNum(row.failedCount)}</td>
                          <td data-label={t('social.email.colStarted')}>{fmtTime(row.startedAt)}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </div>
          </section>
        )}
      </div>

      {pending && (
        <ConfirmDialog
          title={
            pending.kind === 'flags'
              ? t('social.confirm.flags')
              : pending.kind === 'publish'
                ? t('social.confirm.publish')
                : pending.kind === 'releaseBroadcast'
                  ? t('social.email.confirmBroadcast')
                  : t('social.confirm.unpublish')
          }
          confirmDanger={pending.kind === 'unpublish' || (pending.kind === 'flags'
            && state.shortVideosVisible === true && pending.shortVideosVisible === false)}
          busy={settingsBusy}
          confirmDisabled={pending.kind === 'releaseBroadcast' && broadcastAlready && !forceResend}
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
          {pending.kind === 'releaseBroadcast' && emailStatus?.currentAppUpdate && (
            <div>
              <p>
                {t('social.email.confirmBroadcastHint', {
                  count: emailStatus.eligibleRecipientCount,
                })}
              </p>
              {broadcastAlready && (
                <label className="check-row" style={{ marginTop: 10 }}>
                  <input
                    type="checkbox"
                    checked={forceResend}
                    onChange={(e) => setForceResend(e.target.checked)}
                  />
                  <span>{t('social.email.forceResend')}</span>
                </label>
              )}
            </div>
          )}
        </ConfirmDialog>
      )}
      <Toast message={toast.message} />
    </>
  );
}
