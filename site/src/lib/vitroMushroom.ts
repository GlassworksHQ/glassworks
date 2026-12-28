/**
 * What a card_mod sheet finds in a Mushroom 5 card, and what it does to the title card. The engine's MushroomParts.kt and
 * MushroomTitleCss.kt, which say why; the lists come from VitroSupport.kt through public/vitro-compat.json.
 */
import manifest from "../../public/vitro-compat.json";
import { hasCssVar } from "./vitroCss";

const CARD = new Set<string>(manifest.mushroomCardParts);
const TEMPLATE = new Set<string>(manifest.mushroomTemplateParts);
const TITLE = new Set<string>(manifest.mushroomTitleParts);
const NATIVE = new Set<string>(manifest.nativeHacsTypes);
const BENIGN: Record<string, string> = manifest.benignProperties;
const BENIGN_VALUES: Record<string, string[]> = manifest.benignValues;

export const TITLE_CARD = "custom:mushroom-title-card";
const TPL = "__vitro_tpl__";
const has = (o: object, name: string) => Object.prototype.hasOwnProperty.call(o, name);

function partsOf(type: string): Set<string> | null {
  if (type === "custom:mushroom-template-card") return TEMPLATE;
  if (type === TITLE_CARD) return TITLE;
  if (type === "custom:mushroom-chips-card" || type === "custom:mushroom-empty-card" || !NATIVE.has(type)) return null;
  return type.startsWith("custom:mushroom-") ? CARD : null;
}

/** MushroomParts.isCard: Mushroom's own card with its content in it, not a title, chips or an empty space. */
export const isMushroomCard = (type: string) => type !== TITLE_CARD && partsOf(type) !== null;

