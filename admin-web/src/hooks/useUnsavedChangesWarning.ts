import { useEffect } from 'react';
import { useUnsavedChangesRegistration } from '../components/UnsavedChangesGuard';

/**
 * Guard unsaved edits against both leaving the document (`beforeunload`) and
 * in-app navigation (registered with UnsavedChangesProvider, blocked by the
 * data router). Safe to call without a provider; only `beforeunload` applies.
 */
export function useUnsavedChangesWarning(isDirty: boolean) {
  useEffect(() => {
    if (!isDirty) return;
    const handler = (event: BeforeUnloadEvent) => {
      event.preventDefault();
      event.returnValue = '';
    };
    window.addEventListener('beforeunload', handler);
    return () => window.removeEventListener('beforeunload', handler);
  }, [isDirty]);
  useUnsavedChangesRegistration(isDirty);
}
