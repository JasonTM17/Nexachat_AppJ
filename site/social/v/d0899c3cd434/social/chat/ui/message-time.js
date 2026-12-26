import { safeTimestampMs } from '../domain/messages.js';

const PAUSE_MS = 15 * 60 * 1000;

function validTime(message) {
  const ms = safeTimestampMs(message?.createdAt);
  return Math.abs(ms) <= 8.64e15 ? ms : 0;
}

// Seed from the last valid message when appending. A malformed event should
// neither create an extra separator nor hide a real pause or date change.
const formatterCache = new Map();
function cachedFormatter(locale, options) {
  const key = `${locale}|${JSON.stringify(options)}`;
  let formatter = formatterCache.get(key);
  if (!formatter) {
    formatter = new Intl.DateTimeFormat(locale, options);
    formatterCache.set(key, formatter);
  }
  return formatter;
}

export function messageTimeline(lang, messages, offset, el) {
  const locale = lang === 'vi' ? 'vi-VN' : 'en-US';
  const dates = cachedFormatter(locale, { dateStyle: 'medium' });
  const times = cachedFormatter(locale, { timeStyle: 'short' });
  const today = dates.format(Date.now());
  let previous = 0;
  for (let i = offset - 1; i >= 0 && !previous; i--) previous = validTime(messages[i]);

  return (message) => {
    const ms = validTime(message);
    if (!ms) return {};
    const day = dates.format(ms);
    const clock = times.format(ms);
    const newDay = !previous || day !== dates.format(previous);
    const label = day + ' · ' + clock;
    const iso = new Date(ms).toISOString();
    let marker;
    if (newDay || ms - previous >= PAUSE_MS) {
      marker = el('time', newDay ? 'chat-time-marker chat-day' : 'chat-time-marker',
        newDay && day !== today ? label : clock);
      marker.dateTime = iso;
      marker.title = label;
    }
    const adjacent = previous > 0 && ms >= previous && ms - previous < 5 * 60_000;
    previous = ms;
    return { marker, iso, clock, label, adjacent };
  };
}

// Keep the disclosure local to the thread. Never replace messages on a tap.
export function createMessageTimeDisclosure({ doc, el }) {
  let current = null;

  function close() {
    current?.hide();
    current = null;
  }

  function bind(bubble, meta, stamp) {
    if (!stamp.iso) return;
    const time = el('time', 'chat-msg-time', stamp.clock);
    time.dateTime = stamp.iso;
    time.hidden = true;
    meta.append(time);
    bubble.title = stamp.label;
    const interactive = bubble.querySelector('a, button, input, video, audio, [tabindex]');
    function show(visible) {
      time.hidden = !visible;
      if (!interactive) bubble.setAttribute('aria-expanded', String(visible));
    }
    function toggle() {
      const open = time.hidden;
      close();
      if (open) {
        current = { hide: () => show(false) };
        show(true);
      }
    }
    if (!interactive) {
      bubble.setAttribute('role', 'button');
      bubble.setAttribute('aria-expanded', 'false');
      bubble.setAttribute('aria-description', stamp.label);
      bubble.tabIndex = 0;
      bubble.addEventListener('keydown', (event) => {
        if (event.repeat) return;
        if (event.key === 'Enter' || event.key === ' ') {
          event.preventDefault();
          toggle();
        } else if (event.key === 'Escape') close();
      });
    }
    bubble.addEventListener('click', (event) => {
      if (event.target?.closest?.('button, a, input, video, audio') || doc.getSelection?.()?.toString()) return;
      toggle();
    });
    return time;
  }

  return { bind, close };
}
