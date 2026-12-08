// Pure slippy-map helpers for the web location thumbnail. No DOM, no Leaflet:
// just the Web Mercator tile math shared conceptually with the Android renderer
// so both place the pin at the same pixel. Node-testable.

const TILE = 256;

// Global fractional tile coordinate for a lat/lon at zoom z.
function fractionalTile(lat, lon, z) {
  const n = 2 ** z;
  const xt = ((lon + 180) / 360) * n;
  const s = Math.sin((Math.max(-85.05112878, Math.min(85.05112878, lat)) * Math.PI) / 180);
  const yt = (0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI)) * n;
  return { xt, yt, n };
}

// { xtile, ytile, px, py } — the tile index plus the point's pixel offset inside
// that tile (0..256), clamped to valid tile range.
export function tileFor(lat, lon, z) {
  const { xt, yt, n } = fractionalTile(lat, lon, z);
  const xtile = Math.max(0, Math.min(n - 1, Math.floor(xt)));
  const ytile = Math.max(0, Math.min(n - 1, Math.floor(yt)));
  return { xtile, ytile, px: (xt - xtile) * TILE, py: (yt - ytile) * TILE };
}

// Same-origin authenticated tile path for the proxy (consumed via a blob URL,
// because a raw <img> cannot carry the Bearer header).
export function tilePath(z, x, y) {
  return `/api/social/v1/chat/maps/tiles/${z}/${x}/${y}.png`;
}
