/**
 * Self-contained offline QR code SVG renderer (ISO/IEC 18004, Byte mode).
 * Zero external requests, zero inline styles — safe under strict CSP.
 */

const GF_EXP = new Uint8Array(512);
const GF_LOG = new Uint8Array(256);
(() => {
  let x = 1;
  for (let i = 0; i < 255; i += 1) {
    GF_EXP[i] = x;
    GF_LOG[x] = i;
    x <<= 1;
    if (x & 0x100) {
      x ^= 0x11d;
    }
  }
  for (let i = 255; i < 512; i += 1) {
    GF_EXP[i] = GF_EXP[i - 255];
  }
})();

function gfMul(a, b) {
  if (a === 0 || b === 0) return 0;
  return GF_EXP[GF_LOG[a] + GF_LOG[b]];
}

function rsGeneratorPoly(degree) {
  let poly = [1];
  for (let i = 0; i < degree; i += 1) {
    const next = new Array(poly.length + 1).fill(0);
    const factor = GF_EXP[i];
    for (let j = 0; j < poly.length; j += 1) {
      next[j] ^= poly[j];
      next[j + 1] ^= gfMul(poly[j], factor);
    }
    poly = next;
  }
  return poly;
}

function rsRemainder(data, ecCount) {
  const gen = rsGeneratorPoly(ecCount);
  const res = new Uint8Array(data.length + ecCount);
  res.set(data, 0);
  for (let i = 0; i < data.length; i += 1) {
    const coef = res[i];
    if (coef === 0) continue;
    for (let j = 0; j < gen.length; j += 1) {
      res[i + j] ^= gfMul(gen[j], coef);
    }
  }
  return res.slice(data.length);
}

// ISO/IEC 18004 versions sufficient for NexaChat URLs (up to 84 UTF-8 bytes at level M 15% EC)
const VERSIONS = [
  { version: 3, size: 29, align: 22, blocks: 1, blockData: 44, blockEc: 26, dataBytes: 44, ecBits: 0b00 }, // 3-M (42 byte max)
  { version: 4, size: 33, align: 26, blocks: 2, blockData: 32, blockEc: 18, dataBytes: 64, ecBits: 0b00 }, // 4-M (62 byte max)
  { version: 5, size: 37, align: 30, blocks: 2, blockData: 43, blockEc: 24, dataBytes: 86, ecBits: 0b00 }, // 5-M (84 byte max)
];

function encodeDataBits(bytes, dataBytes) {
  const bits = [];
  const pushBits = (val, len) => {
    for (let i = len - 1; i >= 0; i -= 1) {
      bits.push((val >> i) & 1);
    }
  };
  pushBits(0b0100, 4); // Byte mode
  pushBits(bytes.length, 8);
  for (const b of bytes) {
    pushBits(b, 8);
  }
  const maxBits = dataBytes * 8;
  const termLen = Math.min(4, maxBits - bits.length);
  pushBits(0, termLen);
  while (bits.length % 8 !== 0) {
    bits.push(0);
  }
  const codewords = [];
  for (let i = 0; i < bits.length; i += 8) {
    let val = 0;
    for (let j = 0; j < 8; j += 1) {
      val = (val << 1) | bits[i + j];
    }
    codewords.push(val);
  }
  const pads = [0xec, 0x11];
  let padIdx = 0;
  while (codewords.length < dataBytes) {
    codewords.push(pads[padIdx % 2]);
    padIdx += 1;
  }
  return new Uint8Array(codewords);
}

function formatBits(ecBits, maskId) {
  const data = (ecBits << 3) | maskId;
  let rem = data << 10;
  const poly = 0b10100110111;
  for (let i = 14; i >= 10; i -= 1) {
    if ((rem >> i) & 1) {
      rem ^= poly << (i - 10);
    }
  }
  return ((data << 10) | rem) ^ 0b101010000010010;
}

