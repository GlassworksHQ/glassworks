import { createHash } from 'node:crypto';
import { existsSync, lstatSync, mkdirSync, readdirSync, readFileSync, readlinkSync, realpathSync, statSync, writeFileSync } from 'node:fs';
import { dirname, join, relative, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';
import { assetDestination } from './assets.mjs';
// capture.mjs's command line: the command, then only known options, each with its operand.
//
// Touches: reads the file system for the corpus checks (isCommittedCorpus); writes only through writeCorpusFile(s).

/** The options capture.mjs takes. Every one needs a value. */
export const OPTIONS = { root: 'dir', frames: 'id,id', cases: 'id,id', templates: 'file', ha: 'release', 'capture-env': '2|3|4|5' };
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
  if ('capture-env' in o && cmd !== 'capture') throw new Error('--capture-env requires the capture command');
  if ('capture-env' in o && !['2', '3', '4', '5'].includes(o['capture-env'])) throw new Error('--capture-env needs 2, 3, 4 or 5');
  if (o['capture-env'] && o['capture-env'] !== '2' && !o.cases) throw new Error(`--capture-env ${o['capture-env']} needs --cases to opt in`);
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

/** This checkout's tools/vitro-parity/ directory and committed corpus. */
const TOOLS_DIR = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const OWN_CORPUS = resolve(TOOLS_DIR, '..', '..', 'engines', 'engine-vitro', 'src', 'test', 'parity');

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

const PNG_SIG = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
const SHA256_RE = /^[0-9a-f]{64}$/;

/** Lowercase hex SHA-256 of [buf]. */
export function sha256Hex(buf) {
  return createHash('sha256').update(buf).digest('hex');
}

/** The `source` value capture.mjs stamps into a reference JSON: `"fakeha"` for fake HA, `"real-ha"` for a real HA. */
export function refSource(fake) {
  return fake ? REF_SOURCE_FAKEHA : REF_SOURCE_REAL_HA;
}

/** Builds the `refs/shared.json` payload with provenance stamped (#1725, #1770). */
/**
 * The capture environment's revision, stamped on every reference (`captureEnv`) (#1869).
 * 1 (or none): taken before the capture checked its browser, so a Linux host may have drawn HA's page with classic
 * scrollbar gutters and without a CJK font. 2: lib/browser.mjs's launchForCapture and checkCaptureEnv, overlay
 * scrollbars and a CJK font, as a panel draws. 3: the same checks plus Android Roboto leading on normal lines.
 * 4: keep revision 3's leading and aliases, and use fractional text advances (#2640).
 * 5: revision 4 with Android's Noto Sans Hebrew (#3086) and Noto Sans Thai (#3144) selected by weight.
 * Thai coverage starts at 5. No earlier reference uses Thai.
 */
export const CAPTURE_ENV = 5;
export const DEFAULT_CAPTURE_ENV = CAPTURE_ENV;

/** The capture environment's revision a reference or refs/shared.json records: 1 if it records none. */
export function refCaptureEnv(json) {
  return json?.captureEnv ?? 1;
}

/**
 * The line a partial refresh prints when committed references are still an older capture environment's, given each
 * committed reference's revision ([revisions]); null when none is. Each case's reference stands alone, so the
 * refresh goes ahead (#1870's review).
 */
export function captureEnvNote(revisions, current = DEFAULT_CAPTURE_ENV) {
  const older = revisions.filter((r) => r < current).length;
  if (!older) return null;
  return `${older} committed reference${older === 1 ? ' is' : 's are'} still capture environment revision `
    + `${current - 1} or older. Use --cases and --capture-env to migrate existing cases.`;
}

/**
 * Cases sharing a browser context must use the same font metrics. Preserve the existing revision even on a
 * full refresh. A new frame follows its siblings. Pre-check captures (1) can only be refreshed with the checks
 * introduced in 2. Changing an existing case requires both --cases and --capture-env.
 */
export function captureGroups({ cases, allFrames, revisionOf, args }) {
  const groups = new Map();
  const requested = Number(args['capture-env'] ?? DEFAULT_CAPTURE_ENV);
  for (const c of cases) {
    let revision = requested;
    if (!(args.cases && args['capture-env'])) {
      const recorded = new Set((c.frames ?? allFrames).map((frame) => revisionOf(c.id, frame))
        .filter((rev) => rev !== null).map((rev) => rev === 1 ? 2 : rev));
      if (recorded.size > 1) throw new Error(`${c.id} has mixed revisions: select --cases ${c.id} and --capture-env`);
      if (recorded.size) [revision] = recorded;
      if (![2, 3, 4, 5].includes(revision)) throw new Error(`${c.id}: unsupported capture environment ${revision}`);
    }
    if (!groups.has(revision)) groups.set(revision, []);
    groups.get(revision).push(c);
  }
  // Launch the newest revision first. Its Hebrew and Thai font checks must pass before an older group writes files.
  return new Map([...groups].sort(([a], [b]) => b - a));
}

/**
 * Why a refresh by frame must not run, or null: it would leave one of [cases] ({id, frames?}) with a reference of
 * another revision than [current] on a frame outside [selected], beside the ones it writes. [revisionOf](id, frame)
 * is that reference's revision, or null for none. Cases with no frames list are on [allFrames].
 */
export function frameMixRefusal({ cases, selected, allFrames, revisionOf, current = DEFAULT_CAPTURE_ENV }) {
  const left = [];
  for (const c of cases) {
    const on = c.frames ?? allFrames;
    if (!on.some((f) => selected.has(f))) continue;
    for (const f of on) {
      if (selected.has(f)) continue;
      const rev = revisionOf(c.id, f);
      if (rev !== null && rev !== current) left.push(`${c.id} on ${f} (revision ${rev})`);
    }
  }
  if (!left.length) return null;
  const shown = left.slice(0, 5).join(', ') + (left.length > 5 ? `, and ${left.length - 5} more` : '');
  return `--frames would leave ${shown} at another capture environment revision than this capture's ${current}, `
    + 'so one case would differ by frame: re-capture those cases on every frame, without --frames';
}

/**
 * Whether a capture writes refs/shared.json: the default release's full refresh, or the first capture into a corpus
 * without one. The shared HA inputs are independent of the browser environment used for each case.
 */
export function writesShared({ ownShared, partial, committedExists }) {
  return ownShared && (!partial || !committedExists);
}

/**
 * Whether HA's shared inputs in the committed refs/shared.json ([committedText]) differ from [shared] (buildSharedRef):
 * version, config and themes. The capture environment's revision is not one of them.
 */
export function sharedInputsDiffer(committedText, shared) {
  const strip = ({ captureEnv, ...rest }) => rest;
  return JSON.stringify(strip(JSON.parse(committedText))) !== JSON.stringify(strip(shared));
}

export function buildSharedRef({ fake, haVersion, haConfig, themes }) {
  return {
    _comment: 'What every reference shares: HA version, the config fields Vitro reads, and the themes (scrubbed). Written by tools/vitro-parity/capture.mjs.',
    source: refSource(fake),
    haVersion,
    haConfig,
    themes,
  };
}

/** Carry the digest returned by the fake that prepared the frontend, never a fixture-supplied digest. */
export function oracleStamp(oraclePatch, oraclePatchSha256) {
  if (oraclePatch === undefined) return {};
  if (!SHA256_RE.test(oraclePatchSha256)) throw new Error(`Missing frontend patch digest for ${oraclePatch}`);
  return { oraclePatch, oraclePatchSha256 };
}

/**
 * The revision of the text records a capture writes (#2589): 2 adds each wrapped text's line starts (`breaks`) and HA's
 * line height for it (`lh`, CSS px); 3 (#2987) adds, on a wrapped text an ancestor cuts vertically, how many of its
 * lines show (`shown`, from its first to the last that shows), so a text without it shows its last line; 4 (#2997)
 * adds, where a line clamp's ellipsis cuts the last of them, where (`cut`), so a text with the count and no cut has no
 * ellipsis; 5 (#3013) adds `cut` on a one-line text an ellipsis cuts across (a tile's nowrap `.primary`), so a one-line
 * text HA cuts with no cut has no ellipsis.
 */
export const TEXT_REV = 5;

/** Builds a case reference JSON payload with `source`, `pngSha256` and `captureEnv` stamped (#1725, #1770, #1869). */
export function buildCaseRef({ fake, png, fields, captureEnv = DEFAULT_CAPTURE_ENV, oraclePatch, oraclePatchSha256 }) {
  if (oraclePatch !== undefined && !fake) throw new Error('Frontend patches require the fake HA');
  const { case: caseId, frame, ...rest } = fields;
  // The environment and the text revision are this capture's: a field carrying either (an old reference's, carried
  // through) would write over them and stamp the reference as what it isn't.
  for (const stamp of ['captureEnv', 'textRev']) {
    if (Object.hasOwn(rest, stamp)) throw new Error(`${stamp} is the capture's own, not a field of the case reference`);
  }
  return {
    ...(caseId !== undefined ? { case: caseId } : {}),
    ...(frame !== undefined ? { frame } : {}),
    source: refSource(fake),
    pngSha256: sha256Hex(png),
    ...oracleStamp(oraclePatch, oraclePatchSha256),
    captureEnv,
    // #2589: the text records' revision. At 2 every text that wraps records where each later line starts (`breaks`)
    // and its line height (`lh`); a reference without it (revision 1) has neither, only its texts' heights. At 3
    // (#2987) one an ancestor cuts vertically records how many of its lines show (`shown`), and at 4 (#2997) where a line
    // clamp's ellipsis cuts the last of them (`cut`).
    textRev: TEXT_REV,
    ...rest,
  };
}

/**
 * The Home Assistant core versions pinned in `tools/vitro-parity/frontend_pin.py`'s `RELEASES` map
 * (the 3rd tuple element of each release, e.g. `"2026.12.0b2"`, `"2026.11.3"`).
 */
export function pinnedHaVersions(pinFile = join(TOOLS_DIR, 'frontend_pin.py')) {
  const text = readFileSync(pinFile, 'utf8');
  const block = /RELEASES\s*=\s*\{([\s\S]*?)\n\}/.exec(text);
  if (!block) throw new Error(`${pinFile}: RELEASES map not found`);
  const body = block[1].replace(/#[^\n]*/g, '');
  const versions = new Set();
  for (const m of body.matchAll(/"[^"]+"\s*:\s*\(\s*"[^"]+"\s*,\s*"[0-9a-f]{64}"\s*,\s*"([^"]+)"\s*\)/g)) {
    versions.add(m[1]);
  }
  if (!versions.size) throw new Error(`${pinFile}: no pinned HA versions parsed from RELEASES`);
  return versions;
}

/** Converts a wall-clock ISO timestamp (`YYYY-MM-DDTHH:MM:SS`) in an IANA [timeZone] to epoch ms, as `fakehome.py` does. */
function wallTimeToEpochMs(iso, timeZone) {
  const m = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})$/.exec(iso);
  if (!m) throw new Error(`unexpected home.json now: ${JSON.stringify(iso)}`);
  const [, y, mo, d, h, mi, s] = m.map(Number);
  const target = Date.UTC(y, mo - 1, d, h, mi, s);
  const fmt = new Intl.DateTimeFormat('en-US', {
    timeZone, year: 'numeric', month: '2-digit', day: '2-digit',
    hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23',
  });
  const renderedUtc = (ms) => {
    const parts = Object.fromEntries(
      fmt.formatToParts(new Date(ms))
        .filter((p) => p.type !== 'literal')
        .map((p) => [p.type, Number(p.value)]),
    );
    return Date.UTC(parts.year, parts.month - 1, parts.day, parts.hour, parts.minute, parts.second);
  };
  // Two passes converge across DST transitions where the UTC guess sits on the other side of a clock shift.
  const first = target + (target - renderedUtc(target));
  return first + (target - renderedUtc(first));
}

