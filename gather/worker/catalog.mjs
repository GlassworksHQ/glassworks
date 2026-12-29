import { mkdirSync, copyFileSync, existsSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { build } from 'vite';
import { fileURLToPath } from 'node:url';
import { validateScripts } from '../checks/frames.mjs';
import english from '../../kiln/apps/kiln/src/i18n/catalogs/kiln/en.json' with { type: 'json' };
const root = new URL('../../frames/', import.meta.url);
// The inbox only accepts names from the frame's published recipe. Build the same English
// diagnostic vocabulary as Kiln so the service never needs to trust a client-supplied log.
const reportWords = Object.fromEntries(Object.entries(english).filter(([key]) => key.startsWith('diagnosis.')));
const reportFiles = {};
const assets = new URL('public/frames/', import.meta.url);
// eslint-disable-next-line security/detect-non-literal-fs-filename -- build output folder at a fixed path inside this repo
mkdirSync(assets, { recursive: true });
// eslint-disable-next-line security/detect-non-literal-fs-filename -- the repo's own frames folder
const frames = readdirSync(root, { withFileTypes: true })
  .filter((entry) => entry.isDirectory())
  .map(({ name }) => {
    const {
      id,
      name: title,
      brand,
      status,
      summary,
      display,
      boot,
      render,
      model,
      gather,
      kind,
      base,
      kiln,
      // eslint-disable-next-line security/detect-non-literal-fs-filename -- frame.json inside a folder just listed under frames/
    } = JSON.parse(readFileSync(new URL(name + '/design/frame.json', root)));
    if (id !== name) throw Error('Mismatched frame directory');
    if (!/^[a-z0-9][a-z0-9.-]{0,80}$/.test(name)) throw Error('Invalid frame directory');
    const installer = new URL(name + '/design/installer.json', root);
    // eslint-disable-next-line security/detect-non-literal-fs-filename -- fixed file under the validated frame directory above
    if (existsSync(installer)) {
      // eslint-disable-next-line security/detect-non-literal-fs-filename -- the same checked-in installer.json, never an input path
      const { flows } = JSON.parse(readFileSync(installer));
      reportFiles[id] = [...new Set(Object.values(flows ?? {}).flatMap(flow =>
        flow.steps.flatMap(step => step.downloads ?? [])))];
    }
    const src = new URL(name + '/design/render.webp', root);
    // eslint-disable-next-line security/detect-non-literal-fs-filename -- a frame's own render.webp under frames/
    const image = render === 'render.webp' && existsSync(src);
    if (image) copyFileSync(src, new URL(id + '.webp', assets));
    return {
      id,
      name: title,
      brand,
      status,
      summary,
      display,
      model,
      gather: validateScripts(gather),
      boot: { androidApi: boot?.androidApi },
      image,
      kind,
      base,
      kiln,
    };
  });
// eslint-disable-next-line security/detect-non-literal-fs-filename -- build output at a fixed path inside this repo
writeFileSync(
  new URL('src/local-catalog.mjs', import.meta.url),
  'export const frames = ' + JSON.stringify(frames) + ';\n'
    + 'export const reportFiles = ' + JSON.stringify(reportFiles) + ';\n'
    + 'export const reportWords = ' + JSON.stringify(reportWords) + ';\n',
);

// Keep React and the shared Kiln renderer out of the private check and room clients.
await build({
  configFile: false,
  publicDir: false,
  define: { 'process.env.NODE_ENV': JSON.stringify('production') },
  build: {
    target: 'es2022',
    outDir: fileURLToPath(assets),
    emptyOutDir: false,
    lib: {
      entry: fileURLToPath(new URL('../models.jsx', import.meta.url)),
      formats: ['es'],
      fileName: () => 'models.js',
      cssFileName: 'models',
    },
  },
});

copyFileSync(new URL('../../core/src/main/assets/manage/inter.woff2', import.meta.url), new URL('inter.woff2', assets));
copyFileSync(new URL('../checks/new-device.mjs', import.meta.url), new URL('new-device.mjs', assets));
copyFileSync(new URL('../checks/android-details.mjs', import.meta.url), new URL('android-details.mjs', assets));
copyFileSync(new URL('../checks/bringup.mjs', import.meta.url), new URL('bringup.mjs', assets));
copyFileSync(new URL('../checks/recipes.mjs', import.meta.url), new URL('recipes.mjs', assets));
copyFileSync(new URL('../checks/evidence.mjs', import.meta.url), new URL('evidence.mjs', assets));
