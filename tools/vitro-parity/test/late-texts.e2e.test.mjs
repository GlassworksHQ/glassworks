// Home Assistant's own page with its texts late (#3777). Some cards make a text once, when their data arrives, and
// keep it: the energy charts' legend (from the `lovelace` translation file) and a history graph's timeline (from the
// backend's `entity_component` translations). The parity extension holds the dashboard's config until both are in
// (content.js, holdDashboardConfig), so a card can't be made before them. In headless Chromium, on the parity fake, with
// one source held back until the page has got as far as it can without it: never by a time, which a busy runner made
// too short (#3960). Needs Chromium and HA's frontend, so it runs only with GW_VITRO_DEVICEPAGE_E2E=1.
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

const corpusCase = (id) => JSON.parse(readFileSync(join(CORPUS, 'corpus', `${id}.json`), 'utf8'));

/** The hold, with no limit a slow machine could reach: what it does out of time is confighold.e2e.test.mjs's. */
function patientHold() {
  const src = pageScript('holdDashboardConfig');
  assert.ok(src.includes('const LIMIT_MS = 5000;'), "content.js's hold has its limit");
  return src.replace('const LIMIT_MS = 5000;', 'const LIMIT_MS = 60000;');
}

/**
 * The page of corpus case [id] with one source of its texts late ([late]: 'file' or 'backend'), with the hold or without:
 * what [read] gives. The late source comes in once the page without the hold has drawn, and once the page with it has got
 * its dashboard's config, which the hold must then be keeping from it. In either page the other source is in first: HA
 * can lose one of two that come at the same moment for good (`_updateResources` gives up for a newer load), which a busy
 * machine showed 1 time in 30.
 */