/**
 * The fixed epoch ms pinned in [corpusDir]'s `home.json` (falling back to the repo's committed `home.json` when a
 * synthetic copy omits it), matching `fakehome.py`'s `set_home`.
 */
export function pinnedFakeNow(corpusDir = OWN_CORPUS) {
  const candidate = join(corpusDir, 'home.json');
  const file = existsSync(candidate) ? candidate : join(OWN_CORPUS, 'home.json');
  const home = JSON.parse(readFileSync(file, 'utf8'));
  if (typeof home.now === 'number') return home.now > 1e11 ? Math.round(home.now) : Math.round(home.now * 1000);
  const tz = home.config?.time_zone || 'UTC';
  return wallTimeToEpochMs(home.now, tz);
}

/**
 * Checks every reference JSON, reference PNG, and captured asset in a committed corpus (`isCommittedCorpus`):
 * - `refs/shared.json` must have `"source": "fakeha"` and a pinned `haVersion` (`frontend_pin.py`);
 * - every case `refs/<frame>/<case>.json` must have `"source": "fakeha"`, `now === pinnedFakeNow(corpusDir)`, a
 *   pinned `haVersion`, and a `pngSha256` matching its sibling `<case>.png` (which must exist and be a valid PNG);
 * - no orphan PNGs or unexpected non-JSON/PNG files may sit under `refs/`;
 * - every file under `assets/` must be a valid HA `/static/...` asset staying inside `assets/static/`.
 * Non-committed local corpora return `[]` unless `force` is true.
 */
