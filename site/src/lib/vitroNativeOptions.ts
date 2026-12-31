// The strict compat rule, as the Vitro engine checks it (compat/NativeOptions.kt): a card Vitro draws natively claims
// a config only when it draws every option and value in it the way Home Assistant does. What each card supports is
// the engine's own declaration (native-options.json, published in vitro-compat.json as `nativeOptions`); this walks a
// config against it with the engine's rules and words its reasons the same way. The format is documented in
// NativeOptions.kt. A key HA never reads passes, as HA ignores it: `ha-reads.json` (published as `haReads`) lists the
// keys HA's code reads for each built-in card and a view, and a top-level key a spec doesn't list and HA doesn't read
// isn't checked.

import { hasCssVar } from "./vitroCss";
import { cssPaint } from "./vitroCssPaint";
import { cssSheet } from "./vitroCssSheet";
import { dataImageProblem, isDataUri } from "./vitroDataImages";
import { gridPlace, placeInGrid } from "./vitroGridPlaces";

type Spec = unknown;
type Obj = Record<string, unknown>;

export interface NativeOptionsSchema {
  defs: Record<string, Spec>;
  common: Record<string, Spec>;
  cards: Record<string, Spec>;
  view: Spec;
  /** A layout-card view's `layout` and cards, by the view's `type`. */
  viewLayout: Spec;
  ignored: IgnoredOptions;
  /** The lists a Bubble Card sub-button's menu can have, by the kind of entity (BubbleMenu.LISTS): "" for a select's own options. */
  bubbleMenus: Record<string, string[]>;
  autoGridWidthCards?: string[];
  filterSingleCards?: string[];
  /** The cards that take a `theme:` in HA. */
  themedCards?: string[];
  rowConfirmation: { asks: string[]; asksTypes: string[]; customThatDont: string[]; note: string };
  [key: string]: unknown;
}

/** What HA's code reads from each built-in card's config, and a view's: the engine's ha-reads.json. */
export interface HaReads {
  cards: Record<string, string[]>;
  view?: string[];
  [key: string]: unknown;
}

const isObj = (v: unknown): v is Obj => typeof v === "object" && v !== null && !Array.isArray(v);
const has = (o: Obj, k: string) => Object.prototype.hasOwnProperty.call(o, k);

const JINJA_CONTROL_LINE = /^[\x20\t]*\{%[\x20\t]*(?:(?:if|elif)[\x20\t][^{}%\r\n]+|set[\x20\t]+[A-Za-z_][A-Za-z_0-9]*[\x20\t]*=[^{}%\r\n]+|(?:else|endif)[\x20\t]*)%\}[\x20\t]*\r?$/;

/** Values that can be named in a reason: a key, a type, an enum value. Never a path, a URL or an entity id. */
const SAFE = /^[A-Za-z0-9_:+-]{1,48}$/;

/** A number written as text, as all three checkers read one (ASCII whitespace only, matching Java \s; no hex, `NaN`, `Infinity` or `_`). */
const NUMBER = /^[ \t\n\v\f\r]*[-+]?(\d+(?:\.\d*)?|\.\d+)([eE][-+]?\d+)?[ \t\n\v\f\r]*$/;

function shown(value: unknown): string | null {
  if (typeof value === "boolean") return String(value);
  if (typeof value === "number") return String(value).length <= 24 ? String(value) : null;
  if (typeof value === "string" && SAFE.test(value)) return value;
  return null;
}

const join = (path: string, value: string | null) => (value === null ? path : path === "" ? value : `${path}: ${value}`);

/** JSON equality for the scalars a `values` list holds. */
const same = (a: unknown, b: unknown) => a === b;

export class Walk {
  readonly reasons = new Set<string>();
  constructor(
    private readonly schema: NativeOptionsSchema,
    private readonly subject: string,
    /** The keys HA reads from the config's top level, or null when that isn't known. */
    private readonly read: Set<string> | null = null,
    /** Whether nothing reads a key of the object at a path (`ignored`), or null when no card is checked. */
    private readonly ignores: ((path: string, key: string) => boolean) | null = null,
  ) {}

