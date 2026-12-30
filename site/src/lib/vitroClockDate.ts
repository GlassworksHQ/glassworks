/**
 * What a card-mod rule on the digital clock's date asks for that Vitro doesn't draw: the engine's ClockDateStyles, with
 * VitroSupport.CLOCK_DATE_UNDRAWN as the table. `clock-date-style-cases.json` holds both to it, and the audit script.
 */
import manifest from "../../public/vitro-compat.json";
import { splitTopLevel } from "./vitroCss";

const UNDRAWN = new Map<string, string[]>(Object.entries(manifest.clockDateUndrawn));
const PART = /(?:^|[\s>+~])[^\s>+~]*(\.date-container|\.date-line|\.date(?![\w-])|ha-marquee-text)[^\s>+~]*$/;
const GROUP = /\([^()]*\)|\[[^\]]*\]/g;
const WIDE = new Set(["initial", "unset", "revert", "revert-layer", "inherit"]);
const NONE = new Set(["0", "0px", "auto"]);
/** HA's marquee keeps a line whole and cuts it at its box, whatever these say. */
const NO_EFFECT = new Set(["white-space", "text-overflow"]);

/** The part of the date `selector` styles, or undefined when it styles something else. */
export function clockDatePart(selector: string): string | undefined {
  let s = selector.trim();
  for (let next = s.replace(GROUP, ""); next !== s; next = s.replace(GROUP, "")) s = next;
  return PART.exec(s)?.[1];
}

/** Whether the clock leaves out its card's own margin: one below zero or a share of the width. */
export const clockMarginUndrawn = (value: string): boolean => /(?:^|\s)(?:-[\d.]|[\d.]+%)/.test(value);

/** Whether `clockDateUndrawn` answers for `name`, so the clock's general checks don't. */
export const clockDateSettles = (name: string): boolean => UNDRAWN.has(name) || NO_EFFECT.has(name);

export function clockDateUndrawn(part: string, name: string, rawValue: string): boolean {
  const harmless = UNDRAWN.get(name);
  if (!harmless) return false;
  const value = rawValue.trim().toLowerCase().replace(/\s+/g, " ");
  const words = splitTopLevel(value, " ");
  if (words.every((word) => harmless.includes(word)) || WIDE.has(value)) return false;
  if (part !== ".date-container") return true;
  if (name === "margin-top" || name === "margin-block-start") return false;
  if (name !== "margin" && name !== "margin-block") return true;
  // Its top is drawn: the other sides have to be none.
  const rest = words.slice(1);
  return rest.length === 0 || rest.some((side) => !NONE.has(side));
}
