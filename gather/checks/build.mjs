import { readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { checks } from './recipes.mjs';
import { build } from 'vite';
import { fileURLToPath } from 'node:url';
const path = (relative) => fileURLToPath(new URL(relative, import.meta.url));
// Embed public geometry with the client. A private /check link never requests a model by name.
const frames = new URL('../../frames/', import.meta.url);
// eslint-disable-next-line security/detect-non-literal-fs-filename -- fixed repository directory
const models = readdirSync(frames, { withFileTypes: true })
  .filter((entry) => entry.isDirectory())
  .map((entry) => {
    // eslint-disable-next-line security/detect-non-literal-fs-filename -- checked-in frame from the directory above
    const { name, model } = JSON.parse(readFileSync(new URL(entry.name + '/design/frame.json', frames), 'utf8'));
    return [name, model];
  });
await build({
  configFile: false,
  define: { __GATHER_MODELS__: JSON.stringify(models) },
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
