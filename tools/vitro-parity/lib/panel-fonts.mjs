// The HA capture and the host island worker draw with the same panel fonts. A wider fallback
// on either page can make ApexCharts drop every other time label as overlapping (#2621).
import { readFileSync } from 'node:fs';
import { join } from 'node:path';

/** HA's Roboto files (its frontend's static/fonts/roboto) and the weight each is. */
export const ROBOTO_FACES = [['Light', '300'], ['Regular', '400'], ['Medium', '500'], ['Bold', '700']];

/** Read each island font once. Without a folder the island draws in the host's fonts. */
export function islandFontFaces(robotoDir, read = readFileSync) {
  if (!robotoDir) return [];
  return ROBOTO_FACES.map(([name, weight]) => ({
    family: 'Roboto', weight, data: read(join(robotoDir, `Roboto-${name}.woff2`)).toString('base64'),
  }));
}

/** Runs in the capture page before HA loads. Playwright serializes this function without its module scope. */
export function installCaptureFonts({ faces, captureEnv, island = false }) {
  // Before revision 3 only the island worker registered Android 10's sans aliases.
  const aliases = island || captureEnv === 3 ? ['Arial', 'Helvetica', 'Tahoma', 'Verdana'] : [];
  // Calendar Card Pro falls through Helvetica Neue to Android's system-ui, also Roboto.
  if (captureEnv === 3) aliases.push('Helvetica Neue');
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
    if (f.family === 'Roboto') {
      for (const family of aliases) document.fonts.add(new FontFace(family, bytes, descriptors));
    }
  }
}
