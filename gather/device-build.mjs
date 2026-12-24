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
// eslint-disable-next-line security/detect-non-literal-fs-filename -- the repo's own client.html, at a fixed path
const source = readFileSync(new URL('client.html', root), 'utf8');
// eslint-disable-next-line xss/no-mixed-html -- cuts our own client.html into the owner page at build time
const markup = source
  .split('<body class="owner">')[1]
  .split('<script>')[0]
  .replace('The engineer can see', 'The maintainer and any paired AI can see')
  .replace('id="recent" checked', 'id="recent"');
// eslint-disable-next-line security/detect-non-literal-fs-filename -- build output at a fixed path inside this repo
writeFileSync(new URL('owner.txt', out), markup);
// The page filters shared text files with the same rules as device output.
copyFileSync(new URL('policy.mjs', root), new URL('policy.mjs', out));