function interleaveCodewords(data, spec) {
  if (spec.blocks === 1) {
    const ec = rsRemainder(data, spec.blockEc);
    const out = new Uint8Array(data.length + ec.length);
    out.set(data, 0);
    out.set(ec, data.length);
    return out;
  }
  const dataBlocks = [];
  const ecBlocks = [];
  for (let b = 0; b < spec.blocks; b += 1) {
    const start = b * spec.blockData;
    const slice = data.slice(start, start + spec.blockData);
    dataBlocks.push(slice);
    ecBlocks.push(rsRemainder(slice, spec.blockEc));
  }
  const out = new Uint8Array(spec.blocks * (spec.blockData + spec.blockEc));
  let idx = 0;
  for (let i = 0; i < spec.blockData; i += 1) {
    for (let b = 0; b < spec.blocks; b += 1) {
      out[idx++] = dataBlocks[b][i];
    }
  }
  for (let i = 0; i < spec.blockEc; i += 1) {
    for (let b = 0; b < spec.blocks; b += 1) {
      out[idx++] = ecBlocks[b][i];
    }
  }
  return out;
}

function buildMatrix(text) {
  const bytes = new TextEncoder().encode(String(text || ''));
  const spec = VERSIONS.find((v) => bytes.length <= v.dataBytes - 2);
  if (!spec) {
    const maxBytes = VERSIONS[VERSIONS.length - 1].dataBytes - 2;
    throw new RangeError(`QR payload exceeds maximum capacity (${bytes.length} > ${maxBytes} UTF-8 bytes)`);
  }
  const n = spec.size;
  const data = encodeDataBits(bytes, spec.dataBytes);
  const allCodewords = interleaveCodewords(data, spec);

  const isFunc = Array.from({ length: n }, () => new Uint8Array(n));
  const base = Array.from({ length: n }, () => new Uint8Array(n));

  const setFunc = (r, c, val) => {
    if (r < 0 || r >= n || c < 0 || c >= n) return;
    isFunc[r][c] = 1;
    base[r][c] = val ? 1 : 0;
  };

  const drawFinder = (r0, c0) => {
    for (let dr = -1; dr <= 7; dr += 1) {
      for (let dc = -1; dc <= 7; dc += 1) {
        const r = r0 + dr;
        const c = c0 + dc;
        if (r < 0 || r >= n || c < 0 || c >= n) continue;
        const inBox = dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6;
        const dark = inBox && (
          dr === 0 || dr === 6 || dc === 0 || dc === 6
          || (dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4)
        );
        setFunc(r, c, dark);
      }
    }
  };

  drawFinder(0, 0);
  drawFinder(0, n - 7);
  drawFinder(n - 7, 0);

  // Alignment pattern (center at [6, align] -> single interior at (align, align))
  for (let dr = -2; dr <= 2; dr += 1) {
    for (let dc = -2; dc <= 2; dc += 1) {
      const dark = Math.max(Math.abs(dr), Math.abs(dc)) !== 1;
      setFunc(spec.align + dr, spec.align + dc, dark);
    }
  }

  // Timing patterns
  for (let i = 8; i < n - 8; i += 1) {
    const dark = i % 2 === 0;
    setFunc(6, i, dark);
    setFunc(i, 6, dark);
  }

  // Dark module + reserve format info
  setFunc(n - 8, 8, 1);
  for (let i = 0; i < 9; i += 1) {
    if (i !== 6) {
      isFunc[8][i] = 1;
      isFunc[i][8] = 1;
    }
  }
  for (let i = 0; i < 8; i += 1) {
    isFunc[8][n - 1 - i] = 1;
    if (i < 7) isFunc[n - 1 - i][8] = 1;
  }

  // Place data bits (right-to-left zig-zag, skipping col 6)
  let bitIdx = 0;
  const totalBits = allCodewords.length * 8;
  let upward = true;
  for (let right = n - 1; right >= 1; right -= 2) {
    if (right === 6) right = 5;
    for (let step = 0; step < n; step += 1) {
      const r = upward ? n - 1 - step : step;
      for (let dc = 0; dc < 2; dc += 1) {
        const c = right - dc;
        if (isFunc[r][c]) continue;
        let bit = 0;
        if (bitIdx < totalBits) {
          const byteVal = allCodewords[bitIdx >> 3];
          bit = (byteVal >> (7 - (bitIdx & 7))) & 1;
          bitIdx += 1;
        }
        base[r][c] = bit;
      }
    }
    upward = !upward;
  }

  const maskFn = (maskId, r, c) => {
    switch (maskId) {
      case 0: return (r + c) % 2 === 0;
      case 1: return r % 2 === 0;
      case 2: return c % 3 === 0;
      case 3: return (r + c) % 3 === 0;
      case 4: return (Math.floor(r / 2) + Math.floor(c / 3)) % 2 === 0;
      case 5: return ((r * c) % 2 + (r * c) % 3) === 0;
      case 6: return (((r * c) % 2) + ((r * c) % 3)) % 2 === 0;
      default: return (((r + c) % 2) + ((r * c) % 3)) % 2 === 0;
    }
  };

  let bestMask = 0;
  let bestPenalty = Infinity;
  let bestGrid = null;

  for (let maskId = 0; maskId < 8; maskId += 1) {
    const grid = base.map((row, r) => row.map((val, c) => (isFunc[r][c] ? val : (val ^ (maskFn(maskId, r, c) ? 1 : 0)))));
    const fmt = formatBits(spec.ecBits, maskId);
    for (let i = 0; i < 6; i += 1) grid[8][i] = (fmt >> (14 - i)) & 1;
    grid[8][7] = (fmt >> 8) & 1;
    grid[8][8] = (fmt >> 7) & 1;
    grid[7][8] = (fmt >> 6) & 1;
    for (let i = 9; i < 15; i += 1) grid[14 - i][8] = (fmt >> (14 - i)) & 1;
    for (let i = 0; i < 8; i += 1) grid[8][n - 1 - i] = (fmt >> i) & 1;
    for (let i = 0; i < 7; i += 1) grid[n - 1 - i][8] = (fmt >> (14 - i)) & 1;

    const penalty = scorePenalty(grid, n);
    if (penalty < bestPenalty) {
      bestPenalty = penalty;
      bestMask = maskId;
      bestGrid = grid;
    }
  }

  return { size: n, grid: bestGrid, mask: bestMask, version: spec.version };
}

