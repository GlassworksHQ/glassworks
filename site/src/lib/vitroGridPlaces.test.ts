// The placement the site's checker shares with the engine (GridPlacesTest) and the audit script, against Chromium's.
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";
import { gridPlace, placeInGrid } from "./vitroGridPlaces";

interface Case { what: string; cols?: number; rows?: number; areas?: string; cards: unknown[]; cells: number[][]; size: number[] }
const cases: Case[] = JSON.parse(
  readFileSync(join(process.cwd(), "../engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/layout-grid-cases.json"), "utf8"),
).places;

describe("a layout-card grid's cards", () => {
  it("are where Chromium puts them", () => {
    for (const c of cases) {
      const areas = c.areas ? [...c.areas.matchAll(/"([^"]*)"/g)].map((m) => m[1].split(" ")) : null;
      const placed = placeInGrid(areas, c.cols ?? 0, c.rows ?? 0, c.cards.map(gridPlace));
      expect(placed.cells, c.what).toEqual(c.cells);
      expect([placed.rows, placed.columns], c.what).toEqual(c.size);
    }
  });
});
