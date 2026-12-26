// Shared timestamp formatting for feed posts, comments, Shorts and activity.
// Pure and deterministic: callers pass `now` (default Date.now()) for testability.

const MINUTE_MS = 60_000;
const HOUR_MS = 60 * MINUTE_MS;
const DAY_MS = 24 * HOUR_MS;
const MAX_DATE_MS = 8.64e15;
const RELATIVE_DAYS_LIMIT = 7;

const COPY = {
  vi: {
    justNow: 'Vừa xong',
    minutesAgo: (count) => `${count} phút trước`,
    hoursAgo: (count) => `${count} giờ trước`,
    daysAgo: (count) => `${count} ngày trước`,
    yesterdayAt: (clock) => `Hôm qua lúc ${clock}`,
  },
  en: {
    justNow: 'Just now',
    minutesAgo: (count) => `${count}m ago`,
    hoursAgo: (count) => `${count}h ago`,
    daysAgo: (count) => `${count}d ago`,
    yesterdayAt: (clock) => `Yesterday at ${clock}`,
  },
  ja: {
    justNow: 'たった今',
    minutesAgo: (count) => `${count}分前`,
    hoursAgo: (count) => `${count}時間前`,
    daysAgo: (count) => `${count}日前`,
    yesterdayAt: (clock) => `昨日 ${clock}`,
  },
  ko: {
    justNow: '방금 전',
    minutesAgo: (count) => `${count}분 전`,
    hoursAgo: (count) => `${count}시간 전`,
    daysAgo: (count) => `${count}일 전`,
    yesterdayAt: (clock) => `어제 ${clock}`,
  },
  zh: {
    justNow: '刚刚',
    minutesAgo: (count) => `${count} 分钟前`,
    hoursAgo: (count) => `${count} 小时前`,
    daysAgo: (count) => `${count} 天前`,
    yesterdayAt: (clock) => `昨天 ${clock}`,
  },
  es: {
    justNow: 'Ahora mismo',
    minutesAgo: (count) => `Hace ${count} min`,
    hoursAgo: (count) => `Hace ${count} h`,
    daysAgo: (count) => `Hace ${count} d`,
    yesterdayAt: (clock) => `Ayer a las ${clock}`,
  },
};

const LOCALE_MAP = {
  vi: 'vi-VN',
  en: 'en-US',
  ja: 'ja-JP',
  ko: 'ko-KR',
  zh: 'zh-CN',
  es: 'es-ES',
};

const formatters = new Map();

function langKey(lang) {
  const base = String(lang ?? '').trim().toLowerCase().split(/[-_]/, 1)[0];
  return COPY[base] ? base : 'vi';
}

function localeFor(lang) {
  return LOCALE_MAP[langKey(lang)] || 'vi-VN';
}

function formatter(locale, options) {
  const key = `${locale}|${JSON.stringify(options)}`;
  let value = formatters.get(key);
  if (!value) {
    value = new Intl.DateTimeFormat(locale, options);
    formatters.set(key, value);
  }
  return value;
}

function toMs(value) {
  if (typeof value === 'number') {
    return Number.isFinite(value) && Math.abs(value) <= MAX_DATE_MS ? value : null;
  }
  if (value instanceof Date) {
    const ms = value.getTime();
    return Number.isFinite(ms) && Math.abs(ms) <= MAX_DATE_MS ? ms : null;
  }
  if (typeof value === 'string') {
    const trimmed = value.trim();
    if (!trimmed) return null;
    const ms = Date.parse(trimmed);
    return Number.isFinite(ms) && Math.abs(ms) <= MAX_DATE_MS ? ms : null;
  }
  return null;
}

function startOfLocalDay(ms) {
  const date = new Date(ms);
  date.setHours(0, 0, 0, 0);
  return date.getTime();
}

// Full localized timestamp for tooltips and accessible names (medium date + short time).
export function formatAbsoluteTime(iso, lang = 'vi') {
  const ms = toMs(iso);
  if (ms === null) return '';
  const locale = localeFor(lang);
  return formatter(locale, { dateStyle: 'medium', timeStyle: 'short' }).format(ms);
}

// Friendly relative label; older items fall back to the medium localized date.
// Future or missing/invalid timestamps clamp safely: future -> "just now", invalid -> "".
export function formatRelativeTime(iso, lang = 'vi', now = Date.now()) {
  const ms = toMs(iso);
  const nowMs = typeof now === 'function' ? toMs(now()) : toMs(now);
  if (ms === null || nowMs === null) return '';
  const locale = localeFor(lang);
  const copy = COPY[langKey(lang)];
  const diff = Math.max(0, nowMs - ms);
  if (diff < MINUTE_MS) return copy.justNow;
  if (diff < HOUR_MS) return copy.minutesAgo(Math.floor(diff / MINUTE_MS));
  if (diff < DAY_MS) return copy.hoursAgo(Math.floor(diff / HOUR_MS));
  const dayDiff = Math.round((startOfLocalDay(nowMs) - startOfLocalDay(ms)) / DAY_MS);
  if (dayDiff === 1) {
    return copy.yesterdayAt(formatter(locale, { timeStyle: 'short' }).format(ms));
  }
  if (dayDiff >= 2 && dayDiff < RELATIVE_DAYS_LIMIT) return copy.daysAgo(dayDiff);
  return formatter(locale, { dateStyle: 'medium' }).format(ms);
}
