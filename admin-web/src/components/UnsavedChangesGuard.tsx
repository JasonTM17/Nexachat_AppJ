import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useId,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from 'react';
import { createPortal } from 'react-dom';
import { useBlocker, type BlockerFunction } from 'react-router-dom';
import { useSession } from '../auth';
import { useI18n } from '../i18n';
import { useModalLayer } from './ui';

interface UnsavedChangesActions {
  setDirty: (id: string, dirty: boolean) => void;
  confirmDiscard: () => Promise<boolean>;
}

interface PendingPrompt {
  resolve: (leave: boolean) => void;
}

const ActionsContext = createContext<UnsavedChangesActions | null>(null);
const DirtyContext = createContext(false);

function allowLeave(): Promise<boolean> {
  return Promise.resolve(true);
}

/**
 * Tracks every mounted page/editor with unsaved input and owns the single
 * discard-confirmation dialog shared by router navigation, manual sign-out,
 * and in-page destructive switches (e.g. opening another rule). Mount inside
 * the session shell, above the routed pages.
 */
export function UnsavedChangesProvider({ children }: { children: ReactNode }) {
  const { me } = useSession();
  const [dirtyIds, setDirtyIds] = useState<ReadonlySet<string>>(() => new Set());
  const dirtyIdsRef = useRef(dirtyIds);
  dirtyIdsRef.current = dirtyIds;
  const [pending, setPending] = useState<PendingPrompt | null>(null);
  const pendingRef = useRef<PendingPrompt | null>(null);
  pendingRef.current = pending;

  const setDirty = useCallback((id: string, dirty: boolean) => {
    setDirtyIds((prev) => {
      if (prev.has(id) === dirty) return prev;
      const next = new Set(prev);
      if (dirty) next.add(id);
      else next.delete(id);
      return next;
    });
  }, []);

  const confirmDiscard = useCallback((): Promise<boolean> => {
    if (dirtyIdsRef.current.size === 0) return Promise.resolve(true);
    // A prompt is already open: the operator is mid-decision, so a second
    // request resolves without stacking another dialog.
    if (pendingRef.current) return Promise.resolve(false);
    return new Promise<boolean>((resolve) => {
      const prompt = { resolve };
      pendingRef.current = prompt;
      setPending(prompt);
    });
  }, []);

  const settle = useCallback((leave: boolean) => {
    const prompt = pendingRef.current;
    pendingRef.current = null;
    setPending(null);
    prompt?.resolve(leave);
  }, []);

  // Session loss (idle lock, sign-out, server revocation) must never be held
  // behind a draft prompt: close any open dialog as "stay" and let the shell
  // route to /login.
  useEffect(() => {
    if (me === null) settle(false);
  }, [me, settle]);

  const actions = useMemo<UnsavedChangesActions>(
    () => ({ setDirty, confirmDiscard }),
    [setDirty, confirmDiscard],
  );

  return (
    <ActionsContext.Provider value={actions}>
      <DirtyContext.Provider value={dirtyIds.size > 0}>
        {children}
        {pending && <UnsavedChangesDialog onStay={() => settle(false)} onLeave={() => settle(true)} />}
      </DirtyContext.Provider>
    </ActionsContext.Provider>
  );
}

/**
 * React Router navigation blocker (requires a data router; the production
 * entry uses createBrowserRouter). Blocks path changes while any registered
 * editor is dirty and routes the decision through the shared dialog, so
 * sidebar links, command-palette jumps, and browser Back/Forward all warn.
 */
export function UnsavedChangesRouterBlocker() {
  const actions = useContext(ActionsContext);
  const { me } = useSession();
  const hasUnsavedChanges = useContext(DirtyContext);
  // Read the live state through a ref with a stable callback: router blocker
  // functions are refreshed in a parent effect, so a callback that captured
  // the previous session/dirty values could block the mandatory /login
  // redirect that fires in the same commit the session ends.
  const blockableRef = useRef(false);
  blockableRef.current = me !== null && hasUnsavedChanges;
  const shouldBlock = useCallback<BlockerFunction>(
    ({ currentLocation, nextLocation }) => (
      blockableRef.current && currentLocation.pathname !== nextLocation.pathname
    ),
    [],
  );
  const blocker = useBlocker(shouldBlock);
  const blockerRef = useRef(blocker);
  blockerRef.current = blocker;
  // Track the exact blocked navigation we already answered by object identity.
  // A quick Back → Stay → Back sequence can enter blocked→blocked before the
  // reset render is observed; a boolean flag would leave the second prompt
  // unanswered and let the browser URL drift away from the router.
  const handledBlockerRef = useRef<typeof blocker | null>(null);

  useEffect(() => {
    if (blocker.state !== 'blocked') {
      handledBlockerRef.current = null;
      return;
    }
    if (handledBlockerRef.current === blocker) return;
    handledBlockerRef.current = blocker;
    if (!actions || me === null) {
      blockerRef.current.reset?.();
      return;
    }
    void actions.confirmDiscard().then((leave) => {
      const current = blockerRef.current;
      if (current.state !== 'blocked') return;
      if (leave) current.proceed?.();
      else current.reset?.();
    });
  }, [blocker, actions, me]);

  // A blocked navigation from before the session ended must be dropped so the
  // mandatory /login redirect can proceed.
  useEffect(() => {
    if (me === null && blockerRef.current.state === 'blocked') {
      blockerRef.current.reset?.();
    }
  }, [me]);

  return null;
}

/** Register an editor's dirty state with the provider (no-op without one). */
export function useUnsavedChangesRegistration(isDirty: boolean) {
  const actions = useContext(ActionsContext);
  const id = useId();
  // Layout effect: register in the same commit as the input update so an
  // immediate Back/navigation right after typing cannot slip past the guard.
  useLayoutEffect(() => {
    if (!actions) return;
    actions.setDirty(id, isDirty);
    return () => actions.setDirty(id, false);
  }, [actions, id, isDirty]);
}

/**
 * Ask the operator before discarding unsaved edits for an action that does
 * not go through the router (manual sign-out, in-page form switches). Resolves
 * true immediately when nothing is dirty or no provider is mounted.
 */
export function useConfirmDiscard(): () => Promise<boolean> {
  const actions = useContext(ActionsContext);
  return actions?.confirmDiscard ?? allowLeave;
}

function UnsavedChangesDialog({ onStay, onLeave }: { onStay: () => void; onLeave: () => void }) {
  const { t } = useI18n();
  const dialogRef = useRef<HTMLDivElement>(null);
  const stayRef = useRef<HTMLButtonElement>(null);
  const titleId = useId();
  const descId = useId();
  // Escape / backdrop count as staying, matching the idle warning dialog.
  useModalLayer(onStay, dialogRef, stayRef);
  return createPortal(
    <div className="dialog-backdrop">
      <div
        className="dialog"
        data-unsaved-warning="open"
        role="alertdialog"
        aria-modal="true"
        aria-labelledby={titleId}
        aria-describedby={descId}
        tabIndex={-1}
        ref={dialogRef}
      >
        <h2 id={titleId}>{t('unsaved.title')}</h2>
        <p id={descId}>{t('unsaved.body')}</p>
        <div className="dialog-actions">
          <button type="button" className="btn ghost" onClick={onLeave}>
            {t('unsaved.leave')}
          </button>
          <button type="button" className="btn primary" ref={stayRef} onClick={onStay}>
            {t('unsaved.stay')}
          </button>
        </div>
      </div>
    </div>,
    document.body,
  );
}
