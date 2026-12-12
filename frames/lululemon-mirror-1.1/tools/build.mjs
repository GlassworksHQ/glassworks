// Build one local HTML file. No dev server, external scripts or network requests.
import { createHash } from 'node:crypto';
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { build } from 'vite';

const root = import.meta.dirname;
const read = name => readFile(join(root, name), 'utf8');
const result = await build({
  root, configFile: false, publicDir: false,
  build: {
    target: 'es2022', write: false, minify: true,
    lib: { entry: join(root, 'main.ts'), name: 'MirrorReader', formats: ['iife'] },
  },
});
const files = (Array.isArray(result) ? result[0] : result).output;
if (files.length !== 1 || files[0].type !== 'chunk') throw new Error('Expected one JavaScript bundle');
const js = files[0].code.replace(/<\/script/gi, '<\\/script');
const hash = createHash('sha256').update(js).digest('base64');
const licence = 'Glassworks • Copyright (c) 2026 Glassworks contributors\n' +
  'Tango / ya-webadb • Copyright (c) 2020-2025 Simon Chan\n' + await read('../../../LICENSE');
const html = (await read('index.html'))
  .replace('<!-- MARK -->', await read('../../../site/public/brand/mark-on-light.svg'))
  .replace('SCRIPT_HASH', hash)
  .replace('/* BUNDLE */', () => js)
  .replace('</html>', '<!--\n' + licence + '\n-->\n</html>');
await mkdir(join(root, 'build'), { recursive: true });
const out = join(root, 'build', 'lululemon-mirror-1.1.html');
await writeFile(out, html);
console.log(out);
