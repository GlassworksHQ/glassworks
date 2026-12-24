import { clarityBadge, clarityEnginesBadge } from "../../scripts/brand/clarity.mjs";
import { THEMES } from "../../scripts/brand/draw.mjs";
import { CLARITY, clarityFor, vitroFor, type Clarity } from "./clarity";
import { frameById } from "./frames";

const seal = (c: Clarity) => (c.state === "graded" ? { letter: c.grade.grade, provisional: !!c.grade.provisional } : { letter: null });

/**
 * A frame's Clarity README badge (scripts/brand/clarity.mjs), worked out from its measurements. With Vitro published
 * for the frame, both engines' seals at the same URL, so READMEs don't change.
 */
export function clarityBadgeSvg(frameId: string, theme: "dark" | "light"): string {
  const c = clarityFor(frameId);
  const label = CLARITY.toUpperCase();
  const f = frameById(frameId);
  const v = f ? vitroFor(f) : null;
  if (v && (c.state === "graded" || v.state === "graded")) return clarityEnginesBadge(THEMES[theme], { label, web: seal(c), vitro: seal(v) });
  if (c.state === "graded") return clarityBadge(THEMES[theme], { label, letter: c.grade.grade, provisional: !!c.grade.provisional });
  const note = c.state === "none" ? "NOT MEASURED" : c.state === "re-measure" ? "RE-MEASURE" : "NOT COMPARABLE";
  return clarityBadge(THEMES[theme], { label, note });
}

export const svgResponse = (body: string) =>
  new Response(body, { headers: { "content-type": "image/svg+xml; charset=utf-8", "cache-control": "public, max-age=3600" } });