function scorePenalty(grid, n) {
  let score = 0;
  // N1: 5+ consecutive same-color modules in row/col
  for (let r = 0; r < n; r += 1) {
    let runRow = 1;
    let runCol = 1;
    for (let c = 1; c < n; c += 1) {
      if (grid[r][c] === grid[r][c - 1]) runRow += 1;
      else {
        if (runRow >= 5) score += 3 + (runRow - 5);
        runRow = 1;
      }
      if (grid[c][r] === grid[c - 1][r]) runCol += 1;
      else {
        if (runCol >= 5) score += 3 + (runCol - 5);
        runCol = 1;
      }
    }
    if (runRow >= 5) score += 3 + (runRow - 5);
    if (runCol >= 5) score += 3 + (runCol - 5);
  }
  // N2: 2x2 blocks
  for (let r = 0; r < n - 1; r += 1) {
    for (let c = 0; c < n - 1; c += 1) {
      const sum = grid[r][c] + grid[r][c + 1] + grid[r + 1][c] + grid[r + 1][c + 1];
      if (sum === 0 || sum === 4) score += 3;
    }
  }
  return score;
}

function createSvgNode(doc, svgNs, tag) {
  return svgNs && typeof doc.createElementNS === 'function'
    ? doc.createElementNS(svgNs, tag)
    : doc.createElement(tag);
}

export function buildQrSvg(doc, text, ariaLabel) {
  const { size, grid } = buildMatrix(text);
  const quiet = 4;
  const total = size + quiet * 2;
  const svgNs = (typeof doc.querySelector === 'function' && doc.querySelector('svg')?.namespaceURI) || null;
  const svg = createSvgNode(doc, svgNs, 'svg');
  svg.setAttribute('viewBox', `0 0 ${total} ${total}`);
  svg.setAttribute('shape-rendering', 'crispEdges');
  svg.setAttribute('class', 'qr-svg');
  svg.setAttribute('role', 'img');
  svg.setAttribute('aria-label', ariaLabel || text);

  const bg = createSvgNode(doc, svgNs, 'rect');
  bg.setAttribute('width', String(total));
  bg.setAttribute('height', String(total));
  bg.setAttribute('fill', '#fffcff');
  svg.appendChild(bg);

  let d = '';
  for (let r = 0; r < size; r += 1) {
    for (let c = 0; c < size; c += 1) {
      if (grid[r][c]) {
        d += `M${c + quiet},${r + quiet}h1v1h-1z`;
      }
    }
  }
  const path = createSvgNode(doc, svgNs, 'path');
  path.setAttribute('fill', '#1d1b1e');
  path.setAttribute('d', d);
  svg.appendChild(path);
  return svg;
}
