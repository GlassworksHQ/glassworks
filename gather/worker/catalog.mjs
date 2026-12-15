import { readdirSync, readFileSync, writeFileSync } from 'node:fs';
const root = new URL('../../frames/', import.meta.url);
const frames = readdirSync(root, { withFileTypes: true })
  .filter((entry) => entry.isDirectory())
  .map(({ name }) => {
    const { id, name: title, status } = JSON.parse(readFileSync(new URL(name + '/design/frame.json', root)));
    if (id !== name) throw Error('Mismatched frame directory');
    return { id, name: title, status };
  });
writeFileSync(
  new URL('src/local-catalog.mjs', import.meta.url),
  'export const frames = ' + JSON.stringify(frames) + ';\n',
);
