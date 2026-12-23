// The reference capture's browser, measured (lib/browser.mjs, #1869): launched as capture.mjs launches it, a box with
// HA's More Info `.content` scrollbar style gives its scrollbar no room, "国" is a full 12 px at 12 px and "⸱" (U+2E31)
// has a glyph per weight, and Android's Noto Sans Hebrew and Thai are there (#3086, #3144), so the check capture.mjs runs first passes.
// Needs Chromium, a CJK font (Ubuntu: fonts-noto-cjk) and FONTCONFIG_FILE at the fonts u2e31_fallback.py builds
// (#2907, #3086), so it runs only with
// GW_VITRO_CAPTURE_ENV_E2E=1 (CI's Node step has no browser and skips it; its engine-vitro-parity shard runs it).
import { execFileSync } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { interBytes } from '../lib/inter.mjs';
import { installCaptureFonts, ROBOTO_FACES } from '../lib/panel-fonts.mjs';
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { markedCases, unneeded } from '../lib/panelwords.mjs';
import { captureEnvProblems, checkCaptureEnv, launch, launchForCapture, measureCaptureEnv, newCaptureContext, openCaptureDocument } from '../lib/browser.mjs';

const run = process.env.GW_VITRO_CAPTURE_ENV_E2E === '1';
const skip = !run && 'GW_VITRO_CAPTURE_ENV_E2E=1 runs it';

test('Chromium matches both GeckoView color scheme queries on a dark page (#3289)', { skip }, async (t) => {
  const browser = await launchForCapture();
  t.after(() => browser.close());
  const context = await newCaptureContext(browser, { colorScheme: 'dark' });
  const page = await context.newPage();
  await page.setContent(`<style>
    :root { color-scheme: dark; background: #202020; }
    @media (prefers-color-scheme: dark) { :root { background: #363636; } }
  </style>`);
  assert.deepEqual(await page.evaluate(() => ({
    light: matchMedia('(prefers-color-scheme: light)').matches,
    dark: matchMedia('(prefers-color-scheme: dark)').matches,
    background: getComputedStyle(document.documentElement).backgroundColor,
  })), { light: true, dark: false, background: 'rgb(32, 32, 32)' });
});

test('stock → patched → stock evaluates the selected module even across fragment-only navigations', { skip }, async (t) => {
  const browser = await launchForCapture();
  t.after(() => browser.close());
  const context = await newCaptureContext(browser);
  const page = await context.newPage();
  const origin = 'http://127.0.0.1';
  let source;
  await context.route(origin + '/**', (route) => {
    const module = route.request().url().endsWith('/frontend_latest/sample.js');
    return route.fulfill({
      headers: { 'Cache-Control': 'no-store' },
      contentType: module ? 'application/javascript' : 'text/html',
      body: module ? source : '<script type="module" src="/frontend_latest/sample.js"></script>',
    });
  });
  const values = [];
  for (const id of ['stock', 'patched', 'again']) {
    source = id === 'patched' ? 'window.value = 2;' : 'window.value = 1;';
    await openCaptureDocument(page, origin + '/dashboard#' + id, true);
    values.push(await page.evaluate(() => window.value));
  }
  assert.deepEqual(values, [1, 2, 1]);
});

test('a reference cannot register a worker or accept a controlled page', { skip }, async (t) => {
  const browser = await launchForCapture();
  t.after(() => browser.close());
  const context = await newCaptureContext(browser);
  const page = await context.newPage();
  const url = 'http://127.0.0.1/dashboard';
  await page.route(url, (route) => route.fulfill({ contentType: 'text/html', body: '<body></body>' }));
  await openCaptureDocument(page, url, true);
  assert.equal(await page.evaluate(() => navigator.serviceWorker.controller), null);
  await page.evaluate(() => navigator.serviceWorker.register('/sw-modern.js'));
  assert.equal(context.serviceWorkers().length, 0);
  await page.addInitScript(() => Object.defineProperty(navigator.serviceWorker, 'controller', { value: {} }));
  await assert.rejects(openCaptureDocument(page, url, true), /service worker/i);
});

