import { useEffect, useId, useRef, useState, type ReactNode } from 'react';
import { api } from '../api';
import { ALERT_CATEGORY_KEYS, useI18n, type StringKey } from '../i18n';
import {
  expectRecord,
  expectRecords,
  isRecord,
  malformedResponse,
} from '../lib/shape';
import { Chip, Empty, ErrorBlock, Loading, fmtClock, fmtTime } from './ui';

type ActivityKind = 'POST' | 'COMMENT' | 'MESSAGE' | 'FRIEND_REQUEST' | 'REPORT' | 'SAFETY_SIGNAL';
type KindFilter = 'ALL' | ActivityKind;

type ActivityItem = {
  id: string;
  kind: ActivityKind;
  createdAt: string;
  state: string;
  text: string | null;
  meta: Record<string, unknown>;
};

type ActivityPage = { items: ActivityItem[]; page: number; size: number; total: number };

const PURPOSES = ['FRAUD', 'IMPERSONATION', 'HARASSMENT', 'SECURITY'] as const;
const KINDS: KindFilter[] = [
  'ALL',
  'POST',
  'COMMENT',
  'MESSAGE',
  'FRIEND_REQUEST',
  'REPORT',
  'SAFETY_SIGNAL',
];
const PAGE_SIZE = 25;
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

const KIND_KEYS: Record<KindFilter, StringKey> = {
  ALL: 'activity.kind.ALL',
  POST: 'activity.kind.POST',
  COMMENT: 'activity.kind.COMMENT',
  MESSAGE: 'activity.kind.MESSAGE',
  FRIEND_REQUEST: 'activity.kind.FRIEND_REQUEST',
  REPORT: 'activity.kind.REPORT',
  SAFETY_SIGNAL: 'activity.kind.SAFETY_SIGNAL',
};

const KIND_ICONS: Partial<Record<string, string>> = {
  POST: 'P',
  COMMENT: 'C',
  MESSAGE: 'M',
  FRIEND_REQUEST: 'F',
  REPORT: '!',
  SAFETY_SIGNAL: '⚠',
};

const STATE_KEYS: Partial<Record<string, StringKey>> = {
  VISIBLE: 'activity.state.VISIBLE',
  HIDDEN: 'activity.state.HIDDEN',
  DELETED: 'activity.state.DELETED',
  AVAILABLE: 'activity.state.AVAILABLE',
  ENCRYPTED: 'activity.state.ENCRYPTED',
  PROTECTED: 'activity.state.PROTECTED',
  EXPIRED: 'activity.state.EXPIRED',
  REMOVED: 'activity.state.REMOVED',
  PENDING: 'activity.state.PENDING',
  ACCEPTED: 'activity.state.ACCEPTED',
  CLOSED: 'activity.state.CLOSED',
  ACTIVE: 'activity.state.ACTIVE',
  STALE: 'activity.state.STALE',
  OPEN: 'activity.state.OPEN',
  REVIEWED: 'activity.state.REVIEWED',
  ACKNOWLEDGED: 'activity.state.ACKNOWLEDGED',
  RESOLVED: 'activity.state.RESOLVED',
  DISMISSED: 'activity.state.DISMISSED',
};

const DIRECTION_KEYS: Partial<Record<string, StringKey>> = {
  SENT: 'activity.direction.SENT',
  RECEIVED: 'activity.direction.RECEIVED',
  FILED: 'activity.direction.FILED',
  AGAINST: 'activity.direction.AGAINST',
};

const CONVERSATION_KEYS: Partial<Record<string, StringKey>> = {
  DIRECT: 'activity.conversation.DIRECT',
  GROUP: 'activity.conversation.GROUP',
};

const SOURCE_KEYS: Partial<Record<string, StringKey>> = {
  POST: 'activity.source.POST',
  COMMENT: 'activity.source.COMMENT',
  MESSAGE: 'activity.source.MESSAGE',
};

const RAW_ID_KEYS = [
  'postId',
  'commentId',
  'messageId',
  'conversationId',
  'peerId',
  'reportId',
  'reference',
  'sourceId',
  'targetId',
] as const;

