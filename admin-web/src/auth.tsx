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
  IDLE_SIGNED_OUT_KEY,
  type MeResponse,
} from './api';
import {
  broadcastSessionEnd,
  broadcastSessionRefresh,
  subscribeSessionEnd,
} from './lib/sessionSync';
import { resolveSessionExpiresAt } from './lib/jwt';
import {
  PROFILE_REFRESH_INTERVAL_MS,
  isStaffRole,
  resolveIdleTimeoutMs,
  resolveIdleWarningMs,
} from './lib/sessionPolicy';
import { IdleWarningDialog } from './components/SessionDialogs';
import { StepUpPromptHost } from './components/StepUpDialog';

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

// Activity that counts as operator presence for the idle lock. `pointermove`
// and `mousemove` are intentionally omitted: hovering must not silently keep
// an unattended console unlocked.
const ACTIVITY_EVENTS = [
  'pointerdown',
  'mousedown',
  'keydown',
  'touchstart',
  'scroll',
  'wheel',
  'focusin',
] as const;

const TICK_MS = 1000;

function sameProfile(a: MeResponse | null, b: MeResponse): boolean {
  if (!a) return false;
  return a.userId === b.userId
    && a.role === b.role
    && (a.displayName ?? null) === (b.displayName ?? null)
    && (a.expiresAt ?? null) === (b.expiresAt ?? null);
}

export interface SessionProviderProps {
  children: ReactNode;
  /** Test/embed override for the inactivity timeout (default 15 minutes). */
  idleTimeoutMs?: number;
  /** Test/embed override for the warning window (default 60 seconds). */
  idleWarningMs?: number;
}

