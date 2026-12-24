/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// The parity harness's islands (ParityIslands.kt): each island page, served by Vitro's own island server and bridge
// in the JVM test over loopback, drawn by headless Chromium at the island's CSS width and the frame's density, and
// saved as a PNG with a transparent background, to be laid over Vitro's render where the island sits.
//
//   node island-shot.mjs <job.json>      job: {"islands": [{"name", "url", "width", "density", "dark", "png", "now"?}],
//                                              "roboto"?: <HA's static/fonts/roboto folder>, "captureEnv"?: <revision>,
//                                              "timeZone"?: <IANA zone>}
//   node island-shot.mjs --worker        persistent mode: reads one job JSON per line on stdin, reuses the current
//                                        browser while its font flags match, with a fresh context per island, and
//                                        writes one {"__done": true, "failed": n, "lines": [...]} JSON line per job.
//
// Waits until the card has drawn, the page has settled it (and sent its sizes, which the panel resizes the island's
// slot by) and it stopped changing (two equal shots in a row), then shoots the page as tall as its content. Every wait
// is bounded and ends as soon as there's nothing left to wait for (the page's `window.__vitroIsland` says where its card
// is). Prints one JSON line per island, with how long each step took (`ms`); ISLAND_SHOT_TIMING=<file> also appends
// those lines there. Touches: a throwaway headless Chromium (Playwright's, from tools/vitro-parity/node_modules); it
// loads only the loopback addresses the job names, and writes only the PNGs (and the timing file, when asked).
import { appendFileSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { createInterface } from 'node:readline';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..', '..', '..');
const { fontArgs, launch } = await import(pathToFileURL(join(ROOT, 'tools', 'vitro-parity', 'lib', 'browser.mjs')).href);
const { installCaptureFonts, islandFontFaces } = await import(pathToFileURL(join(ROOT, 'tools', 'vitro-parity', 'lib', 'panel-fonts.mjs')).href);
const WORKER_MODE = process.argv[2] === '--worker';
const WAIT_MS = Number(process.env.ISLAND_SHOT_WAIT_MS || 15000);
// The longest the frontend watch takes to report an HA element the card draws with that stays undefined, from when the
// card drew: its 2.5 s grace and 0.4 s debounce, with room to spare (VITRO_FRONTEND_LIMITS in frontend-watch.js). Only
// a card that holds such an element waits, and only until the watch reports it.
const FRONTEND_VERDICT_MS = 4000;
// The longest a drawn card takes to settle: the page settles it at its first render, or a second after it was made
// (CARD_SETTLE_MS in the island page), and then sends its sizes.
const SETTLE_MAX_MS = 2500;
// After the page settled the card or reported: its messages reach the panel's bridge, the slot is resized and the
// page told.
const BRIDGE_ROUND_TRIP_MS = 300;
// A card still taking no room this long after the page settled it draws nothing (a Bubble pop-up until it opens).
const BLANK_AFTER_SETTLE_MS = 1500;
const TIMING_FILE = process.env.ISLAND_SHOT_TIMING || '';

// HA's Roboto, which capture.mjs adds to HA's page and an island page draws in by default (Android's system sans on a
// panel), also under the families Android aliases to it (Arial, Helvetica, …: lib/panel-fonts.mjs), as a panel resolves
// them: faces added from bytes, ready before anything draws, as capture.mjs adds them.
const fontCache = new Map();
function fontsFor(roboto) {
  const key = roboto || '';
  if (!fontCache.has(key)) fontCache.set(key, islandFontFaces(roboto));
  return fontCache.get(key);
}

async function runJob(browser, job, emit) {
  const fonts = fontsFor(job.roboto);
  let failed = 0;
  for (const s of job.islands) {
    const ctx = await browser.newContext({
      viewport: { width: Math.max(1, Math.round(s.width)), height: 400 },
      deviceScaleFactor: s.density,
      colorScheme: s.dark ? 'dark' : 'light',
      reducedMotion: 'reduce',
      // The panel's zone, which the harness gives Vitro (HA's, as capture.mjs gives HA's page): a card's local times
      // (apexcharts-card's `span: {start: day}`, mini-graph-card's `group_by: date`) start where HA's did, not at the
      // host's midnight.
      ...(job.timeZone ? { timezoneId: job.timeZone } : {}),
    });
    // Loopback only, as the header says: a card that asks a CDN for anything gets nothing, here as on CI.
    await ctx.route((url) => !['127.0.0.1', 'localhost', '[::1]'].includes(url.hostname), (route) => route.abort());
    if (fonts.length) {
      await ctx.addInitScript(installCaptureFonts, { faces: fonts, captureEnv: job.captureEnv, island: true });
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
    const t0 = Date.now();
    const ms = {};
    const report = (line) => {
      line.ms = Object.assign(ms, { total: Date.now() - t0 });
      const text = JSON.stringify(line);
      emit(text);
      if (TIMING_FILE) { try { appendFileSync(TIMING_FILE, JSON.stringify({ url: s.url.replace(/^.*\/__vitro\/island\//, ''), width: s.width, ...line, text: undefined }) + '\n'); } catch {} }
    };
    page.on('pageerror', (e) => errors.push(String(e.message).slice(0, 200)));
    try {
      await page.goto(s.url, { waitUntil: 'load' });
      // The card is in #mount once its script has defined it, and has drawn once something in it has a box (a card's
      // host can be display: contents, with its ha-card in its shadow root).
      // A card whose setConfig refused its config is HA's error card, drawn natively: the page has nothing to show,
      // and says so at once (`__vitroIsland.error`). A card the page settled that still takes no room a moment later
      // draws nothing.
      const drew = await page.waitForFunction((blankMs) => {
        const st = window.__vitroIsland;
        if (st && st.error) return 'error';
        const card = document.getElementById('mount')?.firstElementChild;
        const boxes = card ? [card, ...(card.shadowRoot ? card.shadowRoot.children : [])] : [];
        if (boxes.some((e) => e.getBoundingClientRect().height > 0)) return 'drew';
        if (st && st.settled && performance.now() - st.settledAt > blankMs) return 'blank';
        return false;
      }, BLANK_AFTER_SETTLE_MS, { timeout: WAIT_MS, polling: 100 }).then((h) => h.jsonValue(), () => false);
      ms.drew = Date.now() - t0;
      if (drew !== 'drew') {
        // A card that draws nothing (a Bubble pop-up until it opens, an empty column, HA's error card): nothing to lay
        // over Vitro's render, which the comparison then judges against HA's as it is.
        report({ name: s.name, ok: true, empty: true, errors });
        await ctx.close();
        continue;
      }
      const drewAt = Date.now();
      // The page has settled the card (its first render, or a second after it was made), which is when it sends what
      // the panel lays the card out by (getCardSize, getGridOptions). The panel resizes the island's slot by those, and
      // tells the page: shoot after the round trip, as the panel shows the card. A page that doesn't say where its
      // card is (no `__vitroIsland`) isn't waited for.
      // The page's "Connection lost" note (no states yet, so no card to settle) ends it at once too.
      const settled = await page.waitForFunction(() => !window.__vitroIsland || window.__vitroIsland.settled || window.__vitroIsland.error || window.__vitroIsland.waiting,
        null, { timeout: SETTLE_MAX_MS, polling: 50 }).then(() => true, () => false);
      if (settled) await page.waitForTimeout(BRIDGE_ROUND_TRIP_MS);
      else errors.push(`not settled after ${SETTLE_MAX_MS} ms`);
      ms.settled = Date.now() - t0;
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
      ms.stable = Date.now() - t0;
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
        const reported = waitMs <= 0 ? false : await page.waitForFunction(() => Boolean(window.__vitroIsland && window.__vitroIsland.needsFrontend),
          null, { timeout: waitMs, polling: 50 }).then(() => true, () => false);
        if (reported) await page.waitForTimeout(BRIDGE_ROUND_TRIP_MS);
        ms.frontend = Date.now() - t0;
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
      report({ name: s.name, ok: true, text, errors });
    } catch (e) {
      failed++;
      // What the page shows instead: HA's error card, a "waiting for the card" note, or nothing.
      const shows = await page.evaluate(() => {
        const m = document.getElementById('mount');
        const card = m?.firstElementChild;
        const inner = card ? `hass: ${card.hass ? Object.keys(card.hass.states || {}).length + ' states' : 'none'}; defined: ${Boolean(customElements.get(card.localName))}; shadow: ${card.shadowRoot ? card.shadowRoot.innerHTML.slice(0, 160) : 'none'}` : '';
        return m ? `${m.children.length} child(ren): ${[...m.children].map((c) => c.localName).join(', ')}; ${inner}; ${m.textContent.trim().slice(0, 120)}` : `no #mount; ${document.body?.innerText?.slice(0, 200)}`;
      }).catch(() => 'unreadable');
      emit(JSON.stringify({ name: s.name, ok: false, failure: String(e.message).slice(0, 300), shows, errors }));
    } finally {
      await ctx.close().catch(() => {});
    }
  }
  return failed;
}

if (WORKER_MODE) {
  let browser;
  let activeFlags;

  try {
    const rl = createInterface({ input: process.stdin, crlfDelay: Infinity });
    for await (const raw of rl) {
      if (!raw.trim()) continue;
      const lines = [];
      try {
        const job = JSON.parse(raw);
        const args = fontArgs(job.captureEnv);
        const flags = args.join(' ');
        if (!browser?.isConnected() || flags !== activeFlags) {
          await browser?.close();
          browser = await launch({ args });
          activeFlags = flags;
        }
        const failed = await runJob(browser, job, (line) => lines.push(line));
        process.stdout.write(JSON.stringify({ __done: true, failed, lines }) + '\n');
      } catch (e) {
        process.stdout.write(JSON.stringify({ __done: true, failed: 1, lines: [JSON.stringify({ ok: false, failure: String(e.message || e).slice(0, 300) })] }) + '\n');
      }
    }
  } finally {
    await browser?.close();
  }
  process.exit(0);
} else {
  const job = JSON.parse(readFileSync(process.argv[2], 'utf8'));
  const browser = await launch({ args: fontArgs(job.captureEnv) });
  let failed = 0;
  try {
    failed = await runJob(browser, job, (line) => console.log(line));
  } finally {
    await browser.close();
  }
  process.exit(failed ? 1 : 0);
}
