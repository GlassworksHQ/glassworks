// SPDX-License-Identifier: MIT
// A shard's marketplace entry, from its package, its listing.json and its GitHub release (docs/shards/marketplace.md).
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { basename, join } from 'node:path';
import { newestPackage, stop } from './panel.ts';

const MARKETPLACE = 'GlassworksHQ/glassworks';
export const CATEGORIES = ['screensaver', 'doorbell', 'notifications', 'audio', 'camera', 'controls', 'information', 'other'] as const;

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
  if (!(CATEGORIES as readonly string[]).includes(listing.category ?? '')) throw stop(`listing.json: category is one of ${CATEGORIES.join(', ')}.`);
  if (!listing.license) throw stop('listing.json: name the license, such as MIT.');
  if (!/^https:\/\/github\.com\/[\w.-]+\/[\w.-]+$/.test(listing.source ?? '') || listing.source!.startsWith('https://github.com/you/')) {
    throw stop("listing.json: source is the shard's repository on GitHub, like https://github.com/you/doorbell-shard.");
  }
  return {
    id: check.id, name: check.name, description, category: listing.category!, version: check.version, publisher: check.publisher,
    apiVersion: check.apiVersion, minApp: check.minApp, minSdk: check.minSdk, abis: check.abis, uses: check.uses, requires: listing.requires ?? [],
    key: check.fingerprint, publicKey: check.key, license: listing.license, source: listing.source!, ...(listing.homepage && { homepage: listing.homepage }), gwp,
  };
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

export async function submit(root: string, dryRun: boolean): Promise<void> {
  const check = json<Check>(join(root, 'build/reports/shard/check/check.json'));
  const listing = json<Listing>(join(root, 'src/main/shard/listing.json'));
  const url = `${listing.source}/releases/download/v${check.version}/${check.id}-${check.version}.gwp`;
  let gwp = { url, sha256: '0'.repeat(64), size: 0 };
  // Every problem in listing.json comes before anything goes over the network.
  entry(check, listing, gwp);
  // The bytes people download, not this folder's: a build of your own is signed by the same key and still isn't them.
  const res = await fetch(url).catch(() => undefined);
  if (res?.ok) {
    const bytes = Buffer.from(await res.arrayBuffer());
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
  const branch = `shard-${check.id}-${check.version}`;
  const base = gh('api', `repos/${MARKETPLACE}/git/ref/heads/main`, '--jq', '.object.sha');
  gh('repo', 'sync', fork, '--branch', 'main');
  gh('api', `repos/${fork}/git/refs`, '-f', `ref=refs/heads/${branch}`, '-f', `sha=${base}`);
  const path = `marketplace/shards/${check.id}.json`;
  const there = spawnSync('gh', ['api', `repos/${fork}/contents/${path}?ref=${branch}`, '--jq', '.sha'], { encoding: 'utf8' });
  const title = `Shard: ${check.name} ${check.version}`;
  gh('api', '-X', 'PUT', `repos/${fork}/contents/${path}`, '-f', `message=${title}`, '-f', `content=${Buffer.from(text).toString('base64')}`, '-f', `branch=${branch}`,
    ...(there.status === 0 ? ['-f', `sha=${there.stdout.trim()}`] : []));
  console.log(gh('pr', 'create', '--repo', MARKETPLACE, '--head', `${me}:${branch}`, '--title', title, '--body', `${listing.description}\n\nSource: ${listing.source}\n\nChangelog: none`));
}
