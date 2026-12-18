// The capture's wait for a native panel (#3017): two refs (mirror/logbook-panel-narrow,
// tablet/logbook-panel-stored-causes-light) were captured while HA's Activity panel still showed raw states (`on` and
// `off` where HA shows "On", "Closed" and "Open"). A page with raw states holds still like any other, so the capture's
// two equal screenshots took it. The capture now waits, before its screenshots, for what the device run's web side
// waits for on every native panel (lib/devicepage.mjs `panelState`: HA's fragment and entity_component translations
// loaded, the Activity rows formatted with them, no spinner), and fails a case whose panel never gets there.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { PANEL_READY_MS, panelWaitDone } from '../lib/devicepage.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));

test('the capture shoots a native panel only once nothing of it is pending, and fails one that never gets there (#3017)', () => {
  assert.equal(panelWaitDone(0, 0), true);
  assert.equal(panelWaitDone(0, PANEL_READY_MS + 1), true, 'done, however late');
  assert.equal(panelWaitDone(1, 0), false, "one item pending: the Activity rows' states not localized yet");
  assert.equal(panelWaitDone(2, PANEL_READY_MS - 1), false, 'still within the wait');
  assert.throws(() => panelWaitDone(2, PANEL_READY_MS), /2 item\(s\) of the panel still pending after 30 s/,
    'out of time: the case fails, never captured with raw states');
});

test("capture.mjs's settle waits on panelState for a panel case before its screenshots (#3017)", () => {
  const src = readFileSync(join(HERE, '..', 'capture.mjs'), 'utf8');
  const settle = src.slice(src.indexOf('async function settle('), src.indexOf('function clipFor('));
  const at = settle.indexOf('await awaitPanelReady(page, panel)');
  assert.ok(at > 0, 'settle awaits the panel');
  assert.ok(at < settle.indexOf('fullShot('), 'before its screenshots');
  const wait = src.slice(src.indexOf('async function awaitPanelReady('), src.indexOf('async function settle('));
  assert.match(wait, /panelState/, "it reads the device run's own panelState");
  assert.match(wait, /panelWaitDone\(/, 'and decides with panelWaitDone');
  const calls = [...src.matchAll(/await settle\(page,[^\n]*panelElement\(c\)[^\n]*/g)].map((m) => m[0]);
  assert.ok(calls.length >= 3, `the setup: settle calls for panel cases (${calls.length})`);
  for (const call of calls) assert.match(call, /c\.panel\)\);$/, `each passes its panel: ${call}`);
});
