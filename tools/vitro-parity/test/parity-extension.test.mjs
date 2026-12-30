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

/**
 * Runs the content script on a stub page and returns what the page-world boot did. [pageFaces] are the faces the page's
 * own `@font-face` rules put in `document.fonts` (HA's, once its code has run: [haFaces]), and [elements] what the
 * page's tree holds (`querySelectorAll('*')`), and [extra] any other page globals a test gives it. The page's timers
 * don't run by themselves: `timers` holds them.
 */
function boot({ control = 'http://127.0.0.1:18444', dark = true, held = undefined, pathname = '/', search = null, pageFaces = [], elements = [], ha = null, stored: storedInit = {}, localInit = {}, extra = {} } = {}) {
  const faces = [];
  const loads = [];
  const asked = [];
  const injected = [];
  const timers = [];
  const storage = new Map(Object.entries(localInit));
  const origin = 'http://127.0.0.1:8123';
  class FontFace {
    constructor(family, source, descriptors) { Object.assign(this, { family, source, descriptors }); faces.push(this); }
    load() { loads.push(this); return Promise.resolve(this); }
  }
  const window = {};
  const stored = { ...storedInit };
  const context = createContext({
    window, FontFace, Element: class { attachShadow() { return {}; } },
    // The extension's storage (the run's control server, for the island pages); never rejects here.
    browser: { storage: { local: {
      set: (v) => { Object.assign(stored, v); return Promise.resolve(); },
      get: () => Promise.resolve({ ...stored }),
    } } }, URLSearchParams, JSON, Date, Promise, String, Object, Array, Map, Set, Math, Number, Reflect, console,
    CustomEvent: class CustomEvent { constructor(type, init) { this.type = type; this.detail = init?.detail; this.bubbles = !!init?.bubbles; this.composed = !!init?.composed; } },
    XMLHttpRequest: heldXhr(held, asked),
    location: { hostname: '127.0.0.1', origin, pathname, href: origin + pathname + (search ?? ''),
      search: search ?? (pathname.includes('/__vitro/island/') ? '' : `?gw_dark=${dark ? 1 : 0}&gw_control=${encodeURIComponent(control)}`) },
    history: { length: 1, pushed: [], pushState(s, t, u) { this.pushed.push(u); this.length++; } },
    sessionStorage: { getItem: (k) => storage.get(k) ?? null, setItem: (k, v) => storage.set(k, String(v)) },
    localStorage: { getItem: (k) => storage.get(k) ?? null, setItem: (k, v) => storage.set(k, String(v)), removeItem: (k) => storage.delete(k) },
    // The page's timers and requests never run here: the boot only sets them up (a test runs one from `timers`).
    setInterval: (fn, ms) => { timers.push({ fn, ms, cleared: false }); return timers.length; },
    clearInterval: (id) => { if (timers[id - 1]) timers[id - 1].cleared = true; },
    fetch: () => Promise.reject(new Error('no network')), performance: { now: () => 0 },
    requestAnimationFrame: () => 0,
    document: {
      fonts: {
        add: (f) => faces.includes(f) || faces.push(f),
        forEach: (fn) => [...pageFaces, ...faces].forEach(fn),
      },
      querySelector: (sel) => (sel === 'home-assistant' ? ha : null), querySelectorAll: () => elements, createElement: () => ({ remove() {} }),
      head: { appendChild(el) { injected.push(el.textContent); runInContext(el.textContent, context); } },
    },
    // A test's own page globals (customElements, matchMedia, the window's size).
    ...extra,
  });
  window.top = window;
  context.window = window;
  runInContext(SOURCE, context);
  return { faces, loads, origin, context, stored, asked, injected, timers };
}

/**
 * HA's six Roboto faces as its `@font-face` rules put them in `document.fonts` (CSS-connected, family quoted as
 * GeckoView reports it): unloaded until something asks, loaded on [load], which the test can hold back with [gate].
 */
function haFaces(gate = Promise.resolve()) {
  const loads = [];
  const faces = [100, 300, 400, 500, 700, 900].map((weight) => {
    const face = {
      family: '"Roboto"', weight: String(weight), status: 'unloaded',
      load() { loads.push(face); face.status = 'loading'; face.loaded = gate.then(() => { face.status = 'loaded'; return face; }); return face.loaded; },
    };
    return face;
  });
  return { faces, loads };
}

/** An `ha-chart-base` whose ECharts instance counts its `resize()` calls (ECharts renders the whole chart again). */
function chartBase() {
  const el = { localName: 'ha-chart-base', resized: 0 };
  el.chart = { resize() { el.resized++; } };
  return el;
}

/** Runs every timer the boot set up at [ms] once, as the page's event loop would. */
const tick = (timers, ms) => { for (const t of timers) if (t.ms === ms && !t.cleared) t.fn(); };

/** What the stub page's own code gets from [expr], after the boot. */
const inPage = (context, expr) => runInContext(expr, context);

test('the page gets no Roboto faces of the run\'s own: every Roboto text and canvas takes HA\'s', () => {
  // Copies of HA's faces added here were the ones HA's charts took, and GeckoView drew every chart's y labels by the
  // system Roboto's rule under them (runs 46891349949 and 46932897871), where HA's own faces draw them by their own.
  for (const control of ['http://127.0.0.1:18444', '']) {
    const { faces } = boot({ control });
    assert.deepEqual(faces.filter((f) => f.family === 'Roboto'), [], `control ${JSON.stringify(control)}`);
  }
});

test("HA's own Roboto faces start loading as soon as HA's page defines them", () => {
  const page = haFaces(new Promise(() => {}));
  const pageFaces = [];
  const { timers } = boot({ pageFaces });
  // Before HA's code has run there is nothing to load, and the boot keeps looking.
  tick(timers, 50);
  assert.equal(page.loads.length, 0);
  pageFaces.push(...page.faces);
  tick(timers, 50);
  assert.deepEqual(page.loads.map((f) => f.weight), ['100', '300', '400', '500', '700', '900']);
  // Once asked, it asks no more: the timer is done.
  tick(timers, 50);
  assert.equal(page.loads.length, 6);
});

test("a page that never defines HA's Roboto stops looking after 30 s, and one that defines it late is still asked", () => {
  // The 50 ms timer cleared only once it found a face: a page without HA's (an island page, one that failed to load)
  // kept it for its whole life.
  const roboto = (timers) => timers.filter((t) => t.ms === 50);
  {
    const { timers } = boot();
    for (let i = 0; i < 599; i++) tick(timers, 50);
    assert.equal(roboto(timers)[0].cleared, false, 'still looking at 29.95 s');
    tick(timers, 50);
    assert.equal(roboto(timers)[0].cleared, true, 'done at 30 s');
  }
  {
    const page = haFaces(new Promise(() => {}));
    const pageFaces = [];
    const { timers } = boot({ pageFaces });
    for (let i = 0; i < 500; i++) tick(timers, 50);
    pageFaces.push(...page.faces);
    tick(timers, 50);
    assert.equal(page.loads.length, 6, 'faces defined at 25 s are loaded');
    assert.equal(roboto(timers)[0].cleared, true);
  }
});

