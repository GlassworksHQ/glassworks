// The test string files locale-data.mjs writes (engines/engine-vitro/src/test/resources/…/locale/strings-<lang>.json):
// HA's words for every frontend key Vitro's code names, from the pinned frontend. Pure but for reading the frontend's
// translation files and the Kotlin sources it is given, so `--check` (CI's scripts job) makes the same bytes the
// generator writes, without a browser (#1966).
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { isAbsolute, join, relative, resolve } from 'node:path';
import { BUILT_KEYS, frontendKeys } from './localekeys.mjs';

/**
 * [name] inside [dir], or a throw: a file this tool reads or writes never leaves the directory it belongs to. The
 * names come from its own lists (a test language, a locale tag, an entry of [dir] itself), never from input.
 */
export function within(dir, name) {
  const path = resolve(dir, name);
  const rel = relative(resolve(dir), path);
  if (!rel || rel.startsWith('..') || isAbsolute(rel)) throw new Error(`${name}: not inside ${dir}`);
  return path;
}

/** The languages the tests and the parity corpus read in. */
export const TEST_LANGUAGES = ['en', 'de', 'fr', 'ru', 'he'];

// Match HaFrontend's merge order. A later fragment can override an earlier translation.
export const FRAGMENTS = ['lovelace', 'config', 'history', 'logbook', 'energy', 'home'];

/** The frontend's translation files in [dir], by language: `<lang>-<32 hex>.json`. */
export function translationFiles(dir) {
  const out = {};
  for (const f of readdirSync(dir)) {
    const m = f.match(/^(.+)-[0-9a-f]{32}\.json$/);
    if (m) out[m[1]] = join(dir, f);
  }
  return out;
}

export function flatten(tree, prefix = '', out = {}) {
  for (const [k, v] of Object.entries(tree)) {
    if (v && typeof v === 'object') flatten(v, `${prefix}${k}.`, out);
    else out[`${prefix}${k}`] = v;
  }
  return out;
}

/** Every `.kt` file under [dir]. */
export function kotlinFiles(dir, out = []) {
  for (const f of readdirSync(dir).sort()) {
    const p = within(dir, f);
    if (statSync(p).isDirectory()) kotlinFiles(p, out);
    else if (f.endsWith('.kt')) out.push(p);
  }
  return out;
}

/**
 * Every key Vitro's code asks HaText for: each string literal shaped like a frontend key in [sources] (path to text),
 * and each key the code builds at run time ([built], BUILT_KEYS). [stale] lists the built keys whose source no longer
 * holds every literal that builds them (its template and its own branch): the list must follow the code, key by key.
 */
export function usedKeys(sources, built = BUILT_KEYS) {
  const keys = new Set();
  for (const text of Object.values(sources)) for (const k of frontendKeys(text)) keys.add(k);
  const stale = [];
  for (const { key, source, literals } of built) {
    keys.add(key);
    const file = Object.keys(sources).find((p) => p.replaceAll('\\', '/').endsWith(`/${source}`));
    const lacking = file ? literals.filter((l) => !sources[file].includes(l)) : literals;
    if (lacking.length) stale.push(`${key} (${file ? `${source} holds no ${lacking.join(', no ')}` : `no ${source}`})`);
  }
  return { keys: [...keys].sort(), stale };
}

/**
 * [missing], the keys the pinned frontend doesn't have, against [newer], the English of keys a later release brought, by
 * release (newer-en.json): [missing] left over, and [stale], the entries there the pinned frontend has by now or nothing uses.
 */
export function newerKeys(newer, keys, missing) {
  const listed = Object.values(newer).flatMap((words) => Object.keys(words));
  return { missing: missing.filter((k) => !listed.includes(k)), stale: listed.filter((k) => !missing.includes(k) || !keys.includes(k)) };
}

/**
 * The test string files for [keys] from the frontend at [frontend]: `{ files: { 'strings-en.json': text, … },
 * missing }`, [missing] the keys HA's English doesn't have. Each language's core translations first, then its
 * fragments in HaFrontend's order. Unrelated panel files must not fill gaps in the runtime table.
 */
export function testStrings(frontend, keys) {
  const dir = join(frontend, 'static/translations');
  const core = translationFiles(dir);
  const available = new Set(readdirSync(dir, { withFileTypes: true }).filter((d) => d.isDirectory()).map((d) => d.name));
  const fragments = FRAGMENTS.filter((name) => available.has(name));
  const missing = new Set(keys);
  const files = {};
  for (const lang of TEST_LANGUAGES) {
    const flat = flatten(JSON.parse(readFileSync(core[lang], 'utf8')));
    for (const frag of fragments) {
      const file = translationFiles(join(dir, frag))[lang];
      if (file) Object.assign(flat, flatten(JSON.parse(readFileSync(file, 'utf8'))));
    }
    const strings = {};
    for (const k of keys) if (typeof flat[k] === 'string') { strings[k] = flat[k]; if (lang === 'en') missing.delete(k); }
    files[`strings-${lang}.json`] = JSON.stringify(strings, Object.keys(strings).sort(), 1) + '\n';
  }
  return { files, missing: [...missing] };
}
