import fs from "node:fs";
import path from "node:path";
import catalog from "../../../shards/catalog.json";
import { shardWords } from "@/i18n/load";

/*
 * The official shards, from the catalog the app itself installs from (shards/catalog.json, docs/releasing.md "Official
 * shards"), so a released shard or a new version is on the site in the same commit. Their short lines are the app's own,
 * from core's `shards` texts, which every language has. Server only: it reads each shard's icon.
 */
export type Shard = {
  id: string;
  name: string;
  version: string;
  publisher: string;
  license: string;
  /** its key's fingerprint, as the panel shows it */
  key: string;
  source: string;
  /** the oldest Android and Glassworks it runs on */
  android: string;
  app: string;
  /** hardware it needs, in the words a frame's `provides` uses */
  requires: string[];
  /** the signed package on GitHub; none before its first release */
  download?: { url: string; bytes: number };
  /** icon.svg: 24 × 24, stroked like a pane's */
  icon: string;
};

/** Android's version for a minSdk, as people know it. */
const ANDROID: Record<number, string> = { 26: "8", 28: "9", 29: "10", 30: "11", 31: "12", 33: "13", 34: "14", 35: "15" };

const iconFile = (id: string) => path.join(process.cwd(), "..", "shards", id, "src/main/shard/icon.svg");

export const shards: Shard[] = catalog.shards.map((s) => {
  const android = ANDROID[s.minSdk];
  if (!android) throw new Error(`shards/catalog.json: ${s.id} has minSdk ${s.minSdk}, which src/lib/shards.ts has no Android version for`);
  const app = s.minApp.replace(/\.0$/, "");
  return {
    id: s.id, name: s.name, version: s.version, publisher: s.publisher, license: s.license, key: s.key, source: s.source, android, app,
    requires: s.requires,
    ...(s.gwp && { download: { url: s.gwp.url, bytes: s.gwp.size } }),
    icon: fs.readFileSync(iconFile(s.id), "utf8"),
  };
});

export const shardById = (id: string) => shards.find((s) => s.id === id);

/** What [id] does, in one line in [lang]: the text on the panel's own Shards page. */
export function shardLine(lang: string, id: string): string {
  const key = `shards.add.description.${id}`;
  const line = shardWords[lang]?.[key] ?? shardWords.en[key];
  if (!line) throw new Error(`core's shards/en.json has no ${key}, which /shards shows`);
  return line;
}
