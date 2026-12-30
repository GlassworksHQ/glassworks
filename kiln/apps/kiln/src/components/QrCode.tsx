'use client';
// Zero-dependency ISO/IEC 18004 QR code SVG renderer (byte mode, EC level L, versions 1-6, up to 134 UTF-8 bytes).
// Renders strictly with brand tokens (var(--s-fg) quiet zone, var(--night) modules) so it stays camera-scannable
// in both light and dark themes with zero literal colours (test/no-hex.test.ts).

interface VersionSpec {
  version: number;
  size: number;
  totalData: number;
  blocks: number;
  ecPerBlock: number;
  align?: number;
}

const VERSIONS: readonly VersionSpec[] = [
  { version: 1, size: 21, totalData: 19, blocks: 1, ecPerBlock: 7 },
  { version: 2, size: 25, totalData: 34, blocks: 1, ecPerBlock: 10, align: 18 },
  { version: 3, size: 29, totalData: 55, blocks: 1, ecPerBlock: 15, align: 22 },
  { version: 4, size: 33, totalData: 80, blocks: 1, ecPerBlock: 20, align: 26 },
  { version: 5, size: 37, totalData: 108, blocks: 1, ecPerBlock: 26, align: 30 },
  { version: 6, size: 41, totalData: 136, blocks: 2, ecPerBlock: 18, align: 34 },
];

// GF(256) with primitive polynomial x^8 + x^4 + x^3 + x^2 + 1 (0x11d)
const GF_EXP = new Uint8Array(512);
const GF_LOG = new Uint8Array(256);

function byteAt(arr: Uint8Array | readonly number[], i: number): number {
  return arr.at(i) ?? 0;
}

{
  let x = 1;
  for (let i = 0; i < 255; i++) {
    GF_EXP[i] = x;
    GF_LOG[x] = i;
    x <<= 1;
    if (x & 0x100) x ^= 0x11d;
  }
  for (let i = 255; i < 512; i++) GF_EXP[i] = byteAt(GF_EXP, i - 255);
}

function gfMul(a: number, b: number): number {
  return a === 0 || b === 0 ? 0 : byteAt(GF_EXP, byteAt(GF_LOG, a) + byteAt(GF_LOG, b));
}

function rsGenerator(degree: number): Uint8Array {
  let poly = new Uint8Array([1]);
  for (let i = 0; i < degree; i++) {
    const next = new Uint8Array(poly.length + 1);
    const factor = byteAt(GF_EXP, i);
    for (let j = 0; j < poly.length; j++) {
      const p = byteAt(poly, j);
      next[j] = byteAt(next, j) ^ p;
      next[j + 1] = byteAt(next, j + 1) ^ gfMul(p, factor);
    }
    poly = next;
  }
  return poly;
}

function rsEncode(data: Uint8Array, ecCount: number): Uint8Array {
  const gen = rsGenerator(ecCount);
  const rem = new Uint8Array(ecCount);
  for (let i = 0; i < data.length; i++) {
    const factor = byteAt(data, i) ^ byteAt(rem, 0);
    for (let j = 0; j < ecCount - 1; j++) rem[j] = byteAt(rem, j + 1);
    rem[ecCount - 1] = 0;
    if (factor !== 0) {
      for (let j = 0; j < ecCount; j++) {
        rem[j] = byteAt(rem, j) ^ gfMul(byteAt(gen, j + 1), factor);
      }
    }
  }
  return rem;
}

function formatBits(mask: number): number {
  // EC Level L = 0b01
  const data = (0b01 << 3) | mask;
  let rem = data << 10;
  for (let i = 14; i >= 10; i--) {
    if ((rem >> i) & 1) rem ^= 0x537 << (i - 10);
  }
  return ((data << 10) | rem) ^ 0x5412;
}

function maskBit(mask: number, r: number, c: number): boolean {
  switch (mask) {
    case 0: return (r + c) % 2 === 0;
    case 1: return r % 2 === 0;
    case 2: return c % 3 === 0;
    case 3: return (r + c) % 3 === 0;
    case 4: return (Math.floor(r / 2) + Math.floor(c / 3)) % 2 === 0;
    case 5: return ((r * c) % 2) + ((r * c) % 3) === 0;
    case 6: return (((r * c) % 2) + ((r * c) % 3)) % 2 === 0;
    default: return (((r + c) % 2) + ((r * c) % 3)) % 2 === 0;
  }
}

