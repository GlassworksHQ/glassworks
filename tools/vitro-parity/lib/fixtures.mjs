// A case's own Lovelace resources (#811): stylesheets and fonts from the corpus's fixtures/ folder, which the capture
// serves to HA's page at FIXTURE_PREFIX on HA's origin and puts in the page as HA's loadCSS does. Nothing is written
// to Home Assistant: the Lovelace resources stay as they are.
//
// Touches: nothing but the fixtures folder, read-only (fixtureFile resolves symbolic links there).
import { readFileSync, realpathSync } from 'node:fs';
import { crc32 } from 'node:zlib';
import { resolve, sep, extname } from 'node:path';

/** The path on HA's origin a case's fixture resources use. HA serves nothing there; the capture answers it. */
export const FIXTURE_PREFIX = '/local/vitro-harness-fixtures/';

/**
 * An iframe straight in a view or in one of its sections needs an origin other than HA's (same-origin frames hand the view back to HA).
 * device.mjs reverses the fake HA port to the same port on the emulator's loopback interface.
 * Only the fake dashboard expands the literal localhost:0 fixture prefix.
 */
export function fixtureFrames(view, port) {
  const origin = 'http://localhost:0';
  let changed = false;
  const bind = (cards) => cards.map((card) => {
    if (card?.type !== 'iframe' || typeof card.url !== 'string' || !card.url.startsWith(origin + FIXTURE_PREFIX)) return card;
    const path = card.url.slice(origin.length);
    if (!staysInFixtures(path)) return card;
    changed = true;
    return { ...card, url: `http://localhost:${port}${path}` };
  });
  const bound = { ...view };
  if (Array.isArray(view.cards)) bound.cards = bind(view.cards);
  if (Array.isArray(view.sections)) {
    bound.sections = view.sections.map((section) => (Array.isArray(section?.cards) ? { ...section, cards: bind(section.cards) } : section));
  }
  return changed ? bound : view;
}

const TYPES = {
  '.css': 'text/css; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.ttf': 'font/ttf',
  '.otf': 'font/otf',
  '.woff': 'font/woff',
  '.woff2': 'font/woff2',
  // A fixture's own pictures (media artwork, a person's photo), made for the corpus: drawn, never captured.
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.svg': 'image/svg+xml',
  '.webp': 'image/webp',
};

/**
 * A case's `resources`, checked: only `type: css` files, and on the device alone `type: module` ones (`.js`: an icon set,
 * #3350), under FIXTURE_PREFIX. Throws otherwise.
 */
export function fixtureResources(c) {
  const list = c.resources ?? [];
  if (!Array.isArray(list)) throw new Error(`${c.id}: resources is a list`);
  return list.map((r) => {
    // Checked as the page will request it too: `${FIXTURE_PREFIX}../x.css` normalizes to a path HA serves.
    const module = r?.type === 'module' && c.frames?.length === 0;
    if ((r?.type !== 'css' && !module) || module !== /\.js$/.test(r.url) || typeof r.url !== 'string' || !r.url.startsWith(FIXTURE_PREFIX) || !staysInFixtures(r.url)) {
      throw new Error(`${c.id}: a resource is a type: css file under ${FIXTURE_PREFIX}, or with "frames": [] a type: module .js file there, not ${JSON.stringify(r)}`);
    }
    return { type: r.type, url: r.url };
  });
}

/** Whether [url] (a path on HA's origin) still names a file under FIXTURE_PREFIX once a URL parser normalizes it. */
function staysInFixtures(url) {
  let parsed;
  try {
    parsed = new URL(url, 'http://homeassistant.local');
  } catch {
    return false;
  }
  if (parsed.origin !== 'http://homeassistant.local' || parsed.search || parsed.hash) return false;
  const path = parsed.pathname;
  // No percent-encoding at all: the Kotlin side reads the path as a file name, as it stands.
  const rest = path.slice(FIXTURE_PREFIX.length);
  return path === url && path.startsWith(FIXTURE_PREFIX) && rest.length > 0 && !path.includes('%') &&
    rest.split('/').every((seg) => seg !== '' && seg !== '.' && seg !== '..');
}

/**
 * The file under [fixturesDir] for a request to [pathname] on HA's origin, with its content type, or null when the
 * path isn't under FIXTURE_PREFIX, leaves the folder, or names a type the fixtures don't serve.
 */
export function fixtureFile(fixturesDir, pathname) {
  if (typeof pathname !== 'string' || !pathname.startsWith(FIXTURE_PREFIX)) return null;
  let rel;
  try {
    rel = decodeURIComponent(pathname.slice(FIXTURE_PREFIX.length));
  } catch {
    return null; // a malformed escape (`%.css`) is no file
  }
  if (!rel || rel.includes('\\') || rel.split('/').some((s) => s === '..' || s === '.' || s === '')) return null;
  const root = resolve(fixturesDir);
  const file = resolve(root, rel);
  if (!file.startsWith(root + sep)) return null;
  const type = TYPES[extname(file).toLowerCase()];
  if (!type) return null;
  // A symbolic link inside fixtures/ must not serve a file from outside it: the real path has to stay inside too.
  let real;
  let realRoot;
  try {
    real = realpathSync(file);
    realRoot = realpathSync(root);
  } catch {
    return null; // no such file (yet): nothing to serve
  }
  return real.startsWith(realRoot + sep) ? { file: real, type } : null;
}

// A fixture picture past Vitro's in-memory image cap (ImageBody.MAX_IMAGE_BYTES, 12 MiB), which HA's img shows as
// any other (#1783): `<name>.oversized.png` is `<name>.png` made 13 MiB by a chunk of zeros decoders skip (`vtPd`, private
// and ancillary), before its IEND. Made on request, so the corpus doesn't carry it; fakehome.py (the fake HA, which the
// device's Vitro reads) and ParityFixtures.kt (the host's) make the same bytes, held to one hash by their tests.
export const OVERSIZED_SUFFIX = '.oversized.png';
export const OVERSIZED_BYTES = 13 << 20;

/** [png] (a PNG ending in its IEND chunk) at [size] bytes: a `vtPd` chunk of zeros before the IEND. */
export function padPng(png, size) {
  const iend = png.length - 12;
  if (png.toString('latin1', iend + 4, iend + 8) !== 'IEND') throw new Error('not a PNG ending in IEND');
  const pad = Buffer.alloc(size - png.length - 12);
  const head = Buffer.alloc(8);
  head.writeUInt32BE(pad.length, 0);
  head.write('vtPd', 4, 'latin1');
  const crc = Buffer.alloc(4);
  crc.writeUInt32BE(crc32(pad, crc32(Buffer.from('vtPd', 'latin1'))) >>> 0, 0);
  return Buffer.concat([png.subarray(0, iend), head, pad, crc, png.subarray(iend)]);
}

/**
 * What the capture's browser gets for a request to [pathname] under FIXTURE_PREFIX: a fixture file ([fixtureFile]), or
 * a `<name>.oversized.png` made from `<name>.png`. `{ body, type }`, or null.
 */
export function fixtureBody(fixturesDir, pathname) {
  const hit = fixtureFile(fixturesDir, pathname);
  if (hit) return { body: readFileSync(hit.file), type: hit.type };
  if (typeof pathname === 'string' && pathname.endsWith(OVERSIZED_SUFFIX)) {
    const base = fixtureFile(fixturesDir, pathname.slice(0, -OVERSIZED_SUFFIX.length) + '.png');
    if (base) return { body: padPng(readFileSync(base.file), OVERSIZED_BYTES), type: 'image/png' };
  }
  return null;
}
