import { useCallback, useEffect, useId, useLayoutEffect, useRef, useState, type ReactNode, type RefObject } from 'react';
import { createPortal } from 'react-dom';
import { ApiException } from '../api';
import { useI18n } from '../i18n';
import { timeLocale } from '../lib/locale';

export function Loading() {
  const { t } = useI18n();
  return <div className="loading" role="status">{t('common.loading')}</div>;
}

export function Empty({
  title,
  hint,
  onClearFilters,
}: {
  title?: string;
  hint?: string;
  onClearFilters?: () => void;
}) {
  const { t } = useI18n();
  return (
    <div className="empty">
      <div className="state-icon" aria-hidden="true">◌</div>
      <p className="state-title">{title ?? t('common.empty')}</p>
      <p className="state-hint">{hint ?? t('common.empty.hint')}</p>
      {onClearFilters && (
        <button className="btn ghost" onClick={onClearFilters}>
          {t('common.filters.clear')}
        </button>
      )}
    </div>
  );
}

// Queue pages block requests while From/To is inverted or impossible. Show a
// recoverable state instead of leaving the page on its loading spinner.
export function DateRangeBlocked({ onClear }: { onClear: () => void }) {
  const { t } = useI18n();
  return (
    <div className="empty">
      <div className="state-icon" aria-hidden="true">!</div>
      <p className="state-title">{t('common.dateRange.title')}</p>
      <p className="state-hint">{t('common.dateRange.hint')}</p>
      <button type="button" className="btn ghost" onClick={onClear}>
        {t('common.dateRange.clear')}
      </button>
    </div>
  );
}

// Convert API errors into localized guidance without printing a raw code,
// HTTP status, or server message in an operator's workflow.
export function useApiErrorMessage(surface: 'operation' | 'login' = 'operation') {
  const { lang, t } = useI18n();
  return useCallback(
    (error: unknown) => {
      if (error instanceof TypeError) return t('common.error.network');
      if (!(error instanceof ApiException)) return t('common.error.hint');
      if (error.code === 'TIMEOUT') return t('common.error.timeout');
      if (error.status === 0) return t('common.error.network');
      if (error.status === 429) {
        if (error.retryAfterSeconds === undefined) {
          return t(surface === 'login' ? 'login.error.rateLimited' : 'common.error.rateLimited');
        }
        const wait = new Intl.NumberFormat(lang === 'vi' ? 'vi-VN' : 'en-US', {
          style: 'unit', unit: 'second', unitDisplay: 'long',
        }).format(error.retryAfterSeconds);
        return t(surface === 'login' ? 'login.error.rateLimitedWait' : 'common.error.rateLimitedWait', { wait });
      }
      if (surface === 'login') {
        if (error.code === 'ACCOUNT_SUSPENDED') return t('login.error.suspended');
        if (error.status === 403) return t('login.error.staff');
        if (error.code === 'INVALID_CREDENTIALS'
          || (error.status === 401 && error.code === 'UNKNOWN')) return t('login.error.invalid');
        if (error.status === 401) return t('login.notice.sessionExpired');
        if (error.status === 400) return t('common.error.badRequest');
        return t('login.error.server');
      }
      if (error.code === 'REPORT_ASSIGNMENT_CONFLICT') return t('feed.assignment.conflict');
      if (error.code === 'REPORT_RESOLUTION_CONFLICT') return t('reports.error.resolutionConflict');
      if (error.code === 'ADMIN_OPS_SETTINGS_CONFLICT') return t('ops.error.conflict');
      if (error.code === 'E2EE_SETTINGS_CONFLICT') return t('e2ee.conflict');
      if (error.code === 'LAST_ADMIN') return t('users.error.lastAdmin');
      if (error.code === 'STEP_UP_CANCELLED') return t('stepUp.cancelled');
      if (error.code === 'STEP_UP_REQUIRED' || error.status === 428) return t('stepUp.required');
      if (error.code === 'WRONG_PASSWORD') return t('stepUp.error.wrongPassword');
      if (error.code === 'MFA_CODE_INVALID') return t('mfa.codeInvalid');
      if (error.code === 'MFA_NOT_ENROLLED') return t('mfa.notEnrolled');
      if (error.code === 'MFA_ALREADY_ENABLED') return t('mfa.alreadyEnabled');
      if (error.code === 'MALFORMED_RESPONSE') return t('common.error.malformed');
      if (error.status === 400 || error.status === 422) return t('common.error.badRequest');
      if (error.status === 401) return t('common.error.unauthorized');
      if (error.status === 403) return t('common.error.forbidden');
      if (error.status === 404) return t('common.error.notFound');
      if (error.status === 409) return t('common.error.conflict');
      if (error.status >= 500) return t('common.error.server');
      return t('common.error.hint');
    },
    [lang, surface, t],
  );
}

