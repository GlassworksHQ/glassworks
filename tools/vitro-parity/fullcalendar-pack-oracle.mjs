#!/usr/bin/env node
// FullCalendar 7.1.5's pixel-limited day-grid week packer (`buildPixelLimitedLayout`), run directly from HA's pinned
// frontend bundle to generate the oracle JSON checked by CalendarWeekPackingOracleTest.kt (cards/CalendarWeekPacking.kt,
// #3475).
//
// FullCalendar packs a desktop month week by placing segments on levels, spilling overflowing segments into a repack
// worklist that reserves space for "+N more" links and slices multi-day bars across crowded days so their remaining days
// move up into free levels. Extracting and running the pinned bundle's own packer on hand-crafted edge cases plus 300
// seeded random weeks lets CalendarWeekPackingOracleTest verify Vitro's Kotlin port bit-for-bit against upstream on each
// frontend update.
//
// `narrow` has weeks of HA's narrow month (#3866): bars first, then dots, in strict order, and heights as its CSS sets
// them (a dot 3 px, the last one on the page in its day 9). FullCalendar measures what it drew and packs again until
// nothing changes, so these run its packer the same way (`settle`).
//
// Touches: reads the harness's pinned frontend (tools/vitro-parity/frontend_pin.py fetches it into
// ~/.cache/glassworks-perf on first use) in a Node `vm` sandbox and writes
// engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/calendar/fullcalendar-pack-oracle.json.
// No browser, no network beyond the pin, no Home Assistant, no device.
//
//   node tools/vitro-parity/fullcalendar-pack-oracle.mjs
//   node tools/vitro-parity/fullcalendar-pack-oracle.mjs --check
import { execFileSync } from 'node:child_process';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import vm from 'node:vm';

const HERE = dirname(fileURLToPath(import.meta.url));
const ROOT = join(HERE, '..', '..');
const OUT = join(ROOT, 'engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/calendar/fullcalendar-pack-oracle.json');
const CHUNK_FINDER = join(HERE, 'lib/frontend_chunk.py');

const FULLCALENDAR_VERSION = '7.1.5';
const SEED = 0x3475cafe;
const SEG_H = 24.19;
const LINK_H = 20.0;
const RANDOM_WEEKS = 300;
const NARROW_SEED = 0x3866cafe;
const NARROW_WEEKS = 300;
const NARROW_BARS = [21.93, 23.53];
const NARROW_LINKS = [22.0, 26.0];
const DOT_H = 3;
const LAST_DOT_H = 9;
const FIRST_LEVELS = 8; // ceil(150 / 20): the levels FullCalendar looks at before it has measured an event
const MAX_PASSES = 12;
const ROOMS = [22.0, 35.0, 46.5, 50.0, 69.0, 74.0, 95.0, 120.0, 160.0];

const HAND_CASES = [
  {
    name: 'issue-3475-mon-overflow-tue-wed-free',
    room: 46.5,
    segs: [
      { start: 0, end: 2, isStart: true, isEnd: true },
      { start: 0, end: 2, isStart: true, isEnd: true },
      { start: 1, end: 4, isStart: true, isEnd: true },
    ],
  },
  {
    name: 'bar-split-around-middle-morelink',
    room: 46.5,
    segs: [
      { start: 2, end: 3, isStart: true, isEnd: true },
      { start: 2, end: 3, isStart: true, isEnd: true },
      { start: 0, end: 7, isStart: false, isEnd: false },
    ],
  },
  {
    name: 'bar-split-across-two-levels',
    room: 60.0,
    segs: [
      { start: 0, end: 4, isStart: true, isEnd: true },
      { start: 1, end: 7, isStart: true, isEnd: true },
      { start: 3, end: 4, isStart: true, isEnd: true },
      { start: 3, end: 4, isStart: true, isEnd: true },
    ],
  },
  {
    name: 'zero-room-all-hidden',
    room: 10.0,
    segs: [
      { start: 0, end: 3, isStart: true, isEnd: true },
      { start: 2, end: 5, isStart: true, isEnd: true },
    ],
  },
];

