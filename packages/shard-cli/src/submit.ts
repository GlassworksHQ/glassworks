// SPDX-License-Identifier: MIT
// A shard's marketplace entry, from its package, its listing.json and its GitHub release (docs/shards/marketplace.md).
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { basename, join } from 'node:path';
import { facts } from './package.ts';
import { newestPackage, stop } from './panel.ts';

const MARKETPLACE = 'GlassworksHQ/glassworks';
export const CATEGORIES = ['screensaver', 'doorbell', 'notifications', 'audio', 'camera', 'controls', 'information', 'other'] as const;

/** What a shard may be useless without. */
const HARDWARE = ['microphone', 'speaker', 'camera'];

/** What `checkShard` wrote about the package (`build/reports/shard/check/check.json`). */
export interface Check {
  passed: boolean; id: string; name: string; version: string; publisher: string; key: string; fingerprint: string;
  apiVersion: number; minApp: string; minSdk: number; abis: string[]; uses: string[];
}
/** What the author wrote about it (`src/main/shard/listing.json`). */
export interface Listing { description?: string; category?: string; license?: string; source?: string; requires?: string[]; homepage?: string }

/** The entry, in the catalog's own field order, or an Error a person can act on. */
export function entry(check: Check, listing: Listing, gwp: { url: string; sha256: string; size: number }) {
  const description = listing.description?.trim() ?? '';
  if (!description || description.length > 200 || description.startsWith('One or two sentences')) throw stop('listing.json: describe the shard in 1 to 200 characters.');
  const { category = '', source = '' } = listing;
  if (!(CATEGORIES as readonly string[]).includes(category)) throw stop(`listing.json: category is one of ${CATEGORIES.join(', ')}.`);
  if (!listing.license) throw stop('listing.json: name the license, such as MIT.');
  if (!/^https:\/\/github\.com\/[A-Za-z0-9-]+\/(?!\.\.?$)[\w.-]+$/.test(source) || source.endsWith('.git') || source.startsWith('https://github.com/you/')) {
    throw stop("listing.json: source is the shard's repository on GitHub, like https://github.com/you/doorbell-shard, without .git.");
  }
  const needs: unknown = listing.requires ?? [];
  if (!Array.isArray(needs) || new Set(needs).size !== needs.length || !needs.every((n: unknown) => typeof n === 'string' && HARDWARE.includes(n) && check.uses.includes(n))) {
    throw stop(`listing.json: requires is a list of ${HARDWARE.join(', ')}, each one also in shard { uses }.`);
  }
  if (listing.homepage !== undefined && !/^https:\/\/[^\s"<>]{1,200}$/.test(listing.homepage)) throw stop('listing.json: homepage is an https:// link.');
  return {
    id: check.id, name: check.name, description, category, version: check.version, publisher: check.publisher,
    apiVersion: check.apiVersion, minApp: check.minApp, minSdk: check.minSdk, abis: check.abis, uses: check.uses, requires: listing.requires ?? [],
    key: check.fingerprint, publicKey: check.key, license: listing.license, source, ...(listing.homepage && { homepage: listing.homepage }), gwp,
  };
}

/** What's different in the released package [bytes] from this folder's build, which the entry repeats, or nothing. */
export function difference(check: Check, bytes: Buffer): string | undefined {
  const theirs = facts(bytes);
  const same = (a: unknown, b: unknown) => JSON.stringify(Array.isArray(a) ? [...(a as string[])].sort() : a) === JSON.stringify(Array.isArray(b) ? [...(b as string[])].sort() : b);
  if (theirs.key !== check.key) return "it's signed with another key than this computer's. Submit from where the key is, or put the release's key in ~/.gradle/glassworks";
  const field = (['id', 'name', 'version', 'publisher', 'apiVersion', 'minApp', 'minSdk', 'abis', 'uses'] as const).find((f) => !same(theirs.manifest[f], check[f]));
  return field && `its ${field} is ${JSON.stringify(theirs.manifest[field])}, and this folder's is ${JSON.stringify(check[field])}. Check out the tag you released, or release this as a new version`;
}

const json = <T>(path: string): T => {
  if (!existsSync(path)) throw stop(`There's no ${path}.`);
  try { return JSON.parse(readFileSync(path, 'utf8')) as T; } catch (e) { throw stop(`${path}: ${(e as Error).message}`); }
};
const gh = (...args: string[]) => {
  const r = spawnSync('gh', args, { encoding: 'utf8' });
  if (r.error) throw stop('This needs GitHub’s command line, gh: https://cli.github.com');
  if (r.status) throw stop(`gh ${args[0]} ${args[1]}: ${r.stderr.trim()}`);
  return r.stdout.trim();
};

/** The same, for what may well fail: nothing then. */
const trying = (...args: string[]) => {
  const r = spawnSync('gh', args, { encoding: 'utf8' });
  return r.status === 0 ? r.stdout.trim() : undefined;
};

export async function submit(root: string, dryRun: boolean): Promise<void> {
  const check = json<Check>(join(root, 'build/reports/shard/check/check.json'));
  if (!check.passed) throw stop('The checks found errors. Fix them first: shard check');
  const listing = json<Listing>(join(root, 'src/main/shard/listing.json'));
  const url = `${listing.source}/releases/download/v${check.version}/${check.id}-${check.version}.gwp`;
  let gwp = { url, sha256: '0'.repeat(64), size: 0 };
  // Every problem in listing.json comes before anything goes over the network.
  entry(check, listing, gwp);
  // The bytes people download, not this folder's: a build of your own is signed by the same key and still isn't them.
  const res = await fetch(url).catch(() => undefined);
  if (res?.ok) {
    const bytes = Buffer.from(await res.arrayBuffer());
    const other = difference(check, bytes);
    if (other) throw stop(`${basename(url)} on GitHub isn't this shard as it is here: ${other}.`);
    gwp = { url, sha256: createHash('sha256').update(bytes).digest('hex'), size: bytes.length };
  } else if (dryRun) {
    const bytes = readFileSync(newestPackage(root));
    gwp = { url, sha256: createHash('sha256').update(bytes).digest('hex'), size: bytes.length };
    console.log(`Not released yet: ${basename(url)} isn't on GitHub. This entry has your local build's hash.\n`);
  } else {
    throw stop(`${url} isn't there. Release v${check.version} first: push the tag v${check.version}.`);
  }
  const text = `${JSON.stringify(entry(check, listing, gwp), null, 2)}\n`;
  const out = join(root, 'build/marketplace', `${check.id}.json`);
  mkdirSync(join(root, 'build/marketplace'), { recursive: true });
  writeFileSync(out, text);
  console.log(`${text}\nIn ${out}`);
  if (dryRun) return;

  // A pull request from your own fork that adds or changes this one file.
  const me = gh('api', 'user', '--jq', '.login');
  gh('repo', 'fork', MARKETPLACE, '--clone=false', '--default-branch-only');
  const fork = `${me}/${MARKETPLACE.split('/')[1]}`;
  // GitHub makes a new fork in the background.
  for (let n = 0; trying('api', `repos/${fork}`, '--jq', '.parent.full_name') !== MARKETPLACE; n++) {
    if (n === 30) throw stop(`${fork} isn't a fork of ${MARKETPLACE}, or GitHub is still making it. Look, and run this again.`);
    await new Promise((done) => setTimeout(done, 1000));
  }
  const branch = `shard-${check.id}-${check.version}`;
  const base = gh('api', `repos/${MARKETPLACE}/git/ref/heads/main`, '--jq', '.object.sha');
  // Brings the fork that commit. A main of your own that went another way stays as it is.
  trying('repo', 'sync', fork, '--branch', 'main');
  // There already when this ran before for the same version: the pull request then gets the new entry.
  if (trying('api', `repos/${fork}/git/ref/heads/${branch}`, '--jq', '.ref') === undefined) gh('api', `repos/${fork}/git/refs`, '-f', `ref=refs/heads/${branch}`, '-f', `sha=${base}`);
  const path = `marketplace/shards/${check.id}.json`;
  const there = trying('api', `repos/${fork}/contents/${path}?ref=${branch}`, '--jq', '.sha');
  const title = `Shard: ${check.name} ${check.version}`;
  gh('api', '-X', 'PUT', `repos/${fork}/contents/${path}`, '-f', `message=${title}`, '-f', `content=${Buffer.from(text).toString('base64')}`, '-f', `branch=${branch}`,
    ...(there ? ['-f', `sha=${there}`] : []));
  const open = gh('pr', 'list', '--repo', MARKETPLACE, '--state', 'open', '--head', branch, '--json', 'url,headRepositoryOwner', '--jq', `.[] | select(.headRepositoryOwner.login == "${me}") | .url`);
  if (open) { console.log(`Updated ${open}`); return; }
  console.log(gh('pr', 'create', '--repo', MARKETPLACE, '--head', `${me}:${branch}`, '--title', title, '--body', `${listing.description}\n\nSource: ${listing.source}\n\nChangelog: none`));
}
