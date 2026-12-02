// The device run's content script (engine-vitro's androidTest asset parity-extension/content.js) runs in GeckoView on
// the emulator only. This runs its page-world boot in a stub page, to check what it hands HA's page before HA's code
// runs: node --test tools/vitro-parity/test (touches nothing).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { runInContext, createContext } from 'node:vm';

const SOURCE = readFileSync(fileURLToPath(new URL('../../../engines/engine-vitro/src/androidTest/assets/parity-extension/content.js', import.meta.url)), 'utf8');

/**
 * A stub of the page's XMLHttpRequest: the fake Home Assistant's answer to `GET /api/vitro-parity/held` is [held] (an
 * instant, `{}` for none, or 'fail' for no fake at all), and [asked] records each request (its URL and whether it was
 * synchronous).
 */
function heldXhr(held, asked) {
  return class {
    open(method, url, async) { this.req = { method, url, sync: async === false }; }
    send() {
      asked.push(this.req);
      if (held === 'fail') throw new Error('no network');
      this.status = 200;
      this.responseText = JSON.stringify(typeof held === 'number' ? { now: held } : (held ?? {}));
    }
  };
}

/** Runs the content script on a stub page and returns what the page-world boot did. */
function boot({ control = 'http://127.0.0.1:18444', held = undefined, pathname = '/' } = {}) {
  const faces = [];
  const loads = [];
  const asked = [];
  const injected = [];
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
    // The extension's storage (the run's control server, for the island pages); never rejects here.
    browser: { storage: { local: {
      set: (v) => { Object.assign(stored, v); return Promise.resolve(); },
      get: () => Promise.resolve({ ...stored }),
    } } }, URLSearchParams, JSON, Date, Promise, String, Object, Array, Map, Set, Math, Number, Reflect, console,
    XMLHttpRequest: heldXhr(held, asked),
    location: { hostname: '127.0.0.1', origin, pathname, href: origin + pathname,
      search: pathname.includes('/__vitro/island/') ? '' : `?gw_dark=1&gw_control=${encodeURIComponent(control)}` },
    sessionStorage: { getItem: (k) => storage.get(k) ?? null, setItem: (k, v) => storage.set(k, String(v)) },
    localStorage: { getItem: (k) => storage.get(k) ?? null, setItem: (k, v) => storage.set(k, String(v)), removeItem: (k) => storage.delete(k) },
    // The page's timers and requests never run here: the boot only sets them up.
    setInterval: () => 0, fetch: () => Promise.reject(new Error('no network')), performance: { now: () => 0 },
    requestAnimationFrame: () => 0,
    document: {
      fonts: { add: (f) => faces.includes(f) || faces.push(f) },
      querySelector: () => null, querySelectorAll: () => [], createElement: () => ({ remove() {} }),
      head: { appendChild(el) { injected.push(el.textContent); runInContext(el.textContent, context); } },
    },
  });
  window.top = window;
  context.window = window;
  runInContext(SOURCE, context);
  return { faces, loads, origin, context, stored, asked, injected };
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

// The held clock. The fake's instant of home.json (10:08 in its zone) is what the run holds; any made-up one does here.
const AT = Date.UTC(2026, 10, 12, 15, 8, 20, 250);

test("the page asks the fake for the screen's instant once, synchronously, before anything else it injects", () => {
  const { asked, injected } = boot({ held: AT });
  assert.deepEqual(asked, [{ method: 'GET', url: '/api/vitro-parity/held', sync: true }]);
  // The clock is the first script the page gets: HA's own code, and the boot's, find Date already held.
  assert.match(injected[0], /vitro-parity\/held/);
});

// The page's reads of the clock are 1 ms apart (below), the boot's own among them: a read is the instant plus 0 to 999 ms.
const inInstant = (v) => v >= AT && v <= AT + 999;

test("with an instant the page's wall clock reads it: new Date(), Date.now() and Date()", () => {
  const { context } = boot({ held: AT });
  assert.ok(inInstant(inPage(context, 'Date.now()')));
  assert.ok(inInstant(inPage(context, 'new Date().getTime()')));
  assert.equal(inPage(context, 'new Date().toISOString()').slice(0, 20), '2026-11-12T15:08:20.');
  assert.equal(inPage(context, 'new Date(Date()).getTime()'), Math.floor(AT / 1000) * 1000);
  // HA's timerTimeRemaining: finishes_at minus new Date().getTime(); a timer shows whole seconds, and every draw reads
  // the same ones.
  const left = (finishes) => inPage(context, `Math.floor(Math.max((new Date(${JSON.stringify(finishes)}).getTime() - new Date().getTime()) / 1000, 0))`);
  assert.equal(left('2026-11-12T15:21:00.000Z'), 759);
  assert.equal(left('2026-11-12T15:21:00.000Z'), 759);
  // A playing media player's position: media_position plus the seconds since media_position_updated_at (HA's
  // getCurrentProgress), shown in whole seconds, the same on every draw.
  const pos = () => inPage(context, `Math.floor(92 + (Date.now() - new Date('2026-11-12T15:07:20.250Z').getTime()) / 1000)`);
  assert.equal(pos(), 152);
  assert.equal(pos(), 152);
});