/** Locates and loads FullCalendar's pixel-limited packer and slice-key helper from the pinned frontend chunk. */
function loadPacker() {
  const src = execFileSync(
    'python3',
    [CHUNK_FINDER, 'eventSlicing', 'placementSliceLevels', ':slice'],
    { encoding: 'utf8', maxBuffer: 64 * 1024 * 1024 },
  );
  const startMatch = src.match(/function [a-zA-Z_$][\w$]*\(([a-zA-Z_$][\w$]*),([a-zA-Z_$][\w$]*)\)\{return \1\.start<\2\.end&&\2\.start<\1\.end\}/);
  if (!startMatch) throw new Error('could not locate FullCalendar span-overlap helper');
  const start = startMatch.index;
  const endMatch = src.slice(start).match(/const [a-zA-Z_$][\w$]*=[a-zA-Z_$][\w$]*\(150,[a-zA-Z_$][\w$]*\);/);
  if (!endMatch) throw new Error('could not locate end of FullCalendar packer block');
  const block = src.slice(start, start + endMatch.index);

  // Locate the 7-argument pixel-limited packer and the slice-key formatter by body signature (resilient to minifier renames).
  const bodyAt = (braceIdx) => {
    let depth = 0;
    for (let i = braceIdx; i < block.length; i++) {
      if (block[i] === '{') depth++;
      else if (block[i] === '}' && --depth === 0) return block.slice(braceIdx, i + 1);
    }
    return '';
  };
  let packName = null;
  let keyName = null;
  for (const m of block.matchAll(/function ([a-zA-Z_$][\w$]*)\(([^)]*)\)\{/g)) {
    const body = bodyAt(m.index + m[0].length - 1);
    const params = m[2].split(',').filter(Boolean).length;
    if (params === 7 && body.includes('placementSliceLevels') && body.includes('sliceCoords')) packName = m[1];
    if (params === 1 && body.includes(':slice') && body.includes('sourceSeg.key')) keyName = m[1];
  }
  if (!packName || !keyName) throw new Error(`could not identify packer (${packName}) and slice-key (${keyName}) functions`);

  // Bind the chunk's flatten helper (`(0,mod.fn)(arr)` -> `arr.flat()`).
  const sandbox = { exports: {} };
  const flattenRefs = [...block.matchAll(/\(0,([a-zA-Z_$][\w$]*)\.([a-zA-Z_$][\w$]*)\)/g)];
  for (const [, mod, fn] of flattenRefs) {
    if (!sandbox[mod]) sandbox[mod] = {};
    sandbox[mod][fn] = (arr) => arr.flat();
  }
  vm.runInNewContext(`${block}\nexports.pack = ${packName}; exports.sliceKey = ${keyName};`, sandbox);
  return sandbox.exports;
}

function runFc({ pack, sliceKey }, cols, segs, segHeight, maxHeight, moreLinkHeight) {
  const fcSegs = segs.map((s, idx) => ({
    key: String(idx),
    orderIndex: idx,
    start: s.start,
    end: s.end,
    isStart: s.isStart,
    isEnd: s.isEnd,
  }));
  const heightMap = new Map();
  for (const seg of fcSegs) {
    heightMap.set(seg.key, segHeight);
    for (let c = seg.start; c < seg.end; c++) heightMap.set(`${seg.key}:${c}:slice`, segHeight);
  }
  const cap = Math.max(8, Math.max(1, Math.ceil(maxHeight / segHeight)));
  const res = pack(fcSegs, false, true, heightMap, maxHeight, cap, moreLinkHeight);
  const visible = [];
  const contentHeights = Array(cols).fill(0);
  for (const lvl of res.sliceLevels) {
    for (const s of lvl) {
      const k = sliceKey(s);
      if (!res.sliceCoords.has(k)) continue;
      const top = res.sliceCoords.get(k);
      visible.push({
        orderIndex: s.sourceSeg.orderIndex,
        start: s.start,
        end: s.end,
        isStart: s.isStart,
        isEnd: s.isEnd,
        level: Math.round(top / segHeight),
      });
      for (let c = s.start; c < s.end; c++) contentHeights[c] = Math.max(contentHeights[c], top + segHeight);
    }
  }
  const hiddenCounts = Array(cols).fill(0);
  for (const s of res.hiddenSlices) {
    for (let c = s.start; c < s.end; c++) hiddenCounts[c]++;
  }
  const shownLevels = contentHeights.map((h) => Math.round(h / segHeight));
  return { visible, hiddenCounts, shownLevels };
}

