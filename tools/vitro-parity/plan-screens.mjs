#!/usr/bin/env node
// The device run's screens as device.mjs plans them, without a device: each screen's id, shard, case count, island
// pages and planned island surface (lib/batches.mjs: islandCards, islandArea, MAX_ISLAND_AREA), heaviest first.
//
// Touches: nothing but reads of the corpus folder (engines/engine-vitro/src/test/parity). No device, no network.
//
//   node tools/vitro-parity/plan-screens.mjs [--top 15] [--shards N] [--max-island-area 600000] [--max-islands 12]
//        [--cases <id glob>]
//
// The default shard count follows CI. --cases prints only the screens that hold a matching case (`x-census-apexcharts-*`), and still plans the whole corpus,
// as a full run does.

import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { islandArea, islandCards, MAX_ISLAND_AREA, MAX_ISLANDS, rowsOf, shardPlan } from './lib/batches.mjs';
import { deviceMatrix, devicePlan, heightOf, loadCases, refOf } from './lib/corpus.mjs';

const CORPUS = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', 'engines', 'engine-vitro', 'src', 'test', 'parity');

const opts = { top: '15', shards: '', 'max-island-area': String(MAX_ISLAND_AREA), 'max-islands': String(MAX_ISLANDS), cases: '' };
const argv = process.argv.slice(2);
// CI pipes the selector's mode and case IDs here. No fixture or path comes from stdin.
// Optional `--max-shards N` caps the shard count (used on PRs when the web render cache is warm).
if (argv[0] === '--matrix') {
  let maxShards = null;
  if (argv.length === 3 && argv[1] === '--max-shards') {
    maxShards = Number(argv[2]);
    if (!Number.isInteger(maxShards) || maxShards < 1) { console.error(`--max-shards ${argv[2]}: an integer above 0`); process.exit(2); }
  } else if (argv.length !== 1) {
    console.error('usage: plan-screens.mjs --matrix [--max-shards N]'); process.exit(2);
  }
  const selection = JSON.parse(readFileSync(0, 'utf8'));
  const matrix = deviceMatrix(CORPUS, selection);
  if (maxShards && matrix.sizes.length > maxShards) {
    let selected = loadCases(CORPUS);
    if (selection.mode === 'selected') {
      const wanted = new Set(selection.cases);
      selected = selected.filter((c) => wanted.has(c.id));
    }
    const { screens } = devicePlan(CORPUS, selected);
    const { sizes, seconds } = shardPlan(screens, maxShards);
    console.log(JSON.stringify({ sizes, seconds }));
  } else {
    console.log(JSON.stringify(matrix));
  }
  process.exit(0);
}
for (let i = 0; i < argv.length; i += 2) {
  const k = argv[i]?.replace(/^--/, '');
  if (!(k in opts) || argv[i + 1] === undefined) { console.error(`usage: plan-screens.mjs [--${Object.keys(opts).join(' N] [--')} N]`); process.exit(2); }
  opts[k] = argv[i + 1];
}
for (const k of ['top', 'shards', 'max-island-area', 'max-islands']) {
  if (k === 'shards' && opts[k] === '') continue;
  if (!(Number(opts[k]) > 0) || (k === 'shards' && !Number.isInteger(+opts[k]))) { console.error(`--${k} ${opts[k]}: a number above 0`); process.exit(2); }
}

const { cases, screens, skipped } = devicePlan(CORPUS, loadCases(CORPUS), {
  maxIslands: +opts['max-islands'], maxIslandArea: +opts['max-island-area'],
});
const { assignment, sizes, seconds } = shardPlan(screens, opts.shards ? +opts.shards : undefined);
const height = (c) => heightOf(c, refOf(CORPUS, c.id));
const byId = new Map(cases.map((c) => [c.id, c]));
const want = opts.cases ? new RegExp('^' + opts.cases.replace(/[.+^${}()|[\]\\]/g, '\\$&').replace(/\*/g, '.*') + '$') : null;
const rows = screens.map((b, k) => {
  const cs = b.cases.map((id) => byId.get(id));
  return {
    id: b.id, shard: assignment[k], cases: cs.length,
    islands: cs.reduce((n, c) => n + islandCards(c, b.onlyWidth), 0),
    area: Math.round(cs.reduce((a, c) => a + islandArea(c, height(c) / rowsOf(c), b.onlyWidth), 0)),
    match: want ? cs.filter((c) => want.test(c.id)).map((c) => c.id) : [],
  };
}).filter((r) => !want || r.match.length);
rows.sort((a, b) => b.area - a.area);
console.log(`${cases.length - Object.keys(skipped).length} cases, ${screens.length} screens; island surface at most ${opts['max-island-area']} CSS px² a screen (planned heights, about a third over what the device draws)`);
console.log('Screens by shard:', sizes.join(', '));
console.log('Estimated draw seconds by shard:', seconds.join(', '));
console.log('screen   shard  cases  island pages  island surface (CSS px²)' + (want ? '  matching cases' : ''));
for (const r of rows.slice(0, +opts.top)) {
  console.log(`${r.id.padEnd(8)} ${String(r.shard).padStart(5)}  ${String(r.cases).padStart(5)}  ${String(r.islands).padStart(12)}  ${String(r.area).padStart(24)}${want ? '  ' + r.match.join(', ') : ''}`);
}
