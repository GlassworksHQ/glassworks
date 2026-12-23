// The device run's parity extension holds HA's `lovelace/config` answer for a strategy dashboard until HA has its
// `lovelace` strings (engine-vitro's androidTest parity-extension/content.js, holdDashboardConfig; #1871). In headless
// Chromium: the hook as content.js injects it, a stand-in `home-assistant` with HA's fragment bookkeeping, and a
// WebSocket answered by Playwright in HA's message shapes (one object, or a coalesced array). Needs Chromium, so it
// runs only with GW_VITRO_DEVICEPAGE_E2E=1 (CI's Node step skips it).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { pageScript } from './page-script.mjs';

const run = process.env.GW_VITRO_DEVICEPAGE_E2E === '1';
const skip = !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it';

const STRATEGY = { views: [{ strategy: { type: 'original-states' } }] };
const PLAIN = { views: [{ cards: [] }] };

// The instant the fake names for the screen, as `/api/vitro-parity/held` gives it to holdClock.
const HELD_AT = Date.UTC(2026, 11, 10, 12, 0, 0);

async function open(config, { coalesce = false, clock = false } = {}) {
  // As content.js injects them on HA's page: the held clock first (the run's screens hold it), then the hold.
  const scripts = [...(clock ? [pageScript('holdClock')] : []), pageScript('holdDashboardConfig')];
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  const page = await browser.newPage();
  let server = null;
  await page.routeWebSocket('ws://127.0.0.1:8123/api/websocket', (ws) => {
    server = ws;
    ws.onMessage((raw) => {
      const m = JSON.parse(raw);
      if (m.type !== 'lovelace/config') return;
      const answer = { id: m.id, type: 'result', success: true, result: config };
      const other = { id: 99, type: 'event', event: { a: 1 } };
      ws.send(JSON.stringify(coalesce ? [answer, other] : answer));
      if (!coalesce) ws.send(JSON.stringify(other));
    });
  });
  // HA's own origin (routed): a socket from about:blank isn't routed.
  await page.route('http://127.0.0.1:8123/', (r) => r.fulfill({ contentType: 'text/html', body: '<p>page</p>' }));
  await page.route('http://127.0.0.1:8123/api/vitro-parity/held', (r) => r.fulfill({ contentType: 'application/json', body: JSON.stringify({ now: HELD_AT }) }));
  await page.goto('http://127.0.0.1:8123/');
  for (const content of scripts) await page.addScriptTag({ content });
  await page.evaluate(() => {
    customElements.define('home-assistant', class extends HTMLElement {
      constructor() {
        super();
        this.__loadedFragmentTranslations = new Set();
        this.__inflightFragmentTranslations = new Map();
        this.hass = { localize: () => '' };
      }
    });
    document.body.appendChild(document.createElement('home-assistant'));
    window.gwGot = [];
    const KEY = 'ui.panel.lovelace.strategy.original-states.helpers';
    // The fragment in, as HA has it: in its bookkeeping, and its strings in hass.localize.
    window.gwFragment = () => {
      const ha = document.querySelector('home-assistant');
      ha.__inflightFragmentTranslations.delete('lovelace');
      ha.__loadedFragmentTranslations.add('lovelace');
      ha.hass = { localize: (k) => (k === KEY ? 'Helpers' : '') };
    };
    window.gwFragment.loading = () => document.querySelector('home-assistant').__inflightFragmentTranslations.set('lovelace', 1);
    // HA's bookkeeping says loaded, but hass.localize has none of its strings: `_loadFragmentTranslations` adds the
    // fragment in a `.finally` even when `_updateResources` gave up for a newer load (frontend 20261125.1).
    window.gwFragment.bookedOnly = () => {
      const ha = document.querySelector('home-assistant');
      ha.__loadedFragmentTranslations.add('lovelace');
      ha.hass = { localize: () => '' };
    };
    window.gwFragment.gone = () => { document.querySelector('home-assistant').hass = { localize: () => '' }; };
    return new Promise((ok) => {
      const ws = new WebSocket('ws://127.0.0.1:8123/api/websocket');
      // HA's own handler (home-assistant-js-websocket): addEventListener, reads `data`, one object or an array.
      ws.addEventListener('message', (ev) => {
        const m = JSON.parse(ev.data);
        for (const x of Array.isArray(m) ? m : [m]) window.gwGot.push(x.type === 'result' ? 'config' : 'event');
      });
      ws.addEventListener('open', () => { window.gwSocket = ws; ok(); });
    });
  });
  return { browser, page, server: () => server };
}

const ask = (page) => page.evaluate(() => window.gwSocket.send(JSON.stringify({ id: 7, type: 'lovelace/config', url_path: null, force: false })));
const got = (page) => page.evaluate(() => window.gwGot.slice());
/** Until the page's handler has had [n] messages, at most [ms]. */
const until = (page, n, ms = 3000) => page.waitForFunction((k) => window.gwGot.length >= k, n, { timeout: ms });

// The fake sends the config's answer before the event (or both in one coalesced message): once the event is in, an
// answer that wasn't held would be in too. So "the event, and no config" says the config is held.