export function SessionProvider({
  children,
  idleTimeoutMs: idleTimeoutOverride,
  idleWarningMs: idleWarningOverride,
}: SessionProviderProps) {
  const [me, setMe] = useState<MeResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [bootError, setBootError] = useState<unknown>(null);
  const [bootAttempt, setBootAttempt] = useState(0);
  const [signOutWarning, setSignOutWarning] = useState(false);
  const meRef = useRef<MeResponse | null>(null);
  meRef.current = me;

  const idleTimeoutMs = useMemo(() => resolveIdleTimeoutMs(idleTimeoutOverride), [idleTimeoutOverride]);
  const idleWarningMs = useMemo(
    () => resolveIdleWarningMs(idleWarningOverride, idleTimeoutMs),
    [idleWarningOverride, idleTimeoutMs],
  );
  const idleWarningThreshold = Math.max(1, idleTimeoutMs - idleWarningMs);

  const [nowMs, setNowMs] = useState(() => Date.now());
  const lastActivityRef = useRef(Date.now());
  const lastProfileCheckRef = useRef(0);
  const profileInFlightRef = useRef(false);
  const idleFiredRef = useRef(false);
  const expiryFiredRef = useRef(false);
  const idleWarningOpenRef = useRef(false);

  const activeUserId = me?.userId ?? null;

  /**
   * End the local session for an authority/server reason and route to login
   * with the existing notice. `broadcast: null` is used when reacting to a
   * signal another tab already broadcast so the event never echoes.
   */
  const finishSession = useCallback(
    (notice: 'expired' | 'none' | 'idle', broadcast: 'expired' | 'signout' | null) => {
      tokenStore.clear();
      if (notice === 'expired') {
        sessionStorage.setItem(SESSION_EXPIRED_KEY, '1');
        sessionStorage.removeItem(IDLE_SIGNED_OUT_KEY);
      } else if (notice === 'idle') {
        sessionStorage.setItem(IDLE_SIGNED_OUT_KEY, '1');
        sessionStorage.removeItem(SESSION_EXPIRED_KEY);
      } else {
        sessionStorage.removeItem(SESSION_EXPIRED_KEY);
      }
      if (broadcast) broadcastSessionEnd(broadcast);
      setBootError(null);
      setSignOutWarning(false);
      setLoading(false);
      setMe(null);
    },
    [],
  );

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
        if (cancelled || generation !== tokenStore.generation) return;
        if (!isStaffRole(res.role)) {
          finishSession('expired', 'expired');
          return;
        }
        lastProfileCheckRef.current = Date.now();
        lastActivityRef.current = Date.now();
        setNowMs(Date.now());
        setBootError(null);
        setMe(res);
      })
      .catch((err) => {
        if (cancelled || generation !== tokenStore.generation) return;
        if (err instanceof ApiException && (err.status === 401 || err.status === 403)) {
          tokenStore.clear();
          sessionStorage.setItem(SESSION_EXPIRED_KEY, '1');
          broadcastSessionEnd('expired');
          setMe(null);
        } else {
          setBootError(err ?? true);
        }
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [bootAttempt, finishSession]);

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

  /**
   * Re-fetch `/me` after focus/visibility (throttled) or cross-tab sync so
   * role changes and server revocations apply without a reload. Only an
   * explicit 401/403 or loss of staff role ends the session; transient
   * failures keep the current identity.
   */
  const runProfileRefresh = useCallback(async () => {
    const current = meRef.current;
    if (!current) return;
    const generation = tokenStore.generation;
    try {
      const res = await api<MeResponse>('/api/v1/admin/me');
      if (generation !== tokenStore.generation || !meRef.current) return;
      if (!isStaffRole(res.role)) {
        finishSession('expired', 'expired');
        return;
      }
      if (!sameProfile(meRef.current, res)) setMe(res);
      broadcastSessionRefresh({
        userId: res.userId,
        role: res.role,
        displayName: res.displayName ?? null,
      });
    } catch (err) {
      if (generation !== tokenStore.generation || !meRef.current) return;
      if (err instanceof ApiException && (err.status === 401 || err.status === 403)) {
        finishSession('expired', 'expired');
      }
    }
  }, [finishSession]);

  useEffect(() => {
    if (!activeUserId) return;
    const maybeRefresh = () => {
      if (document.visibilityState === 'hidden') return;
      if (profileInFlightRef.current) return;
      const now = Date.now();
      if (now - lastProfileCheckRef.current < PROFILE_REFRESH_INTERVAL_MS) return;
      profileInFlightRef.current = true;
      lastProfileCheckRef.current = now;
      void runProfileRefresh().finally(() => {
        profileInFlightRef.current = false;
      });
    };
    window.addEventListener('focus', maybeRefresh);
    document.addEventListener('visibilitychange', maybeRefresh);
    return () => {
      window.removeEventListener('focus', maybeRefresh);
      document.removeEventListener('visibilitychange', maybeRefresh);
    };
  }, [activeUserId, runProfileRefresh]);

  // Another tab signed out, expired, or refreshed its staff profile. Clear
  // this tab's tokens and identity on end signals; apply role changes on
  // refresh. A remote intentional sign-out still revokes this tab's own
  // refresh lineage, but never shows the unconfirmed-revocation warning: the
  // operator chose to leave everywhere, while server revocations arrive as
  // 'expired' and keep the login notice.
  useEffect(() => {
    return subscribeSessionEnd((event) => {
      if (event.type === 'refresh') {
        if (!tokenStore.access && !meRef.current) return;
        const next = event.me;
        if (!isStaffRole(next.role)) {
          if (!tokenStore.access && !tokenStore.refresh && !meRef.current) return;
          finishSession('expired', null);
          return;
        }
        if (!tokenStore.access) return;
        setMe((prev) => {
          if (!prev) return prev;
          if (
            prev.userId === next.userId
            && prev.role === next.role
            && (prev.displayName ?? null) === next.displayName
          ) {
            return prev;
          }
          return {
            ...prev,
            userId: next.userId,
            role: next.role,
            displayName: next.displayName,
          };
        });
        return;
      }

      const refreshToken = tokenStore.refresh;
      const accessToken = tokenStore.access;
      if (!accessToken && !refreshToken && !meRef.current) return;
      tokenStore.clear();
      setBootError(null);
      setSignOutWarning(false);
      setLoading(false);
      setMe(null);
      if (event.type === 'signout') {
        sessionStorage.removeItem(SESSION_EXPIRED_KEY);
        sessionStorage.removeItem(IDLE_SIGNED_OUT_KEY);
        if (refreshToken) {
          // Revoke this tab's own lineage, but suppress the unconfirmed
          // warning: duplicate-tab logout is intentional and the other tab
          // already ended the shared session.
          void revokeSession(refreshToken, accessToken).catch(() => false);
        }
      } else {
        sessionStorage.setItem(SESSION_EXPIRED_KEY, '1');
        sessionStorage.removeItem(IDLE_SIGNED_OUT_KEY);
      }
    });
  }, [finishSession]);

  // Inactivity tracking: a single 1s tick drives both the warning countdown
  // and the auto sign-out; activity before the warning resets the clock.
  useEffect(() => {
    if (!activeUserId) return;
    idleFiredRef.current = false;
    expiryFiredRef.current = false;
    lastActivityRef.current = Date.now();
    setNowMs(Date.now());
    const onActivity = () => {
      // While the warning dialog is open only its explicit "Stay signed in"
      // button resets the timer; clicks on the dialog itself must not.
      if (idleWarningOpenRef.current) return;
      lastActivityRef.current = Date.now();
    };
    for (const type of ACTIVITY_EVENTS) {
      window.addEventListener(type, onActivity, { capture: true, passive: true });
    }
    const onVisibility = () => {
      if (document.visibilityState === 'visible') setNowMs(Date.now());
    };
    document.addEventListener('visibilitychange', onVisibility);
    const timer = window.setInterval(() => setNowMs(Date.now()), TICK_MS);
    return () => {
      for (const type of ACTIVITY_EVENTS) {
        window.removeEventListener(type, onActivity, { capture: true });
      }
      document.removeEventListener('visibilitychange', onVisibility);
      window.clearInterval(timer);
    };
  }, [activeUserId]);

  const autoSignOutForIdle = useCallback(() => {
    if (!tokenStore.access && !tokenStore.refresh && !meRef.current) return;
    const refreshToken = tokenStore.refresh;
    const accessToken = tokenStore.access;
    tokenStore.clear();
    sessionStorage.removeItem(SESSION_EXPIRED_KEY);
    sessionStorage.setItem(IDLE_SIGNED_OUT_KEY, '1');
    setBootError(null);
    setSignOutWarning(false);
    setLoading(false);
    setMe(null);
    if (refreshToken || accessToken) broadcastSessionEnd('signout');
    if (!refreshToken) return;
    const generation = tokenStore.generation;
    void revokeSession(refreshToken, accessToken).then((revoked) => {
      if (!revoked && generation === tokenStore.generation) {
        setSignOutWarning(true);
      }
    });
  }, []);

  const idleElapsed = nowMs - lastActivityRef.current;
  const idleWarningOpen = Boolean(activeUserId)
    && idleElapsed >= idleWarningThreshold
    && idleElapsed < idleTimeoutMs;
  const idleSecondsLeft = Math.max(0, Math.ceil((idleTimeoutMs - idleElapsed) / 1000));
  idleWarningOpenRef.current = idleWarningOpen;

  useEffect(() => {
    if (!activeUserId) return;
    if (idleElapsed < idleTimeoutMs || idleFiredRef.current) return;
    idleFiredRef.current = true;
    autoSignOutForIdle();
  }, [activeUserId, idleElapsed, idleTimeoutMs, autoSignOutForIdle]);

  const staySignedIn = useCallback(() => {
    const now = Date.now();
    lastActivityRef.current = now;
    // Force a fresh render even when the click lands in the same millisecond
    // as the last tick: otherwise React bails out on an equal timestamp and
    // the warning dialog would linger until the next second.
    setNowMs((prev) => Math.max(now, prev + 1));
  }, []);

  // Session expiry countdown: access-token `exp` (refreshed by api.ts) or an
  // explicit `/me` deadline. When it passes, sign out through the same
  // clean expired-session flow (notice + cross-tab broadcast).
  const expiresAt = activeUserId
    ? resolveSessionExpiresAt(tokenStore.access, me?.expiresAt)
    : null;
  useEffect(() => {
    if (!activeUserId || expiresAt === null) return;
    if (nowMs < expiresAt || expiryFiredRef.current) return;
    expiryFiredRef.current = true;
    finishSession('expired', 'expired');
  }, [activeUserId, expiresAt, nowMs, finishSession]);

  const signIn = useCallback(async (identifier: string, password: string) => {
    await apiLogin(identifier, password);
    const generation = tokenStore.generation;
    try {
      const res = await api<MeResponse>('/api/v1/admin/me');
      requireCurrentSession(generation);
      if (!isStaffRole(res.role)) {
        throw new ApiException(403, 'NOT_ADMIN', 'Admin role required');
      }
      lastProfileCheckRef.current = Date.now();
      lastActivityRef.current = Date.now();
      setNowMs(Date.now());
      idleFiredRef.current = false;
      expiryFiredRef.current = false;
      sessionStorage.removeItem(IDLE_SIGNED_OUT_KEY);
      setBootError(null);
      setSignOutWarning(false);
      setMe(res);
      broadcastSessionRefresh({
        userId: res.userId,
        role: res.role,
        displayName: res.displayName ?? null,
      });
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
    // A deliberate sign-out must not leave a stale "session expired" or idle
    // notice behind for the next login screen.
    sessionStorage.removeItem(SESSION_EXPIRED_KEY);
    sessionStorage.removeItem(IDLE_SIGNED_OUT_KEY);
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

  return (
    <SessionContext.Provider value={value}>
      {children}
      <StepUpPromptHost sessionActive={me !== null} />
      {idleWarningOpen && me && (
        <IdleWarningDialog
          secondsLeft={idleSecondsLeft}
          onStay={staySignedIn}
          onSignOut={() => void signOut()}
        />
      )}
    </SessionContext.Provider>
  );
}

export function useSession() {
  return useContext(SessionContext);
}
