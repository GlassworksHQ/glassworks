// The page as a browser would run it, bundled so JSDOM can evaluate its modules.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';

const root = new URL('../worker/public/', import.meta.url);
const { buildSync } = createRequire(new URL('../worker/package.json', import.meta.url))('esbuild');
export const read = (file) => readFileSync(new URL(file, root), 'utf8');
// To look for a value in a text, use this. Never build a pattern from the value: Codacy refuses that, and so does a test.
export const includes = (text, part, what = '') =>
  assert.ok(text.includes(part), `${what && what + ': '}${part} is missing in: ${text}`);
let bundle;
export function app() {
  bundle ??= buildSync({
    entryPoints: [fileURLToPath(new URL('app.js', root))],
    bundle: true,
    write: false,
    format: 'iife',
    target: 'es2022',
    external: ['/bench/device.js'],
  }).outputFiles[0].text;
  return bundle;
}