test('config hold: a strategy dashboard waits for the lovelace fragment; the socket\'s other messages don\'t', { skip, timeout: 20_000 }, async () => {
  const { browser, page } = await open(STRATEGY);
  try {
    await page.evaluate(() => window.gwFragment.loading());
    await ask(page);
    await until(page, 1);
    assert.deepEqual(await got(page), ['event'], 'the event went on, the config waits');
    await page.evaluate(() => window.gwFragment());
    await until(page, 2);
    assert.deepEqual(await got(page), ['event', 'config']);
    const hold = await page.evaluate(() => window.__gwConfigHold);
    assert.equal(hold.timedOut, false);
    assert.ok(hold.ms >= 0 && hold.ms < 3000, `waited ${hold.ms} ms`);
  } finally {
    await browser.close();
  }
});

test('config hold: a coalesced answer is split, the config held', { skip, timeout: 20_000 }, async () => {
  const { browser, page } = await open(STRATEGY, { coalesce: true });
  try {
    await ask(page);
    await until(page, 1);
    assert.deepEqual(await got(page), ['event']);
    await page.evaluate(() => window.gwFragment());
    await until(page, 2);
    assert.deepEqual(await got(page), ['event', 'config']);
  } finally {
    await browser.close();
  }
});

test('config hold: with the texts already in, a dashboard goes on at once', { skip, timeout: 20_000 }, async () => {
  for (const config of [STRATEGY, PLAIN]) {
    const { browser, page } = await open(config);
    try {
      await page.evaluate(() => window.gwFragment());
      await ask(page);
      await until(page, 2);
      assert.deepEqual(await got(page), ['config', 'event']);
      assert.equal(await page.evaluate(() => window.__gwConfigHold), undefined);
    } finally {
      await browser.close();
    }
  }
});

test('config hold: a dashboard with no strategy waits for the lovelace fragment too (#3777)', { skip, timeout: 20_000 }, async () => {
  const { browser, page } = await open(PLAIN);
  try {
    await ask(page);
    await until(page, 1);
    assert.deepEqual(await got(page), ['event']);
    await page.evaluate(() => window.gwFragment());
    await until(page, 2);
    assert.deepEqual(await got(page), ['event', 'config']);
    assert.equal((await page.evaluate(() => window.__gwConfigHold)).timedOut, false);
  } finally {
    await browser.close();
  }
});

// Only a dashboard with no strategy: HA generates a strategy view without the backend's texts, and Vitro draws it so.
test("config hold: a dashboard with no strategy waits for the backend's state words, a strategy one doesn't", { skip, timeout: 30_000 }, async () => {
  for (const [config, waits] of [[PLAIN, true], [STRATEGY, false]]) {
    const { browser, page, server } = await open(config);
    try {
      await page.evaluate(() => { window.gwFragment(); window.gwSocket.send(JSON.stringify({ id: 5, type: 'frontend/get_translations', category: 'entity_component' })); });
      await ask(page);
      if (!waits) {
        await until(page, 2);
        assert.deepEqual(await got(page), ['config', 'event']);
        continue;
      }
      await until(page, 1);
      assert.deepEqual(await got(page), ['event'], 'held while the request is out');
      server().send(JSON.stringify({ id: 5, type: 'result', success: true, result: { resources: { 'component.light.state.on': 'On' } } }));
      await until(page, 2);
      await page.waitForTimeout(100);
      assert.deepEqual(await got(page), ['event', 'config'], "still held: the answer isn't in hass.localize yet");
      await page.evaluate(() => { const ha = document.querySelector('home-assistant'); const { localize } = ha.hass; ha.hass = { localize: (k) => (k === 'component.light.state.on' ? 'On' : localize(k)) }; });
      await until(page, 3);
      assert.deepEqual(await got(page), ['event', 'config', 'config']);
    } finally {
      await browser.close();
    }
  }
});

test('config hold: a fragment that never loads holds it 5 s at most', { skip, timeout: 30_000 }, async () => {
  const { browser, page } = await open(STRATEGY);
  try {
    await ask(page);
    await until(page, 1);
    assert.deepEqual(await got(page), ['event']);
    await until(page, 2, 8000);
    assert.deepEqual(await got(page), ['event', 'config']);
    const hold = await page.evaluate(() => window.__gwConfigHold);
    assert.equal(hold.timedOut, true);
    assert.ok(hold.ms >= 5000 && hold.ms < 7000, `waited ${hold.ms} ms`);
    // The strings just never came: the check itself ran, so the hook isn't broken.
    assert.equal(hold.broken, undefined);
  } finally {
    await browser.close();
  }
});

// A frontend that moves what the ready check reads (#1874): `home-assistant` is there, but the check can't run. The
// hold still ends at 5 s, and the page says the hook is broken, which the device run reports (lib/confighold.mjs).
for (const [what, mode, why] of [
  ['no hass.localize', 'none', /home-assistant has no hass\.localize/],
  ['a hass.localize that throws', 'throws', /hass\.localize threw: .*no resources/],
]) {
  test(`config hold: ${what} on home-assistant is reported as a broken hook`, { skip, timeout: 30_000 }, async () => {
    const { browser, page } = await open(STRATEGY);
    try {
      await page.evaluate((m) => {
        document.querySelector('home-assistant').hass = m === 'none' ? {} : { localize: () => { throw new Error('no resources'); } };
      }, mode);
      await ask(page);
      await until(page, 1);
      assert.deepEqual(await got(page), ['event']);
      await until(page, 2, 8000);
      const hold = await page.evaluate(() => window.__gwConfigHold);
      assert.equal(hold.timedOut, true);
      assert.match(String(hold.broken), why);
    } finally {
      await browser.close();
    }
  });
}

