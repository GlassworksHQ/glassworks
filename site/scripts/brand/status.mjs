/**
 * The stage marker, for the status badges (generate.mjs) and the frame catalog card (catalog.mjs).
 *
 * Status colours only ever mean status (see /brand#colour). The marker matures with the project: a
 * dashed grey ring, an amber α, an amber β, a green dot.
 */
import { measure, text } from "./text.mjs";

export const STATUS_INK = {
  dark: { ready: "#34d399", working: "#fbbf24" },
  light: { ready: "#047857", working: "#b45309" },
};
const GREEK = { alpha: "α", beta: "β" };
const GREEK_SIZE = 12.5;

/**
 * The stage marker at x, centred on y = cy: its SVG and how much room it takes before the value. The
 * badges' row is 30 px tall, so their marker sits at cy 15.5.
 */
export function statusMarker(t, stage, x, cy = 15.5) {
  const ink = STATUS_INK[t.name];
  const at = `cx="${(x + 3).toFixed(2)}" cy="${cy}"`;
  if (stage === "development")
    return { svg: `<circle ${at} r="2.6" fill="none" stroke="${t.mu}" stroke-width="1.1" stroke-dasharray="1.4 1.2"/>`, w: 11 };
  // planned: the same ring, unbroken, as the site's and the card's planned mark (a hollow ring)
  if (stage === "planned") return { svg: `<circle ${at} r="2.6" fill="none" stroke="${t.mu}" stroke-width="1.1"/>`, w: 11 };
  if (stage === "stable") return { svg: `<circle ${at} r="3" fill="${ink.ready}"/>`, w: 11 };
  const ch = GREEK[stage];
  if (!ch) throw new Error(`unknown status stage: ${stage}`);
  return {
    svg: text(ch, { font: "greek", size: GREEK_SIZE, x, y: +(cy + 4.1).toFixed(2), fill: ink.working }),
    w: measure(ch, { font: "greek", size: GREEK_SIZE }) + 6,
  };
}
