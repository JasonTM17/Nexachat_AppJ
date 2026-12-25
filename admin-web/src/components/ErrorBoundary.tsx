import { Component, type ReactNode } from 'react';
import { useLocation } from 'react-router-dom';
import { useI18n } from '../i18n';

interface ErrorBoundaryProps {
  children: ReactNode;
  fallback: (retry: () => void, info: { chunkError: boolean }) => ReactNode;
  // Changing this value (the current route) clears a trapped render error so
  // navigating away from a broken screen always recovers the app shell.
  resetKey?: string;
}

interface ErrorBoundaryState {
  failed: boolean;
  chunkError: boolean;
}

const CHUNK_ERROR_RE = /Failed to fetch dynamically imported module|Importing a module script failed|error loading dynamically imported module|ChunkLoadError|Loading chunk \S+ failed/i;

export function isChunkLoadError(error: unknown): boolean {
  if (!error) return false;
  if (typeof error === 'object') {
    const name = 'name' in error && typeof error.name === 'string' ? error.name : '';
    if (name === 'ChunkLoadError') return true;
    const message = 'message' in error && typeof error.message === 'string' ? error.message : '';
    return CHUNK_ERROR_RE.test(message);
  }
  return typeof error === 'string' && CHUNK_ERROR_RE.test(error);
}

/**
 * Catches render/lifecycle failures in a subtree so one malformed screen
 * cannot blank the whole admin SPA.
 */
export class ErrorBoundary extends Component<ErrorBoundaryProps, ErrorBoundaryState> {
  state: ErrorBoundaryState = { failed: false, chunkError: false };

  static getDerivedStateFromError(error: unknown): ErrorBoundaryState {
    return { failed: true, chunkError: isChunkLoadError(error) };
  }

  componentDidUpdate(previous: ErrorBoundaryProps) {
    if (this.state.failed && previous.resetKey !== this.props.resetKey) {
      this.setState({ failed: false, chunkError: false });
    }
  }

  private retry = () => {
    this.setState({ failed: false, chunkError: false });
  };

  render() {
    if (this.state.failed) {
      return this.props.fallback(this.retry, { chunkError: this.state.chunkError });
    }
    return this.props.children;
  }
}

/**
 * Router-aware boundary used both around the whole app and around the layout
 * outlet. It resets on navigation and uses operator-facing copy (never raw
 * error internals, payloads, or component stacks).
 */
export function RouteErrorBoundary({ children }: { children: ReactNode }) {
  const { t } = useI18n();
  const location = useLocation();
  return (
    <ErrorBoundary
      resetKey={location.pathname}
      fallback={(retry, { chunkError }) => (
        <div className="error-block" role="alert">
          <div className="state-icon" aria-hidden="true">!</div>
          <p className="state-title">{t('common.error')}</p>
          <p className="state-hint">{t(chunkError ? 'common.error.chunk' : 'common.error.render')}</p>
          <div className="action-row" style={{ justifyContent: 'center' }}>
            {chunkError ? (
              <button
                type="button"
                className="btn primary"
                onClick={() => window.location.reload()}
              >
                {t('common.reload')}
              </button>
            ) : (
              <button type="button" className="btn ghost" onClick={retry}>
                {t('common.retry')}
              </button>
            )}
          </div>
        </div>
      )}
    >
      {children}
    </ErrorBoundary>
  );
}