/** Whether no element of a card of `type` can match `selector`; `own` are classes the dashboard gives the card itself. */
export function findsNothing(type: string, selector: string, own: Set<string>): boolean {
  const parts = partsOf(type);
  if (!parts || selector.includes("\\") || selector.includes(TPL)) return false;
  // What's in parentheses (`:not(.x)`, `:is(.x, .y)`) says nothing on its own.
  let s = selector.replace(/\[[^\]]*\]/g, "");
  while (/\([^()]*\)/.test(s)) s = s.replace(/\([^()]*\)/g, "");
  return [...s.matchAll(/(::?|[.#])?([a-zA-Z_][\w-]*)/g)].some(([, mark, name]) => {
    if (mark === undefined) return !parts.has(name.toLowerCase());
    if (mark === ".") return !parts.has(`.${name}`) && !own.has(name) && !name.startsWith("type-");
    return mark === "#" && !parts.has(`#${name}`);
  });
}

/** The same for the first step of a card_mod path (`mushroom-shape-icon$`). */
export function pathFindsNothing(type: string, path: string): boolean {
  const first = path.split(/[$ ]/).find((p) => p.trim() !== "");
  return first !== undefined && first !== "." && findsNothing(type, first, new Set());
}

export const noEffect = (key: string, what: string) => `card_mod \`${key}\` ${what} has no effect in Mushroom 5`;

/** The classes of a card_mod's own `class:`. */
export function ownClasses(names: unknown): Set<string> {
  return new Set(typeof names === "string" ? names.split(" ") : Array.isArray(names) ? names.map(String) : []);
}

type Part = "card" | "title" | "subtitle";
interface Decl {
  name: string;
  value: string;
  important: boolean;
}
interface Rule {
  selector: string;
  decls: Decl[];
}
interface TitleDecl extends Decl {
  part: Part;
  weight: number;
}

const HOLDERS = new Map<string, [number, number]>([[":host", [0, 10]], ["ha-card", [1, 1]], [".header", [1, 10]], ["ha-card.header", [1, 11]], ["div", [2, 1]]]);
const TARGETS = new Map<string, [Part, number]>([
  ["ha-card", ["card", 1]], [".header", ["card", 10]], ["ha-card.header", ["card", 11]],
  [".title", ["title", 10]], ["h1", ["title", 1]], ["h1.title", ["title", 11]],
  [".subtitle", ["subtitle", 10]], ["h2", ["subtitle", 1]], ["h2.subtitle", ["subtitle", 11]],
]);
const TEXT = new Set(["color", "font-family", "font-size", "font-weight", "line-height", "letter-spacing"]);
const NONE = new Set(["none", "0", "0px", "transparent"]);

/** What a selector styles in the title card and its specificity, or null for one that isn't these parts'. */
function target(selector: string): [Part, number] | null {
  const steps = selector.trim().split(/\s+/);
  const found = TARGETS.get(steps[steps.length - 1]);
  if (!found) return null;
  let level = -1;
  let weight = found[1];
  for (const step of steps.slice(0, -1)) {
    const holder = HOLDERS.get(step);
    if (!holder || holder[0] <= level || (found[0] === "card" && holder[0] > 0)) return null;
    level = holder[0];
    weight += holder[1];
  }
  return [found[0], weight];
}

/** Mushroom's own declarations, whose sheet comes after card-mod's. */
function ownWeight(part: Part, name: string): number {
  if (part === "card") {
    return /^(padding|background)/.test(name) || ["box-shadow", "text-align", "display"].includes(name) || (name.startsWith("border") && !name.endsWith("radius")) ? 10 : -1;
  }
  if (name.startsWith("margin") || name === "white-space") return 11;
  return TEXT.has(name) && name !== "font-family" ? 10 : -1;
}

/** Splits a title card's rules into the declarations for its own parts and the rest, which is checked as any card's. */
export function splitTitle(rules: Rule[], selectors: (list: string) => string[]): { own: TitleDecl[]; rest: Rule[] } {
  const own: TitleDecl[] = [];
  const rest: Rule[] = [];
  for (const { selector, decls } of rules) {
    const left: string[] = [];
    for (const raw of selectors(selector)) {
      const found = target(raw);
      if (!found) {
        left.push(raw);
        continue;
      }
      const [part, weight] = found;
      // The rest of the card's own rule (a margin, a position, a variable) works as on any card.
      const passes = (d: Decl) => part === "card" && ownWeight(part, d.name) < 0 && d.name !== "gap" && d.name !== "border-radius";
      own.push(...decls.filter((d) => !passes(d)).map((d) => ({ ...d, part, weight })));
      const others = decls.filter(passes);
      if (others.length > 0) rest.push({ selector: "ha-card", decls: others });
    }
    if (left.length > 0) rest.push({ selector: left.join(","), decls });
  }
  return { own, rest };
}

const LENGTH = /^[+-]?(?:\d+(?:\.\d+)?|\.\d+)(?:px|r?em|%|vw|vh)$/;
const ZERO = /^[+-]?0+(?:\.0+)?$/;

/** Whether CssFluidLength reads this length. */
function readsLength(raw: string, selectors: (list: string) => string[]): boolean {
  const s = raw.trim();
  const fn = s.match(/^(clamp|min|max)\(([\s\S]*)\)$/);
  if (fn) {
    const args = selectors(fn[2]);
    return args.every((a) => readsLength(a, selectors)) && (fn[1] !== "clamp" || args.length === 3);
  }
  return LENGTH.test(s) || ZERO.test(s);
}

const INHERITS = new Set(["inherit", "unset", "currentcolor"]);
const RESETS = new Set(["initial", "revert", "revert-layer"]);

/** Whether Vitro draws this declaration as the browser does (or it does nothing there); `isColor` says what it reads as a color. */
export function drawsTitle(d: TitleDecl, selectors: (list: string) => string[], isColor: (value: string) => boolean): boolean {
  const value = d.value.trim().toLowerCase();
  const reads = (v: string) => readsLength(v, selectors);
  if (!d.important && d.weight <= ownWeight(d.part, d.name)) return true;
  const open = hasCssVar(d.value) || value.includes(TPL);
  if (d.part === "card") {
    if (d.name === "gap" || d.name === "border-radius") return true;
    // A share is of the card's width: the web view works it out.
    if (d.name.startsWith("padding")) return !value.includes("%") && (open || reads(value) || (value.split(/\s+/).length <= 4 && value.split(/\s+/).every(reads)));
    return /^(background|border)/.test(d.name) || d.name === "box-shadow" ? NONE.has(value) : false;
  }
  const number = /^[+-]?(?:\d+\.?\d*|\.\d+)$/.test(value);
  switch (d.name) {
    case "color":
      return open || INHERITS.has(value) || isColor(value);
    case "font-family":
      return !RESETS.has(value);
    case "font-size":
      return open || reads(value);
    case "line-height":
      return open || value === "normal" || number || reads(value);
    case "letter-spacing":
      return open || value === "normal" || (!value.includes("%") && reads(value));
    case "font-weight":
      return open || value === "normal" || value === "bold" || (/^\d+$/.test(value) && Number(value) >= 1 && Number(value) <= 1000);
    case "margin":
      return value === "0" || value === "0px";
    default:
      return has(BENIGN, d.name) || (has(BENIGN_VALUES, d.name) && BENIGN_VALUES[d.name].includes(value));
  }
}
