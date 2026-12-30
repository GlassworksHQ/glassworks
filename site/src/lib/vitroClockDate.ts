/**
 * What a card-mod rule on the digital clock's date asks for that Vitro doesn't draw: the engine's ClockDateStyles, with
 * VitroSupport.CLOCK_DATE_UNDRAWN as the table. `clock-date-style-cases.json` holds both to it, and the audit script.
 * Each text is read once from start to end, so a long one takes no more than its length.
 */
import manifest from "../../public/vitro-compat.json";
import { splitTopLevel } from "./vitroCss";

const UNDRAWN = new Map<string, string[]>(Object.entries(manifest.clockDateUndrawn));
const CONTAINER = ".date-container";
const MARQUEE = "ha-marquee-text";
const PARTS = new Set([CONTAINER, ".date", ".date-line"]);
const WIDE = new Set(["initial", "unset", "revert", "revert-layer", "inherit"]);
const NO_WIDTH = new Set(["0", "0px"]);
const NONE = new Set([...NO_WIDTH, "auto"]);
/** A length's sign, number and unit. */
const LENGTH = /(?<![\w.])(-?)(\d+(?:\.\d+)?|\.\d+)([a-z]+|%)?/g;
const FUNCTION = /(?<![\w-])([a-z][\w-]*)\(/g;
const DATE_UNITS = new Set(["px", "em", "rem", "pt"]);
const CARD_UNITS = new Set(["px", "em", "rem"]);
/** HA's marquee keeps a line whole and cuts it at its box, whatever these say. */
const NO_EFFECT = new Set(["white-space", "text-overflow"]);

const isName = (c: string): boolean => /[\p{L}\p{N}_-]/u.test(c);
const isBetween = (c: string): boolean => /[\s>+~]/.test(c);

/**
 * The part of the date `selector` styles, by its last compound; undefined when it styles something else. A date class in an
 * `:is()` or a `:where()` counts, whatever else is in it, and so does a selector with an escape, which isn't read here.
 */
export function clockDatePart(selector: string): string | undefined {
  const s = selector.trim();
  if (s.includes("\\")) return ".date";
  let found: string | undefined;
  let depth = 0;
  let picks = false;
  let starts = true;
  for (let i = 0; i < s.length; ) {
    const c = s[i];
    let next = i + 1;
    if (c === '"' || c === "'") next = s.indexOf(c, next) + 1 || s.length;
    else if (c === "(" || c === "[") {
      if (depth++ === 0) picks = /:(is|where)$/i.test(s.slice(Math.max(i - 6, 0), i));
    }
    else if (c === ")" || c === "]") depth = Math.max(depth - 1, 0);
    else if (depth === 0 || (picks && c === ".")) {
      if (isBetween(c)) found = undefined;
      else if (c === "." || (starts && isName(c))) {
        while (next < s.length && isName(s[next])) next++;
        const name = s.slice(i, next);
        if (PARTS.has(name)) found = name;
        else if (name.toLowerCase() === MARQUEE) found = MARQUEE;
      }
    }
    starts = depth === 0 && isBetween(c);
    i = next;
  }
  return found;
}

const isSome = (length: RegExpMatchArray): boolean => /[1-9]/.test(length[2]);

/** Whether the clock leaves out its card's own margin: a length below zero, a share of the page or the width, a function. */
export function clockMarginUndrawn(value: string): boolean {
  if ([...value.matchAll(FUNCTION)].length > 0) return true;
  const lengths = [...value.matchAll(LENGTH)];
  if (!lengths.some(isSome)) return false;
  return lengths.some((l) => (l[1] !== "" && isSome(l)) || (l[3] !== undefined && !CARD_UNITS.has(l[3])));
}

/** Whether `clockDateUndrawn` answers for `name`, so the clock's general checks don't. */
export const clockDateSettles = (name: string): boolean => UNDRAWN.has(name) || NO_EFFECT.has(name);

const widths = (value: string): string[] => value.trim().toLowerCase().split(/\s+/);

/** Whether `name` is a border that shows nothing, as its rule itself gives it no width. A style alone is 3 px wide. */
export function clockDateHasNoWidth(name: string, value: string, rule: { name: string; value: string }[]): boolean {
  if (!name.startsWith("border")) return false;
  if (!name.endsWith("-style")) return widths(value).some((word) => NO_WIDTH.has(word));
  const own = name.replace(/style$/, "width");
  return rule.some((d) => (d.name === "border-width" || d.name === own) && widths(d.value).every((word) => NO_WIDTH.has(word)));
}

/** `checkable`: the value has no `var()` and no template, whose length nobody knows here. */
export function clockDateUndrawn(part: string, name: string, rawValue: string, checkable: boolean): boolean {
  const harmless = UNDRAWN.get(name);
  if (!harmless) return false;
  const value = rawValue.trim().toLowerCase().replace(/\s+/g, " ");
  const words = splitTopLevel(value, " ");
  if (words.every((word) => harmless.includes(word)) || WIDE.has(value)) return false;
  if (part !== CONTAINER) return true;
  // The container's top is drawn. With a shorthand, the other sides have to be none.
  let top: string | undefined;
  if (name === "margin-top" || name === "margin-block-start") top = value;
  else if ((name === "margin" || name === "margin-block") && words.length > (name === "margin" ? 2 : 1) /* `margin: 12px 0` sets the bottom too */ && words.slice(1).every((side) => NONE.has(side))) top = words[0];
  if (top === undefined) return true;
  return (
    checkable &&
    ([...top.matchAll(FUNCTION)].some((f) => f[1] !== "calc") || [...top.matchAll(LENGTH)].some((l) => isSome(l) && l[3] !== undefined && !DATE_UNITS.has(l[3])))
  );
}