export function ErrorBlock({
  onRetry,
  hint,
  error,
  retrying = false,
}: {
  onRetry?: () => void;
  hint?: string;
  error?: unknown;
  retrying?: boolean;
}) {
  const { t } = useI18n();
  const formatError = useApiErrorMessage();
  return (
    <div className="error-block" role="alert" aria-busy={retrying || undefined}>
      <div className="state-icon" aria-hidden="true">!</div>
      <p className="state-title">{t('common.error')}</p>
      <p className="state-hint">
        {error ? formatError(error) : (hint ?? t('common.error.hint'))}
      </p>
      {onRetry && (
        <button className="btn ghost" onClick={onRetry} disabled={retrying}>
          {t('common.retry')}
        </button>
      )}
    </div>
  );
}

export function Chip({
  tone,
  children,
  label,
  title,
}: {
  tone?: string;
  children: ReactNode;
  label?: string;
  title?: string;
}) {
  return (
    <span
      className={`chip${tone ? ` ${tone}` : ''}`}
      title={title ?? label}
      // aria-label is only valid with a role; role="img" makes the label the
      // accessible name instead of the bare chip text (e.g. "+9").
      {...(label ? { role: 'img', 'aria-label': label } : {})}
    >
      {children}
    </span>
  );
}

// Layers register here on mount so Escape, Tab focus trap, body scroll lock,
// and background inertness are owned centrally by only the topmost layer.
// Stacked unmounts in the same commit never restore a stale `inert: true` state.
type ModalLayerEntry = { element: HTMLElement; close: () => void; focus: () => void };
const modalStack: ModalLayerEntry[] = [];
const originalInertRecords = new Map<HTMLElement, { hadInert: boolean; prevAria: string | null }>();
let originalBodyOverflow: string | null = null;

function restoreAllModalBackground() {
  for (const [node, record] of originalInertRecords) {
    node.inert = record.hadInert;
    if (record.hadInert) node.setAttribute('inert', '');
    else node.removeAttribute('inert');
    if (record.prevAria === null) node.removeAttribute('aria-hidden');
    else node.setAttribute('aria-hidden', record.prevAria);
  }
  originalInertRecords.clear();
  if (originalBodyOverflow !== null) {
    document.body.style.overflow = originalBodyOverflow;
    originalBodyOverflow = null;
  }
}

