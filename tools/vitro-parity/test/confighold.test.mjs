// What the device run says of the parity extension's config hold (lib/confighold.mjs, #1874): the web dump's
// `configHold`, as content.js's holdDashboardConfig leaves it in `window.__gwConfigHold`.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { brokenHoldFailure, configHoldNote, textsMissing } from '../lib/confighold.mjs';

test('config hold: no hold, or one that ended when the strings came, says nothing', () => {
  assert.equal(configHoldNote('view-a', null), null);
  assert.equal(configHoldNote('view-a', undefined), null);
  assert.equal(configHoldNote('view-a', { ms: 840, timedOut: false }), null);
});

test('config hold: one that ran out of time is a warning naming the screen and the wait', () => {
  const n = configHoldNote('view-a', { ms: 5003, timedOut: true });
  assert.equal(n.level, 'warning');
  assert.match(n.line, /^::warning title=Vitro device parity::view-a: /);
  assert.match(n.line, /5003 ms/);
  assert.match(n.line, /lovelace/);
});

test("config hold: a hook whose ready check can't run is reported as broken, an error", () => {
  const n = configHoldNote('view-b', { ms: 5001, timedOut: true, broken: "home-assistant has no hass.localize" });
  assert.equal(n.level, 'error');
  assert.match(n.line, /^::error title=Vitro device parity::view-b: /);
  assert.match(n.line, /broken/);
  assert.match(n.line, /home-assistant has no hass\.localize/);
  // Broken is said even if a later page's hold didn't time out (it can't, today: the hook records it at the timeout).
  assert.equal(configHoldNote('view-b', { ms: 10, timedOut: false, broken: 'x' }).level, 'error');
});

test('config hold: a broken hold fails the run, naming its screens and their cases; timeouts alone don\'t', () => {
  assert.equal(brokenHoldFailure({}), null);
  assert.equal(brokenHoldFailure({ 'view-a': { ms: 5003, timedOut: true, cases: ['view/a'] } }), null);
  const why = brokenHoldFailure({
    'view-a': { ms: 5003, timedOut: true, cases: ['view/a'] },
    'view-b': { ms: 5001, timedOut: true, broken: 'home-assistant has no hass.localize', cases: ['view/original-states-view', 'tile-x'] },
  });
  assert.match(why, /view-b/);
  assert.match(why, /view\/original-states-view, tile-x/);
  assert.match(why, /home-assistant has no hass\.localize/);
  assert.doesNotMatch(why, /view-a/);
});

test("textsMissing: only a hold that ran out of time with a check that worked", () => {
  assert.equal(textsMissing({ configHold: { ms: 5003, timedOut: true } }), true);
  assert.equal(textsMissing({ configHold: { ms: 840, timedOut: false } }), false);
  // A broken hook fails the run by itself: drawing its screens again changes nothing.
  assert.equal(textsMissing({ configHold: { ms: 5001, timedOut: true, broken: 'x' } }), false);
  for (const dump of [null, undefined, {}, { configHold: null }]) assert.equal(textsMissing(dump), false);
});
