#!/usr/bin/env node
// What mini-media-player 1.16.12 draws, measured in Home Assistant's real frontend: every element of the card's shadow
// tree (through mmp-*, ha-icon-button and ha-slider shadow roots) with its box (CSS px, relative to ha-card), font,
// color, background and opacity. Vitro's native mini-media-player (engines/engine-vitro/…/cards/MiniMediaPlayerCard.kt)
// is ported from the card's source and checked against these numbers (docs/research/vitro-mini-media-player.md).
//
// Touches: a fake HA on 127.0.0.1 (stopped at the end) and a throwaway headless Chromium. The fake serves the pinned card from
// ~/.cache/glassworks-perf (downloads it on first use). Writes only --out and --shot. No real HA, no device.
//
//   node tools/vitro-parity/debug/mini-media-probe.mjs <case.json> [--frame s1] [--width 324] [--out boxes.json] [--shot card.png]
//
// <case.json> is a corpus-style case (`{"card": {...}, "fixture": {...}}`); the card sits alone in a sections view,
// as the capture places it.
import { launch } from '../lib/browser.mjs';
import { startFake } from '../lib/fake.mjs';
import { readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const CORPUS = join(ROOT, 'engines', 'engine-vitro', 'src', 'test', 'parity');
const argv = process.argv.slice(2);
const opt = (name) => { const i = argv.indexOf(name); return i >= 0 ? argv[i + 1] : undefined; };
const caseFile = argv[0];
if (!caseFile) { console.error('usage: mini-media-probe.mjs <case.json> [--frame s1] [--width 324] [--out boxes.json] [--shot card.png]'); process.exit(2); }
const c = JSON.parse(readFileSync(caseFile, 'utf8'));
const frame = JSON.parse(readFileSync(join(CORPUS, 'frames.json'), 'utf8')).frames.find((f) => f.id === (opt('--frame') || 's1'));
const views = [{ title: 'probe', path: 'probe', type: 'sections', max_columns: 1, sections: [{ type: 'grid', cards: [c.card] }] }];
const fake = await startFake(ROOT, CORPUS, { views, fixture: c.fixture, id: 'probe' });

const browser = await launch();
const ctx = await browser.newContext({ viewport: { width: frame.width, height: frame.height }, deviceScaleFactor: frame.density, colorScheme: 'dark', timezoneId: fake.home.config.time_zone, locale: 'en-US', hasTouch: frame.input === 'touch' });
await ctx.addInitScript(([origin, now]) => {
  const RealDate = Date;
  class FixedDate extends RealDate { constructor(...a) { if (a.length) super(...a); else super(now); } static now() { return now; } }
  window.Date = FixedDate;
  localStorage.setItem('hassTokens', JSON.stringify({ access_token: 'probe', token_type: 'Bearer', expires_in: 1e9, hassUrl: origin, clientId: origin + '/', expires: RealDate.now() + 1e12, refresh_token: 'x' }));
  localStorage.setItem('dockedSidebar', '"always_hidden"');
  // The fake lists every pinned card as a Lovelace resource, so HA loads the card itself, after its own ha-slider and
  // ha-icon-button: the card's ensureComponents.ts extends them, and a copy loaded earlier fails for good.
}, [fake.origin, fake.now]);
const page = await ctx.newPage();
const errors = [];
page.on('pageerror', (e) => errors.push(e.message.slice(0, 200)));
await page.goto(fake.origin + '/vitro-harness/probe', { waitUntil: 'load' });
await page.waitForTimeout(7000);
// --width: the card's host that wide (CSS px), as a narrower slot would make it; the card's ResizeObserver settles in 250 ms.
if (opt('--width')) {
  await page.evaluate((w) => {
    const all = [];
    const walk = (r) => r.querySelectorAll('*').forEach((e) => { all.push(e); if (e.shadowRoot) walk(e.shadowRoot); });
    walk(document);
    const card = all.find((e) => e.localName === 'mini-media-player');
    if (card) card.style.width = `${w}px`;
  }, Number(opt('--width')));
  await page.waitForTimeout(1500);
}
const out = await page.evaluate(() => {
  const all = [];
  const walk = (r) => r.querySelectorAll('*').forEach((e) => { all.push(e); if (e.shadowRoot) walk(e.shadowRoot); });
  walk(document);
  const card = all.find((e) => e.localName === 'mini-media-player');
  if (!card) return { error: 'no mini-media-player on the page' };
  const haCard = card.shadowRoot.querySelector('ha-card');
  const o = haCard.getBoundingClientRect();
  const r2 = (v) => Math.round(v * 100) / 100;
  const box = (e) => { const b = e.getBoundingClientRect(); return [r2(b.x - o.x), r2(b.y - o.y), r2(b.width), r2(b.height)]; };
  const els = [];
  const w = (r, depth) => [...r.children].forEach((e) => {
    if (['style', 'defs', 'path', 'title'].includes(e.localName)) return;
    const cs = getComputedStyle(e);
    if (cs.display === 'none') return;
    const own = [...e.childNodes].filter((n) => n.nodeType === 3).map((n) => n.data.trim()).join(' ').trim();
    const pseudo = (p) => { const ps = getComputedStyle(e, p); return ps.content && ps.content !== 'none' ? `${ps.content} bg=${ps.backgroundColor} h=${ps.height} pt=${ps.paddingTop}` : undefined; };
    els.push({ depth, tag: e.localName, cls: e.getAttribute('class') || undefined, attrs: [...e.attributes].filter((a) => !['class', 'style'].includes(a.name)).map((a) => `${a.name}=${a.value.slice(0, 60)}`).join(' ') || undefined,
      box: box(e), text: own || undefined, font: `${cs.fontSize} ${cs.fontWeight} lh=${cs.lineHeight} ${cs.fontFamily.slice(0, 20)}`, color: cs.color,
      bg: cs.backgroundColor !== 'rgba(0, 0, 0, 0)' ? cs.backgroundColor : undefined, bgImage: cs.backgroundImage !== 'none' ? cs.backgroundImage.slice(0, 120) : undefined,
      opacity: cs.opacity !== '1' ? cs.opacity : undefined, radius: cs.borderRadius !== '0px' ? cs.borderRadius : undefined,
      border: cs.borderTopWidth !== '0px' ? `${cs.borderTopWidth} ${cs.borderTopColor}` : undefined, shadow: cs.boxShadow !== 'none' ? cs.boxShadow : undefined,
      before: pseudo('::before'), after: pseudo('::after'), padding: cs.padding !== '0px' ? cs.padding : undefined });
    if (e.localName === 'svg') return;
    w(e, depth + 1);
    if (e.shadowRoot) w(e.shadowRoot, depth + 1);
  });
  w(haCard, 0);
  const hb = card.getBoundingClientRect();
  const cs = getComputedStyle(haCard);
  return { clip: { x: hb.x, y: hb.y, width: hb.width, height: hb.height }, card: [r2(o.width), r2(o.height)], haCard: { border: `${cs.borderTopWidth} ${cs.borderTopColor}`, radius: cs.borderRadius, bg: cs.backgroundColor, font: cs.fontSize }, elements: els };
});
const shot = opt('--shot');
if (shot) {
  writeFileSync(shot, await page.screenshot({ clip: out.clip }));
}
await browser.close();
fake.stop();
if (errors.length) out.errors = errors;
const json = JSON.stringify(out, null, 1);
if (opt('--out')) writeFileSync(opt('--out'), json); else console.log(json);
process.exit(0);
