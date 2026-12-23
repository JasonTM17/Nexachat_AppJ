import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from 'react';
import {
  ApiException,
  api,
  login as apiLogin,
  requireCurrentSession,
  revokeSession,
  tokenStore,
  SESSION_EXPIRED_EVENT,
  SESSION_EXPIRED_KEY,
  SIGN_OUT_EVENT_KEY,
  type MeResponse,
} from './api';
import { broadcastSessionEnd, subscribeSessionEnd } from './lib/sessionSync';

interface SessionState {
  me: MeResponse | null;
  loading: boolean;
  bootError: unknown;
  isAdmin: boolean;
  signOutWarning: boolean;
  signIn: (identifier: string, password: string) => Promise<MeResponse>;
  signOut: () => Promise<void>;
  retryBoot: () => void;
}

const SessionContext = createContext<SessionState>({
  me: null,
  loading: true,
  bootError: null,
  isAdmin: false,
  signOutWarning: false,
  signIn: async () => {
    throw new Error('not ready');
  },
  signOut: async () => {},
  retryBoot: () => {},
});

export function SessionProvider({ children }: { children: ReactNode }) {
  const [me, setMe] = useState<MeResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [bootError, setBootError] = useState<unknown>(null);
  const [bootAttempt, setBootAttempt] = useState(0);
  const [signOutWarning, setSignOutWarning] = useState(false);
  const meRef = useRef<MeResponse | null>(null);
  meRef.current = me;

  useEffect(() => {
    let cancelled = false;
    const generation = tokenStore.generation;
    if (!tokenStore.access) {
      setBootError(null);
      setLoading(false);
      return;
    }
    setLoading(true);
    setBootError(null);
    api<MeResponse>('/api/v1/admin/me')
      .then((res) => {
        if (!cancelled && generation === tokenStore.generation) {
          setBootError(null);
          setMe(res);
        }
      })
      .catch((err) => {
        if (!cancelled && generation === tokenStore.generation) {
          if (err instanceof ApiException && (err.status === 401 || err.status === 403)) {
            tokenStore.clear();
            sessionStorage.setItem(SESSION_EXPIRED_KEY, '1');
            broadcastSessionEnd('expired');
          } else {
            setBootError(err ?? true);
          }
        }
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [bootAttempt]);

  const retryBoot = useCallback(() => {
    setBootAttempt((prev) => prev + 1);
  }, []);

  // api.ts dispatches this when a mid-session token refresh fails: the
  // session is expired, so drop me and let App route to /login (LoginPage
  // shows a notice from the sessionStorage flag api.ts sets).
  useEffect(() => {
    const onExpired = () => {
      setMe(null);
    };
    window.addEventListener(SESSION_EXPIRED_EVENT, onExpired);
    const onStorage = (event: StorageEvent) => {
      if (event.key === SIGN_OUT_EVENT_KEY && event.newValue) {
        tokenStore.clear();
        setBootError(null);
        setMe(null);
      }
    };
    window.addEventListener('storage', onStorage);
    return () => {
      window.removeEventListener(SESSION_EXPIRED_EVENT, onExpired);
      window.removeEventListener('storage', onStorage);
    };
  }, []);

  // Another tab signed out or its session expired. Clear this tab's tokens and
  // identity immediately so sensitive pages unmount and the app routes to
  // /login; a remote sign-out also revokes this tab's own refresh token.
  useEffect(() => {
    return subscribeSessionEnd((reason) => {
      const refreshToken = tokenStore.refresh;
      const accessToken = tokenStore.access;
      if (!accessToken && !refreshToken && !meRef.current) return;
      tokenStore.clear();
      setBootError(null);
      setSignOutWarning(false);
      setLoading(false);
      setMe(null);
      if (reason === 'signout') {
        sessionStorage.removeItem(SESSION_EXPIRED_KEY);
        if (refreshToken) {
          const generation = tokenStore.generation;
          void revokeSession(refreshToken, accessToken).then((revoked) => {
            // This tab has its own refresh lineage; if revoking it fails the
            // operator must see the same unconfirmed-revocation warning as a
            // local sign-out (unless a newer sign-in replaced the session).
            if (!revoked && generation === tokenStore.generation) {
              setSignOutWarning(true);
            }
          });
        }
      } else {
        sessionStorage.setItem(SESSION_EXPIRED_KEY, '1');
      }
    });
  }, []);

  const signIn = useCallback(async (identifier: string, password: string) => {
    await apiLogin(identifier, password);
    const generation = tokenStore.generation;
    try {
      const res = await api<MeResponse>('/api/v1/admin/me');
      requireCurrentSession(generation);
      setBootError(null);
      setSignOutWarning(false);
      setMe(res);
      return res;
    } catch (error) {
      if (generation === tokenStore.generation) {
        const refreshToken = tokenStore.refresh;
        const accessToken = tokenStore.access;
        tokenStore.clear();
        if (refreshToken) {
          void revokeSession(refreshToken, accessToken);
        }
      }
      throw error;
    }
  }, []);

  const signOut = useCallback(async () => {
    const refreshToken = tokenStore.refresh;
    const accessToken = tokenStore.access;
    tokenStore.clear();
    const generation = tokenStore.generation;
    // A deliberate sign-out must not leave a stale "session expired" notice
    // behind for the next login screen.
    sessionStorage.removeItem(SESSION_EXPIRED_KEY);
    try {
      localStorage.setItem(SIGN_OUT_EVENT_KEY, String(Date.now()));
    } catch {
      // Storage may be unavailable in restricted contexts.
    }
    setBootError(null);
    setMe(null);
    setSignOutWarning(false);
    if (refreshToken || accessToken) broadcastSessionEnd('signout');
    if (!refreshToken) return;
    const revoked = await revokeSession(refreshToken, accessToken);
    // A new sign-in while the revoke was in flight owns the next session and
    // must not inherit a warning for the session the operator already left.
    if (!revoked && generation === tokenStore.generation) {
      setSignOutWarning(true);
    }
  }, []);

  const value = useMemo<SessionState>(
    () => ({
      me,
      loading,
      bootError,
      isAdmin: me?.role === 'ADMIN',
      signOutWarning,
      signIn,
      signOut,
      retryBoot,
    }),
    [me, loading, bootError, signOutWarning, signIn, signOut, retryBoot],
  );

  return <SessionContext.Provider value={value}>{children}</SessionContext.Provider>;
}

export function useSession() {
  return useContext(SessionContext);
}
