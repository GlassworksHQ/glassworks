import { test } from 'node:test';
import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import { decidedAtRunTime, findCulprits, handoverLine, LOG_READS, SplitBudget, unsettledEntries } from '../lib/culprits.mjs';
import { halves, ISLAND_WIDTHS, WIDTHS } from '../lib/batches.mjs';
import { splitBatch } from '../lib/redraw.mjs';

const auto = (id) => ({ id, card: { type: 'custom:auto-entities', card: { type: 'entities' }, filter: { include: [{ domain: 'cover' }] } } });
const tile = (id) => ({ id, card: { type: 'tile', entity: 'sensor.t' } });
const line = (screen, reason = "a row `custom:auto-entities` matched: `entities[0]` (a `cover` entity) isn't drawn natively") =>
  `12-03 10:08:00.000  1234  1234 I VitroDeviceParity.Vitro: Vitro doesn't draw ${reason}; Home Assistant's frontend shows http://…/vitro-harness/${screen}`;

/** A findCulprits run whose log reads answer in turn from [answers] (a string, or an Error to reject with). */
async function run(cases, answers, extra = {}) {
  const reads = [];
  const warnings = [];
  const sleeps = [];
  const result = await findCulprits({
    id: 'b070', cases,
    read: async (ms) => { reads.push(ms); const a = answers[reads.length - 1]; if (a instanceof Error) throw a; return a ?? ''; },
    sleep: async (ms) => { sleeps.push(ms); },
    warn: (m) => warnings.push(m),
    ...extra,
  });
  return { result, reads, warnings, sleeps };
}

test("a screen's hand-over line is its own: b070 isn't b070a", () => {
  const log = [line('b070'), line('b070a', '`picture-elements`'), 'unrelated'].join('\n');
  assert.match(handoverLine(log, 'b070'), /vitro-harness\/b070$/);
  assert.match(handoverLine(log, 'b070a'), /picture-elements/);
  assert.equal(handoverLine(log, 'b07'), null);
  assert.equal(handoverLine('', 'b070'), null);
  // The latest line wins, and one "with its dialog" still counts.
  assert.match(handoverLine(`${line('b070', '`a-b`')}\n${line('b070', '`c-d`')} with its dialog`, 'b070'), /c-d/);
});

// WebFallbackTest checks this message against the actual engine log.
const redacted = readFileSync(new URL('./frontend-handoff.txt', import.meta.url), 'utf8').trim();
const island = { id: 'dial', card: { type: 'custom:better-thermostat-normal-climate-card' } };

test('one log read recognizes a redacted hand-off without guessing a card', async () => {
  assert.ok(redacted.includes('`custom:other`'));
  assert.ok(!redacted.includes(island.card.type));
  const { result, reads } = await run([island, tile('lamp')], [redacted]);
  assert.deepEqual(result, { named: [], how: 'none' });
  assert.deepEqual(reads, [LOG_READS[0]]);
});

test('a redacted island hand-off isolates the failing case by bisection', async () => {
  // The device hands off b070 and its left half. On the last draw only the second singleton hands off.
  const handoffs = new Set(['b070', 'b070a', 'b070ab']);
  const queue = [{ id: 'b070', cases: [tile('lamp'), island, tile('fan')] }];
  const budget = new SplitBudget({ steps: 2 });
  const frontend = {};
  const screensRead = [];
  while (queue.length) {
    const { id, cases } = queue.shift();
    if (!handoffs.has(id)) continue;
    if (cases.length === 1) {
      frontend[cases[0].id] = id;
      continue;
    }
    const { result, reads } = await run(cases, [redacted.replace('b070', id)], { id });
    assert.deepEqual(result, { named: [], how: 'none' });
    screensRead.push(...reads.map(() => id));
    assert.ok(budget.take('b070'));
    halves(cases).forEach((part, i) => queue.push({ id: id + 'ab'[i], cases: part }));
  }
  assert.deepEqual(frontend, { dial: 'b070ab' });
  assert.deepEqual(screensRead, ['b070', 'b070a']);
});