function syncModalBackground() {
  if (modalStack.length === 0) {
    restoreAllModalBackground();
    return;
  }
  if (originalBodyOverflow === null) {
    originalBodyOverflow = document.body.style.overflow;
  }
  document.body.style.overflow = 'hidden';

  const top = modalStack[modalStack.length - 1].element;
  const keepInert = new Set<HTMLElement>();
  let node: HTMLElement | null = top;
  while (node && node !== document.body) {
    const parent: HTMLElement | null = node.parentElement;
    if (!parent) break;
    for (const sibling of Array.from(parent.children)) {
      if (sibling === node || !(sibling instanceof HTMLElement)) continue;
      const tag = sibling.tagName;
      if (['SCRIPT', 'STYLE', 'LINK', 'META', 'TEMPLATE', 'NOSCRIPT'].includes(tag)) continue;
      if (
        sibling.classList.contains('drawer-backdrop')
        || sibling.classList.contains('toast-region')
        || sibling.classList.contains('toast')
      ) continue;
      keepInert.add(sibling);
    }
    node = parent;
  }

  for (const [el, record] of Array.from(originalInertRecords.entries())) {
    if (!keepInert.has(el)) {
      el.inert = record.hadInert;
      if (record.hadInert) el.setAttribute('inert', '');
      else el.removeAttribute('inert');
      if (record.prevAria === null) el.removeAttribute('aria-hidden');
      else el.setAttribute('aria-hidden', record.prevAria);
      originalInertRecords.delete(el);
    }
  }

  for (const sibling of keepInert) {
    if (!originalInertRecords.has(sibling)) {
      originalInertRecords.set(sibling, {
        hadInert: sibling.inert === true || sibling.hasAttribute('inert'),
        prevAria: sibling.getAttribute('aria-hidden'),
      });
    }
    sibling.inert = true;
    sibling.setAttribute('inert', '');
    sibling.setAttribute('aria-hidden', 'true');
  }
}

const FOCUSABLE =
  'a[href],button:not([disabled]),textarea:not([disabled]),input:not([disabled]),select:not([disabled]),[tabindex]:not([tabindex="-1"]):not([disabled])';

function isVisible(element: HTMLElement): boolean {
  return element.offsetParent !== null || element.getClientRects().length > 0;
}

export function useModalLayer(
  close: () => void,
  ref: RefObject<HTMLElement | null>,
  initialFocus?: RefObject<HTMLElement | null>,
) {
  // Callers pass inline closures, so `close` changes identity every render — keep
  // it in a ref and register once per open-cycle, or a re-render would re-push
  // the layer on top of a dialog stacked above it.
  const closeRef = useRef(close);
  closeRef.current = close;
  useLayoutEffect(() => {
    const layerElement = ref.current;
    if (!layerElement) return;
    const opener = document.activeElement;
    const layer: ModalLayerEntry = {
      element: layerElement,
      close: () => closeRef.current(),
      focus: () => layerElement.focus({ preventScroll: true }),
    };
    modalStack.push(layer);
    const isTop = () => modalStack[modalStack.length - 1] === layer;
    const onKey = (e: KeyboardEvent) => {
      if (!isTop()) return;
      if (e.key === 'Escape') {
        e.stopPropagation();
        layer.close();
        return;
      }
      if (e.key !== 'Tab') return;
      const el = ref.current;
      if (!el) return;
      const items = Array.from(el.querySelectorAll<HTMLElement>(FOCUSABLE)).filter(isVisible);
      if (items.length === 0) {
        e.preventDefault();
        el.focus();
        return;
      }
      const first = items[0];
      const last = items[items.length - 1];
      if (!el.contains(document.activeElement)) {
        e.preventDefault();
        (e.shiftKey ? last : first).focus();
      } else if (e.shiftKey && (document.activeElement === first || document.activeElement === el)) {
        e.preventDefault();
        last.focus();
      } else if (!e.shiftKey && document.activeElement === last) {
        e.preventDefault();
        first.focus();
      }
    };
    document.addEventListener('keydown', onKey, true);
    syncModalBackground();

    const target = initialFocus?.current;
    if (target && !target.matches(':disabled')) target.focus();
    else layerElement.focus();

    return () => {
      document.removeEventListener('keydown', onKey, true);
      const wasTop = isTop();
      const i = modalStack.indexOf(layer);
      if (i !== -1) modalStack.splice(i, 1);
      syncModalBackground();
      const active = document.activeElement;
      if (wasTop && (active === document.body || layerElement.contains(active))) {
        if (opener instanceof HTMLElement && opener.isConnected) {
          opener.focus({ preventScroll: true });
        } else {
          modalStack[modalStack.length - 1]?.focus();
        }
      }
    };
  }, [ref, initialFocus]);
}

