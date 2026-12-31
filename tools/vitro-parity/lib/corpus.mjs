// The parity corpus as the device run plans it: its cases, their host references, and the height each case's row is
// planned at. device.mjs plans its screens with these, and plan-screens.mjs prints the same plan without a device.
//
// Touches: nothing but reads of the corpus folder (engines/engine-vitro/src/test/parity).

import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { aliasTransitions, GRID, planBatches, rowsOf, shardPlan, skipReason } from './batches.mjs';
import { checkCaseKeys } from './casekeys.mjs';
import { within } from './localestrings.mjs';

/** Every case of the corpus in [corpus] (its `corpus/*.json`), sorted by id, each with its `id`. */
export function loadCases(corpus) {
  const dir = join(corpus, 'corpus');
  return readdirSync(dir).filter((f) => f.endsWith('.json')).sort()
    .map((f) => ({ id: f.replace(/\.json$/, ''), ...JSON.parse(readFileSync(join(dir, f), 'utf8')) }));
}

/**
 * Why a case can't be captured from a real Home Assistant ([fake] is false), or null. Its `storage` is set in the fake one's
 * page only: without it the reference would show something else than the case says, and nobody would know.
 */
export function onlyFake(c, fake) {
  return !fake && c.storage ? `\`storage\` (${Object.keys(c.storage).join(', ')}) is only set on the fake Home Assistant: capture ${c.id} there` : null;
}

/**
 * A host reference of case [id] in [corpus], from any panel the host harness captures it at: only its card's height
 * and slot count are read, to plan screens (the device run draws HA's frontend itself). Null when there's none.
 */
export function refOf(corpus, id) {
  for (const frame of ['s1', 'tablet', 'mirror']) {
    const f = within(join(corpus, 'refs', frame), `${id}.json`);
    if (existsSync(f)) return JSON.parse(readFileSync(f, 'utf8'));
  }
  return null;
}

/** The cards the device run draws taller than [hostRow] says, CSS px by case: device-heights.mjs measures them. */
const DRAWN = JSON.parse(readFileSync(join(dirname(fileURLToPath(import.meta.url)), '..', 'device-heights.json'), 'utf8'));

/**
 * How tall a card is by its host reference at another width: one whose text wraps or whose picture keeps its aspect gets
 * taller there, so a fifth more.
 */
export const hostRow = (ref) => (!ref ? 156 : 1.2 * (ref.slots?.length ? Math.max(...ref.slots.map((x) => x.h)) : (ref.clip?.height ?? 300)));

/** The tallest each case's card is on a packed screen ([batch]) by HA's [dump] of it, CSS px. */
export function drawnHeights(batch, dump) {
  const out = new Map();
  for (const [i, { case: id }] of (batch.sections ?? []).entries()) {
    const slots = (dump?.slots ?? []).filter((s) => s.section === i);
    if (slots.length) out.set(id, Math.max(out.get(id) ?? 0, Math.ceil(Math.max(...slots.map((s) => s.y + s.h)) - Math.min(...slots.map((s) => s.y)))));
  }
  return out;
}

/**
 * A case's height on the screen (its share of rows, lib/batches.mjs's rowsOf): as the device run drew its card, where
 * [DRAWN] has it, else by its host reference ([refOf] by id). A screen whose cards still run past its bottom is drawn again
 * in halves (device.mjs), so a short estimate only costs time.
 */
export function heightOf(c, ref, drawn = DRAWN) {
  if (c.view_config) return ref ? ref.docSize?.height ?? 2000 : 300;
  return Math.ceil(rowsOf(c) * (Math.max(hostRow(ref), drawn[c.id] ?? 0) + GRID.gap));
}

/** Throws for a case that asks for something the run doesn't know (lib/casekeys.mjs). The selector and device runner must pack exactly the same screens, including transition aliases,
 * incompatible fixtures, island limits, reference heights, and every viewport of a dedicated case. */
export function devicePlan(corpus, selected, options = {}) {
  for (const c of selected) if (!skipReason(c)) checkCaseKeys(c);
  const cases = aliasTransitions(selected);
  const skipped = {};
  for (const c of cases) {
    const why = skipReason(c);
    if (why) skipped[c.id] = why;
  }
  const runnable = cases.filter(c => !skipped[c.id]);
  const screens = planBatches(runnable, { heightOf: c => heightOf(c, refOf(corpus, c.id)), ...options });
  return { cases, skipped, screens };
}

/** CI passes only IDs. Resolve them in corpus order just as device.mjs does before packing.
 * An invalid selection must fail before the workflow publishes any shard indices. */
export function deviceMatrix(corpus, { mode, cases: ids }, cases = loadCases(corpus)) {
  if (!Array.isArray(ids)) throw new Error('Expected a list of case IDs');
  if (mode === 'skip' && !ids.length) return { sizes: [], seconds: [] };
  if (mode === 'selected' && ids.length) {
    const wanted = new Set(ids);
    cases = cases.filter(c => wanted.has(c.id));
    if (cases.length !== ids.length) throw new Error('Unknown or duplicate device case');
  } else if (mode !== 'full' || ids.length) {
    throw new Error('Invalid device selection');
  }
  const { screens } = devicePlan(corpus, cases);
  if (!screens.length) throw new Error('Empty device plan');
  const { sizes, seconds } = shardPlan(screens);
  return { sizes, seconds };
}
