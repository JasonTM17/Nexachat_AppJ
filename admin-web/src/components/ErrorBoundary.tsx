import { Component, type ReactNode } from 'react';
import { useLocation } from 'react-router-dom';
import { useI18n } from '../i18n';

interface ErrorBoundaryProps {
  children: ReactNode;
  fallback: (retry: () => void) => ReactNode;
  // Changing this value (the current route) clears a trapped render error so
  // navigating away from a broken screen always recovers the app shell.
  resetKey?: string;
}

interface ErrorBoundaryState {
  failed: boolean;
}

/**
 * Catches render/lifecycle failures in a subtree so one malformed screen
 * cannot blank the whole admin SPA.
 */
export class ErrorBoundary extends Component<ErrorBoundaryProps, ErrorBoundaryState> {
  state: ErrorBoundaryState = { failed: false };

  static getDerivedStateFromError(): ErrorBoundaryState {
    return { failed: true };
  }

  componentDidUpdate(previous: ErrorBoundaryProps) {
    if (this.state.failed && previous.resetKey !== this.props.resetKey) {
      this.setState({ failed: false });
    }
  }

  private retry = () => {
    this.setState({ failed: false });
  };

  render() {
    if (this.state.failed) {
      return this.props.fallback(this.retry);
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
      fallback={(retry) => (
        <div className="error-block" role="alert">
          <div className="state-icon" aria-hidden="true">!</div>
          <p className="state-title">{t('common.error')}</p>
          <p className="state-hint">{t('common.error.render')}</p>
          <button type="button" className="btn ghost" onClick={retry}>
            {t('common.retry')}
          </button>
        </div>
      )}
    >
      {children}
    </ErrorBoundary>
  );
}