async function draw(id, { late, hold = true, read, drawn }) {
  const { startFake } = await import('../lib/fake.mjs');
  const { launch } = await import('../lib/browser.mjs');
  const c = corpusCase(id);
  const fake = await startFake(ROOT, CORPUS, { cards: [c.card], fixture: c.fixture });
  let browser;
  try {
    browser = await launch(); // one that doesn't start still stops the fake
    const ctx = await browser.newContext({ viewport: { width: 700, height: 900 }, serviceWorkers: 'block' });
    await ctx.addInitScript((origin) => {
      localStorage.setItem('hassTokens', JSON.stringify({ access_token: 'x', token_type: 'Bearer', expires_in: 1e9, hassUrl: origin, clientId: origin + '/', expires: Date.now() + 1e12, refresh_token: 'x' }));
      localStorage.setItem('dockedSidebar', '"always_hidden"');
    }, fake.origin);
    await ctx.addInitScript(lateSocket, late === 'backend'); // under the hold, as the network is
    if (hold) await ctx.addInitScript({ content: patientHold() });
    const page = await ctx.newPage();
    await page.clock.setFixedTime(fake.now);
    // Out of time, it says which wait it was and where the page stood.
    const until = (what, name) => page.waitForFunction(what, null, { timeout: 60_000 }).catch(async (e) => {
      const at = await page.evaluate(() => {
        const l = document.querySelector('home-assistant')?.hass?.localize;
        return { late: window.__late, words: window.__late?.keys.map((k) => !!l?.(k)), file: !!l?.('ui.panel.lovelace.strategy.original-states.helpers'), hold: window.__gwConfigHold };
      }).catch(String);
      throw new Error(`${id}, ${late} late, ${hold ? 'with' : 'without'} the hold: ${name} never came; ${JSON.stringify(at)}: ${e.message.split('\n')[0]}`);
    });
    let release;
    const released = new Promise((ok) => { release = ok; });
    if (late === 'file') await page.route(/\/static\/translations\/lovelace\//, async (r) => { await released; await r.continue(); });
    await page.goto(fake.origin + fake.path);
    await (hold ? until('!!window.__late?.config', 'the config') : until(drawn, 'the chart'));
    await until(late === 'file' ? WORDS_IN : FILE_IN, 'the other source');
    if (hold) assert.equal(await page.evaluate(drawn), false, 'the hold keeps the config back');
    release();
    await page.evaluate(() => window.__late.release());
    await until(drawn, 'the chart');
    await until(`${FILE_IN} && ${WORDS_IN}`, 'the late source');
    // What the page keeps, not what it's about to draw again.
    await new Promise((ok) => setTimeout(ok, 1000));
    return { got: await page.evaluate(read), waited: await page.evaluate(() => window.__gwConfigHold || null) };
  } finally {
    await browser?.close();
    fake.stop();
  }
}

/**
 * In the page: `window.__late`, whether the dashboard's config has come in (`config`), and, when [backend], the backend's
 * answers with the entities' state words kept from HA until `release()`, everything else at once. `keys`: one of each.
 */
function lateSocket(backend) {
  const words = new Set();
  const configs = new Set();
  const kept = [];
  let open = !backend;
  window.__late = { config: false, keys: [], release() { open = true; for (const give of kept.splice(0)) give(); } };
  const slowed = new Map();
  const { send, addEventListener, removeEventListener } = WebSocket.prototype;
  WebSocket.prototype.send = function (data) {
    for (const m of [JSON.parse(data)].flat()) {
      if (m.type === 'frontend/get_translations' && m.category.startsWith('entity')) words.add(m.id);
      if (m.type === 'lovelace/config') configs.add(m.id);
    }
    return send.call(this, data);
  };
  WebSocket.prototype.addEventListener = function (type, fn, opts) {
    if (type !== 'message') return addEventListener.call(this, type, fn, opts);
    slowed.set(fn, (ev) => {
      const all = [JSON.parse(ev.data)].flat();
      // One message as it is, several as a list: HA's client reads the sign-in's as single ones.
      const give = (some) => { if (some.length) fn.call(this, { data: JSON.stringify(some.length === 1 ? some[0] : some), target: this }); };
      const late = all.filter((m) => words.has(m.id));
      for (const m of late) window.__late.keys.push(...Object.keys(m.result?.resources || {}).slice(0, 1));
      give(all.filter((m) => open || !words.has(m.id)));
      if (!open && late.length) kept.push(() => give(late));
      if (all.some((m) => m.type === 'result' && configs.has(m.id))) window.__late.config = true; // given to the page, or to its hold
    });
    return addEventListener.call(this, type, slowed.get(fn), opts);
  };
  // HA's client drops its sign-in listener this way: one left behind would take the config's answer first.
  WebSocket.prototype.removeEventListener = function (type, fn, opts) {
    return removeEventListener.call(this, type, slowed.get(fn) || fn, opts);
  };
}

// Whether each source has reached HA's own texts: the lovelace file, and one of each of the backend's answers.
const LOCALIZE = `document.querySelector('home-assistant')?.hass?.localize`;
const FILE_IN = `!!${LOCALIZE}?.('ui.panel.lovelace.strategy.original-states.helpers')`;
const WORDS_IN = `(window.__late.keys.length > 0 && window.__late.keys.every((k) => !!${LOCALIZE}?.(k)))`;
const find = (tag) => `(() => { const roots = [document]; for (let i = 0; i < roots.length; i++) for (const e of roots[i].querySelectorAll('*')) { if (e.localName === '${tag}') return e; if (e.shadowRoot) roots.push(e.shadowRoot); } return null; })()`;
const LEGEND = { drawn: `!!${find('hui-energy-usage-graph-card')}?._legendData?.length`, read: `${find('hui-energy-usage-graph-card')}._legendData.map((x) => x.name)` };
const TIMELINE = { drawn: `!!${find('hui-history-graph-card')}?._stateHistory?.timeline?.length`, read: `${find('hui-history-graph-card')}._stateHistory.timeline.flatMap((t) => t.data.map((d) => d.state_localize))` };

for (const [what, id, late, card] of [
  ["an energy chart's legend, HA's lovelace file late", 's-energy-usage-graph-title-empty', 'file', LEGEND],
  ["a history graph's states, the backend's translations late", 'history-graph-timeline', 'backend', TIMELINE],
]) {
  test(`late texts: ${what}`, { skip, timeout: 180_000 }, async () => {
    const [want, unheld, held] = await Promise.all([
      // The right texts: the hold, and the other source late.
      draw(id, { ...card, late: late === 'file' ? 'backend' : 'file' }), draw(id, { ...card, late, hold: false }), draw(id, { ...card, late }),
    ]);
    assert.ok(want.got.length && want.got.every(Boolean), JSON.stringify(want.got));
    // Without the hold the card keeps the wrong texts: when HA stops doing that, this hold isn't needed any more.
    assert.notDeepEqual(unheld.got, want.got);
    assert.deepEqual(held.got, want.got);
    assert.equal(held.waited.timedOut, false);
  });
}
