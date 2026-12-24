#!/usr/bin/env node
// Where HA's frontend stacks an entities card's rows, unrounded, at each of the device run's card widths: the card's
// header, then each child of `#states` (its top and height in CSS px, its tag, and the row element's own height), the
// card's height, and the text runs of each row. The device run's dumps hold text boxes only; this reads the boxes the
// rows themselves have, so a Vitro column can place them at the running total Gecko snaps (vitro-device-parity.md,
// "The entities card's rows at their unrounded heights").
//
//   node tools/vitro-parity/debug/entities-rows.mjs <case.json> [--widths 150,324,498,672]
//
// Touches: a fake HA on 127.0.0.1 (stopped at the end) and a throwaway headless Chromium, as layout-probe.mjs does.
// Writes nothing. No real HA, no device. Chromium's layout, not GeckoView's: heights are CSS arithmetic either way
// (line heights, margins, borders); what each engine then snaps to device px is the device run's.
import { launch } from '../lib/browser.mjs';
import { startFake } from '../lib/fake.mjs';
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const CORPUS = join(ROOT, 'engines', 'engine-vitro', 'src', 'test', 'parity');
const argv = process.argv.slice(2);
const opt = (name) => { const i = argv.indexOf(name); return i >= 0 ? argv[i + 1] : undefined; };
if (!argv[0] || argv[0].startsWith('--')) {
  console.error('usage: entities-rows.mjs <case.json> [--widths 150,324,498,672]');
  process.exit(2);
}
const widths = (opt('--widths') || '150,324,498,672').split(',').map(Number);
const c = { id: argv[0].replace(/^.*\//, '').replace(/\.json$/, ''), ...JSON.parse(readFileSync(argv[0], 'utf8')) };
const view = { title: c.id, path: c.id, type: 'sections', max_columns: 4, sections: [{ type: 'grid', cards: [c.card] }] };
const { origin, home, now } = await startFake(ROOT, CORPUS, { views: [view], fixture: c.fixture, id: c.id });
const browser = await launch();
const ctx = await browser.newContext({
  viewport: { width: 1080, height: 2400 }, deviceScaleFactor: 1.5, colorScheme: c.dark === false ? 'light' : 'dark',
  timezoneId: home.config.time_zone, locale: 'en-US',
});
await ctx.addInitScript(([origin, now]) => {
  const RealDate = Date;
  class FixedDate extends RealDate { constructor(...a) { if (a.length) super(...a); else super(now); } static now() { return now; } }
  window.Date = FixedDate;
  localStorage.setItem('hassTokens', JSON.stringify({ access_token: 'probe', token_type: 'Bearer', expires_in: 1e9, hassUrl: origin, clientId: origin + '/', expires: RealDate.now() + 1e12, refresh_token: 'x' }));
  localStorage.setItem('dockedSidebar', '"always_hidden"');
}, [origin, now]);
const page = await ctx.newPage();
await page.goto(`${origin}/vitro-harness/${c.id}`, { waitUntil: 'load' });
await page.waitForTimeout(8000);
for (const w of widths) {
  const r = await page.evaluate(async (w) => {
    const els = [];
    const walk = (r) => r.querySelectorAll('*').forEach((e) => { els.push(e); if (e.shadowRoot) walk(e.shadowRoot); });
    walk(document);
    const card = els.find((e) => e.localName === 'hui-entities-card');
    if (!card) return null;
    card.style.width = `${w}px`;
    card.style.display = 'block';
    await new Promise((ok) => requestAnimationFrame(() => requestAnimationFrame(ok)));
    const root = card.shadowRoot;
    const ha = root.querySelector('ha-card');
    const top = ha.getBoundingClientRect().top;
    const box = (e) => { const b = e.getBoundingClientRect(); return { y: +(b.top - top).toFixed(3), h: +b.height.toFixed(3) }; };
    const header = root.querySelector('.card-header');
    const states = root.querySelector('#states');
    const texts = (e) => {
      const out = [];
      const tw = (n) => {
        for (const k of [...(n.shadowRoot ? n.shadowRoot.childNodes : []), ...n.childNodes]) {
          if (k.nodeType === 3 && k.textContent.trim()) {
            const range = document.createRange(); range.selectNodeContents(k);
            const b = range.getBoundingClientRect();
            if (b.height) out.push(`${k.textContent.trim().slice(0, 20)}@${(b.top - top).toFixed(2)}`);
          } else if (k.nodeType === 1) tw(k);
        }
      };
      tw(e);
      return out.join(' ');
    };
    const rows = [...states.children].map((e) => {
      const inner = e.firstElementChild;
      const row = inner?.shadowRoot?.firstElementChild;
      return { tag: inner?.localName ?? e.localName, ...box(e), inner: inner ? box(inner) : null, row: row ? { tag: row.localName, ...box(row) } : null, display: inner ? getComputedStyle(inner).display : null, texts: texts(e) };
    });
    return { card: box(ha), header: header ? box(header) : null, states: box(states), statesStyle: { pt: getComputedStyle(states).paddingTop, gap: getComputedStyle(states).rowGap, display: getComputedStyle(states).display }, rows };
  }, w);
  console.log(`== ${c.id} at ${w} px`);
  if (!r) { console.log('no hui-entities-card'); continue; }
  console.log(`card h ${r.card.h}  header ${JSON.stringify(r.header)}  #states ${JSON.stringify(r.states)} ${JSON.stringify(r.statesStyle)}`);
  for (const row of r.rows) console.log(`  ${row.tag.padEnd(28)} y ${String(row.y).padStart(8)} h ${String(row.h).padStart(7)}  ${row.display}  inner ${JSON.stringify(row.inner)} row ${JSON.stringify(row.row)}  ${row.texts}`);
}
await browser.close();
process.exit(0);