test('the capture\'s browser draws as a panel: no scrollbar gutter, a CJK font, "⸱" by weight, Noto Sans Hebrew', { skip }, async () => {
  const browser = await launchForCapture();
  try {
    const page = await browser.newPage();
    const env = await measureCaptureEnv(page);
    await page.close();
    assert.deepEqual(captureEnvProblems(env), [], JSON.stringify(env));
    await checkCaptureEnv(browser);
  } finally {
    await browser.close();
  }
});

function robotoDir() {
  const pin = fileURLToPath(new URL('../frontend_pin.py', import.meta.url));
  const root = execFileSync('python3', [pin], { encoding: 'utf8' }).trim();
  return join(root, 'static/fonts/roboto');
}

function robotoFaces() {
  const roboto = robotoDir();
  return ROBOTO_FACES.map(([name, weight]) => ({
    family: 'Roboto', weight,
    data: readFileSync(join(roboto, `Roboto-${name}.woff2`)).toString('base64'),
  }));
}

test('revision 4 gives Today fractional advances and revision 3 keeps the host default', { skip }, async () => {
  const faces = robotoFaces();
  async function today(browser, captureEnv) {
    try {
      const page = await browser.newPage();
      await page.addInitScript(installCaptureFonts, { faces, captureEnv });
      await page.goto('data:text/html,<span style="font:500 14px Roboto">Today</span>');
      return await page.locator('span').evaluate(async (el) => {
        await document.fonts.ready;
        return el.getBoundingClientRect().width;
      });
    } finally {
      await browser.close();
    }
  }
  // A Linux host rounds this to 39 px in stock Chromium. Other hosts may already use fractional advances.
  const stock = await today(await launch(), 3);
  assert.equal(await today(await launchForCapture(3), 3), stock);
  const width = await today(await launchForCapture(4), 4);
  assert.ok(width > 37 && width < 37.5, `GeckoView measures 37.27 CSS px, got ${width}`);
});

for (const [name, family, label, size] of [
  ['ApexCharts ticks', 'Helvetica, Arial, sans-serif', '09:40:00 am', 12],
  ['Calendar Card Pro popovers', '"Helvetica Neue", system-ui, sans-serif', 'Bins out', 15],
]) {
  test(`HA capture measures ${name} with Roboto`, { skip }, async (t) => {
    const browser = await launchForCapture();
    t.after(() => browser.close());
    const page = await browser.newPage({ deviceScaleFactor: 1.5 });
    await page.addInitScript(installCaptureFonts, { faces: robotoFaces(), captureEnv: 3 });
    await page.goto('data:text/html,' + encodeURIComponent(`<span>${label}</span>`));
    const [actual, expected] = await page.evaluate(async ({ family, size }) => {
      await document.fonts.ready;
      const el = document.querySelector('span');
      return [family, 'Roboto'].map((font) => {
        el.style.font = `400 ${size}px ${font}`;
        return el.getBoundingClientRect().width;
      });
    }, { family, size });
    assert.equal(actual, expected);
  });
}

