import fs from "node:fs";
import path from "node:path";
import { THEMES } from "../../scripts/brand/draw.mjs";
import { genericShardBanner, shardBanner } from "../../scripts/brand/shard.mjs";
import taglines from "./shard-banners.json";
import { shards } from "./shards";

/*
 * Each official shard's README banner, banner-shard-<id>-on-*.svg in public/brand/, plus the
 * generic banner-shard-on-*.svg: `npm run brand` draws them from shards/catalog.json, each shard's
 * icon.svg, and src/lib/shard-banners.json (scripts/brand/shard.mjs). Checked here at build time:
 * adding an official shard or changing its icon/tagline without `npm run brand` fails the build,
 * naming the file, so a README never shows an old banner.
 */

const taglineMap = taglines as Record<string, string | undefined>;

for (const theme of ["dark", "light"] as const) {
  const file = path.join(process.cwd(), "public/brand", `banner-shard-on-${theme}.svg`);
  if (!fs.existsSync(file) || fs.readFileSync(file, "utf8") !== genericShardBanner(THEMES[theme])) {
    throw new Error(`public/brand/${path.basename(file)} is out of date: run \`npm run brand -w site\` and commit public/brand/`);
  }
}

export const shardBanners = shards.map((s) => {
  const tagline = taglineMap[s.id];
  if (!tagline) {
    throw new Error(`src/lib/shard-banners.json has no tagline for official shard "${s.id}"`);
  }
  for (const theme of ["dark", "light"] as const) {
    const file = path.join(process.cwd(), "public/brand", `banner-shard-${s.id}-on-${theme}.svg`);
    if (!fs.existsSync(file) || fs.readFileSync(file, "utf8") !== shardBanner(THEMES[theme], s, tagline, s.icon)) {
      throw new Error(`public/brand/${path.basename(file)} isn't what shards/${s.id} draws: run \`npm run brand -w site\` and commit public/brand/`);
    }
  }
  return { id: s.id, name: s.name };
});