test('the log names the culprit on the first read: no retry, no guess', async () => {
  const { result, reads, sleeps } = await run([auto('a'), tile('t1'), tile('t2')], [line('b070')]);
  assert.deepEqual(result, { named: ['a'], how: 'log' });
  assert.deepEqual(reads, [LOG_READS[0]]);
  assert.deepEqual(sleeps, []);
});

test('a read that times out is tried once more, longer, and its warning says so', async () => {
  const { result, reads, sleeps, warnings } = await run([auto('a'), tile('t')], [new Error('no answer in 15 s'), line('b070')]);
  assert.deepEqual(result, { named: ['a'], how: 'log' });
  assert.deepEqual(reads, LOG_READS);
  assert.ok(LOG_READS[1] > LOG_READS[0]);
  assert.equal(sleeps.length, 1);
  assert.ok(warnings.some((w) => /no answer in 15 s, reading it once more/.test(w)), warnings.join('\n'));
});

test("a log without the screen's line yet is read once more", async () => {
  const { result, reads } = await run([auto('a'), tile('t')], [line('b069'), line('b070')]);
  assert.deepEqual(result, { named: ['a'], how: 'log' });
  assert.equal(reads.length, 2);
});

test('with no log read, cases whose card is decided at run time get screens of their own (#1447: b070)', async () => {
  const cases = [auto('a1'), tile('t1'), auto('a2'), tile('t2'), auto('a3')];
  const { result, reads, warnings } = await run(cases, [new Error('no answer'), new Error('no answer')]);
  assert.deepEqual(result, { named: ['a1', 'a2', 'a3'], how: 'config' });
  assert.equal(reads.length, LOG_READS.length);
  assert.ok(warnings.at(-1).includes('custom:auto-entities'), warnings.at(-1));
});

