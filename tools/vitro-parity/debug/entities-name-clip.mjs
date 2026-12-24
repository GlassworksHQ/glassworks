#!/usr/bin/env node
// Where HA's frontend clips each entities row's name, unrounded: for every `.info` in the card (the box whose padding
// box clips a name too narrow for a letter and its "…"), its left and right, and those of the state badge and the end
// (toggle or state) beside it, and each character's range rect of the name, all in CSS px from the card's left, at
// each width. The device run's dumps hold text boxes only; this tells where the clip edge itself falls, for a name
// cut bare at it (vitro-device-parity.md, "A name cut bare at its box: the letter on the edge").
//
//   node tools/vitro-parity/debug/entities-name-clip.mjs <case.json> [--widths 150,324]
//
// Touches: a fake HA on 127.0.0.1 (stopped at the end) and a throwaway headless Chromium, as entities-rows.mjs does.
// Writes nothing. No real HA, no device. Chromium's layout, not GeckoView's: the boxes are flex arithmetic in CSS px
// either way, but Chromium's text advances aren't Gecko's (GeckoTextCut.advances has those).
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
  console.error('usage: entities-name-clip.mjs <case.json> [--widths 150,324]');
  process.exit(2);
}
const widths = (opt('--widths') || '150').split(',').map(Number);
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
    const all = [];
    const walk2 = (r) => r.querySelectorAll('*').forEach((e) => { all.push(e); if (e.shadowRoot) walk2(e.shadowRoot); });
    walk2(card.shadowRoot);
    const left = card.shadowRoot.querySelector('ha-card').getBoundingClientRect().left;
    const x = (v) => +(v - left).toFixed(4);
    const span = (e) => { if (!e) return null; const b = e.getBoundingClientRect(); const s = getComputedStyle(e); return { tag: e.localName + (e.className && typeof e.className === 'string' ? '.' + e.className.split(' ')[0] : ''), l: x(b.left), r: x(b.right), padR: s.paddingRight, ov: s.overflowX, to: s.textOverflow }; };
    return all.filter((e) => e.classList?.contains('info')).map((info) => {
      const row = info.parentNode;
      const kids = [...row.children].map(span);
      const chars = [];
      const tw = (n) => {
        for (const k of n.childNodes) {
          if (k.nodeType === 3 && k.textContent.trim() && !chars.length) {
            const t = k.textContent;
            const r = document.createRange();
            for (let i = 0; i < t.length; i++) {
              r.setStart(k, i); r.setEnd(k, i + 1);
              const b = r.getBoundingClientRect();
              if (b.width) chars.push(`${t[i]}[${x(b.left)},${x(b.right)}]`);
            }
          } else if (k.nodeType === 1) tw(k);
        }
      };
      tw(info);
      return { kids, chars: chars.join(' ') };
    });
  }, w);
  console.log(`== ${c.id} at ${w} px (CSS px from the card's left; x1.5 for device px)`);
  for (const row of r || []) {
    console.log('  ' + row.kids.map((k) => `${k.tag} ${k.l}..${k.r}${k.ov !== 'visible' ? ` ${k.ov}` : ''}${k.padR !== '0px' ? ` pad-r ${k.padR}` : ''}`).join(' | '));
    console.log(`    ${row.chars}`);
  }
}
await browser.close();
process.exit(0);
