import fs from "node:fs";
import path from "node:path";
import { STAGE_TEXT, type FrameDesign } from "@glassworks/frame-card";
import { describe, expect, it } from "vitest";
import { catalogSections, frameCatalogSvg } from "./frameCatalog";
import { frames } from "./frames";

describe("frame catalog card", () => {
  it("has every frame in frames/ once, under its kind, with its status", () => {
    const rows = catalogSections().flatMap((s) => s.rows);
    expect(rows.map((r) => r.id).sort()).toEqual(frames.map((f) => f.id).sort());
    for (const r of rows) expect(r.stage).toBe(STAGE_TEXT[frames.find((f) => f.id === r.id)!.status].toUpperCase());
    expect(catalogSections().map((s) => s.title)).toEqual(["Full frames", "Device frames", "Tested devices"]);
  });

  it("draws in both themes, naming every frame and its stage for screen readers", () => {
    for (const theme of ["dark", "light"] as const) {
      const svg = frameCatalogSvg(theme);
      expect(svg).not.toContain("NaN");
      for (const f of frames) expect(svg).toContain(f.name.replace(/&/g, "&amp;"));
      // CATALOG_OUT=<dir> writes the cards, to look at them
      if (process.env.CATALOG_OUT) fs.writeFileSync(path.join(process.env.CATALOG_OUT, `catalog-on-${theme}.svg`), svg);
    }
  });

  it("refuses a frame whose words would run into its status", () => {
    const long = { ...frames[0]!, id: "long", tagline: "x".repeat(120) } as FrameDesign;
    expect(() => frameCatalogSvg("dark", [long])).toThrow(/long: its name or line runs into its status/);
  });

  it("leaves out a kind with no frames", () => {
    const svg = frameCatalogSvg("dark", frames.filter((f) => f.kind === "full"));
    expect(svg).not.toContain("<title>Glassworks frames: Generic Android");
  });
});