/** Each element on the page as HA's narrow month sizes it. */
function measure(slices, sliceKey, bar) {
  const lastDot = new Map();
  for (const s of slices) {
    if (s.sourceSeg.isDot) lastDot.set(s.start, Math.max(lastDot.get(s.start) ?? -1, s.sourceSeg.orderIndex));
  }
  const heights = new Map();
  for (const s of slices) {
    const dot = lastDot.get(s.start) === s.sourceSeg.orderIndex ? LAST_DOT_H : DOT_H;
    heights.set(sliceKey(s), s.sourceSeg.isDot ? dot : bar);
  }
  return heights;
}

/** Packs, measures what that put on the page and packs again, as FullCalendar's row does, until nothing changes. */
function settle({ pack, sliceKey }, segs, bar, room, link) {
  const fcSegs = segs.map((s, idx) => ({ ...s, key: String(idx), orderIndex: idx }));
  let heights = new Map();
  let levels = FIRST_LEVELS;
  for (let pass = 0; pass < MAX_PASSES; pass++) {
    const res = pack(fcSegs, true, true, heights, room, levels, link);
    const next = measure(res.renderSlices, sliceKey, bar);
    const nextLevels = Math.max(levels, Math.ceil(room / Math.min(...next.values())));
    const same = next.size === heights.size && [...next].every(([k, h]) => heights.get(k) === h);
    if (same && nextLevels === levels) return { res, heights };
    heights = next;
    levels = nextLevels;
  }
  return null;
}

function runNarrow(packer, cols, segs, bar, room, link) {
  const settled = settle(packer, segs, bar, room, link);
  if (!settled) return null;
  const { res, heights } = settled;
  const visible = [];
  const contentHeights = Array(cols).fill(0);
  for (const s of res.sliceLevels.flat()) {
    const key = packer.sliceKey(s);
    const top = res.sliceCoords.get(key);
    if (top === undefined) continue;
    visible.push([s.sourceSeg.orderIndex, s.start, s.end, s.isStart, s.isEnd, round(top)]);
    for (let c = s.start; c < s.end; c++) contentHeights[c] = Math.max(contentHeights[c], round(top + heights.get(key)));
  }
  const hiddenCounts = Array(cols).fill(0);
  for (const s of res.hiddenSlices) {
    for (let c = s.start; c < s.end; c++) hiddenCounts[c]++;
  }
  return { visible, hiddenCounts, contentHeights };
}

const round = (x) => Math.round(x * 1000) / 1000;

function buildNarrowCases(packer) {
  const bar = (start, end) => ({ start, end, isStart: true, isEnd: true, isDot: false });
  const dots = (day, n) => Array.from({ length: n }, () => ({ start: day, end: day + 1, isStart: true, isEnd: true, isDot: true }));
  const cases = [
    { name: 'issue-3866-one-bar-fits', bar: 21.93, link: 22, room: 44.5, segs: [bar(0, 4), bar(0, 2), bar(0, 1), bar(3, 7)] },
    { name: 'dots-that-fit-to-the-last-px', bar: 21.93, link: 22, room: 39.93, segs: [bar(0, 2), ...dots(1, 4)] },
    { name: 'dots-a-px-too-many', bar: 21.93, link: 22, room: 38.93, segs: [bar(0, 2), ...dots(1, 4)] },
    { name: 'some-of-a-days-dots', bar: 21.93, link: 22, room: 60, segs: [...dots(2, 24)] },
    { name: 'more-dots-than-the-first-levels', bar: 21.93, link: 22, room: 60, segs: [...dots(2, 12), ...dots(4, 1)] },
  ];
  const rand = mulberry32(NARROW_SEED);
  const randInt = (lo, hi) => lo + Math.floor(rand() * (hi - lo + 1));
  for (let n = 0; n < NARROW_WEEKS; n++) {
    const segs = [];
    for (let k = randInt(0, 9); k > 0; k--) {
      const start = randInt(0, 6);
      const end = rand() < 0.35 ? start + 1 : randInt(start + 1, 7);
      segs.push({ start, end, isStart: start > 0 || rand() < 0.7, isEnd: end < 7 || rand() < 0.7, isDot: false });
    }
    segs.sort((a, b) => a.start - b.start || b.end - a.end);
    for (let day = 0; day < 7; day++) if (rand() < 0.5) segs.push(...dots(day, rand() < 0.15 ? randInt(9, 20) : randInt(1, 6)));
    if (!segs.length) continue;
    cases.push({
      name: `narrow-${n}`, bar: NARROW_BARS[randInt(0, 1)], link: NARROW_LINKS[randInt(0, 1)], room: round(5 + rand() * 115), segs,
    });
  }
  return cases.flatMap((c) => {
    const expected = runNarrow(packer, 7, c.segs, c.bar, c.room, c.link);
    if (!expected) {
      console.error(`${c.name}: FullCalendar goes on packing it, left out`);
      return [];
    }
    return [{ ...c, segs: c.segs.map((s) => [s.start, s.end, s.isStart, s.isEnd, s.isDot]), expected }];
  });
}

