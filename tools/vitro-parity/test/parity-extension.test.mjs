// The device run's content script (engine-vitro's androidTest asset parity-extension/content.js) runs in GeckoView on
// the emulator only. This runs its page-world boot in a stub page, to check what it hands HA's page before HA's code
// runs: node --test tools/vitro-parity/test (touches nothing).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { runInContext, createContext } from 'node:vm';

const SOURCE = readFileSync(fileURLToPath(new URL('../../../engines/engine-vitro/src/androidTest/assets/parity-extension/content.js', import.meta.url)), 'utf8');

/** Runs the content script on a stub page and returns what the page-world boot did. */
function boot({ control = 'http://127.0.0.1:18444', now = undefined, pathname = '/' } = {}) {
  const faces = [];
  const loads = [];
  const storage = new Map();
  const origin = 'http://127.0.0.1:8123';
  class FontFace {
    constructor(family, source, descriptors) { Object.assign(this, { family, source, descriptors }); faces.push(this); }
    load() { loads.push(this); return Promise.resolve(this); }
  }
  const window = {};
  const stored = {};
  const context = createContext({
    window, FontFace,
    // The extension's storage (the run's control server and frozen instant, for the island pages); never rejects here.
    browser: { storage: { local: {
      set: (v) => { Object.assign(stored, v); return Promise.resolve(); },
      get: () => Promise.resolve({ ...stored }),
    } } }, URLSearchParams, JSON, Date, Promise, String, Object, Array, Map, Set, Math, console,
    location: { hostname: '127.0.0.1', origin, pathname, href: origin + '/',
      search: `?gw_dark=1&gw_control=${encodeURIComponent(control)}` + (now === undefined ? '' : `&gw_now=${now}`) },
    sessionStorage: { getItem: (k) => storage.get(k) ?? null, setItem: (k, v) => storage.set(k, String(v)) },
    localStorage: { getItem: (k) => storage.get(k) ?? null, setItem: (k, v) => storage.set(k, String(v)), removeItem: (k) => storage.delete(k) },
    // The page's timers and requests never run here: the boot only sets them up.
    setInterval: () => 0, fetch: () => Promise.reject(new Error('no network')), performance: { now: () => 0 },
    document: {
      fonts: { add: (f) => faces.includes(f) || faces.push(f) },
      querySelector: () => null, querySelectorAll: () => [], createElement: () => ({ remove() {} }),
      head: { appendChild(el) { runInContext(el.textContent, context); } },
    },
  });
  window.top = window;
  context.window = window;
  runInContext(SOURCE, context);
  return { faces, loads, origin, context, stored };
}

/** What the stub page's own code gets from [expr], after the boot. */
const inPage = (context, expr) => runInContext(expr, context);

test('the page gets HA\'s Roboto faces loaded before HA draws, with the sources HA\'s own faces have', () => {
  const { faces, loads, origin } = boot();
  const roboto = faces.filter((f) => f.family === 'Roboto');
  assert.deepEqual(roboto.map((f) => f.descriptors.weight), ['100', '300', '400', '500', '700', '900']);
  for (const f of roboto) assert.equal(f.descriptors.style, 'normal');
  const regular = roboto.find((f) => f.descriptors.weight === '400');
  // src/resources/roboto.ts: the system's file by its two names, then the woff2 HA serves under /static.
  assert.equal(regular.source, `local("Roboto Regular"), local("Roboto-Regular"), url(${origin}/static/fonts/roboto/Roboto-Regular.woff2) format("woff2")`);
  assert.deepEqual(roboto.filter((f) => !loads.includes(f)), [], 'each face starts loading at once');
});

test('the Roboto faces come without the run\'s control server too', () => {
  const { faces } = boot({ control: '' });
  assert.equal(faces.filter((f) => f.family === 'Roboto').length, 6);
});

test('Inter still comes from the control server', () => {
  const { faces } = boot();
  const inter = faces.find((f) => f.family === 'Inter');
  assert.ok(inter && inter.source.startsWith('url(http://127.0.0.1:18444/font/inter.ttf)'));
  assert.equal(inter.descriptors.weight, '100 900');
});

// The frozen clock. The fake's instant of home.json (10:08 in its zone) is what the run passes; any made-up one does here.
const AT = Date.UTC(2026, 10, 12, 15, 8, 20, 250);

