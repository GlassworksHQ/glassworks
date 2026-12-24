// Whether Vitro reads the width and the color in a declaration of one side's border, as the engine's checker
// (compat/SideBorderValues.kt) decides it. With `calc(2px + 2px)` or `4vw` it would draw another width than the browser.

import { cssPaint } from "./vitroCssPaint";

export const SIDE_BORDER_PROBLEM = "isn't drawn natively (a width or a color Vitro can't read)";

const WIDTH = /^(?:thin|medium|thick|0*\.?0+|\d*\.?\d+(?:px|r?em))$/;
const STYLES = new Set(["solid", "none", "hidden"]);
/** Keywords that leave a whole side without a border. */
const NO_BORDER = new Set(["initial", "unset", "inherit", "revert", "revert-layer"]);

/** Splits at spaces outside brackets. */
function words(value: string): string[] {
  const out: string[] = [];
  let depth = 0;
  let word = "";
  for (const c of value) {
    if (c === "(") depth++;
    else if (c === ")") depth--;
    if (depth === 0 && /\s/.test(c)) {
      if (word) out.push(word);
      word = "";
    } else word += c;
  }
  if (word) out.push(word);
  return out;
}

export function readableSideBorder(name: string, value: string, names: ReadonlySet<string>): boolean {
  const color = (w: string) => w === "currentcolor" || cssPaint(w, "color", names);
  if (name.endsWith("-style")) return true;
  if (name.endsWith("-width")) return words(value).every((w) => WIDTH.test(w));
  if (name.endsWith("-color")) return words(value).every(color);
  return NO_BORDER.has(value) || words(value).every((w) => STYLES.has(w) || WIDTH.test(w) || color(w));
}
