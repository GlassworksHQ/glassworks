import { existsSync, realpathSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
// capture.mjs's command line: the command, then only known options, each with its operand.
//
// Touches: the file system's real paths, read for the corpus checks (isCommittedCorpus). Writes nothing.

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

/** Whether [path] is in a committed corpus: it or a directory above it, as named or as resolved, holds one. */
export function isCommittedCorpus(path) {
  for (const base of new Set([resolve(path), realOf(path)])) {
    for (const p of ancestors(base)) if (holdsCommitted(p)) return true;
  }
  return false;
}

/** Throws unless [destination] may take what this run captured: anything outside a committed corpus, only the fake HA's ([fake]) in one. */
export function checkCorpusWrite(destination, { fake }) {
  if (!fake && isCommittedCorpus(destination)) {
    throw new Error(`refusing to write ${destination}: it leads into a committed corpus, which takes references only from ` +
      `the fake HA (its synthetic fixtures). A real Home Assistant's capture goes into a local corpus (--root elsewhere), ` +
      `with nothing in it leading into the committed one.`);
  }
}
