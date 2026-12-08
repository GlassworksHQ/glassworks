import { realpathSync } from 'node:fs';
import { dirname, resolve, sep } from 'node:path';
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

// The corpus a capture writes to (--root), and whether it may: the committed corpus (engines/engine-vitro/src/test/parity,
// in any checkout of the repo, however a path names it) takes data only from the fake HA, so no real home's entity ids,
// values or answers ever reach a committed reference. A local corpus (--root elsewhere) takes a real HA.

/** Where the committed corpus is in a checkout. */
export const COMMITTED_CORPUS = ['engines', 'engine-vitro', 'src', 'test', 'parity'];

/** [dir]'s real path: through symlinks, and through its nearest existing parent when it isn't made yet. */
function real(dir) {
  const abs = resolve(dir);
  try {
    return realpathSync(abs);
  } catch {
    const parent = dirname(abs);
    return parent === abs ? abs : resolve(real(parent), abs.slice(parent.length + 1));
  }
}

/** Whether [dir] is a committed corpus: a checkout's engines/engine-vitro/src/test/parity, by its real path. */
export function isCommittedCorpus(dir) {
  const parts = real(dir).split(sep).filter(Boolean);
  const tail = parts.slice(-COMMITTED_CORPUS.length);
  return tail.length === COMMITTED_CORPUS.length && tail.every((p, i) => p === COMMITTED_CORPUS[i]);
}

/**
 * Throws unless [root] may take what this run captured: anything for a local corpus, only the fake HA's ([fake]) for a
 * committed one.
 */
export function checkCorpusWrite(root, { fake }) {
  if (isCommittedCorpus(root) && !fake) {
    throw new Error(`refusing to write ${root}: it's a committed corpus, which takes references only from the fake HA ` +
      `(its synthetic fixtures). A real Home Assistant's capture goes into a local corpus (--root elsewhere).`);
  }
}
