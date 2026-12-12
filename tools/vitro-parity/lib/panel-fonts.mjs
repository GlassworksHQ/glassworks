// The fonts a panel's web view draws an island in, for the parity harness's island shots
// (engines/engine-vitro/src/test/js/island-shot.mjs). Headless Chromium on a desk or CI draws with the host's fonts,
// which a panel doesn't have: what a family the page names resolves to has to be the panel's.
//
// A panel's sans is Roboto, and Android's font config (fonts.xml, Android 10) aliases Arial, Helvetica, Tahoma and
// Verdana to it. A card that names one of them draws Roboto there: ApexCharts' default "Helvetica, Arial, sans-serif"
// (apexcharts-card's axes) does. On a Linux host Chromium found neither and drew the axes in DejaVu Sans, about 15 %
// wider, so ApexCharts dropped every other time label as overlapping, where HA's page (Helvetica, whose advances are
// Arial's, about Roboto's) drew them all. So HA's Roboto goes into the island page under its own name and under each
// alias, as faces added from bytes, which win over a system font of the same name.
//
// Pure: reads the font files it's given, touches nothing else.
import { readFileSync } from 'node:fs';
import { join } from 'node:path';

/** HA's Roboto files (its frontend's static/fonts/roboto) and the weight each is. */
export const ROBOTO_FACES = [['Light', '300'], ['Regular', '400'], ['Medium', '500'], ['Bold', '700']];

/** The families Android 10's fonts.xml aliases to its sans (`<alias name="arial" to="sans-serif" />`, …). */
export const ANDROID_SANS_ALIASES = ['Arial', 'Helvetica', 'Tahoma', 'Verdana'];

/**
 * The faces an island page gets: each Roboto weight in [robotoDir], as Roboto and as each of Android's sans aliases,
 * as { family, weight, data } (data in base64). None without a folder: the island draws in the host's fonts.
 */
export function islandFontFaces(robotoDir, read = readFileSync) {
  if (!robotoDir) return [];
  const faces = [];
  for (const [name, weight] of ROBOTO_FACES) {
    const data = read(join(robotoDir, `Roboto-${name}.woff2`)).toString('base64');
    for (const family of ['Roboto', ...ANDROID_SANS_ALIASES]) faces.push({ family, weight, data });
  }
  return faces;
}

/** Runs in the capture page before HA loads. Playwright serializes this function without its module scope. */
export function installCaptureFonts({ faces, captureEnv }) {
  for (const f of faces) {
    const bytes = Uint8Array.from(atob(f.data), (ch) => ch.charCodeAt(0));
    const descriptors = { weight: f.weight, style: 'normal' };
    if (captureEnv === 3 && f.family === 'Roboto') {
      // Gecko uses the taller of Android 10 Roboto's OS/2 typo box and its hhea box for normal
      // lines. Chromium uses HA Roboto's hhea. Both hhea boxes match. Add only the difference
      // in leading (both line gaps are zero), leaving the baseline metrics and glyphs alone.
      const extra = (2146 + 555) - (1900 + 500);
      descriptors.lineGapOverride = `${100 * extra / 2048}%`;
    }
    document.fonts.add(new FontFace(f.family, bytes, descriptors));
  }
}