test('with no log read and nothing to guess from, the screen is halved, and the log says why', async () => {
  const { result, warnings } = await run([tile('t1'), tile('t2')], ['', '']);
  assert.deepEqual(result, { named: [], how: 'none' });
  assert.match(warnings.at(-1), /no reason read from Vitro's log: halving/);
  // Every case of the screen decided at run time: none to split out either.
  assert.deepEqual((await run([auto('a1'), auto('a2')], ['', ''])).result, { named: [], how: 'none' });
});

test('a line that names no single card is an answer: halved without a retry or a guess', async () => {
  const { result, reads } = await run([auto('a'), tile('t')], [line('b070', 'a `map` card')]);
  assert.deepEqual(result, { named: [], how: 'none' });
  assert.equal(reads.length, 1);
});

test('decidedAtRunTime finds auto-entities anywhere in a case, a whole view included', () => {
  const stacked = { id: 's', card: { type: 'vertical-stack', cards: [{ type: 'custom:auto-entities', card: { type: 'entities' } }] } };
  const view = { id: 'v', view_config: { cards: [{ type: 'custom:auto-entities' }] } };
  assert.deepEqual(decidedAtRunTime([stacked, view, tile('t')]), ['s', 'v']);
  assert.deepEqual(decidedAtRunTime([tile('t')]), []);
});

test("a screen's halvings stop at the step budget, each original screen with its own", () => {
  const b = new SplitBudget({ steps: 3, ms: 60_000, now: () => 0 });
  assert.deepEqual([1, 2, 3, 4].map(() => b.take('b070')), [true, true, true, false]);
  assert.equal(b.take('b118'), true);
  assert.equal(b.describe('b070'), '3 halvings in 0 s');
  assert.equal(b.describe('b999'), 'nothing');
});

test("a screen's halvings stop at the time budget, counted from its first", () => {
  let t = 1000;
  const b = new SplitBudget({ steps: 100, ms: 10_000, now: () => t });
  assert.equal(b.take('b070'), true);
  t += 10_000;
  assert.equal(b.take('b070'), true);
  t += 1;
  assert.equal(b.take('b070'), false);
  assert.equal(b.describe('b070'), '2 halvings in 10 s');
});

test('the default budget keeps a bisected screen well inside a 60-minute shard', () => {
  const b = new SplitBudget();
  // Two screens per halving at ~45 s each (#1447's CI): the steps alone stay under the time budget.
  assert.ok(b.steps * 2 * 45_000 <= b.ms, `${b.steps} halvings`);
  assert.ok(b.ms <= 15 * 60_000);
});

test('unsettled entries list each card-width the report keys, a whole view at none', () => {
  const island = { id: 'i', card: { type: 'custom:button-card' } };
  const view = { id: 'v', view_config: { cards: [] } };
  const u = unsettledEntries([tile('t'), view], 'b070b', 'why');
  assert.deepEqual(u.t, { why: 'why', batch: 'b070b', widths: WIDTHS.map((w) => w.css) });
  assert.deepEqual(u.v, { why: 'why', batch: 'b070b', widths: null });
  assert.ok(ISLAND_WIDTHS.length > 0 && unsettledEntries([island], 'b', 'w').i.widths.length > 0);
});

// #3815: 27 Mushroom template cards on one screen, some of them in islands (card-mod styles Vitro doesn't
// draw). Their first island finds that Mushroom draws with HA's own elements, and every island of that type then sends
// its screen to HA's frontend. The log names only the type, which every card on the screen has.
const mushroom = (id, islands) => ({ id, ...(islands ? { islands: true } : {}), card: { type: 'custom:mushroom-template-card', primary: id }, fixture: {} });

test('a type drawn natively and in islands: six island cards of 27 get screens of their own at once, and no halving', async () => {
  const cases = Array.from({ length: 27 }, (_, i) => mushroom(`m${i}`, i % 5 === 1));
  const inIslands = cases.filter((c) => c.islands).map((c) => c.id);
  assert.equal(inIslands.length, 6);
  const byId = new Map(cases.map((c) => [c.id, c]));
  const queue = [{ id: 'b614', key: '', cases: cases.map((c) => c.id), fixture: {} }];
  const budget = new SplitBudget({ steps: 0 });
  const drawn = { native: [], frontend: [] };
  let screens = 0;
  while (queue.length) {
    const b = queue.shift();
    screens++;
    // The device: a screen with an island of the type goes to HA's frontend, and a card alone there is kept.
    const leaves = b.cases.some((id) => byId.get(id).islands);
    if (!leaves || b.cases.length === 1) { drawn[leaves ? 'frontend' : 'native'].push(...b.cases); continue; }
    const { result } = await run(b.cases.map((id) => byId.get(id)), [line(b.id, '`custom:mushroom-template-card`')], { id: b.id });
    assert.equal(result.how, 'log');
    assert.ok(result.named.length || budget.take('b614'), 'no halving');
    queue.unshift(...splitBatch(b, byId, 'frontend', result.named));
  }
  assert.deepEqual(drawn.frontend, inIslands);
  assert.equal(drawn.native.length, 21);
  assert.equal(screens, 1 + 1 + 6);
});

test('a screen of only such island cards is drawn card by card, with no empty screen left over', async () => {
  const cases = [mushroom('a', true), mushroom('b', true)];
  const { result } = await run(cases, [line('b070', '`custom:mushroom-template-card`')]);
  assert.deepEqual(result.named, ['a', 'b']);
  const parts = splitBatch({ id: 'b070', key: '', cases: ['a', 'b'], fixture: {} }, new Map(cases.map((c) => [c.id, c])), 'frontend', result.named);
  assert.deepEqual(parts.map((p) => p.cases), [['a'], ['b']]);
  assert.equal(new Set(parts.map((p) => p.id)).size, 2);
});
