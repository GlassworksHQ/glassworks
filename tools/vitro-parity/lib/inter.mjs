// Inter as Vitro draws it, for the pages a parity run compares Vitro with: the variable Inter 4.001 the app bundles
// (core/src/main/res/font/inter.ttf, its license and source in THIRD-PARTY-NOTICES.md), pinned by SHA-256.
// capture.mjs gives it to Chromium's pages and device.mjs serves it to GeckoView's, for themes that name Inter (the
// Vitro Glass theme does): Vitro bundles Inter, and without the same file each browser takes whatever Inter it has,
// or none (Android has none, so GeckoView drew Roboto).
//
// Touches: reads the one font file.
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

export const INTER_FILE = join(dirname(fileURLToPath(import.meta.url)), '..', '..', '..', 'core', 'src', 'main', 'res', 'font', 'inter.ttf');
export const INTER_SHA256 = '29160a80ff49ddcab2c97711247e08b1fab27a484a329ce8b813d820dc559031';

/** The pinned Inter's bytes, or a thrown error when the file isn't the pinned one. */
export function interBytes(file = INTER_FILE) {
  const bytes = readFileSync(file);
  const digest = createHash('sha256').update(bytes).digest('hex');
  if (digest !== INTER_SHA256) throw new Error(`Inter: ${file} isn't the pinned file (SHA-256 ${digest})`);
  return bytes;
}