function mulberry32(seed) {
  let state = seed >>> 0;
  return () => {
    state |= 0;
    state = (state + 0x6d2b79f5) | 0;
    let t = Math.imul(state ^ (state >>> 15), 1 | state);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

function buildCases(packer) {
  const cases = [];
  for (const h of HAND_CASES) {
    cases.push({
      name: h.name,
      cols: 7,
      segHeight: SEG_H,
      maxHeight: h.room,
      moreLinkHeight: LINK_H,
      segs: h.segs,
      expected: runFc(packer, 7, h.segs, SEG_H, h.room, LINK_H),
    });
  }
  const rand = mulberry32(SEED);
  const randInt = (lo, hi) => lo + Math.floor(rand() * (hi - lo + 1));
  for (let n = 0; n < RANDOM_WEEKS; n++) {
    const count = randInt(1, 14);
    const segs = [];
    for (let k = 0; k < count; k++) {
      const startCol = randInt(0, 6);
      const maxLen = 7 - startCol;
      const len = maxLen === 1 || rand() < 0.45 ? 1 : randInt(2, maxLen);
      segs.push({
        start: startCol,
        end: startCol + len,
        isStart: startCol > 0 || rand() < 0.7,
        isEnd: startCol + len < 7 || rand() < 0.7,
      });
    }
    segs.sort((a, b) => a.start - b.start || (b.end - b.start) - (a.end - a.start));
    const room = ROOMS[randInt(0, ROOMS.length - 1)];
    cases.push({
      name: `rand-${n}`,
      cols: 7,
      segHeight: SEG_H,
      maxHeight: room,
      moreLinkHeight: LINK_H,
      segs,
      expected: runFc(packer, 7, segs, SEG_H, room, LINK_H),
    });
  }
  return cases;
}

function main() {
  if (process.env.GW_PERF_FRONTEND) {
    console.error('GW_PERF_FRONTEND is set: fullcalendar-pack-oracle.mjs reads the pinned frontend only (unset it)');
    process.exit(2);
  }
  const check = process.argv.includes('--check');
  const FRONTEND_VERSION = execFileSync('python3', [join(HERE, 'frontend_pin.py'), '--version'], { encoding: 'utf8' }).trim();
  const packer = loadPacker();
  const cases = buildCases(packer);
  const narrow = buildNarrowCases(packer);
  const json = `${JSON.stringify({ frontend: FRONTEND_VERSION, fullcalendar: FULLCALENDAR_VERSION, seed: `0x${SEED.toString(16)}`, cases, narrow })}\n`;
  if (check) {
    const existing = readFileSync(OUT, 'utf8');
    if (existing !== json) {
      console.error(`fullcalendar-pack-oracle.json is out of date with frontend ${FRONTEND_VERSION}; rerun without --check`);
      process.exit(1);
    }
    console.log(`OK: ${cases.length} wide and ${narrow.length} narrow FullCalendar ${FULLCALENDAR_VERSION} packing weeks match frontend ${FRONTEND_VERSION}`);
    return;
  }
  mkdirSync(dirname(OUT), { recursive: true });
  writeFileSync(OUT, json);
  console.log(`${cases.length} wide and ${narrow.length} narrow FullCalendar ${FULLCALENDAR_VERSION} packing weeks from frontend ${FRONTEND_VERSION}: ${OUT}`);
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) main();
