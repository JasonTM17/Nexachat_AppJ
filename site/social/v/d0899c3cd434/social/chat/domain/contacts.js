// Pure helpers for the owner's private contact directory (contact aliases).
// The alias is stored per owner on the server and only ever shown to them.

export function normalizeAlias(raw) {
  return typeof raw === 'string' ? raw.trim() : '';
}

export function contactIdOf(person) {
  if (!person || typeof person !== 'object') return '';
  const raw = person.contactUserId || person.userId || person.id || '';
  return typeof raw === 'string' ? raw.trim() : '';
}

export function indexContacts(list) {
  const directory = new Map();
  if (!Array.isArray(list)) return directory;
  for (const person of list) {
    const userId = contactIdOf(person);
    if (!userId) continue;
    directory.set(userId, {
      userId,
      displayName: typeof person.displayName === 'string' ? person.displayName.trim() : '',
      aliasName: normalizeAlias(person.aliasName),
      avatarUrl: typeof person.avatarUrl === 'string' && person.avatarUrl.trim()
        ? person.avatarUrl.trim() : null,
      phone: typeof person.phone === 'string' ? person.phone.trim() : '',
    });
  }
  return directory;
}

function entryFor(directory, userId) {
  const id = typeof userId === 'string' ? userId.trim() : '';
  if (!directory || !id) return null;
  return typeof directory.get === 'function' ? directory.get(id) || null : null;
}

export function contactAliasOf(directory, userId) {
  return normalizeAlias(entryFor(directory, userId)?.aliasName);
}

/** The owner-facing label: saved alias first, then the supplied name, then the contact profile name. */
export function contactLabel(directory, userId, fallback = '') {
  const alias = contactAliasOf(directory, userId);
  if (alias) return alias;
  if (typeof fallback === 'string' && fallback.trim()) return fallback;
  const stored = entryFor(directory, userId);
  return stored && typeof stored.displayName === 'string' ? stored.displayName : '';
}
