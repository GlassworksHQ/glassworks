import { existsSync, lstatSync, mkdirSync, readdirSync, readFileSync, readlinkSync, realpathSync, statSync, writeFileSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
// capture.mjs's command line: the command, then only known options, each with its operand.
//
// Touches: reads the file system for the corpus checks (isCommittedCorpus); writes only through writeCorpusFile(s).

/** The options capture.mjs takes. Every one needs a value. */
export const OPTIONS = { root: 'dir', frames: 'id,id', cases: 'id,id', templates: 'file', ha: 'release' };
/** Its switches, which take none: where the capture's Home Assistant comes from (see capture.mjs). */
export const FLAGS = { fakeha: 'the fake HA, from each case\'s fixture', 'real-ha': 'the HA in ha.json (a local corpus only)' };

/**
 * Parses `<cmd> [--name value ...]`. Throws on an unknown option, an option given twice, a missing operand (the
 * next word is absent or another option) and a stray word, so a typo never quietly widens or empties a run.
 */
export function parseArgs(argv) {
  const [cmd, ...rest] = argv;
  if (!cmd || cmd.startsWith('--')) throw new Error('missing the command (prepare or capture)');
  const o = { cmd };
  for (let i = 0; i < rest.length; i++) {
    const word = rest[i];
    if (!word.startsWith('--')) throw new Error(`unexpected argument ${word}`);
    const name = word.slice(2);
    if (name in FLAGS) {
      if (name in o) throw new Error(`${word} given twice`);
      o[name] = true;
      continue;
    }
    if (!(name in OPTIONS)) throw new Error(`unknown option ${word} (known: ${[...Object.keys(OPTIONS), ...Object.keys(FLAGS)].map((k) => '--' + k).join(', ')})`);
    if (name in o) throw new Error(`${word} given twice`);
    const value = rest[i + 1];
    if (value === undefined || value.startsWith('--') || value === '') throw new Error(`${word} needs a value (<${OPTIONS[name]}>)`);
    o[name] = value;
    i++;
  }
  if (o.fakeha && o['real-ha']) throw new Error('--fakeha and --real-ha: one or the other');
  return o;
}

/**
 * The ids in [requested] (a comma list, or undefined for all) picked from [ids]. Throws when a requested id is
 * not among them: an unknown frame or case would otherwise select nothing and the run would pass.
 */
export function pick(requested, ids, what, { glob = false } = {}) {
  if (requested === undefined) return new Set(ids);
  const want = requested.split(',').map((s) => s.trim()).filter(Boolean);
  // With `glob` (cases only, as Gradle's -PvitroParityCases), a `*` in an entry is a glob (`s-tile-*`): a subset of a
  // generated sweep without listing it. Frames are exact ids, as Gradle takes them.
  const matches = (w) => (glob && w.includes('*') ? ids.filter((id) => globRegex(w).test(id)) : ids.includes(w) ? [w] : []);
  const unknown = want.filter((w) => !matches(w).length);
  if (!want.length || unknown.length) throw new Error(`no ${what} ${unknown.join(', ') || '(empty list)'}; known: ${ids.join(', ')}`);
  return new Set(want.flatMap(matches));
}

/** A `*` glob as an anchored regex: `*` is any run of characters, everything else is literal. */
export function globRegex(glob) {
  return new RegExp(`^${glob.split('*').map((p) => p.replace(/[.+?^${}()|[\]\\]/g, '\\$&')).join('.*')}$`);
}

// The corpus a capture writes to, and whether it may: the committed corpus takes data only from the fake HA, so no real
// home's entity ids, values or answers ever reach a committed reference. It's known by what it holds (its frames.json,
// the panels every capture draws for, which no local corpus has, beside its corpus/), never by how a path spells it: in
// any checkout, through symlinks, bind mounts, another case or a short name, and for anything under it. A local corpus
// (--root elsewhere) takes a real HA, unless where it writes leads into the committed one.

/** What only the committed corpus has. */
export const COMMITTED_MARKER = 'frames.json';

/** [path] and each directory above it, up to the file system's root. */
function* ancestors(path) {
  let p = resolve(path);
  for (;;) {
    yield p;
    const up = dirname(p);
    if (up === p) return;
    p = up;
  }
}

/** [path] resolved (`realpath.native`), through its nearest existing directory when it isn't made yet. */
function realOf(path) {
  const abs = resolve(path);
  for (const p of ancestors(abs)) {
    try {
      return join(realpathSync.native(p), relative(p, abs));
    } catch {
      // Not made yet: the directory above it.
    }
  }
  return abs;
}

/** Whether [dir] holds the committed corpus. */
const holdsCommitted = (dir) => existsSync(join(dir, COMMITTED_MARKER)) && existsSync(join(dir, 'corpus'));

/** This checkout's committed corpus. */
const OWN_CORPUS = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..', 'engines', 'engine-vitro', 'src', 'test', 'parity');

/** Where the committed corpus is in a checkout: a second sign, for a sparse or partial checkout without its marker. */
const COMMITTED_PATH = ['engines', 'engine-vitro', 'src', 'test', 'parity'];
const CASELESS = process.platform === 'darwin' || process.platform === 'win32';

/** Whether [dir] is a checkout's committed corpus by its path (caseless where the file system is). */
function namedCommitted(dir) {
  const parts = dir.split(/[\\/]+/).filter(Boolean).map((p) => (CASELESS ? p.toLowerCase() : p));
  const tail = parts.slice(-COMMITTED_PATH.length);
  return tail.length === COMMITTED_PATH.length && tail.every((p, i) => p === COMMITTED_PATH[i]);
}

/** [path]'s device and inode, or null when it isn't there. */
function identity(path) {
  try {
    const s = statSync(path);
    return `${s.dev}:${s.ino}`;
  } catch {
    return null;
  }
}

/**
 * Whether [path] is in a committed corpus: it or a directory above it, as named or as resolved, holds one (its marker),
 * is named as one, or is [own]'s parity/, refs/ or assets/ by device and inode (a bind mount of one).
 */
/** [own]'s identities, by its directories' list: computed once a process. */
const identityCache = new Map();

/**
 * The device and inode of every directory in [own] (this checkout's committed corpus), without following symlinks: a
 * bind mount of any of them elsewhere is one of them. Computed once a process for each [own].
 */
export function ownIdentities(own = [OWN_CORPUS]) {
  const key = own.join('\0');
  let ids = identityCache.get(key);
  if (ids) return ids;
  ids = new Set();
  const walk = (dir) => {
    const id = identity(dir);
    if (!id || ids.has(id)) return;
    ids.add(id);
    let entries = [];
    try { entries = readdirSync(dir, { withFileTypes: true }); } catch { return; }
    for (const e of entries) if (e.isDirectory()) walk(join(dir, e.name));
  };
  for (const d of own) walk(d);
  identityCache.set(key, ids);
  return ids;
}

export function isCommittedCorpus(path, { own = [OWN_CORPUS] } = {}) {
  const ids = ownIdentities(own);
  for (const base of new Set([resolve(path), realOf(path)])) {
    for (const p of ancestors(base)) {
      if (holdsCommitted(p) || namedCommitted(p)) return true;
      const id = identity(p);
      if (id && ids.has(id)) return true;
    }
  }
  return false;
}

/**
 * Throws unless [destination] may take what this run captured: anything outside a committed corpus, only the fake HA's
 * ([fake]) in one. A destination that is a symlink (dangling or not) needs its target to pass too, and an existing file
 * with other hard links is never overwritten.
 */
export function checkCorpusWrite(destination, { fake, own } = {}, depth = 0) {
  if (fake) return;
  if (isCommittedCorpus(destination, { own })) {
    throw new Error(`refusing to write ${destination}: it leads into a committed corpus (a directory with frames.json beside ` +
      `corpus/, a checkout's engines/engine-vitro/src/test/parity, or this checkout's by inode), which takes references ` +
      `only from the fake HA (its synthetic fixtures). A real Home Assistant's capture goes into a local corpus (--root ` +
      `elsewhere), with nothing in it leading into the committed one.`);
  }
  let st = null;
  try {
    st = lstatSync(destination);
  } catch {
    return;
  }
  if (st.isSymbolicLink()) {
    if (depth > 40) throw new Error(`refusing to write ${destination}: too many symlinks`);
    // A relative target is the system's: against the link's real directory, which may itself be reached by a symlink.
    return checkCorpusWrite(resolve(realOf(dirname(destination)), readlinkSync(destination)), { fake, own }, depth + 1);
  }
  if (st.isFile() && st.nlink > 1) {
    throw new Error(`refusing to overwrite ${destination}: it has other hard links (${st.nlink}), which may be in a committed corpus`);
  }
}

/**
 * Every entry under [dir] (each file and directory, a symlink as what it leads to) checked as a destination
 * ([checkCorpusWrite]): a local corpus whose output folders already lead into the committed one is refused before
 * anything of a real HA's is read. Symlinked directories are checked, not walked into.
 */
export function checkCorpusTree(dir, opts) {
  if (opts?.fake) return;
  let entries = [];
  try { entries = readdirSync(dir, { withFileTypes: true }); } catch { return; }
  for (const e of entries) {
    const path = join(dir, e.name);
    checkCorpusWrite(path, opts);
    if (e.isDirectory()) checkCorpusTree(path, opts);
  }
}

/** [data] written to [path] once [checkCorpusWrite] lets it, its directory made. */
export function writeCorpusFile(path, data, opts) {
  checkCorpusWrite(path, opts);
  mkdirSync(dirname(path), { recursive: true });
  writeFileSync(path, data);
}

/** Every [path, data] of [entries] written, once all of them pass [checkCorpusWrite]: none if one doesn't. */
export function writeCorpusFiles(entries, opts) {
  const all = [...entries];
  for (const [path] of all) checkCorpusWrite(path, opts);
  for (const [path, data] of all) {
    mkdirSync(dirname(path), { recursive: true });
    writeFileSync(path, data);
  }
}

/** Provenance recorded in every reference JSON (`refs/shared.json`, `refs/<frame>/<case>.json`). */
export const REF_SOURCE_FAKEHA = 'fakeha';
export const REF_SOURCE_REAL_HA = 'real-ha';

/** The `source` value capture.mjs stamps into a reference JSON: `"fakeha"` for fake HA, `"real-ha"` for a real HA. */
export function refSource(fake) {
  return fake ? REF_SOURCE_FAKEHA : REF_SOURCE_REAL_HA;
}

/**
 * Checks every reference JSON (`refs/shared.json` and `refs/<frame>/<case>.json`) in a committed corpus
 * (`isCommittedCorpus`): every file must parse as a JSON object whose `source` is `"fakeha"`, unless its path
 * relative to `refs/` is in `allowUnstamped` and `source` is omitted (a non-`"fakeha"` value like `"real-ha"` is
 * never allowed). Non-committed local corpora return `[]` unless `force` is true.
 */
export function checkRefProvenance(corpusDir, { allowUnstamped = [], own, force = false } = {}) {
  if (!force && !isCommittedCorpus(corpusDir, { own })) return [];
  const refsDir = join(corpusDir, 'refs');
  if (!existsSync(refsDir)) return [];
  const allowed = new Set(allowUnstamped);
  const seenDirs = new Set();
  const problems = [];

  const checkFile = (full, rel) => {
    let data;
    try {
      data = JSON.parse(readFileSync(full, 'utf8'));
    } catch (e) {
      problems.push(`${rel}: unreadable JSON (${e.message})`);
      return;
    }
    if (!data || typeof data !== 'object' || Array.isArray(data)) {
      problems.push(`${rel}: expected a JSON object with "source": "${REF_SOURCE_FAKEHA}"`);
      return;
    }
    if (data.source === REF_SOURCE_FAKEHA) {
      if (allowed.has(rel)) {
        problems.push(`${rel}: stale allowUnstamped entry (already has source "${REF_SOURCE_FAKEHA}")`);
      }
      return;
    }
    if (data.source === undefined) {
      if (!allowed.has(rel)) {
        problems.push(`${rel}: missing "source" (expected "${REF_SOURCE_FAKEHA}")`);
      }
      return;
    }
    problems.push(`${rel}: source is ${JSON.stringify(data.source)}, expected "${REF_SOURCE_FAKEHA}"`);
  };

  const walk = (dir) => {
    const id = identity(dir);
    if (id) {
      if (seenDirs.has(id)) return;
      seenDirs.add(id);
    }
    let entries = [];
    try { entries = readdirSync(dir, { withFileTypes: true }); } catch { return; }
    for (const e of entries) {
      const full = join(dir, e.name);
      const rel = relative(refsDir, full).split(/[\\/]+/).join('/');
      if (e.isDirectory()) {
        walk(full);
      } else if (e.isFile() && e.name.endsWith('.json')) {
        checkFile(full, rel);
      } else if (e.isSymbolicLink()) {
        let st;
        try { st = statSync(full); } catch (err) {
          if (e.name.endsWith('.json')) problems.push(`${rel}: unreadable symlink (${err.message})`);
          continue;
        }
        if (st.isDirectory()) walk(full);
        else if (st.isFile() && e.name.endsWith('.json')) checkFile(full, rel);
      }
    }
  };

  walk(refsDir);
  return problems.sort();
}
