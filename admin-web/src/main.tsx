import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { createBrowserRouter, RouterProvider } from 'react-router-dom';
import App from './App';
import { SessionProvider } from './auth';
import { I18nProvider } from './i18n';
import { RouteErrorBoundary } from './components/ErrorBoundary';
import {
  UnsavedChangesProvider,
  UnsavedChangesRouterBlocker,
} from './components/UnsavedChangesGuard';
import { initialTheme } from './lib/theme';
import './styles.css';

// Stamp the theme before the first render so every route, including login
// outside the app shell, uses it. An explicit stored choice wins; with none,
// the OS color scheme decides (matching the index.html pre-CSS paint).
// Layout keeps data-theme in sync and persists only explicit toggles.
document.documentElement.dataset.theme = initialTheme();

// The production bundle is served below /admin (vite --base=/admin/), while
// the dev server keeps the root base. Strip the trailing slash because React
// Router basenames are path prefixes such as "/admin", not directories.
const routerBasename = import.meta.env.BASE_URL.replace(/\/+$/, '') || undefined;

// Guard against stale-chunk failures right after a deploy: reload once per
// 30 seconds when Vite reports a missing preloaded asset chunk.
window.addEventListener('vite:preloadError', (event) => {
  try {
    const key = 'admin.chunkReloadAt';
    const last = Number(sessionStorage.getItem(key) ?? 0);
    const now = Date.now();
    if (Number.isFinite(last) && now - last < 30_000) return;
    sessionStorage.setItem(key, String(now));
    event.preventDefault();
    window.location.reload();
  } catch {
    // Storage blocked: let RouteErrorBoundary surface the reload UI.
  }
});

// A data router supplies the navigation-blocker context so the unsaved-changes
// guard intercepts sidebar links, command-palette jumps, and browser
// Back/Forward. App keeps its declarative <Routes> beneath the root splat
// route, which matches every path and keeps the session shell mounted.
function Root() {
  return (
    <RouteErrorBoundary>
      <SessionProvider>
        <UnsavedChangesProvider>
          <App />
          <UnsavedChangesRouterBlocker />
        </UnsavedChangesProvider>
      </SessionProvider>
    </RouteErrorBoundary>
  );
}

const router = createBrowserRouter([{ path: '*', element: <Root /> }], {
  basename: routerBasename,
});

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <I18nProvider>
      <RouterProvider router={router} />
    </I18nProvider>
  </StrictMode>,
);
