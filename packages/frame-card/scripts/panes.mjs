#!/usr/bin/env node
/**
 * Writes packages/frame-card/src/panes.generated.ts from every pane's pane.json and icon.svg (#231).
 *
 * Reads:  <module>/src/main/{java,kotlin}/**\/pane.json, the icon.svg beside each and its words/<lang>.json if any
 *         (read-only), in every Gradle module under MODULE_ROOTS (core, pane-api, engines/*, panes/*, libs/*,
 *         frames/<id>/android and frames/<id>/panes/*). Finding no pane is an error, not an empty list.
 * Writes: packages/frame-card/src/panes.generated.ts, nothing else.
 *
 *   node packages/frame-card/scripts/panes.mjs          (or: npm run panes -w @glassworks/frame-card)
 *   node packages/frame-card/scripts/panes.mjs --check  (exit 1 if the committed file is stale)
 *
 * The generated module is plain TypeScript, so every bundler that compiles frame-card (Next.js in Kiln
 * and glassworks.dev, Vite in the tests) takes it without JSON or SVG loaders. test/panes.test.ts fails
 * when the file is older than the pane files. Same input, same bytes.
 */
import { existsSync, lstatSync, readFileSync, readdirSync, realpathSync, statSync, writeFileSync } from 'node:fs';
import { dirname, join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
export const REPO = join(HERE, '../../..');
export const OUT = join(HERE, '../src/panes.generated.ts');

/* shipping stages first, then the rest, as the frame catalog orders frames */
const ORDER = { stable: 0, beta: 1, alpha: 2, development: 3, planned: 4 };

/** Where Gradle modules are looked for, from the repo root; `*` is one folder level (as the app's RepoFiles). */
export const MODULE_ROOTS = ['libs', 'core', 'pane-api', 'engines', 'panes', 'frames/*/android', 'frames/*/panes'];
/** Folders never walked into: build output, caches, and a module's own sources. */
const SKIP = new Set(['build', '.gradle', '.kotlin', 'node_modules', 'src', '.git']);

const isDir = (p) => existsSync(p) && statSync(p).isDirectory();

/** Every module folder (one with src/main) under MODULE_ROOTS in [repo]. */
export function modules(repo = REPO) {
  const tops = MODULE_ROOTS.flatMap((pattern) =>
    pattern.split('/').reduce(
      (dirs, part) =>
        part === '*'
          ? dirs.flatMap((d) => readdirSync(d, { withFileTypes: true }).filter((e) => e.isDirectory()).map((e) => join(d, e.name)).sort())
          : dirs.map((d) => join(d, part)).filter(isDir),
      [repo],
    ),
  );
  const found = [];
  const walk = (dir) => {
    if (isDir(join(dir, 'src/main'))) found.push(dir);
    for (const e of readdirSync(dir, { withFileTypes: true })) if (e.isDirectory() && !SKIP.has(e.name)) walk(join(dir, e.name));
  };
  tops.forEach(walk);
  return [...new Set(found)].sort();
}

/** Every pane.json in every module's src/main/java and src/main/kotlin, as absolute paths. Throws when there is none. */
export function paneFiles(repo = REPO) {
  const files = modules(repo).flatMap((m) =>
    ['java', 'kotlin'].map((d) => join(m, 'src/main', d)).filter(isDir).flatMap((src) =>
      readdirSync(src, { recursive: true })
        .map(String)
        .filter((f) => f.split(/[\\/]/).pop() === 'pane.json')
        .map((f) => join(src, f)),
    ),
  );
  if (files.length === 0) throw new Error(`no pane.json in any module's src/main/java or src/main/kotlin under ${MODULE_ROOTS.join(', ')} in ${repo}`);
  return files.sort();
}

/** The languages a pane's words file may be in: languages.json's tags (pane-api's), English left out (it's pane.json). */
export function wordLanguages(repo = REPO) {
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- the repo's own languages.json, at a fixed path under the repo root
  const data = JSON.parse(readFileSync(join(repo, 'pane-api/src/main/resources/dev/glassworks/i18n/languages.json'), 'utf8'));
  return new Set(Object.keys(data).filter((tag) => !tag.startsWith('_') && tag !== 'en'));
}

/**
 * A pane's words in other languages, by language, from the words/<lang>.json files beside its pane.json (docs/i18n.md,
 * "A pane's words"); undefined when it has none. English is pane.json itself.
 *
 * Only `<lang>.json` for a language in [languages] is read; other names are left to tools/i18n/check.py, which names
 * them. Each must be a regular file in the words folder itself (not a link, not a folder), and a plain JSON object:
 * anything else fails the build, as check.py fails the check.
 */
export function paneWords(dir, languages = wordLanguages()) {
  // [dir] is a pane.json's folder, found by paneFiles under the repo's modules; `words` is a fixed name in it.
  const folder = join(dir, 'words');
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- a pane's own words folder (above)
  if (!existsSync(folder)) return undefined;
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- the same folder: refused unless a real folder, not a link
  if (!lstatSync(folder).isDirectory()) throw new Error(`${folder}: not a folder`);
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- the same folder, checked just above
  const root = realpathSync(folder);
  const out = {};
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- the same folder, checked just above
  for (const name of readdirSync(folder).sort()) {
    const lang = name.endsWith('.json') ? name.slice(0, -'.json'.length) : '';
    if (!languages.has(lang)) continue;
    const file = join(folder, name);
    // eslint-disable-next-line security/detect-non-literal-fs-filename -- <lang>.json for a languages.json tag, directly in the folder
    if (!lstatSync(file).isFile()) throw new Error(`${file}: not a regular file`);
    // eslint-disable-next-line security/detect-non-literal-fs-filename -- the same file, a regular file (above)
    const real = realpathSync(file);
    if (dirname(real) !== root) throw new Error(`${file}: outside its words folder`);
    let data;
    try {
      // eslint-disable-next-line security/detect-non-literal-fs-filename -- a regular file whose real path is directly in the words folder (above)
      data = JSON.parse(readFileSync(real, 'utf8'));
    } catch (e) {
      throw new Error(`${file}: not JSON (${e.message})`);
    }
    if (typeof data !== 'object' || data === null || Array.isArray(data)) throw new Error(`${file}: not an object`);
    out[lang] = data;
  }
  return Object.keys(out).length ? out : undefined;
}

/** Every pane: general panes first, then frame panes; within each, by stage and then by name. */
export function readPanes(repo = REPO) {
  const languages = wordLanguages(repo);
  return paneFiles(repo)
    .map((f) => {
      const dir = dirname(f);
      const data = JSON.parse(readFileSync(f, 'utf8'));
      const icon = readFileSync(join(dir, 'icon.svg'), 'utf8').trim();
      const words = paneWords(dir, languages);
      return { ...data, icon, source: relative(repo, dir).split('\\').join('/'), ...(words ? { words } : {}) };
    })
    .sort((a, b) => (a.frame ? 1 : 0) - (b.frame ? 1 : 0) || ORDER[a.status] - ORDER[b.status] || a.name.localeCompare(b.name, 'en'));
}

export function render(panes) {
  return (
    '// Generated by packages/frame-card/scripts/panes.mjs from each pane\'s pane.json and icon.svg (issue 231).\n' +
    '// Don\'t edit it; change the pane\'s files and run `npm run panes -w @glassworks/frame-card`.\n' +
    "import type { PaneInfo } from './panes';\n\n" +
    `export const PANE_FILES: readonly PaneInfo[] = ${JSON.stringify(panes, null, 2)};\n`
  );
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  const want = render(readPanes());
  if (process.argv.includes('--check')) {
    // the tests: is the committed file what the pane files give?
    let have = '';
    try { have = readFileSync(OUT, 'utf8'); } catch { /* missing counts as stale */ }
    if (have !== want) {
      console.error(`${relative(REPO, OUT)} is stale: run npm run panes -w @glassworks/frame-card and commit it`);
      process.exit(1);
    }
  } else {
    writeFileSync(OUT, want);
    console.log(`wrote ${relative(REPO, OUT)} (${readPanes().length} panes from ${modules().map((m) => relative(REPO, m)).join(', ')})`);
  }
}
