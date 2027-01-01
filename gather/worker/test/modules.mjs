// Load the real Worker module graph, optionally with shorter timers, without
// adding test-only controls to production code.
import { readFileSync } from 'node:fs';
import { dirname, relative, resolve } from 'node:path';

export function modules(entry, patch = {}) {
  const root = resolve('../..');
  const seen = new Map();
  (function visit(path) {
    if (seen.has(path)) return;
    let contents = readFileSync(path, 'utf8');
    for (const [from, to] of patch[relative(resolve('src'), path)] ?? []) {
      if (!contents.includes(from)) throw Error('Nothing to patch in ' + path + ': ' + from);
      contents = contents.replace(from, to);
    }
    // The one package the Worker uses, by its path: only relative names are looked up here.
    contents = contents.replace("from 'postal-mime'", "from '" + relative(dirname(path), resolve('node_modules/postal-mime/dist/esm/postal-mime.js')) + "'");
    seen.set(path, contents);
    for (const [, spec] of contents.matchAll(/(?:from|import)\s+'(\.[^']+)'/g)) visit(resolve(dirname(path), spec));
  })(resolve(entry));
  return [...seen].map(([path, contents]) => ({ type: 'ESModule', path: relative(root, path), contents }));
}

/** People hear that a session ended before its files are deleted, so give the bucket a moment to empty. */
export async function emptied(mf, prefix = '') {
  const bucket = await mf.getR2Bucket('FILES');
  for (let i = 0; i < 100; i++) {
    if (!(await bucket.list({ prefix })).objects.length) return true;
    await new Promise((resolve) => setTimeout(resolve, 50));
  }
  return false;
}
