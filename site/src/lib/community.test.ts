import { describe, expect, it } from "vitest";
import catalog from "../../../shards/catalog.json";
import { communityShard, installRedirects, readCommunity, shardIndex } from "./community";

const entry = {
  id: "doorbell", name: "Doorbell", description: "Rings.", category: "doorbell", version: "1.0.0", publisher: "Ada", uses: ["speaker"], requires: [],
  key: "3f2a 91c0", license: "MIT", source: "https://github.com/ada/doorbell-shard",
  gwp: { url: "https://github.com/ada/doorbell-shard/releases/download/v1.0.0/doorbell-1.0.0.gwp", sha256: "ab", size: 1 },
};

describe("community shards", () => {
  const read = (name: string, e: object) => communityShard(name, JSON.stringify(e));

  it("reads the real list", () => {
    expect(Array.isArray(readCommunity())).toBe(true);
  });

  it("gives each one a link that stays the same, to the version listed", () => {
    const list = [read("alarm.json", { ...entry, id: "alarm", name: "alarm" }), read("doorbell.json", entry)];
    expect(installRedirects(list)[1]).toEqual({ source: "/shards/doorbell.gwp", destination: entry.gwp.url, permanent: false });
    const index = shardIndex(list);
    expect(index.shards).toHaveLength(catalog.shards.length + 2);
    for (const s of catalog.shards) {
      expect(index.shards.find((x) => x.id === s.id)).toMatchObject({
        id: s.id,
        official: true,
        artwork: `https://www.glassworks.dev/shards/${s.id}/art.webp`,
      });
    }
    expect(index.shards.at(-1)).toMatchObject({ id: "doorbell", official: false, link: "https://www.glassworks.dev/shards/doorbell.gwp" });
  });

  it("stops the build for an entry that leads somewhere else", () => {
    expect(() => read("doorbell.json", { ...entry, source: "javascript:alert(1)" })).toThrow(/link/);
    expect(() => read("doorbell.json", { ...entry, gwp: { ...entry.gwp, url: "https://example.com/doorbell-1.0.0.gwp" } })).toThrow(/link/);
    for (const way of ["../../../../eve/evil/releases/download/v1", "%2e%2e/%2e%2e/raw/main", "../../raw/main", ".."]) {
      expect(() => read("doorbell.json", { ...entry, gwp: { ...entry.gwp, url: `${entry.source}/releases/download/${way}/doorbell-1.0.0.gwp` } })).toThrow(/link/);
    }
    expect(() => read("doorbell.json", { ...entry, source: "https://github.com/ada/.." })).toThrow(/link/);
    expect(() => read("doorbell.json", { ...entry, id: "bell" })).toThrow(/id/);
  });
});