type Translate = (key: StringKey) => string;

function str(value: unknown): string | undefined {
  return typeof value === 'string' && value.trim() ? value : undefined;
}

function num(value: unknown): number | undefined {
  return typeof value === 'number' && Number.isFinite(value) ? value : undefined;
}

function bool(value: unknown): boolean | undefined {
  return typeof value === 'boolean' ? value : undefined;
}

function seqValue(value: unknown): string | undefined {
  if (typeof value === 'number' && Number.isFinite(value)) return String(value);
  return str(value);
}

function truncate(value: string, max = 48): string {
  const chars = Array.from(value);
  return chars.length > max ? `${chars.slice(0, max - 1).join('')}…` : value;
}

function labelFromKeys(
  map: Partial<Record<string, StringKey>>,
  raw: string,
  t: Translate,
): string {
  const key = map[raw];
  return key ? t(key) : raw;
}

function stateLabel(state: string, t: Translate): string {
  if (!state) return '—';
  return labelFromKeys(STATE_KEYS, state, t);
}

function stateTone(kind: ActivityKind, state: string): string | undefined {
  switch (state) {
    case 'ENCRYPTED':
      return 'status-encrypted';
    case 'HIDDEN':
    case 'DELETED':
    case 'REMOVED':
    case 'EXPIRED':
    case 'STALE':
    case 'CLOSED':
    case 'DISMISSED':
    case 'PROTECTED':
      return 'low';
    case 'ACTIVE':
      return kind === 'SAFETY_SIGNAL' ? 'high' : 'medium';
    case 'OPEN':
    case 'PENDING':
    case 'REVIEWED':
    case 'ACKNOWLEDGED':
      return 'medium';
    case 'VISIBLE':
    case 'AVAILABLE':
    case 'ACCEPTED':
    case 'RESOLVED':
      return 'success';
    default:
      return undefined;
  }
}

function normalizeItem(raw: Record<string, unknown>): ActivityItem {
  const { id, kind, createdAt } = raw;
  if (typeof id !== 'string' || typeof kind !== 'string' || typeof createdAt !== 'string') {
    throw malformedResponse('user activity');
  }
  return {
    id,
    kind: kind as ActivityKind,
    createdAt,
    state: typeof raw.state === 'string' ? raw.state : '',
    text: typeof raw.text === 'string' ? raw.text : null,
    meta: isRecord(raw.meta) ? raw.meta : {},
  };
}

function normalizeActivityPage(value: unknown): ActivityPage {
  const data = expectRecord<Record<string, unknown>>(value, 'user activity');
  const rows = expectRecords<Record<string, unknown>>(data.items, 'user activity');
  const items = rows.map(normalizeItem);
  const size =
    typeof data.size === 'number' && Number.isSafeInteger(data.size) && data.size > 0
      ? data.size
      : PAGE_SIZE;
  const page =
    typeof data.page === 'number' && Number.isSafeInteger(data.page) && data.page >= 0
      ? data.page
      : 0;
  const total =
    typeof data.total === 'number' && Number.isSafeInteger(data.total) && data.total >= 0
      ? data.total
      : items.length;
  return { items, page, size, total };
}

function MetaRow({
  label,
  value,
}: {
  label: string;
  value: ReactNode;
}) {
  return (
    <div className="activity-meta-row">
      <dt>{label}</dt>
      <dd>{value}</dd>
    </div>
  );
}

function LongValue({ text, max = 80 }: { text: string; max?: number }) {
  const shown = truncate(text, max);
  return <span title={shown === text ? undefined : text}>{shown}</span>;
}

function IdValue({ value }: { value: string }) {
  const shown = truncate(value, 36);
  return (
    <span className="mono" title={shown === value ? undefined : value}>
      {shown}
    </span>
  );
}

function categoryLabel(category: string, t: Translate): string {
  const key = ALERT_CATEGORY_KEYS[category];
  return key ? t(key) : category;
}

