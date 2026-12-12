import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useState,
  type ReactNode,
} from 'react';
import {
  API_BASE,
  ApiException,
  api,
  login as apiLogin,
  requireCurrentSession,
  tokenStore,
  SESSION_EXPIRED_EVENT,
  SESSION_EXPIRED_KEY,
  type MeResponse,
} from './api';

interface SessionState {
  me: MeResponse | null;
  loading: boolean;
  bootError: unknown;
  isAdmin: boolean;
  signIn: (identifier: string, password: string) => Promise<MeResponse>;
  signOut: () => void;
  retryBoot: () => void;
}

const SessionContext = createContext<SessionState>({
  me: null,
  loading: true,
  bootError: null,
  isAdmin: false,
  signIn: async () => {
    throw new Error('not ready');
  },
  signOut: () => {},
  retryBoot: () => {},
});

export function SessionProvider({ children }: { children: ReactNode }) {
  const [me, setMe] = useState<MeResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [bootError, setBootError] = useState<unknown>(null);
  const [bootAttempt, setBootAttempt] = useState(0);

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
    return () => window.removeEventListener(SESSION_EXPIRED_EVENT, onExpired);
  }, []);

  const signIn = useCallback(async (identifier: string, password: string) => {
    await apiLogin(identifier, password);
    const generation = tokenStore.generation;
    try {
      const res = await api<MeResponse>('/api/v1/admin/me');
      requireCurrentSession(generation);
      setBootError(null);
      setMe(res);
      return res;
    } catch (error) {
      if (generation === tokenStore.generation) {
        const refreshToken = tokenStore.refresh;
        const accessToken = tokenStore.access;
        tokenStore.clear();
        if (refreshToken && typeof fetch === 'function') {
          const headers: Record<string, string> = { 'Content-Type': 'application/json' };
          if (accessToken) headers.Authorization = `Bearer ${accessToken}`;
          void fetch(`${API_BASE}/api/v1/auth/logout`, {
            method: 'POST',
            headers,
            body: JSON.stringify({ refreshToken }),
            keepalive: true,
          }).catch(() => {});
        }
      }
      throw error;
    }
  }, []);

  const signOut = useCallback(() => {
    const refreshToken = tokenStore.refresh;
    const accessToken = tokenStore.access;
    tokenStore.clear();
    // A deliberate sign-out must not leave a stale "session expired" notice
    // behind for the next login screen.
    sessionStorage.removeItem(SESSION_EXPIRED_KEY);
    setBootError(null);
    setMe(null);
    if (refreshToken && typeof fetch === 'function') {
      const headers: Record<string, string> = { 'Content-Type': 'application/json' };
      if (accessToken) headers.Authorization = `Bearer ${accessToken}`;
      void Promise.resolve()
        .then(() =>
          fetch(`${API_BASE}/api/v1/auth/logout`, {
            method: 'POST',
            headers,
            body: JSON.stringify({ refreshToken }),
            keepalive: true,
          }),
        )
        .catch(() => {});
    }
  }, []);

  const value = useMemo<SessionState>(
    () => ({
      me,
      loading,
      bootError,
      isAdmin: me?.role === 'ADMIN',
      signIn,
      signOut,
      retryBoot,
    }),
    [me, loading, bootError, signIn, signOut, retryBoot],
  );

  return <SessionContext.Provider value={value}>{children}</SessionContext.Provider>;
}

export function useSession() {
  return useContext(SessionContext);
}
