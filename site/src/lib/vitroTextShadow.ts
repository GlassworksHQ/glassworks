/**
 * Whether Vitro draws a `text-shadow`: the engine's CssTextShadow.read, held to it by `text-shadow-cases.json` with the
 * audit script. One shadow of two or three lengths side by side, with at most one color before or after them.
 */
import { cssPaint } from "./vitroCssPaint";
import manifest from "../../public/vitro-compat.json";
import { splitTopLevel } from "./vitroCss";

const NAMES: ReadonlySet<string> = new Set(manifest.nativeOptions.defs.cssNamedOpaque.values);
const LENGTH = /^([+-]?(?:\d+(?:\.\d+)?|\.\d+))(px|em|rem)?$/;
const WIDE = new Set(["none", "initial", "inherit", "unset", "revert", "revert-layer"]);
/** The card's own text, CSS px: what an `em` is of. */
const EM = 14;
const MOST_BLUR = 100;

function length(word: string): number | null {
  const m = LENGTH.exec(word);
  if (!m) return null;
  const n = Number(m[1]);
  if (m[2] === undefined) return n === 0 ? 0 : null;
  return m[2] === "px" ? n : n * EM;
}

export function drawsTextShadow(raw: string): boolean {
  const value = raw.trim().toLowerCase();
  if (WIDE.has(value)) return true;
  if (splitTopLevel(value, ",").length > 1) return false;
  const words = splitTopLevel(value.replace(/\s+/g, " "), " ").filter((word) => word !== "");
  const lengths = words.map(length);
  const first = lengths.findIndex((l) => l !== null);
  const count = lengths.filter((l) => l !== null).length;
  if (first < 0 || count < 2 || count > 3 || words.length - count > 1 || lengths.slice(first, first + count).includes(null)) return false;
  const named = words.find((_, i) => lengths[i] === null);
  if (named !== undefined && named !== "currentcolor" && named !== "transparent" && !cssPaint(named, "color", NAMES)) return false;
  const blur = count === 3 ? lengths[first + 2]! : 0;
  return blur >= 0 && blur <= MOST_BLUR;
}