function ActivityCard({ item }: { item: ActivityItem }) {
  const { t } = useI18n();
  const meta = item.meta;
  const kind = item.kind;
  const rows: ReactNode[] = [];
  let snippet: string | null = null;
  let referenceOnly = false;

  if (kind === 'POST') {
    snippet = str(item.text) ?? null;
    const audience = str(meta.audience);
    if (audience) {
      rows.push(
        <MetaRow
          key="audience"
          label={t('activity.meta.audience')}
          value={<LongValue text={audience} max={60} />}
        />,
      );
    }
    const comments = num(meta.commentCount);
    if (comments !== undefined) {
      rows.push(
        <MetaRow key="comments" label={t('activity.meta.comments')} value={String(comments)} />,
      );
    }
    const hasImage = bool(meta.hasImage);
    if (hasImage !== undefined) {
      rows.push(
        <MetaRow
          key="image"
          label={t('activity.meta.image')}
          value={t(hasImage ? 'activity.meta.yes' : 'activity.meta.no')}
        />,
      );
    }
  } else if (kind === 'COMMENT') {
    snippet = str(item.text) ?? null;
    const postId = str(meta.postId);
    if (postId) {
      rows.push(
        <MetaRow key="post" label={t('activity.meta.post')} value={<IdValue value={postId} />} />,
      );
    }
  } else if (kind === 'MESSAGE') {
    // Message bodies are never requested or rendered; only metadata is shown.
    const conversationType = str(meta.conversationType);
    if (conversationType) {
      rows.push(
        <MetaRow
          key="conversationType"
          label={t('activity.meta.conversationType')}
          value={labelFromKeys(CONVERSATION_KEYS, conversationType, t)}
        />,
      );
    }
    const conversationId = str(meta.conversationId);
    if (conversationId) {
      rows.push(
        <MetaRow
          key="chat"
          label={t('activity.meta.chat')}
          value={<IdValue value={conversationId} />}
        />,
      );
    }
    const messageType = str(meta.type);
    if (messageType) {
      rows.push(
        <MetaRow
          key="type"
          label={t('activity.meta.type')}
          value={<LongValue text={messageType} max={40} />}
        />,
      );
    }
    const seq = seqValue(meta.seq);
    if (seq !== undefined) {
      rows.push(<MetaRow key="seq" label={t('activity.meta.seq')} value={`#${seq}`} />);
    }
    const editedAt = str(meta.editedAt);
    if (editedAt) {
      rows.push(
        <MetaRow
          key="edited"
          label={t('activity.meta.edited')}
          value={<time dateTime={editedAt}>{fmtTime(editedAt)}</time>}
        />,
      );
    }
  } else if (kind === 'FRIEND_REQUEST') {
    const peerName = str(meta.peerName);
    const peerId = str(meta.peerId);
    if (peerName || peerId) {
      rows.push(
        <MetaRow
          key="peer"
          label={t('activity.meta.peer')}
          value={
            peerName ? (
              <LongValue text={peerName} max={60} />
            ) : peerId ? (
              <IdValue value={peerId} />
            ) : (
              '—'
            )
          }
        />,
      );
    }
    const direction = str(meta.direction);
    if (direction) {
      rows.push(
        <MetaRow
          key="direction"
          label={t('activity.meta.direction')}
          value={labelFromKeys(DIRECTION_KEYS, direction, t)}
        />,
      );
    }
  } else if (kind === 'REPORT') {
    snippet = str(item.text) ?? null;
    const targetType = str(meta.targetType);
    if (targetType) {
      rows.push(
        <MetaRow
          key="targetType"
          label={t('activity.meta.targetType')}
          value={<LongValue text={targetType} max={40} />}
        />,
      );
    }
    const targetId = str(meta.targetId);
    if (targetId) {
      rows.push(
        <MetaRow
          key="target"
          label={t('activity.meta.target')}
          value={<IdValue value={targetId} />}
        />,
      );
    }
    const reason = str(meta.reason);
    if (reason) {
      rows.push(
        <MetaRow
          key="reason"
          label={t('activity.meta.reason')}
          value={<LongValue text={reason} max={80} />}
        />,
      );
    }
    const direction = str(meta.direction);
    if (direction) {
      rows.push(
        <MetaRow
          key="direction"
          label={t('activity.meta.direction')}
          value={labelFromKeys(DIRECTION_KEYS, direction, t)}
        />,
      );
    }
  } else if (kind === 'SAFETY_SIGNAL') {
    const category = str(meta.category);
    if (category) {
      rows.push(
        <MetaRow
          key="category"
          label={t('activity.meta.category')}
          value={categoryLabel(category, t)}
        />,
      );
    }
    const sourceType = str(meta.sourceType);
    if (sourceType) {
      rows.push(
        <MetaRow
          key="source"
          label={t('activity.meta.source')}
          value={labelFromKeys(SOURCE_KEYS, sourceType, t)}
        />,
      );
    }
    const reference = str(meta.reference);
    if (reference) {
      rows.push(
        <MetaRow
          key="reference"
          label={t('activity.meta.reference')}
          value={<code dir="ltr">{reference}</code>}
        />,
      );
    }
    // Only public feed content may show a snippet. Message signals stay
    // reference-only even if a payload mistakenly carries snippet text.
    if (sourceType === 'POST' || sourceType === 'COMMENT') {
      snippet = str(meta.snippet) ?? str(item.text) ?? null;
    } else {
      referenceOnly = true;
    }
  }

  const rawIds: { key: string; value: string }[] = [];
  for (const key of RAW_ID_KEYS) {
    const value = str(meta[key]);
    if (value) rawIds.push({ key, value });
  }

  return (
    <article className="activity-card" data-kind={kind} data-state={item.state}>
      <header className="login-event activity-head">
        <span className="activity-icon" aria-hidden="true">
          {KIND_ICONS[kind] ?? '•'}
        </span>
        <Chip>{kindLabel(kind, t)}</Chip>
        <Chip tone={stateTone(kind, item.state)}>{stateLabel(item.state, t)}</Chip>
        <time dateTime={item.createdAt} title={fmtTime(item.createdAt)}>
          {fmtTime(item.createdAt)}
        </time>
      </header>
      {snippet && (
        <p className="activity-text" dir="auto">
          {snippet}
        </p>
      )}
      {rows.length > 0 && <dl className="activity-meta">{rows}</dl>}
      {referenceOnly && (
        <p className="activity-signal-note">{t('activity.signal.referenceOnly')}</p>
      )}
      {rawIds.length > 0 && (
        <details className="activity-raw">
          <summary>{t('activity.meta.rawIds')}</summary>
          <dl className="activity-ids">
            {rawIds.map(({ key, value }) => (
              <div key={key}>
                <dt>{key}</dt>
                <dd>
                  <code dir="ltr">{value}</code>
                </dd>
              </div>
            ))}
          </dl>
        </details>
      )}
    </article>
  );
}

