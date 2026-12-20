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
  const aliases = island || captureEnv >= 3 ? ['Arial', 'Helvetica', 'Tahoma', 'Verdana'] : [];
  // Calendar Card Pro falls through Helvetica Neue to Android's system-ui, also Roboto.
  if (captureEnv >= 3) aliases.push('Helvetica Neue');
  for (const f of faces) {
    const bytes = Uint8Array.from(atob(f.data), (ch) => ch.charCodeAt(0));
    const descriptors = { weight: f.weight, style: 'normal' };
    if (captureEnv >= 3 && f.family === 'Roboto') {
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
  if (captureEnv >= 5) {
    // A panel draws Hebrew in Android's Noto Sans Hebrew, the fallback for Roboto and the families Android aliases to
    // it, and GeckoView's normal line with Hebrew in it is as tall as that font's box (#3086). A host's Chromium took
    // its generic sans (DejaVu Sans), a shorter line. So these families take the Hebrew code points from the font
    // u2e31_fallback.py installs: its Regular up to 500, its Bold above, as Android picks between its two faces.
    // Chromium matches a family's faces by weight first and only then by code point, so each Hebrew face takes the
    // exact weight of a Roboto face it joins: the ones above, and HA's own Thin and Black (roboto.ts) for Roboto on
    // HA's page. A weight no Roboto face has would win that weight's matches and drop its Latin text.
    // Chromium's automatic fallback draws even bold Thai with the Regular face (#3144).
    const scripts = [
      ['Hebrew', 'U+0590-05FF, U+FB1D-FB4F'],
      ['Thai', 'U+0E00-0E7F'],
    ];
    const weights = (family) => [...new Set([...(family === 'Roboto' && !island ? ['100', '900'] : []),
      ...faces.filter((f) => f.family === 'Roboto').map((f) => f.weight)])].sort((a, b) => a - b);
    for (const family of ['Roboto', ...aliases]) {
      for (const weight of weights(family)) {
        const bold = Number(weight) > 500;
        for (const [script, unicodeRange] of scripts) {
          const src = `local("Noto Sans ${script}${bold ? ' Bold' : ''}"), local("NotoSans${script}${bold ? '-Bold' : ''}")`;
          const face = new FontFace(family, src, { weight, style: 'normal', unicodeRange });
          document.fonts.add(face);
          // Begin loading now so document.fonts.ready waits for the face.
          face.load().catch(() => {});
        }
      }
    }
  }
}
