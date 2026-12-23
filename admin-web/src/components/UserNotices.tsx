import { useCallback, useEffect, useState } from 'react';
import { api, type AdminNotice, type Page } from '../api';
import { useI18n, type StringKey } from '../i18n';
import { useLatestRequest } from '../lib/async';
import { expectPage } from '../lib/shape';
import { Chip, ErrorBlock, Loading, Pager, fmtTime } from './ui';

const PAGE_SIZE = 10;
const CATEGORY_KEYS: Partial<Record<string, StringKey>> = {
  ACCOUNT: 'notices.category.ACCOUNT',
  MESSAGE: 'notices.category.MESSAGE',
  LEGACY: 'notices.category.LEGACY',
};

export default function UserNotices({
  userId,
  refreshToken = 0,
}: {
  userId: string;
  /** Bump after a mutation so the list reloads without remounting. */
  refreshToken?: number;
}) {
  const { t, lang } = useI18n();
  const latest = useLatestRequest();
  const [page, setPage] = useState(0);
  const [loadedPage, setLoadedPage] = useState(0);
  const [data, setData] = useState<Page<AdminNotice> | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<unknown>(null);

  const load = useCallback((nextPage: number) => {
    setLoading(true);
    setError(null);
    latest(
      api<unknown>(
        `/api/v1/admin/users/${encodeURIComponent(userId)}/notices?page=${nextPage}&size=${PAGE_SIZE}&lang=${encodeURIComponent(lang)}`,
      ).then((res) => expectPage<AdminNotice>(res, 'user notices')),
      (res, err) => {
        setLoading(false);
        if (res) {
          setData(res);
          setLoadedPage(res.page);
          const totalPages = Math.max(1, Math.ceil(res.total / PAGE_SIZE));
          if (res.page > totalPages - 1) setPage(totalPages - 1);
        } else {
          setError(err);
        }
      },
    );
  }, [latest, userId, lang]);

  useEffect(() => {
    load(page);
  }, [load, page, refreshToken]);

  const totalPages = data ? Math.max(1, Math.ceil(data.total / PAGE_SIZE)) : 1;

  return (
    <section className="user-notices" aria-busy={loading || undefined}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8 }}>
        <h3>{t('notices.title')}</h3>
        <button
          type="button"
          className="btn ghost sm"
          onClick={() => load(page)}
          disabled={loading}
        >
          {t('common.refresh')}
        </button>
      </div>
      <p className="muted meta-copy" style={{ marginTop: 4 }}>{t('notices.notice')}</p>
      {error !== null && (!data || data.page !== page) ? (
        <ErrorBlock error={error} onRetry={() => load(page)} retrying={loading} />
      ) : !data ? (
        <Loading />
      ) : (
        <>
          {error !== null && (
            <div className="form-error" role="alert">
              <span>{t('common.error')}</span>{' '}
              <button type="button" className="btn ghost sm" onClick={() => load(page)}>
                {t('common.retry')}
              </button>
            </div>
          )}
          {data.items.length === 0 ? (
            <p className="muted meta-copy">{t('notices.empty')}</p>
          ) : (
            <>
              <div style={{ display: 'grid', gap: 10 }}>
                {data.items.map((notice) => {
                  const categoryKey = notice.category ? CATEGORY_KEYS[notice.category] : undefined;
                  return (
                    <article key={notice.id} className="card" style={{ padding: 12 }}>
                      <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap', alignItems: 'center' }}>
                        <Chip tone={notice.readAt ? 'low' : 'high'}>
                          {t(notice.readAt ? 'notices.read' : 'notices.unread')}
                        </Chip>
                        {categoryKey && <Chip>{t(categoryKey)}</Chip>}
                        {notice.custom && <Chip tone="medium">{t('notices.custom')}</Chip>}
                        <time dateTime={notice.createdAt}>{fmtTime(notice.createdAt)}</time>
                      </div>
                      <p className="snippet" style={{ marginTop: 8, overflowWrap: 'anywhere' }}>
                        {notice.body}
                      </p>
                      {notice.createdByName && (
                        <div className="muted micro-copy">
                          {t('notices.by', { name: notice.createdByName })}
                        </div>
                      )}
                      {notice.readAt && (
                        <div className="muted micro-copy">
                          {t('notices.readAt', { time: fmtTime(notice.readAt) })}
                        </div>
                      )}
                    </article>
                  );
                })}
              </div>
              <Pager page={loadedPage} totalPages={totalPages} onPage={setPage} />
            </>
          )}
        </>
      )}
    </section>
  );
}