function penalty(grid: Uint8Array, size: number): number {
  let score = 0;
  const at = (r: number, c: number) => byteAt(grid, r * size + c);
  // Rule 1: adjacent same-color runs >= 5
  for (let r = 0; r < size; r++) {
    let run = 1;
    for (let c = 1; c < size; c++) {
      if (at(r, c) === at(r, c - 1)) run++;
      else { if (run >= 5) score += 3 + (run - 5); run = 1; }
    }
    if (run >= 5) score += 3 + (run - 5);
  }
  for (let c = 0; c < size; c++) {
    let run = 1;
    for (let r = 1; r < size; r++) {
      if (at(r, c) === at(r - 1, c)) run++;
      else { if (run >= 5) score += 3 + (run - 5); run = 1; }
    }
    if (run >= 5) score += 3 + (run - 5);
  }
  // Rule 2: 2x2 same-color blocks
  for (let r = 0; r < size - 1; r++) {
    for (let c = 0; c < size - 1; c++) {
      const v = at(r, c);
      if (v === at(r, c + 1) && v === at(r + 1, c) && v === at(r + 1, c + 1)) score += 3;
    }
  }
  // Rule 4: dark ratio balance
  let dark = 0;
  for (const cell of grid) dark += cell;
  const pct = Math.abs((dark * 100) / grid.length - 50);
  score += Math.floor(pct / 5) * 10;
  return score;
}