test("the held clock moves with nothing real: not with real time passing, and never out of the instant's second", async () => {
  // The run's instant is a whole second (device.mjs: the fake's `now` rounded), so 999 ms on is still its second.
  const SEC = AT - 250;
  const { context } = boot({ held: SEC });
  const a = inPage(context, 'Date.now()');
  await new Promise((r) => setTimeout(r, 30));
  // 30 ms of real time moved it by one read (1 ms), no more.
  assert.equal(inPage(context, 'Date.now()'), a + 1);
  // However often the page reads it, its second and minute stay the instant's: 5000 reads end 999 ms on.
  assert.equal(inPage(context, 'let t = 0; for (let i = 0; i < 5000; i++) t = Date.now(); t'), SEC + 999);
  assert.equal(inPage(context, 'new Date().getSeconds() + ":" + new Date().getMinutes()'), new Date(SEC).getSeconds() + ':' + new Date(SEC).getMinutes());
});

test('no two reads of the held clock are the same millisecond, until it is 999 ms on: a window start read twice differs', () => {
  const { context } = boot({ held: AT });
  // HA's history card requests from `now - 6 h`, then its chart's x-axis starts at `now - 6 h` again: the second is
  // later, as on a live clock, so the step a chart draws at the first lies outside the second's plot.
  const six = 6 * 3600 * 1000;
  const request = inPage(context, `Date.now() - ${six}`);
  const axis = inPage(context, `new Date(new Date().getTime() - ${six}).getTime()`);
  assert.ok(axis > request, `${axis} > ${request}`);
  assert.ok(inInstant(request + six) && inInstant(axis + six));
});

test('only the wall clock is held: dates with arguments, parse, UTC, subclasses and performance.now() are the real ones', () => {
  const { context } = boot({ held: AT });
  assert.equal(inPage(context, 'new Date(0).getTime()'), 0);
  assert.equal(inPage(context, 'new Date(2026, 0, 2, 3, 4, 5).getFullYear()'), 2026);
  assert.equal(inPage(context, 'new Date("2020-01-01T00:00:00Z").getTime()'), Date.UTC(2020, 0, 1));
  assert.equal(inPage(context, 'Date.parse("2020-01-01T00:00:00Z")'), Date.UTC(2020, 0, 1));
  assert.equal(inPage(context, 'Date.UTC(2020, 0, 1)'), Date.UTC(2020, 0, 1));
  assert.equal(inPage(context, 'new Date() instanceof Date && new Date(5) instanceof Date'), true);
  assert.equal(inPage(context, 'Date.name'), 'Date');
  // A library's own Date subclass keeps its prototype and reads the held instant too.
  const sub = inPage(context, 'class D extends Date { tag() { return "d"; } }; const d = new D(); d.tag() + d.getTime()');
  assert.ok(sub.startsWith('d') && inInstant(Number(sub.slice(1))), sub);
  // The animation clock and the timers aren't touched: performance.now() is the stub page's own.
  assert.equal(inPage(context, 'performance.now()'), 0);
  assert.equal(inPage(context, 'typeof setInterval'), 'function');
});

test('with no instant for the screen, a bad one, or no fake to ask, the clock is the real one', () => {
  for (const held of [undefined, {}, { now: 0 }, { now: 'x' }, 'fail']) {
    const { context } = boot({ held });
    assert.notEqual(inPage(context, 'Date.now()'), AT, JSON.stringify(held));
    assert.ok(Math.abs(inPage(context, 'Date.now()') - Date.now()) < 5000, JSON.stringify(held));
  }
});

test("an island page (Vitro's own server, no query) asks for no instant: Vitro writes it into the page", () => {
  // A synchronous request through the island server waited behind every card script the screen's island pages had
  // preloaded from it, and held each page at its first line for seconds (CI's b120: its two wide Mushroom lock islands
  // drew no icons). The instant is in the page already (WebIslandCardView.heldClockScript, IslandHeldClockTest).
  const { context, asked, injected } = boot({ held: AT, pathname: '/0123456789abcdef0123456789abcdef/__vitro/island/abc123' });
  assert.deepEqual(asked, []);
  assert.ok(!injected.some((src) => /vitro-parity\/held/.test(src)));
  // The page's own Date is left as the page has it.
  assert.equal(runInContext('Date', context), Date);
  // And it holds its animations still, as the capture's probe does on HA's page.
  assert.ok(injected.some((src) => /iterations === Infinity/.test(src)));
});

test("an island page stills its animations on a timer, never on animation frames", () => {
  // A frame loop kept every island page painting every frame: on CI's emulator a screen's islands drew seconds after
  // their pages were done, and two lock icons were captured missing (PR #1419, b120).
  const { injected } = boot({ held: AT, pathname: '/0123456789abcdef0123456789abcdef/__vitro/island/abc123' });
  const src = injected.find((s) => /iterations === Infinity/.test(s));
  const calls = [];
  const anim = (iterations) => ({
    effect: { getComputedTiming: () => ({ iterations }) },
    cancel() { calls.push(['cancel', iterations]); },
    finish() { calls.push(['finish', iterations]); },
  });
  let frames = 0;
  const timers = [];
  const page = createContext({
    document: {
      getAnimations: () => [anim(Infinity), anim(1)],
      querySelectorAll: () => [],
    },
    requestAnimationFrame: () => { frames++; return 0; },
    setInterval: (fn, ms) => { timers.push([fn, ms]); return 1; },
  });
  runInContext(src, page);
  assert.deepEqual(calls, [['cancel', Infinity], ['finish', 1]]);
  assert.equal(frames, 0);
  assert.equal(timers.length, 1);
  assert.equal(timers[0][1], 100);
  timers[0][0]();
  assert.equal(calls.length, 4);
  assert.equal(frames, 0);
});

test("HA's page holds no animation loop of its own: the capture's probe stills it", () => {
  const { injected } = boot({ held: AT });
  assert.ok(!injected.some((src) => /iterations === Infinity/.test(src)));
});
