#!/usr/bin/env node
// Writes device-heights.json: how tall the device run draws the cards that their host references don't say, or make shorter.
// The planner packs screens by these (lib/corpus.mjs, heightOf). One planned too short runs past its screen's bottom, which
// is then drawn a second time in halves. Run it when a full run's log says "drawing it again as" often.
//
// Touches: reads the corpus and the draws of a full run; writes device-heights.json beside this file. No device, no network.
//
//   gh run download RUN --pattern 'vitro-parity-[0-9]*' --dir DRAWS     # a full run (a nightly) of a recent main
//   node tools/vitro-parity/device-heights.mjs DRAWS

import { existsSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { drawnHeights, hostRow, loadCases, refOf } from './lib/corpus.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const CORPUS = resolve(HERE, '..', '..', 'engines', 'engine-vitro', 'src', 'test', 'parity');
const [draws] = process.argv.slice(2);
if (!draws || !existsSync(draws)) { console.error('usage: device-heights.mjs DRAWS (a full run\'s vitro-parity-N artifacts, one folder each)'); process.exit(2); }

const read = (f) => JSON.parse(readFileSync(f, 'utf8'));
const seen = new Map();
for (const shard of readdirSync(draws)) {
  const dir = join(draws, shard, 'build', 'vitro-parity-device');
  if (!existsSync(dir)) continue;
  for (const b of readdirSync(dir)) {
    const [batch, web] = ['batch.json', 'web.json'].map((f) => join(dir, b, f));
    if (!existsSync(batch) || !existsSync(web)) continue;
    for (const [id, h] of drawnHeights(read(batch), read(web).dump)) seen.set(id, Math.max(h, seen.get(id) ?? 0));
  }
}
if (!seen.size) { console.error(`no packed screens under ${draws}`); process.exit(1); }
const out = {};
for (const c of loadCases(CORPUS)) {
  const h = seen.get(c.id);
  if (h > hostRow(refOf(CORPUS, c.id))) out[c.id] = h;
}
const file = join(HERE, 'device-heights.json');
writeFileSync(file, '{\n' + Object.entries(out).map(([id, h]) => ` ${JSON.stringify(id)}: ${h}`).join(',\n') + '\n}\n');
console.log(`${seen.size} cases measured, ${Object.keys(out).length} taller than their reference says`);
