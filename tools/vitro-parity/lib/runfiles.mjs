// A device parity run's own files in its output folder (#2945): each shard's plan, written as it starts, and its summary,
// written last. A shard whose plan has no summary is a draw that never finished, and the report fails it by name.
import { mkdirSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

/** Shard [si] of [sn]'s summary: device.mjs writes it once every screen of the shard drew. */
export const summaryName = (si, sn) => `run-${si}-of-${sn}.json`;
/** Shard [si] of [sn]'s plan: the screens it is about to draw, written before the first. */
export const planName = (si, sn) => `plan-${si}-of-${sn}.json`;

/**
 * The folder [out] as shard [si] of [sn] starts. An earlier run's summaries and plans of another shard count go, as do
 * this shard's own: a rerun into the same folder killed before its end must not pass on the summary the earlier run
 * left. The other shards of this count keep theirs (they share the folder). Then this shard's plan, with its [screens]'
 * names, none for a shard with nothing to draw, and the [cases] on them.
 */
export function startRunFiles(out, si, sn, screens, cases = []) {
  mkdirSync(out, { recursive: true });
  for (const f of readdirSync(out)) {
    const m = /^(?:run|plan)-(\d+)-of-(\d+)\.json$/.exec(f);
    if (m && (Number(m[2]) !== Number(sn) || Number(m[1]) === Number(si))) rmSync(join(out, f));
  }
  writeFileSync(join(out, planName(si, sn)), JSON.stringify({ shard: `${si}/${sn}`, screens, cases }, null, 1));
}

/** Shard [si] of [sn]'s [summary], written into [out] last, once every screen of the shard drew: its plan is then done. */
export function finishRunFiles(out, si, sn, summary) {
  writeFileSync(join(out, summaryName(si, sn)), JSON.stringify(summary, null, 1));
}