test("with gw_now the page's wall clock reads that instant: new Date(), Date.now() and Date()", () => {
  const { context } = boot({ now: AT });
  assert.equal(inPage(context, 'Date.now()'), AT);
  assert.equal(inPage(context, 'new Date().getTime()'), AT);
  assert.equal(inPage(context, 'new Date().toISOString()'), '2026-11-12T15:08:20.250Z');
  assert.equal(inPage(context, 'Date()'), new Date(AT).toString());
  // HA's timerTimeRemaining: finishes_at minus new Date().getTime(), and so every draw of the timer reads the same.
  const left = (finishes) => inPage(context, `Math.max((new Date(${JSON.stringify(finishes)}).getTime() - new Date().getTime()) / 1000, 0)`);
  assert.equal(left('2026-11-12T15:21:00.000Z'), 760 - 0.25);
  assert.equal(left('2026-11-12T15:21:00.000Z'), 760 - 0.25);
});

test('the frozen clock moves with nothing: not with real time passing, not between draws', async () => {
  const { context } = boot({ now: AT });
  const a = inPage(context, 'Date.now()');
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(inPage(context, 'Date.now()'), a);
  assert.equal(inPage(context, 'new Date().getSeconds() + ":" + new Date().getMinutes()'), inPage(context, 'new Date().getSeconds() + ":" + new Date().getMinutes()'));
});

test('only the wall clock is frozen: dates with arguments, parse, UTC and performance.now() are the real ones', () => {
  const { context } = boot({ now: AT });
  assert.equal(inPage(context, 'new Date(0).getTime()'), 0);
  assert.equal(inPage(context, 'new Date(2026, 0, 2, 3, 4, 5).getFullYear()'), 2026);
  assert.equal(inPage(context, 'new Date("2020-01-01T00:00:00Z").getTime()'), Date.UTC(2020, 0, 1));
  assert.equal(inPage(context, 'Date.parse("2020-01-01T00:00:00Z")'), Date.UTC(2020, 0, 1));
  assert.equal(inPage(context, 'Date.UTC(2020, 0, 1)'), Date.UTC(2020, 0, 1));
  assert.equal(inPage(context, 'new Date() instanceof Date && new Date(5) instanceof Date'), true);
  assert.equal(inPage(context, 'Date.name'), 'Date');
  // The animation clock and the timers aren't touched: performance.now() is the stub page's own.
  assert.equal(inPage(context, 'performance.now()'), 0);
  assert.equal(inPage(context, 'typeof setInterval'), 'function');
});

test('without gw_now (or with 0, or an empty one) the clock is the real one', () => {
  for (const now of [undefined, '', 0, 'x']) {
    const { context } = boot({ now });
    assert.notEqual(inPage(context, 'Date.now()'), AT, `gw_now=${now}`);
    assert.ok(Math.abs(inPage(context, 'Date.now()') - Date.now()) < 5000, `gw_now=${now}`);
  }
});

test("the instant is kept for the screen's island pages, and none is kept for a screen that doesn't freeze", () => {
  assert.equal(boot({ now: AT }).stored.gw_now, AT);
  assert.equal(boot({}).stored.gw_now, null);
});

test("an island page (Vitro's own server, no query) takes the instant HA's page left in the extension's storage", async () => {
  const first = boot({ now: AT });
  // The island's page: same extension storage, an island's path, no gw_ parameters at all.
  const stored = first.stored;
  const window = {};
  const injected = [];
  const context = createContext({
    window, JSON, Date, Promise, String, Object, Array, Map, Set, Math, URLSearchParams, Reflect, console,
    browser: { storage: { local: { set: () => Promise.resolve(), get: () => Promise.resolve({ ...stored }) } } },
    location: { hostname: '127.0.0.1', origin: 'http://127.0.0.1:9', pathname: '/__vitro/island/abc123', search: '', href: 'http://127.0.0.1:9/__vitro/island/abc123' },
    sessionStorage: { getItem: () => null, setItem() {} }, localStorage: { getItem: () => null, setItem() {}, removeItem() {} },
    setInterval: () => 0, fetch: () => Promise.reject(new Error('no network')), performance: { now: () => 0 },
    document: { querySelector: () => null, querySelectorAll: () => [], createElement: () => ({ remove() {} }),
      head: { appendChild(el) { injected.push(el.textContent); runInContext(el.textContent, context); } } },
  });
  window.top = window;
  context.window = window;
  runInContext(SOURCE, context);
  await new Promise((r) => setTimeout(r, 0));
  assert.equal(runInContext('Date.now()', context), AT);
  assert.ok(injected.length >= 2, 'the island report is injected too');
});
