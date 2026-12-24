// A small QR encoder for the "add your phone" link: byte mode, error correction
// level L, versions 1 to 9. Follows ISO/IEC 18004.
const capacity = [0, 17, 32, 53, 78, 106, 134, 154, 192, 230];
// [error correction codewords per block, block data lengths]
const blocks = [
  [],
  [7, [19]],
  [10, [34]],
  [15, [55]],
  [20, [80]],
  [26, [108]],
  [18, [68, 68]],
  [20, [78, 78]],
  [24, [97, 97]],
  [30, [116, 116]],
];
const centers = [[], [], [6, 18], [6, 22], [6, 26], [6, 30], [6, 34], [6, 22, 38], [6, 24, 42], [6, 26, 46]];

const exp = new Uint8Array(512),
  log = new Uint8Array(256);
for (let i = 0, x = 1; i < 255; i++) {
  exp[i] = exp[i + 255] = x;
  log[x] = i;
  x = (x << 1) ^ (x & 128 ? 285 : 0);
}
const mul = (a, b) => (a && b ? exp[log[a] + log[b]] : 0);
function remainder(data, degree) {
  let poly = [1];
  for (let i = 0; i < degree; i++) {
    const next = Array(poly.length + 1).fill(0);
    poly.forEach((c, j) => {
      next[j] ^= c;
      next[j + 1] ^= mul(c, exp[i]);
    });
    poly = next;
  }
  const rest = [...data, ...Array(degree).fill(0)];
  for (let i = 0; i < data.length; i++) {
    const lead = rest[i];
    if (lead) poly.forEach((c, j) => (rest[i + j] ^= mul(c, lead)));
  }
  return rest.slice(data.length);
}

function codewords(bytes, version) {
  const [degree, lengths] = blocks[version];
  const total = lengths.reduce((a, b) => a + b);
  const bits = [];
  const put = (value, count) => {
    for (let i = count - 1; i >= 0; i--) bits.push((value >> i) & 1);
  };
  put(4, 4);
  put(bytes.length, 8);
  for (const b of bytes) put(b, 8);
  put(0, Math.min(4, total * 8 - bits.length));
  while (bits.length % 8) bits.push(0);
  const data = [];
  for (let i = 0; i < bits.length; i += 8) data.push(parseInt(bits.slice(i, i + 8).join(''), 2));
  for (let pad = 0xec; data.length < total; pad ^= 0xec ^ 0x11) data.push(pad);
  let at = 0;
  const parts = lengths.map((n) => data.slice(at, (at += n)));
  const checks = parts.map((p) => remainder(p, degree));
  const out = [];
  for (let i = 0; i < lengths[0]; i++) for (const p of parts) out.push(p[i]);
  for (let i = 0; i < degree; i++) for (const c of checks) out.push(c[i]);
  return out;
}

const masks = [
  (r, c) => (r + c) % 2 === 0,
  (r) => r % 2 === 0,
  (r, c) => c % 3 === 0,
  (r, c) => (r + c) % 3 === 0,
  (r, c) => (Math.floor(r / 2) + Math.floor(c / 3)) % 2 === 0,
  (r, c) => ((r * c) % 2) + ((r * c) % 3) === 0,
  (r, c) => (((r * c) % 2) + ((r * c) % 3)) % 2 === 0,
  (r, c) => (((r + c) % 2) + ((r * c) % 3)) % 2 === 0,
];
function penalty(grid) {
  const n = grid.length;
  let score = 0,
    dark = 0;
  const lines = [...grid, ...grid.map((_, i) => grid.map((row) => row[i]))];
  for (const line of lines) {
    for (let i = 0, run = 1; i < n; i++, run++) {
      if (line[i] !== line[i + 1]) {
        if (run >= 5) score += run - 2;
        run = 0;
      }
    }
    const text = line.map(Number).join('');
    for (const pattern of ['10111010000', '00001011101'])
      for (let i = text.indexOf(pattern); i >= 0; i = text.indexOf(pattern, i + 1)) score += 40;
  }
  for (let r = 0; r < n; r++)
    for (let c = 0; c < n; c++) {
      dark += grid[r][c];
      if (r && c && grid[r][c] === grid[r - 1][c] && grid[r][c] === grid[r][c - 1] && grid[r][c] === grid[r - 1][c - 1])
        score += 3;
    }
  return score + 10 * Math.floor(Math.abs((dark * 20) / (n * n) - 10));
}

