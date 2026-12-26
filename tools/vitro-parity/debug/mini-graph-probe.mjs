#!/usr/bin/env node
// What mini-graph-card 0.13.0 draws, measured in Home Assistant's real frontend: every element of the card's shadow
// tree with its box (CSS px, relative to the card), font and color, and the graph's SVG as drawn (its viewBox, each
// path's `d`, the masks, the gradients' stops and the points). Vitro's native mini-graph-card
// (engines/engine-vitro/…/cards/minigraph/) is ported from the card's source and checked against these numbers
// (docs/research/vitro-mini-graph.md).
//
// Touches: a fake HA on 127.0.0.1 (stopped at the end) and a throwaway headless Chromium. Reads the pinned card from
// ~/.cache/glassworks-perf (downloads it on first use). Writes only --out and --shot. No real HA, no device.
//
//   node tools/vitro-parity/debug/mini-graph-probe.mjs <case.json> [--frame s1] [--out boxes.json] [--shot card.png]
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
if (!caseFile) { console.error('usage: mini-graph-probe.mjs <case.json> [--frame s1] [--out boxes.json] [--shot card.png]'); process.exit(2); }
const c = JSON.parse(readFileSync(caseFile, 'utf8'));
const pin = JSON.parse(readFileSync(join(ROOT, 'tools', 'vitro-parity', 'cards.json'), 'utf8')).cards.find((p) => p.name === 'mini-graph-card');
const frame = JSON.parse(readFileSync(join(CORPUS, 'frames.json'), 'utf8')).frames.find((f) => f.id === (opt('--frame') || 's1'));
const views = [{ title: 'probe', path: 'probe', type: 'sections', max_columns: 1, sections: [{ type: 'grid', cards: [c.card] }] }];
const fake = await startFake(ROOT, CORPUS, { views, fixture: c.fixture, id: 'probe' });
const moduleUrl = `/hacsfiles/${pin.name}/${pin.main}?hacstag=${pin.version}`;

const browser = await launch();
const ctx = await browser.newContext({ viewport: { width: frame.width, height: frame.height }, deviceScaleFactor: frame.density, colorScheme: 'dark', timezoneId: fake.home.config.time_zone, locale: 'en-US', hasTouch: frame.input === 'touch' });
await ctx.addInitScript(([origin, now, url]) => {
  const RealDate = Date;
  class FixedDate extends RealDate { constructor(...a) { if (a.length) super(...a); else super(now); } static now() { return now; } }
  window.Date = FixedDate;
  localStorage.setItem('hassTokens', JSON.stringify({ access_token: 'probe', token_type: 'Bearer', expires_in: 1e9, hassUrl: origin, clientId: origin + '/', expires: RealDate.now() + 1e12, refresh_token: 'x' }));
  localStorage.setItem('dockedSidebar', '"always_hidden"');
  const add = () => { if (customElements.get('mini-graph-card')) return; const s = document.createElement('script'); s.type = 'module'; s.src = url; document.head.appendChild(s); };
  if (document.head) add(); else document.addEventListener('DOMContentLoaded', add);
}, [fake.origin, fake.now, moduleUrl]);
const page = await ctx.newPage();
const errors = [];
page.on('pageerror', (e) => errors.push(e.message.slice(0, 200)));
await page.goto(fake.origin + '/vitro-harness/probe', { waitUntil: 'load' });
await page.waitForTimeout(7000);
const out = await page.evaluate(() => {
  const all = [];
  const walk = (r) => r.querySelectorAll('*').forEach((e) => { all.push(e); if (e.shadowRoot) walk(e.shadowRoot); });
  walk(document);
  const card = all.find((e) => e.localName === 'mini-graph-card');
  if (!card) return { error: 'no mini-graph-card on the page' };
  const root = card.shadowRoot;
  const haCard = root.querySelector('ha-card');
  const o = haCard.getBoundingClientRect();
  const r2 = (v) => Math.round(v * 100) / 100;
  const box = (e) => { const b = e.getBoundingClientRect(); return [r2(b.x - o.x), r2(b.y - o.y), r2(b.width), r2(b.height)]; };
  const els = [];
  const w = (r, depth) => r.querySelectorAll(':scope > *').forEach((e) => {
    if (['style', 'defs', 'mask', 'linearGradient', 'stop', 'animate'].includes(e.localName)) return;
    const cs = getComputedStyle(e);
    const own = [...e.childNodes].filter((n) => n.nodeType === 3).map((n) => n.data.trim()).join(' ').trim();
    els.push({ depth, tag: e.localName, cls: e.getAttribute('class') || '', box: box(e), text: own || undefined,
      font: `${cs.fontSize} ${cs.fontWeight} lh=${cs.lineHeight}`, color: cs.color, opacity: cs.opacity, display: cs.display,
      margin: cs.margin, padding: cs.padding });
    if (e.localName === 'ha-icon') {
      const svgIcon = e.shadowRoot && e.shadowRoot.querySelector('ha-svg-icon');
      const inner = svgIcon && svgIcon.shadowRoot && svgIcon.shadowRoot.querySelector('svg');
      if (inner) els.push({ depth: depth + 1, tag: 'icon-svg', box: box(inner), color: getComputedStyle(inner).color });
      return;
    }
    if (e.localName === 'svg') return;
    w(e, depth + 1);
    if (e.shadowRoot && e.localName.startsWith('ha-')) w(e.shadowRoot, depth + 1);
  });
  w(haCard, 0);
  const svg = root.querySelector('.graph svg');
  const svgInfo = svg && {
    box: box(svg), viewBox: svg.getAttribute('viewBox'),
    paths: [...svg.querySelectorAll('path')].map((p) => ({ cls: p.getAttribute('class'), d: p.getAttribute('d'), sw: p.getAttribute('stroke-width'), opacity: getComputedStyle(p).opacity, cap: getComputedStyle(p).strokeLinecap, join: getComputedStyle(p).strokeLinejoin, mask: p.getAttribute('mask') })),
    rects: [...svg.querySelectorAll('rect')].map((p) => ({ cls: p.getAttribute('class'), fill: p.getAttribute('fill'), mask: p.getAttribute('mask'), x: p.getAttribute('x'), y: p.getAttribute('y'), w: p.getAttribute('width'), h: p.getAttribute('height'), opacity: getComputedStyle(p).opacity })),
    gradients: [...svg.querySelectorAll('linearGradient')].map((g) => ({ id: g.id, stops: [...g.querySelectorAll('stop')].map((s) => [s.getAttribute('offset'), s.getAttribute('stop-color'), s.getAttribute('stop-opacity')]) })),
    points: [...svg.querySelectorAll('g.line--points')].map((g) => ({ opacity: getComputedStyle(g).opacity, fill: g.getAttribute('fill'), sw: g.getAttribute('stroke-width'), circles: [...g.querySelectorAll('circle')].map((ci) => [ci.getAttribute('cx'), ci.getAttribute('cy'), ci.getAttribute('r'), ci.getAttribute('fill')]) })),
  };
  const hb = card.getBoundingClientRect();
  return { clip: { x: hb.x, y: hb.y, width: hb.width, height: hb.height }, card: [r2(o.width), r2(o.height)], fontSize: getComputedStyle(haCard).fontSize, elements: els, svg: svgInfo };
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
