// custom:button-card in the Vitro compatibility check: the same routing as the engine's ButtonCardCompat.kt, from
// the lists in public/vitro-compat.json. A config with JavaScript templates (`[[[ … ]]]`), cards or HTML in it, or a
// style Vitro doesn't draw goes to a web island; the rest is drawn natively. Dashboard templates
// (`button_card_templates`) are merged first, as button-card merges them.
import manifest from "../../public/vitro-compat.json";
import { hasCssVar, stripCssComments } from "./vitroCss";
import { shadowKind } from "./vitroCssShadow";

type Obj = Record<string, unknown>;
const isObj = (v: unknown): v is Obj => typeof v === "object" && v !== null && !Array.isArray(v);
const BC = manifest.buttonCard;
const STYLE_PROPS: Record<string, string[]> = BC.styleProperties;
const BENIGN_VALUES: Record<string, string[]> = BC.benignValues;

/** JavaScript's own truthiness, as button-card reads its options: "0" is true. */
const truthy = (v: unknown) => !!v;

/** button-card's `mergeDeep`: lists concatenate (one level flattened), objects merge, anything else replaces. */
export function mergeDeep(prev: Obj, obj: Obj): Obj {
  const out: Obj = { ...prev };
  for (const [k, o] of Object.entries(obj)) {
    const p = out[k];
    if (Array.isArray(p) && Array.isArray(o)) out[k] = p.concat(...o);
    else if (isObj(p) && isObj(o)) out[k] = mergeDeep(p, o);
    else out[k] = o;
  }
  return out;
}

/** button-card's `mergeConfig`: `mergeDeep`, but a `name` replaces the one before it, a list or an object too. */
const mergeConfig = (into: Obj, from: Obj): Obj => (from.name === undefined ? mergeDeep(into, from) : { ...mergeDeep(into, from), name: from.name });

/** button-card's `mergeStatesById`. */
export function mergeStatesById(into: unknown, from: unknown): unknown[] {
  const a = Array.isArray(into) ? into : undefined;
  const b = Array.isArray(from) ? from : undefined;
  const id = (s: unknown) => (isObj(s) && truthy(s.id) ? s.id : undefined);
  const out: unknown[] = [];
  for (const s of a ?? []) {
    let local = s;
    for (const f of b ?? []) if (id(f) !== undefined && id(s) !== undefined && id(f) == id(s) && isObj(local) && isObj(f)) local = mergeConfig(local, f);
    out.push(local);
  }
  for (const f of b ?? []) if (!a || !a.some((s) => id(s) !== undefined && id(f) !== undefined && id(s) == id(f))) out.push(f);
  return out;
}

/** [card] with its `template:` merged in, or null when a template is missing (or they loop). */
export function expandTemplates(card: Obj, templates: Obj, depth = 0): Obj | null {
  if (depth > 32) return null;
  const tpl = card.template;
  if (!tpl) return { ...card };
  let result: Obj = {};
  let states: unknown[] | undefined;
  for (const name of Array.isArray(tpl) ? tpl : [tpl]) {
    if (typeof name !== "string" || !isObj(templates[name])) return null;
    const res = expandTemplates(templates[name] as Obj, templates, depth + 1);
    if (!res) return null;
    result = mergeConfig(result, res);
    states = mergeStatesById(states, res.state);
  }
  result = mergeConfig(result, card);
  result.state = mergeStatesById(states, card.state);
  delete result.template;
  return result;
}

/**
 * [value], a dashboard's views, with every button-card's templates merged in before anything reads it, a card nested in the
 * result too (the engine's ButtonCardTemplates.expandDashboard). One inside itself again, or whose template is missing, stays as it is.
 */
export function expandButtonCards(value: unknown, templates: Obj, enclosing: string[] = []): unknown {
  if (Array.isArray(value)) return value.map((v) => expandButtonCards(v, templates, enclosing));
  if (!isObj(value)) return value;
  let card = value;
  if (value.type === "custom:button-card" && value.template) {
    const config = JSON.stringify(value);
    const merged = enclosing.includes(config) || enclosing.length >= 16 ? null : expandTemplates(value, templates);
    if (merged) [card, enclosing] = [merged, [...enclosing, config]];
  }
  return Object.fromEntries(Object.entries(card).map(([k, v]) => [k, expandButtonCards(v, templates, enclosing)]));
}

