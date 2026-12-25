import { lazy, Suspense } from 'react';
import { matchRoutes, Navigate, Route, Routes, useLocation } from 'react-router-dom';
import { useSession } from './auth';
import Layout from './components/Layout';
import { useI18n } from './i18n';
import { ErrorBlock, Loading } from './components/ui';

const LoginPage = lazy(() => import('./pages/LoginPage'));
const OverviewPage = lazy(() => import('./pages/OverviewPage'));
const UsersPage = lazy(() => import('./pages/UsersPage'));
const BotsPage = lazy(() => import('./pages/BotsPage'));
const AlertsPage = lazy(() => import('./pages/AlertsPage'));
const FeedPage = lazy(() => import('./pages/FeedPage'));
const ReportsPage = lazy(() => import('./pages/ReportsPage'));
const ModerationPage = lazy(() => import('./pages/ModerationPage'));
const SocialPage = lazy(() => import('./pages/SocialPage'));
const E2eePage = lazy(() => import('./pages/E2eePage'));
const RulesPage = lazy(() => import('./pages/RulesPage'));
const AuditPage = lazy(() => import('./pages/AuditPage'));
const SystemPage = lazy(() => import('./pages/SystemPage'));
const SecurityPage = lazy(() => import('./pages/SecurityPage'));
const OpsPage = lazy(() => import('./pages/OpsPage'));

const adminRoutes = [
  { path: '/overview', Component: OverviewPage },
  { path: '/users', Component: UsersPage },
  { path: '/bots', Component: BotsPage },
  { path: '/alerts', Component: AlertsPage },
  { path: '/feed', Component: FeedPage },
  { path: '/reports', Component: ReportsPage },
  { path: '/moderation', Component: ModerationPage },
  { path: '/social', Component: SocialPage },
  { path: '/e2ee', Component: E2eePage },
  { path: '/rules', Component: RulesPage },
  { path: '/audit', Component: AuditPage },
  { path: '/system', Component: SystemPage },
  { path: '/security', Component: SecurityPage },
  { path: '/ops', Component: OpsPage },
];

type LoginState = { returnTo?: { pathname?: unknown; search?: unknown } };

export default function App() {
  const { me, loading, bootError, retryBoot, signOut } = useSession();
  const { t } = useI18n();
  const location = useLocation();

  if (loading) {
    return <div className="loading" role="status">{t('common.loading')}</div>;
  }
  if (!me && bootError !== null) {
    return (
      <main className="login-page">
        <div className="login-stage">
          <ErrorBlock error={bootError} onRetry={retryBoot} />
          <div style={{ textAlign: 'center', marginTop: 12 }}>
            <button type="button" className="btn ghost sm" onClick={() => void signOut()}>
              {t('nav.logout')}
            </button>
          </div>
        </div>
      </main>
    );
  }
  if (!me) {
    return (
      <Suspense fallback={<Loading />}>
        <Routes>
          <Route path="/login" element={<LoginPage />} />
          <Route
            path="*"
            element={
              <Navigate to="/login" replace state={{
                returnTo: { pathname: location.pathname, search: location.search },
              }} />
            }
          />
        </Routes>
      </Suspense>
    );
  }
  const returnTo = (location.state as LoginState | null)?.returnTo;
  const requestedPath = returnTo?.pathname;
  const destination = typeof requestedPath === 'string'
    ? matchRoutes(adminRoutes, { pathname: requestedPath })?.[0]?.route.path
    : undefined;
  const search = returnTo?.search;
  const signInDestination = {
    pathname: destination ?? '/overview',
    search: destination && typeof search === 'string' && search.startsWith('?') ? search : '',
  };

  return (
    <Routes>
      <Route path="/login" element={<Navigate to={signInDestination} replace />} />
      <Route element={<Layout />}>
        <Route index element={<Navigate to="/overview" replace />} />
        {adminRoutes.map(({ path, Component: Page }) => (
          <Route key={path} path={path} element={<Page />} />
        ))}
        <Route path="*" element={<Navigate to="/overview" replace />} />
      </Route>
    </Routes>
  );
}