export function qr(text) {
  const bytes = new TextEncoder().encode(text);
  const version = capacity.findIndex((max) => max >= bytes.length);
  if (version < 1) throw Error('Text too long');
  const n = version * 4 + 17;
  const grid = Array.from({ length: n }, () => Array(n).fill(0));
  const fixed = Array.from({ length: n }, () => Array(n).fill(false));
  const set = (r, c, v) => {
    if (r < 0 || c < 0 || r >= n || c >= n) return;
    grid[r][c] = v ? 1 : 0;
    fixed[r][c] = true;
  };
  for (let i = 0; i < n; i++) {
    set(6, i, i % 2 === 0);
    set(i, 6, i % 2 === 0);
  }
  for (const [y, x] of [
    [3, 3],
    [3, n - 4],
    [n - 4, 3],
  ])
    for (let r = -4; r <= 4; r++)
      for (let c = -4; c <= 4; c++) {
        const ring = Math.max(Math.abs(r), Math.abs(c));
        set(y + r, x + c, ring !== 2 && ring !== 4);
      }
  for (const y of centers[version])
    for (const x of centers[version]) {
      if (fixed[y][x] && (y !== 6 || x !== 6) && (y < 9 || y > n - 9) && (x < 9 || x > n - 9)) continue;
      if ((y === 6 && x === 6) || (y === 6 && x === n - 7) || (y === n - 7 && x === 6)) continue;
      for (let r = -2; r <= 2; r++)
        for (let c = -2; c <= 2; c++) set(y + r, x + c, Math.max(Math.abs(r), Math.abs(c)) !== 1);
    }
  const format = (mask) => {
    const value = (1 << 3) | mask; // level L is 01
    let rest = value << 10;
    for (let i = 14; i >= 10; i--) if ((rest >> i) & 1) rest ^= 0x537 << (i - 10);
    const bits = ((value << 10) | rest) ^ 0x5412;
    const bit = (i) => (bits >> i) & 1;
    for (let i = 0; i <= 5; i++) set(i, 8, bit(i));
    set(7, 8, bit(6));
    set(8, 8, bit(7));
    set(8, 7, bit(8));
    for (let i = 9; i < 15; i++) set(8, 14 - i, bit(i));
    for (let i = 0; i < 8; i++) set(8, n - 1 - i, bit(i));
    for (let i = 8; i < 15; i++) set(n - 15 + i, 8, bit(i));
    set(n - 8, 8, 1);
  };
  format(0);
  if (version >= 7) {
    let rest = version << 12;
    for (let i = 17; i >= 12; i--) if ((rest >> i) & 1) rest ^= 0x1f25 << (i - 12);
    const bits = (version << 12) | rest;
    for (let i = 0; i < 18; i++) {
      const v = (bits >> i) & 1;
      set(Math.floor(i / 3), n - 11 + (i % 3), v);
      set(n - 11 + (i % 3), Math.floor(i / 3), v);
    }
  }
  const words = codewords(bytes, version);
  let at = 0;
  for (let right = n - 1, up = true; right > 0; right -= 2, up = !up) {
    if (right === 6) right = 5;
    for (let i = 0; i < n; i++) {
      const r = up ? n - 1 - i : i;
      for (const c of [right, right - 1]) {
        if (fixed[r][c]) continue;
        grid[r][c] = at < words.length * 8 ? (words[at >> 3] >> (7 - (at & 7))) & 1 : 0;
        at++;
      }
    }
  }
  let best;
  masks.forEach((test, mask) => {
    format(mask);
    const view = grid.map((row, r) => row.map((v, c) => (fixed[r][c] ? v : v ^ (test(r, c) ? 1 : 0))));
    const score = penalty(view);
    if (!best || score < best.score) best = { score, view };
  });
  return best.view;
}

export function qrImage(text) {
  const grid = qr(text);
  const edge = grid.length + 8;
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  svg.setAttribute('viewBox', `0 0 ${edge} ${edge}`);
  svg.setAttribute('class', 'qr');
  svg.setAttribute('role', 'img');
  svg.setAttribute('aria-label', 'QR code with the link');
  const path = document.createElementNS(ns, 'path');
  path.setAttribute('d', grid.flatMap((row, r) => row.map((v, c) => (v ? `M${c + 4} ${r + 4}h1v1h-1z` : ''))).join(''));
  svg.append(path);
  return svg;
}