test('config hold: no home-assistant on the page yet times out without calling the hook broken', { skip, timeout: 30_000 }, async () => {
  const { browser, page } = await open(STRATEGY);
  try {
    await page.evaluate(() => document.querySelector('home-assistant').remove());
    await ask(page);
    await until(page, 2, 8000);
    const hold = await page.evaluate(() => window.__gwConfigHold);
    assert.equal(hold.timedOut, true);
    assert.equal(hold.broken, undefined);
  } finally {
    await browser.close();
  }
});

// HA's index.html has a static `<home-assistant>` from the first paint, and core.ts preloads `lovelace/config` before
// app.js upgrades it and sets `hass`: on a slow emulator the held answer can time out with no `hass` yet. That's HA
// still booting, not a broken hook.
test('config hold: home-assistant with no hass yet (HA booting) times out without calling the hook broken', { skip, timeout: 30_000 }, async () => {
  const { browser, page } = await open(STRATEGY);
  try {
    await page.evaluate(() => { document.querySelector('home-assistant').hass = undefined; });
    await ask(page);
    await until(page, 2, 8000);
    const hold = await page.evaluate(() => window.__gwConfigHold);
    assert.equal(hold.timedOut, true);
    assert.equal(hold.broken, undefined);
  } finally {
    await browser.close();
  }
});

// The check at the deadline is the last one: strings that are in by then let the config go as ready, not as a timeout,
// with the time it really waited. The page's performance.now is the test's, so that check is the one past 5 s.
test('config hold: strings in on the check at the deadline count as ready, with the real wait', { skip, timeout: 20_000 }, async () => {
  const { browser, page } = await open(STRATEGY);
  try {
    await page.evaluate(() => { window.gwNow = 1000; performance.now = () => window.gwNow; });
    await ask(page);
    await until(page, 1);
    assert.deepEqual(await got(page), ['event'], 'held');
    // The clock passes the deadline and the strings land before the next check runs.
    await page.evaluate(() => { window.gwNow = 1000 + 5400; window.gwFragment(); });
    await until(page, 2);
    assert.deepEqual(await got(page), ['event', 'config']);
    const hold = await page.evaluate(() => window.__gwConfigHold);
    assert.deepEqual(hold, { ms: 5400, timedOut: false });
  } finally {
    await browser.close();
  }
});

test('config hold: under the run\'s held clock (holdClock), a fragment that never loads still holds it 5 s at most', { skip, timeout: 30_000 }, async () => {
  const { browser, page } = await open(STRATEGY, { clock: true });
  try {
    assert.ok(await page.evaluate((at) => Date.now() - at < 1000, HELD_AT), 'the page\'s Date is held');
    await ask(page);
    await until(page, 1);
    assert.deepEqual(await got(page), ['event']);
    await until(page, 2, 8000);
    assert.deepEqual(await got(page), ['event', 'config']);
    const hold = await page.evaluate(() => window.__gwConfigHold);
    assert.equal(hold.timedOut, true);
    assert.ok(hold.ms >= 5000 && hold.ms < 7000, `waited ${hold.ms} ms`);
  } finally {
    await browser.close();
  }
});

test("config hold: HA's bookkeeping saying loaded isn't enough; it waits for the strings in hass.localize", { skip, timeout: 20_000 }, async () => {
  const { browser, page } = await open(STRATEGY);
  try {
    await page.evaluate(() => window.gwFragment.bookedOnly());
    await ask(page);
    await until(page, 1);
    assert.deepEqual(await got(page), ['event'], 'held while hass.localize has no lovelace strings');
    await page.evaluate(() => window.gwFragment());
    await until(page, 2);
    assert.deepEqual(await got(page), ['event', 'config']);
  } finally {
    await browser.close();
  }
});

test('config hold: a request is forgotten once its answer came; a later message with its id goes on at once', { skip, timeout: 20_000 }, async () => {
  const { browser, page, server } = await open(STRATEGY);
  try {
    await page.evaluate(() => window.gwFragment());
    await ask(page);
    await until(page, 2);
    assert.deepEqual(await got(page), ['config', 'event']);
    // Strings gone again (a language change): a message reusing the answered id isn't an answer the hook waits for.
    await page.evaluate(() => window.gwFragment.gone());
    server().send(JSON.stringify({ id: 7, type: 'result', success: true, result: STRATEGY }));
    server().send(JSON.stringify({ id: 98, type: 'event', event: { b: 2 } }));
    await until(page, 4);
    assert.deepEqual(await got(page), ['config', 'event', 'config', 'event']);
  } finally {
    await browser.close();
  }
});