export function Drawer({
  title,
  sub,
  onClose,
  children,
}: {
  title: string;
  sub?: string;
  onClose: () => void;
  children: ReactNode;
}) {
  const { t } = useI18n();
  const ref = useRef<HTMLDivElement>(null);
  useModalLayer(onClose, ref);
  return createPortal(
    <>
      <div className="drawer-backdrop" onClick={onClose} />
      <div
        className="drawer"
        role="dialog"
        aria-modal="true"
        aria-label={title}
        tabIndex={-1}
        ref={ref}
      >
        <div className="drawer-head">
          <h2>{title}</h2>
          <button
            className="btn ghost sm drawer-close"
            onClick={onClose}
            aria-label={t('common.close')}
          >
            ✕
          </button>
        </div>
        {sub && <div className="sub">{sub}</div>}
        {children}
      </div>
    </>,
    document.body,
  );
}

export function ConfirmDialog({
  title,
  requireReason = false,
  allowReason = false,
  reasonHint,
  onConfirm,
  onCancel,
  confirmDanger,
  maxReasonLength,
  busy,
  confirmDisabled,
  children,
}: {
  title: string;
  requireReason?: boolean;
  // Renders the reason textarea without making it mandatory (for reversible
  // actions whose audit reason is useful but optional).
  allowReason?: boolean;
  /** Explains where the reason is stored or who can see it (e.g. audit-only). */
  reasonHint?: string;
  maxReasonLength?: number;
  onConfirm: (reason: string) => void;
  onCancel: () => void;
  confirmDanger?: boolean;
  busy?: boolean;
  confirmDisabled?: boolean;
  children?: ReactNode;
}) {
  const { t } = useI18n();
  const reasonRef = useRef<HTMLTextAreaElement>(null);
  const dialogRef = useRef<HTMLDivElement>(null);
  const [reasonError, setReasonError] = useState(false);
  // A dialog can switch its requirement while open (e.g. bulk resolve status):
  // once a reason is optional again, drop the stale validation message.
  useEffect(() => {
    if (!requireReason) setReasonError(false);
  }, [requireReason]);
  const busyRef = useRef(busy);
  busyRef.current = busy;
  const submit = () => {
    if (busyRef.current || confirmDisabled) return;
    const reason = reasonRef.current?.value.trim() ?? '';
    if (requireReason && !reason) {
      setReasonError(true);
      reasonRef.current?.focus();
      return;
    }
    onConfirm(reason);
  };
  const titleId = useId();
  const descId = useId();
  const reasonId = useId();
  const reasonErrorId = useId();
  const reasonHintId = useId();
  const reasonDescribedBy = reasonHint || reasonError
    ? [reasonHint ? reasonHintId : null, reasonError ? reasonErrorId : null].filter(Boolean).join(' ')
    : undefined;
  useModalLayer(
    () => {
      if (!busyRef.current) onCancel();
    },
    dialogRef,
    reasonRef,
  );
  return createPortal(
    <div className="dialog-backdrop">
      <div
        className="dialog"
        role="alertdialog"
        aria-modal="true"
        aria-labelledby={titleId}
        aria-describedby={children ? descId : undefined}
        aria-busy={busy || undefined}
        tabIndex={-1}
        ref={dialogRef}
      >
        <h2 id={titleId}>{title}</h2>
        {children && <div id={descId}>{children}</div>}
        {(requireReason || allowReason) && (
          <div className="field">
            <label htmlFor={reasonId}>
              {t('common.reason')}{requireReason ? ' *' : ''}
            </label>
            <textarea
              id={reasonId}
              className="textarea"
              rows={2}
              ref={reasonRef}
              maxLength={maxReasonLength}
              required={requireReason}
              disabled={busy}
              aria-invalid={reasonError || undefined}
              aria-describedby={reasonDescribedBy}
              onInput={() => reasonError && setReasonError(false)}
            />
            {reasonHint && (
              <span className="muted meta-copy" id={reasonHintId}>{reasonHint}</span>
            )}
            {reasonError && (
              <div className="form-error" id={reasonErrorId} role="alert">
                {t('common.reason.required')}
              </div>
            )}
          </div>
        )}
        <div className="dialog-actions">
          <button className="btn ghost" onClick={onCancel} disabled={busy}>
            {t('common.cancel')}
          </button>
          <button
            className={`btn ${confirmDanger ? 'danger' : 'primary'}`}
            onClick={submit}
            disabled={busy || confirmDisabled}
          >
            {t('common.confirm')}
          </button>
        </div>
      </div>
    </div>,
    document.body,
  );
}

