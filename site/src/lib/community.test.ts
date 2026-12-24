import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import catalog from "../../../shards/catalog.json";
import { installRedirects, readCommunity, shardIndex } from "./community";

const entry = {
  id: "doorbell", name: "Doorbell", description: "Rings.", category: "doorbell", version: "1.0.0", publisher: "Ada", uses: ["speaker"], requires: [],
  key: "3f2a 91c0", license: "MIT", source: "https://github.com/ada/doorbell-shard",
  gwp: { url: "https://github.com/ada/doorbell-shard/releases/download/v1.0.0/doorbell-1.0.0.gwp", sha256: "ab", size: 1 },
};

describe("community shards", () => {
  let dir: string;
  const write = (name: string, e: object) => fs.writeFileSync(path.join(dir, name), JSON.stringify(e));
  beforeEach(() => void (dir = fs.mkdtempSync(path.join(os.tmpdir(), "community-"))));
  afterEach(() => fs.rmSync(dir, { recursive: true }));

  it("reads the real list", () => {
    expect(Array.isArray(readCommunity())).toBe(true);
  });

  it("gives each one a link that stays the same, to the version listed", () => {
    write("doorbell.json", entry);
    write("alarm.json", { ...entry, id: "alarm", name: "alarm" });
    fs.writeFileSync(path.join(dir, ".gitkeep"), "");
    const list = readCommunity(dir);
    expect(list.map((e) => e.id)).toEqual(["alarm", "doorbell"]);
    expect(installRedirects(list)[1]).toEqual({ source: "/shards/doorbell.gwp", destination: entry.gwp.url, permanent: false });
    const index = shardIndex(list);
    expect(index.shards).toHaveLength(catalog.shards.length + 2);
    expect(index.shards.at(-1)).toMatchObject({ id: "doorbell", official: false, link: "https://www.glassworks.dev/shards/doorbell.gwp" });
  });

  it("stops the build for an entry that leads somewhere else", () => {
    write("doorbell.json", { ...entry, source: "javascript:alert(1)" });
    expect(() => readCommunity(dir)).toThrow(/link/);
    write("doorbell.json", { ...entry, gwp: { ...entry.gwp, url: "https://example.com/doorbell-1.0.0.gwp" } });
    expect(() => readCommunity(dir)).toThrow(/link/);
    write("doorbell.json", { ...entry, id: "bell" });
    expect(() => readCommunity(dir)).toThrow(/id/);
  });
});
