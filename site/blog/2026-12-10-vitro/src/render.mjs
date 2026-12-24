#!/usr/bin/env node
/*
 * Renders the Vitro post's diagrams from the HTML beside this script:
 *   headline-stats.html         → ../headline-stats.webp         (1200×250)
 *   performance-comparison.html → ../performance-comparison.webp (1200×700)
 *   architecture.html           → ../architecture.webp           (1200×680)
 *
 * What it touches: reads the two .html files, writes the two .webp files in the post folder, and
 * nothing else. It starts a headless Chromium through Playwright; the pages make no network
 * requests. The WebP is encoded by that same Chromium (canvas.toDataURL), so no image tools are
 * needed.
 *
 * Playwright isn't a repo dependency. Install it in a scratch folder (`npm i playwright` there) and
 * point PLAYWRIGHT_DIR at its package folder, or leave PLAYWRIGHT_DIR unset where a plain
 * `import("playwright")` resolves:
 *   PLAYWRIGHT_DIR=/path/to/node_modules/playwright node site/blog/2026-12-10-vitro/src/render.mjs
 * Its Chromium must be installed (`npx playwright install chromium`).
 *
 * Fonts: the pages ask for Inter and JetBrains Mono (the site's fonts) and fall back to the system
 * stacks. If JetBrains Mono isn't installed, set GW_FONT_DIR to a folder holding its TTFs
 * (JetBrainsMono-Regular.ttf, -Medium, -SemiBold, -Bold); they're loaded for the render only.
 *
 * Usage: node render.mjs [headline-stats|performance-comparison|architecture]   (no argument renders all)
 */
import { readdirSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const IMAGES = {
  "headline-stats": { width: 1200, height: 250 },
  "performance-comparison": { width: 1200, height: 700 },
  architecture: { width: 1200, height: 680 },
};
const QUALITY = 0.9;

const pw = process.env.PLAYWRIGHT_DIR
  ? await import(pathToFileURL(join(process.env.PLAYWRIGHT_DIR, "index.mjs")).href)
  : await import("playwright");
const { chromium } = pw.default ?? pw;

const WEIGHTS = { Regular: 400, Medium: 500, SemiBold: 600, Bold: 700 };
function fontFaces() {
  const dir = process.env.GW_FONT_DIR;
  if (!dir) return "";
  return readdirSync(dir)
    .map((f) => [f, f.match(/^JetBrainsMono-(Regular|Medium|SemiBold|Bold)\.(ttf|woff2)$/)])
    .filter(([, m]) => m)
    .map(([f, m]) => `@font-face{font-family:"JetBrains Mono";font-weight:${WEIGHTS[m[1]]};src:url("${pathToFileURL(join(dir, f)).href}")}`)
    .join("\n");
}

const names = process.argv.slice(2);
for (const n of names) if (!IMAGES[n]) throw new Error(`unknown image ${n}; one of ${Object.keys(IMAGES).join(", ")}`);

const browser = await chromium.launch();
try {
  for (const name of names.length ? names : Object.keys(IMAGES)) {
    const { width, height } = IMAGES[name];
    const page = await browser.newPage({ viewport: { width, height }, deviceScaleFactor: 1 });
    await page.goto(pathToFileURL(join(here, `${name}.html`)).href);
    const faces = fontFaces();
    if (faces) await page.addStyleTag({ content: faces });
    await page.evaluate(() => document.fonts.ready);
    const png = await page.screenshot({ type: "png", clip: { x: 0, y: 0, width, height } });
    const webp = await page.evaluate(
      async ({ b64, q }) => {
        const img = new Image();
        img.src = `data:image/png;base64,${b64}`;
        await img.decode();
        const c = document.createElement("canvas");
        c.width = img.naturalWidth;
        c.height = img.naturalHeight;
        c.getContext("2d").drawImage(img, 0, 0);
        return c.toDataURL("image/webp", q).split(",")[1];
      },
      { b64: png.toString("base64"), q: QUALITY },
    );
    const out = join(here, "..", `${name}.webp`);
    writeFileSync(out, Buffer.from(webp, "base64"));
    console.log(`${out} (${width}×${height})`);
    await page.close();
  }
} finally {
  await browser.close();
}