  private fail(path: string, detail: string | null = null, why: string | null = null) {
    const where = path === "" ? "" : ` \`${path}\``;
    this.reasons.add(`${this.subject}${where}${detail !== null ? ` (${detail})` : ""} isn't drawn natively${why !== null ? `: ${why}` : ""}`);
  }

  private resolve(spec: Spec): Spec {
    let s = spec;
    for (let hops = 0; typeof s === "string" && s.startsWith("@"); hops++) {
      const name = s.slice(1);
      if (!has(this.schema.defs, name)) throw new Error(`native-options.json: no def ${name}`);
      if (hops > 16) throw new Error("native-options.json: a def refers to itself");
      s = this.schema.defs[name];
    }
    return s;
  }

  /** Whether `value` passes `spec`, which says why not if it doesn't. */
  private passes(value: unknown, spec: Spec, path: string): boolean {
    const before = this.reasons.size;
    this.check(value, spec, path, null);
    return this.reasons.size === before;
  }

  /** Checks `value` (never null: the caller skips those) against `spec` at `path`. */
  check(value: unknown, rawSpec: Spec, path: string, extra: Obj | null) {
    const spec = this.resolve(rawSpec);
    if (spec === "any") return;
    if (spec === "text") {
      if (typeof value === "object" && value !== null) this.fail(path, "an object or a list");
      return;
    }
    if (!isObj(spec)) throw new Error(`native-options.json: unknown spec ${JSON.stringify(spec)} at ${path}`);
    this.checkObject(value, spec, path, extra);
  }

  /** The first thing in a flat CSS text that `lists` doesn't hold, in the text's order (NativeOptions.Walk.sheetProblem). */
  private sheetProblem(value: unknown, lists: Obj): string | null {
    if (typeof value !== "string") return "not text";
    const rules = cssSheet(value);
    if (typeof rules === "string") return rules;
    const named = (what: string, text: string) => (/^[.:]?[A-Za-z0-9_-]{1,64}$/.test(text) ? `the ${what} \`${text}\`` : `a ${what} Vitro doesn't list`);
    for (const { selectors, declarations } of rules) {
      for (const selector of selectors) {
        const entry = selector === ".bubble-sub-button-*"
          ? undefined
          : has(lists, selector)
            ? lists[selector]
            : /^\.bubble-sub-button-[1-9][0-9]{0,3}$/.test(selector) && has(lists, ".bubble-sub-button-*")
              ? lists[".bubble-sub-button-*"]
              : undefined;
        if (entry === undefined) return named("selector", selector);
        const properties = (this.resolve(entry) as Obj).keys as Obj;
        for (const [name, given] of declarations) {
          if (!has(properties, name)) return named("property", name);
          const walk = new Walk(this.schema, this.subject, null);
          walk.check(given, properties[name], "", null);
          if (walk.reasons.size) return `a value of ${named("property", name)}`;
        }
      }
    }
    return null;
  }

