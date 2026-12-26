// Mirror of android SharedContent.java - the wire-format authority for shared
// location/contact payloads carried inside ordinary TEXT messages. Pure: no DOM.
// Received content is untrusted, so parsing is defensive; anything malformed
// returns null and callers fall back to plain-text rendering.

export const LOCATION_PREFIX = 'nexachat:loc:v1';
export const CONTACT_PREFIX = 'nexachat:contact:v1';
export const STICKER_PREFIX = 'nexachat:sticker:v1';
export const MAX_TEXT_CHARS = 80;
export const MAX_STICKER_ID_CHARS = 32;
const MAX_E164_DIGITS = 15;
const STICKER_ID_RE = /^[a-z0-9-]{1,32}$/;

// Java Double.parseDouble is strict; JS Number/parseFloat are lenient, so gate
// on an explicit decimal/exponent shape before trusting the value.
const COORD_RE = /^[+-]?(?:\d+(?:\.\d+)?|\.\d+)(?:[eE][+-]?\d+)?$/;

export function parseShared(text) {
  if (text == null) return null;
  const raw = String(text);
  if (raw.startsWith(LOCATION_PREFIX)) return parseLocation(raw);
  if (raw.startsWith(CONTACT_PREFIX)) return parseContact(raw);
  if (raw.startsWith(STICKER_PREFIX)) return parseSticker(raw);
  return null;
}

// {kind:'location',latitude,longitude,label|null}
//   | {kind:'contact',displayName,phone}
//   | {kind:'sticker',packId,stickerId}
//   | null
function parseLocation(raw) {
  // "nexachat:loc:v1 <lat>,<lon>[ <label>]" on exactly one line.
  if (raw.indexOf('\n') >= 0 || raw.indexOf('\r') >= 0
    || raw.length <= LOCATION_PREFIX.length + 1
    || raw.charAt(LOCATION_PREFIX.length) !== ' ') {
    return null;
  }
  const body = raw.slice(LOCATION_PREFIX.length + 1);
  const split = body.indexOf(' ');
  const coords = split < 0 ? body : body.slice(0, split);
  const label = split < 0 ? '' : body.slice(split + 1);
  const comma = coords.indexOf(',');
  if (comma <= 0 || comma !== coords.lastIndexOf(',') || comma === coords.length - 1) {
    return null;
  }
  const latitude = parseCoordinate(coords.slice(0, comma), 90);
  const longitude = parseCoordinate(coords.slice(comma + 1), 180);
  if (latitude == null || longitude == null) return null;
  return { kind: 'location', latitude, longitude, label: sanitizeText(label) || null };
}

function parseCoordinate(token, maxAbs) {
  if (!COORD_RE.test(token)) return null;
  const value = Number(token);
  if (!Number.isFinite(value) || Math.abs(value) > maxAbs) return null;
  return value;
}

function parseContact(raw) {
  // "nexachat:contact:v1\n<display name>\n<+E.164>" - exactly 3 lines.
  const lines = raw.split('\n');
  if (lines.length !== 3 || lines[0] !== CONTACT_PREFIX) return null;
  const name = sanitizeText(lines[1]);
  const phone = lines[2].trim();
  if (!name || !isE164(phone)) return null;
  return { kind: 'contact', displayName: name, phone };
}

function parseSticker(raw) {
  // "nexachat:sticker:v1 <packId>/<stickerId>" on exactly one line, one space
  // after the prefix and one slash in the body; both ids are [a-z0-9-]{1,32}
  // so a token can never smuggle spaces or control characters.
  if (raw.indexOf('\n') >= 0 || raw.indexOf('\r') >= 0
    || raw.length <= STICKER_PREFIX.length + 1
    || raw.charAt(STICKER_PREFIX.length) !== ' ') {
    return null;
  }
  const body = raw.slice(STICKER_PREFIX.length + 1);
  const slash = body.indexOf('/');
  if (slash <= 0 || slash !== body.lastIndexOf('/') || slash === body.length - 1) {
    return null;
  }
  const packId = body.slice(0, slash);
  const stickerId = body.slice(slash + 1);
  if (!STICKER_ID_RE.test(packId) || !STICKER_ID_RE.test(stickerId)) return null;
  return { kind: 'sticker', packId, stickerId };
}

export function encodeShared(shared) {
  if (shared.kind === 'location') {
    return encodeLocation(shared.latitude, shared.longitude, shared.label);
  }
  if (shared.kind === 'sticker') {
    return encodeSticker(shared.packId, shared.stickerId);
  }
  return encodeContact(shared.displayName, shared.phone);
}

