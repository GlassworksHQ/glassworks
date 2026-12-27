import fs from "node:fs";
import path from "node:path";
import catalog from "../../../shards/catalog.json";

/*
 * Community shards, from marketplace/shards/<id>.json (docs/shards/marketplace.md): their authors' entries, which CI holds
 * to the packages they name (tools/shards/marketplace.py). What's in one is a stranger's text: it's shown as text, its
 * links are https://github.com ones, and it carries no picture.
 */
export type CommunityShard = {
  id: string;
  name: string;
  description: string;
  category: string;
  version: string;
  publisher: string;
  uses: string[];
  requires: string[];
  /** its key's fingerprint, as the panel shows it */
  key: string;
  license: string;
  source: string;
  gwp: { url: string; sha256: string; size: number };
};

const SITE = "https://www.glassworks.dev";

// One plain name for the tag: GitHub follows `../`, written out or as %2e%2e, into other repositories.
const SOURCE = /^https:\/\/github\.com\/[A-Za-z0-9-]+\/(?!\.\.?$)[A-Za-z0-9._-]+$/;
const RELEASED = /^\/releases\/download\/[A-Za-z0-9][A-Za-z0-9._-]*\/[a-z0-9]+-[0-9.]+\.gwp$/;

/** One entry, from its file's name and text. Throws, and so stops the build, when it isn't that shard's or leads elsewhere. */
export function communityShard(file: string, text: string): CommunityShard {
  const e = JSON.parse(text) as CommunityShard;
  if (`${e.id}.json` !== file) throw new Error(`marketplace/shards/${file}: its id is ${e.id}`);
  if (!SOURCE.test(e.source) || !e.gwp.url.startsWith(e.source) || !RELEASED.test(e.gwp.url.slice(e.source.length))) throw new Error(`marketplace/shards/${file}: a link that isn't its own repository's`);
  return e;
}

/** Every entry in [dir], by name. Only next.config.ts names a folder: the bundler can't follow one it's given, and
 * would ship the whole repo with each page, so it's told not to try. The entries ship by outputFileTracingIncludes. */
export function readCommunity(dir = path.join(process.cwd(), "../marketplace/shards")): CommunityShard[] {
  return fs
    .readdirSync(/* turbopackIgnore: true */ dir)
    .filter((f) => f.endsWith(".json"))
    .map((f) => communityShard(f, fs.readFileSync(path.join(/* turbopackIgnore: true */ dir, f), "utf8")))
    .sort((a, b) => a.name.localeCompare(b.name, "en"));
}

/** The link an owner pastes on the Manage page. It stays the same for every version, so a panel finds updates there. */
export const installLink = (id: string) => `${SITE}/shards/${id}.gwp`;

const ARTWORK_DIR = path.join(process.cwd(), "..", "core/src/main/resources/dev/glassworks/shards");
let artworkCache: Map<string, Uint8Array> | null = null;

function loadArtwork(): Map<string, Uint8Array> {
  if (artworkCache) return artworkCache;
  // nosemgrep: fixed repository directory containing bundled official shard WebP artwork
  const files = fs.readdirSync(/* turbopackIgnore: true */ ARTWORK_DIR).filter((f) => f.endsWith(".webp"));
  artworkCache = new Map(
    files.map((f) => [
      f.slice(0, -5),
      // nosemgrep: filename comes directly from readdirSync of fixed ARTWORK_DIR above
      new Uint8Array(fs.readFileSync(path.join(/* turbopackIgnore: true */ ARTWORK_DIR, f))),
    ]),
  );
  return artworkCache;
}

/** The 480×204 WebP card artwork bytes for official shard [id], loaded from core's resources; undefined if none. */
export const artworkBytes = (id: string): Uint8Array | undefined => loadArtwork().get(id);

/** Where an official shard's card artwork is hosted for panels fetching the live catalog. */
export const artworkLink = (id: string) => `${SITE}/shards/${id}/art.webp`;

/** Where each of those links leads now, for next.config.ts: the version that passed the checks. */
export const installRedirects = (entries: CommunityShard[]) =>
  entries.map((e) => ({ source: `/shards/${e.id}.gwp`, destination: e.gwp.url, permanent: false }));

/** Every shard there is, for programs: /shards/index.json. */
export const shardIndex = (entries: CommunityShard[]) => {
  const artwork = loadArtwork();
  return {
    format: 1,
    shards: [
      ...catalog.shards.map((s) => ({
        ...s,
        official: true,
        ...(artwork.has(s.id) && { artwork: artworkLink(s.id) }),
      })),
      ...entries.map((e) => ({ ...e, official: false, link: installLink(e.id) })),
    ],
  };
};
