// Home Assistant's own page with its texts late (#3777). Some cards make a text once, when their data arrives, and
// keep it: the energy charts' legend (from the `lovelace` translation file) and a history graph's timeline (from the
// backend's `entity_component` translations). The parity extension holds the dashboard's config until both are in
// (content.js, holdDashboardConfig), so a card can't be made before them. In headless Chromium, on the parity fake, with
// one source slowed. Needs Chromium and HA's frontend, so it runs only with GW_VITRO_DEVICEPAGE_E2E=1.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { pageScript } from './page-script.mjs';

const run = process.env.GW_VITRO_DEVICEPAGE_E2E === '1';
const skip = !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it';
const ROOT = fileURLToPath(new URL('../../..', import.meta.url));
const CORPUS = join(ROOT, 'engines/engine-vitro/src/test/parity');
const LATE_MS = 2500;

const corpusCase = (id) => JSON.parse(readFileSync(join(CORPUS, 'corpus', `${id}.json`), 'utf8'));

/** The page of corpus case [id], [late] ('file', 'backend' or null) slowed, with the hold or without: what [read] gives. */
async function draw(id, { late, hold = true, read, drawn }) {
  const { startFake } = await import('../lib/fake.mjs');
  const { launch } = await import('../lib/browser.mjs');
  const c = corpusCase(id);
  const fake = await startFake(ROOT, CORPUS, { cards: [c.card], fixture: c.fixture });
  const browser = await launch();
  try {
    const ctx = await browser.newContext({ viewport: { width: 700, height: 900 }, serviceWorkers: 'block' });
    await ctx.addInitScript((origin) => {
      localStorage.setItem('hassTokens', JSON.stringify({ access_token: 'x', token_type: 'Bearer', expires_in: 1e9, hassUrl: origin, clientId: origin + '/', expires: Date.now() + 1e12, refresh_token: 'x' }));
      localStorage.setItem('dockedSidebar', '"always_hidden"');
    }, fake.origin);
    if (late === 'backend') await ctx.addInitScript(slowStateWords, LATE_MS); // under the hold, as the network is
    if (hold) await ctx.addInitScript({ content: pageScript('holdDashboardConfig') });
    const page = await ctx.newPage();
    await page.clock.setFixedTime(fake.now);
    const sleep = (ms) => new Promise((ok) => setTimeout(ok, ms));
    if (late === 'file') await page.route(/\/static\/translations\/lovelace\//, async (r) => { await sleep(LATE_MS); await r.continue(); });
    await page.goto(fake.origin + fake.path);
    await page.waitForFunction(drawn, null, { timeout: 20_000 });
    // Past the slowed source: what the page keeps, not what it's about to draw again.
    await sleep(LATE_MS + 1000);
    return { got: await page.evaluate(read), waited: await page.evaluate(() => window.__gwConfigHold || null) };
  } finally {
    await browser.close();
    fake.stop();
  }
}

/** In the page: the backend's answers with the entities' state words reach HA [ms] late, everything else at once. */
function slowStateWords(ms) {
  const asked = new Set();
  const slowed = new Map();
  const { send, addEventListener, removeEventListener } = WebSocket.prototype;
  WebSocket.prototype.send = function (data) {
    for (const m of [JSON.parse(data)].flat()) if (m.type === 'frontend/get_translations' && m.category.startsWith('entity')) asked.add(m.id);
    return send.call(this, data);
  };
  WebSocket.prototype.addEventListener = function (type, fn, opts) {
    if (type !== 'message') return addEventListener.call(this, type, fn, opts);
    slowed.set(fn, (ev) => {
      const all = [JSON.parse(ev.data)].flat();
      // One message as it is, several as a list: HA's client reads the sign-in's as single ones.
      const give = (some) => { if (some.length) fn.call(this, { data: JSON.stringify(some.length === 1 ? some[0] : some), target: this }); };
      give(all.filter((m) => !asked.has(m.id)));
      const slow = all.filter((m) => asked.has(m.id));
      if (slow.length) setTimeout(() => give(slow), ms);
    });
    return addEventListener.call(this, type, slowed.get(fn), opts);
  };
  // HA's client drops its sign-in listener this way: one left behind would take the config's answer first.
  WebSocket.prototype.removeEventListener = function (type, fn, opts) {
    return removeEventListener.call(this, type, slowed.get(fn) || fn, opts);
  };
}

const find = (tag) => `(() => { const roots = [document]; for (let i = 0; i < roots.length; i++) for (const e of roots[i].querySelectorAll('*')) { if (e.localName === '${tag}') return e; if (e.shadowRoot) roots.push(e.shadowRoot); } return null; })()`;
const LEGEND = { drawn: `!!${find('hui-energy-usage-graph-card')}?._legendData?.length`, read: `${find('hui-energy-usage-graph-card')}._legendData.map((x) => x.name)` };
const TIMELINE = { drawn: `!!${find('hui-history-graph-card')}?._stateHistory?.timeline?.length`, read: `${find('hui-history-graph-card')}._stateHistory.timeline.flatMap((t) => t.data.map((d) => d.state_localize))` };

for (const [what, id, late, card] of [
  ["an energy chart's legend, HA's lovelace file late", 's-energy-usage-graph-title-empty', 'file', LEGEND],
  ["a history graph's states, the backend's translations late", 'history-graph-timeline', 'backend', TIMELINE],
]) {
  test(`late texts: ${what}`, { skip, timeout: 120_000 }, async () => {
    const [want, unheld, held] = await Promise.all([
      draw(id, { ...card, late: null }), draw(id, { ...card, late, hold: false }), draw(id, { ...card, late }),
    ]);
    assert.ok(want.got.length && want.got.every(Boolean), JSON.stringify(want.got));
    // Without the hold the card keeps the wrong texts: when HA stops doing that, this hold isn't needed any more.
    assert.notDeepEqual(unheld.got, want.got);
    assert.deepEqual(held.got, want.got);
    assert.equal(held.waited.timedOut, false);
  });
}
