#!/usr/bin/env node
// What the device probe reports of every text's color on the device run's own screens, without a device: each screen
// device.mjs plans (lib/batches.mjs planBatches, the same cases and limits) is served by the parity fake and opened in
// headless Chromium at the canvas's size and density (a More Info screen with its dialog opened, as the run does), and
// lib/devicepage.mjs's probe reads it. Prints how many texts each `paint` verdict holds ("css", "blended", and each
// "unknown: …" reason), and writes every text's color and verdict, keyed as DeviceParityReportTest keys a card (case,
// width or `dialog`, visible text), to --out. For counting which of the probe's painting cases the corpus reaches, and
// for checking its blends against a device run's screenshots (debug/text_colors.py reads the same keys). What it reads
// is CSS: computed styles and layout boxes, which Chromium and GeckoView agree on to within a layout pixel; the text
// colors GeckoView paints are the device run's (vitro-device-parity.md, "A card's score and its place on the screen").
//
//   (cd tools/vitro-parity && npm ci) && node tools/vitro-parity/debug/text_paint.mjs [--cases 'more-info-*,tile-*']
//        [--out build/text-paint.json] [--wait 30]
//
// Touches: a fake HA on 127.0.0.1 (stopped at the end) and a throwaway headless Chromium. Writes only --out. No real
// HA, no device.
import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { readFileSync } from 'node:fs';
import { launch } from '../lib/browser.mjs';
import { startFakeServer } from '../lib/fake.mjs';
import { aliasTransitions, batchSections, CANVAS, MAX_ISLAND_AREA, MAX_ISLANDS, planBatches, skipReason, widthKey, withGridThemes } from '../lib/batches.mjs';
import { heightOf, loadCases, refOf } from '../lib/corpus.mjs';
import { probeSource } from '../lib/devicepage.mjs';
import { topLevelViewCards } from '../lib/slots.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const CORPUS = join(ROOT, 'engines', 'engine-vitro', 'src', 'test', 'parity');
const argv = process.argv.slice(2);
const opt = (name, d) => { const i = argv.indexOf(`--${name}`); return i >= 0 ? argv[i + 1] : d; };
const out = resolve(opt('out', join(ROOT, 'build', 'text-paint.json')));
const waitS = +opt('wait', '30');
const pattern = opt('cases');
const want = pattern ? pattern.split(',').map((p) => new RegExp('^' + p.replace(/[.+^${}()|[\]\\]/g, '\\$&').replace(/\*/g, '.*') + '$')) : null;

const all = aliasTransitions(loadCases(CORPUS)).filter((c) => !skipReason(c));
const screens = planBatches(all, { heightOf: (c) => heightOf(c, refOf(CORPUS, c.id)), budget: CANVAS.height, maxCards: 60, maxIslands: MAX_ISLANDS, maxIslandArea: MAX_ISLAND_AREA, prefix: 'b' })
  .filter((b) => !want || b.cases.some((id) => want.some((r) => r.test(id))));
const byId = new Map(all.map((c) => [c.id, c]));

