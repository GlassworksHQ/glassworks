import { mkdirSync, copyFileSync, existsSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
const root = new URL('../../frames/', import.meta.url);
const assets = new URL('public/frames/', import.meta.url);
mkdirSync(assets, { recursive: true });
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
    } = JSON.parse(readFileSync(new URL(name + '/design/frame.json', root)));
    if (id !== name) throw Error('Mismatched frame directory');
    const src = new URL(name + '/design/render.webp', root);
    const image = render === 'render.webp' && existsSync(src);
    if (image) copyFileSync(src, new URL(id + '.webp', assets));
    return { id, name: title, status, summary, display, boot: { androidApi: boot?.androidApi }, image, kind, base, kiln };
  });
writeFileSync(
  new URL('src/local-catalog.mjs', import.meta.url),
  'export const frames = ' + JSON.stringify(frames) + ';\n',
);