  private checkObject(value: unknown, spec: Obj, path: string, extra: Obj | null) {
    const why = typeof spec.why === "string" && spec.why ? spec.why : null;
    if (has(spec, "gap")) {
      this.fail(path, null, String(spec.gap));
    } else if (has(spec, "values")) {
      if (!(spec.values as unknown[]).some((v) => same(v, value))) this.fail(join(path, shown(value)), null, why);
    } else if (has(spec, "dataImage")) {
      const image = spec.dataImage as Obj;
      if (isDataUri(value)) {
        const problem = dataImageProblem(value, image);
        if (problem !== null) this.fail(path, problem, why);
      } else {
        this.check(value, image.otherwise, path, extra);
      }
    } else if (has(spec, "paint")) {
      const names = new Set((this.resolve("@cssNamedOpaque") as { values: string[] }).values);
      if (typeof value !== "string" || !cssPaint(value, String(spec.paint), names)) this.fail(path, null, why);
    } else if (has(spec, "sheet")) {
      const css = spec.controlLine === "jinja" && typeof value === "string" && value.length <= 4000
        ? value.split("\n").map((line) => JINJA_CONTROL_LINE.test(line) ? "" : line).join("\n")
        : value;
      const problem = this.sheetProblem(css, spec.sheet as Obj);
      if (problem !== null) this.fail(path, problem, why);
    } else if (has(spec, "pattern")) {
      if (typeof value !== "string" || !new RegExp(String(spec.pattern)).test(value)) this.fail(path, null, why);
    } else if (has(spec, "range")) {
      const [min, max] = spec.range as (number | null)[];
      const n = typeof value === "number" ? value : typeof value === "string" && NUMBER.test(value) ? Number(value.trim()) : NaN;
      const ex = Array.isArray(spec.exclusive) ? (spec.exclusive as string[]) : [];
      const ok = Number.isFinite(n) && (spec.numberOnly !== true || typeof value === "number") &&
        (spec.integer !== true || (Number.isInteger(n) && (typeof value !== "string" || /^[+-]?[0-9]+$/.test(value)))) &&
        (min === null || (ex.includes("min") ? n > min : n >= min)) &&
        (max === null || (ex.includes("max") ? n < max : n <= max));
      // Never the value itself: a number that isn't one may be any text of the dashboard's.
      if (!ok) this.fail(path, "not a number in range", why);
    } else if (has(spec, "entity")) {
      const domains = spec.entity as string[];
      const domain = typeof value === "string" && value.includes(".") ? value.slice(0, value.indexOf(".")).trim() : "";
      const ok = domain !== "" && domains.some((d) => d === "*" || d === domain);
      if (ok && /\{\{|\{%|\[\[\[/.test(value as string)) this.fail(path, "this entity", why);
      else if (!ok) this.fail(path, domain !== "" && SAFE.test(domain) ? `a \`${domain}\` entity` : "this entity", why);
    } else if (has(spec, "keys")) {
      if (!isObj(value)) return this.fail(path, "not an object", why);
      const keys = spec.keys as Obj;
      for (const k of (spec.required as string[] | undefined) ?? []) {
        if (value[k] === null || value[k] === undefined) this.fail(path === "" ? k : `${path}.${k}`, "missing", why);
      }
      // `"notNull"`: keys whose null HA reads as a value of its own (NativeOptions.kt), so it isn't drawn.
      const notNull = (spec.notNull as string[] | undefined) ?? [];
      for (const k of Object.keys(value)) {
        const v = value[k];
        if (v === null && notNull.includes(k)) this.fail(path === "" ? k : `${path}.${k}`, "null", why);
        if (v === null || v === undefined) continue;
        const sub = has(keys, k) ? keys[k] : extra && has(extra, k) ? extra[k] : has(spec, "others") ? (spec.others as Spec) : undefined;
        // `"names"`: a key the spec doesn't list passes this itself (NativeOptions.kt).
        const named = has(spec, "names") && !has(keys, k);
        const at = named ? `${path}.*` : path === "" ? k : `${path}.${k}`;
        if (named && !this.passes(k, spec.names as Spec, at)) continue;
        // A top-level key HA never reads: HA ignores it, and so does Vitro.
        if (sub === undefined && path === "" && this.read !== null && !this.read.has(k)) continue;
        if (sub === undefined && this.ignores?.(path, k)) continue;
        if (sub === undefined) this.fail(SAFE.test(k) ? at : join(path, "an option"), null, why);
        else this.check(v, sub, at, null);
      }
    } else if (has(spec, "list")) {
      if (Array.isArray(value)) value.forEach((item, i) => item !== null && item !== undefined && this.check(item, spec.list, `${path}[${i}]`, null));
      // `"array": true`: the card itself expects a list, so a single value isn't drawn (NativeOptions.kt).
      else if (spec.array === true) this.fail(join(path, "not a list"), null, why);
      else this.check(value, spec.list, path, null);
    } else if (has(spec, "anyOf")) {
      const options = spec.anyOf as Spec[];
      const tries = options.map((o) => {
        const w = new Walk(this.schema, this.subject, this.read, this.ignores);
        w.check(value, o, path, extra);
        return w;
      });
      if (tries.some((w) => w.reasons.size === 0)) return;
      // The option meant for this shape of value says best what's wrong with it.
      const fit = options.findIndex((o) => this.fits(value, o));
      for (const r of tries[fit >= 0 ? fit : 0].reasons) this.reasons.add(r);
    } else if (has(spec, "by")) {
      if (!isObj(value)) return this.fail(path, "not an object", why);
      const field = String(spec.by);
      const raw = value[field];
      let picked = raw === null || raw === undefined ? (typeof spec.default === "string" ? spec.default : "") : typeof raw === "object" ? JSON.stringify(raw) : String(raw);
      const cases = spec.cases as Obj;
      // `"own"`: a row type that names the one the entity's domain gets anyway is the default (NativeOptions.kt).
      const own = has(spec, "own") ? (spec.own as Obj) : {};
      const domain = typeof value.entity === "string" && value.entity.includes(".") ? value.entity.slice(0, value.entity.indexOf(".")).trim() : "";
      if (!has(cases, picked) && has(own, domain) && picked === `${own[domain]}-entity`) picked = String(spec.default);
      if (!has(cases, picked)) this.fail(join(path === "" ? field : `${path}.${field}`, shown(picked)), null, why);
      else this.check(value, cases[picked], path, extra);
    } else {
      throw new Error(`native-options.json: unknown spec ${JSON.stringify(spec)} at ${path}`);
    }
  }

  /** Whether `spec` is meant for a value shaped like `value` (an object, a list, or a scalar). */
  private fits(value: unknown, spec: Spec): boolean {
    const s = this.resolve(spec);
    const scalar = typeof value !== "object" || value === null;
    if (s === "any") return true;
    if (s === "text") return scalar;
    if (!isObj(s)) return false;
    if (has(s, "keys") || has(s, "by")) return isObj(value);
    if (has(s, "list")) return Array.isArray(value);
    if (has(s, "anyOf")) return (s.anyOf as Spec[]).some((o) => this.fits(value, o));
    if (has(s, "dataImage")) return isDataUri(value) || this.fits(value, (s.dataImage as Obj).otherwise);
    return scalar;
  }
}

/** What `ignored` in native-options.json holds: the keys nothing reads, each with its proof. */
export interface IgnoredOptions {
  anyCard: Record<string, string>;
  anyCardExcept: string[];
  haActions: Record<string, string>;
  haActionsCustom?: Record<string, string>;
  cards: Record<string, Record<string, string>>;
}

/** A template that names `config`, or runs another that may: one it includes or extends gets the context, an import on request. */
const CONFIG_READER = /config|include|extends|with\s+context/;

const readsConfig = (template: unknown): boolean => typeof template === "string" && CONFIG_READER.test(template);

const ACTION_ENTITY_KEYS = ["entity", "camera_image", "image_entity"];
const ACTION_KEYS = ["tap_action", "hold_action", "double_tap_action"];

/** Whether nothing reads a key of `card`, a `type` card's config, at a path in it (IgnoredKeys.kt). */
function ignoredKeys(list: IgnoredOptions, type: string, card: Obj): (path: string, key: string) => boolean {
  const own = has(list.cards, type) ? list.cards[type] : {};
  const anywhere = !list.anyCardExcept.includes(type);
  // A markdown card's template is given its whole config, and its actions the entity keys handleAction reads.
  const markdown = (key: string) =>
    has(own, "*") && !readsConfig(card.content) && (!ACTION_ENTITY_KEYS.includes(key) || !ACTION_KEYS.some((a) => has(card, a)));
  return (path, key) => {
    const parent = path.replace(/\[\d+\]/g, "[]");
    if (has(own, parent === "" ? key : `${parent}.${key}`)) return true;
    if (parent === "") return (anywhere && has(list.anyCard, key)) || markdown(key);
    const haActionCard = !type.startsWith("custom:") || (list.haActionsCustom != null && has(list.haActionsCustom, type));
    return haActionCard && parent.endsWith("_action") && has(list.haActions, key);
  };
}

/** A note for each row of an entities card with a `confirmation` that HA doesn't ask for (IgnoredKeys.confirmationNotes). */
export function confirmationNotes(schema: NativeOptionsSchema, card: Obj): string[] {
  const { asks, asksTypes, customThatDont, note } = schema.rowConfirmation;
  const notes: string[] = [];
  const check = (row: unknown, at: string) => {
    if (!isObj(row)) return;
    if (row.type === "conditional") check(row.row, `${at}.row`);
    const domain = typeof row.entity === "string" ? row.entity.split(".")[0] : "";
    const type = typeof row.type === "string" ? row.type : "";
    if (type === "" ? asks.includes(domain) : type.startsWith("custom:") ? !customThatDont.includes(type) : asksTypes.includes(type)) return;
    if (row.confirmation) notes.push(`\`${at}\`: ${note}`);
  };
  if (Array.isArray(card.entities)) card.entities.forEach((row, i) => check(row, `entities[${i}]`));
  return notes;
}

const GRID_LAYOUT_TYPES = new Set(["grid-layout", "custom:grid-layout", "grid", "custom:grid"]);

function parseAreaInfo(raw: unknown): [number, Set<string>, string[][]] | null {
  if (typeof raw !== "string") return null;
  const s = raw.trim();
  if (!s || s === "none") return null;
  const rows: string[][] = [];
  const re = /"([^"]*)"|'([^']*)'/g;
  for (const m of s.matchAll(re)) {
    const tokens = (m[1] ?? m[2] ?? "").trim().split(/[ \t\r\n\f]+/).filter(Boolean);
    rows.push(tokens);
  }
  if (!rows.length || rows.some((r) => !r.length) || s.replace(re, "").trim()) return null;
  const cols = rows[0].length;
  if (rows.some((r) => r.length !== cols)) return null;
  const names = new Set<string>();
  const allNames = new Set(rows.flat());
  for (const name of allNames) {
    if (/^\.+$/.test(name)) continue;
    let r0 = Infinity, r1 = -1, c0 = Infinity, c1 = -1, count = 0;
    rows.forEach((row, r) => row.forEach((n, c) => {
      if (n === name) { r0 = Math.min(r0, r); r1 = Math.max(r1, r); c0 = Math.min(c0, c); c1 = Math.max(c1, c); count++; }
    }));
    if (count !== (r1 - r0 + 1) * (c1 - c0 + 1)) return null;
    names.add(name);
  }
  return [cols, names, rows];
}

function expandColumnTokens(raw: unknown): string[] {
  if (typeof raw !== "string") return [];
  const split = (s: string) => {
    const parts: string[] = [];
    let cur = "", depth = 0;
    for (const c of s) {
      if (c === "(") { depth++; cur += c; }
      else if (c === ")") { depth--; cur += c; }
      else if (" \t\r\n\f".includes(c) && depth === 0) { if (cur) { parts.push(cur); cur = ""; } }
      else cur += c;
    }
    if (cur) parts.push(cur);
    return parts;
  };
  const out: string[] = [];
  for (const tok of split(raw.trim())) {
    const m = /^repeat\(\s*([1-9]|1[0-9]|2[0-4])\s*,\s*(.+)\)$/.exec(tok);
    if (m) {
      const n = Math.min(24, Math.max(1, Number(m[1])));
      const inner = split(m[2].trim());
      for (let i = 0; i < n; i++) out.push(...inner);
    } else out.push(tok);
  }
  return out;
}

function isAutoGridMeasurable(card: Obj, allowed: Set<string>): boolean {
  const type = typeof card.type === "string" && card.type ? card.type : "entities";
  if (!allowed.has(type)) return false;
  if (type === "entities") return (card.header === undefined || card.header === null) && (card.footer === undefined || card.footer === null);
  if (type === "custom:auto-entities") {
    const inner = isObj(card.card) ? card.card : null;
    if (!inner) return true;
    const itype = typeof inner.type === "string" && inner.type ? inner.type : "entities";
    return itype === "entities" && (inner.header === undefined || inner.header === null) && (inner.footer === undefined || inner.footer === null);
  }
  if (type === "horizontal-stack") {
    if (typeof card.title === "string" && card.title !== "") return false;
    return !Array.isArray(card.cards) || card.cards.every((c) => !isObj(c) || isAutoGridMeasurable(c, allowed));
  }
  return true;
}

function autoGridColumnReason(schema: NativeOptionsSchema, subject: string, layout: unknown, cards: unknown): string | null {
  if (!isObj(layout) || !Array.isArray(cards) || !cards.length) return null;
  // A card that never shows isn't in the grid. One that shows at times counts as if it did.
  const shown = [...cards.keys()].filter((i) => isObj(cards[i]) && !(isObj(cards[i].view_layout) && cards[i].view_layout.show === "never"));
  const cardObjs = shown.map((i) => cards[i] as Obj);
  if (!cardObjs.length) return null;
  const allowed = new Set(schema.autoGridWidthCards ?? []);
  const areas = parseAreaInfo(layout["grid-template-areas"]);
  const colTokens = expandColumnTokens(layout["grid-template-columns"]);
  const areaCols = areas ? areas[0] : 0;
  const totalCols = Math.max(colTokens.length, areaCols);
  const multiAuto = totalCols >= 2 && (colTokens.some((t) => t.toLowerCase() === "auto") || colTokens.length < areaCols);
  if (multiAuto && cardObjs.some((c) => !isAutoGridMeasurable(c, allowed))) {
    return `${subject} \`layout.grid-template-columns\` isn't drawn natively: an \`auto\` column with a card whose width Vitro doesn't measure`;
  }
  const names = areas ? areas[1] : new Set<string>();
  // A column past the template is as wide as its cards, and so is a card that doesn't fill its place across.
  const places = cardObjs.map((c) => gridPlace(c.view_layout));
  for (const [i, { columnStart }] of places.entries()) {
    if (typeof columnStart === "string" && !names.has(columnStart) && !isAutoGridMeasurable(cardObjs[i], allowed)) {
      return `${subject} \`layout.grid-template-areas\` isn't drawn natively: an unknown \`grid-area\` with a card whose width Vitro doesn't measure`;
    }
  }
  const placed = placeInGrid(areas ? areas[2] : null, colTokens.length, expandColumnTokens(layout["grid-template-rows"]).length, places);
  for (const [i, c] of cardObjs.entries()) {
    if (isAutoGridMeasurable(c, allowed)) continue;
    const [, from, , to] = placed.cells[i];
    if (placed.columns > 1 && (from < placed.columnShift || to > placed.columnShift + totalCols))
      return `${subject} \`cards[${shown[i]}].view_layout\` isn't drawn natively: a column past the template, as wide as its cards, with a card whose width Vitro doesn't measure`;
    if (!places[i].fills)
      return `${subject} \`cards[${shown[i]}].view_layout.place-self\` isn't drawn natively: a place that leaves the card as wide as its content, with a card whose width Vitro doesn't measure`;
  }
  return null;
}

/** What a layout-card grid with a `mediaquery` is native on (the engine's LayoutGridRoute.kt decides as the view opens). */
export const GRID_QUERY_NOTE =
  "layout-card: while a `mediaquery` of the grid matches that puts a card Vitro can't measure in a column as wide as the card, the view opens in Home Assistant's frontend";

/** What a layout-card grid one of whose gaps has a `var()` is native on. */
export const GRID_GAP_NOTE =
  "layout-card: if the variable in one of the grid's gaps isn't a length Vitro reads (such as `2vw`), the view opens in Home Assistant's frontend";

/** What a native grid is native on: GRID_QUERY_NOTE when one of its queries sends it to HA's frontend, GRID_GAP_NOTE. */
export function gridNotes(schema: NativeOptionsSchema, layout: unknown, cards: unknown): string[] {
  if (!isObj(layout)) return [];
  // Under a query the script sets its keys after the layout's own (LayoutGrids.now).
  const queries = (isObj(layout.mediaquery) ? Object.values(layout.mediaquery).filter(isObj) : []).map((over) => {
    const read = Object.entries(over).filter(([k]) => k.startsWith("grid") || k === "place-items" || k === "place-content");
    return Object.fromEntries([...Object.entries(layout).filter(([k]) => !read.some(([r]) => r === k)), ...read]);
  });
  const sends = queries.some((now) => autoGridColumnReason(schema, "", now, cards) !== null);
  const gap = [layout, ...queries].some((l) => {
    // The last key to set each gap decides (gridGapKeys).
    const keys = Object.keys(l);
    return ["grid-row-gap", "grid-column-gap"].some((own) => {
      const value = l[keys.findLast((k) => k === own || k === "grid-gap") ?? ""];
      return typeof value === "string" && hasCssVar(value);
    });
  });
  return [...(sends ? [GRID_QUERY_NOTE] : []), ...(gap ? [GRID_GAP_NOTE] : [])];
}

/** A layout-card card's `layout || layout_options`. */
const cardLayout = (card: Obj): Obj | null => (isObj(card.layout) ? card.layout : !card.layout && isObj(card.layout_options) ? card.layout_options : null);

/** gridNotes for a layout-card card that lays its cards out as a grid. */
export function cardGridNotes(schema: NativeOptionsSchema, type: string, card: Obj): string[] {
  const grid = type === "custom:layout-card" && typeof card.layout_type === "string" && GRID_LAYOUT_TYPES.has(card.layout_type);
  return grid ? gridNotes(schema, cardLayout(card), card.cards) : [];
}

/** Why a `type` card's config isn't drawn exactly natively (NativeOptions.cardReasons): empty when it is, or undeclared. */
export function cardOptionReasons(schema: NativeOptionsSchema, type: string, card: Obj, reads?: HaReads): string[] {
  if (!has(schema.cards, type)) return [];
  const read = reads && has(reads.cards, type) ? new Set(reads.cards[type]) : null;
  const w = new Walk(schema, `\`${type}\``, read, ignoredKeys(schema.ignored, type, card));
  w.check(card, schema.cards[type], "", schema.common as Obj);
  if (!w.reasons.size && type === "custom:layout-card" && typeof card.layout_type === "string" && GRID_LAYOUT_TYPES.has(card.layout_type)) {
    const r = autoGridColumnReason(schema, `\`${type}\``, cardLayout(card), card.cards);
    if (r) w.reasons.add(r);
  }
  return [...w.reasons];
}

/** Why `key` of a `type` card isn't drawn, as the declaration's `defs[def]` says it (NativeOptions.gapReason). */
export function gapReason(schema: NativeOptionsSchema, type: string, key: string, def: string): string {
  const w = new Walk(schema, `\`${type}\``, null);
  w.check("", `@${def}`, key, null);
  return [...w.reasons][0];
}

/** Why a view's own config (its keys, sections and badges) isn't drawn exactly natively (NativeOptions.viewReasons). */
export function viewOptionReasons(schema: NativeOptionsSchema, view: Obj, reads?: HaReads): string[] {
  const w = new Walk(schema, "the view", reads?.view ? new Set(reads.view) : null);
  w.check(view, schema.view, "", null);
  w.check(view, schema.viewLayout, "", null);
  if (!w.reasons.size && view.type === "custom:grid-layout") {
    const r = autoGridColumnReason(schema, "the view", view.layout, view.cards);
    if (r) w.reasons.add(r);
  }
  return [...w.reasons];
}