function kindLabel(kind: string, t: Translate): string {
  const key = KIND_KEYS[kind as KindFilter];
  return key ? t(key) : kind;
}

function Timeline({ userId, purpose }: { userId: string; purpose: string }) {
  const { t } = useI18n();
  const focusAnchor = useRef<HTMLDivElement>(null);
  const [kind, setKind] = useState<KindFilter>('ALL');
  const [page, setPage] = useState(0);
  const [reload, setReload] = useState(0);
  const [data, setData] = useState<ActivityPage | null>(null);
  const [busy, setBusy] = useState(true);
  const [error, setError] = useState<unknown>(null);
  const [updated, setUpdated] = useState('');

  function keepFocusOnReload() {
    // The pager unmounts while Loading replaces the list; move focus to a
    // stable anchor first so keyboard users are not dropped onto document.body.
    focusAnchor.current?.focus({ preventScroll: true });
  }

  useEffect(() => {
    const controller = new AbortController();
    setBusy(true);
    setError(null);
    setData(null);
    const q = new URLSearchParams({
      purpose,
      kind,
      page: String(page),
      size: String(PAGE_SIZE),
    });
    api<unknown>(
      `/api/v1/admin/users/${encodeURIComponent(userId)}/activity?${q.toString()}`,
      { signal: controller.signal },
    )
      .then((res) => normalizeActivityPage(res))
      .then((res) => {
        if (controller.signal.aborted) return;
        // A shrinking result set can leave the requested page past the end;
        // step back to the last page that still exists instead of showing an
        // empty page with a contradictory pager.
        const totalPages = Math.max(1, Math.ceil(res.total / res.size));
        if (page > totalPages - 1) {
          setPage(totalPages - 1);
          return;
        }
        setData(res);
        setUpdated(new Date().toISOString());
        setBusy(false);
      })
      .catch((err: unknown) => {
        if (controller.signal.aborted) return;
        setError(err);
        setBusy(false);
      });
    return () => controller.abort();
  }, [userId, purpose, kind, page, reload]);

  function pickKind(next: KindFilter) {
    if (next === kind) return;
    keepFocusOnReload();
    setData(null);
    setBusy(true);
    setError(null);
    setKind(next);
    setPage(0);
  }

  function goPage(next: number) {
    if (next < 0 || next === page) return;
    keepFocusOnReload();
    setData(null);
    setBusy(true);
    setError(null);
    setPage(next);
  }

  function refresh() {
    if (busy) return;
    keepFocusOnReload();
    setData(null);
    setBusy(true);
    setError(null);
    setReload((value) => value + 1);
  }

  const totalPages = data ? Math.max(1, Math.ceil(data.total / data.size)) : 1;

  return (
    <div className="activity-timeline" aria-busy={busy || undefined}>
      <div
        ref={focusAnchor}
        className="sr-only"
        tabIndex={-1}
        aria-label={t('activity.title')}
      />
      <div className="monitor-toolbar activity-toolbar">
        <button type="button" className="btn ghost sm" onClick={refresh} disabled={busy}>
          {t('common.refresh')}
        </button>
        {updated && !error && (
          <time dateTime={updated}>
            {t('common.updatedAt', { time: fmtClock(new Date(updated)) })}
          </time>
        )}
      </div>
      <div className="activity-kinds" role="group" aria-label={t('activity.kind')}>
        {KINDS.map((key) => (
          <button
            key={key}
            type="button"
            className="btn ghost sm activity-kind"
            aria-pressed={kind === key}
            onClick={() => pickKind(key)}
          >
            {t(KIND_KEYS[key])}
          </button>
        ))}
      </div>
      {error !== null ? (
        <ErrorBlock error={error} onRetry={refresh} retrying={busy} />
      ) : !data ? (
        <Loading />
      ) : data.items.length === 0 ? (
        <Empty title={t(kind === 'ALL' ? 'activity.empty' : 'activity.emptyFiltered')} />
      ) : (
        <div className="activity-list" aria-live="polite">
          {data.items.map((item) => (
            <ActivityCard key={item.id} item={item} />
          ))}
        </div>
      )}
      {data && totalPages > 1 && (
        <nav className="pager" aria-label={t('common.pagination')}>
          <button
            type="button"
            className="btn ghost sm"
            disabled={page <= 0}
            onClick={() => goPage(page - 1)}
          >
            {t('common.page.prev')}
          </button>
          <span>{t('history.page', { n: page + 1 })}</span>
          <button
            type="button"
            className="btn ghost sm"
            disabled={page >= totalPages - 1}
            onClick={() => goPage(page + 1)}
          >
            {t('common.page.next')}
          </button>
        </nav>
      )}
    </div>
  );
}

