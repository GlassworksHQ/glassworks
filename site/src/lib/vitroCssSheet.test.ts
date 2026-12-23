import { readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";
import manifest from "../../../engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/native-options.json";
import { Walk } from "./vitroNativeOptions";
import type { NativeOptionsSchema } from "./vitroNativeOptions";

const cases = JSON.parse(readFileSync(join(process.cwd(), "../engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/bubble-styles-cases.json"), "utf8")) as { ok: string[]; no: { css: string; why: string }[] };
const reasons = (css: string) => {
  const walk = new Walk(manifest as unknown as NativeOptionsSchema, "it");
  walk.check(css, "@bubbleStyles", "", null);
  return [...walk.reasons];
};

describe("a Bubble Card's styles, as the engine reads them", () => {
  it.each(cases.ok)("takes %s", (css) => expect(reasons(css)).toEqual([]));
  it.each(cases.no.map((c) => [c.css, c.why]))("stops at %s", (css, why) =>
    expect(reasons(css)).toEqual([`it (${why}) isn't drawn natively: Vitro draws a fixed list of selectors, properties and values in a Bubble Card's styles`]));
});
