import { readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";
import manifest from "../../../engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/native-options.json";
import { resolveMedia } from "./vitroCompat";
import { Walk } from "./vitroNativeOptions";
import type { NativeOptionsSchema } from "./vitroNativeOptions";

const cases = JSON.parse(readFileSync(join(process.cwd(), "../engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/bubble-styles-cases.json"), "utf8")) as {
  ok: string[]; no: { css: string; why: string }[]; popUpOk: string[]; popUpNo: { css: string; why: string }[];
};
const reasons = (css: string, def = "@bubbleStyles") => {
  const walk = new Walk(manifest as unknown as NativeOptionsSchema, "it");
  walk.check(css, def, "", null);
  return [...walk.reasons];
};

describe("a Bubble Card's styles, as the engine reads them", () => {
  it.each(cases.ok)("takes %s", (css) => expect(reasons(css)).toEqual([]));
  it.each(cases.no.map((c) => [c.css, c.why]))("stops at %s", (css, why) =>
    expect(reasons(css)).toEqual([`it (${why}) isn't drawn natively: Vitro draws a fixed list of selectors, properties and values in a Bubble Card's styles`]));
  it.each(cases.popUpOk)("pop-up takes %s", (css) => expect(reasons(css, "@bubblePopUpStyles")).toEqual([]));
  it.each(cases.popUpNo.map((c) => [c.css, c.why]))("pop-up stops at %s", (css, why) =>
    expect(reasons(css, "@bubblePopUpStyles")).toEqual([`it (${why}) isn't drawn natively: Vitro draws a fixed list of selectors, properties and values in a Bubble Card's styles`]));
});

const media = JSON.parse(readFileSync(join(process.cwd(), "../engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/css-media-cases.json"), "utf8")) as { cases: { what: string; css: string; holds: string[]; out: string }[] };

describe("a card_mod sheet's @media, as the engine reads it", () => {
  it.each(media.cases.map((c) => [c.what, c] as const))("%s", (_, c) => expect(resolveMedia(c.css, (q) => c.holds.includes(q))).toBe(c.out));
});
