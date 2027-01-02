import { mkdirSync, copyFileSync, existsSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { build } from 'vite';
import { fileURLToPath } from 'node:url';
import { validateScripts } from '../checks/frames.mjs';
import { isStepText } from './public/kiln-report.mjs';
import english from '../../kiln/apps/kiln/src/i18n/catalogs/kiln/en.json' with { type: 'json' };
const root = new URL('../../frames/', import.meta.url);
// The inbox only accepts names from the frame's published recipe. Build the same English
// diagnostic vocabulary as Kiln so the service never needs to trust a client-supplied log.
const reportWords = Object.fromEntries(Object.entries(english).filter(([key]) => /^(?:diagnosis|problem\.diagnostic)\./.test(key) || key === 'picker.choose' || isStepText(key)));
const kiln = new URL('../../kiln/apps/kiln/src/i18n/catalogs/kiln/', import.meta.url);
// What we can ask and why, in the language of the mail that carries it, in the words Kiln shows it with.
const question = 'handoff.question.';
const reportQuestions = Object.fromEntries(
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- Kiln's own catalogs, a fixed folder inside this repo
  readdirSync(kiln)
    .filter((file) => file.endsWith('.json'))
    .map((file) => {
      // eslint-disable-next-line security/detect-non-literal-fs-filename -- a file just listed there
      const words = { ...english, ...JSON.parse(readFileSync(new URL(file, kiln))) };
      const kinds = Object.keys(words).filter((key) => key.startsWith(question)).map((key) => key.slice(question.length));
      return [file.slice(0, -5), Object.fromEntries(kinds.map((kind) => [kind, { text: words[question + kind], reason: words['handoff.reason.' + kind] }]))];
    }),
);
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
    let short;
    const installer = new URL(name + '/design/installer.json', root);
    // eslint-disable-next-line security/detect-non-literal-fs-filename -- fixed file under the validated frame directory above
    if (existsSync(installer)) {
      // eslint-disable-next-line security/detect-non-literal-fs-filename -- the same checked-in installer.json, never an input path
      const { flows, device, words } = JSON.parse(readFileSync(installer));
      short = (device ?? words)?.short;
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
      short,
    };
  });
// eslint-disable-next-line security/detect-non-literal-fs-filename -- build output at a fixed path inside this repo
writeFileSync(
  new URL('src/local-catalog.mjs', import.meta.url),
  'export const frames = ' + JSON.stringify(frames) + ';\n'
    + 'export const reportFiles = ' + JSON.stringify(reportFiles) + ';\n'
    + 'export const reportWords = ' + JSON.stringify(reportWords) + ';\n'
    + 'export const reportQuestions = ' + JSON.stringify(reportQuestions) + ';\n',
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
// Bundle the shared parsers so the workspace never has to resolve the CLI's source paths.
await build({
  configFile: false,
  publicDir: false,
  build: {
    target: 'es2022',
    outDir: fileURLToPath(assets),
    emptyOutDir: false,
    lib: {
      entry: fileURLToPath(new URL('../checks/workspace.mjs', import.meta.url)),
      formats: ['es'],
      fileName: () => 'checks.mjs',
    },
  },
});
