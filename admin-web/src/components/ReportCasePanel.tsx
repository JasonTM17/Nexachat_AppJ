import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import {
  api,
  reportNotesPath,
  reportTimelinePath,
  type ReportFamily,
  type ReportTimeline,
} from '../api';
import { useI18n, type StringKey } from '../i18n';
import { useLatestRequest } from '../lib/async';
import { expectRecord, isRecord, malformedResponse } from '../lib/shape';
import { ErrorBlock, fmtTime, useApiErrorMessage } from './ui';

const MAX_NOTE = 2000;

const CASE_EVENT_KIND_KEYS: Record<string, StringKey> = {
  RESOLVED: 'case.event.RESOLVED',
  NOTE: 'case.event.NOTE',
};

function eventKindLabel(kind: string, t: (key: StringKey) => string): string {
  const key = CASE_EVENT_KIND_KEYS[kind];
  return key ? t(key) : kind;
}

function normalizeTimeline(value: unknown): ReportTimeline {
  const raw = expectRecord<Record<string, unknown>>(value, 'report timeline');
  const events = Array.isArray(raw.events) ? raw.events : [];
  const notes = Array.isArray(raw.notes) ? raw.notes : [];
  if (events.some((item) => !isRecord(item)) || notes.some((item) => !isRecord(item))) {
    throw malformedResponse('report timeline');
  }
  return {
    events: events.map((item) => {
      const row = item as Record<string, unknown>;
      return {
        id: typeof row.id === 'number' ? row.id : 0,
        kind: typeof row.kind === 'string' ? row.kind : '',
        actorId: typeof row.actorId === 'string' ? row.actorId : '',
        actorName: typeof row.actorName === 'string' ? row.actorName : null,
        body: typeof row.body === 'string' ? row.body : null,
        detail: isRecord(row.detail) ? row.detail : null,
        createdAt: typeof row.createdAt === 'string' ? row.createdAt : '',
      };
    }),
    notes: notes.map((item) => {
      const row = item as Record<string, unknown>;
      return {
        id: typeof row.id === 'number' ? row.id : 0,
        actorId: typeof row.actorId === 'string' ? row.actorId : '',
        actorName: typeof row.actorName === 'string' ? row.actorName : null,
        body: typeof row.body === 'string' ? row.body : '',
        createdAt: typeof row.createdAt === 'string' ? row.createdAt : '',
      };
    }),
  };
}

/**
 * Expandable case timeline for one report: workflow events plus staff notes
 * with an add-note form. No plaintext is fetched here; the server response is
 * staff-only and no-store.
 */
export function ReportCasePanel({
  family,
  reportId,
  refreshToken,
  canNote = true,
}: {
  family: ReportFamily;
  reportId: string;
  refreshToken?: number;
  /** Only ADMIN/MODERATOR may add report notes; read-only staff see notes only. */
  canNote?: boolean;
}) {
  const { t } = useI18n();
  const formatError = useApiErrorMessage();
  const [timeline, setTimeline] = useState<ReportTimeline | null>(null);
  const [loading, setLoading] = useState(false);
  const [failed, setFailed] = useState<unknown>(null);
  const [noteText, setNoteText] = useState('');
  const [noteBusy, setNoteBusy] = useState(false);
  const [noteError, setNoteError] = useState<unknown>(null);
  const latest = useLatestRequest();
  const currentKey = `${family}\0${reportId}`;
  const currentKeyRef = useRef(currentKey);
  currentKeyRef.current = currentKey;
  const noteSeqRef = useRef(0);

  const load = useCallback(() => {
    setLoading(true);
    setFailed(null);
    latest(
      api<unknown>(reportTimelinePath(family, reportId)).then(normalizeTimeline),
      (res, err) => {
        setLoading(false);
        if (res) setTimeline(res);
        else setFailed(err);
      },
    );
  }, [family, reportId, latest]);

  useEffect(() => {
    noteSeqRef.current += 1;
    setTimeline(null);
    setNoteText('');
    setNoteBusy(false);
    setNoteError(null);
  }, [family, reportId]);

  useEffect(() => {
    load();
  }, [load, refreshToken]);

  useEffect(() => () => {
    latest.cancel();
    noteSeqRef.current += 1;
  }, [latest]);

  const addNote = async (e: FormEvent) => {
    e.preventDefault();
    const body = noteText.trim();
    if (!body || noteBusy) return;
    const sentKey = `${family}\0${reportId}`;
    const sentFamily = family;
    const sentReportId = reportId;
    const seq = ++noteSeqRef.current;
    setNoteBusy(true);
    setNoteError(null);
    try {
      await api(reportNotesPath(sentFamily, sentReportId), { method: 'POST', body: { body } });
      if (currentKeyRef.current !== sentKey) return;
      setNoteText((cur) => (cur.trim() === body ? '' : cur));
      load();
    } catch (err) {
      if (currentKeyRef.current === sentKey) setNoteError(err);
    } finally {
      if (noteSeqRef.current === seq && currentKeyRef.current === sentKey) {
        setNoteBusy(false);
      }
    }
  };

  return (
    <div className="case-panel">
      <h3>{t('case.timeline')}</h3>
      {loading && !timeline && <p className="muted" role="status">{t('common.loading')}</p>}
      {failed !== null && !timeline && (
        <ErrorBlock error={failed} onRetry={load} retrying={loading} />
      )}
      {timeline && (
        <>
          {timeline.events.length === 0 ? (
            <p className="muted meta-copy">{t('case.events.empty')}</p>
          ) : (
            <ol className="case-events">
              {timeline.events.map((event) => (
                <li key={`event-${event.id}`} className="note">
                  <div className="case-entry-head">
                    <strong>{t('case.event.kind')}: {eventKindLabel(event.kind, t)}</strong>
                    <span className="muted meta-copy">
                      {event.actorName || event.actorId} · {fmtTime(event.createdAt)}
                    </span>
                  </div>
                  {event.body && <div className="case-body">{event.body}</div>}
                </li>
              ))}
            </ol>
          )}
          {failed !== null && (
            <div className="form-error" role="alert">{formatError(failed)}</div>
          )}
          <h4>{t('case.notes')}</h4>
          {timeline.notes.length === 0 ? (
            <p className="muted meta-copy">{t('case.notes.empty')}</p>
          ) : (
            <ul className="case-notes">
              {timeline.notes.map((note) => (
                <li key={`note-${note.id}`} className="note">
                  <div className="case-body">{note.body}</div>
                  <div className="meta">
                    {note.actorName || note.actorId} · {fmtTime(note.createdAt)}
                  </div>
                </li>
              ))}
            </ul>
          )}
        </>
      )}
      {canNote && (
        <form className="case-note-form" onSubmit={(e) => void addNote(e)}>
          <label className="field">
            <span>{t('case.note.label')}</span>
            <textarea
              className="textarea"
              rows={2}
              maxLength={MAX_NOTE}
              value={noteText}
              disabled={noteBusy}
              onChange={(e) => {
                setNoteText(e.target.value);
                if (noteError !== null) setNoteError(null);
              }}
            />
          </label>
          {noteError !== null && (
            <div className="form-error" role="alert">{formatError(noteError)}</div>
          )}
          <button
            type="submit"
            className="btn ghost sm"
            disabled={noteBusy || !noteText.trim()}
            aria-busy={noteBusy || undefined}
          >
            {t('case.note.add')}
          </button>
        </form>
      )}
    </div>
  );
}
