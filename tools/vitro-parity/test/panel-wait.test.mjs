// The capture's wait for a native panel (#3017): two refs (mirror/logbook-panel-narrow,
// tablet/logbook-panel-stored-causes-light) were captured while HA's Activity panel still showed raw states (`on` and
// `off` where HA shows "On", "Closed" and "Open"). A page with raw states holds still like any other, so the capture's
// two equal screenshots took it. The capture now waits, before its screenshots, for what the device run's web side
// waits for on every native panel (lib/devicepage.mjs `panelState`: HA's fragment and entity_component translations
// loaded, the Activity rows formatted with them, no spinner), and fails a case whose panel never gets there.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { PANEL_READY_MS, awaitPanelReady, panelWaitDone } from '../lib/devicepage.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));

test('the capture shoots a native panel only once nothing of it is pending, and fails one that never gets there (#3017)', () => {
  assert.equal(panelWaitDone(0, 0), true);
  assert.equal(panelWaitDone(0, PANEL_READY_MS + 1), true, 'done, however late');
  assert.equal(panelWaitDone(1, 0), false, "one item pending: the Activity rows' states not localized yet");
  assert.equal(panelWaitDone(2, PANEL_READY_MS - 1), false, 'still within the wait');
  assert.throws(() => panelWaitDone(2, PANEL_READY_MS), /2 item\(s\) of the panel still pending after 30 s/,
    'out of time: the case fails, never captured with raw states');
});

/** A page whose panel reports [counts] pending, one per poll (the last one on), on a clock its waits move. */
function fakePage(counts) {
  const page = { t: 0, polls: [], waits: 0 };
  page.evaluate = async (src) => { page.polls.push(src); return counts[Math.min(page.polls.length - 1, counts.length - 1)]; };
  page.waitForTimeout = async (ms) => { page.waits++; page.t += ms; };
  page.now = () => page.t;
  return page;
}

test('the capture polls panelState until its panel has nothing pending, every 250 ms (#3017)', async () => {
  const page = fakePage([2, 1, 0, 3]);
  await awaitPanelReady(page, '/logbook?entity_id=light.kitchen', page.now);
  assert.equal(page.polls.length, 3, 'polled until 0, then no more');
  assert.equal(page.t, 500, 'two 250 ms pauses between');
  assert.match(page.polls[0], /panelState|ha-panel-/, "the device run's own panelState");
  assert.ok(page.polls[0].includes(JSON.stringify({ panel: '/logbook?entity_id=light.kitchen' })), 'for this panel');
});

test('a panel that never gets there fails its case after the wait, and a card or a view waits on nothing (#3017)', async () => {
  const stuck = fakePage([1]);
  await assert.rejects(awaitPanelReady(stuck, '/logbook', stuck.now), /1 item\(s\) of the panel still pending after 30 s/);
  assert.equal(stuck.t, PANEL_READY_MS, 'polled to the end of the wait');
  const card = fakePage([1]);
  await awaitPanelReady(card, null, card.now);
  assert.equal(card.polls.length, 0);
});

test("each poll is panelState's own count, run in the page: a page with no panel yet is pending (#3017)", async () => {
  // The script awaitPanelReady sends, run against a document with no ha-panel-logbook drawn yet.
  const page = fakePage([]);
  page.evaluate = async (src) => { page.polls.push(src); return vm.runInNewContext(src, { document: { querySelectorAll: () => [] } }); };
  await assert.rejects(awaitPanelReady(page, '/logbook', page.now), /1 item\(s\) of the panel still pending/);
});

test("capture.mjs's settle waits on the panel for a panel case before its screenshots (#3017)", () => {
  const src = readFileSync(join(HERE, '..', 'capture.mjs'), 'utf8');
  assert.match(src, /import \{[^}]*\bawaitPanelReady\b[^}]*\} from '\.\/lib\/devicepage\.mjs';/);
  const settle = src.slice(src.indexOf('async function settle('), src.indexOf('function clipFor('));
  const at = settle.indexOf('await awaitPanelReady(page, panel)');
  assert.ok(at > 0, 'settle awaits the panel');
  assert.ok(at < settle.indexOf('fullShot('), 'before its screenshots');
  // Every settle of a case passes its panel (null for a card or a view): after a transition, a grow, a pinned
  // pointer or a More Info dialog too, so a panel's strings that land after any of them are waited for (Codacy
  // r4981175750: the post-transition settle passed none).
  const calls = [...src.matchAll(/await settle\(page,[^\n]*/g)].map((m) => m[0]);
  assert.ok(calls.length >= 7, `the setup: the case's settle calls (${calls.length})`);
  for (const call of calls) assert.match(call, /c\.panel\)\);$/, `each passes its panel: ${call}`);
});
