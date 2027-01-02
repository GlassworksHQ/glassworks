/**
 * Whether Vitro draws a `text-shadow`: the engine's CssTextShadow, held to it by `text-shadow-cases.json` with the audit
 * script. Up to eight between commas, each of two or three lengths side by side, with its own color before or after them.
 */
import { cssPaint } from "./vitroCssPaint";
import manifest from "../../public/vitro-compat.json";
import { splitTopLevel } from "./vitroCss";

const NAMES: ReadonlySet<string> = new Set(manifest.nativeOptions.defs.cssNamedOpaque.values);
const LENGTH = /^([+-]?(?:\d+(?:\.\d+)?|\.\d+))(px|em|rem)?$/;
/** The card's own text, CSS px: what an `em` is of. */
const EM = 14;
const MOST = 100;
const MOST_SHADOWS = 8;

function length(word: string): number | null {
  const m = LENGTH.exec(word);
  if (!m) return null;
  const n = Number(m[1]);
  if (m[2] === undefined) return n === 0 ? 0 : null;
  return m[2] === "px" ? n : n * EM;
}

export function drawsTextShadow(raw: string): boolean {
  const value = raw.toLowerCase().replace(/[ \t\r\n\f]+/g, " ").replace(/^ | $/g, "");
  if (value === "none" || value === "initial") return true;
  const list = splitTopLevel(value, ",");
  return list.length <= MOST_SHADOWS && list.every(drawsOne);
}

function drawsOne(value: string): boolean {
  const words = splitTopLevel(value, " ").filter((word) => word !== "");
  const lengths = words.map(length);
  const sizes = lengths.filter((l) => l !== null);
  const first = lengths.findIndex((l) => l !== null);
  if (sizes.length < 2 || sizes.length > 3 || words.length !== sizes.length + 1 || lengths.slice(first, first + sizes.length).includes(null)) return false;
  const color = words[lengths.indexOf(null)];
  const [dx, dy, blur = 0] = sizes;
  return (color === "transparent" || cssPaint(color, "color", NAMES)) && Math.abs(dx) <= MOST && Math.abs(dy) <= MOST && blur >= 0 && blur <= MOST;
}

const TEMPLATES = /\{%[\s\S]*?%\}|\{\{[\s\S]*?\}\}|\{#[\s\S]*?#\}/g;

/** CssTextShadow.textApart: a card with a shadow and, inside it, a text with its own or none, faded or hidden. */
export function textApart(styles: string[]): boolean {
  const css = styles.join("\n").replace(TEMPLATES, "");
  return (
    /text-shadow\s*:(?!\s*(?:none|initial)\b)/i.test(css) &&
    /(?:^|[\s;{])(?:text-shadow|opacity|visibility)\s*:/i.test(css.replace(/(?:ha-card|:host)\s*\{[^{}]*\}/gi, " "))
  );
}
