#!/usr/bin/env node
// Bundles client.ts (WebSerial + @glassworks/adb + @glassworks/fastboot + @glassworks/fel + @glassworks/rockusb)
// and official Glassworks branding into one self-contained build/client.html with SHA-256 script CSP.

import { createHash } from 'node:crypto';
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { build } from 'vite';

const root = import.meta.dirname;
const read = name => readFile(join(root, name), 'utf8');

const result = await build({
  root,
  configFile: false,
  publicDir: false,
  build: {
    target: 'es2022',
    write: false,
    minify: true,
    lib: { entry: join(root, 'client.ts'), name: 'GlassworksRemoteBench', formats: ['iife'] },
  },
});

const files = (Array.isArray(result) ? result[0] : result).output;
if (files.length !== 1 || files[0].type !== 'chunk') {
  throw new Error('Expected one JavaScript bundle');
}

const js = files[0].code.replace(/<\/script/gi, '<\\/script');
const hash = createHash('sha256').update(js).digest('base64');
const html = (await read('client.html'))
  .replace('<!-- MARK -->', await read('../../site/public/brand/mark-on-light.svg'))
  .replace('SCRIPT_HASH', hash)
  .replace('/* BUNDLE */', () => js);

await mkdir(join(root, 'build'), { recursive: true });
const out = join(root, 'build', 'client.html');
await writeFile(out, html);
console.log(out);
