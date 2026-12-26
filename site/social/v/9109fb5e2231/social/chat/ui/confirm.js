// Shared confirmation entry point for chat actions. The SPA's styled confirm
// dialog gives localized buttons, a danger tone and focus restoration; reduced
// harnesses without it keep the native window.confirm fallback. Callers always
// get a promise resolving to a boolean, so sync and dialog paths read alike.
export function createAskConfirm(confirmAction, win) {
  return async function askConfirm(message, returnFocus = null, options = {}) {
    try {
      const result = typeof confirmAction === 'function'
        ? confirmAction(message, returnFocus, options)
        : win?.confirm?.(message);
      return result && typeof result.then === 'function' ? Boolean(await result) : Boolean(result);
    } catch {
      return false;
    }
  };
}