const home = JSON.parse(readFileSync(join(CORPUS, 'home.json'), 'utf8'));
const themes = { ...(home.themes || {}), themes: withGridThemes(home.themes?.themes || {}) };
const fake = await startFakeServer(ROOT);
const res = await fake.post('/vitro-parity/home', { ...home, themes, fixtures_dir: join(CORPUS, 'fixtures'), dashboard: { title: 'Vitro device parity', views: screens.map((b) => b.view) } });
const now = Math.round(res.now * 1000);
const browser = await launch();
const probe = probeSource(topLevelViewCards);
const texts = [];
// Screens the probe never read (every evaluation threw): listed, and the run exits 1.
const failed = [];
const counts = {};
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
try {
  for (const [k, b] of screens.entries()) {
    const c0 = byId.get(b.cases[0]);
    await fake.post('/vitro-parity/case', { id: b.id, fixture: b.fixture, resources: b.resources || [] });
    const ctx = await browser.newContext({
      viewport: { width: CANVAS.width, height: CANVAS.height }, deviceScaleFactor: CANVAS.density, colorScheme: c0.dark === false ? 'light' : 'dark',
      timezoneId: home.config.time_zone, locale: 'en-US', hasTouch: true,
    });
    const dark = c0.dark !== false;
    await ctx.addInitScript(([origin, now, dark]) => {
      const RealDate = Date;
      class FixedDate extends RealDate { constructor(...a) { if (a.length) super(...a); else super(now); } static now() { return now; } }
      window.Date = FixedDate;
      localStorage.setItem('hassTokens', JSON.stringify({ access_token: 'probe', token_type: 'Bearer', expires_in: 1e9, hassUrl: origin, clientId: origin + '/', expires: RealDate.now() + 1e12, refresh_token: 'x' }));
      localStorage.setItem('dockedSidebar', '"always_hidden"');
      // HA's light or dark mode, as the parity extension's gw_dark sets it on the device.
      localStorage.setItem('selectedTheme', JSON.stringify({ dark }));
    }, [fake.origin, now, dark]);
    const page = await ctx.newPage();
    await page.goto(`${fake.origin}/vitro-harness/${b.id}`, { waitUntil: 'load' }).catch(() => {});
    const opts = b.more_info ? { moreInfo: b.more_info } : {};
    // The page's own readiness flags, as the run waits on them (DeviceParityRun), with a cap.
    // The last reading the probe gave (an empty page's too), or null with the last error when none succeeded.
    let error = null;
    const settle = async () => {
      let r = null;
      const t0 = Date.now();
      while (Date.now() - t0 < waitS * 1000) {
        await sleep(1500);
        const got = await page.evaluate(`(${probe})(${JSON.stringify(opts)})`).then((v) => ({ v }), (e) => ({ e }));
        if (got.e) { error = String(got.e.message || got.e).split('\n')[0]; continue; }
        r = got.v;
        if (r && r.loaded && r.slots.length && !r.iconsPending && !r.updating && !r.chartsPending && !r.cardModPending && !r.masonryPending) break;
      }
      return r;
    };
    let r = await settle();
    // A transition screen: its states before, then the change, as the run pushes it; the texts read are the after.
    if (b.transition) {
      await fake.post('/vitro-parity/transition', { states: b.transition });
      r = await settle();
    }
    if (!r) {
      failed.push({ screen: b.id, cases: b.cases, error });
      console.log(`${b.id} (${k + 1}/${screens.length}): the probe never read it: ${error}`);
      await ctx.close();
      continue;
    }
    const sections = batchSections(b.cases.map((id) => byId.get(id)));
    for (const t of r?.texts || []) {
      const s = r.slots[t.slot];
      const unit = b.more_info ? ['dialog'] : sections && s && sections[s.section] ? [sections[s.section].case, widthKey(sections[s.section].width)] : [b.id, 'view'];
      const key = b.more_info ? [b.cases[0], 'dialog'] : unit;
      const paint = t.paint || 'css';
      counts[paint] = (counts[paint] || 0) + 1;
      texts.push({ case: key[0], width: key[1], visible: t.visible, color: t.color, paint, screen: b.id });
    }
    console.log(`${b.id} (${k + 1}/${screens.length}): ${r.texts.length} texts${!r.loaded ? ', not loaded' : ''}`);
    await ctx.close();
  }
} finally {
  await browser.close();
  try { fake.child.kill(); } catch {}
}
mkdirSync(dirname(out), { recursive: true });
writeFileSync(out, JSON.stringify({ screens: screens.length, counts, failed, texts }, null, 1));
console.log(`${texts.length} texts on ${screens.length} screens:`);
for (const [p, n] of Object.entries(counts).sort((a, b) => b[1] - a[1])) console.log(`  ${String(n).padStart(6)}  ${p}`);
console.log(`text-paint: ${out}`);
if (failed.length) console.log(`${failed.length} screen(s) the probe never read: ${failed.map((f) => f.screen).join(', ')}`);
process.exit(failed.length ? 1 : 0);
