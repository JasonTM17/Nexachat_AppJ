import type { StringKey } from '../i18n';
import type { NavIconName } from '../components/NavIcon';

export interface NavItem {
  to: string;
  key: StringKey;
  icon: NavIconName;
  adminOnly?: boolean;
}

// Single source of truth for the sidebar, route titles, and command palette.
export const ADMIN_NAV: NavItem[] = [
  { to: '/overview', key: 'nav.overview', icon: 'overview' },
  { to: '/users', key: 'nav.users', icon: 'users' },
  { to: '/bots', key: 'nav.bots', icon: 'bots', adminOnly: true },
  { to: '/alerts', key: 'nav.alerts', icon: 'alerts' },
  { to: '/feed', key: 'nav.feed', icon: 'feed' },
  { to: '/reports', key: 'nav.reports', icon: 'reports' },
  { to: '/moderation', key: 'nav.moderation', icon: 'moderation' },
  { to: '/social', key: 'nav.social', icon: 'social', adminOnly: true },
  { to: '/e2ee', key: 'nav.e2ee', icon: 'encryption', adminOnly: true },
  { to: '/rules', key: 'nav.rules', icon: 'rules' },
  { to: '/audit', key: 'nav.audit', icon: 'audit' },
  { to: '/system', key: 'nav.system', icon: 'system' },
  { to: '/security', key: 'nav.security', icon: 'security' },
  { to: '/ops', key: 'nav.ops', icon: 'ops' },
];

export const ROUTE_TITLES: Record<string, StringKey> = Object.fromEntries(
  ADMIN_NAV.map((item) => [item.to, item.key]),
);

export const ROUTE_BLURBS: Record<string, StringKey> = {
  '/overview': 'page.overview',
  '/users': 'page.users',
  '/bots': 'page.bots',
  '/alerts': 'page.alerts',
  '/feed': 'page.feed',
  '/reports': 'page.reports',
  '/moderation': 'page.moderation',
  '/social': 'page.social',
  '/e2ee': 'page.e2ee',
  '/rules': 'page.rules',
  '/audit': 'page.audit',
  '/system': 'page.system',
  '/security': 'page.security',
  '/ops': 'page.ops',
};