// Small reusable mutation acknowledgement: visible, transient, and polite for
// screen readers without taking focus away from the operator's current task.
export function useToast(durationMs = 4_000) {
  const [message, setMessage] = useState<string | null>(null);
  const timerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const show = useCallback(
    (next: string) => {
      if (timerRef.current) clearTimeout(timerRef.current);
      setMessage(next);
      timerRef.current = setTimeout(() => setMessage(null), durationMs);
    },
    [durationMs],
  );
  useEffect(
    () => () => {
      if (timerRef.current) clearTimeout(timerRef.current);
    },
    [],
  );
  return { message, show };
}

export function Toast({ message }: { message: string | null }) {
  // Keep the live region mounted even while idle: screen readers reliably
  // announce text inserted into an existing role=status region, unlike a
  // region created already containing its first message.
  const node = (
    <div className="toast-region" role="status" aria-live="polite" aria-atomic="true">
      {message ? <div className="toast">{message}</div> : null}
    </div>
  );
  return typeof document !== 'undefined' && document.body ? createPortal(node, document.body) : node;
}

// Standard live-queue header used by polling pages: an explicit refresh
// affordance, last-success clock, and a stale marker that never discards the
// last good data underneath it.
export function RefreshControl({
  updatedAt,
  onRefresh,
  refreshing = false,
  stale = false,
}: {
  updatedAt: Date | null;
  onRefresh: () => void;
  refreshing?: boolean;
  stale?: boolean;
}) {
  const { t } = useI18n();
  return (
    <div className="page-head">
      <div className="page-head-meta">
        {updatedAt && <span>{t('common.updatedAt', { time: fmtClock(updatedAt) })}</span>}
        {stale && <span role="alert"><Chip tone="high">{t('common.stale')}</Chip></span>}
      </div>
      <button className="btn ghost sm" onClick={onRefresh} disabled={refreshing}>
        {t('common.refresh')}
      </button>
    </div>
  );
}

// Page-level select-all checkbox whose mixed state is reflected natively via
// the indeterminate DOM property (screen readers announce "mixed").
export function SelectAllCheckbox({
  checked,
  indeterminate,
  onChange,
  label,
  disabled,
}: {
  checked: boolean;
  indeterminate: boolean;
  onChange: () => void;
  label: string;
  disabled?: boolean;
}) {
  const ref = useRef<HTMLInputElement>(null);
  useEffect(() => {
    if (ref.current) ref.current.indeterminate = indeterminate;
  }, [indeterminate]);
  return (
    <label className="check-hit">
      <input
        ref={ref}
        type="checkbox"
        className="checkbox"
        aria-label={label}
        checked={checked}
        disabled={disabled}
        onChange={onChange}
      />
      <span>{label}</span>
    </label>
  );
}

export function Pager({
  page,
  totalPages,
  onPage,
}: {
  page: number;
  totalPages: number;
  onPage: (page: number) => void;
}) {
  const { t } = useI18n();
  if (totalPages <= 1) return null;
  return (
    <nav className="pager" aria-label={t('common.pagination')}>
      <button
        className="btn ghost sm"
        disabled={page <= 0}
        onClick={() => onPage(page - 1)}
      >
        {t('common.page.prev')}
      </button>
      <span>
        {page + 1} / {totalPages}
      </span>
      <button
        className="btn ghost sm"
        disabled={page >= totalPages - 1}
        onClick={() => onPage(page + 1)}
      >
        {t('common.page.next')}
      </button>
    </nav>
  );
}

