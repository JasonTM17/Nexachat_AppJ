import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { BrowserRouter } from 'react-router-dom';
import App from './App';
import { SessionProvider } from './auth';
import { I18nProvider } from './i18n';
import { RouteErrorBoundary } from './components/ErrorBoundary';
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

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <BrowserRouter basename={routerBasename}>
      <I18nProvider>
        <RouteErrorBoundary>
          <SessionProvider>
            <App />
          </SessionProvider>
        </RouteErrorBoundary>
      </I18nProvider>
    </BrowserRouter>
  </StrictMode>,
);