export function checkRefProvenance(corpusDir, { own, force = false } = {}) {
  if (!force && !isCommittedCorpus(corpusDir, { own })) return [];
  const refsDir = join(corpusDir, 'refs');
  const assetsDir = join(corpusDir, 'assets');
  const versions = pinnedHaVersions();
  const expectedNow = pinnedFakeNow(corpusDir);
  const problems = [];

  if (existsSync(refsDir)) {
    const seenDirs = new Set();
    const jsonFiles = new Map();
    const pngFiles = new Map();

    const walkRefs = (dir) => {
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
        let isDir = e.isDirectory();
        let isFile = e.isFile();
        if (e.isSymbolicLink()) {
          let st;
          try { st = statSync(full); } catch (err) {
            problems.push(`${rel}: unreadable symlink (${err.message})`);
            continue;
          }
          isDir = st.isDirectory();
          isFile = st.isFile();
        }
        if (isDir) {
          walkRefs(full);
        } else if (isFile) {
          if (e.name.endsWith('.json')) jsonFiles.set(rel, full);
          else if (e.name.endsWith('.png')) pngFiles.set(rel, full);
          else problems.push(`${rel}: unexpected file in refs/`);
        }
      }
    };

    walkRefs(refsDir);

    for (const [rel, full] of jsonFiles) {
      let data;
      try {
        data = JSON.parse(readFileSync(full, 'utf8'));
      } catch (e) {
        problems.push(`${rel}: unreadable JSON (${e.message})`);
        continue;
      }
      if (!data || typeof data !== 'object' || Array.isArray(data)) {
        problems.push(`${rel}: expected a JSON object with "source": "${REF_SOURCE_FAKEHA}"`);
        continue;
      }
      if (data.source === undefined) {
        problems.push(`${rel}: missing "source" (expected "${REF_SOURCE_FAKEHA}")`);
      } else if (data.source !== REF_SOURCE_FAKEHA) {
        problems.push(`${rel}: source is ${JSON.stringify(data.source)}, expected "${REF_SOURCE_FAKEHA}"`);
      }
      if (typeof data.haVersion !== 'string' || !versions.has(data.haVersion)) {
        problems.push(`${rel}: haVersion is ${JSON.stringify(data.haVersion)}, expected one of ${[...versions].join(', ')}`);
      }
      if (rel === 'shared.json') continue;

      if (data.now !== expectedNow) {
        problems.push(`${rel}: now is ${JSON.stringify(data.now)}, expected pinned ${expectedNow}`);
      }
      const pngRel = rel.slice(0, -5) + '.png';
      const pngFull = pngFiles.get(pngRel);
      if (!pngFull) {
        problems.push(`${rel}: missing sibling PNG ${pngRel}`);
        continue;
      }
      if (typeof data.pngSha256 !== 'string' || !SHA256_RE.test(data.pngSha256)) {
        problems.push(`${rel}: missing or invalid "pngSha256"`);
        continue;
      }
      let pngBuf;
      try {
        pngBuf = readFileSync(pngFull);
      } catch (e) {
        problems.push(`${pngRel}: unreadable PNG (${e.message})`);
        continue;
      }
      if (pngBuf.length < PNG_SIG.length || !pngBuf.subarray(0, PNG_SIG.length).equals(PNG_SIG)) {
        problems.push(`${pngRel}: invalid PNG header`);
        continue;
      }
      const actual = sha256Hex(pngBuf);
      if (actual !== data.pngSha256) {
        problems.push(`${pngRel}: SHA-256 mismatch (${actual} !== ${data.pngSha256})`);
      }
    }

    for (const pngRel of pngFiles.keys()) {
      const jsonRel = pngRel.slice(0, -4) + '.json';
      if (pngRel === 'shared.png') {
        problems.push(`${pngRel}: unexpected PNG in refs/ (shared.json has no sibling PNG)`);
      } else if (!jsonFiles.has(jsonRel)) {
        problems.push(`${pngRel}: orphan PNG without matching JSON ${jsonRel}`);
      }
    }
  }

  if (existsSync(assetsDir)) {
    const seenAssetDirs = new Set();
    const realStaticRoot = existsSync(join(assetsDir, 'static')) ? realpathSync.native(join(assetsDir, 'static')) : null;
    const walkAssets = (dir) => {
      const id = identity(dir);
      if (id) {
        if (seenAssetDirs.has(id)) return;
        seenAssetDirs.add(id);
      }
      let entries = [];
      try { entries = readdirSync(dir, { withFileTypes: true }); } catch { return; }
      for (const e of entries) {
        const full = join(dir, e.name);
        const rel = relative(assetsDir, full).split(/[\\/]+/).join('/');
        let isDir = e.isDirectory();
        let isFile = e.isFile();
        if (e.isSymbolicLink()) {
          let st;
          try { st = statSync(full); } catch (err) {
            problems.push(`assets/${rel}: unreadable symlink (${err.message})`);
            continue;
          }
          isDir = st.isDirectory();
          isFile = st.isFile();
        }
        if (isDir) {
          walkAssets(full);
        } else if (isFile) {
          try {
            assetDestination(assetsDir, '/' + rel, true);
          } catch (err) {
            problems.push(`assets/${rel}: ${err.message}`);
            continue;
          }
          if (realStaticRoot) {
            const realTarget = realpathSync.native(full);
            if (!realTarget.startsWith(realStaticRoot + sep)) {
              problems.push(`assets/${rel}: resolves outside assets/static/`);
            }
          }
        }
      }
    };
    walkAssets(assetsDir);
  }

  return problems.sort();
}
