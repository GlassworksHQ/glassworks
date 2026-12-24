// The page as a browser would run it, bundled so JSDOM can evaluate its modules.
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';

const root = new URL('../worker/public/', import.meta.url);
const { buildSync } = createRequire(new URL('../worker/package.json', import.meta.url))('esbuild');
export const read = (file) => readFileSync(new URL(file, root), 'utf8');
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
