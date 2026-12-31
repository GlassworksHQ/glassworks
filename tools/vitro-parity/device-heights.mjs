#!/usr/bin/env node
// Writes device-heights.json: how tall the device run draws the cards that their host references don't say, or make shorter.
// The planner packs screens by these (lib/corpus.mjs, heightOf). One planned too short runs past its screen's bottom, which
// is then drawn a second time in halves. Run it when a full run's log says "drawing it again as" often.
//
// Touches: reads the corpus and, on stdin, the draws of a full run; writes device-heights.json beside this file. No device,
// no network.
//
//   gh run download RUN --pattern 'vitro-parity-[0-9]*' --dir DRAWS     # a full run (a nightly) of a recent main
//   grep -rh '' DRAWS --include=batch.json --include=web.json --exclude-dir=reuse-check | node tools/vitro-parity/device-heights.mjs
//
// (`reuse-check` has the first draw of the screens that were drawn twice to check a stored picture.)

import { writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { createInterface } from 'node:readline';
import { fileURLToPath } from 'node:url';
import { drawnHeights, hostRow, loadCases, refOf } from './lib/corpus.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const CORPUS = resolve(HERE, '..', '..', 'engines', 'engine-vitro', 'src', 'test', 'parity');
if (process.stdin.isTTY) { console.error('usage: a full run\'s batch.json and web.json files, one after the other, on stdin (see the top of this file)'); process.exit(2); }

const seen = new Map();
const waiting = new Map();
const paired = new Set();
/** A screen's plan (batch.json) or HA's page of it (web.json), whichever comes first, waits for the other. */
function take(part) {
  const id = part.batch ?? part.id;
  const other = waiting.get(id);
  if (!other) { waiting.set(id, part); return; }
  waiting.delete(id);
  if (paired.has(id)) { console.error(`${id} is there twice: one run's draws, without its reuse-check folders`); process.exit(1); }
  paired.add(id);
  const [plan, web] = part.batch ? [other, part] : [part, other];
  for (const [c, h] of drawnHeights(plan, web.dump)) seen.set(c, Math.max(h, seen.get(c) ?? 0));
}
// Some files are one line, some are indented: only a file's first line starts with a brace that opens.
let lines = [];
const end = () => { if (lines.length) take(JSON.parse(lines.join('\n'))); lines = []; };
for await (const line of createInterface({ input: process.stdin })) {
  if (line.startsWith('{')) end();
  lines.push(line);
}
end();
if (!seen.size) { console.error('no packed screens on stdin'); process.exit(1); }
const out = {};
for (const c of loadCases(CORPUS)) {
  const h = seen.get(c.id);
  if (h > hostRow(refOf(CORPUS, c.id))) out[c.id] = h;
}
const file = join(HERE, 'device-heights.json');
writeFileSync(file, '{\n' + Object.entries(out).map(([id, h]) => ` ${JSON.stringify(id)}: ${h}`).join(',\n') + '\n}\n');
console.log(`${seen.size} cases measured, ${Object.keys(out).length} taller than their reference says`);