test("every chart drawn before HA's Roboto was in is drawn again once it is, and not before", async () => {
  let release;
  const page = haFaces(new Promise((r) => { release = r; }));
  const chart = chartBase();
  const { timers } = boot({ pageFaces: page.faces, elements: [{ localName: 'div' }, chart] });
  tick(timers, 50);
  await new Promise((r) => setTimeout(r, 5));
  assert.equal(chart.resized, 0, 'a redraw while the faces load would draw the fallback again');
  release();
  await new Promise((r) => setTimeout(r, 5));
  assert.equal(chart.resized, 1);
});

test('a face that fails to load still lets the charts draw again with what the page has', async () => {
  const page = haFaces(Promise.reject(new Error('no font')));
  const chart = chartBase();
  const { timers } = boot({ pageFaces: page.faces, elements: [chart] });
  tick(timers, 50);
  await new Promise((r) => setTimeout(r, 5));
  assert.equal(chart.resized, 1);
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

// A playing media player's timer (mini-media-player's trackProgress, HA's media control): every second, on a
// setInterval, the position media_position plus the seconds since media_position_updated_at.
const TRACK = `setInterval(() => __positions.push(92 + (Date.now() - ${AT - 60000}) / 1000), 1000)`;
const tickAll = (timers, fromIndex) => timers.slice(fromIndex).forEach((t) => t.fn());

test("a timer's tick reads the end of the instant's second every time, however often the page reads the clock between", () => {
  // #1297: on a device screen of two dozen cards HA's page read the clock about ten times a second, so the clock crept
  // through a capture and mini-media-player's bar at 498 px grew a device pixel every half minute, while Vitro's island
  // page, which reads it far less, stood still a few ms past the instant.
  const { context, timers } = boot({ held: AT });
  const from = timers.length;
  inPage(context, `globalThis.__positions = []; ${TRACK}; 0`);
  for (let tick = 0; tick < 4; tick++) {
    // Between two ticks, the rest of the page reads the clock 300 times (cards, relative times, a chart's window).
    inPage(context, 'for (let i = 0; i < 300; i++) Date.now(); 0');
    tickAll(timers, from);
  }
  assert.equal(inPage(context, 'JSON.stringify(__positions)'), '[152.999,152.999,152.999,152.999]');
});

test("a tick counts no read: the clock outside it creeps on from where it was, and a chart's two reads still differ", () => {
  const { context, timers } = boot({ held: AT });
  const from = timers.length;
  inPage(context, `globalThis.__positions = []; ${TRACK}; 0`);
  const before = inPage(context, 'Date.now()');
  for (let i = 0; i < 50; i++) tickAll(timers, from);
  assert.equal(inPage(context, 'Date.now()'), before + 1);
  // A chart redrawn by its own timer (HA's history graph, every 10 s to 5 min) draws its axis no earlier than the window
  // it asked for outside one, as on a live clock.
  const six = 6 * 3600 * 1000;
  const request = inPage(context, `Date.now() - ${six}`);
  inPage(context, `globalThis.__axis = null; setInterval(() => { __axis = new Date().getTime() - ${six}; }, 10000); 0`);
  tickAll(timers, timers.length - 1);
  assert.ok(inPage(context, '__axis') > request);
  // A timer handed a string, or nothing to call, is the page's own business.
  assert.equal(typeof inPage(context, 'setInterval("0", 1000)'), 'number');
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

test("an island page keeps what its card said when it couldn't be made, for its report", () => {
  // island-bridge.js tells the panel `cardError` (what the card's setConfig threw) over its socket; the island's report
  // to the run carries it, so a missed island's report line says why (#1599, b226b's template button-cards).
  const { injected } = boot({ held: AT, pathname: '/0123456789abcdef0123456789abcdef/__vitro/island/abc123' });
  const hook = injected.find((s) => /__vitroParityCardError/.test(s) && /prototype\.send/.test(s));
  assert.ok(hook, 'the hook is injected');
  const sent = [];
  class WebSocket { send(data) { sent.push(data); } }
  const page = createContext({ window: {}, JSON, String });
  page.window.WebSocket = WebSocket;
  page.WebSocket = WebSocket;
  runInContext(hook, page);
  const ws = new page.window.WebSocket();
  ws.send(JSON.stringify({ type: 'cardError', message: "Button-card template 'x' is missing!" }) + '\n');
  assert.equal(page.window.__vitroParityCardError.message, "Button-card template 'x' is missing!");
  // The socket still gets every line, and a card defined later clears it.
  ws.send(JSON.stringify({ type: 'cardDefined' }) + '\n');
  assert.equal(page.window.__vitroParityCardError, null);
  assert.equal(sent.length, 2);
  // And the island's report (islandReport, injected once the run's control server is known) carries it.
  assert.match(SOURCE, /cardError: \(window\.__vitroParityCardError/);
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

/**
 * HA's `ha-marquee-text` (frontend 20261125.1, src/components/ha-marquee-text.ts) as it steps, over a stub `Element`
 * whose `attachShadow` the hold may have wrapped: its constructor gives the element its own `_animate`, connecting
 * attaches its shadow root (Lit's createRenderRoot), and its first update runs `_setupAnimation`. The span overflows
 * its container by [overflow] px. Animation frames and the pause's timeouts run only when the test says (`frame()`,
 * `pause()`).
 */
const MARQUEE = (overflow) => `
  const frames = new Map(); const pauses = new Map(); let ids = 0;
  globalThis.requestAnimationFrame = (fn) => { frames.set(++ids, fn); return ids; };
  globalThis.cancelAnimationFrame = (id) => frames.delete(id);
  globalThis.setTimeout = (fn) => { pauses.set(++ids, fn); return ids; };
  globalThis.clearTimeout = (id) => pauses.delete(id);
  const run = (m) => { const due = [...m.values()]; m.clear(); due.forEach((fn) => fn()); };
  globalThis.frame = () => run(frames);
  globalThis.pause = () => run(pauses);
  globalThis.pending = () => frames.size + pauses.size;
  class Marquee extends Element {
    constructor() {
      super();
      this.localName = 'ha-marquee-text'; this.speed = 10; this.pauseDuration = 1500; this.pauseOnHover = true;
      this._direction = 'left'; this._position = 0; this._maxOffset = 0;
      this._animate = () => {
        const t = this.speed * (1 / 60);
        let e = false;
        if (this._direction === 'left') { this._position -= t; if (this._position <= -this._maxOffset) { this._position = -this._maxOffset; this._direction = 'right'; e = true; } }
        else { this._position += t; if (this._position >= 0) { this._position = 0; this._direction = 'left'; e = true; } }
        this._textSpan.style.transform = 'translateX(' + this._position + 'px)';
        if (e) this._pauseTimeout = setTimeout(() => { this._pauseTimeout = undefined; this._animationFrame = requestAnimationFrame(this._animate); }, this.pauseDuration);
        else this._animationFrame = requestAnimationFrame(this._animate);
      };
    }
    connect() {
      this.attachShadow({ mode: 'open' });
      this._textSpan = { offsetWidth: 256 + ${overflow}, style: {} }; this._container = { offsetWidth: 256 };
      this._setupAnimation();
    }
    _setupAnimation() {
      this._position = 0; this._direction = 'left';
      this._maxOffset = Math.max(0, this._textSpan.offsetWidth - this._container.offsetWidth);
      this._textSpan.style.transform = 'translateX(0px)';
      if (this._animationFrame) cancelAnimationFrame(this._animationFrame);
      if (this._pauseTimeout) { clearTimeout(this._pauseTimeout); this._pauseTimeout = undefined; }
      this._animate();
    }
    _handleMouseLeave() { if (this.pauseOnHover && !this._animationFrame && !this._pauseTimeout) this._animate(); }
  }
  globalThis.Marquee = Marquee;`;

/** A page with a stub `Element` (and [hold], the extension's script, run first, as before HA's code) and HA's marquee. */
function marqueePage(hold, overflow) {
  const page = createContext({ Math });
  runInContext('globalThis.Element = class { attachShadow(o) { this.shadowRoot = { mode: o.mode }; return this.shadowRoot; } };', page);
  if (hold) runInContext(hold, page);
  runInContext(MARQUEE(overflow), page);
  return page;
}

test("without the hold, HA's marquee steps a text that overflows by a px a sixth of a px each frame (the control)", () => {
  // CI's failing captures: locale-fr-clock's date at 324 px, 2 and 3 such steps left of where the probe read it.
  const page = marqueePage(null, 1);
  runInContext('m = new Marquee(); m.connect(); frame(); frame();', page);
  assert.equal(runInContext('m._textSpan.style.transform', page), 'translateX(-0.5px)');
});

test("HA's marquee stands at its start for good, on HA's page and in an island's: never a step, frame or pause", () => {
  for (const pathname of ['/', '/0123456789abcdef0123456789abcdef/__vitro/island/abc123']) {
    const { injected } = boot({ held: AT, pathname });
    const hold = injected.find((src) => /ha-marquee-text/.test(src));
    assert.ok(hold, `${pathname}: the hold is injected`);
    const page = marqueePage(hold, 139);
    runInContext('m = new Marquee(); m.connect();', page);
    // HA's setup still measured the overflow and put the text at 0.
    assert.equal(runInContext('m._maxOffset', page), 139, pathname);
    assert.equal(runInContext('m._textSpan.style.transform', page), 'translateX(0px)', pathname);
    runInContext('frame(); pause(); frame(); m._handleMouseLeave(); frame(); pause();', page);
    assert.equal(runInContext('m._position', page), 0, pathname);
    assert.equal(runInContext('m._textSpan.style.transform', page), 'translateX(0px)', pathname);
    assert.equal(runInContext('pending()', page), 0, pathname);
  }
});

test("the hold leaves every other element's shadow root as it was", () => {
  const { injected } = boot({ held: AT });
  const hold = injected.find((src) => /ha-marquee-text/.test(src));
  assert.ok(hold, 'the hold is injected');
  const page = marqueePage(hold, 0);
  runInContext('o = new Element(); o.localName = "ha-card"; root = o.attachShadow({ mode: "open" });', page);
  assert.equal(runInContext('root === o.shadowRoot && root.mode', page), 'open');
  assert.equal(runInContext("'_animate' in o", page), false);
  // A marquee whose frontend has no `_animate` to replace isn't marked held, and the page is told.
  runInContext('warned = []; console = { warn: (m) => warned.push(m) }; b = new Element(); b.localName = "ha-marquee-text"; b.attachShadow({ mode: "open" });', page);
  assert.equal(runInContext('b.__gwHeld === true', page), false);
  assert.equal(runInContext('warned.length', page), 1);
});

test('a light screen whose themes arrived ahead of config (darkMode undefined) still gets settheme once config lands', () => {
  // When frontend/get_themes lands before get_config, HA leaves hass.themes.darkMode undefined because _applyTheme
  // returns early; Mushroom's toggleAttribute('dark-mode', undefined) then toggles dark-mode ON on a light screen.
  const events = [];
  const ha = {
    hass: { themes: { default_theme: 'default', themes: {} }, config: null },
    dispatchEvent(ev) { events.push(ev); },
  };
  const { timers } = boot({ dark: false, ha });
  // Before config is in, _applyTheme would return early anyway.
  tick(timers, 100);
  assert.equal(events.length, 0);
  // Once config lands with darkMode still undefined, settheme fires to set dark: false explicitly.
  ha.hass.config = { state: 'RUNNING' };
  tick(timers, 100);
  assert.equal(events.length, 1);
  assert.equal(events[0].type, 'settheme');
  assert.deepEqual({ ...events[0].detail }, { theme: 'default', dark: false });
  // Once HA has applied darkMode: false, no further settheme fires.
  ha.hass.themes.darkMode = false;
  tick(timers, 100);
  assert.equal(events.length, 1);
});

/**
 * mini-media-player as an island page has it (1.16.12, main.ts): its `break` (narrow, under 390 px) and `cardHeight`
 * are its own measure, which its ResizeObserver takes on an animation frame; [width] is the host's, [height] its
 * ha-card's.
 */
function miniMediaPlayer({ width, height, broke = false, cardHeight = 0 }) {
  const card = { localName: 'ha-card', offsetHeight: height };
  const el = {
    localName: 'mini-media-player', isConnected: true, break: broke, cardHeight, calls: [],
    shadowRoot: { querySelector: (sel) => (sel === 'ha-card' ? card : null), querySelectorAll: () => [card] },
    getBoundingClientRect: () => ({ left: 0, top: 0, width, height }),
    measureCard() { el.calls.push('measureCard'); el.cardHeight = card.offsetHeight; },
  };
  return el;
}

test("an island's mini-media-player that kept a measure from another width is pending, and measured again (#1701)", async () => {
  // CI's b135a at 150 px: the island drew mini-media-player as a wide card (its name and media on one line, no power
  // button) or without its info, where HA's page drew it narrow. Its ResizeObserver takes the card's width on an
  // animation frame, which an island page that wasn't painting never ran: `break` kept its default (false). The page
  // reports it pending (DeviceParityRun waits), and after a second measures it as its observer would.
  const mmp = miniMediaPlayer({ width: 150, height: 175 });
  const settled = miniMediaPlayer({ width: 150, height: 175, broke: true, cardHeight: 175 });
  const { context, timers } = boot({ pathname: '/0123456789abcdef0123456789abcdef/__vitro/island/abc123', elements: [mmp, settled], stored: { gw_control: 'http://127.0.0.1:18444' } });
  await new Promise((r) => setTimeout(r, 0));
  const posts = [];
  context.fetch = (url, init) => { posts.push(JSON.parse(init.body)); return Promise.resolve({}); };
  let t = 0;
  context.performance = { now: () => t };
  context.window.__vitroIsland = { settled: true };
  context.customElements = { get: () => true };
  const report = timers.find((x) => x.ms === 400);
  assert.ok(report, 'the island report runs every 400 ms');
  report.fn();
  await new Promise((r) => setTimeout(r, 0));
  assert.equal(posts.at(-1).state.mediaPending, 1);
  assert.deepEqual(mmp.calls, []);
  // Half a second on, it's given its observer's time: not measured yet.
  t = 500;
  report.fn();
  await new Promise((r) => setTimeout(r, 0));
  assert.deepEqual(mmp.calls, []);
  // Still off a second later: measured as the card's observer measures it (break under 390 px, then measureCard).
  t = 1200;
  report.fn();
  await new Promise((r) => setTimeout(r, 0));
  assert.equal(mmp.break, true);
  assert.deepEqual(mmp.calls, ['measureCard']);
  assert.equal(mmp.cardHeight, 175);
  t = 1700;
  report.fn();
  await new Promise((r) => setTimeout(r, 0));
  assert.equal(posts.at(-1).state.mediaPending, 0);
  // The report says the harness measured it, once: a card that fixed itself would say 0.
  assert.equal(posts.at(-1).state.mediaNudged, 1);
  // One that measured itself as it's drawn is left alone.
  assert.deepEqual(settled.calls, []);
});

test("an island mini-media-player narrow as it should be but with its card's old height is pending too", async () => {
  // `cardHeight` sizes its art and its background's gradient (main.ts:246-263): measured before the card's last
  // layout, they're drawn at the old height.
  const stale = miniMediaPlayer({ width: 150, height: 175, broke: true, cardHeight: 90 });
  const { context, timers } = boot({ pathname: '/0123456789abcdef0123456789abcdef/__vitro/island/abc123', elements: [stale], stored: { gw_control: 'http://127.0.0.1:18444' } });
  await new Promise((r) => setTimeout(r, 0));
  const posts = [];
  context.fetch = (url, init) => { posts.push(JSON.parse(init.body)); return Promise.resolve({}); };
  context.window.__vitroIsland = { settled: true };
  context.customElements = { get: () => true };
  timers.find((x) => x.ms === 400).fn();
  await new Promise((r) => setTimeout(r, 0));
  assert.equal(posts.at(-1).state.mediaPending, 1);
});

test("a wide island mini-media-player is not narrow, and one with no card drawn yet is nothing to measure", async () => {
  const wide = miniMediaPlayer({ width: 498, height: 120, broke: false, cardHeight: 120 });
  const empty = Object.assign(miniMediaPlayer({ width: 150, height: 0 }), { shadowRoot: { querySelector: () => null, querySelectorAll: () => [] } });
  const { context, timers } = boot({ pathname: '/0123456789abcdef0123456789abcdef/__vitro/island/abc123', elements: [wide, empty], stored: { gw_control: 'http://127.0.0.1:18444' } });
  await new Promise((r) => setTimeout(r, 0));
  const posts = [];
  context.fetch = (url, init) => { posts.push(JSON.parse(init.body)); return Promise.resolve({}); };
  context.window.__vitroIsland = { settled: true };
  context.customElements = { get: () => true };
  timers.find((x) => x.ms === 400).fn();
  await new Promise((r) => setTimeout(r, 0));
  assert.equal(posts.at(-1).state.mediaPending, 0);
  assert.equal(posts.at(-1).state.mediaNudged, 0);
});

test("an island's mini-media-player still without its art is pending, until its art decodes and its colors are in (#2939)", async () => {
  // CI's b558 (run 50132061550, shard 9): four islands settled with mediaPending 0 drew the default speaker on a plain
  // card, the art's fetch and colors not in yet. The report counts the card (DeviceParityRun's islandDone waits).
  const mmp = Object.assign(miniMediaPlayer({ width: 498, height: 120, broke: false, cardHeight: 120 }), {
    config: { artwork: 'material' }, player: { picture: '/art.jpg', hasArtwork: true },
    picture: '/art.jpg', thumbnail: undefined, foregroundColor: undefined, isUpdatePending: false, hasUpdated: true,
    shouldExtractColors() { return true; },
  });
  const decodes = [];
  class Image { decode() { return new Promise((resolve) => decodes.push(resolve)); } }
  const { context, timers } = boot({ pathname: '/0123456789abcdef0123456789abcdef/__vitro/island/abc123', elements: [mmp], stored: { gw_control: 'http://127.0.0.1:18444' }, extra: { Image } });
  await new Promise((r) => setTimeout(r, 0));
  const posts = [];
  context.fetch = (url, init) => { posts.push(JSON.parse(init.body)); return Promise.resolve({}); };
  context.window.__vitroIsland = { settled: true };
  context.customElements = { get: () => true };
  let t = 0;
  context.performance = { now: () => (t += 2500) };
  const report = async () => { timers.find((x) => x.ms === 400).fn(); await new Promise((r) => setTimeout(r, 0)); return posts.at(-1).state; };
  let st = await report();
  assert.equal(st.mediaArtPending, 1);
  assert.deepEqual(st.mediaArt, [{ wait: 'fetch', artwork: 'material' }]);
  assert.equal(st.mediaPending, 0, 'measured as drawn: only the art waits');
  mmp.thumbnail = 'url(data:image/jpeg;base64,AAAA)';
  st = await report();
  assert.deepEqual(st.mediaArt, [{ wait: 'decode', artwork: 'material' }]);
  decodes[0]();
  await new Promise((r) => setTimeout(r, 0));
  st = await report();
  assert.deepEqual(st.mediaArt, [{ wait: 'colors', artwork: 'material' }]);
  mmp.foregroundColor = '#fafafa';
  st = await report();
  assert.equal(st.mediaArtPending, 0);
  assert.deepEqual(st.mediaArt, [{ wait: null, artwork: 'material' }]);
  assert.equal(decodes.length, 1, 'decoded once');
});

test("an island's report says how each mini-media-player lays out, its fonts, its undefined elements and its clock (#1721)", async () => {
  // CI's failing 150 px islands drew the info and power strip sharing their row unlike HA's page, with every measure
  // settled: the report now carries what decides that row, so the next failing run says which part differed.
  const box = (localName, width) => ({ localName, getBoundingClientRect: () => ({ left: 0, top: 0, width, height: 40, x: 85, y: 0 }) });
  const info = box('div', 12.74);
  const power = box('ha-icon-button', 48);
  const strip = Object.assign(box('mmp-powerstrip', 48), { shadowRoot: { children: [{ localName: 'style' }, power], querySelector: (s) => (s === '.power-button' ? power : null), querySelectorAll: () => [] } });
  const card = { localName: 'ha-card', offsetHeight: 233 };
  const mmp = {
    localName: 'mini-media-player', isConnected: true, break: true, cardHeight: 233, initial: false,
    getBoundingClientRect: () => ({ left: 0, top: 0, width: 150, height: 233 }),
    shadowRoot: { querySelector: (s) => ({ 'ha-card': card, '.entity__info': info, 'mmp-powerstrip': strip })[s] || null, querySelectorAll: () => [card] },
    measureCard() {},
  };
  const pending = { localName: 'mmp-sound-menu' };
  const { context, timers } = boot({ pathname: '/0123456789abcdef0123456789abcdef/__vitro/island/abc123', elements: [mmp, pending], stored: { gw_control: 'http://127.0.0.1:18444' } });
  await new Promise((r) => setTimeout(r, 0));
  const posts = [];
  context.fetch = (url, init) => { posts.push(JSON.parse(init.body)); return Promise.resolve({}); };
  context.window.__vitroIsland = { settled: true };
  context.customElements = { get: (n) => n !== 'mmp-sound-menu' };
  context.document.fonts.check = (spec) => spec === '16px Roboto';
  context.Date = { now: () => 1794499680999 };
  timers.find((x) => x.ms === 400).fn();
  await new Promise((r) => setTimeout(r, 0));
  const st = posts.at(-1).state;
  assert.deepEqual(st.media, [{ w: 150, info: 12.7, strip: 48, parts: ['ha-icon-button:48'], power: [85, 48], brk: true, cardHeight: 233, initial: false }]);
  assert.equal(st.roboto, true);
  // check() says true with no Roboto face declared at all: robotoLoaded says none is in.
  assert.equal(st.robotoLoaded, false);
  assert.deepEqual(st.undefinedNames, ['mmp-sound-menu']);
  assert.equal(st.clock, 1794499680999);
});

test("an island page whose state holds still posts again only every 2 s, however its clock moves (#1726)", async () => {
  // The page's clock goes with each report, but it isn't a change: compared with it, every 400 ms tick posted.
  const { context, timers } = boot({ pathname: '/0123456789abcdef0123456789abcdef/__vitro/island/abc123', elements: [], stored: { gw_control: 'http://127.0.0.1:18444' } });
  await new Promise((r) => setTimeout(r, 0));
  const posts = [];
  context.fetch = (url, init) => { posts.push(JSON.parse(init.body)); return Promise.resolve({}); };
  context.window.__vitroIsland = { settled: true };
  context.customElements = { get: () => true };
  let clock = 1794499680000;
  let t = 0;
  context.Date = { now: () => clock };
  context.performance = { now: () => t };
  // Its frames move too (#1721), and aren't a change either.
  context.requestAnimationFrame = (fn) => { fn(); return 1; };
  const report = timers.find((x) => x.ms === 400);
  report.fn();
  await new Promise((r) => setTimeout(r, 0));
  assert.equal(posts.length, 1);
  assert.equal(posts[0].state.clock, 1794499680000);
  for (const step of [400, 800, 1200, 1600]) {
    t = step;
    clock += 400;
    report.fn();
    await new Promise((r) => setTimeout(r, 0));
  }
  assert.equal(posts.length, 1, 'no post for the clock alone within 2 s');
  t = 2100;
  clock += 500;
  report.fn();
  await new Promise((r) => setTimeout(r, 0));
  assert.equal(posts.length, 2);
  assert.equal(posts[1].state.clock, clock, 'the post carries the clock as it is then');
  assert.equal(posts[1].state.frames, 6, 'and the frames the page made by then');
});

test("an island's report says how its card's mount lays out, and whether the page still makes frames (#1721)", async () => {
  // Twice on CI a w150 island's page reported HA's layout while Vitro showed a wider one. The mount's width and the
  // width style the overflow answer gave it say whether the card was held at a width; the frames, whether the page
  // still painted after its layout changed.
  const { context, timers } = boot({ pathname: '/0123456789abcdef0123456789abcdef/__vitro/island/abc123', elements: [], stored: { gw_control: 'http://127.0.0.1:18444' } });
  await new Promise((r) => setTimeout(r, 0));
  const posts = [];
  context.fetch = (url, init) => { posts.push(JSON.parse(init.body)); return Promise.resolve({}); };
  context.window.__vitroIsland = { settled: true };
  context.customElements = { get: () => true };
  let t = 1000;
  context.performance = { now: () => t };
  let painting = true;
  context.requestAnimationFrame = (fn) => { if (painting) fn(); return 1; };
  const mount = { style: { width: 'calc(100% - 14px)' }, getBoundingClientRect: () => ({ width: 150 }) };
  context.document.getElementById = (id) => (id === 'mount' ? mount : null);
  context.document.documentElement = { getBoundingClientRect: () => ({ width: 164.04 }) };
  const report = timers.find((x) => x.ms === 400);
  report.fn();
  await new Promise((r) => setTimeout(r, 0));
  let st = posts.at(-1).state;
  assert.deepEqual(st.mount, { w: 150, style: 'calc(100% - 14px)', view: 164, changes: 0 });
  assert.equal(st.frames, 1);
  assert.equal(st.sinceFrame, 0);
  // The page stops painting: no frame comes, and the time since its last grows.
  painting = false;
  t = 4000;
  report.fn();
  await new Promise((r) => setTimeout(r, 0));
  st = posts.at(-1).state;
  assert.equal(st.frames, 1, 'no frame came');
  assert.equal(st.sinceFrame, 3000);
  // A held card: the overflow answer's pin, in px.
  mount.style.width = '197.3px';
  mount.getBoundingClientRect = () => ({ width: 197.3 });
  t = 4400;
  report.fn();
  await new Promise((r) => setTimeout(r, 0));
  assert.deepEqual(posts.at(-1).state.mount, { w: 197.3, style: '197.3px', view: 164, changes: 0 }, 'a change in the mount posts at once');
});

test("an island's report counts its mount's width changes, so a width loop shows in it (#1721)", async () => {
  const { context, timers } = boot({ pathname: '/0123456789abcdef0123456789abcdef/__vitro/island/abc123', elements: [], stored: { gw_control: 'http://127.0.0.1:18444' } });
  await new Promise((r) => setTimeout(r, 0));
  const posts = [];
  context.fetch = (url, init) => { posts.push(JSON.parse(init.body)); return Promise.resolve({}); };
  context.window.__vitroIsland = { settled: true };
  context.customElements = { get: () => true };
  const observers = [];
  context.ResizeObserver = class { constructor(fn) { this.fn = fn; observers.push(this); } observe(el) { this.el = el; } };
  const mount = { style: { width: '150px' }, getBoundingClientRect: () => ({ width: 150 }) };
  context.document.documentElement = { getBoundingClientRect: () => ({ width: 165 }) };
  const report = timers.find((x) => x.ms === 400);
  // No mount yet (the card isn't made): nothing watched, and the report says no mount.
  context.document.getElementById = () => null;
  report.fn();
  await new Promise((r) => setTimeout(r, 0));
  assert.equal(observers.length, 0);
  context.document.getElementById = (id) => (id === 'mount' ? mount : null);
  report.fn();
  await new Promise((r) => setTimeout(r, 0));
  assert.equal(observers.length, 1);
  assert.equal(observers[0].el, mount);
  const size = (w) => observers[0].fn([{ contentRect: { width: w } }]);
  // Its first size isn't a change; the same width again isn't either.
  size(150);
  size(150.02);
  // The loop: 150, 165, 150, 165.
  size(165.3);
  size(150);
  size(165.3);
  report.fn();
  await new Promise((r) => setTimeout(r, 0));
  assert.equal(posts.at(-1).state.mount.changes, 3);
  report.fn();
  assert.equal(observers.length, 1, 'one observer for the mount');
});

test('panel pages seed or clear HA recorder localStorage keys before HA boots (#2122)', () => {
  const rec = { historyPickedValue: { entity_id: ['sensor.t'] }, historySourceFilters: { types: ['binary_sensor/door'] } };
  const seeded = boot({
    pathname: '/history',
    search: `?gw_dark=1&gw_control=http%3A%2F%2F127.0.0.1%3A18444&gw_recorder=${encodeURIComponent(JSON.stringify(rec))}`,
    localInit: { logbookPickedValue: '{"entity_id":["light.old"]}' },
  });
  assert.equal(seeded.context.localStorage.getItem('historyPickedValue'), JSON.stringify(rec.historyPickedValue));
  assert.equal(seeded.context.localStorage.getItem('historySourceFilters'), JSON.stringify(rec.historySourceFilters));
  assert.equal(seeded.context.localStorage.getItem('logbookPickedValue'), null, 'stale recorder keys are cleared');

  // A panel page with empty gw_recorder clears all four keys so no earlier panel leaks into it.
  const cleared = boot({
    pathname: '/logbook',
    search: '?gw_dark=1&gw_control=http%3A%2F%2F127.0.0.1%3A18444&gw_recorder=%7B%7D',
    localInit: { historyPickedValue: '{"entity_id":["sensor.old"]}', logbookSourceFilters: '{"types":["x"]}' },
  });
  assert.equal(cleared.context.localStorage.getItem('historyPickedValue'), null);
  assert.equal(cleared.context.localStorage.getItem('logbookSourceFilters'), null);
});

test("a case's own storage is in HA's page before it boots, and gone from the next screen's (#4229)", () => {
  const storage = { 'energy-default-period-_energy_year': 'this_year' };
  const first = boot({ search: `?gw_dark=1&gw_storage=${encodeURIComponent(JSON.stringify(storage))}` });
  assert.equal(first.context.localStorage.getItem('energy-default-period-_energy_year'), 'this_year');
  const next = boot({
    search: '?gw_dark=1',
    localInit: { 'energy-default-period-_energy_year': 'this_year', gwCaseStorage: first.context.localStorage.getItem('gwCaseStorage'), kept: '1' },
  });
  assert.equal(next.context.localStorage.getItem('energy-default-period-_energy_year'), null);
  assert.equal(next.context.localStorage.getItem('gwCaseStorage'), null);
  assert.equal(next.context.localStorage.getItem('kept'), '1');
});

test("what an earlier case kept is gone before the page's own settings are set, whatever its keys were (#4286 review)", () => {
  const left = JSON.stringify(['selectedLanguage', 'dockedSidebar', 'selectedTheme', 'hassTokens', 'energy-x']);
  const next = boot({ search: '?gw_dark=1&gw_lang=de&gw_chrome=1&gw_sidebar=auto', localInit: { selectedLanguage: '"fr"', 'energy-x': '1', gwCaseStorage: left } });
  const at = (key) => next.context.localStorage.getItem(key);
  assert.equal(at('selectedLanguage'), '"de"');
  assert.equal(at('dockedSidebar'), '"auto"');
  assert.deepEqual(JSON.parse(at('selectedTheme')), { theme: 'default', dark: true });
  assert.ok(at('hassTokens'));
  assert.equal(at('energy-x'), null);
  // A list that isn't one stops nothing.
  for (const broken of ['{', '7', '"a"', 'null']) {
    const page = boot({ search: `?gw_dark=1&gw_lang=de&gw_storage=${encodeURIComponent('{"energy-y":"2"}')}`, localInit: { gwCaseStorage: broken } });
    assert.equal(page.context.localStorage.getItem('selectedLanguage'), '"de"', broken);
    assert.equal(page.context.localStorage.getItem('energy-y'), '2', broken);
    assert.equal(page.context.localStorage.getItem('gwCaseStorage'), '["energy-y"]', broken);
  }
});

test("no page starts from the shape an earlier page's devices chart wrote", () => {
  class Storage {
    getItem(k) { return this[`_${k}`] ?? null; }
    setItem(k, v) { this[`_${k}`] = String(v); }
    removeItem(k) { delete this[`_${k}`]; }
  }
  const localStorage = new Storage();
  localStorage.setItem('energy-devices-graph-chart-type', '"pie"');
  const page = boot({ extra: { Storage, localStorage } }).context.localStorage;
  assert.equal(page.getItem('energy-devices-graph-chart-type'), null);
  page.setItem('energy-devices-graph-chart-type', '"bar"');
  page.setItem('something', 'else');
  assert.equal(page.getItem('energy-devices-graph-chart-type'), null);
  assert.equal(page.getItem('something'), 'else');
});

test('panel URL with back=1 pushes a history entry when history.length is 1 (#2122)', () => {
  const withBack = boot({
    pathname: '/logbook',
    search: '?entity_id=binary_sensor.front_door&back=1&gw_dark=1&gw_control=http%3A%2F%2F127.0.0.1%3A18444&gw_recorder=%7B%7D',
  });
  assert.equal(withBack.context.history.length, 2, 'HA shows the back arrow only when history.length > 1');
  const withoutBack = boot({
    pathname: '/logbook',
    search: '?gw_dark=1&gw_control=http%3A%2F%2F127.0.0.1%3A18444&gw_recorder=%7B%7D',
  });
  assert.equal(withoutBack.context.history.length, 1, 'no extra entry without back=1');
});

test('probe polling sends gw_batch on /probe/next so panel variants cannot cross-talk (#2122)', async () => {
  const fetches = [];
  const res = boot({
    pathname: '/history',
    search: '?gw_dark=1&gw_control=http%3A%2F%2F127.0.0.1%3A18444&gw_batch=b007&gw_recorder=%7B%7D',
  });
  res.context.fetch = async (url) => { fetches.push(String(url)); return { ok: true, json: async () => ({}) }; };
  // Even if HA's SPA router drops query params from location.href, gw_batch survives in sessionStorage.
  res.context.location.href = 'http://127.0.0.1:8123/history';
  tick(res.timers, 300);
  await new Promise((r) => setTimeout(r, 0));
  assert.equal(fetches.length, 1);
  assert.match(fetches[0], /\/probe\/next\?url=.*&batch=b007$/);
});

test('gw_chrome=1 keeps HA header and action items visible and gw_sidebar sets dockedSidebar (#2211)', () => {
  const appended = [];
  const huiShadow = {
    querySelector: (sel) => (sel === 'style#gw-kiosk' ? appended.find((e) => e.id === 'gw-kiosk') || null : null),
    appendChild: (el) => appended.push(el),
  };
  const huiRoot = { shadowRoot: huiShadow };
  const lovelace = { shadowRoot: { querySelector: (sel) => (sel === 'hui-root' ? huiRoot : null) } };
  const main = { shadowRoot: { querySelector: (sel) => (sel === 'ha-panel-lovelace' ? lovelace : null) } };
  const ha = { shadowRoot: { querySelector: (sel) => (sel === 'home-assistant-main' ? main : null) }, hass: { themes: { darkMode: true }, config: {} } };

  // Chrome screen with docked sidebar: skips kiosk CSS and seeds dockedSidebar="docked".
  const chrome = boot({
    pathname: '/vitro-harness/b000',
    search: '?gw_dark=1&gw_control=http%3A%2F%2F127.0.0.1%3A18444&gw_chrome=1&gw_sidebar=docked',
    ha,
  });
  assert.equal(chrome.context.localStorage.getItem('dockedSidebar'), '"docked"');
  tick(chrome.timers, 100);
  assert.equal(appended.length, 0, 'gw_chrome=1 must not inject style#gw-kiosk');

  // Collapsed rail mode seeds dockedSidebar="auto".
  const auto = boot({
    pathname: '/vitro-harness/b001',
    search: '?gw_dark=1&gw_control=http%3A%2F%2F127.0.0.1%3A18444&gw_chrome=1&gw_sidebar=auto',
    ha,
  });
  assert.equal(auto.context.localStorage.getItem('dockedSidebar'), '"auto"');

  // Ordinary non-chrome screen still injects style#gw-kiosk and forces always_hidden.
  const normal = boot({
    pathname: '/vitro-harness/b002',
    search: '?gw_dark=1&gw_control=http%3A%2F%2F127.0.0.1%3A18444',
    ha,
  });
  assert.equal(normal.context.localStorage.getItem('dockedSidebar'), '"always_hidden"');
  tick(normal.timers, 100);
  assert.equal(appended.length, 1, 'ordinary screen still hides header with style#gw-kiosk');
});

test('ApexCharts requests and plots the same window after different clock reads on HA and the island', () => {
  const instant = AT - AT % 1000;
  const day = 86400000;
  for (const [pathname, reads] of [['/', 25], ['/__vitro/island/chart', 28]]) {
    const { context } = boot({ pathname, held: instant });
    if (pathname !== '/') {
      const resource = '../../../engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/island/island-held-clock.js';
      const clock = readFileSync(new URL(resource, import.meta.url), 'utf8');
      inPage(context, `${clock}\nvitroHoldClock(globalThis, ${instant});`);
    }
    // apexcharts-card 2.2.3 reads the window once per update, for both the request and the x axis.
    inPage(context, `
      class Chart extends Element {
        localName = 'apexcharts-card';
        _offset = 0;
        _config = {};
        _getSpanDates() {
          const end = this._config.span ? new Date(123456789) : new Date();
          end.setTime(end.getTime() + this._offset);
          return { start: new Date(end.getTime() - ${day} + 1), end };
        }
      }
      const chart = new Chart();
      chart.attachShadow();
      for (let i = 0; i < ${reads}; i++) Date.now();
    `);
    for (const offset of [0, -3600123]) {
      const { start, end } = inPage(context, `chart._offset = ${offset}; chart._getSpanDates()`);
      assert.equal(end.getTime(), instant + offset, pathname);
      assert.equal(start.getTime(), instant + offset - day + 1);
    }
    for (const boundary of ['start', 'end']) {
      const end = inPage(context, `chart._offset = 0; chart._config.span = { ${boundary}: "day" }; chart._getSpanDates().end`);
      assert.equal(end.getTime(), 123456789, 'leave calendar boundaries intact');
    }
    assert.ok(inPage(context, 'Date.now() < Date.now()'), 'history reads must still advance');
  }
});

for (const pathname of ['/', '/__vitro/island/chart']) {
  test(`a live-clock ApexCharts window keeps its milliseconds on ${pathname}`, () => {
    const { context } = boot({ pathname, held: {} });
    const end = inPage(context, `
      const chart = new Element();
      chart.localName = 'apexcharts-card';
      chart._getSpanDates = () => ({ start: new Date(1234), end: new Date(5678) });
      chart.attachShadow();
      chart._getSpanDates().end.getTime();
    `);
    assert.equal(end, 5678);
  });
}

// HA's bottom-sheet query for its adaptive dialog (frontend 20261125.1, ha-adaptive-dialog.ts ADAPTIVE_DIALOG_MEDIA_QUERY).
const SHEET_QUERY = '(max-width: 870px), (max-height: 500px)';

/**
 * A page whose custom elements are defined into [defined] (HA's `@customElement` calls `customElements.define`), at
 * the window size [win] (CSS px, changed by a test), with HA's `ha-adaptive-dialog`: it picks its mode as it connects,
 * from the bottom-sheet query, once until a disconnect, as frontend 20261125.1 does.
 */
function dialogPage() {
  const defined = new Map();
  const win = { w: 1080, h: 5400, now: 559 };
  const extra = {
    customElements: { define(name, cls) { defined.set(name, cls); } },
    matchMedia: (q) => ({ matches: q === SHEET_QUERY && (win.w <= 870 || win.h <= 500) }),
    performance: { now: () => win.now },
  };
  const page = boot({ extra });
  Object.defineProperty(page.context, 'innerWidth', { get: () => win.w });
  Object.defineProperty(page.context, 'innerHeight', { get: () => win.h });
  class AdaptiveDialog {
    constructor(host) { this.host = host; this.mode = 'dialog'; this.modeSet = false; }
    getRootNode() { return { host: this.host }; }
    connectedCallback() {
      if (!this.modeSet) { this.mode = page.context.matchMedia(SHEET_QUERY).matches ? 'bottom-sheet' : 'dialog'; this.modeSet = true; }
    }
    disconnectedCallback() { this.modeSet = false; }
  }
  // HA's code defines it after the content script's boot, as on the page.
  page.context.customElements.define('ha-adaptive-dialog', AdaptiveDialog);
  const Dialog = defined.get('ha-adaptive-dialog');
  const mounts = () => JSON.parse(JSON.stringify(page.context.window.__gwDialogMounts ?? null));
  return { ...page, defined, win, Dialog, mounts };
}

test("each time More Info's dialog connects, the page notes the window, HA's bottom-sheet query and the mode it took (#2884)", () => {
  const { Dialog, win, mounts } = dialogPage();
  const d = new Dialog({ localName: 'ha-more-info-dialog' });
  d.connectedCallback();
  assert.deepEqual(mounts(), [{ at: 559, w: 1080, h: 5400, sheetQuery: false, mode: 'dialog' }]);
  // Connected again in a narrower window: HA picks again, and that's noted too.
  d.disconnectedCallback();
  win.w = 720; win.now = 1203.6;
  d.connectedCallback();
  assert.deepEqual(mounts()[1], { at: 1204, w: 720, h: 5400, sheetQuery: true, mode: 'bottom-sheet' });
  // Another dialog's adaptive dialog isn't More Info's.
  new Dialog({ localName: 'dialog-box' }).connectedCallback();
  assert.equal(mounts().length, 2);
});

test('the dialog note leaves every other element HA defines as it was, and keeps at most 20 connects (#2884)', () => {
  const { context, defined, Dialog, mounts } = dialogPage();
  class Card { connectedCallback() {} }
  const connect = Card.prototype.connectedCallback;
  context.customElements.define('ha-card', Card);
  assert.equal(defined.get('ha-card'), Card);
  assert.equal(Card.prototype.connectedCallback, connect);
  const d = new Dialog({ localName: 'ha-more-info-dialog' });
  for (let i = 0; i < 25; i++) { d.disconnectedCallback(); d.connectedCallback(); }
  assert.equal(mounts().length, 20);
});

test("a dialog whose place can't be read still connects as HA's does, and nothing is noted (#2884)", () => {
  const { Dialog, win, mounts } = dialogPage();
  win.w = 720;
  const d = new Dialog({ localName: 'ha-more-info-dialog' });
  d.getRootNode = () => { throw new Error('detached'); };
  d.connectedCallback();
  assert.equal(d.mode, 'bottom-sheet');
  assert.equal(mounts(), null);
});

test("an island page notes no dialog: only HA's own page has More Info (#2884)", () => {
  const defined = new Map();
  boot({ pathname: '/__vitro/island/abc', extra: { customElements: { define(name, cls) { defined.set(name, cls); } } } })
    .context.customElements.define('ha-adaptive-dialog', class { connectedCallback() {} });
  const proto = defined.get('ha-adaptive-dialog').prototype;
  assert.equal(proto.connectedCallback.toString(), 'connectedCallback() {}');
});

test('the dialog note keeps the latest 20 connects: one after 20 is kept, and the oldest goes (#2891 review)', () => {
  const { Dialog, win, mounts } = dialogPage();
  const d = new Dialog({ localName: 'ha-more-info-dialog' });
  for (let i = 0; i < 20; i++) { win.now = 100 + i; d.disconnectedCallback(); d.connectedCallback(); }
  // The 21st connect, in a narrower window, takes the other mode: that's the one the report needs.
  win.w = 720; win.now = 999;
  d.disconnectedCallback(); d.connectedCallback();
  const m = mounts();
  assert.equal(m.length, 20);
  assert.equal(m[0].at, 101);
  assert.deepEqual(m[19], { at: 999, w: 720, h: 5400, sheetQuery: true, mode: 'bottom-sheet' });
});

test('a decoded island thumbnail reports five opaque patches for the compositor check (#3230)', async () => {
  const mmp = Object.assign(miniMediaPlayer({ width: 150, height: 233, broke: true, cardHeight: 233 }), {
    config: { artwork: 'default' }, player: { picture: '/album.png', hasArtwork: true },
    picture: '/album.png', thumbnail: 'url(data:image/png;base64,AAAA)',
  });
  const query = mmp.shadowRoot.querySelector;
  const art = { getBoundingClientRect: () => ({ x: 17, y: 17, width: 40, height: 40 }) };
  mmp.shadowRoot.querySelector = (sel) => sel === '.entity__artwork' ? art : query(sel);
  class Image {
    naturalWidth = 300;
    naturalHeight = 300;
    async decode() {}
  }
  const { context, timers } = boot({
    pathname: '/0123456789abcdef0123456789abcdef/__vitro/island/abc123', elements: [mmp],
    stored: { gw_control: 'http://homeassistant.local' }, extra: { Image },
  });
  await new Promise((resolve) => setImmediate(resolve));
  const calls = [];
  context.window.devicePixelRatio = 1.5;
  context.document.createElement = () => ({ getContext: () => ({
    drawImage: (img, ...args) => calls.push(args),
    getImageData: (x, y, w, h) => ({ data: Array.from({ length: w * h }, () => [255, 214, 120, 255]).flat() }),
  }) });
  context.window.__vitroIsland = { settled: true };
  context.customElements = { get: () => true };
  let last;
  context.fetch = async (url, init) => { last = JSON.parse(init.body).state; };
  const report = async () => {
    await timers.find((x) => x.ms === 400).fn();
    return last;
  };
  assert.equal((await report()).mediaArtPending, 1);
  assert.deepEqual((await report()).thumbnails, [[37, 37], [27, 37], [47, 37], [37, 27], [37, 47]]
    .map(([x, y]) => ({ x, y, rgb: 0xffd678 })));
  await report();
  assert.deepEqual(calls, [[0, 0, 60, 60]], 'one render per thumbnail at device scale');
  art.getBoundingClientRect = () => ({ x: 17, y: 17, width: 60, height: 40 });
  assert.equal((await report()).thumbnails[2].x, 62);
  assert.deepEqual(calls[1], [0, -15, 90, 90], 'recompute the centred cover crop after resize');
  context.document.createElement = () => ({ getContext: () => ({
    drawImage() {},
    getImageData() { throw new Error('tainted canvas'); },
  }) });
  context.window.devicePixelRatio = 1;
  assert.deepEqual((await report()).thumbnails, [], 'unreadable pixels do not block readiness');
  mmp.shadowRoot.querySelector = query;
  assert.deepEqual((await report()).thumbnails, [], 'no sample for a card showing an icon');
});

for (const mode of ['cover', 'material', 'full-cover', 'full-cover-fit']) {
  test('a ' + mode + ' island samples the active background behind its icon (#3230)', async () => {
    const card = Object.assign(miniMediaPlayer({ width: 150, height: 233, broke: true, cardHeight: 233 }), {
      config: { artwork: mode }, player: { picture: '/album.png', hasArtwork: true },
      picture: '/album.png', thumbnail: 'url(data:image/png;base64,AAAA)', backgroundColor: 'navy',
    });
    const cover = { style: { backgroundImage: card.thumbnail }, getBoundingClientRect: () => ({ x: 10, y: 4, width: 100, height: 100 }) };
    const query = card.shadowRoot.querySelector;
    card.shadowRoot.querySelector = (s) => s === '.cover:not(.--prev):not(.--bg)' ? cover : query(s);
    class Image {
      naturalWidth = 400;
      naturalHeight = 100;
      async decode() {}
    }
    const { context, timers } = boot({
      pathname: '/0123456789abcdef0123456789abcdef/__vitro/island/abc123', elements: [card],
      stored: { gw_control: 'http://homeassistant.local' }, extra: { Image },
    });
    await new Promise((resolve) => setImmediate(resolve));
    const fills = [];
    let drawn, state;
    context.getComputedStyle = () => ({ opacity: '1', backgroundColor: 'rgba(0,0,0,0.5)' });
    context.document.createElement = () => ({ getContext: () => ({
      drawImage(img, ...args) { drawn = args; },
      fillRect() { fills.push(this.fillStyle); },
      getImageData: () => ({ data: new Uint8ClampedArray(100).fill(255) }),
    }) });
    context.window.__vitroIsland = { settled: true };
    context.customElements = { get: () => true };
    context.fetch = async (url, init) => { state = JSON.parse(init.body).state; };
    const tick = timers.find((x) => x.ms === 400);
    await tick.fn();
    await tick.fn();
    assert.deepEqual(state.thumbnails, []);
    assert.equal(state.covers.length, 1);
    assert.equal(state.covers[0].length, 9);
    assert.deepEqual(drawn, mode === 'full-cover-fit' ? [0, 37.5, 100, 25] : [-150, 0, 400, 100]);
    if (mode === 'cover') assert.equal(fills[0], 'rgba(0,0,0,0.5)');
    else if (mode === 'material') assert.equal(fills[0], 'navy');
    else assert.deepEqual(fills, [], 'only cover gets the pseudo-element tint');
  });
}

test('an island page with gw_control in its URL reports without any prior live HA page (#4901)', async () => {
  const controlUrl = 'http://127.0.0.1:19444';
  const { context, timers, stored, faces } = boot({
    pathname: '/0123456789abcdef0123456789abcdef/__vitro/island/abc123',
    search: `?gw_control=${encodeURIComponent(controlUrl)}`,
    stored: {},
  });
  const posts = [];
  context.fetch = (url, init) => { posts.push({ url, body: init?.body ? JSON.parse(init.body) : null }); return Promise.resolve({ ok: true }); };
  context.window.__vitroIsland = { settled: true };
  context.customElements = { get: () => true };
  const report = timers.find((x) => x.ms === 400);
  assert.ok(report, 'islandReport starts immediately from the URL query without browser.storage.local');
  assert.equal(timers.find((x) => x.ms === 300), undefined, 'island page must not start the HA probe loop');
  assert.deepEqual(faces, [], 'island page must not load Inter from the control server');
  assert.deepEqual(stored, {}, 'island page must not overwrite browser.storage.local');
  await report.fn();
  assert.equal(posts.length, 1);
  assert.equal(posts[0].url, `${controlUrl}/island/state`);
  assert.equal(posts[0].body.id, 'abc123');
  assert.equal(posts[0].body.state.settled, true);
});

test('an island page prefers gw_control from its URL over stale browser.storage.local (#4901)', async () => {
  const fresh = 'http://127.0.0.1:19555';
  const { context, timers } = boot({
    pathname: '/0123456789abcdef0123456789abcdef/__vitro/island/def456',
    search: `?gw_control=${encodeURIComponent(fresh)}`,
    stored: { gw_control: 'http://127.0.0.1:18444' },
  });
  const urls = [];
  context.fetch = (url) => { urls.push(url); return Promise.resolve({ ok: true }); };
  context.window.__vitroIsland = { settled: true };
  context.customElements = { get: () => true };
  const report = timers.find((x) => x.ms === 400);
  assert.ok(report);
  await report.fn();
  assert.deepEqual(urls, [`${fresh}/island/state`]);
});
