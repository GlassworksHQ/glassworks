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
function boot({ control = 'http://127.0.0.1:18444' } = {}) {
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
    // The extension's storage, which content.js reads and writes; never rejects here.
    browser: { storage: { local: {
      set: (v) => { Object.assign(stored, v); return Promise.resolve(); },
      get: () => Promise.resolve({ ...stored }),
    } } }, URLSearchParams, JSON, Date, Promise, String, Object, Array, Map, Set, Math, console,
    location: { hostname: '127.0.0.1', origin, search: `?gw_dark=1&gw_control=${encodeURIComponent(control)}`, href: origin + '/' },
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
  return { faces, loads, origin };
}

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
