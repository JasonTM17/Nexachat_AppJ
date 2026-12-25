import { useEffect, useId, useRef, useState, type KeyboardEvent } from 'react';
import { createPortal } from 'react-dom';
import { useLocation, useNavigate } from 'react-router-dom';
import { useI18n, type StringKey } from '../i18n';
import { useSession } from '../auth';
import { ADMIN_NAV, ROUTE_BLURBS, type NavItem } from '../lib/navigation';
import { UUID_RE } from '../lib/url-state';
import { NavIcon, type NavIconName } from './NavIcon';
import { useModalLayer } from './ui';

interface PaletteEntry {
  id: string;
  to: string;
  label: string;
  hint: string;
  icon: NavIconName;
}

type Translate = (key: StringKey, vars?: Record<string, string | number>) => string;

function navEntries(t: Translate, isAdmin: boolean, rawQuery: string): PaletteEntry[] {
  const query = rawQuery.trim().toLowerCase();
  const visible: NavItem[] = ADMIN_NAV.filter((item) => !item.adminOnly || isAdmin);
  return visible
    .filter((item) => {
      if (!query) return true;
      const label = t(item.key).toLowerCase();
      const blurbKey = ROUTE_BLURBS[item.to];
      const blurb = blurbKey ? t(blurbKey).toLowerCase() : '';
      const path = item.to.slice(1).toLowerCase();
      return label.includes(query) || path.includes(query) || blurb.includes(query);
    })
    .map((item) => {
      const blurbKey = ROUTE_BLURBS[item.to];
      return {
        id: `nav:${item.to}`,
        to: item.to,
        label: t(item.key),
        hint: blurbKey ? t(blurbKey) : item.to,
        icon: item.icon,
      };
    });
}

function idEntries(t: Translate, isAdmin: boolean, rawQuery: string): PaletteEntry[] {
  const query = rawQuery.trim();
  if (!query) return [];
  const prefixed = /^(user|bot|alert|report|feed|feedreport|feed-report):\s*(.*)$/i.exec(query);
  if (prefixed) {
    const kind = prefixed[1].toLowerCase();
    const candidate = prefixed[2].trim();
    if (!UUID_RE.test(candidate)) return [];
    const id = candidate.toLowerCase();
    if (kind === 'user') {
      return [{
        id: `user:${id}`,
        to: `/users?user=${id}`,
        label: t('palette.openUser', { id }),
        hint: t('nav.users'),
        icon: 'users',
      }];
    }
    if (kind === 'bot') {
      if (!isAdmin) return [];
      return [{
        id: `bot:${id}`,
        to: `/bots?bot=${id}`,
        label: t('palette.openBot', { id }),
        hint: t('nav.bots'),
        icon: 'bots',
      }];
    }
    if (kind === 'alert') {
      return [{
        id: `alert:${id}`,
        to: `/alerts?alert=${id}`,
        label: t('palette.openAlert', { id }),
        hint: t('nav.alerts'),
        icon: 'alerts',
      }];
    }
    if (kind === 'report') {
      return [{
        id: `report:${id}`,
        to: `/reports?report=${id}`,
        label: t('palette.openSafetyReport', { id }),
        hint: t('nav.reports'),
        icon: 'reports',
      }];
    }
    return [{
      id: `feed:${id}`,
      to: `/feed?report=${id}`,
      label: t('palette.openFeedReport', { id }),
      hint: t('nav.feed'),
      icon: 'feed',
    }];
  }
  if (!UUID_RE.test(query)) return [];
  const id = query.toLowerCase();
  // A bare UUID is ambiguous: offer every supported destination so the
  // operator chooses with arrows/Enter instead of guessing the entity type.
  return [
    {
      id: `user:${id}`,
      to: `/users?user=${id}`,
      label: t('palette.openUser', { id }),
      hint: t('nav.users'),
      icon: 'users',
    },
    ...(isAdmin
      ? [{
          id: `bot:${id}`,
          to: `/bots?bot=${id}`,
          label: t('palette.openBot', { id }),
          hint: t('nav.bots'),
          icon: 'bots' as NavIconName,
        }]
      : []),
    {
      id: `alert:${id}`,
      to: `/alerts?alert=${id}`,
      label: t('palette.openAlert', { id }),
      hint: t('nav.alerts'),
      icon: 'alerts',
    },
    {
      id: `feed:${id}`,
      to: `/feed?report=${id}`,
      label: t('palette.openFeedReport', { id }),
      hint: t('nav.feed'),
      icon: 'feed',
    },
    {
      id: `report:${id}`,
      to: `/reports?report=${id}`,
      label: t('palette.openSafetyReport', { id }),
      hint: t('nav.reports'),
      icon: 'reports',
    },
  ];
}

