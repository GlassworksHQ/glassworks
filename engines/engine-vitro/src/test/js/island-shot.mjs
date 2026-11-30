// The parity harness's islands (ParityIslands.kt): each island page, served by Vitro's own island server and bridge
// in the JVM test over loopback, drawn by headless Chromium at the island's CSS width and the frame's density, and
// saved as a PNG with a transparent background, to be laid over Vitro's render where the island sits.
//
//   node island-shot.mjs <job.json>      job: {"islands": [{"name", "url", "width", "density", "dark", "png", "now"?}],
//                                              "roboto"?: <HA's static/fonts/roboto folder>}
//
// Waits until the card has drawn, the page has settled it (and sent its sizes, which the panel resizes the island's
// slot by) and it stopped changing (two equal shots in a row), then shoots the page as tall as its content. Prints one JSON line per island. Touches: a throwaway headless Chromium (Playwright's, from
// tools/vitro-parity/node_modules); it loads only the loopback addresses the job names, and writes only the PNGs.
import { readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..', '..', '..');
const { launch } = await import(pathToFileURL(join(ROOT, 'tools', 'vitro-parity', 'lib', 'browser.mjs')).href);
const job = JSON.parse(readFileSync(process.argv[2], 'utf8'));
const WAIT_MS = Number(process.env.ISLAND_SHOT_WAIT_MS || 15000);
// How long after the card drew its frontend watch has decided on an undefined HA element: its 2.5 s grace, its 0.4 s
// debounce, and room for the report to reach the bridge (VITRO_FRONTEND_LIMITS in frontend-watch.js).
const FRONTEND_VERDICT_MS = 4000;
// After the page settled the card: its size answers reach the panel's bridge, the slot is resized and the page told.
const SETTLE_ROUND_TRIP_MS = 300;

// HA's Roboto, which capture.mjs adds to HA's page and an island page draws in by default (Android's system sans on a
// panel): faces added from bytes, ready before anything draws, as capture.mjs adds them.
const ROBOTO_FACES = [['Light', '300'], ['Regular', '400'], ['Medium', '500'], ['Bold', '700']];
const fonts = job.roboto
  ? ROBOTO_FACES.map(([name, weight]) => ({ family: 'Roboto', weight, data: readFileSync(join(job.roboto, `Roboto-${name}.woff2`)).toString('base64') }))
  : [];

const browser = await launch();
let failed = 0;
try {
  for (const s of job.islands) {
    const ctx = await browser.newContext({
      viewport: { width: Math.max(1, Math.round(s.width)), height: 400 },
      deviceScaleFactor: s.density,
      colorScheme: s.dark ? 'dark' : 'light',
      reducedMotion: 'reduce',
    });
    // Loopback only, as the header says: a card that asks a CDN for anything gets nothing, here as on CI.
    await ctx.route((url) => !['127.0.0.1', 'localhost', '[::1]'].includes(url.hostname), (route) => route.abort());
    if (fonts.length) {
      await ctx.addInitScript((faces) => {
        for (const f of faces) {
          const bytes = Uint8Array.from(atob(f.data), (ch) => ch.charCodeAt(0));
          document.fonts.add(new FontFace(f.family, bytes, { weight: f.weight, style: 'normal' }));
        }
      }, fonts);
    }
    // HA's page was frozen at the reference's instant (capture.mjs, refs/*.json "now"), and Vitro's own cards read the
    // same one: the island's clock stands still there too, or a relative time ("35 minutes ago") reads days later.
    if (Number.isFinite(s.now)) {
      await ctx.addInitScript((now) => {
        const RealDate = Date;
        class FixedDate extends RealDate {
          constructor(...a) { if (a.length) super(...a); else super(now); }
          static now() { return now; }
        }
        window.Date = FixedDate;
      }, s.now);
    }
    const page = await ctx.newPage();
    const errors = [];
    page.on('pageerror', (e) => errors.push(String(e.message).slice(0, 200)));
    try {
      await page.goto(s.url, { waitUntil: 'load' });
      // The card is in #mount once its script has defined it, and has drawn once something in it has a box (a card's
      // host can be display: contents, with its ha-card in its shadow root).
      const drew = await page.waitForFunction(() => {
        const card = document.getElementById('mount')?.firstElementChild;
        if (!card) return false;
        const boxes = [card, ...(card.shadowRoot ? card.shadowRoot.children : [])];
        return boxes.some((e) => e.getBoundingClientRect().height > 0);
      }, null, { timeout: WAIT_MS, polling: 100 }).then(() => true, () => false);
      if (!drew) {
        // A card that draws nothing (a Bubble pop-up until it opens, an empty column): nothing to lay over Vitro's
        // render, which the comparison then judges against HA's as it is.
        console.log(JSON.stringify({ name: s.name, ok: true, empty: true, errors }));
        await ctx.close();
        continue;
      }
      const drewAt = Date.now();
      // The page has settled the card (its first render, or a second: `cardSettled` in the island page), which is
      // when it sends what the panel lays the card out by (getCardSize, getGridOptions). The panel resizes the
      // island's slot by those, and tells the page: shoot after the round trip, as the panel shows the card.
      const settled = await page.waitForFunction(() => typeof cardSettled !== 'undefined' && cardSettled === true, null, { timeout: WAIT_MS, polling: 50 })
        .then(() => true, () => false);
      if (settled) await page.waitForTimeout(SETTLE_ROUND_TRIP_MS);
      let last = null;
      const until = Date.now() + WAIT_MS;
      for (;;) {
        // As tall as what the card drew (its shadow root's boxes included).
        const h = await page.evaluate(() => {
          const card = document.getElementById('mount').firstElementChild;
          const boxes = [document.getElementById('mount'), card, ...(card.shadowRoot ? card.shadowRoot.children : [])];
          return Math.ceil(Math.max(...boxes.map((e) => e.getBoundingClientRect().bottom)));
        });
        await page.setViewportSize({ width: Math.max(1, Math.round(s.width)), height: Math.max(1, h) });
        await page.waitForTimeout(250);
        const shot = await page.screenshot({ omitBackground: true, animations: 'disabled' });
        if (last && shot.equals(last)) { writeFileSync(s.png, shot); break; }
        last = shot;
        if (Date.now() > until) { writeFileSync(s.png, shot); errors.push('still changing after the wait'); break; }
      }
      // The page's frontend watch (frontend-watch.js) reports an HA element the card draws with that the page doesn't
      // have once it has stayed undefined for its grace (2.5 s), and Vitro then opens the card's view in HA's frontend
      // on a panel. While the card holds one, wait for that report to go over the bridge, so the harness hears it.
      const undefinedTags = await page.evaluate(() => {
        const card = document.getElementById('mount').firstElementChild;
        if (!card || typeof vitroFrontendScan !== 'function') return 0;
        return vitroFrontendScan(card, (t) => !!customElements.get(t), 5000).tags.size;
      }).catch(() => 0);
      if (undefinedTags) {
        const waitMs = FRONTEND_VERDICT_MS - (Date.now() - drewAt);
        if (waitMs > 0) await page.waitForTimeout(waitMs);
      }
      // The text the card shows (open shadow roots included): Vitro's text check finds HA's texts in it, as the island
      // draws them on the panel and no TextView of Vitro's holds them.
      const text = await page.evaluate(() => {
        const out = [];
        const walk = (root) => {
          for (const n of root.childNodes) {
            if (n.nodeType === 3) { const t = n.textContent.trim(); if (t) out.push(t); continue; }
            if (n.nodeType !== 1 || n.localName === 'style' || n.localName === 'script') continue;
            if (n.shadowRoot) walk(n.shadowRoot);
            walk(n);
          }
        };
        const card = document.getElementById('mount').firstElementChild;
        if (card.shadowRoot) walk(card.shadowRoot);
        walk(card);
        return out.join(' ');
      });
      console.log(JSON.stringify({ name: s.name, ok: true, text, errors }));
    } catch (e) {
      failed++;
      // What the page shows instead: HA's error card, a "waiting for the card" note, or nothing.
      const shows = await page.evaluate(() => {
        const m = document.getElementById('mount');
        const card = m?.firstElementChild;
        const inner = card ? `hass: ${card.hass ? Object.keys(card.hass.states || {}).length + ' states' : 'none'}; defined: ${Boolean(customElements.get(card.localName))}; shadow: ${card.shadowRoot ? card.shadowRoot.innerHTML.slice(0, 160) : 'none'}` : '';
        return m ? `${m.children.length} child(ren): ${[...m.children].map((c) => c.localName).join(', ')}; ${inner}; ${m.textContent.trim().slice(0, 120)}` : `no #mount; ${document.body?.innerText?.slice(0, 200)}`;
      }).catch(() => 'unreadable');
      console.log(JSON.stringify({ name: s.name, ok: false, failure: String(e.message).slice(0, 300), shows, errors }));
    }
    await ctx.close();
  }
} finally {
  await browser.close();
}
process.exit(failed ? 1 : 0);
