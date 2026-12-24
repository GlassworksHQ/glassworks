import { writeFileSync } from 'node:fs';
import { checks } from './recipes.mjs';
import { build } from 'vite';
import { fileURLToPath } from 'node:url';
const path = (relative) => fileURLToPath(new URL(relative, import.meta.url));
await build({
  configFile: false,
  root: path('.'),
  publicDir: false,
  build: {
    target: 'es2022',
    outDir: path('../worker/public/checks'),
    emptyOutDir: true,
    lib: { entry: path('client.mjs'), formats: ['es'], fileName: () => 'client.js' },
  },
});

// eslint-disable-next-line security/detect-non-literal-fs-filename -- build output at a fixed path inside this repo
writeFileSync(
  new URL('../worker/public/checks/index.json', import.meta.url),
  JSON.stringify(checks.map(({ id, title, frame, issue, usb }) => ({ id, title, frame, issue, usb }))),
);