export default function UserActivityHistory({
  userId,
  initialUserId,
}: {
  userId?: string;
  initialUserId?: string;
}) {
  const { t } = useI18n();
  const baseId = useId();
  const inputId = `${baseId}-user`;
  const hintId = `${baseId}-hint`;
  const inputErrorId = `${baseId}-input-error`;
  const purposeId = `${baseId}-purpose`;
  const purposeErrorId = `${baseId}-purpose-error`;

  const fixedId = userId && userId.trim() ? userId.trim() : null;
  const [purpose, setPurpose] = useState('');
  const [activeUserId, setActiveUserId] = useState<string | null>(null);
  const [input, setInput] = useState(initialUserId ?? '');
  const [target, setTarget] = useState<string | null>(
    fixedId ?? (initialUserId && UUID_RE.test(initialUserId.trim()) ? initialUserId.trim() : null),
  );
  const [inputError, setInputError] = useState(false);
  const [purposeError, setPurposeError] = useState(false);
  const previousUser = useRef(fixedId);
  const effectiveUser = fixedId ?? target;
  // Active is bound to the exact account that was started: a userId prop
  // switch makes it false during that very render, so the next account's
  // history is never fetched before the reset effect runs.
  const active = activeUserId !== null && activeUserId === effectiveUser;

  // Switching the inspected account (or closing/reopening for another user)
  // must stop the timeline so its request aborts and no rows cross accounts.
  useEffect(() => {
    if (previousUser.current === fixedId) return;
    previousUser.current = fixedId;
    setActiveUserId(null);
    setTarget(fixedId);
    setInputError(false);
    setPurposeError(false);
  }, [fixedId]);

  function changeInput(value: string) {
    setInput(value);
    setInputError(false);
    setPurposeError(false);
    setActiveUserId(null);
    setTarget(null);
  }

  function showUser() {
    const id = input.trim();
    if (!UUID_RE.test(id)) {
      setInputError(true);
      setActiveUserId(null);
      return;
    }
    setInputError(false);
    setTarget(id);
    if (!purpose) {
      setPurposeError(true);
      setActiveUserId(null);
      return;
    }
    setPurposeError(false);
    setActiveUserId(id);
  }

  function toggle() {
    if (active) {
      setActiveUserId(null);
      return;
    }
    if (!purpose) {
      setPurposeError(true);
      return;
    }
    if (!effectiveUser) {
      setInputError(true);
      return;
    }
    setPurposeError(false);
    setInputError(false);
    setActiveUserId(effectiveUser);
  }

  const timelineUserId = effectiveUser;

  return (
    <section className="activity-history">
      <h3>{t('activity.title')}</h3>
      <p className="muted">{t('activity.notice')}</p>
      {!fixedId && (
        <div className="activity-user-row">
          <label htmlFor={inputId}>{t('activity.userId')}</label>
          <div className="activity-user-controls">
            <input
              id={inputId}
              className="input mono"
              type="text"
              value={input}
              maxLength={64}
              autoComplete="off"
              spellCheck={false}
              placeholder={t('activity.userId')}
              aria-invalid={inputError || undefined}
              aria-describedby={inputError ? `${inputErrorId} ${hintId}` : hintId}
              onChange={(e) => changeInput(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === 'Enter') {
                  e.preventDefault();
                  showUser();
                }
              }}
            />
            <button type="button" className="btn primary sm" onClick={showUser}>
              {t('activity.show')}
            </button>
          </div>
          {inputError && (
            <span className="form-error activity-error" id={inputErrorId} role="alert">
              {t('activity.userIdInvalid')}
            </span>
          )}
          <span className="activity-hint" id={hintId}>
            {t('activity.userIdHint')}
          </span>
        </div>
      )}
      <div className="login-filters activity-filters">
        <label htmlFor={purposeId}>{t('activity.purpose')}</label>
        <select
          id={purposeId}
          className="select"
          value={purpose}
          disabled={active}
          aria-invalid={purposeError || undefined}
          aria-describedby={purposeError ? purposeErrorId : undefined}
          onChange={(e) => {
            setPurpose(e.target.value);
            setPurposeError(false);
          }}
        >
          <option value="">{t('activity.purposePlaceholder')}</option>
          {PURPOSES.map((key) => (
            <option key={key} value={key}>
              {t(`history.${key}`)}
            </option>
          ))}
        </select>
        <button
          type="button"
          className={active ? 'btn ghost sm' : 'btn primary sm'}
          disabled={!purpose || !effectiveUser}
          aria-expanded={active}
          onClick={toggle}
        >
          {t(active ? 'activity.stop' : 'activity.start')}
        </button>
      </div>
      {purposeError && !purpose && (
        <span className="form-error activity-error" id={purposeErrorId} role="alert">
          {t('activity.purposeRequired')}
        </span>
      )}
      {active && purpose && timelineUserId && (
        <Timeline
          key={`${timelineUserId}:${purpose}`}
          userId={timelineUserId}
          purpose={purpose}
        />
      )}
    </section>
  );
}