const dateFormatCache = new Map<string, Intl.DateTimeFormat>();
const numberFormatCache = new Map<string, Intl.NumberFormat>();

function dateFormat(locale: string, options: Intl.DateTimeFormatOptions): Intl.DateTimeFormat {
  const key = `${locale}|${JSON.stringify(options)}`;
  let formatter = dateFormatCache.get(key);
  if (!formatter) {
    formatter = new Intl.DateTimeFormat(locale, options);
    dateFormatCache.set(key, formatter);
  }
  return formatter;
}

function numberFormat(locale: string, options?: Intl.NumberFormatOptions): Intl.NumberFormat {
  const key = `${locale}|${JSON.stringify(options ?? {})}`;
  let formatter = numberFormatCache.get(key);
  if (!formatter) {
    formatter = new Intl.NumberFormat(locale, options);
    numberFormatCache.set(key, formatter);
  }
  return formatter;
}

// Locale-aware grouping for KPI numbers (1,234 / 1.234 depending on lang).
export function fmtNum(value: number): string {
  return numberFormat(timeLocale()).format(value);
}

export function fmtTime(iso: string | null | undefined): string {
  if (!iso) return '-';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return String(iso);
  // Moderation actions are audited across year and timezone boundaries; the
  // short old stamp ("Nov 17, 08:00") was ambiguous in both dimensions.
  return dateFormat(timeLocale(), {
    year: 'numeric',
    month: 'short',
    day: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    timeZoneName: 'short',
  }).format(d);
}

// Same instant as fmtTime, but the clock and zone stay glued with no-break
// spaces ("02:15:00 PM GMT+7", or "14:15:00 GMT+7" in vi) so narrow table
// columns wrap after the date instead of stranding the zone on its own line.
export function fmtTimeGrouped(iso: string | null | undefined): string {
  const text = fmtTime(iso);
  // vi-VN orders the clock first: "14:15:00 GMT+7 25 thg 12, 2026".
  const timeFirst = /^(\d{1,2}:\d{2}:\d{2}\s+\S+)\s+(.+)$/.exec(text);
  if (timeFirst) return `${timeFirst[1].replace(/ /g, '\u00a0')} ${timeFirst[2]}`;
  // en-US puts the date first: "Dec 25, 2026, 02:15:00 PM GMT+7".
  const dateFirst = /^(.*?,\s*)(\d{1,2}:\d{2}:\d{2}\s+.+)$/.exec(text);
  if (dateFirst) return `${dateFirst[1]}${dateFirst[2].replace(/ /g, '\u00a0')}`;
  return text;
}

// Clock-only formatter on the app-synced display locale, so stamps never
// mix browser-locale output with table times in the same screen.
export function fmtClock(d: Date): string {
  return dateFormat(timeLocale(), {
    hour: '2-digit',
    minute: '2-digit',
  }).format(d);
}

// Truncate a serialized JSON string at a token boundary (never mid-token)
// and append an ellipsis; callers expose the full value via `title`.
export function truncateJson(value: string, max = 80): string {
  if (value.length <= max) return value;
  const head = value.slice(0, max);
  const cut = Math.max(head.lastIndexOf(','), head.lastIndexOf('{'), head.lastIndexOf('['));
  const base = cut > 8 ? head.slice(0, cut) : head;
  return `${base} …`;
}

export function fmtBytes(bytes: number): string {
  if (bytes < 1024) return `${fmtNum(bytes)} B`;
  const units = ['KB', 'MB', 'GB', 'TB'];
  let v = bytes;
  let i = -1;
  do {
    v /= 1024;
    i++;
  } while (v >= 1024 && i < units.length - 1);
  const formatted = numberFormat(timeLocale(), {
    minimumFractionDigits: 1,
    maximumFractionDigits: 1,
  }).format(v);
  return `${formatted} ${units[i]}`;
}