export function encodeSticker(packId, stickerId) {
  return `${STICKER_PREFIX} ${packId}/${stickerId}`;
}

export function encodeLocation(latitude, longitude, label) {
  let out = `${LOCATION_PREFIX} ${formatCoordinate(latitude)},${formatCoordinate(longitude)}`;
  const clean = sanitizeText(label);
  if (clean) out += ` ${clean}`;
  return out;
}

export function encodeContact(displayName, phone) {
  return `${CONTACT_PREFIX}\n${sanitizeText(displayName)}\n${sanitizePhone(phone)}`;
}

export function isStructuredWireToken(text) {
  if (typeof text !== 'string') return false;
  return parseShared(text) !== null
    || text.startsWith(LOCATION_PREFIX)
    || text.startsWith(CONTACT_PREFIX)
    || text.startsWith(STICKER_PREFIX);
}

export function previewText(shared, options = {}) {
  const locationFallback = options.locationFallback || 'Location';
  const stickerLabel = options.stickerLabel || '[Sticker]';
  const contactPrefix = options.contactPrefix || 'Contact: ';
  if (shared.kind === 'location') return shared.label || locationFallback;
  if (shared.kind === 'sticker') return stickerLabel;
  return `${contactPrefix}${shared.displayName}`;
}

// Human clipboard text; never the wire token.
export function copyText(raw) {
  const shared = parseShared(raw);
  if (!shared) return raw == null ? '' : raw;
  if (shared.kind === 'location') {
    const coords = coordinates(shared);
    return shared.label ? `${shared.label} (${coords})` : coords;
  }
  if (shared.kind === 'sticker') return '[Sticker]';
  return `${shared.displayName}, ${shared.phone}`;
}

export function coordinates(location) {
  return `${formatCoordinate(location.latitude)}, ${formatCoordinate(location.longitude)}`;
}

export function isE164(value) {
  if (value == null || value.length < 2 || value.length > MAX_E164_DIGITS + 1 || value.charAt(0) !== '+') {
    return false;
  }
  for (let i = 1; i < value.length; i += 1) {
    if (value[i] < '0' || value[i] > '9') return false;
  }
  return true;
}

// Strip control chars, bidi overrides/isolates and BOM that could spoof display
// order, then trim and clamp. Newlines are removed so a label never breaks the
// one-line wire format.
export function sanitizeText(raw) {
  if (raw == null) return '';
  let out = '';
  for (const ch of String(raw)) {
    const c = ch.codePointAt(0);
    if (c < 0x20 || c === 0x7f || (c >= 0x80 && c <= 0x9f) || isBidiControl(c) || c === 0xfeff
      || c === 0x2028 || c === 0x2029) {
      continue;
    }
    out += ch;
  }
  const clean = out.trim();
  return clean.length > MAX_TEXT_CHARS ? clean.slice(0, MAX_TEXT_CHARS) : clean;
}

function isBidiControl(c) {
  return (c >= 0x202a && c <= 0x202e)
    || (c >= 0x2066 && c <= 0x2069)
    || c === 0x200e || c === 0x200f;
}

// Decimal degrees, at most 6 fraction digits, no trailing zeros; -0 renders 0.
export function formatCoordinate(value) {
  const normalized = value === 0 ? 0 : value;
  let text = normalized.toFixed(6);
  text = text.replace(/0+$/, '');
  if (text.endsWith('.')) text = text.slice(0, -1);
  return text;
}

function sanitizePhone(raw) {
  if (raw == null) return '';
  let out = '';
  for (let i = 0; i < String(raw).length; i += 1) {
    const c = String(raw)[i];
    if (c === '+' && out.length === 0) out += c;
    else if (c >= '0' && c <= '9') out += c;
  }
  return out;
}
// ---- Slippy-map tile math (moved from social-map.js) ----
const TILE = 256;

function fractionalTile(lat, lon, z) {
  const n = 2 ** z;
  const xt = ((lon + 180) / 360) * n;
  const s = Math.sin((Math.max(-85.05112878, Math.min(85.05112878, lat)) * Math.PI) / 180);
  const yt = (0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI)) * n;
  return { xt, yt, n };
}

export function tileFor(lat, lon, z) {
  const { xt, yt, n } = fractionalTile(lat, lon, z);
  const xtile = Math.max(0, Math.min(n - 1, Math.floor(xt)));
  const ytile = Math.max(0, Math.min(n - 1, Math.floor(yt)));
  return { xtile, ytile, px: (xt - xtile) * TILE, py: (yt - ytile) * TILE };
}

export function tilePath(z, x, y) {
  return `/api/social/v1/chat/maps/tiles/${z}/${x}/${y}.png`;
}
