// HA's page's own subscriptions (engines/engine-vitro/src/test/parity/page-subscriptions.json): the harness accepts an
// island's subscription to one of them as a call HA's page made (ParityWs.pageSubscriptions), because HA's page sends
// each of them on every connection, whatever cards it shows. This holds that list to the pinned frontends: HA's page,
// on the fake HA, must still send every one of them, for every release the harness keeps (frontend_pin.py RELEASES).
// A frontend that stops sending one fails here, and the harness's allowance goes with it.
//
//   GW_VITRO_ISLAND_E2E=1 node --test tools/vitro-parity/test/page-subscriptions.e2e.test.mjs
// Without playwright-core it skips, unless GW_VITRO_ISLAND_E2E=1, where it fails. CI's Node step doesn't run it.
//
// Touches: the fake HA on 127.0.0.1 (stopped at the end) and a throwaway headless Chromium; the pinned frontends from
// ~/.cache/glassworks-perf (downloaded on first use). Writes nothing.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const CORPUS = join(ROOT, 'engines', 'engine-vitro', 'src', 'test', 'parity');
const required = process.env.GW_VITRO_ISLAND_E2E === '1';

let browserLib = null;
let why = '';
try {
  browserLib = await import('../lib/browser.mjs');
  await import('playwright-core');
} catch (e) {
  browserLib = null;
  why = `playwright-core isn't installed (npm ci --prefix tools/vitro-parity): ${e.message}`;
}

/** The request without its id, keys sorted at every level: ParityWs.canonical's form. */
const canonical = (v) => {
  if (Array.isArray(v)) return `[${v.map(canonical).join(',')}]`;
  if (v && typeof v === 'object') return `{${Object.keys(v).filter((k) => k !== 'id').sort().map((k) => `${JSON.stringify(k)}:${canonical(v[k])}`).join(',')}}`;
  return JSON.stringify(v);
};

const releases = () => JSON.parse(execFileSync(process.env.PYTHON || 'python3', ['-I', '-c',
  `import sys, json; sys.path.insert(0, ${JSON.stringify(join(ROOT, 'tools', 'vitro-parity'))}); import frontend_pin; print(json.dumps(list(frontend_pin.RELEASES)))`],
{ encoding: 'utf8' }).trim().split('\n').pop());

test("HA's page sends every page subscription the harness accepts from an island", { skip: !browserLib && !required ? why : false, timeout: 600000 }, async () => {
  const want = JSON.parse(readFileSync(join(CORPUS, 'page-subscriptions.json'), 'utf8')).subscriptions.map(canonical);
  assert.ok(want.length > 0);
  const { startFake } = await import('../lib/fake.mjs');
  const before = process.env.GW_VITRO_PARITY_HA;
  try {
    for (const release of releases()) {
      // The fake serves the release its environment names (fakehome.py reads it when it starts).
      process.env.GW_VITRO_PARITY_HA = release;
      const fake = await startFake(ROOT, CORPUS, { cards: [{ type: 'markdown', content: 'Page subscriptions' }], id: 'page-subscriptions' });
      let browser;
      try {
        browser = await browserLib.launch(); // one that doesn't start still stops the fake
        const ctx = await browser.newContext({ viewport: { width: 1024, height: 600 } });
        await ctx.addInitScript(([origin, now]) => {
          localStorage.setItem('hassTokens', JSON.stringify({ access_token: 'page-subscriptions', token_type: 'Bearer', expires_in: 1e9, hassUrl: origin, clientId: origin + '/', expires: now + 1e12, refresh_token: 'x' }));
        }, [fake.origin, Date.now()]);
        const page = await ctx.newPage();
        const sent = new Set();
        page.on('websocket', (ws) => ws.on('framesent', (f) => {
          let m;
          try { m = JSON.parse(f.payload); } catch { return; }
          for (const one of Array.isArray(m) ? m : [m]) if (one && typeof one === 'object') sent.add(canonical(one));
        }));
        await page.goto(fake.origin + fake.path, { waitUntil: 'load' });
        // HA's page subscribes once it has connected: wait for every one, or 30 s.
        for (let t = 0; t < 300 && !want.every((w) => sent.has(w)); t++) await page.waitForTimeout(100);
        assert.deepEqual(want.filter((w) => !sent.has(w)), [], `HA ${release}'s page didn't send these page subscriptions`);
      } finally {
        await browser?.close();
        fake.stop();
      }
    }
  } finally {
    if (before === undefined) delete process.env.GW_VITRO_PARITY_HA; else process.env.GW_VITRO_PARITY_HA = before;
  }
});
