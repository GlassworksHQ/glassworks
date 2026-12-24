import { build } from 'vite';
import { copyFileSync, readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
const root = new URL('../tools/remote-bench/', import.meta.url);
const out = new URL('worker/public/bench/', import.meta.url);
await build({
  configFile: false,
  root: fileURLToPath(root),
  publicDir: false,
  build: {
    target: 'es2022',
    outDir: fileURLToPath(out),
    emptyOutDir: true,
    lib: { entry: fileURLToPath(new URL('client.ts', root)), formats: ['es'], fileName: () => 'device.js' },
  },
});
const source = readFileSync(new URL('client.html', root), 'utf8');
const markup = source
  .split('<body class="owner">')[1]
  .split('<script>')[0]
  .replace('The engineer can see', 'The maintainer and any paired AI can see')
  .replace('id="recent" checked', 'id="recent"');
writeFileSync(new URL('owner.txt', out), markup);
// The page filters shared text files with the same rules as device output.
copyFileSync(new URL('policy.mjs', root), new URL('policy.mjs', out));
