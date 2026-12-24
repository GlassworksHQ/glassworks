import { mkdirSync, copyFileSync, existsSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
const root = new URL('../../frames/', import.meta.url);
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
      status,
      summary,
      display,
      boot,
      render,
      kind,
      base,
      kiln,
    // eslint-disable-next-line security/detect-non-literal-fs-filename -- frame.json inside a folder just listed under frames/
    } = JSON.parse(readFileSync(new URL(name + '/design/frame.json', root)));
    if (id !== name) throw Error('Mismatched frame directory');
    const src = new URL(name + '/design/render.webp', root);
    // eslint-disable-next-line security/detect-non-literal-fs-filename -- a frame's own render.webp under frames/
    const image = render === 'render.webp' && existsSync(src);
    if (image) copyFileSync(src, new URL(id + '.webp', assets));
    return { id, name: title, status, summary, display, boot: { androidApi: boot?.androidApi }, image, kind, base, kiln };
  });
// eslint-disable-next-line security/detect-non-literal-fs-filename -- build output at a fixed path inside this repo
writeFileSync(
  new URL('src/local-catalog.mjs', import.meta.url),
  'export const frames = ' + JSON.stringify(frames) + ';\n',
);