const JS = /^(\[{3,})([\s\S]*?)(\]{3,})$/;
export const isJs = (s: string) => {
  const m = s.trim().match(JS);
  return !!m && m[1].length === 3 && m[3].length === 3;
};

function jsPaths(v: unknown, path: string, out: string[]) {
  if (typeof v === "string") {
    if (isJs(v)) out.push(path || "(value)");
  } else if (Array.isArray(v)) v.forEach((x, i) => jsPaths(x, `${path}[${i}]`, out));
  else if (isObj(v)) for (const [k, x] of Object.entries(v)) {
    if (!path) {
      if (k === "variables" || k === "triggers_update") continue;
      if (isObj(x) && x.action === "none" && /^(?:icon_)?(?:tap|hold|double_tap|press|release)_action$/.test(k)) {
        // _partialActionEval still reads hold timing even when the action is disabled.
        if (k === "hold_action" || k === "icon_hold_action") {
          jsPaths(x.repeat, `${k}.repeat`, out);
          jsPaths(x.repeat_limit, `${k}.repeat_limit`, out);
        }
        continue;
      }
    }
    jsPaths(x, path ? `${path}.${k}` : k, out);
  }
}

const TAG = /<[a-zA-Z/!]/;
// ButtonCardCompat.kt's UNREAD_REF: a character reference a browser reads and Vitro doesn't.
const UNREAD_REF =
  /&(?!(?:amp|lt|gt|quot|apos|nbsp|deg|#[0-9]+|#[xX][0-9a-fA-F]+);)(?:[a-zA-Z][a-zA-Z0-9]*;|#[0-9]|#[xX][0-9a-fA-F]|[AEIOUYaeiouy]acute|[AEIOUaeiou](?:circ|grave)|[AEIOUaeiouy]uml|[ANOano]tilde|[Aa]ring|[Cc]cedil|[Oo]slash|AElig|aelig|ETH|eth|THORN|thorn|szlig|AMP|COPY|GT|LT|QUOT|REG|acute|amp|brvbar|cedil|cent|copy|curren|deg|divide|frac(?:12|14|34)|gt|iexcl|iquest|laquo|lt|macr|micro|middot|nbsp|not|ord[fm]|para|plusmn|pound|quot|raquo|reg|sect|shy|sup[123]|times|uml|yen)/;
/** Whether a number is a character's (`ButtonCardCompat.decodeEntity`). */
const isCharacter = (ref: string) => {
  const code = /^x/i.test(ref) ? parseInt(ref.slice(1), 16) : Number(ref);
  return (code >= 1 && code <= 0xd7ff) || (code >= 0xe000 && code <= 0x10ffff);
};
const isHtml = (s: string) => TAG.test(s) || UNREAD_REF.test(s) || [...s.matchAll(/&#([0-9]+|[xX][0-9a-fA-F]+);/g)].some((m) => !isCharacter(m[1]));

/** Whether a name-picker name (one part or a list) has HTML in a `text` part. */
const nameHasHtml = (name: unknown) => (Array.isArray(name) ? name : [name]).some((p) => isObj(p) && typeof p.text === "string" && !isJs(p.text) && isHtml(p.text));

const LENGTH = /^[+-]?(\d+\.?\d*|\.\d+)(px|%|em|rem|vw|vh|pt)?$/i;
const isLength = (s: string, auto = false) => (auto && s === "auto") || (LENGTH.test(s) && (/[a-z%]$/i.test(s) || parseFloat(s) === 0));
const isNonNegLength = (s: string, auto = false) => (auto && s === "auto") || (isLength(s) && parseFloat(s) >= 0);
const EXTRA_RADIUS = /^[+-]?(?:\d+(?:\.\d+)?|\.\d+)(?:pc|in|cm|mm|q)$/i;
const isBox = (s: string, auto = false, cardRadius = false) => {
  const p = s.trim().split(/\s+/);
  return p.length >= 1 && p.length <= 4 && p.every((x) => isLength(x, auto) || (cardRadius && EXTRA_RADIUS.test(x)));
};
const ALIGN = new Set(["start", "end", "center", "stretch", "normal", "left", "right", "self-start", "self-end", "flex-start", "flex-end", "baseline", "auto"]);

/** A value the browser takes: no `;`, braces or unbalanced brackets outside quotes (styleMap drops the rest). */
function valid(v: string): boolean {
  let depth = 0;
  let quote = "";
  for (const c of v) {
    if (quote) {
      if (c === quote) quote = "";
      continue;
    }
    if (c === '"' || c === "'") quote = c;
    else if (c === "(") depth++;
    else if (c === ")" && --depth < 0) return false;
    else if (c === ";" || c === "{" || c === "}") return false;
  }
  return depth === 0 && !quote;
}

/** Where a value's first `;` outside quotes and brackets is, or -1 (ButtonCardCss.topLevelSemicolon). */
function topLevelSemicolon(v: string): number {
  let depth = 0;
  let quote = "";
  for (let i = 0; i < v.length; i++) {
    const c = v[i];
    if (quote) {
      if (c === quote) quote = "";
    } else if (c === '"' || c === "'") quote = c;
    else if (c === "(") depth++;
    else if (c === ")") depth--;
    else if (c === ";" && depth <= 0) return i;
  }
  return -1;
}

const URL_ONLY = /^url\(\s*(?:"([^"\\]+)"|'([^'\\]+)'|([^\s"'()\\]+))\s*\)$/i;
/** Whether a value is one picture and nothing else (ButtonCardPicture.url). */
const isPicture = (v: string) => {
  const m = v.match(URL_ONLY);
  return !!m && !(m[1] ?? m[2] ?? m[3]).trim().toLowerCase().startsWith("media-source:");
};
const PICTURE_SIDE = /^(?:auto|0|(?:\d+(?:\.\d+)?|\.\d+)(?:px|%))$/;
const isPictureSize = (v: string) => v === "cover" || v === "contain" || (v.split(/\s+/).length <= 2 && v.split(/\s+/).every((s) => PICTURE_SIDE.test(s)));

/** Whether a card may lay a gradient out by `background-size` or `background-repeat`, in any state (ButtonCardPicture.placesGradient). */
function placesGradient(raw: Obj): boolean {
  const all: [string, string][] = [];
  for (const o of [raw, ...(Array.isArray(raw.state) ? raw.state : [])]) {
    const list = isObj(o) && isObj(o.styles) ? o.styles.card : undefined;
    for (const [k, v] of declarations([list])) all.push([k, v.toLowerCase()]);
  }
  return all.some(([k]) => k === "background-size" || k === "background-repeat") && all.some(([k, v]) => (k === "background" || k === "background-image") && (v.includes("gradient(") || v.includes("var(")));
}

/** Why a declaration can't be drawn natively, or null (ButtonCardCss.problem, by property). */
function problem(part: string, name: string, value: string): string | null {
  const n = name.toLowerCase();
  const v = value.trim().toLowerCase();
  if (n.startsWith("--") || BC.benignProperties.includes(n)) return null;
  if (BENIGN_VALUES[n]?.includes(v)) return null;
  const allowed = STYLE_PROPS[part];
  if (!allowed) return `the \`${part}\` style part`;
  if (n === "align-content" && ["initial", "unset", "inherit", "revert"].includes(v)) return null;
  if (!allowed.includes(n)) return `\`${n}\``;
  if (n === "align-content") {
    return ["start", "flex-start", "center", "end", "flex-end", "normal", "stretch"].includes(v)
      ? null : "`align-content`";
  }
  if (hasCssVar(value)) return null;
  const bad = (() => {
    switch (n) {
      case "border":
        return /\b(dashed|dotted|double|groove|ridge|inset|outset)\b/.test(v);
      case "border-style":
        return !["solid", "none", "hidden"].includes(v);
      case "background":
      case "background-image":
        if (part === "card" && isPicture(value.trim())) return false;
        return v.includes("url(") || v.includes("radial-gradient") || v.includes("conic-gradient");
      case "background-size":
        return !isPictureSize(v);
      case "background-repeat":
        return !["repeat", "no-repeat", "repeat-x", "repeat-y"].includes(v);
      case "box-shadow":
        return shadowKind(v) === "browser";
      case "transform":
        return v !== "none" && !/^translate(x|y)?\([^)]*\)$/.test(v);
      case "animation":
        return v !== "none" && !BC.animations.some((a) => v.split(/\s+/).includes(a));
      case "position":
        return !["absolute", "relative", "static"].includes(v);
      case "display":
        return !["none", "block", "flex", "inline-block", "inline-flex", "grid", "inline"].includes(v);
      case "justify-self":
      case "align-self":
      case "justify-items":
      case "align-items":
        return !ALIGN.has(v);
      case "padding":
      case "padding-top":
      case "padding-right":
      case "padding-bottom":
      case "padding-left":
        return !isBox(v);
      case "border-radius": {
        const axes = part === "card" ? v.split("/") : [v];
        return axes.length > 2 || axes.some((axis) => !isBox(axis, false, part === "card"));
      }
      case "margin":
      case "margin-top":
      case "margin-right":
      case "margin-bottom":
      case "margin-left":
        return !isBox(v, true);
      case "width":
      case "height":
        return !(isNonNegLength(v, true) || v === "fit-content");
      case "min-height":
      case "min-width":
        return !isNonNegLength(v, true);
      case "max-width":
      case "max-height":
        return !(isNonNegLength(v) || v === "none");
      case "top":
      case "right":
      case "bottom":
      case "left":
        return !isLength(v, true);
      default:
        return false;
    }
  })();
  return bad ? `\`${n}: ${value.trim().slice(0, 40)}\`` : null;
}

function checkList(list: unknown, part: string, where: string, out: string[]) {
  if (!truthy(list) || typeof list === "string") return;
  if (!Array.isArray(list)) {
    out.push(`\`${where}\` isn't a list of styles. button-card itself shows an error for this`);
    return;
  }
  const decls = declarations([list]);
  let spills = false;
  for (const e of list) {
    if (!isObj(e)) continue;
    for (const v of Object.values(e)) {
      if (typeof v !== "string" || isJs(v)) continue;
      const text = stripCssComments(v).trim();
      const at = topLevelSemicolon(text);
      if (at >= 0 && /[^;\s]/.test(text.slice(at))) spills = true;
    }
  }
  if (spills) out.push(`\`${where}\` has a value that sets more after its \`;\``);
  for (const [k, v] of decls) {
    if (isJs(v)) continue;
    const p = problem(part, k, v);
    if (p) out.push(`\`${where}\` ${p}`);
  }
}

// Object.assign merges exact keys before styleMap writes the CSS (ButtonCardCss.merged).
function declarations(lists: unknown[]): Map<string, string> {
  const raw = new Map<string, unknown>();
  for (const list of lists) {
    if (Array.isArray(list)) for (const entry of list) if (isObj(entry)) {
      for (const [key, value] of Object.entries(entry)) raw.set(key, value);
    }
  }
  const out = new Map<string, string>();
  for (const [key, value] of raw) {
    if (value === null || value === undefined) continue;
    const name = key.trim();
    if (!name.includes("-") && /^[A-Z]/.test(name)) continue;
    const cssName = name.includes("-") ? name : name.replace(/^(?:webkit|moz|ms|o)(?=[A-Z])|[A-Z]/g, "-$&");
    const k = cssName.startsWith("--") ? cssName : cssName.toLowerCase();
    if (value === "") {
      out.delete(k);
      continue;
    }
    const text = stripCssComments(String(value)).trim();
    const at = topLevelSemicolon(text);
    const css = (at >= 0 && !/[^;\s]/.test(text.slice(at)) ? text.slice(0, at) : text).trim();
    const v = css.replace(/!important$/i, "").trim();
    if (!v || !valid(v)) continue;
    out.set(k, v);
  }
  return out;
}

function checkStyles(styles: unknown, where: string, fields: Obj[], out: string[]) {
  if (!isObj(styles)) return;
  for (const [part, list] of Object.entries(styles)) {
    if (!BC.styleParts.includes(part)) continue;
    if (part === "tooltip" || part === "spinner") {
      if (truthy(list) && typeof list !== "string" && !Array.isArray(list)) {
        out.push(`\`${where}.${part}\` isn't a list of styles. button-card itself shows an error for this`);
      }
      continue;
    }
    if (part === "custom_fields") {
      if (isObj(list)) for (const [f, l] of Object.entries(list)) {
        if (fields.some((o) => o[f] != null)) checkList(l, "custom_field", `${where}.custom_fields.${f}`, out);
      }
      continue;
    }
    checkList(list, part, `${where}.${part}`, out);
  }
}

/** A part's styles as a render merges them: the config's, then a state's over them (ButtonCardCss.part). */
function partStyles(config: Obj, state: Obj | null, part: string, field?: string): Map<string, string> {
  const lists = [config, state].map((o) => {
    const styles = o && isObj(o.styles) ? o.styles : {};
    return field === undefined ? styles[part] : isObj(styles.custom_fields) ? styles.custom_fields[field] : undefined;
  });
  if (field !== undefined && lists[1] !== undefined && !Array.isArray(lists[1])) return new Map();
  const out = declarations(lists);
  for (const [k, value] of out) out.set(k, value.toLowerCase());
  return out;
}

/** Texts over several lines that Vitro doesn't draw as the browser does (ButtonCardCompat.checkWrappedTexts). */
function checkWrappedTexts(raw: Obj, out: string[]) {
  const align = (s: Map<string, string>) => (["inherit", "unset", "revert"].includes(s.get("text-align") ?? "") ? undefined : s.get("text-align"));
  const fieldsOf = (o: Obj | null) => (o && isObj(o.styles) && isObj(o.styles.custom_fields) ? Object.keys(o.styles.custom_fields) : []);
  for (const state of [null, ...(Array.isArray(raw.state) ? raw.state.filter(isObj) : [])]) {
    const grid = align(partStyles(raw, state, "grid"));
    const texts = ["name", "state", "label"].map((p) => [p, partStyles(raw, state, p)] as const);
    for (const f of new Set([...fieldsOf(raw), ...fieldsOf(state)])) texts.push(["custom_fields", partStyles(raw, state, "custom_fields", f)]);
    for (const [part, s] of texts) {
      if (["nowrap", "pre"].includes(s.get("white-space") ?? "nowrap")) continue;
      if ((align(s) ?? grid) === "justify") out.push(`\`styles.${part}\` justifies a text that wraps`);
      if (["flex", "inline-flex"].includes(s.get("display") ?? "")) out.push(`\`styles.${part}\` wraps a text in a flex box`);
    }
  }
}

const CELL_BOX_KEYS = ["padding", "padding-top", "padding-right", "padding-bottom", "padding-left", "max-width", "max-height"];

function uniformCellRadius(br: string, cell: Map<string, string>): boolean {
  if (/var\(/i.test(br) || br.includes("/")) return false;
  const tokens = br.trim().toLowerCase().split(/\s+/).filter(Boolean);
  if (tokens.length === 0) return true;
  if (tokens.every((t) => parseFloat(t) === 0)) return true;
  if (tokens.every((t) => t === tokens[0] && !t.endsWith("%"))) return true;
  if (tokens.length === 1 && tokens[0].endsWith("%")) {
    const w = cell.get("width") ?? "";
    const h = cell.get("height") ?? "";
    if (w && w === h && isLength(w) && !w.endsWith("%") && parseFloat(w) > 0 && !CELL_BOX_KEYS.some((k) => cell.has(k))) return true;
  }
  return false;
}

const CELL_SPILLS = ["visible", "initial", "unset", "inherit", "revert"];

/** Rotating icon/picture inside an `#img-cell` with non-uniform rounded corners (ButtonCardCompat.checkRotatingRoundedCell). */
function checkRotatingRoundedCell(raw: Obj, out: string[]) {
  const rotates = (anim: string | undefined, fallback: boolean) =>
    anim !== undefined ? hasCssVar(anim) || anim.split(/\s+/).includes("rotating") : fallback;
  for (const state of [null, ...(Array.isArray(raw.state) ? raw.state.filter(isObj) : [])]) {
    const iconAnim = partStyles(raw, state, "icon").get("animation");
    const picAnim = partStyles(raw, state, "entity_picture").get("animation") ?? iconAnim;
    const rotateVal = state && "rotate" in state ? state.rotate : raw.rotate;
    const rotate = truthy(rotateVal);
    if (!rotates(iconAnim, rotate) && !rotates(picAnim, rotate)) continue;
    const cell = partStyles(raw, state, "img_cell");
    const br = cell.get("border-radius");
    if (!br) continue;
    if (CELL_SPILLS.includes(cell.get("overflow") ?? "")) continue;
    if (!uniformCellRadius(br, cell)) {
      out.push("`styles.img_cell` rounds a rotating icon or picture with non-uniform corners");
      return;
    }
  }
}

function checkFields(o: Obj, where: string, out: string[]) {
  if (!isObj(o.custom_fields)) return;
  for (const [k, v] of Object.entries(o.custom_fields)) {
    if (isObj(v)) out.push(v.card ? `\`${where}.${k}\` holds a card` : `\`${where}.${k}\` isn't text`);
    else if (Array.isArray(v)) out.push(`\`${where}.${k}\` isn't text`);
    else if (typeof v === "string" && !isJs(v) && isHtml(v)) out.push(`\`${where}.${k}\` holds HTML`);
    if (!/^[a-zA-Z_][\w-]*$/.test(k)) out.push(`\`${where}.${k}\` isn't a grid area name`);
  }
}

const aspectRatio = (v: unknown) => {
  if (typeof v === "number") return v > 0;
  if (typeof v !== "string") return false;
  const s = v.trim();
  if (s && !isNaN(Number(s))) return Number(s) > 0;
  const p = s.split("/");
  return p.length === 2 && Number(p[0]) > 0 && Number(p[1]) > 0;
};

/** Whether the dashboard sets `button_card_templates_url` (`button-card.ts:1755`). */
export function hasButtonCardTemplateUrls(value: unknown): boolean {
  if (typeof value === "string") return value.trim().length > 0;
  return Array.isArray(value) && value.some((u) => typeof u === "string" && u.trim().length > 0);
}

/**
 * Why Vitro sends this button-card to an island, empty when it draws it natively. [templates] is the dashboard's
 * `button_card_templates`, and [hasTemplatesUrl] is whether the dashboard sets `button_card_templates_url`.
 */
export function buttonCardReasons(card: Obj, templates: Obj, hasTemplatesUrl = false): string[] {
  const out: string[] = [];
  const raw = card.template ? expandTemplates(card, templates) : card;
  if (!raw) {
    return [
      hasTemplatesUrl
        ? `template \`${String(card.template)}\` isn't in \`button_card_templates\` (Vitro doesn't read \`button_card_templates_url\`, so copy it there)`
        : `template \`${String(card.template)}\` isn't in the dashboard's \`button_card_templates\``,
    ];
  }
  const js: string[] = [];
  jsPaths(raw, "", js);
  if (js.length) out.push(`JavaScript templates (\`[[[ ]]]\`) in ${js.slice(0, 3).map((p) => `\`${p}\``).join(", ")}`);
  if (isObj(raw.variables) && Object.values(raw.variables).some((v) => isObj(v) && !!v.force_eval)) out.push("variables with `force_eval`");
  for (const key of BC.unsupportedOptions) {
    if (!(key in raw)) continue;
    const v = raw[key];
    const on = key.endsWith("_action") ? (isObj(v) ? !!v.action && v.action !== "none" : typeof v === "string" && !!v) : truthy(v);
    if (on) out.push(`\`${key}:\` isn't drawn natively`);
  }
  // button-card counts a timer down every second, which Vitro doesn't draw: only when no `state_display` replaces it.
  // `show_state` as button-card reads it (plain JavaScript truthiness: the string "0" shows the state), as the engine does.
  if (typeof raw.entity === "string" && raw.entity.split(".")[0] === "timer" && !!raw.show_state && !(typeof raw.state_display === "string" && raw.state_display))
    out.push("`show_state:` on a timer (its countdown) isn't drawn natively");
  if (raw.layout !== undefined && raw.layout !== null && !BC.layouts.includes(String(raw.layout))) out.push(`\`layout: ${String(raw.layout)}\` isn't drawn natively`);
  if (raw.aspect_ratio !== undefined && raw.aspect_ratio !== null && raw.aspect_ratio !== "" && !aspectRatio(raw.aspect_ratio)) out.push("an `aspect_ratio` Vitro doesn't read");
  if (raw.size !== undefined && raw.size !== null && !(typeof raw.size === "string" && isLength(raw.size.trim().toLowerCase(), true))) out.push("a `size` Vitro doesn't read");
  if (typeof raw.entity_picture === "string" && raw.entity_picture.startsWith("media-source://")) out.push("an `entity_picture` from the media browser");
  for (const k of ["name", "label", "state_display"]) if (typeof raw[k] === "string" && !isJs(raw[k] as string) && isHtml(raw[k] as string)) out.push(`\`${k}\` holds HTML`);
  if (nameHasHtml(raw.name)) out.push("`name` holds HTML");
  for (const k of ["tap_action", "hold_action", "double_tap_action"]) {
    const a = raw[k];
    if (!isObj(a) || !a.action || a.action === "none") continue;
    if (!BC.actions.includes(String(a.action))) out.push(`\`${k}: ${String(a.action)}\` isn't run natively`);
    for (const f of BC.unsupportedActionFields) if (truthy(a[f])) out.push(`\`${k}.${f}\` isn't run natively`);
    if (isObj(a.confirmation) && "exemptions" in a.confirmation) out.push(`\`${k}.confirmation.exemptions\` isn't run natively`);
  }
  if (isObj(raw.confirmation) && "exemptions" in raw.confirmation) out.push("`confirmation.exemptions` isn't run natively");
  if (isObj(raw.lock) && raw.lock.unlock !== undefined && !["tap", "hold", "double_tap"].includes(String(raw.lock.unlock))) out.push("a `lock.unlock` Vitro doesn't run");
  checkFields(raw, "custom_fields", out);
  const fields = [raw, ...(Array.isArray(raw.state) ? raw.state.filter(isObj) : [])].map((o) => o.custom_fields).filter(isObj);
  checkStyles(raw.styles, "styles", fields, out);
  checkWrappedTexts(raw, out);
  checkRotatingRoundedCell(raw, out);
  if (placesGradient(raw)) out.push("`styles.card` lays out a gradient");
  if (raw.state !== undefined && raw.state !== null) {
    if (!Array.isArray(raw.state)) out.push("`state:` isn't a list");
    else
      raw.state.forEach((s, i) => {
        if (!isObj(s)) return;
        const op = typeof s.operator === "string" ? s.operator : "";
        if (op && !["==", "<=", "<", ">=", ">", "!=", "regex", "template", "default"].includes(op)) out.push(`state operator \`${op}\``);
        // Without JavaScript, `operator: template` matches every state in button-card.
        if (op === "template" && truthy(s.value) && !(typeof s.value === "string" && isJs(s.value))) out.push(`\`state[${i}].operator: template\` without JavaScript`);
        if (truthy(s.spinner) && !(typeof s.spinner === "string" && isJs(s.spinner))) out.push(`\`state[${i}].spinner\` isn't drawn natively`);
        for (const k of ["name", "label", "state_display"]) if (typeof s[k] === "string" && !isJs(s[k] as string) && isHtml(s[k] as string)) out.push(`\`state[${i}].${k}\` holds HTML`);
        if (nameHasHtml(s.name)) out.push(`\`state[${i}].name\` holds HTML`);
        checkFields(s, `state[${i}].custom_fields`, out);
        checkStyles(s.styles, `state[${i}].styles`, fields, out);
      });
  }
  return out;
}