test('island Roboto and Arial match captured Roboto across revisions in one worker', { skip }, async (t) => {
  const dir = mkdtempSync(join(tmpdir(), 'island-lines-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const roboto = robotoDir();
  const shot = fileURLToPath(new URL('../../../engines/engine-vitro/src/test/js/island-shot.mjs', import.meta.url));
  const url = (family) => 'data:text/html,' + encodeURIComponent(
    `<!doctype html><body style="margin:0;font:16.8px Roboto"><div id="mount"><div>House Movie Time</div><div style="font-family:${family}">09:40:00 am</div></div>`);
  const jobs = [2, 3, 4, undefined].map((captureEnv) => ({
    captureEnv, roboto,
    islands: [{ name: 'title', url: url('Arial'), width: 300, density: 1, png: join(dir, `${captureEnv}.png`) }],
  }));
  execFileSync(process.execPath, [shot, '--worker'], {
    input: jobs.map((job) => JSON.stringify(job)).join('\n') + '\n', timeout: 60000,
  });
  const faces = [{ family: 'Roboto', weight: '400', data: readFileSync(join(roboto, 'Roboto-Regular.woff2')).toString('base64') }];
  for (const { captureEnv, islands } of jobs) {
    const browser = await launchForCapture(captureEnv);
    try {
      const page = await browser.newPage({ viewport: { width: 300, height: 100 } });
      await page.addInitScript(installCaptureFonts, { faces, captureEnv });
      await page.goto(url('Roboto'));
      const height = await page.locator('#mount').evaluate((el) => el.offsetHeight);
      const png = readFileSync(islands[0].png);
      assert.equal(png.readUInt32BE(20), height, `island line height at revision ${captureEnv}`);
      const capture = await page.locator('#mount').screenshot({ omitBackground: true });
      assert.ok(png.equals(capture), `island text placement at revision ${captureEnv}`);
    } finally {
      await browser.close();
    }
  }
});

test('revision 5 draws Hebrew in Android\'s Noto Sans Hebrew, and Thai by weight, keeping Latin as in revision 4 (#3086, #3144)', { skip }, async () => {
  const faces = robotoFaces();
  async function lines(captureEnv) {
    const browser = await launchForCapture(captureEnv);
    try {
      const page = await browser.newPage();
      await page.addInitScript(installCaptureFonts, { faces, captureEnv });
      // HA's page declares Roboto's faces itself (roboto.ts, by exact weight). Chromium matches weight before code
      // point, so a Hebrew face must share a Roboto face's weight to be picked at all: without these rules a face
      // spanning a range of weights passed here and was never used on HA's page.
      const css = faces.map((f) => `@font-face{font-family:Roboto;font-weight:${f.weight};font-style:normal;`
        + `src:url(data:font/woff2;base64,${f.data}) format("woff2")}`).join('');
      await page.goto('data:text/html,' + encodeURIComponent(`<!doctype html><html lang="he"><head><style>${css}</style></head><body></body></html>`));
      return await page.evaluate(async () => {
        const box = (text, weight, size) => {
          const line = document.createElement('div');
          line.style.cssText = `font: ${weight} ${size}px Roboto, Noto, sans-serif; white-space: nowrap; position: absolute`;
          line.textContent = text;
          document.body.append(line);
          return line;
        };
        const shown = [['תחזית:', 400, 16.8], ['יומי', 500, 14], ['תחזית', 700, 16.8], ['Forecast:', 400, 16.8], ['ל', 500, 100], ['ל', 700, 100],
          ['ก', 400, 100], ['ก', 700, 100]]
          .map(([text, weight, size]) => box(text, weight, size));
        await document.fonts.ready;
        return shown.map((line) => [line.getBoundingClientRect().height, line.getBoundingClientRect().width]);
      });
    } finally {
      await browser.close();
    }
  }
  const before = await lines(4);
  const after = await lines(5);
  // Noto Sans Hebrew's hhea box (2189 and -600 of 2048): Chromium rounds its ascent and descent to the nearest pixel,
  // 18 + 5 px at 16.8 px and 15 + 4 at 14, where GeckoView rounds them out (15 + 5 at 14).
  assert.deepEqual(after.slice(0, 3).map(([h]) => h), [23, 19, 23]);
  assert.ok(before[0][0] < 23, `revision 4 drew the Hebrew line ${before[0][0]} px tall`);
  // Its Regular at 500 (as Android picks it) and its Bold at 700: "ל" is 1085 and 1171 units of 2048.
  assert.ok(Math.abs(after[4][1] - 52.98) <= 0.5, `500: ${after[4][1]}`);
  assert.ok(Math.abs(after[5][1] - 57.18) <= 0.5, `700: ${after[5][1]}`);
  // Verify the HA stack reaches both Thai faces on a page with Roboto web fonts (#3144).
  assert.ok(Math.abs(after[6][1] - 61.72) <= 0.5, 'Thai Regular width ' + after[6][1]);
  assert.ok(Math.abs(after[7][1] - 65.19) <= 0.5, 'Thai Bold width ' + after[7][1]);
  // Latin text draws as revision 4 drew it.
  assert.deepEqual(after[3], before[3]);
});

// HA's ha-marquee-text puts an inline block at vertical-align: middle in a normal line.
test('revision 3 adds panel leading to normal Roboto lines under every panel name', { skip }, async () => {
  const faces = robotoFaces();
  faces.push({ family: 'Inter', weight: '100 900', data: interBytes().toString('base64') });
  const browser = await launchForCapture();
  try {
    for (const deviceScaleFactor of [1.5, 2]) {
      const page = await browser.newPage({ deviceScaleFactor });
      await page.setContent('<!doctype html><body></body>');
      async function measure(captureEnv) {
        await page.evaluate(() => document.fonts.clear());
        await page.evaluate(installCaptureFonts, { faces, captureEnv });
        return page.evaluate(async () => {
          await Promise.all([...document.fonts].map((face) => face.loaded));
          const height = (font) => {
            const line = document.createElement('div');
            line.style.font = font;
            line.style.whiteSpace = 'nowrap';
            const text = document.createElement('span');
            text.style.display = 'inline-block';
            text.style.verticalAlign = 'middle';
            text.textContent = 'Midday';
            line.append(text);
            document.body.replaceChildren(line);
            return line.getBoundingClientRect().height;
          };
          const popovers = {};
          for (const family of ['Roboto', 'Arial', 'Helvetica', 'Tahoma', 'Verdana', 'Helvetica Neue']) {
            const line = document.createElement('div');
            line.style.font = `400 15px "${family}"`;
            line.textContent = 'Bins out';
            document.body.replaceChildren(line);
            popovers[family] = line.getBoundingClientRect().height;
          }
          return {
            popovers,
            families: [...new Set([...document.fonts].map((face) => face.family))],
            title: height('700 20px Roboto'), artist: height('400 16px Roboto'),
            explicit: height('500 16px/24px Roboto'), inter: height('400 16px Inter'),
          };
        });
      }
      const original = await measure(2);
      const panel = await measure(3);
      assert.deepEqual(await measure(4), panel);
      // As in captureEnvProblems, allow half a CSS pixel for host font rounding.
      for (const [actual, expected] of [[original.title, 25.71875], [original.artist, 20.265625],
        [panel.title, 28.21875], [panel.artist, 22.265625]]) {
        assert.ok(Math.abs(actual - expected) <= 0.5, `at ${deviceScaleFactor}x: expected ${expected}, got ${actual}`);
      }
      assert.equal(panel.explicit, original.explicit);
      assert.equal(panel.inter, original.inter);
      assert.ok(panel.popovers.Roboto > original.popovers.Roboto);
      assert.deepEqual(original.families, ['Roboto', 'Inter']);
      for (const [family, height] of Object.entries(panel.popovers)) {
        assert.equal(height, panel.popovers.Roboto, `${family} at ${deviceScaleFactor}x`);
      }
      await page.close();
    }
  } finally {
    await browser.close();
  }
});

test('every case with `panel_words` has a text this Chromium writes in another way than the panel', { skip }, async (t) => {
  const parity = new URL('../../../engines/engine-vitro/src/', import.meta.url);
  const read = (url) => readFileSync(url, 'utf8');
  const marked = markedCases(fileURLToPath(new URL('test/parity/corpus', parity)));
  assert.ok(marked.length > 0);
  const browser = await launchForCapture();
  t.after(() => browser.close());
  const page = await (await newCaptureContext(browser)).newPage();
  const module = (name) => read(new URL(`../lib/${name}`, import.meta.url)).replace(/^import .*$/gm, '').replace(/^export /gm, '');
  await page.setContent('<!doctype html>');
  await page.addScriptTag({ content: `${module('localecurrency.mjs')}\n${module('localecapture.mjs')}` });
  for (const c of marked) {
    const panel = JSON.parse(read(new URL(`main/resources/dev/glassworks/engine/vitro/locale/${c.language}.json`, parity)));
    // eslint-disable-next-line no-undef -- the page's own, from the script above
    assert.deepEqual(unneeded(c, panel, await page.evaluate((tag) => captureTable(tag), c.language)), []);
  }
});