/**
 * Global command palette: searches every admin page/section and jumps directly
 * to a user, alert, feed report, or safety report by UUID (bare or prefixed).
 * Built on the shared modal layer for focus trap, Escape, backdrop inertness,
 * and focus restoration.
 */
export function CommandPalette({ onClose }: { onClose: () => void }) {
  const { t } = useI18n();
  const { isAdmin } = useSession();
  const navigate = useNavigate();
  const location = useLocation();
  const [query, setQuery] = useState('');
  const [active, setActive] = useState(0);
  const dialogRef = useRef<HTMLDivElement>(null);
  const inputRef = useRef<HTMLInputElement>(null);
  const listId = useId();

  useModalLayer(onClose, dialogRef, inputRef);

  const results = [...navEntries(t, isAdmin, query), ...idEntries(t, isAdmin, query)];
  const activeIndex = results.length === 0 ? -1 : Math.min(Math.max(active, 0), results.length - 1);

  useEffect(() => {
    if (activeIndex < 0) return;
    document.getElementById(`${listId}-opt-${activeIndex}`)?.scrollIntoView?.({ block: 'nearest' });
  }, [activeIndex, listId, query]);

  const choose = (entry: PaletteEntry) => {
    onClose();
    const target = `${location.pathname}${location.search}`;
    if (target !== entry.to) navigate(entry.to);
  };

  const onInputKeyDown = (e: KeyboardEvent<HTMLInputElement>) => {
    if (e.key === 'ArrowDown') {
      e.preventDefault();
      if (results.length > 0) setActive((prev) => (Math.min(prev, results.length - 1) + 1) % results.length);
      return;
    }
    if (e.key === 'ArrowUp') {
      e.preventDefault();
      if (results.length > 0) setActive((prev) => (prev <= 0 ? results.length - 1 : prev - 1));
      return;
    }
    if (e.key === 'Enter') {
      e.preventDefault();
      if (activeIndex >= 0) choose(results[activeIndex]);
    }
  };

  return createPortal(
    <div
      className="palette-backdrop"
      onMouseDown={(e) => {
        if (e.target === e.currentTarget) onClose();
      }}
    >
      <div
        className="palette"
        role="dialog"
        aria-modal="true"
        aria-label={t('palette.title')}
        ref={dialogRef}
        tabIndex={-1}
      >
        <div className="palette-input-row">
          <input
            ref={inputRef}
            className="input palette-input"
            type="text"
            role="combobox"
            aria-expanded={results.length > 0}
            aria-controls={results.length > 0 ? listId : undefined}
            aria-activedescendant={activeIndex >= 0 ? `${listId}-opt-${activeIndex}` : undefined}
            aria-autocomplete="list"
            aria-label={t('palette.inputLabel')}
            placeholder={t('palette.placeholder')}
            autoComplete="off"
            spellCheck={false}
            value={query}
            onChange={(e) => {
              setQuery(e.target.value);
              setActive(0);
            }}
            onKeyDown={onInputKeyDown}
          />
          <button
            type="button"
            className="btn ghost sm palette-close"
            aria-label={t('palette.close')}
            onClick={onClose}
          >
            ✕
          </button>
        </div>
        {results.length > 0 ? (
          <ul className="palette-list" id={listId} role="listbox" aria-label={t('palette.results')}>
            {results.map((entry, index) => (
              <li
                key={entry.id}
                id={`${listId}-opt-${index}`}
                role="option"
                aria-selected={index === activeIndex}
                className="palette-option"
                onMouseEnter={() => setActive(index)}
                onMouseDown={(e) => e.preventDefault()}
                onClick={() => choose(entry)}
              >
                <span className="palette-option-main">
                  <NavIcon name={entry.icon} />
                  <span className="palette-option-label">{entry.label}</span>
                </span>
                <span className="palette-hint">{entry.hint}</span>
              </li>
            ))}
          </ul>
        ) : (
          <div className="palette-empty" role="status">
            <p className="state-title">{t('palette.noResults')}</p>
            <p className="state-hint">{t('palette.noResultsHint')}</p>
          </div>
        )}
        <div className="palette-foot">
          <span><kbd>↑</kbd> <kbd>↓</kbd> {t('palette.shortcut.navigate')}</span>
          <span><kbd>Enter</kbd> {t('palette.shortcut.open')}</span>
          <span><kbd>Esc</kbd> {t('palette.shortcut.close')}</span>
          <span><kbd>Ctrl</kbd>/<kbd>⌘</kbd>+<kbd>K</kbd> {t('palette.shortcut.toggle')}</span>
        </div>
      </div>
    </div>,
    document.body,
  );
}
