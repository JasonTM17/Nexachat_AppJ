import { Suspense, useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { NavLink, Outlet, useLocation, useNavigate } from 'react-router-dom';
import { useSession } from '../auth';
import { ROLE_KEYS, labelFromMap, useI18n, type StringKey } from '../i18n';
import { tokenStore } from '../api';
import { ADMIN_NAV, ROUTE_BLURBS, ROUTE_TITLES } from '../lib/navigation';
import { NavIcon } from './NavIcon';
import { AdminPreferences } from './AdminPreferences';
import { AdminBrand } from './AdminBrand';
import { RouteErrorBoundary } from './ErrorBoundary';
import { SessionCountdown } from './SessionCountdown';
import { CommandPalette } from './CommandPalette';
import { useConfirmDiscard } from './UnsavedChangesGuard';
import { Loading } from './ui';

// Grouped rail sections. Route order inside a group follows ADMIN_NAV; the
// labels are decorative (aria-hidden) so link names and the nav landmark
// stay unchanged for assistive tech.
const NAV_GROUPS: { key: StringKey; routes: string[] }[] = [
  { key: 'nav.group.workspace', routes: ['/overview', '/users', '/bots'] },
  { key: 'nav.group.moderation', routes: ['/alerts', '/feed', '/reports', '/moderation'] },
  { key: 'nav.group.trust', routes: ['/rules', '/social', '/e2ee', '/security'] },
  { key: 'nav.group.operations', routes: ['/audit', '/system', '/ops'] },
];

export default function Layout() {
  const { t } = useI18n();
  const { signOut, me, isAdmin } = useSession();
  const confirmDiscard = useConfirmDiscard();
  const navigate = useNavigate();
  const location = useLocation();
  const navRef = useRef<HTMLElement>(null);
  const [signingOut, setSigningOut] = useState(false);
  const [paletteOpen, setPaletteOpen] = useState(false);

  const title = ROUTE_TITLES[location.pathname] ?? 'app.name';
  const blurb = ROUTE_BLURBS[location.pathname];

  // Global Ctrl/⌘+K opens the command palette from anywhere in the shell.
  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if (!(e.ctrlKey || e.metaKey) || e.altKey) return;
      if (e.key.toLowerCase() !== 'k') return;
      e.preventDefault();
      setPaletteOpen(true);
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, []);

  const closePalette = useCallback(() => setPaletteOpen(false), []);

  const mountedRef = useRef(true);
  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  const handleSignOut = async () => {
    if (signingOut) return;
    // Manual sign-out unmounts every editor; warn before discarding drafts.
    if (!(await confirmDiscard())) return;
    setSigningOut(true);
    try {
      // Wait for the server revocation attempt before leaving the shell so a
      // failure can be surfaced on the sign-in screen instead of swallowed.
      await signOut();
    } finally {
      if (mountedRef.current) {
        setSigningOut(false);
        navigate('/login');
      }
    }
  };

  // Per-route window title so tabs and screen readers identify the page.
  useEffect(() => {
    document.title = `${t(title)} · ${t('app.name')}`;
  }, [title, t]);

  // Deep links and a larger font can put the selected page outside the
  // horizontal strip. Move just the strip, never page scroll or focus.
  useLayoutEffect(() => {
    const nav = navRef.current;
    const active = nav?.querySelector<HTMLElement>('[aria-current="page"]');
    if (!nav || !active) return;
    const reveal = () => {
      if (nav.scrollWidth <= nav.clientWidth) return;
      const target = nav.contains(document.activeElement) ? document.activeElement : active;
      if (!target) return;
      const bounds = nav.getBoundingClientRect();
      const link = target.getBoundingClientRect();
      if (link.left < bounds.left || link.right > bounds.right) {
        nav.scrollLeft += link.left - bounds.left - (bounds.width - link.width) / 2;
      }
    };
    reveal();
    if (typeof ResizeObserver === 'undefined') return;
    const observer = new ResizeObserver(reveal);
    observer.observe(nav);
    observer.observe(active);
    return () => observer.disconnect();
  }, [location.pathname, t, isAdmin]);

  const shortcut = typeof navigator !== 'undefined' && /Mac|iPhone|iPad/i.test(navigator.platform ?? '')
    ? '⌘K'
    : 'Ctrl K';

  return (
    <div className="shell">
      <a className="skip-link" href="#main">
        {t('nav.skip')}
      </a>
      <aside className="sidebar">
        <AdminBrand />
        <nav ref={navRef} aria-label={t('nav.primary')}>
          {NAV_GROUPS.map((group) => {
            const items = ADMIN_NAV.filter(
              (item) => group.routes.includes(item.to) && (!item.adminOnly || isAdmin),
            );
            if (items.length === 0) return null;
            return (
              <div className="nav-group" key={group.key}>
                <span className="nav-group-label" aria-hidden="true">{t(group.key)}</span>
                {items.map((item) => (
                  <NavLink
                    key={item.to}
                    to={item.to}
                    title={t(item.key)}
                    aria-label={t(item.key)}
                    className={({ isActive }) => `navlink${isActive ? ' active' : ''}`}
                  >
                    <NavIcon name={item.icon} />
                    <span className="label">{t(item.key)}</span>
                  </NavLink>
                ))}
              </div>
            );
          })}
        </nav>
        <button
          className="navlink"
          title={signingOut ? t('nav.signingOut') : t('nav.logout')}
          aria-label={signingOut ? t('nav.signingOut') : t('nav.logout')}
          aria-busy={signingOut || undefined}
          disabled={signingOut}
          onClick={() => void handleSignOut()}
        >
          <NavIcon name="logout" />
          <span className="label">{signingOut ? t('nav.signingOut') : t('nav.logout')}</span>
        </button>
      </aside>
      <main className="main" id="main" tabIndex={-1}>
        <header className="topbar">
          <div className="topbar-title">
            <h1>{t(title)}</h1>
            {blurb && <p className="page-blurb">{t(blurb)}</p>}
          </div>
          <div className="topbar-actions">
            <button
              type="button"
              className="btn ghost sm palette-trigger"
              aria-haspopup="dialog"
              aria-label={t('palette.trigger')}
              title={t('palette.trigger')}
              onClick={() => setPaletteOpen(true)}
            >
              <svg className="palette-trigger-ico" viewBox="0 0 20 20" aria-hidden="true">
                <circle cx="8.75" cy="8.75" r="5.25" />
                <path d="m12.75 12.75 3.75 3.75" />
              </svg>
              <span className="palette-trigger-label">{t('palette.trigger')}</span>
              <kbd aria-hidden="true">{shortcut}</kbd>
            </button>
            {me && (
              <span className="who">
                {me.displayName && <span className="who-name">{me.displayName}</span>}
                <span className="chip">{labelFromMap(ROLE_KEYS, me.role, t)}</span>
              </span>
            )}
            <SessionCountdown />
            <AdminPreferences />
          </div>
        </header>
        {!tokenStore.access ? null : (
          <RouteErrorBoundary>
            <Suspense fallback={<Loading />}>
              <Outlet />
            </Suspense>
          </RouteErrorBoundary>
        )}
      </main>
      {paletteOpen && <CommandPalette onClose={closePalette} />}
    </div>
  );
}
