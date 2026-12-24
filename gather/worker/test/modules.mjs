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
    seen.set(path, contents);
    for (const [, spec] of contents.matchAll(/(?:from|import)\s+'(\.[^']+)'/g)) visit(resolve(dirname(path), spec));
  })(resolve(entry));
  return [...seen].map(([path, contents]) => ({ type: 'ESModule', path: relative(root, path), contents }));
}