export function encodeQr(text: string): { size: number; modules: Uint8Array } | null {
  const bytes = new TextEncoder().encode(text);
  // Byte mode needs 4 (mode) + 8 (len) = 12 bits + 8*N bits <= totalData*8 => N <= totalData - 2
  const spec = VERSIONS.find((v) => bytes.length <= v.totalData - 2);
  if (!spec) return null;

  // Build data bitstream
  const bits: number[] = [];
  const push = (val: number, count: number) => {
    for (let i = count - 1; i >= 0; i--) bits.push((val >> i) & 1);
  };
  push(0b0100, 4);
  push(bytes.length, 8);
  for (const b of bytes) push(b, 8);
  const maxBits = spec.totalData * 8;
  for (let i = 0; i < 4 && bits.length < maxBits; i++) bits.push(0);
  while (bits.length % 8 !== 0) bits.push(0);
  const data = new Uint8Array(spec.totalData);
  for (let i = 0; i < bits.length / 8; i++) {
    let byte = 0;
    for (let b = 0; b < 8; b++) byte = (byte << 1) | byteAt(bits, i * 8 + b);
    data[i] = byte;
  }
  for (let i = bits.length / 8, pad = 0; i < spec.totalData; i++, pad++) {
    data[i] = pad % 2 === 0 ? 0xec : 0x11;
  }

  // Split into blocks & compute Reed-Solomon EC codewords
  const blockLen = spec.totalData / spec.blocks;
  const dataBlocks: Uint8Array[] = [];
  const ecBlocks: Uint8Array[] = [];
  for (let b = 0; b < spec.blocks; b++) {
    const slice = data.subarray(b * blockLen, (b + 1) * blockLen);
    dataBlocks.push(slice);
    ecBlocks.push(rsEncode(slice, spec.ecPerBlock));
  }
  const codewords: number[] = [];
  for (let i = 0; i < blockLen; i++) {
    for (const block of dataBlocks) codewords.push(byteAt(block, i));
  }
  for (let i = 0; i < spec.ecPerBlock; i++) {
    for (const block of ecBlocks) codewords.push(byteAt(block, i));
  }

  const size = spec.size;
  const base = new Uint8Array(size * size);
  const fixed = new Uint8Array(size * size);
  const setFixed = (r: number, c: number, dark: boolean) => {
    if (r < 0 || c < 0 || r >= size || c >= size) return;
    base[r * size + c] = dark ? 1 : 0;
    fixed[r * size + c] = 1;
  };

  // Finder patterns + separators
  const drawFinder = (tr: number, tc: number) => {
    for (let dr = -1; dr <= 7; dr++) {
      for (let dc = -1; dc <= 7; dc++) {
        const inside = dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6;
        const border = dr === 0 || dr === 6 || dc === 0 || dc === 6;
        const center = dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4;
        setFixed(tr + dr, tc + dc, inside && (border || center));
      }
    }
  };
  drawFinder(0, 0);
  drawFinder(0, size - 7);
  drawFinder(size - 7, 0);

  // Alignment pattern (V2..V6 have a single center at [align, align])
  if (spec.align !== undefined) {
    const a = spec.align;
    for (let dr = -2; dr <= 2; dr++) {
      for (let dc = -2; dc <= 2; dc++) {
        const dark = Math.max(Math.abs(dr), Math.abs(dc)) !== 1;
        setFixed(a + dr, a + dc, dark);
      }
    }
  }

  // Timing patterns
  for (let i = 8; i < size - 8; i++) {
    setFixed(6, i, i % 2 === 0);
    setFixed(i, 6, i % 2 === 0);
  }

  // Dark module & reserve format areas
  setFixed(size - 8, 8, true);
  for (let i = 0; i < 9; i++) {
    if (!fixed[8 * size + i]) fixed[8 * size + i] = 1;
    if (!fixed[i * size + 8]) fixed[i * size + 8] = 1;
  }
  for (let i = size - 8; i < size; i++) {
    fixed[8 * size + i] = 1;
    fixed[i * size + 8] = 1;
  }

  // Place codeword bits in zigzag order
  const raw = new Uint8Array(base);
  let bitIdx = 0;
  const totalBits = codewords.length * 8;
  let upward = true;
  for (let col = size - 1; col > 0; col -= 2) {
    if (col === 6) col--;
    for (let step = 0; step < size; step++) {
      const r = upward ? size - 1 - step : step;
      for (let dc = 0; dc < 2; dc++) {
        const c = col - dc;
        if (fixed[r * size + c]) continue;
        const v = bitIdx < totalBits ? (byteAt(codewords, bitIdx >> 3) >> (7 - (bitIdx & 7))) & 1 : 0;
        raw[r * size + c] = v;
        bitIdx++;
      }
    }
    upward = !upward;
  }

  // Try all 8 masks and keep the lowest-penalty grid
  let bestGrid = raw;
  let bestScore = Number.POSITIVE_INFINITY;
  for (let mask = 0; mask < 8; mask++) {
    const candidate = new Uint8Array(raw);
    for (let r = 0; r < size; r++) {
      for (let c = 0; c < size; c++) {
        if (!fixed[r * size + c] && maskBit(mask, r, c)) {
          const idx = r * size + c;
          candidate[idx] = byteAt(candidate, idx) ^ 1;
        }
      }
    }
    const fmt = formatBits(mask);
    const fmtBit = (i: number) => (fmt >> i) & 1;
    // Strip 1 (around top-left finder)
    const tlCoords: readonly [number, number][] = [
      [8, 0], [8, 1], [8, 2], [8, 3], [8, 4], [8, 5], [8, 7], [8, 8],
      [7, 8], [5, 8], [4, 8], [3, 8], [2, 8], [1, 8], [0, 8],
    ];
    for (const [i, [r, c]] of tlCoords.entries()) {
      candidate[r * size + c] = fmtBit(14 - i);
    }
    // Strip 2 (bottom-left vertical + top-right horizontal)
    for (let i = 0; i < 7; i++) candidate[(size - 1 - i) * size + 8] = fmtBit(14 - i);
    for (let i = 0; i < 8; i++) candidate[8 * size + (size - 8 + i)] = fmtBit(7 - i);

    const score = penalty(candidate, size);
    if (score < bestScore) {
      bestScore = score;
      bestGrid = candidate;
    }
  }

  return { size, modules: bestGrid };
}

export function QrCode({ value, size = 104, label }: { value: string; size?: number; label: string }) {
  const qr = encodeQr(value);
  if (!qr) return null;
  const quiet = 4;
  const view = qr.size + quiet * 2;
  const parts: string[] = [];
  for (let r = 0; r < qr.size; r++) {
    for (let c = 0; c < qr.size; c++) {
      if (qr.modules[r * qr.size + c]) {
        parts.push(`${'M'}${c + quiet} ${r + quiet}h1v1h-1z`);
      }
    }
  }
  return (
    <svg
      width={size}
      height={size}
      viewBox={`0 0 ${view} ${view}`}
      shapeRendering="crispEdges"
      role="img"
      aria-label={label}
      style={{ display: 'block', borderRadius: 10 }}
    >
      <rect width={view} height={view} fill="var(--s-fg)" />
      <path d={parts.join('')} fill="var(--night)" />
    </svg>
  );
}
