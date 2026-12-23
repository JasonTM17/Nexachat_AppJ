import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { NavLink, Outlet, useLocation, useNavigate } from 'react-router-dom';
import { useSession } from '../auth';
import { ROLE_KEYS, labelFromMap, useI18n, type StringKey } from '../i18n';
import { tokenStore } from '../api';
import { NavIcon, type NavIconName } from './NavIcon';
import { AdminPreferences } from './AdminPreferences';
import { AdminBrand } from './AdminBrand';
import { RouteErrorBoundary } from './ErrorBoundary';

const NAV: { to: string; key: StringKey; icon: NavIconName; adminOnly?: boolean }[] = [
  { to: '/overview', key: 'nav.overview', icon: 'overview' },
  { to: '/users', key: 'nav.users', icon: 'users' },
  { to: '/alerts', key: 'nav.alerts', icon: 'alerts' },
  { to: '/feed', key: 'nav.feed', icon: 'feed' },
  { to: '/reports', key: 'nav.reports', icon: 'reports' },
  { to: '/social', key: 'nav.social', icon: 'social', adminOnly: true },
  { to: '/e2ee', key: 'nav.e2ee', icon: 'encryption', adminOnly: true },
  { to: '/rules', key: 'nav.rules', icon: 'rules' },
  { to: '/audit', key: 'nav.audit', icon: 'audit' },
  { to: '/system', key: 'nav.system', icon: 'system' },
];

const TITLES: Record<string, StringKey> = {
  '/overview': 'nav.overview',
  '/users': 'nav.users',
  '/alerts': 'nav.alerts',
  '/feed': 'nav.feed',
  '/reports': 'nav.reports',
  '/social': 'nav.social',
  '/e2ee': 'nav.e2ee',
  '/rules': 'nav.rules',
  '/audit': 'nav.audit',
  '/system': 'nav.system',
};

const BLURBS: Record<string, StringKey> = {
  '/overview': 'page.overview',
  '/users': 'page.users',
  '/alerts': 'page.alerts',
  '/feed': 'page.feed',
  '/reports': 'page.reports',
  '/social': 'page.social',
  '/e2ee': 'page.e2ee',
  '/rules': 'page.rules',
  '/audit': 'page.audit',
  '/system': 'page.system',
};

export default function Layout() {
  const { t } = useI18n();
  const { signOut, me, isAdmin } = useSession();
  const navigate = useNavigate();
  const location = useLocation();
  const navRef = useRef<HTMLElement>(null);
  const [signingOut, setSigningOut] = useState(false);

  const title = TITLES[location.pathname] ?? 'app.name';
  const blurb = BLURBS[location.pathname];

  const mountedRef = useRef(true);
  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  const handleSignOut = async () => {
    if (signingOut) return;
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

  return (
    <div className="shell">
      <a className="skip-link" href="#main">
        {t('nav.skip')}
      </a>
      <aside className="sidebar">
        <AdminBrand />
        <nav ref={navRef} aria-label={t('nav.primary')}>
          {NAV.filter((item) => !item.adminOnly || isAdmin).map((item) => (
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
            {me && (
              <span className="who">
                {me.displayName && <span className="who-name">{me.displayName}</span>}
                <span className="chip">{labelFromMap(ROLE_KEYS, me.role, t)}</span>
              </span>
            )}
            <AdminPreferences />
          </div>
        </header>
        {!tokenStore.access ? null : (
          <RouteErrorBoundary>
            <Outlet />
          </RouteErrorBoundary>
        )}
      </main>
    </div>
  );
}
