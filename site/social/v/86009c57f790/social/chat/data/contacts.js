import {
  contactAliasOf, contactIdOf, contactLabel, indexContacts, normalizeAlias,
} from '../domain/contacts.js';

/**
 * Session-scoped contact directory controller for chat screens. Loads the
 * owner's contacts once (and on demand), keeps the directory refreshed after
 * membership changes, and persists private alias edits through the chat proxy.
 */
export function createChatContacts({ client, state, onChange, onError }) {
  let loaded = false;
  let pending = false;
  let seq = 0;
  let inFlightPromise = null;
  let inFlightToken = null;
  if (!(state.contactsById instanceof Map)) state.contactsById = new Map();

  function notify(options = {}) {
    if (typeof onChange === 'function') onChange(options);
  }

  function refresh() {
    if (!state.enabled || !state.account || typeof client?.listChatContacts !== 'function') {
      return Promise.resolve(null);
    }
    if (inFlightPromise) {
      pending = true;
      return inFlightPromise;
    }
    const epoch = state.sessionEpoch;
    const token = ++seq;
    const runToken = {};
    const task = (async () => {
      try {
        const list = await Promise.resolve().then(() => client.listChatContacts());
        if (epoch !== state.sessionEpoch || token !== seq) return null;
        state.contactsById = indexContacts(list);
        loaded = true;
        notify();
        return state.contactsById;
      } catch (error) {
        // A failed directory load never breaks the inbox: names fall back to
        // the values carried by conversations until the next ensure/refresh.
        if (epoch === state.sessionEpoch && token === seq && typeof onError === 'function') {
          onError(error);
        }
        return null;
      } finally {
        if (inFlightToken === runToken) {
          inFlightToken = null;
          inFlightPromise = null;
        }
        if (pending && epoch === state.sessionEpoch) {
          pending = false;
          void refresh();
        }
      }
    })();
    inFlightToken = runToken;
    inFlightPromise = task;
    return task;
  }

  function ensure() {
    if (loaded) return Promise.resolve(state.contactsById);
    return refresh();
  }

  function clear() {
    seq += 1;
    loaded = false;
    pending = false;
    inFlightPromise = null;
    inFlightToken = null;
    state.contactsById = new Map();
  }

  function aliasFor(userId, fallback = '') {
    return contactLabel(state.contactsById, userId, fallback);
  }

  function aliasOf(userId) {
    return contactAliasOf(state.contactsById, userId);
  }

  async function saveAlias(userId, rawAlias, options = {}) {
    const target = typeof userId === 'string' ? userId.trim() : '';
    if (!target) throw new TypeError('Missing contact id');
    if (typeof client?.updateChatContactAlias !== 'function') {
      throw new Error('Contact alias updates are unavailable');
    }
    const requested = normalizeAlias(rawAlias) || null;
    const saved = await client.updateChatContactAlias(target, requested);
    const id = contactIdOf(saved) || target;
    const previous = state.contactsById.get(id) || {};
    const updated = {
      userId: id,
      displayName: typeof saved?.displayName === 'string' && saved.displayName.trim()
        ? saved.displayName.trim() : (previous.displayName || ''),
      aliasName: normalizeAlias(saved?.aliasName),
      avatarUrl: typeof saved?.avatarUrl === 'string' && saved.avatarUrl.trim()
        ? saved.avatarUrl.trim() : (previous.avatarUrl || null),
      phone: typeof saved?.phone === 'string' ? saved.phone.trim() : (previous.phone || ''),
    };
    const next = new Map(state.contactsById);
    next.set(id, updated);
    state.contactsById = next;
    loaded = true;
    notify({ skipFriends: Boolean(options.skipFriends) });
    return updated;
  }

  return { refresh, ensure, clear, saveAlias, aliasFor, aliasOf, isLoaded: () => loaded };
}
