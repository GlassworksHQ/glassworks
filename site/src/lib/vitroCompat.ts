// Vitro dashboard compatibility check, 100% client-side. Nothing here touches the network: the
// caller hands in the dashboard text and gets a verdict back. It routes each card the way the Vitro
// engine does (compat/CardCompat.kt and CompatReport.kt), with every card's script and card-mod
// assumed installed, as the engine's own offline checker assumes. The lists come from
// public/vitro-compat.json (also served at /vitro-compat.json), which a test keeps equal to
// VitroSupport.kt in the engine and to the audit script's lists.
import { cssPaint } from "./vitroCssPaint";
import manifest from "../../public/vitro-compat.json";
import { buttonCardReasons, expandButtonCards, hasButtonCardTemplateUrls } from "./vitroButtonCard";
import { cssCustomPropertyName, cssDeclaredVarNames, cssVarNames, findCssVarClose, findCssVarComma, hasCssVar, indexOfCssVar, isKotlinWhitespace, splitTopLevel, startsWithCssVar, stripCssComments } from "./vitroCss";
import { shadowKind } from "./vitroCssShadow";
import { drawsTextShadow, textApart } from "./vitroTextShadow";
import { clockDateHasNoWidth, clockDatePart, clockDateSettles, clockDateUndrawn, cardMarginUndrawn } from "./vitroClockDate";
import type { Filled } from "./vitroTemplate";
import { SIDE_BORDER_PROBLEM, readableSideBorder } from "./vitroSideBorders";
import { TITLE_CARD, drawsTitle, findsNothing, isMushroomCard, noEffect, ownClasses, pathFindsNothing, splitTitle } from "./vitroMushroom";
import { type HaReads, type NativeOptionsSchema, Walk, cardGridNotes, cardOptionReasons, confirmationNotes, gapReason, gridNotes, viewOptionReasons } from "./vitroNativeOptions";

export { stripCssComments };

export const VITRO_COMPAT = manifest;

const CORE = new Set<string>(manifest.nativeCoreTypes);
const HA_ONLY = new Set<string>(manifest.haOnlyCoreTypes);
/** A type HA has no card for: it draws its error card, and so does Vitro (VitroSupport.isUnknownBuiltIn). */
const isUnknownBuiltIn = (type: string) => type !== "" && !type.startsWith("custom:") && !CORE.has(type) && !HA_ONLY.has(type);
const HACS = new Set<string>(manifest.nativeHacsTypes);
const CONTAINERS = new Set<string>(manifest.containerTypes);
/** Containers whose children are their `cards:` list (LovelaceParser.CARDS_FIELD_TYPES): all but `conditional` and `custom:mod-card`. */
const CARDS_FIELD = new Set<string>(manifest.containerTypes.filter((t) => t !== "conditional" && t !== "custom:mod-card"));
const STACK_TYPES = new Set<string>(manifest.stackTypes);
/** What each native card draws exactly as HA does: the engine's native-options.json (vitroNativeOptions.ts). */
const NATIVE_OPTIONS = manifest.nativeOptions as unknown as NativeOptionsSchema;
/** What HA's code reads from each built-in card and a view, so a key HA ignores passes: the engine's ha-reads.json. */
const HA_READS = manifest.haReads as unknown as HaReads;
const SWIPE_PARAMETERS = new Set<string>(manifest.swipeCardParameters);
/** The dashboard's `button_card_templates` and `button_card_templates_url` (set by auditDashboard). */
let buttonCardTemplates: Record<string, unknown> = {};
let buttonCardTemplatesUrl = false;
const CARD_MOD_SHEETS: Record<string, string[]> = manifest.cardModSheets;
const CARD_MOD_OTHER_KEYS: Record<string, string> = manifest.cardModOtherKeys;
const CARD_MOD_NOT_APPLIED: Record<string, string> = manifest.cardModNotApplied;
const FONT_SIZE_TYPES = new Set<string>(manifest.fontSizeTypes);
const CARD_PROPERTIES = new Set<string>(manifest.cardProperties);
const TEXT_SHADOW_TYPES = new Set<string>(manifest.textShadowTypes);
const CARD_FONT_PROPERTIES = new Set<string>(manifest.cardFontProperties);
const CARD_SIDE_BORDER_PROPERTIES = new Set<string>(manifest.cardSideBorderProperties);
const NO_SIDE_BORDER_TYPES = new Set<string>(manifest.noSideBorderTypes);
/** VitroSupport.drawsSideBorders: the cards whose content sits inside their border (including custom:mod-card). */
const drawsSideBorders = (type: string) => (CORE.has(type) && !NO_SIDE_BORDER_TYPES.has(type)) || type === "custom:mod-card" || isMushroomCard(type);
const STACK_PROPERTIES = new Set<string>(manifest.stackProperties);
const CARD_VARIABLES = new Set<string>(manifest.cardVariables);
const CARD_VARIABLE_READERS: Record<string, string[]> = manifest.cardVariableReaders;
const CASCADE_PROPERTIES = new Set<string>(manifest.cascadeProperties);
const MARKDOWN_DISPLAY = new Set<string>(manifest.markdownDisplay);
const PSEUDO_CLASSES = new Set<string>(manifest.pseudoClasses);
const BENIGN_PSEUDO_CLASSES: Record<string, string> = manifest.benignPseudoClasses;
const BENIGN_PSEUDO_ELEMENTS: Record<string, string> = manifest.benignPseudoElements;
const BENIGN_PROPERTIES: Record<string, string> = manifest.benignProperties;
const BENIGN_VALUES: Record<string, string[]> = manifest.benignValues;
const LIVE_SURFACE_CLASSES: Record<string, string[]> = manifest.liveSurfaceClasses;
const KNOWN_GAPS: Record<string, string> = manifest.knownGaps;
const UNDRAWN_MARKDOWN_TAGS: Record<string, string> = manifest.undrawnMarkdownTags;

// ---------------------------------------------------------------------------------------------
// A small YAML reader for Lovelace: block maps and lists, flow [..] and {..}, plain and quoted
// scalars, | and > block scalars, comments, anchors (&a, *a, <<), and the first document only.
// ---------------------------------------------------------------------------------------------

export class YamlError extends Error {
  constructor(message: string, readonly line: number) {
    super(`YAML line ${line}: ${message}`);
  }
}

/** Something Home Assistant puts in that the text doesn't have: `!include card.yaml`, `!secret url`, a template's `_global.room`. */
export interface Unchecked {
  what: string;
  /** Its line, unless the text was filled in from a template first. */
  line?: number;
}

/** A Home Assistant tag that stands for something the text doesn't have. `!file` only adds the time to a path. */
const TAG = /^!(?!!|file(\s|$))\S/;
const FILE_TAG = /^!file\s+/;

type Json = null | boolean | number | string | Json[] | { [key: string]: Json };

interface Row {
  indent: number;
  text: string; // comment stripped and trimmed; may be rewritten for "- key: value" items
  raw: string;
  no: number;
}

/** Cut a trailing ` # comment` that isn't inside quotes. */
function stripComment(s: string): string {
  let quote = "";
  for (let i = 0; i < s.length; i++) {
    const c = s[i];
    if (quote) {
      if (c === "\\" && quote === '"') i++;
      else if (c === quote) {
        if (quote === "'" && s[i + 1] === "'") i++;
        else quote = "";
      }
    } else if ((c === '"' || c === "'") && (i === 0 || /[\s[{,:-]/.test(s[i - 1]))) {
      quote = c;
    } else if (c === "#" && (i === 0 || /\s/.test(s[i - 1]))) {
      return s.slice(0, i).trimEnd();
    }
  }
  return s.trimEnd();
}

/** Index of the `:` that ends a block-map key, or -1 when the text isn't a `key: value` line. */
function keyColon(text: string): number {
  const first = text[0];
  if (first === "[" || first === "{" || first === "|" || first === ">" || first === "*" || first === "!") return -1;
  let i = 0;
  if (first === '"' || first === "'") {
    for (i = 1; i < text.length; i++) {
      if (first === '"' && text[i] === "\\") i++;
      else if (text[i] === first) {
        if (first === "'" && text[i + 1] === "'") i++;
        else break;
      }
    }
    i++;
    while (text[i] === " ") i++;
    return text[i] === ":" && (i + 1 === text.length || text[i + 1] === " ") ? i : -1;
  }
  for (; i < text.length; i++) {
    if (text[i] === ":" && (i + 1 === text.length || text[i + 1] === " ")) return i;
  }
  return -1;
}

function unquote(s: string, line: number): string {
  const q = s[0];
  const body = s.slice(1, -1);
  if (q === "'") return body.replace(/''/g, "'");
  return body.replace(/\\(u[0-9a-fA-F]{4}|x[0-9a-fA-F]{2}|.)/g, (_m, e: string) => {
    if (e[0] === "u" || e[0] === "x") return String.fromCharCode(parseInt(e.slice(1), 16));
    const map: Record<string, string> = { n: "\n", t: "\t", r: "\r", "0": "\0", '"': '"', "\\": "\\", "/": "/", " ": " " };
    if (e in map) return map[e];
    throw new YamlError(`unknown escape \\${e}`, line);
  });
}

function scalar(s: string, line: number): Json {
  const t = s.trim();
  if (t === "") return null;
  if ((t[0] === '"' || t[0] === "'") && t.length >= 2 && t[t.length - 1] === t[0]) return unquote(t, line);
  if (/^(~|null|Null|NULL)$/.test(t)) return null;
  if (/^(true|True|TRUE)$/.test(t)) return true;
  if (/^(false|False|FALSE)$/.test(t)) return false;
  if (/^[-+]?(\d+\.?\d*|\.\d+)([eE][-+]?\d+)?$/.test(t)) return Number(t);
  return t;
}

/** Reads one flow collection or scalar from `s`, starting at `pos`. */
function flow(s: string, pos: { i: number }, line: number, tags: Unchecked[]): Json {
  const skip = () => {
    while (pos.i < s.length && /\s/.test(s[pos.i])) pos.i++;
  };
  skip();
  const c = s[pos.i];
  if (c === "[") {
    pos.i++;
    const out: Json[] = [];
    for (;;) {
      skip();
      if (pos.i >= s.length) throw new YamlError("unterminated [ list", line);
      if (s[pos.i] === "]") {
        pos.i++;
        return out;
      }
      out.push(flow(s, pos, line, tags));
      skip();
      if (s[pos.i] === ",") pos.i++;
      else if (s[pos.i] !== "]") throw new YamlError("expected , or ] in a flow list", line);
    }
  }
  if (c === "{") {
    pos.i++;
    const out: { [k: string]: Json } = {};
    for (;;) {
      skip();
      if (pos.i >= s.length) throw new YamlError("unterminated { map", line);
      if (s[pos.i] === "}") {
        pos.i++;
        return out;
      }
      const key = flowScalar(s, pos, line, true);
      skip();
      let value: Json = null;
      if (s[pos.i] === ":") {
        pos.i++;
        skip();
        if (s[pos.i] !== "," && s[pos.i] !== "}") value = flow(s, pos, line, tags);
      }
      out[String(key)] = value;
      skip();
      if (s[pos.i] === ",") pos.i++;
      else if (s[pos.i] !== "}") throw new YamlError("expected , or } in a flow map", line);
    }
  }
  // `!file` only adds the time to a path: the path is what the card gets
  const file = s.slice(pos.i).match(FILE_TAG);
  if (file) {
    pos.i += file[0].length;
    return flow(s, pos, line, tags);
  }
  const start = pos.i;
  const value = flowScalar(s, pos, line, false);
  // only a word written without quotes is a tag
  if (typeof value !== "string" || !TAG.test(s.slice(start))) return value;
  const what = value.slice(0, 80);
  tags.push({ what, line: line + s.slice(0, start).split("\n").length - 1 });
  return what;
}

/** A scalar written over several lines, on one. */
const folded = (s: string) => s.replace(/\s*\n\s*/g, " ");

function flowScalar(s: string, pos: { i: number }, line: number, isKey: boolean): Json {
  const start = pos.i;
  const q = s[start];
  if (q === '"' || q === "'") {
    let i = start + 1;
    for (; i < s.length; i++) {
      if (q === '"' && s[i] === "\\") i++;
      else if (s[i] === q) {
        if (q === "'" && s[i + 1] === "'") i++;
        else break;
      }
    }
    if (i >= s.length) throw new YamlError("unterminated quoted string", line);
    pos.i = i + 1;
    return unquote(folded(s.slice(start, i + 1)), line);
  }
  let i = start;
  while (i < s.length) {
    const ch = s[i];
    if (ch === "," || ch === "]" || ch === "}") break;
    if (isKey && ch === ":" && (/\s/.test(s[i + 1] ?? "") || s[i + 1] === "," || s[i + 1] === "}" || i + 1 === s.length)) break;
    i++;
  }
  pos.i = i;
  const raw = folded(s.slice(start, i));
  // An alias inside [ ] or { } (a value, a map key, or either side of an implicit pair) would read as the text
  // "*name": refuse it instead.
  if (/(^|:\s+)\*[^\s,\]}]+(\s|$)/.test(raw.trim())) {
    throw new YamlError(`alias ${raw.trim()} inside a flow collection isn't supported; use a block list`, line);
  }
  // `[type: custom:button-card]` is a list holding a one-pair map in YAML, not the text "type: …": read as a string
  // it would hide the card from the audit (a PASS for a custom card), so refuse it.
  if (!isKey && /:(\s|$)/.test(raw.trim())) {
    throw new YamlError(`a key: value pair inside [ ] (${raw.trim().split(":")[0]}) isn't supported; write it as {key: value} or a block list`, line);
  }
  return isKey ? raw.trim() : scalar(raw, line);
}

/** True while a flow collection or quote is still open in `s`. */
function isOpen(s: string): boolean {
  let depth = 0;
  let quote = "";
  for (let i = 0; i < s.length; i++) {
    const c = s[i];
    if (quote) {
      if (c === "\\" && quote === '"') i++;
      else if (c === quote) quote = "";
    } else if ((c === '"' || c === "'") && (i === 0 || /[\s[{,:]/.test(s[i - 1]))) quote = c;
    else if (c === "[" || c === "{") depth++;
    else if (c === "]" || c === "}") depth--;
  }
  return depth > 0 || quote !== "";
}

class Reader {
  private rows: Row[] = [];
  private raws: string[];
  private p = 0; // next raw line
  private anchors = new Map<string, Json>();
  /** The tags that stand for something the text doesn't have. Their values stay the text they're written with. */
  readonly tags: Unchecked[] = [];

  constructor(source: string) {
    this.raws = source.replace(/^﻿/, "").split(/\r?\n/);
  }

  /** The next non-blank, non-comment row at or after the cursor, without consuming it. */
  private peek(): Row | null {
    while (this.p < this.raws.length) {
      const raw = this.raws[this.p];
      const no = this.p + 1;
      const trimmed = raw.trim();
      if (trimmed === "" || trimmed[0] === "#") {
        this.p++;
        continue;
      }
      const lead = raw.match(/^[ \t]*/)![0];
      if (lead.includes("\t")) throw new YamlError("tabs can't indent YAML, use spaces", no);
      if (lead.length === 0 && (/^---(\s|$)/.test(raw) || /^\.\.\.(\s|$)/.test(raw))) return null; // document marker
      const cached = this.rows[this.p];
      if (cached) return cached;
      const row: Row = { indent: lead.length, text: stripComment(trimmed), raw, no };
      this.rows[this.p] = row;
      return row;
    }
    return null;
  }

  parseDocument(): Json {
    // skip directives and a leading ---
    while (this.p < this.raws.length) {
      const t = this.raws[this.p].trim();
      if (t === "" || t[0] === "#" || t[0] === "%") this.p++;
      else if (/^---(\s|$)/.test(this.raws[this.p])) {
        const rest = stripComment(this.raws[this.p].slice(3).trim());
        this.p++;
        if (rest) {
          this.raws.splice(this.p, 0, rest); // "--- {…}" style: content on the marker line
        }
        break;
      } else break;
    }
    const row = this.peek();
    if (!row) return null;
    const value = this.block(row.indent);
    const extra = this.peek();
    if (extra) throw new YamlError("unexpected content, check the indentation", extra.no);
    return value;
  }

  private block(minIndent: number): Json {
    const row = this.peek();
    if (!row || row.indent < minIndent) return null;
    if (row.text === "-" || row.text.startsWith("- ")) return this.seq(row.indent);
    if (keyColon(row.text) !== -1) return this.map(row.indent);
    this.p++;
    return this.inline(row.text, row.indent - 1, row.no);
  }

  private seq(indent: number): Json {
    const out: Json[] = [];
    for (;;) {
      const row = this.peek();
      if (!row || row.indent !== indent || !(row.text === "-" || row.text.startsWith("- "))) break;
      let rest = row.text.slice(1).trimStart();
      let anchor: string | null = null;
      const am = rest.match(/^&(\S+)\s*/);
      if (am) {
        anchor = am[1];
        rest = rest.slice(am[0].length);
      }
      let value: Json;
      if (rest === "") {
        this.p++;
        value = this.block(indent + 1);
      } else if (rest === "-" || rest.startsWith("- ") || keyColon(rest) !== -1) {
        // "- key: value" and "- - x": the item's own lines continue at the column of `rest`
        const offset = row.text.length - rest.length;
        this.rows[this.p] = { ...row, indent: indent + offset, text: rest };
        value = this.block(indent + offset);
      } else {
        this.p++;
        value = this.inline(rest, indent, row.no);
      }
      if (anchor) this.anchors.set(anchor, value);
      out.push(value);
    }
    return out;
  }

  private map(indent: number): Json {
    const out: { [k: string]: Json } = {};
    const merges: Json[] = [];
    for (;;) {
      const row = this.peek();
      if (!row || row.indent !== indent) break;
      const colon = keyColon(row.text);
      if (colon === -1) {
        if (row.text.startsWith("- ")) break;
        throw new YamlError(`expected "key: value", found "${row.text.slice(0, 40)}"`, row.no);
      }
      const keyText = row.text.slice(0, colon).trim();
      const key = keyText[0] === '"' || keyText[0] === "'" ? unquote(keyText, row.no) : keyText;
      let rest = row.text.slice(colon + 1).trim();
      let anchor: string | null = null;
      const am = rest.match(/^&(\S+)\s*/);
      if (am) {
        anchor = am[1];
        rest = rest.slice(am[0].length);
      }
      this.p++;
      let value: Json;
      if (rest === "") {
        const next = this.peek();
        if (next && next.indent > indent) value = this.block(next.indent);
        else if (next && next.indent === indent && (next.text === "-" || next.text.startsWith("- "))) value = this.seq(indent);
        else value = null;
      } else {
        value = this.inline(rest, indent, row.no);
      }
      if (anchor) this.anchors.set(anchor, value);
      if (key === "<<") merges.push(value);
      else out[key] = value;
    }
    for (const m of merges) {
      for (const src of Array.isArray(m) ? m : [m]) {
        if (src && typeof src === "object" && !Array.isArray(src)) {
          for (const [k, v] of Object.entries(src)) if (!(k in out)) out[k] = v;
        }
      }
    }
    return out;
  }

  /** A value written after `key:` or `- `, which may carry on over the lines indented below it. */
  private inline(text: string, parentIndent: number, no: number): Json {
    if (text[0] === "*" && /^\*\S+$/.test(text)) {
      const name = text.slice(1);
      if (!this.anchors.has(name)) throw new YamlError(`alias *${name} has no anchor`, no);
      return this.anchors.get(name)!;
    }
    const block = text.match(/^([|>])([+-]?)(\d?)([+-]?)$/);
    if (block) {
      if (block[3] === "0" || (block[2] && block[4])) throw new YamlError("invalid block scalar header", no);
      return this.blockScalar(block[1] === ">", block[2] || block[4], parentIndent, Number(block[3]));
    }

    if (FILE_TAG.test(text)) return this.inline(text.replace(FILE_TAG, ""), parentIndent, no);
    if (TAG.test(text)) {
      const [tag] = text.split(/\s/, 1);
      const rest = text.slice(tag.length).trim();
      // `!include [card.yaml, {entity: light.porch}]`, or the same as a list on the lines below
      let args: Json = null;
      if (/^[[{"']/.test(rest)) args = flow(this.closed(rest, no), { i: 0 }, no, []);
      else if (rest === "") {
        const below = this.peek();
        if (below && below.indent > parentIndent) args = this.block(below.indent);
      }
      const name = Array.isArray(args) ? args[0] : args;
      const what = (typeof name === "string" ? `${tag} ${name}` : text).slice(0, 80);
      this.tags.push({ what, line: no });
      return what;
    }

    if (text[0] === "[" || text[0] === "{" || text[0] === '"' || text[0] === "'") {
      const t = this.closed(text, no);
      if (text[0] === "[" || text[0] === "{") {
        const pos = { i: 0 };
        const v = flow(t, pos, no, this.tags);
        if (t.slice(pos.i).trim() !== "") throw new YamlError("unexpected text after a flow collection", no);
        // `{% include … %}` isn't a map: read as one, it would hide the cards it stands for
        if (t.startsWith("{%")) throw new YamlError("a value can't start with {%, put quotes around it", no);
        return v;
      }
      return scalar(t, no);
    }

    // plain scalar, which may continue on more-indented lines
    let value = text;
    for (;;) {
      const next = this.peek();
      if (!next || next.indent <= parentIndent) break;
      if (next.text === "-" || next.text.startsWith("- ") || keyColon(next.text) !== -1) break;
      value += ` ${next.text}`;
      this.p++;
    }
    return scalar(value, no);
  }

  /** A flow collection or quoted string to its end, which may be some lines on. */
  private closed(text: string, no: number): string {
    let joined = text;
    while (isOpen(joined)) {
      if (this.p >= this.raws.length) throw new YamlError("unterminated flow collection or quoted string", no);
      const next = this.raws[this.p++].trim();
      joined += text[0] === '"' || text[0] === "'" ? ` ${next}` : `\n${stripComment(next)}`;
    }
    return stripComment(joined);
  }

  private blockScalar(fold: boolean, chomp: string, parentIndent: number, width: number): string {
    let blockIndent = width ? Math.max(0, parentIndent) + width : undefined;
    let body = "";
    let breaks = 0;
    let indented = false;
    while (this.p < this.raws.length) {
      const raw = this.raws[this.p];
      const indent = raw.match(/^ */)![0].length;
      if (indent < raw.length) {
        if (indent <= parentIndent) break;
        blockIndent ??= indent;
        if (indent < blockIndent) break;
      }
      const line = blockIndent === undefined ? "" : raw.slice(blockIndent);
      if (line) {
        const more = /^[ \t]/.test(line);
        if (fold && body && !indented && !more) body += breaks === 1 ? " " : "\n".repeat(breaks - 1);
        else body += "\n".repeat(breaks);
        body += line;
        indented = more;
        breaks = 0;
      }
      // split() leaves an empty final element after a newline. Only count actual separators.
      this.p++;
      if (this.p < this.raws.length) breaks++;
    }
    if (chomp === "+") return body + "\n".repeat(breaks);
    return chomp !== "-" && body && breaks ? body + "\n" : body;
  }
}

export function parseYaml(source: string): unknown {
  return new Reader(source).parseDocument();
}

/** Parses pasted dashboard text: JSON first, then YAML, whose tags may stand for something it doesn't have. */
export function parseDashboardText(input: string): { data: unknown; tags: Unchecked[] } {
  const t = input.trim();
  if (t === "") throw new Error("Paste a dashboard first.");
  if (t[0] === "{" || t[0] === "[") {
    try {
      return { data: JSON.parse(t), tags: [] };
    } catch {
      // flow-style YAML looks the same at the first character
    }
  }
  const reader = new Reader(input);
  return { data: reader.parseDocument(), tags: reader.tags };
}

// ---------------------------------------------------------------------------------------------
// Template code outside a value: a dashboard for lovelace_gen, which fills it in before Home Assistant reads the YAML.
// ---------------------------------------------------------------------------------------------

/** Run on the open dashboard, it prints the config Home Assistant sends its frontend, includes and templates filled in. The audit script's EXPORT_COMMAND. */
export const EXPORT_COMMAND =
  'document.querySelector("home-assistant").hass.callWS({type: "lovelace/config", url_path: location.pathname.split("/")[1]}).then(c => console.log(JSON.stringify(c, null, 2)))';

/** What the checker says about such a dashboard, before the steps to export the finished one. The audit script's template_error. */
export const templateError = (line: number) =>
  `Line ${line} is template code, such as lovelace_gen's. Home Assistant gets this dashboard with its templates already filled in, and this check can't do that. Check the finished dashboard instead.`;

/**
 * Whether to fill the text in before the check. lovelace_gen fills in a file whose first line says so. Without that line,
 * only text that isn't YAML and has template code outside a value. Never anything else: a normal dashboard's Markdown and
 * card_mod templates are Home Assistant's own.
 */
export function isTemplate(input: string): boolean {
  if (/^\uFEFF?# lovelace_gen/i.test(input)) return true;
  if (!templateLine(input)) return false;
  try {
    parseDashboardText(input);
    return false;
  } catch {
    return true;
  }
}

/**
 * The first line of template code that isn't in a value, or 0: a `{% … %}` line, or lovelace_gen's own first line. Only for
 * text that isn't valid YAML, so it goes by the lines alone: what is indented under a value belongs to it, and so does
 * text that slipped out of a block, up to the next key or list item. The audit script's template_line, rule for rule
 * (vitroTemplateCases.json).
 */
export function templateLine(source: string): number {
  // the value the lines below may carry on: its key's column, whether it's a block, and the quote still open
  let value: { col: number; block: boolean; quote: string } | null = null;
  const lines = source.replace(/^﻿/, "").split(/\r?\n/);
  for (let n = 0; n < lines.length; n++) {
    const text = lines[n].trim();
    if (text === "") continue;
    let col = lines[n].search(/\S/);
    if (value?.quote) {
      if (quoteEnd(text, value.quote, 0) >= 0) {
        value.block = true;
        value.quote = "";
      }
      continue;
    }
    if (value && (col > value.col || (value.block && !/^-(\s|$)/.test(text) && !KEY.test(text)))) continue;
    value = null;
    if (text.startsWith("{%") || (col === 0 && /^#\s*lovelace_gen\b/i.test(text))) return n + 1;
    if (text[0] === "#") continue;
    let rest = text;
    let dash = col;
    for (let item = rest.match(/^-\s+/); item; item = rest.match(/^-\s+/)) {
      dash = col;
      col += item[0].length;
      rest = rest.slice(item[0].length);
    }
    const key = rest.match(KEY);
    if (key) rest = rest.slice(key[0].length).trim();
    else col = dash;
    if (rest === "" || rest === "-") continue;
    const open = rest[0] === '"' || rest[0] === "'" ? quoteEnd(rest, rest[0], 1) < 0 : false;
    value = { col, block: /^([&!]\S+\s+)*[|>][-+\d]*(\s+#.*)?$/.test(rest), quote: open ? rest[0] : "" };
  }
  return 0;
}

const KEY = /^[^\s#{[%].*?:(?=\s|$)/;

/** Where `quote` closes in `text`, from `from` on, or -1. */
function quoteEnd(text: string, quote: string, from: number): number {
  for (let i = from; i < text.length; i++) {
    if (quote === '"' && text[i] === "\\") i++;
    else if (text[i] === quote) {
      if (quote === "'" && text[i + 1] === "'") i++;
      else return i;
    }
  }
  return -1;
}

// ---------------------------------------------------------------------------------------------
// The audit: the engine's routing (CardCompat.kt, CompatReport.kt), card by card
// ---------------------------------------------------------------------------------------------

export interface TriggerItem {
  view: string;
  path: string;
  type: string;
  /** Why the card goes to an island, as the engine's checker words it. */
  reasons: string[];
}

export interface ViewAudit {
  name: string;
  type: string;
  tier1: number;
  tier2: number;
  tier3: number;
  native: boolean;
  /** True when part of it isn't in the text (`!include card.yaml`), so there's no verdict. */
  unchecked: boolean;
  /** True when no static Tier 3 triggers were found, but the view's cards are generated at run time (`original-states`) and must be checked on the panel. */
  checkOnPanel: boolean;
  triggers: TriggerItem[];
  warnings: string[];
}

export interface VitroAuditResult {
  ok: boolean;
  error?: string;
  /** The line of template code that kept the dashboard from being read (templateLine). */
  templateLine?: number;
  /** The text's templates were filled in first. */
  filled?: boolean;
  /** Why its templates couldn't be filled in. */
  template?: Exclude<Filled, { ok: true }> | { reason: "unreadable"; detail: string };
  /** What Home Assistant puts in that the text doesn't have. With any of it, `isFullyNative` is false: the check can't say. */
  unchecked: Unchecked[];
  isFullyNative: boolean;
  /** True when no static Tier 3 triggers were found, but one or more views are generated at run time and must be checked on the panel. */
  checkOnPanel: boolean;
  totals: { tier1: number; tier2: number; tier3: number };
  views: ViewAudit[];
  triggers: TriggerItem[];
  warnings: string[];
}

type Obj = Record<string, unknown>;
const isObj = (v: unknown): v is Obj => typeof v === "object" && v !== null && !Array.isArray(v);
const has = <T>(o: Record<string, T>, k: string): k is string => Object.prototype.hasOwnProperty.call(o, k);

function fail(error: string): VitroAuditResult {
  return { ok: false, error, isFullyNative: false, checkOnPanel: false, totals: { tier1: 0, tier2: 0, tier3: 0 }, views: [], triggers: [], warnings: [], unchecked: [] };
}

/** org.json's `optString`: the value as text, or `fallback` when it's missing or null. */
function optString(o: Obj, key: string, fallback: string): string {
  const v = o[key];
  if (v === undefined || v === null) return fallback;
  return typeof v === "string" ? v : typeof v === "object" ? JSON.stringify(v) : String(v);
}

/** The objects in a list, as the engine's `objects()` reads it: anything else in it is skipped. */
const objects = (v: unknown): Obj[] => (Array.isArray(v) ? v.filter(isObj) : []);

/** A card's type as the engine parses it: `entities` when it has none. */
const cardType = (card: Obj): string => optString(card, "type", "entities") || "entities";

/** A reason or a note for the page: the engine's wording, without its issue numbers. */
const plain = (s: string) => s.replace(/;\s*#\d+$/, "");

/** A known-gap note: what it's about, then why it stays native. */
const gap = (key: string, subject: string) => `${subject}: known gap, ${plain(has(KNOWN_GAPS, key) ? KNOWN_GAPS[key] : key)}`;

// ---- The cards a card builds (CardRouter.builtChildren, producedCards) ----

const LAYOUT_BREAK = "custom:layout-break";
const DIVIDER_ROW = "divider";

/** Custom cards Vitro draws as an entities row (EntityRowConfig.CARD_ROWS). */
const CARD_ROWS = new Set(["custom:mushroom-template-card", "custom:mini-graph-card"]);

/** The cards among an entities card's rows, a conditional row's included, with the row's index. */
function rowCards(rows: unknown): [number, Obj][] {
  const out: [number, Obj][] = [];
  (Array.isArray(rows) ? rows : []).forEach((r, i) => {
    let row: unknown = r;
    while (isObj(row) && row.type === "conditional") row = row.row;
    if (isObj(row) && CARD_ROWS.has(String(row.type))) out.push([i, row]);
  });
  return out;
}

/** The children a container builds, with their index in its `cards:` (`conditional` and `custom:mod-card` use `card:`). */
function builtChildren(card: Obj, type = cardType(card)): [number, Obj][] {
  let all: [number, Obj][] = [];
  if (CARDS_FIELD.has(type)) all = (Array.isArray(card.cards) ? card.cards : []).filter(isObj).map((c, i) => [i, c] as [number, Obj]);
  else if ((type === "conditional" || type === "custom:mod-card") && isObj(card.card)) all = [[0, card.card]];
  else if (type === "entities") return rowCards(card.entities);
  if (type === "custom:vertical-stack-in-card") return all.filter(([, c]) => cardType(c) !== DIVIDER_ROW);
  if (type !== "custom:layout-card") return all;
  const layout = optString(card, "layout_type", "masonry-layout").replace(/^custom:/, "");
  return layout === "vertical-layout" || layout === "vertical" ? all.filter(([, c]) => cardType(c) !== LAYOUT_BREAK) : all;
}

/** The cards auto-entities builds per entity, one per `entities:` entry and include rule (no entity filled in). */
function generatedCards(card: Obj): Obj[] {
  const out: Obj[] = [];
  if (Array.isArray(card.entities)) {
    for (const e of card.entities) {
      if (typeof e === "string") out.push({});
      else if (isObj(e)) {
        const copy: Obj = { ...e };
        delete copy.entity;
        out.push(copy);
      }
    }
  }
  const include = isObj(card.filter) && Array.isArray(card.filter.include) ? card.filter.include : null;
  if (include) for (const r of include) out.push(isObj(r) && isObj(r.options) ? { ...r.options } : {});
  for (const c of out) if (!("type" in c)) c.type = "tile";
  return out;
}

// Auto-Entities v1.16.1 main.ts:167–171 spreads the inner config over the generated field.
function generatedParam(card: Obj): string | undefined {
  const param = optString(card, "card_param", "entities") || "entities";
  return isObj(card.card) && has(card.card, param) ? undefined : param;
}

/** Every card a card's config produces one level down: a container's children, and the cards auto-entities builds. */
function producedCards(card: Obj, perEntity: boolean): [number, Obj][] {
  const type = cardType(card);
  const out = builtChildren(card, type);
  if (type === "entity-filter") {
    const inner: Obj = isObj(card.card) ? { ...card.card } : {};
    if (!("type" in inner)) inner.type = "entities";
    // One that never reads them is drawn without them (EntityFilterConfig.takesEntities).
    if (Array.isArray(card.entities) && !NATIVE_OPTIONS.filterSingleCards?.includes(String(inner.type))) {
      inner.entities = card.entities.map((e) => {
        if (!isObj(e) || (!("state_filter" in e) && !("conditions" in e))) return e;
        const copy: Obj = { ...e };
        delete copy.state_filter;
        delete copy.conditions;
        return copy;
      });
    }
    out.push([out.length, inner]);
    return out;
  }
  if (type !== "custom:auto-entities") return out;
  // Only top-level fields change, so a shallow copy keeps the config as written.
  const inner: Obj = isObj(card.card) ? { ...card.card } : {};
  if (!("type" in inner)) inner.type = "entities";
  const param = generatedParam(card);
  // Its explicit `entities:` entries are always among them (the ones a filter adds depend on live states), so the strict
  // rule checks them as the inner card's own, as the engine's WebFallback does. Under `cards`, each is a card.
  if (param && param !== "cards" && Array.isArray(card.entities)) inner[param] = card.entities;
  const generated = param === "cards" ? generatedCards(card) : [];
  // Vitro writes this field, so the strict rule doesn't judge it as the user's option (the engine's WebFallback drops it
  // too): it's there for the walk, but not among the card's keys.
  if (param === "cards") Object.defineProperty(inner, "cards", { value: generated.map((g) => ({ ...g })), enumerable: false });
  out.push([out.length, inner]);
  if (perEntity) for (const g of generated) out.push([out.length, g]);
  return out;
}

/**
 * The first built-in HA card type nested under any `card:` or `cards:` key inside a custom card Vitro doesn't draw
 * natively, recursively (including inside nested lists/maps such as `tabs: [{ card: ... }]`), or null when every
 * nested card is `custom:` (WebFallback.wrappedBuiltIn).
 */
function wrappedBuiltIn(card: Obj, depth = 0): string | null {
  if (depth > 32) return null;
  const inspectCard = (child: Obj): string | null => {
    const childType = typeof child.type === "string" ? child.type.trim() : "";
    if (childType && !childType.startsWith("custom:")) return childType;
    return wrappedBuiltIn(child, depth + 1);
  };
  const walk = (value: unknown, d: number): string | null => {
    if (d > 32) return null;
    if (isObj(value)) return wrappedBuiltIn(value, d);
    if (Array.isArray(value)) {
      for (const item of value) {
        const hit = walk(item, d + 1);
        if (hit) return hit;
      }
    }
    return null;
  };
  if (isObj(card.card)) {
    const hit = inspectCard(card.card);
    if (hit) return hit;
  }
  if (Array.isArray(card.cards)) {
    for (const item of card.cards) {
      if (isObj(item)) {
        const hit = inspectCard(item);
        if (hit) return hit;
      }
    }
  }
  for (const [k, v] of Object.entries(card)) {
    if (k === "card" || k === "cards") continue;
    const hit = walk(v, depth + 1);
    if (hit) return hit;
  }
  return null;
}

// ---- Bubble Card's pop-ups (BubblePopUps) ----

const BUBBLE = "custom:bubble-card";
const isPopUp = (card: unknown): boolean => isObj(card) && card.type === BUBBLE && card.card_type === "pop-up";
/** The format before 3.2.0: a card of the stack that holds its content. */
const isOldPopUp = (card: unknown): boolean => isObj(card) && isPopUp(card) && !Array.isArray(card.cards);
const POP_UP_STACKS = new Set(["vertical-stack", "horizontal-stack", "grid", "custom:stack-in-card", "custom:vertical-stack-in-card"]);
const isOldStack = (card: Obj): boolean => POP_UP_STACKS.has(cardType(card)) && Array.isArray(card.cards) && card.cards.some(isOldPopUp);

/** Closed, a pop-up (and an old one's whole stack) draws nothing: what's in it counts only once its link opens it. */
const drawsNothing = (card: Obj): boolean => isPopUp(card) || isOldStack(card);

/** A Bubble card's sub-buttons, in groups or not. */
function subButtons(card: Obj): Obj[] {
  const sub = card.sub_button;
  const given = card.card_type === "sub-buttons"
    ? (isObj(sub) ? sub.bottom : [])
    : card.card_type === "pop-up" && isObj(sub)
      ? sub.main
      : sub;
  const items: unknown[] = Array.isArray(given) ? given : isObj(given) ? [given.main, given.bottom].flatMap((s) => (Array.isArray(s) ? s : [])) : [];
  return items.flatMap((b) => (isObj(b) && Array.isArray(b.group) ? (b.group as unknown[]) : [b])).filter(isObj);
}

/**
 * What no option says alone (BubbleSubButtons.menuReason and shortReason): a menu of a list Vitro doesn't know, or with its icon
 * over or under its text, for which one in `large-2-rows` is too short too. One without an entity takes its card's.
 */
function bubbleSubReasons(card: Obj): string[] {
  const buttons = subButtons(card);
  const stacked = (b: Obj) => b.content_layout === "icon-top" || b.content_layout === "icon-bottom";
  const domain = (b: Obj) => String(b.entity || card.entity || "").split(".")[0];
  const menus = buttons.filter((b) => (b.sub_button_type == null ? /^(input_)?select$/.test(domain(b)) || Boolean(b.select_attribute) : b.sub_button_type === "select"));
  const lists: Record<string, string[] | undefined> = NATIVE_OPTIONS.bubbleMenus;
  const unknown = menus.some((b) => !lists[domain(b)]?.includes(String(b.select_attribute || "")));
  const menu = unknown && "bubbleSubMenu";
  const short = card.card_layout === "large-2-rows" && buttons.some(stacked);
  return [menu, short && "bubbleShortStack"].flatMap((name) => (name ? [gapReason(NATIVE_OPTIONS, BUBBLE, "sub_button", name)] : []));
}

/** A pop-up with a `trigger` opens by itself, which needs Bubble's own script. */
function opensItself(card: Obj): boolean {
  const popUps: Obj[] = isPopUp(card) ? [card] : Array.isArray(card.cards) ? card.cards.filter(isObj).filter(isOldPopUp) : [];
  // Without a `trigger`, the older `trigger_entity` with its `trigger_state`.
  return popUps.some(({ trigger, trigger_entity, trigger_state }) => (Array.isArray(trigger) ? trigger.length > 0 : trigger ? true : !!trigger_entity && !!trigger_state));
}

function bubbleFrontendReason(card: Obj): string | null {
  if (drawsNothing(card)) return opensItself(card) ? "a Bubble Card pop-up that opens itself (`trigger`)" : null;
  if (card.type === BUBBLE && card.card_type === "sub-buttons" && card.footer_mode) return "a fixed Bubble Card footer needs the whole dashboard";
  for (const [, child] of producedCards(card, true)) {
    const why = bubbleFrontendReason(child);
    if (why) return why;
  }
  return null;
}

/** The hashes of the pop-ups in a card, or in any card it builds, that a link can open. */
function popUpHashes(card: Obj): string[] {
  const popUps = isPopUp(card) ? [card] : isOldStack(card) && Array.isArray(card.cards) ? card.cards.filter(isObj).filter(isOldPopUp) : null;
  if (!popUps) return producedCards(card, false).flatMap(([, c]) => popUpHashes(c));
  return popUps.map((p) => p.hash).filter((h): h is string => typeof h === "string" && h.length > 1 && h.startsWith("#"));
}

export const MISSING_POP_UP = "a link to a `#…` address that no Bubble Card pop-up on the view answers";

/** Whether a card Vitro draws has a `#…` link none of `hashes` answers (BubblePopUps.hasStrayLink). A bare `#` closes the open one. */
function hasStrayLink(value: unknown, hashes: Set<string>): boolean {
  if (Array.isArray(value)) return value.some((v) => hasStrayLink(v, hashes));
  if (!isObj(value) || isPopUp(value) || isOldStack(value)) return false;
  const type = typeof value.type === "string" ? value.type : "";
  if (type === "custom:button-card" || (type.startsWith("custom:") && !HACS.has(type))) return false;
  const to = value.navigation_path;
  if (typeof to === "string" && to.length > 1 && to.startsWith("#") && !hashes.has(to) && (value.action === undefined || value.action === "navigate")) return true;
  return Object.values(value).some((v) => hasStrayLink(v, hashes));
}

/** Why a pop-up opens in Home Assistant's frontend, or null when Vitro draws it and all its cards (PopUpHost.reason). */
function popUpReason(card: Obj): string | null {
  const cards = Array.isArray(card.cards) ? card.cards.filter(isObj) : [];
  const popUps = isPopUp(card) ? [card] : cards.filter(isOldPopUp);
  for (const p of popUps) {
    const own = cardOptionReasons(NATIVE_OPTIONS, BUBBLE, p, HA_READS)[0] ?? bubbleSubReasons(p)[0];
    if (own) return own;
  }
  const needsFrontend = (c: Obj): string | null => {
    const v = verdict(c);
    if (v.frontend) return v.reasons[0] ?? null;
    if (!v.native) return null;
    for (const [, inner] of producedCards(c, true)) {
      const why = needsFrontend(inner);
      if (why) return why;
    }
    return null;
  };
  for (const c of cards) {
    const why = isPopUp(c) ? null : needsFrontend(c);
    if (why) return why;
  }
  return null;
}

const ENERGY_FOLLOWERS: Record<string, string> = manifest.energyFollowers;

/**
 * The first custom card in `card`, itself or anywhere inside it, that takes its period from Home Assistant's energy
 * collection, which an island's page doesn't have (WebFallback.energyFollower).
 */
function energyFollower(card: Obj, depth = 0): string | null {
  if (depth > 32) return null;
  const type = typeof card.type === "string" ? card.type.trim() : "";
  if (type.startsWith("custom:") && !HACS.has(type)) {
    const off = Object.hasOwn(ENERGY_FOLLOWERS, type) ? ENERGY_FOLLOWERS[type] : undefined;
    if (card.energy_date_selection || card.collection_key || (off !== undefined && card[off] !== false)) return type;
  }
  const walk = (value: unknown, d: number): string | null => {
    if (d > 32) return null;
    if (isObj(value)) return energyFollower(value, d);
    if (!Array.isArray(value)) return null;
    for (const item of value) {
      const hit = walk(item, d + 1);
      if (hit) return hit;
    }
    return null;
  };
  for (const v of Object.values(card)) {
    const hit = walk(v, depth + 1);
    if (hit) return hit;
  }
  return null;
}

/** True when a card is built in or produces one at any depth: the island can only draw those as summaries. */
function needsHaFrontend(card: Obj): boolean {
  const type = cardType(card);
  if (!type.startsWith("custom:") || type === "custom:stack-in-card") return true;
  if (type === "custom:vertical-stack-in-card" && Array.isArray(card.cards) && card.cards.some((c) => isObj(c) && cardType(c) === DIVIDER_ROW)) return true;
  if (!HACS.has(type) && wrappedBuiltIn(card) !== null) return true;
  return producedCards(card, true).some(([, c]) => needsHaFrontend(c));
}

// ---- One card's verdict (CardCompat.check, with every script and card-mod assumed installed) ----

interface Verdict {
  native: boolean;
  /** True when the card's view goes to Home Assistant's frontend (WebFallback), not the card to an island. */
  frontend?: boolean;
  reasons: string[];
  notes: string[];
}

/** Why a custom card Vitro has no renderer for gets a browser view, and an `iframe` card's page. */
export const NO_RENDERER = (type: string) => `\`${type}\` is a custom card with no native renderer`;
/** And why a view with a built-in card Vitro has none for opens in Home Assistant's page. */
export const NO_BUILT_IN = (type: string) => `the built-in \`${type}\` card`;
export const IFRAME_PAGE = "its page runs in a browser view of its own (the view stays native)";

/** A card the island can't draw (CardCompat.staysNative): built in, or a custom card Vitro draws with one inside. */
const staysNative = (card: Obj, type: string) => CORE.has(type) || (HACS.has(type) && needsHaFrontend(card));

/** WebFallback.buttonElementReason: a button-card on a picture-elements card that Vitro doesn't draw. No browser view takes it: its page would cover the picture. */
function buttonElementReasons(card: Obj): string[] {
  if (!Array.isArray(card.elements)) return [];
  return card.elements.filter(isObj).flatMap((el) => {
    if (el.type === "conditional") return buttonElementReasons(el);
    if (el.type !== "custom:button-card") return [];
    const own = verdict(el);
    return own.native ? [] : [`a \`custom:button-card\` on a picture-elements card (change this and Vitro draws it: ${own.reasons[0]})`];
  });
}

function verdict(card: Obj): Verdict {
  const type = cardType(card);
  const reasons = new Set<string>();
  const notes = new Set<string>();
  // A built-in card Vitro has no renderer for (`map`, the gas and water flows): the island can't draw it, so its view opens in
  // HA's frontend (WebFallback). A custom card goes to its island.
  if (isUnknownBuiltIn(type)) return { native: true, frontend: false, reasons: [], notes: [] };
  if (!type.startsWith("custom:") && !CORE.has(type)) return { native: false, frontend: true, reasons: [NO_BUILT_IN(type)], notes: [] };
  // A shortcut whose default label or icon only HA's frontend knows, and an iframe of HA's own pages (WebFallback).
  const own = type === "shortcut" ? shortcutReason(card) : type === "iframe" && card.url && sameOriginIframe(optString(card, "url", "")) ? "an `iframe` card of a Home Assistant page" : null;
  if (!CORE.has(type) && !HACS.has(type)) {
    const builtIn = wrappedBuiltIn(card);
    if (builtIn) return { native: false, frontend: true, reasons: [`\`${type}\`, a custom card Vitro doesn't have: a browser view can't draw the built-in \`${builtIn}\` card in it`], notes: [] };
  }
  const follower = energyFollower(card);
  if (follower) return { native: false, frontend: true, reasons: [`a \`${follower}\` card that follows Home Assistant's energy date picker`], notes: [] };
  if (own) return { native: false, frontend: true, reasons: [own], notes: [] };
  if (!CORE.has(type) && !HACS.has(type)) {
    reasons.add(NO_RENDERER(type));
    return { native: false, reasons: [...reasons], notes: [...notes] };
  }
  if (drawsNothing(card) || type === BUBBLE) {
    const why = bubbleFrontendReason(card);
    if (why) return { native: false, frontend: true, reasons: [why], notes: [] };
  }
  if (drawsNothing(card)) {
    const why = popUpReason(card);
    return { native: true, reasons: [], notes: why ? [`the pop-up opens in Home Assistant's frontend: ${why}`] : [] };
  }
  // The strict rule (NativeOptions): an option or value the native card doesn't draw as HA does. A card the island
  // can't draw sends its view to HA's frontend for it (WebFallback); any other card goes to its island.
  const options = cardOptionReasons(NATIVE_OPTIONS, type, card, HA_READS);
  const frontendOnly = staysNative(card, type);
  const refused = type === "custom:mini-graph-card" && miniGraphRefuses(card);
  if (frontendOnly) {
    const modCardReasons = new Set<string>();
    if (type === "custom:mod-card") checkCardMod(card, type, modCardReasons, new Set());
    const frontend = [
      ...options,
      ...(type === "picture-elements" ? buttonElementReasons(card) : []),
      ...(type === "markdown" ? markdownReasons(optString(card, "content", "")) : []),
      ...(type === "clock" && card.clock_style === "analog" && hasUnsupportedAnalogFaceBackground(card) ? ["a gradient or image on the analog clock face"] : []),
      ...(type === "entity-filter" && hasUnsafeEntityFilterRegex(card) ? ["an entity-filter regex with nested quantifiers"] : []),
      ...(type === "custom:auto-entities" && hasUnsafeAutoEntitiesRegex(card) ? ["an auto-entities regex with nested quantifiers"] : []),
      ...(type === "custom:auto-entities" && hasAutoEntitiesDynamicOptions(card) ? ["auto-entities options with this.entity_id or eval_js"] : []),
      ...modCardReasons,
    ];
    if (frontend.length > 0) return { native: false, frontend: true, reasons: frontend, notes: [] };
  } else {
    if (!refused) for (const r of options) reasons.add(r);
  }
  if (!refused) checkOptions(card, type, reasons);
  if (type === "entities") for (const note of confirmationNotes(NATIVE_OPTIONS, card)) notes.add(note);
  checkCardMod(card, type, reasons, notes);
  // The island runs a custom card's own code but has no HA frontend, so a built-in card there would be a plain
  // summary. A built-in card stays native for its card_mod, and so does a custom card Vitro draws with a built-in card
  // inside it.
  if (reasons.size > 0 && frontendOnly) {
    const why = CORE.has(type) ? "a browser view can't draw built-in cards yet" : "a browser view can't draw the built-in cards inside it yet";
    for (const r of reasons) notes.add(`would need a browser view for ${r}, but ${why}`);
    return { native: true, reasons: [], notes: [...notes] };
  }
  if (reasons.size > 0) {
    const why = bubbleFrontendReason(card);
    if (why) return { native: false, frontend: true, reasons: [why], notes: [] };
  }
  // A gradient behind one of them makes the card a web card, which only the panel knows (ThemedBubbles).
  if (reasons.size === 0 && type === BUBBLE && hasCssVar(optString(card, "styles", ""))) notes.add("colors from your theme: check on the panel");
  return { native: reasons.size === 0, reasons: [...reasons], notes: [...notes] };
}

/**
 * Linear scan matching `EntityFilterConfig.hasNestedQuantifier`: true when `pattern` contains a nested quantifier
 * (`(a+)+`, `(a*)*`, `(a{1,5})+`) or an alternation inside a repeated group (`(a|aa)+$`) that could backtrack
 * catastrophically on Android's regex engine. `?` does not repeat, so `(a|b)?x` and `^(on|off)$` stay safe.
 */
function hasNestedQuantifier(pattern: string): boolean {
  const groupHasRepeatOrAlt = new Array<boolean>(64).fill(false);
  let depth = 0;
  let inCharClass = false;
  const isRepeatAt = (idx: number): boolean => {
    const c = pattern[idx];
    return c === "*" || c === "+" || c === "{";
  };
  for (let i = 0; i < pattern.length; i++) {
    const c = pattern[i];
    if (c === "\\") {
      i++;
      continue;
    }
    if (inCharClass) {
      if (c === "]") inCharClass = false;
      continue;
    }
    if (c === "[") {
      inCharClass = true;
    } else if (c === "(") {
      if (depth < groupHasRepeatOrAlt.length) groupHasRepeatOrAlt[depth] = false;
      depth++;
    } else if (c === ")") {
      if (depth > 0) {
        depth--;
        const innerUnsafe = depth < groupHasRepeatOrAlt.length ? groupHasRepeatOrAlt[depth] : true;
        const outerRepeat = isRepeatAt(i + 1);
        if (innerUnsafe && outerRepeat) return true;
        if ((innerUnsafe || outerRepeat) && depth > 0 && depth - 1 < groupHasRepeatOrAlt.length) {
          groupHasRepeatOrAlt[depth - 1] = true;
        }
      }
    } else if (c === "*" || c === "+" || c === "{" || c === "|") {
      if (depth > 0 && depth - 1 < groupHasRepeatOrAlt.length) groupHasRepeatOrAlt[depth - 1] = true;
    }
  }
  return false;
}

/** True when an `entity-filter` card has a `regex` `state_filter` with nested quantifiers (card-level or per-entry). */
function hasUnsafeEntityFilterRegex(card: Obj): boolean {
  const hasIn = (arr: unknown): boolean => {
    if (!Array.isArray(arr)) return false;
    for (const f of arr) {
      if (isObj(f) && optString(f, "operator", "") === "regex" && typeof f.value === "string" && hasNestedQuantifier(f.value)) {
        return true;
      }
    }
    return false;
  };
  if (hasIn(card.state_filter)) return true;
  if (!Array.isArray(card.entities)) return false;
  for (const e of card.entities) {
    if (isObj(e) && hasIn(e.state_filter)) return true;
  }
  return false;
}

function autoEntitiesRegexBody(v: unknown): string | null {
  if (typeof v !== "string") return null;
  const pat = v.startsWith("$$") ? v.slice(2) : v;
  if (pat.startsWith("/") && pat.endsWith("/")) return pat.length <= 2 ? "" : pat.slice(1, -1);
  if (pat.includes("*")) return pat.startsWith("/") ? (pat.length <= 2 ? "" : pat.slice(1, -1)) : `^${pat.replace(/\*/g, ".*")}$`;
  return null;
}

/** True when an `auto-entities` card has a `/regex/` or `*` glob with nested quantifiers in any filter rule. */
function hasUnsafeAutoEntitiesRegex(card: Obj): boolean {
  const checkPat = (v: unknown): boolean => {
    const body = autoEntitiesRegexBody(v);
    return body !== null && hasNestedQuantifier(body);
  };
  const checkRule = (rule: unknown, depth: number): boolean => {
    if (!isObj(rule) || depth > 32) return false;
    for (const k of ["domain", "entity_id", "state", "name"]) if (checkPat(rule[k])) return true;
    if (isObj(rule.attributes)) {
      for (const v of Object.values(rule.attributes)) if (checkPat(v)) return true;
    }
    if (checkRule(rule.not, depth + 1)) return true;
    for (const comb of ["or", "and"]) {
      const arr = rule[comb];
      if (Array.isArray(arr) && arr.some((item) => checkRule(item, depth + 1))) return true;
    }
    return false;
  };
  const filter = isObj(card.filter) ? card.filter : null;
  if (!filter) return false;
  for (const key of ["include", "exclude"]) {
    const arr = filter[key];
    if (!Array.isArray(arr)) continue;
    for (const r of arr) {
      if (!isObj(r)) continue;
      if (key === "include" && "type" in r && r.type !== null && r.type !== undefined) continue;
      if (checkRule(r, 0)) return true;
    }
  }
  return false;
}

/** True when an `auto-entities` card uses `this.entity_id` substitution or `eval_js: true` in options (#3616). */
function hasAutoEntitiesDynamicOptions(card: Obj): boolean {
  const hasThisId = (v: unknown, depth: number): boolean => {
    if (depth > 32) return false;
    if (typeof v === "string") return v.includes("this.entity_id");
    if (Array.isArray(v)) return v.some((x) => hasThisId(x, depth + 1));
    if (isObj(v)) return Object.entries(v).some(([k, val]) => k.includes("this.entity_id") || hasThisId(val, depth + 1));
    return false;
  };
  const isDyn = (o: unknown): boolean => isObj(o) && (o.eval_js === true || hasThisId(o, 0));
  if (card.eval_js === true) return true;
  if (Array.isArray(card.entities) && card.entities.some((e) => isDyn(e))) return true;
  const include = isObj(card.filter) && Array.isArray(card.filter.include) ? card.filter.include : null;
  return include ? include.some((r) => isObj(r) && isDyn(r.options)) : false;
}

/**
 * Why a `shortcut` card needs HA's frontend (WebFallback.shortcutReason): with no `label` (or no `icon`), HA shows its
 * action's own, which for a dashboard, view or panel path is that page's title and icon, and for an action the
 * service's name. Vitro draws the defaults it knows: none, `url`, `assist`, and area, device and settings paths.
 */
function shortcutReason(card: Obj): string | null {
  if (optString(card, "label", "") !== "" && optString(card, "icon", "") !== "") return null;
  const tap = isObj(card.tap_action) ? card.tap_action : null;
  const action = tap ? optString(tap, "action", "none") : "none";
  if (action === "perform-action" || action === "call-service") return "a `shortcut` card that shows its action's name or icon";
  if (action === "navigate" && !knownNavigation(optString(tap ?? {}, "navigation_path", ""))) {
    return "a `shortcut` card that shows the page it opens by its title or icon";
  }
  return null;
}

const CONFIG_ROUTES = new Set(["automation", "scene", "script", "tools", "integrations", "devices", "entities"]);

/** ShortcutDefaults.navigation: a path whose default label and icon Vitro knows without HA's frontend. */
function knownNavigation(path: string): boolean {
  if (!path) return true;
  const segments = path.replace(/^\//, "").split(/[/?]/);
  const panel = segments[0] ?? "";
  const sub = segments[1];
  if (panel === "config" && sub === "areas" && segments[2] === "area" && segments[3]) return true;
  if (panel === "config" && sub !== undefined && CONFIG_ROUTES.has(sub)) return true;
  return sub !== undefined && sub.startsWith("areas-");
}

/** WebFallback.sameOriginIframe: an iframe `url` HA resolves on its own origin, which a loopback island can't frame. */
function sameOriginIframe(url: string): boolean {
  return !/^[A-Za-z][A-Za-z0-9+.\-]*:\/\//.test(url.trim());
}

function checkOptions(card: Obj, type: string, reasons: Set<string>) {
  switch (type) {
    // button-card without JavaScript templates, cards or HTML, and with styles Vitro draws (vitroButtonCard.ts).
    case "custom:button-card":
      for (const r of buttonCardReasons(card, buttonCardTemplates, buttonCardTemplatesUrl)) reasons.add(`button-card ${r}`);
      break;
    case BUBBLE: {
      for (const reason of bubbleSubReasons(card)) reasons.add(reason);
      break;
    }
    case "custom:swipe-card": {
      const params = isObj(card.parameters) ? card.parameters : {};
      for (const k of Object.keys(params)) if (!SWIPE_PARAMETERS.has(k)) reasons.add("swipe-card has a Swiper parameter Vitro doesn't run natively");
      if ("pagination" in params) {
        const p = params.pagination;
        const t = isObj(p) && typeof p.type === "string" && p.type ? p.type : "bullets";
        if (t !== "bullets" && t !== "fraction") reasons.add("swipe-card `pagination.type` isn't drawn natively");
        if (isObj(p) && p.dynamicBullets === true) reasons.add("swipe-card `dynamicBullets` isn't drawn natively");
        if (isObj(p) && p.hideOnClick) reasons.add("swipe-card `hideOnClick` isn't drawn natively");
      }
      if ("slidesPerView" in params) {
        const v = params.slidesPerView;
        if (v !== "auto" && !(typeof v === "number" && v > 0)) reasons.add("swipe-card `slidesPerView` isn't drawn natively");
      }
      if (typeof params.spaceBetween === "string" && !/^\s*\d+(?:\.\d+)?%\s*$/.test(params.spaceBetween)) reasons.add("swipe-card `spaceBetween` isn't drawn natively");
      if (isObj(params.autoplay) && params.autoplay.pauseOnMouseEnter) reasons.add("swipe-card `pauseOnMouseEnter` isn't drawn natively");
      if ("card_width" in card) reasons.add("swipe-card `card_width` isn't drawn natively");
      break;
    }
    // clock-weather-card: what its option lists can't say (ClockWeatherCardModel.optionReasons).
    case "custom:clock-weather-card": {
      const sections = isObj(card.sections) ? card.sections : {};
      for (const name of ["forecast_strip", "forecast_list"]) {
        const s = sections[name];
        // A null count is refused too (assertPositiveInteger skips only a missing key).
        if (!isObj(s) || !("count" in s)) continue;
        if (typeof s.count !== "number" || !Number.isInteger(s.count) || s.count <= 0) reasons.add("clock-weather-card's `count` isn't a positive whole number (the card shows an error)");
      }
      const strip = isObj(sections.forecast_strip) ? sections.forecast_strip : null;
      if (strip && strip.hide_sunrise_sunset === true && (typeof strip.forecast_type === "string" ? strip.forecast_type : "hourly") !== "hourly") reasons.add("clock-weather-card's `hide_sunrise_sunset` needs an hourly strip (the card shows an error)");
      const list = isObj(sections.forecast_list) ? sections.forecast_list : null;
      if (list && "gradient" in list) {
        const g = list.gradient;
        // The card's own check (`mu`, `/^rgba?\s*\(\s*([\d.]+)\s*,\s*([\d.]+)\s*,\s*([\d.]+)/i`) reads three numbers and
        // nothing after them (no closing paren needed); a channel is a number as ClockWeatherCardModel.rgb reads it
        // (Kotlin's toDoubleOrNull: "1.", ".5", "12.5", never "." or "1.2.3").
        const color = /^\s*(#([0-9a-f]{3}|[0-9a-f]{6})\s*$|rgba?\s*\(\s*(?:\d+\.?\d*|\.\d+)\s*,\s*(?:\d+\.?\d*|\.\d+)\s*,\s*(?:\d+\.?\d*|\.\d+)(?![\d.]))/i;
        const ok = isObj(g) && Object.entries(g).every(([k, v]) => k.trim() !== "" && Number.isFinite(Number(k)) && typeof v === "string" && color.test(v));
        if (!ok) reasons.add("clock-weather-card's `gradient` isn't numbers to hex or rgb() colors (the card shows an error)");
      }
      // assertBoolean refuses a null on/off option (only a missing key is skipped).
      const flags = ["hide", "animated_icons", "round_temperatures", "hide_sunrise_sunset", "hide_attribute", "hide_current_temp_indicator"];
      const nullFlag = ("round_temperatures" in card && card.round_temperatures === null) ||
        ["header", "forecast_strip", "forecast_list"].some((n) => isObj(sections[n]) && flags.some((f) => f in (sections[n] as Obj) && (sections[n] as Obj)[f] === null));
      if (nullFlag) reasons.add("clock-weather-card's on/off option is null (the card shows an error)");
      // validateConfig: a `tap_action` that's set (null too) is an object whose `action` is one of the card's.
      if ("tap_action" in card) {
        const tap = card.tap_action;
        const action = isObj(tap) ? tap.action : undefined;
        const actions = ["more-info", "toggle", "navigate", "url", "perform-action", "call-service", "assist", "fire-dom-event", "none"];
        if (typeof action !== "string" || !actions.includes(action)) reasons.add("clock-weather-card's `tap_action` isn't an object with one of its actions (the card shows an error)");
      }
      if (typeof card.time_zone === "string" && card.time_zone !== "") {
        try {
          new Intl.DateTimeFormat("en", { timeZone: card.time_zone });
        } catch {
          reasons.add("clock-weather-card's `time_zone` isn't a time zone Vitro knows");
        }
      }
      break;
    }
    // bar-card adds `px` to a numeric height only: text without a unit isn't a CSS height (BarCardSpec.optionCheck).
    case "custom:bar-card": {
      const items = [card, ...(Array.isArray(card.entities) ? card.entities.filter(isObj) : [])];
      if (items.some((c) => typeof c.height === "string" && !c.height.trim().endsWith("px"))) reasons.add("bar-card's `height` as text without `px` isn't a CSS height");
      break;
    }
    // weather-card's script shows an error without an entity; the island draws that error as HA does.
    case "custom:weather-card":
      if (!optString(card, "entity", "")) reasons.add("weather-card needs an `entity` (HA shows an error)");
      break;
    case "custom:auto-entities":
      if (hasUnsafeAutoEntitiesRegex(card)) reasons.add("an auto-entities regex with nested quantifiers");
      if (hasAutoEntitiesDynamicOptions(card)) reasons.add("auto-entities options with this.entity_id or eval_js");
      break;
    // MiniMediaPlayerCardSpec.optionCheck: backwards volume range or quoted jump_amount ("30" + "5" seeks to 305).
    case "custom:mini-media-player": {
      const mmpNum = (v: unknown): number | undefined => {
        if (typeof v === "number") return Number.isNaN(v) ? undefined : v;
        if (typeof v === "boolean") return v ? 1 : 0;
        if (typeof v === "string") {
          const n = v.trim() === "" ? 0 : Number(v);
          return Number.isNaN(n) ? undefined : n;
        }
        return undefined;
      };
      const maxVol = mmpNum(card.max_volume) || 100;
      const minVol = mmpNum(card.min_volume) ?? 0;
      if (minVol > maxVol) reasons.add("mini-media-player `min_volume` above `max_volume`");
      if (typeof card.jump_amount === "string") reasons.add("mini-media-player `jump_amount` given as text");
      break;
    }
    // MiniGraphCompat.check: combinations and colors native-options.json can't write as one option's spec.
    case "custom:mini-graph-card": {
      const mgNum = (v: unknown): number | null => {
        if (typeof v === "number") return v;
        if (typeof v === "string") {
          const t = trimAsciiControl(kotlinTrim(v));
          const hex = KOTLIN_HEX_DOUBLE.exec(t);
          if (hex) return parseHexDouble(hex);
          if (!KOTLIN_DOUBLE.test(t)) return null;
          if (t === "NaN" || t === "+NaN" || t === "-NaN") return Number.NaN;
          if (t === "Infinity" || t === "+Infinity") return Number.POSITIVE_INFINITY;
          if (t === "-Infinity") return Number.NEGATIVE_INFINITY;
          return Number(t.replace(/[fFdD]$/, ""));
        }
        return null;
      };
      const entities = Array.isArray(card.entities) ? card.entities : null;
      if (!entities || entities.length === 0) reasons.add("mini-graph-card with an empty `entities` list (the card shows nothing)");
      const hours = mgNum(card.hours_to_show) ?? 24;
      if (Number.isNaN(hours) || (Number.isFinite(hours) && !Number.isInteger(hours)) || hours < 1) {
        reasons.add("mini-graph-card `hours_to_show` that isn't a whole number of hours");
      }
      const map = Array.isArray(card.state_map) ? card.state_map : [];
      if (map.some((m) => m == null)) reasons.add("mini-graph-card with an empty `state_map` entry (the card shows an error)");
      if (entities) {
        const numeric = (e: unknown) => {
          if (isObj(e) && (e.show_graph === false || (typeof e.attribute === "string" && e.attribute))) return true;
          const id = isObj(e) ? e.entity : e;
          return typeof id !== "string" || ["sensor", "input_number", "number", "counter"].includes(id.split(".")[0]);
        };
        if (map.length === 0 && !entities.every(numeric)) reasons.add("Add a `state_map` for nonnumeric states. The real mini-graph-card shows no graph either.");
      }
      if (Array.isArray(card.color_thresholds) && card.color_thresholds.length > 0) {
        const th = card.color_thresholds;
        const valued = (i: number) => isObj(th[i]) && mgNum(th[i].value) !== null;
        if (!valued(0) || !valued(th.length - 1)) {
          reasons.add("mini-graph-card `color_thresholds` without a first and last `value`");
        }
        for (const entry of th) {
          const c = isObj(entry) && typeof entry.color === "string" ? entry.color : "";
          if (!isPlainCssColor(c)) reasons.add("mini-graph-card `color_thresholds` color that isn't a plain CSS color");
        }
      }
      // JSON objects with a non-callable toString throw from String(); serialize objects directly as org.json does.
      const coerce = (v: unknown): string => (typeof v === "string" ? v : v === null ? "null" : typeof v === "object" ? JSON.stringify(v) : String(v));
      const colors: string[] = [];
      if (typeof card.line_color === "string") colors.push(card.line_color);
      else if (Array.isArray(card.line_color)) {
        for (const c of card.line_color) colors.push(c == null ? "" : coerce(c));
      }
      if (entities) {
        for (const e of entities) {
          if (isObj(e) && "color" in e && e.color !== undefined) {
            const c = coerce(e.color);
            if (c.length > 0) colors.push(c);
          }
        }
      }
      // MiniGraphCompat.drawableColor: a plain color, `currentColor`, a variable (with a fallback that is one too), or
      // `rgb()` and `hsl()` of variables.
      const drawable = (raw: string): boolean => {
        const v = kotlinTrim(raw);
        if (v.toLowerCase() === "currentcolor" || isPlainCssColor(v)) return true;
        if (!hasCssVar(v) || v.length > 200) return false;
        if (MINI_GRAPH_OF_VARIABLES.test(v)) return true;
        if (!startsWithCssVar(v) || findCssVarClose(v, 4) !== v.length - 1) return false;
        const comma = findCssVarComma(v, 4, v.length - 1);
        if (cssCustomPropertyName(v, 4, comma >= 0 ? comma : v.length - 1) === null) return false;
        if (comma < 0) return true;
        const fallback = v.slice(comma + 1, v.length - 1);
        return kotlinTrim(fallback) === "" || drawable(fallback);
      };
      // A syntactically invalid literal leaves the stylesheet in force. Invalid var() fallbacks behave differently.
      if (colors.some((c) => !drawable(c) && !invalidGraphPaint(c))) {
        reasons.add("Use a CSS color or theme variable. Vitro needs the web view for this mini-graph-card color.");
      }
      const ownCss: string[] = [];
      const collectStrings = (v: unknown) => {
        if (typeof v === "string") ownCss.push(v);
        else if (Array.isArray(v)) for (const item of v) collectStrings(item);
        else if (isObj(v)) for (const item of Object.values(v)) collectStrings(item);
      };
      collectStrings(card.card_mod);
      collectStrings(card.style);
      const ownNames = new Set(ownCss.flatMap(cssDeclaredVarNames));
      if (ownNames.size > 0 && colors.some((c) => cssVarNames(c).some((name) => ownNames.has(name)))) {
        reasons.add("mini-graph-card color from a variable its own card_mod sets");
      }
      break;
    }
  }
}

/** Check bounded dashboard text against the same named rule as the other two checkers. */
function invalidGraphPaint(color: string): boolean {
  if (color.length > 200) return false;
  const walk = new Walk(NATIVE_OPTIONS, "mini-graph-card");
  walk.check(kotlinTrim(color).toLowerCase(), "@miniGraphInvalidPaint", "line_color", null);
  return walk.reasons.size === 0;
}

/** MiniGraphCompat's pattern of the same name. */
const MINI_GRAPH_OF_VARIABLES = /^(?:rgb|hsl)a?\((?:[ \t\r\n0-9.,%/]|var\([ \t\r\n]*--[A-Za-z0-9_-]+[ \t\r\n]*\))+\)$/i;

/**
 * Whether mini-graph-card's own `buildConfig` throws for [card] (MiniGraphCompat.refused): Home Assistant draws its error
 * card then, and so does Vitro, whatever else is in the config.
 */
function miniGraphRefuses(card: Obj): boolean {
  if (!Array.isArray(card.entities)) return true;
  if (card.line_color_above || card.line_color_below) return true;
  if (Array.isArray(card.state_map) && card.state_map.some((m) => m == null)) return false;
  const stops = card.color_thresholds;
  if (!Array.isArray(stops) || stops.length === 0) return false;
  const ends = [stops[0], stops[stops.length - 1]];
  return !ends.some((s) => s == null) && ends.some((s) => !isObj(s) || s.value == null);
}

/** CSS Color Module 4 named colors plus `transparent`, matching ButtonCardCss.CSS_NAMED_COLORS (not HA palette `amber`). */
const CSS_NAMED_COLORS = new Set(
  ("aliceblue antiquewhite aqua aquamarine azure beige bisque black blanchedalmond blue blueviolet brown burlywood " +
    "cadetblue chartreuse chocolate coral cornflowerblue cornsilk crimson cyan darkblue darkcyan darkgoldenrod darkgray " +
    "darkgreen darkgrey darkkhaki darkmagenta darkolivegreen darkorange darkorchid darkred darksalmon darkseagreen " +
    "darkslateblue darkslategray darkslategrey darkturquoise darkviolet deeppink deepskyblue dimgray dimgrey dodgerblue " +
    "firebrick floralwhite forestgreen fuchsia gainsboro ghostwhite gold goldenrod gray green greenyellow grey honeydew " +
    "hotpink indianred indigo ivory khaki lavender lavenderblush lawngreen lemonchiffon lightblue lightcoral lightcyan " +
    "lightgoldenrodyellow lightgray lightgreen lightgrey lightpink lightsalmon lightseagreen lightskyblue lightslategray " +
    "lightslategrey lightsteelblue lightyellow lime limegreen linen magenta maroon mediumaquamarine mediumblue " +
    "mediumorchid mediumpurple mediumseagreen mediumslateblue mediumspringgreen mediumturquoise mediumvioletred " +
    "midnightblue mintcream mistyrose moccasin navajowhite navy oldlace olive olivedrab orange orangered orchid " +
    "palegoldenrod palegreen paleturquoise palevioletred papayawhip peachpuff peru pink plum powderblue purple " +
    "rebeccapurple red rosybrown royalblue saddlebrown salmon sandybrown seagreen seashell sienna silver skyblue " +
    "slateblue slategray slategrey snow springgreen steelblue tan teal thistle tomato transparent turquoise violet wheat " +
    "white whitesmoke yellow yellowgreen").split(" "),
);
const KOTLIN_DOUBLE = /^[+-]?(?:NaN|Infinity|(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?[fFdD]?)$/;
const KOTLIN_HEX_DOUBLE = /^([+-]?)0[xX]([0-9a-fA-F]+(?:\.[0-9a-fA-F]*)?|\.[0-9a-fA-F]+)[pP]([+-]?[0-9]+)[fFdD]?$/;
const CSS_HEX_COLOR = /^#(?:[0-9a-f]{3}|[0-9a-f]{4}|[0-9a-f]{6}|[0-9a-f]{8})$/;
const CSS_NUM_4 = /^[+-]?(?:\d+(?:\.\d+)?|\.\d+)(?:e[+-]?\d+)?$/;

function isCssAsciiSpace(c: number): boolean {
  return c === 0x20 || c === 0x09 || c === 0x0a || c === 0x0d || c === 0x0c;
}

function trimCssAscii(s: string): string {
  let a = 0;
  let b = s.length;
  while (a < b && isCssAsciiSpace(s.charCodeAt(a))) a++;
  while (b > a && isCssAsciiSpace(s.charCodeAt(b - 1))) b--;
  return s.slice(a, b);
}

function splitCssAsciiSpaces(s: string): string[] {
  const out: string[] = [];
  let i = 0;
  while (i < s.length) {
    while (i < s.length && isCssAsciiSpace(s.charCodeAt(i))) i++;
    if (i >= s.length) break;
    const start = i;
    while (i < s.length && !isCssAsciiSpace(s.charCodeAt(i))) i++;
    out.push(s.slice(start, i));
  }
  return out;
}

function parseCss4Num(tok: string): boolean {
  return CSS_NUM_4.test(tok) && Number.isFinite(Number(tok));
}

function parseCss4Hue(tok: string, allowNone: boolean): boolean {
  if (allowNone && tok === "none") return true;
  let num = tok;
  let mult = 1;
  if (tok.endsWith("grad")) {
    num = tok.slice(0, -4);
    mult = 0.9;
  } else if (tok.endsWith("turn")) {
    num = tok.slice(0, -4);
    mult = 360;
  } else if (tok.endsWith("deg")) {
    num = tok.slice(0, -3);
  } else if (tok.endsWith("rad")) {
    num = tok.slice(0, -3);
    mult = 180 / Math.PI;
  }
  return parseCss4Num(num) && Number.isFinite(Number(num) * mult);
}

function parseCss4PctOrNum(tok: string, requirePct: boolean, allowNone: boolean): boolean {
  if (allowNone && tok === "none") return true;
  const pct = tok.endsWith("%");
  if (requirePct && !pct) return false;
  return parseCss4Num(pct ? tok.slice(0, -1) : tok);
}

function splitCss4SpaceAlpha(inner: string): [string[], string | null] | null {
  const slash = inner.indexOf("/");
  let mainPart = inner;
  let alpha: string | null = null;
  if (slash >= 0) {
    if (inner.indexOf("/", slash + 1) >= 0) return null;
    mainPart = trimCssAscii(inner.slice(0, slash));
    alpha = trimCssAscii(inner.slice(slash + 1));
    if (!alpha) return null;
    for (let i = 0; i < alpha.length; i++) if (isCssAsciiSpace(alpha.charCodeAt(i))) return null;
  }
  return [splitCssAsciiSpaces(mainPart), alpha];
}

function isCssColor4Function(s: string): boolean {
  const open = s.indexOf("(");
  if (open <= 0 || !s.endsWith(")")) return false;
  const fn = s.slice(0, open);
  const inner = trimCssAscii(s.slice(open + 1, -1));
  if (!inner) return false;
  if (fn === "rgb" || fn === "rgba") {
    if (inner.includes(",")) {
      if (inner.includes("/")) return false;
      const parts = inner.split(",").map(trimCssAscii);
      if (parts.length !== 3 && parts.length !== 4) return false;
      const isPct = parts[0].endsWith("%");
      if (parts[1].endsWith("%") !== isPct || parts[2].endsWith("%") !== isPct) return false;
      return (
        parseCss4PctOrNum(parts[0], false, false) &&
        parseCss4PctOrNum(parts[1], false, false) &&
        parseCss4PctOrNum(parts[2], false, false) &&
        (parts.length === 3 || parseCss4PctOrNum(parts[3], false, false))
      );
    }
    const split = splitCss4SpaceAlpha(inner);
    if (!split) return false;
    const [ch, alpha] = split;
    if (ch.length !== 3) return false;
    return (
      parseCss4PctOrNum(ch[0], false, true) &&
      parseCss4PctOrNum(ch[1], false, true) &&
      parseCss4PctOrNum(ch[2], false, true) &&
      (alpha === null || parseCss4PctOrNum(alpha, false, true))
    );
  }
  if (fn === "hsl" || fn === "hsla") {
    if (inner.includes(",")) {
      if (inner.includes("/")) return false;
      const parts = inner.split(",").map(trimCssAscii);
      if (parts.length !== 3 && parts.length !== 4) return false;
      return (
        parseCss4Hue(parts[0], false) &&
        parseCss4PctOrNum(parts[1], true, false) &&
        parseCss4PctOrNum(parts[2], true, false) &&
        (parts.length === 3 || parseCss4PctOrNum(parts[3], false, false))
      );
    }
    const split = splitCss4SpaceAlpha(inner);
    if (!split) return false;
    const [ch, alpha] = split;
    if (ch.length !== 3) return false;
    return (
      parseCss4Hue(ch[0], true) &&
      parseCss4PctOrNum(ch[1], false, true) &&
      parseCss4PctOrNum(ch[2], false, true) &&
      (alpha === null || parseCss4PctOrNum(alpha, false, true))
    );
  }
  if (fn === "hwb") {
    if (inner.includes(",")) return false;
    const split = splitCss4SpaceAlpha(inner);
    if (!split) return false;
    const [ch, alpha] = split;
    if (ch.length !== 3) return false;
    return (
      parseCss4Hue(ch[0], true) &&
      parseCss4PctOrNum(ch[1], false, true) &&
      parseCss4PctOrNum(ch[2], false, true) &&
      (alpha === null || parseCss4PctOrNum(alpha, false, true))
    );
  }
  return false;
}

function kotlinTrim(s: string): string {
  let a = 0;
  let b = s.length;
  while (a < b && isKotlinWhitespace(s.charCodeAt(a))) a++;
  while (b > a && isKotlinWhitespace(s.charCodeAt(b - 1))) b--;
  return s.slice(a, b);
}

/** Leading/trailing [\x00-\x20]* stripped by Java Double.parseDouble / Kotlin's ScreenFloatValueRegEx. */
function trimAsciiControl(s: string): string {
  let a = 0;
  let b = s.length;
  while (a < b && s.charCodeAt(a) <= 0x20) a++;
  while (b > a && s.charCodeAt(b - 1) <= 0x20) b--;
  return s.slice(a, b);
}

function parseHexDouble(m: RegExpExecArray): number {
  const sign = m[1] === "-" ? -1 : 1;
  const [intPart, fracPart = ""] = m[2].split(".");
  const digits = (intPart + fracPart).replace(/^0+/, "");
  if (!digits) return sign * 0;
  const exp = Number(m[3]) - fracPart.length * 4;
  let val = Number.parseInt(digits, 16);
  if (exp > 1023) val = val * 2 ** 512 * 2 ** (exp - 512);
  else if (exp < -1022) val = val * 2 ** -512 * 2 ** (exp + 512);
  else val *= 2 ** exp;
  return sign * val;
}

function resolveVarFallback(raw: string): string {
  let s = raw;
  for (let depth = 0; depth < 8 && hasCssVar(s); depth++) {
    let out = "";
    let i = 0;
    while (i < s.length) {
      const at = indexOfCssVar(s, i);
      if (at < 0) { out += s.slice(i); break; }
      out += s.slice(i, at);
      const close = findCssVarClose(s, at + 4);
      if (close < 0) { out += s.slice(at); break; }
      const comma = findCssVarComma(s, at + 4, close);
      const name = cssCustomPropertyName(s, at + 4, comma >= 0 ? comma : close);
      if (name === null) {
        out += s.slice(at, close + 1);
      } else {
        out += comma >= 0 ? kotlinTrim(s.slice(comma + 1, close)) : "";
      }
      i = close + 1;
    }
    if (out === s) break;
    s = out;
  }
  return kotlinTrim(s);
}

function isPlainCssColor(raw: string): boolean {
  const s = resolveVarFallback(raw).toLowerCase();
  if (!s) return false;
  if (CSS_NAMED_COLORS.has(s) || CSS_HEX_COLOR.test(s)) return true;
  return isCssColor4Function(s) || cssPaint(s, "mix", CSS_NAMED_COLORS);
}

const OPEN_TAG = /<([a-zA-Z][a-zA-Z0-9-]*)/g;

/** Tags HA's Markdown sanitizer keeps that Vitro doesn't draw (CardCompat.markdownReasons): they send the view to HA. */
function markdownReasons(content: string): string[] {
  const reasons = new Set<string>();
  for (const m of content.matchAll(OPEN_TAG)) {
    const tag = m[1].toLowerCase();
    if (has(UNDRAWN_MARKDOWN_TAGS, tag)) reasons.add(`Markdown \`<${tag}>\` (${UNDRAWN_MARKDOWN_TAGS[tag]}) isn't drawn natively`);
  }
  return [...reasons];
}

// ---- card_mod ----

/** Which CSS a sheet holds, so selectors and properties are checked against what Vitro draws there. */
type Sheet = "card" | "stack" | "markdownCard" | "markdownContent" | "clockCard" | "clockDigital";

/** Whether a style's Jinja, first opening mark to last closing one, names card-mod's `browser` (`CardModTemplate.named`). */
const namesBrowser = (css: string) => /\bbrowser\b/.test(css.match(/\{[{%][\s\S]*[}%]\}/)?.[0] ?? "");

function checkCardMod(card: Obj, type: string, reasons: Set<string>, notes: Set<string>) {
  const cardMod = card.card_mod;
  if (!isObj(cardMod)) return;
  for (const key of Object.keys(cardMod)) {
    if (key === "style" || key === "class") continue;
    if (!has(CARD_MOD_OTHER_KEYS, key)) notes.add(`card_mod \`${key}:\` is ignored`);
  }
  const style = cardMod.style;
  const sheets: [string, string][] = [];
  if (typeof style === "string") sheets.push([".", style]);
  else if (isObj(style)) {
    for (const [k, v] of Object.entries(style)) {
      if (typeof v === "string") sheets.push([k, v]);
      else {
        // A nested selector map walks further into shadow roots than Vitro models.
        if (!pathFindsNothing(type, k)) reasons.add(`card_mod path \`${redactAttributeValues(k)}\` nests further into the card's shadow DOM, which Vitro doesn't model`);
        sheets.push([k, ""]);
      }
    }
  }
  if (type === "markdown" && textApart(sheets.map(([, css]) => css))) {
    reasons.add("card_mod `.` `text-shadow` isn't drawn natively");
  }
  const allowed = has(CARD_MOD_SHEETS, type) ? CARD_MOD_SHEETS[type] : CARD_MOD_SHEETS["*"];
  const notApplied = has(CARD_MOD_NOT_APPLIED, type) ? CARD_MOD_NOT_APPLIED[type] : null;
  for (const [key, css] of sheets) {
    if (pathFindsNothing(type, key)) {
      notes.add(noEffect(redactAttributeValues(key), "path"));
      continue;
    }
    if (!allowed.includes(key)) {
      reasons.add(`card_mod path \`${redactAttributeValues(key)}\` styles the card's inner DOM, which Vitro doesn't model`);
      continue;
    }
    if (css.trim() === "") continue;
    // An ID card-mod makes up for each browser: only its own script has one.
    if (namesBrowser(css)) reasons.add(`card_mod \`${key}\` \`browser\` isn't supported here`);
    const sheet: Sheet =
      key === "ha-markdown$"
        ? "markdownContent"
        : key === "hui-clock-card-digital$"
          ? "clockDigital"
          : type === "markdown"
            ? "markdownCard"
            : type === "clock"
              ? "clockCard"
              : STACK_TYPES.has(type)
                ? "stack"
                : "card";
    if (notApplied !== null && key === ".") {
      // Vitro doesn't apply this sheet yet: its properties are one known gap. A selector reaching into the card's
      // DOM still needs the island, as it would on any card.
      checkSheet(card, type, key, css, sheet, reasons, new Set(), new Set());
      notes.add(`card_mod on \`${type}\`: known gap, ${plain(notApplied)}`);
    } else {
      checkSheet(card, type, key, css, sheet, reasons, reasons, notes);
      if (sheet === "card") for (const name of unreadVariables(card, type, css)) notes.add(gap("card variable", `\`--${name}\` on \`${type}\``));
    }
  }
}

/** CardVariables.unread: the variables Vitro knows that a card's own sheet sets where neither it nor a card in it reads them. */
function unreadVariables(card: Obj, type: string, css: string): string[] {
  const passesOn = CONTAINERS.has(type) || type === "custom:auto-entities" || type === "entity-filter" || "card" in card || "cards" in card;
  if (!css.includes("--ha-") || passesOn) return [];
  const names = new Set([...stripCssComments(css).matchAll(/--(ha-[a-z0-9-]+)\s*:/g)].map((m) => m[1]));
  return [...names].filter((name) => {
    const readers = Object.entries(CARD_VARIABLE_READERS).find(([start]) => name.startsWith(start))?.[1];
    const otherStyle = name.startsWith(card.heading_style === "subtitle" ? "ha-heading-card-title-" : "ha-heading-card-subtitle-");
    return CARD_VARIABLES.has(name) && readers !== undefined && (!readers.includes(type) || otherStyle);
  });
}

const TPL = "__vitro_tpl__";
const JINJA_BLOCK = /\{%[\s\S]*?%\}|\{#[\s\S]*?#\}/g;
const JINJA_EXPR = /\{\{[\s\S]*?\}\}/g;
const JINJA_ANY = /\{%[\s\S]*?%\}|\{\{[\s\S]*?\}\}|\{#[\s\S]*?#\}/g;
const HARMLESS_AT_RULES = new Set(["keyframes", "-webkit-keyframes", "charset"]);
const OFFSETS = ["top", "right", "bottom", "left"];
const PLACEMENT = new Set(["position", "width", "transform", ...OFFSETS]);
const UNSET = new Set(["auto", "unset", "initial"]);

/**
 * Which characters of the sheet are quoted text (ThemeResolver.quotedChars): a string, its quotes included, or a
 * backslash escape and the character after it. A brace, `;` or `,` there isn't structure (`--label: "{ ; }"`).
 */
function quotedChars(css: string): boolean[] {
  const quoted = new Array<boolean>(css.length).fill(false);
  let quote = "";
  let i = 0;
  while (i < css.length) {
    const c = css[i];
    if (c === "\\" && i + 1 < css.length) {
      quoted[i] = quoted[i + 1] = true;
      i += 2;
      continue;
    }
    if (quote) {
      quoted[i] = true;
      if (c === quote || c === "\n") quote = "";
    } else if (c === '"' || c === "'") {
      quoted[i] = true;
      quote = c;
    }
    i++;
  }
  return quoted;
}

/** A rule body split into declarations at each `;` outside quoted text and parentheses (ThemeResolver.splitDeclarations). */
function splitDeclarations(body: string): string[] {
  const quoted = quotedChars(body);
  const out: string[] = [];
  let parens = 0;
  let start = 0;
  for (let i = 0; i < body.length; i++) {
    if (quoted[i]) continue;
    const c = body[i];
    if (c === "(") parens++;
    else if (c === ")" && parens > 0) parens--;
    else if (c === ";" && parens === 0) {
      out.push(body.slice(start, i));
      start = i + 1;
    }
  }
  out.push(body.slice(start));
  return out;
}

type Decl = { name: string; value: string; important: boolean };

/** The sheet's rules as the browser reads them (ThemeResolver.cssRulesImportant): at-rules and bare declarations left out. */
function cssRules(css: string): { selector: string; decls: Decl[] }[] {
  const cleaned = stripCssComments(css).replace(JINJA_ANY, " ");
  const out: { selector: string; decls: Decl[] }[] = [];
  let depth = 0;
  let segStart = 0;
  let bodyStart = 0;
  let selector = "";
  const quoted = quotedChars(cleaned);
  for (let i = 0; i < cleaned.length; i++) {
    if (quoted[i]) continue;
    const c = cleaned[i];
    if (c === "{") {
      if (depth === 0) {
        selector = cleaned.slice(segStart, i).trim();
        bodyStart = i + 1;
      }
      depth++;
    } else if (c === "}" && depth > 0) {
      depth--;
      if (depth === 0) {
        const decls: Decl[] = [];
        for (const d of splitDeclarations(cleaned.slice(bodyStart, i))) {
          const colon = d.indexOf(":");
          if (colon <= 0) continue;
          const name = d.slice(0, colon).trim().toLowerCase();
          const raw = d.slice(colon + 1);
          const value = raw.replace(/\s*!\s*important\s*$/i, "").trim();
          if (name && value) decls.push({ name, value, important: /\s*!\s*important\s*$/i.test(raw) });
        }
        if (selector && !selector.startsWith("@")) out.push({ selector, decls });
        segStart = i + 1;
      }
    } else if (c === ";" && depth === 0) segStart = i + 1;
  }
  return out;
}

/**
 * The names of at-rules at the top level of a sheet (`@media`, `@keyframes`, ...), as CardCompat.topLevelAtRules finds
 * them: an `@` counts only where a rule can start (the start of the sheet, or after a `}` or `;`, whitespace aside) and
 * outside quoted strings and parentheses, so `url(/local/a@home.png)` or `[data-label="@media"]` isn't one.
 */
export function topLevelAtRules(css: string): string[] {
  const out: string[] = [];
  let depth = 0;
  let parens = 0;
  let quote = "";
  let ruleStart = true;
  for (let i = 0; i < css.length; i++) {
    const c = css[i];
    if (c === "\\") i++;
    else if (quote) {
      if (c === quote || c === "\n") quote = "";
    } else if (c === '"' || c === "'") quote = c;
    else if (c === "(") parens++;
    else if (c === ")" && parens > 0) parens--;
    else if (c === "{") depth++;
    else if (c === "}" && depth > 0) depth--;
    else if (c === "@" && depth === 0 && parens === 0 && ruleStart) {
      const m = css.slice(i).match(/^@([a-zA-Z-]+)/);
      if (m) out.push(m[1].toLowerCase());
    }
    if (!/\s/.test(c)) ruleStart = !quote && (c === "{" || c === "}" || c === ";");
  }
  return out;
}

/**
 * A sheet with the rules of each `@media` block, nested ones too, whose query `holds`; any other block stays for the
 * readers to skip (the engine's CssMedia.resolve, css-media-cases.json).
 */
export function resolveMedia(css: string, holds: (query: string) => boolean): string {
  if (!/@media/i.test(css)) return css;
  let out = "";
  let from = 0;
  let depth = 0;
  let ruleStart = true;
  for (let i = 0; i < css.length; ) {
    const past = skipCssToken(css, i);
    if (past > i) {
      if (/["'\\]/.test(css[i]) || css.startsWith("{{", i)) ruleStart = false;
      i = past;
      continue;
    }
    const block = depth === 0 && ruleStart ? mediaBlock(css, i) : null;
    if (block) {
      const [open, close] = block;
      const query = css.slice(i + 6, open).trim();
      if (query === "" || holds(query)) {
        out += css.slice(from, i) + resolveMedia(css.slice(open + 1, close), holds);
        from = close + 1;
      }
      i = close + 1;
      continue;
    }
    const c = css[i];
    if (c === "{") depth++;
    else if (c === "}" && depth > 0) depth--;
    if (!/\s/.test(c)) ruleStart = c === "}" || c === ";";
    i++;
  }
  return out + css.slice(from);
}

/** The `{` and the `}` of the `@media` block that starts at `at`, or null when none does or it isn't closed. */
function mediaBlock(css: string, at: number): [number, number] | null {
  if (!/^@media(?![\w-])[\s\S]/i.test(css.slice(at, at + 7))) return null;
  let open = -1;
  let depth = 0;
  for (let i = at + 6; i < css.length; ) {
    const past = skipCssToken(css, i);
    if (past > i) {
      i = past;
      continue;
    }
    const c = css[i];
    if (c === ";" && open < 0) return null;
    if (c === "{") {
      if (open < 0) open = i;
      depth++;
    } else if (c === "}" && --depth <= 0) return open < 0 ? null : [open, i];
    i++;
  }
  return null;
}

/** Past the escape, comment, string or template that starts at `i`; `i` itself when none does. */
function skipCssToken(css: string, i: number): number {
  const past = (end: string) => {
    const at = css.indexOf(end, i + 2);
    return at < 0 ? css.length : at + end.length;
  };
  const c = css[i];
  if (c === "\\") return Math.min(i + 2, css.length);
  if (css.startsWith("/*", i)) return past("*/");
  if (css.startsWith("{{", i)) return past("}}");
  if (css.startsWith("{%", i)) return past("%}");
  if (css.startsWith("{#", i)) return past("#}");
  if (c !== '"' && c !== "'") return i;
  let j = i + 1;
  while (j < css.length && css[j] !== c && css[j] !== "\n") j += css[j] === "\\" ? 2 : 1;
  return Math.min(j + 1, css.length);
}

/** One condition of a media query, in its brackets (MediaQuery.kt, mediaQuery in native-options.json). */
const MEDIA_TYPE_PREFIX = /^(?:only\s+)?(?:screen|all)$/i;
const MEDIA_CLASSIC = /^\(\s*(?:(?:min|max)-)?(?:width|height)\s*:\s*(?:(?:\d+(?:\.\d+)?|\.\d+)(?:px|em|rem)|0+(?:\.0+)?|\.0+)\s*\)$/i;
const MEDIA_RANGE_R = /^\(\s*(?:width|height)\s*(?:<=|>=|<|>|=)\s*(?:(?:\d+(?:\.\d+)?|\.\d+)(?:px|em|rem)|0+(?:\.0+)?|\.0+)\s*\)$/i;
const MEDIA_RANGE_L = /^\(\s*(?:(?:\d+(?:\.\d+)?|\.\d+)(?:px|em|rem)|0+(?:\.0+)?|\.0+)\s*(?:<=|>=|<|>|=)\s*(?:width|height)\s*\)$/i;
const MEDIA_BETWEEN_LT = /^\(\s*(?:(?:\d+(?:\.\d+)?|\.\d+)(?:px|em|rem)|0+(?:\.0+)?|\.0+)\s*<=?\s*(?:width|height)\s*<=?\s*(?:(?:\d+(?:\.\d+)?|\.\d+)(?:px|em|rem)|0+(?:\.0+)?|\.0+)\s*\)$/i;
const MEDIA_BETWEEN_GT = /^\(\s*(?:(?:\d+(?:\.\d+)?|\.\d+)(?:px|em|rem)|0+(?:\.0+)?|\.0+)\s*>=?\s*(?:width|height)\s*>=?\s*(?:(?:\d+(?:\.\d+)?|\.\d+)(?:px|em|rem)|0+(?:\.0+)?|\.0+)\s*\)$/i;
const MEDIA_OTHER = /^\(\s*(?:orientation\s*:\s*(?:portrait|landscape)|hover(?:\s*:\s*(?:hover|none))?|prefers-color-scheme\s*:\s*(?:dark|light))\s*\)$/i;

function readsMediaCondition(c: string): boolean {
  return (
    MEDIA_CLASSIC.test(c) ||
    MEDIA_RANGE_R.test(c) ||
    MEDIA_RANGE_L.test(c) ||
    MEDIA_BETWEEN_LT.test(c) ||
    MEDIA_BETWEEN_GT.test(c) ||
    MEDIA_OTHER.test(c)
  );
}

/**
 * Whether Vitro reads the media query (`mediaQuery` in native-options.json, VisibilityCondition.evaluateMediaQuery): a
 * list of conditions joined with `and`, after `[only] screen` or `[only] all` or on their own. One it can't read never
 * applies its rules.
 */
function readsMediaQuery(query: string): boolean {
  return query.split(",").every((one) => {
    const parts = one.trim().split(/\s+and\s+/i);
    const conditions = parts.length > 1 && MEDIA_TYPE_PREFIX.test(parts[0]) ? parts.slice(1) : parts;
    return conditions.every(readsMediaCondition);
  });
}

type Sel =
  | { kind: "honored"; host: boolean; datePart?: string }
  | { kind: "benign" }
  | { kind: "unchecked"; selector: string }
  | { kind: "noted"; selector: string; gap: string }
  | { kind: "unsupported"; selector: string; why: string };

const INTERACTION = /:(hover|active|focus|focus-visible|focus-within)\b/;
const PSEUDO_ELEMENT = /::|:(before|after|first-line|first-letter)\b/;
const ATTRIBUTE = /\[[^\]]*\]/g;
const ATTRIBUTE_VALUE = /\[(?:"(?:\\[\s\S]|[^"\\])*"|'(?:\\[\s\S]|[^'\\])*'|\\[\s\S]|[^\]"'\\])*\]/g;
const PSEUDO = /(::?)([a-zA-Z-]+)/g;
const FUNCTIONAL = /:(not|is|where|matches|-webkit-any|has)\(/g;
const LEGACY_PSEUDO_ELEMENTS = new Set(["before", "after", "first-line", "first-letter"]);

/** True when a selector has a combinator (whitespace, `>`, `+`, `~`) outside brackets, parentheses and quotes. */
function hasCombinator(s: string): boolean {
  let depth = 0;
  let quote = "";
  for (const c of s) {
    if (quote) {
      if (c === quote) quote = "";
    } else if (c === '"' || c === "'") quote = c;
    else if (c === "(" || c === "[") depth++;
    else if (c === ")" || c === "]") {
      if (depth > 0) depth--;
    } else if (depth === 0 && (c === " " || c === ">" || c === "+" || c === "~")) return true;
  }
  return false;
}

/** True when a selector styles the card itself: `ha-card`, `:host`, `:host ha-card`, `ha-card.x` (ThemeResolver.isHostSelector). */
const CLASS_TEST = /(?:ha-card|:host)(?=[.#:\[(])[^{}]*\./i;
const CLASS_TARGET = /^(?::host\((?:\.[\w-]+)+\)(?:(?:\s*>\s*|\s+)ha-card)?|ha-card(?:\.[\w-]+)+)$/i;

function isHostSelector(selector: string): boolean {
  return splitTopLevel(selector, ",").some((raw) => {
    const s = raw.trim().toLowerCase().replace(/\s+/g, " ");
    return (
      s === "ha-card" ||
      s === ":host" ||
      s === "." ||
      s === ":host ha-card" ||
      s === ":host > ha-card" ||
      CLASS_TARGET.test(s) ||
      (s.startsWith("ha-card") &&
        s.length > 7 &&
        ".[#".includes(s[7]) &&
        !INTERACTION.test(s) &&
        !hasCombinator(s) &&
        !PSEUDO_ELEMENT.test(s.replace(ATTRIBUTE, "[]")))
    );
  });
}

/** A selector with each attribute selector's value replaced by `…`, its name and operator kept (`[src^=…]`). */
function redactAttributeValues(sel: string): string {
  return sel.replace(ATTRIBUTE_VALUE, (m) => {
    const inner = m.slice(1, -1);
    const op = inner.match(/[~|^$*]?=/);
    return op && op.index !== undefined ? `[${inner.slice(0, op.index + op[0].length)}…]` : m;
  });
}

/** Each functional pseudo-class in a selector (`:not(`, `:is(`, ...) with the range of its parentheses. */
function functionalGroups(sel: string): [string, number, number][] {
  return [...sel.matchAll(FUNCTIONAL)].map((m) => {
    const open = m.index! + m[0].length - 1;
    let depth = 0;
    let end = sel.length - 1;
    for (let k = open; k < sel.length; k++) {
      if (sel[k] === "(") depth++;
      else if (sel[k] === ")" && --depth === 0) {
        end = k;
        break;
      }
    }
    return [m[1], open, end];
  });
}

/**
 * True when the interaction state at `at` keeps the selector from matching at rest: it isn't inside a `:not()` or
 * `:has()`, and inside each enclosing `:is()` / `:where()` every alternative has an interaction state too.
 */
function rulesOutRest(sel: string, at: number, groups: [string, number, number][], memo: Map<string, boolean>): boolean {
  for (const [name, from, to] of groups) {
    if (at < from || at > to) continue;
    if (name === "not" || name === "has") return false;
    const alternatives = splitTopLevel(sel.slice(from + 1, to), ",");
    if (alternatives.some((alt) => !requiresInteraction(alt.trim(), memo))) return false;
  }
  return true;
}

function requiresInteraction(sel: string, memo: Map<string, boolean>): boolean {
  const known = memo.get(sel);
  if (known !== undefined) return known;
  const groups = functionalGroups(sel);
  const out = [...sel.matchAll(PSEUDO)].some((m) => m[1] === ":" && has(BENIGN_PSEUDO_CLASSES, m[2]) && rulesOutRest(sel, m.index!, groups, memo));
  memo.set(sel, out);
  return out;
}

/**
 * One selector against what Vitro draws for its sheet. In a Markdown or clock sheet, the engine also checks that
 * the selector matches an element Vitro rebuilds; this checker leaves that to the panel's report, so it reads any
 * other selector there as applied. Those cards are built in, so it only changes a note, never the route.
 */
function classifySelector(sel: string, sheet: Sheet): Sel {
  if (sel.includes(TPL)) return { kind: "unchecked", selector: sel.split(TPL).join("{{ … }}") };
  const norm = sel.toLowerCase().replace(/\s+/g, " ");
  if (sheet === "stack") {
    // A stack has no ha-card of its own: `ha-card …` in its sheet matches nothing in HA either.
    if (norm === ":host" || (CLASS_TARGET.test(norm) && norm.endsWith(")"))) return { kind: "honored", host: true };
    if (CLASS_TARGET.test(norm)) return { kind: "benign" };
    if (norm.startsWith("ha-card") || norm.startsWith(":host ha-card") || norm.startsWith(":host > ha-card")) return { kind: "benign" };
  } else if (isHostSelector(norm)) {
    return { kind: "honored", host: true };
  }
  let benign = false;
  let restLink = false;
  const stripped = norm.replace(ATTRIBUTE_VALUE, "[]");
  const groups = functionalGroups(stripped);
  const memo = new Map<string, boolean>();
  for (const m of stripped.matchAll(PSEUDO)) {
    const name = m[2];
    const element = m[1] === "::" || LEGACY_PSEUDO_ELEMENTS.has(name);
    if (element && has(BENIGN_PSEUDO_ELEMENTS, name)) benign = true;
    else if (element) return { kind: "unsupported", selector: sel, why: `pseudo-element \`::${name}\` isn't drawn natively` };
    else if (name === "link") restLink = true;
    else if (has(BENIGN_PSEUDO_CLASSES, name)) {
      if (rulesOutRest(stripped, m.index!, groups, memo)) benign = true;
    } else if (PSEUDO_CLASSES.has(name)) continue;
    else if (name === "host") return { kind: "unsupported", selector: sel, why: "`:host` with a selector isn't modeled" };
    else return { kind: "unsupported", selector: sel, why: `\`:${name}\` isn't evaluated natively` };
  }
  if (benign) return { kind: "benign" };
  if (restLink && sheet !== "card" && sheet !== "stack") return { kind: "noted", selector: sel, gap: ":link" };
  if (sheet === "card") return { kind: "unsupported", selector: sel, why: "it reaches inside the card, whose DOM Vitro doesn't model" };
  if (sheet === "stack") return { kind: "unsupported", selector: sel, why: "it reaches inside the stack, whose DOM Vitro doesn't model" };
  return { kind: "honored", host: false, datePart: sheet === "clockDigital" ? clockDatePart(sel) : undefined };
}

// Same two targets and specificity as CardModClasses. Only matching rules can pin a card.
function placementRank(selector: string, card: Obj, type: string): number {
  if (!CLASS_TARGET.test(selector)) {
    return isHostSelector(selector) && !CLASS_TEST.test(selector) ? 0 : -1;
  }
  const names = isObj(card.card_mod) ? card.card_mod.class : null;
  const host = new Set(typeof names === "string" ? names.split(" ") : Array.isArray(names) ? names : []);
  host.add("type-" + type.replace(":", "-"));
  const onHost = selector.startsWith(":");
  const target = onHost ? host : surfaceClasses(card, type, host);
  const required = selector.match(/\.[\w-]+/g) ?? [];
  if (!required.every((name) => target.has(name.slice(1)))) return -1;
  return 2 * (required.length + Number(onHost)) + Number(!selector.endsWith(")"));
}

function surfaceClasses(card: Obj, type: string, host: Set<string>): Set<string> {
  const names = new Set<string>();
  const enabled = (key: string, fallback = false) =>
    isObj(card[key]) ? card[key].action !== "none" : typeof card[key] === "string" && card[key] !== "" ? true : fallback;
  const action = (tap = true) => enabled("tap_action", tap) || enabled("hold_action") || enabled("double_tap_action");
  if (type === "custom:button-card") {
    for (const name of host) names.add(name);
    const blank = card.color_type === "blank-card";
    if (!blank) names.add("button-card-main");
    if (!blank && card.section_mode) names.add("section");
    const child = isObj(card.custom_fields) && Object.values(card.custom_fields).some((field) => isObj(field) && "card" in field);
    if (blank || !(child || action(Boolean(card.entity)) || enabled("press_action") || enabled("release_action"))) names.add("disabled");
  } else if (type === "markdown") {
    if (card.text_only) names.add("text-only");
    if (card.title) names.add("with-header");
    if (action(false)) names.add("action");
  } else if (type === "custom:mushroom-title-card") {
    names.add("header");
    if (card.alignment) names.add("align-" + String(card.alignment));
  } else if (type === "custom:mini-media-player") {
    const hide = isObj(card.hide) ? card.hide : {};
    if (card.group) names.add("--group");
    if (card.background) names.add("--bg");
    if (enabled("tap_action", true)) names.add("--more-info");
    if (hide.controls || hide.volume) names.add("--collapse");
    if (hide.icon && hide.name && hide.info) names.add("--flow");
  } else if (type === "custom:modern-circular-gauge") {
    if (card.header_position === "top") names.add("flex-column-reverse");
    if (action()) names.add("action");
    if (!card.show_state && card.show_icon !== false) names.add("icon-center");
  } else if (type.startsWith("custom:mushroom-") && !/^custom:mushroom-(chips|empty|template)-card$/.test(type) && card.fill_container) names.add("fill-container");
  else if (type === "custom:mini-graph-card") names.add("flex");
  else if (type === "custom:clock-weather-card" && enabled("tap_action", true)) names.add("clickable");
  else if ((type === "clock" || type === "date") && card.no_background) names.add("no-background");
  else if (type === "empty-state" && card.content_only) names.add("content-only");
  else if ((type === "entity" || type === "gauge") && action()) names.add("action");
  else if (type === "picture" && action()) names.add("clickable");
  else if (type === "weather-forecast" && !action()) names.add("no-action");
  else if (type === "home-summary" && card.summary === "alerts") names.add("alert");
  else if (type === "iframe" && card.hide_background) names.add("hide-background");
  else if (type === "logbook" && !card.title) names.add("no-header");
  else if ((type === "todo-list" || type === "shopping-list") && "title" in card) names.add("has-header");
  return names;
}

function checkSheet(card: Obj, type: string, key: string, rawCss: string, sheet: Sheet, reasons: Set<string>, propertyReasons: Set<string>, notes: Set<string>) {
  // Template blocks go; expressions become a placeholder so the shape around them still parses.
  // The rules in an `@media` Vitro can read are drawn at some size of the page, so they're checked as any other.
  const css = stripCssComments(resolveMedia(rawCss, readsMediaQuery)).replace(JINJA_BLOCK, " ").replace(JINJA_EXPR, TPL);
  for (const at of topLevelAtRules(css)) {
    if (!HARMLESS_AT_RULES.has(at)) reasons.add(`card_mod \`@${at}\` rules aren't evaluated natively`);
  }
  let parsed = cssRules(css);
  if (type === TITLE_CARD && sheet === "card") {
    const selectors = (list: string) => splitTopLevel(list, ",");
    const { own, rest } = splitTitle(parsed, selectors);
    for (const d of own) if (!drawsTitle(d, selectors, isPlainCssColor)) propertyReasons.add(`card_mod \`${key}\` \`${d.name}: ${shownValue(d.value)}\` isn't supported here`);
    parsed = rest;
  }
  const own = ownClasses(isObj(card.card_mod) ? card.card_mod.class : null);
  const rules = parsed.map(({ selector, decls }) => ({
    selector, decls,
    verdicts: splitTopLevel(selector, ",")
      .map((p) => p.trim())
      .filter((p) => p !== "")
      .map((p) => {
        if (key === "." && CLASS_TEST.test(p) && isHostSelector(p)) {
          if (!CLASS_TARGET.test(p)) {
            notes.add(`card_mod on ${type}: Vitro skips this compound class selector`);
          } else if (/^ha-card\./i.test(p) && p.split(".").slice(1).some((name) => LIVE_SURFACE_CLASSES[type]?.includes(name))) {
            notes.add(`card_mod on ${type}: Vitro cannot track a class that depends on state or layout`);
          }
        }
        if (sheet === "card" && findsNothing(type, p, own)) {
          notes.add(noEffect(redactAttributeValues(key), `\`${redactAttributeValues(p)}\``));
          return { kind: "benign" } as Sel;
        }
        return classifySelector(p, sheet);
      }),
  }));
  // Every rule on the card itself merges into one style, so the position that wins there pins the card for all of
  // them; as in the browser, the last `!important` one wins, else the last one. The offsets settle the same way.
  const hostDecls = rules
    .filter((r) => r.verdicts.some((v) => v.kind === "honored" && v.host))
    .filter((r) => r.decls.some((d) => PLACEMENT.has(d.name)))
    .map((r) => ({
      decls: r.decls,
      rank: splitTopLevel(r.selector, ",").reduce((best, part) => Math.max(best, placementRank(part.trim(), card, type)), -1),
    }))
    .filter((r) => r.rank >= 0)
    .sort((a, b) => a.rank - b.rank)
    .flatMap((r) => r.decls);
  const hostPlacement: Record<string, string> = {};
  for (const name of PLACEMENT) {
    const all = hostDecls.filter((d) => d.name === name);
    const win = [...all].reverse().find((d) => d.important) ?? all[all.length - 1];
    if (win) hostPlacement[name] = win.value.trim().toLowerCase();
  }
  const surfaceSheet = sheet === "card" || sheet === "markdownCard" || sheet === "clockCard";
  if (surfaceSheet && (hostPlacement.position === "fixed" || hostPlacement.position === "absolute")) {
    const problem = pinnedGeometryProblem(hostPlacement);
    if (problem) propertyReasons.add(`card_mod \`${key}\` pinned card: ${problem}`);
  }
  const shownKey = redactAttributeValues(key);
  for (const { decls, verdicts } of rules) {
    // card-mod keeps `!important`; the cascade inside Markdown and the clock doesn't honor it yet.
    if (sheet !== "card" && sheet !== "stack" && decls.some((d) => d.important) && verdicts.some((v) => v.kind === "honored")) {
      notes.add(gap("!important", `card_mod \`${key}\` \`!important\``));
    }
    for (const v of verdicts) {
      if (v.kind === "unsupported") reasons.add(`card_mod \`${shownKey}\` selector \`${redactAttributeValues(v.selector)}\`: ${v.why}`);
      else if (v.kind === "unchecked") notes.add(gap("templated selector", `card_mod \`${shownKey}\` \`${redactAttributeValues(v.selector)}\``));
      else if (v.kind === "noted") notes.add(gap(v.gap, `card_mod \`${shownKey}\` \`${redactAttributeValues(v.selector)}\``));
    }
    const honored = verdicts.filter((v): v is Extract<Sel, { kind: "honored" }> => v.kind === "honored");
    if (honored.length === 0) continue;
    const host = honored.some((v) => v.host);
    const ignoresFontWeight =
      type === "custom:mushroom-template-card" &&
      (!("features" in card) || card.features == null || (Array.isArray(card.features) && card.features.length === 0));
    const dateParts = new Set(honored.flatMap((v) => (v.datePart === undefined ? [] : [v.datePart])));
    for (const { name, value } of decls) {
      for (const part of dateParts) {
        if (clockDateUndrawn(part, name, value, isCheckable(value)) && !clockDateHasNoWidth(name, value, decls)) propertyReasons.add(`card_mod \`${key}\` \`${part} { ${name}: ${shownValue(value)} }\` isn't drawn natively`);
      }
    }
    const others = dateParts.size > 0 && honored.every((v) => v.datePart !== undefined) ? decls.filter((d) => !clockDateSettles(d.name)) : decls;
    checkDeclarations(type, key, others, sheet, host, host ? hostPlacement : {}, ignoresFontWeight, propertyReasons, notes);
  }
}

const PINNED_SIZE = /^-?[\d.]+(px|dp|%|r?em)?$/;
const TRANSLATE = /^(translate[xy]?)\((.*)\)$/;
const CENTER_OR_ZERO = new Set(["-50%", "0", "0px", "0%"]);
const BORDER_STYLE_WORDS = new Set(["dashed", "dotted", "double", "groove", "ridge", "inset", "outset"]);
const GLOW = /^0(px)?\s+0(px)?\s/;

/**
 * A value as the report shows it, as the engine's `CardCompat.loggable` writes it: `url(…)`, a quoted string that
 * looks like an address (in `image-set()` or anywhere) as `"…"`, and cut at 80 characters.
 */
function shownValue(value: string): string {
  const safe = value
    .trim()
    .replace(/url\(\s*(?:"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|(?:\\.|[^)\\])*)\s*\)/gi, "url(…)")
    .replace(/"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'/g, (q) => {
      const inner = q.slice(1, -1).trim();
      return inner.includes("://") || inner.startsWith("/") || inner.includes("?") || inner.includes("=") || /image-set\(/i.test(value) ? '"…"' : q;
    });
  return safe.length <= 80 ? safe : `${safe.slice(0, 80)}…`;
}

const BORDER_WIDTH_WORDS: Record<string, number> = { thin: 1, medium: 3, thick: 5 };
const BORDER_KNOWN_LEN = /^\+?((?:\d+(?:\.\d+)?|\.\d+)(?:e[+-]?\d+)?)(px|r?em|pt|pc|in|cm|mm|q)?$/i;
const BORDER_ZERO_LEN = /^[+-]?(?:0+(?:\.0*)?|\.0+)(?:e[+-]?\d+)?(?:[a-z]+)?$/i;
const BORDER_UNIT_PX: Record<string, number> = {
  px: 1, em: 14, rem: 14, in: 96, pt: 96 / 72, pc: 16, cm: 96 / 2.54, mm: 96 / 25.4, q: 96 / 101.6,
};
const BORDER_BROWSER_ONLY = /\b(?:round|mod|rem|abs|hypot|sign|sqrt|pow|exp|log|sin|cos|tan|env)\(|\d(?:e[+-]?\d+)?(?:[sld]?v(?:w|h|i|b|min|max)|r?(?:ex|ch|cap|ic|lh)|cq(?:w|h|i|b|min|max))\b/i;

function evalSimpleBorderExpr(expr: string): number | null {
  const s = expr.trim().toLowerCase();
  const fn = /^(calc|min|max|clamp)\((.*)\)$/.exec(s);
  if (!fn) {
    if (BORDER_ZERO_LEN.test(s)) return 0;
    const m = /^([+-]?(?:\d+(?:\.\d+)?|\.\d+))(px|r?em|pt|pc|in|cm|mm|q)?$/i.exec(s);
    if (!m) return null;
    const n = Number(m[1]);
    const u = m[2]?.toLowerCase() ?? "";
    return u ? n * BORDER_UNIT_PX[u] : n === 0 ? 0 : null;
  }
  const name = fn[1];
  const inner = fn[2].trim();
  if (name !== "calc") {
    const args = splitTopLevel(inner, ",").map(evalSimpleBorderExpr);
    if (args.some((a) => a === null) || (name === "clamp" && args.length !== 3)) return null;
    const nums = args as number[];
    const v = name === "min" ? Math.min(...nums) : name === "max" ? Math.max(...nums) : Math.max(nums[0], Math.min(nums[1], nums[2]));
    return Math.max(0, v);
  }
  const sum = /^(.+?)\s+([+-])\s+(.+)$/.exec(inner);
  if (sum) {
    const a = evalSimpleBorderExpr(sum[1]);
    const b = evalSimpleBorderExpr(sum[3]);
    return a === null || b === null ? null : Math.max(0, sum[2] === "+" ? a + b : a - b);
  }
  const mul = /^(.+?)\s*([*/])\s*([+-]?(?:\d+(?:\.\d+)?|\.\d+))$/.exec(inner);
  if (mul) {
    const a = evalSimpleBorderExpr(mul[1]);
    const b = Number(mul[3]);
    return a === null || (mul[2] === "/" && b === 0) ? null : Math.max(0, mul[2] === "*" ? a * b : a / b);
  }
  return evalSimpleBorderExpr(inner);
}

function borderWidthToken(tok: string): number | string | "unread" | null {
  const t = tok.trim().toLowerCase();
  if (t in BORDER_WIDTH_WORDS) return BORDER_WIDTH_WORDS[t];
  if (BORDER_ZERO_LEN.test(t)) return 0;
  if (/^(?:calc|min|max|clamp)\(/i.test(t)) {
    if (t.includes("%")) return null;
    if (BORDER_BROWSER_ONLY.test(t) || /\b(?:infinity|nan)\b/i.test(t)) return "unread";
    return evalSimpleBorderExpr(t) ?? `math:${t}`;
  }
  if (/^(?:round|mod|rem|abs|hypot|env)\(/i.test(t)) return "unread";
  const m = BORDER_KNOWN_LEN.exec(t);
  if (m) {
    const n = Number(m[1]);
    const u = m[2]?.toLowerCase() ?? "";
    if (!u) return n === 0 ? 0 : null;
    return n * BORDER_UNIT_PX[u];
  }
  if (/^\+?(?:\d+(?:\.\d+)?|\.\d+)(?:e[+-]?\d+)?(?:[sld]?v(?:w|h|i|b|min|max)|r?(?:ex|ch|cap|ic|lh)|cq(?:w|h|i|b|min|max))$/i.test(t)) {
    return "unread";
  }
  return null;
}

/** Whether Vitro can't draw this value of one of ha-card's own variables, and leaves the theme's (CardVariables.undrawnShape). */
function undrawnShape(name: string, value: string): boolean {
  if (name === "--ha-card-background") return backgroundProblem(value, true) !== null;
  if (name === "--ha-card-border-radius") {
    // CssRadiusReader evaluates min()/max()/clamp() on known non-percent lengths, and accepts percentages outside mixed calc()/math.
    if (BORDER_BROWSER_ONLY.test(value)) return true;
    return splitTopLevel(value.replace(/\s*\/\s*/g, " ").replace(/\s+/g, " "), " ").some((tok) => {
      const t = tok.trim().toLowerCase();
      if (!t.includes("%")) return false;
      if (/\b(?:min|max|clamp)\(/.test(t)) return true;
      return t.startsWith("calc(") && /\d(?:px|r?em|cm|mm|q|in|pc|pt)\b/.test(t);
    });
  }
  if (name === "--ha-card-box-shadow") return shadowKind(value) === "browser";
  if (name !== "--ha-card-border-width") return false;
  const trimmed = value.trim();
  if (!trimmed) return false;
  const tokens = splitTopLevel(trimmed.replace(/\s+/g, " "), " ").filter(Boolean);
  if (tokens.length === 0 || tokens.length > 4) return false;
  let first: number | string | undefined;
  let uniform = true;
  let unread = false;
  for (const tok of tokens) {
    const parsed = borderWidthToken(tok);
    if (parsed === null) return false;
    if (parsed === "unread") { unread = true; continue; }
    if (first === undefined) first = parsed;
    else if (typeof first === "number" && typeof parsed === "number") {
      if (Math.abs(parsed - first) > 1e-4) uniform = false;
    } else if (parsed !== first) {
      uniform = false;
    }
  }
  return unread || !uniform;
}

/** A templated or var() value can't be checked here: the property alone decides. */
const isCheckable = (value: string): boolean => !value.toLowerCase().includes(TPL) && !hasCssVar(value);

/** Checks one rule's declarations against what Vitro draws for its sheet (CardCompat.checkDeclarations). */
function checkDeclarations(
  type: string,
  key: string,
  decls: Decl[],
  sheet: Sheet,
  host: boolean,
  hostPlacement: Record<string, string>,
  ignoresFontWeight: boolean,
  reasons: Set<string>,
  notes: Set<string>,
) {
  const cascade = sheet !== "card" && sheet !== "stack";
  const surface = sheet === "card" || (host && (sheet === "markdownCard" || sheet === "clockCard"));
  const byName: Record<string, string> = {};
  for (const d of decls) byName[d.name] = d.value.trim().toLowerCase();
  const placement = host ? hostPlacement : byName;
  const position = placement.position as string | undefined;
  const pinned = position === "fixed" || position === "absolute";
  for (const { name, value: rawValue } of decls) {
    const shown = () => `\`${name}: ${shownValue(rawValue)}\``;
    const value = rawValue.trim().toLowerCase();
    // On the card itself only the placement that wins the cascade counts.
    if (host && PLACEMENT.has(name) && value !== hostPlacement[name]) continue;
    // A templated or var() value can't be checked here: the property alone decides.
    const checkable = isCheckable(rawValue);
    if (name.startsWith("--")) {
      if (type === "custom:horizon-card" && name.startsWith("--hc-")) {
        reasons.add(`card_mod \`${key}\` ${shown()} isn't supported here`);
        continue;
      }
      if (sheet === "clockCard" && name === "--ha-clock-card-analog-face-background" && checkable) {
        const problem = value.includes("url(") || value.includes("image-set(")
          ? "isn't drawn natively (background images)"
          : value.includes("conic-gradient") || value.includes("repeating-") || (value.includes("gradient(") && !isSupportedStrictGradient(rawValue))
            ? "isn't drawn natively (unsupported gradient)"
            : null;
        if (problem) reasons.add(`card_mod \`${key}\` ${shown()} ${problem}`);
      } else if ((!cascade && !CARD_VARIABLES.has(name.slice(2))) || (checkable && undrawnShape(name, value))) {
        notes.add(gap("card variable", `\`${name}\` on \`${type}\``));
      }
      continue;
    }
    const asCard =
      surface &&
      (CARD_PROPERTIES.has(name) ||
        (name === "text-shadow" && TEXT_SHADOW_TYPES.has(type)) ||
        (CARD_FONT_PROPERTIES.has(name) && FONT_SIZE_TYPES.has(type)) ||
        (CARD_SIDE_BORDER_PROPERTIES.has(name) && drawsSideBorders(type)));
    const asStack = sheet === "stack" && STACK_PROPERTIES.has(name);
    const asCascade = cascade && (CASCADE_PROPERTIES.has(name) || name === "position" || OFFSETS.includes(name));
    if (!asCard && !asStack && !asCascade) {
      const benignValues = has(BENIGN_VALUES, name) ? BENIGN_VALUES[name] : null;
      if (has(BENIGN_PROPERTIES, name)) continue;
      if (benignValues && benignValues.includes(value)) continue;
      if (has(KNOWN_GAPS, name)) notes.add(gap(name, shown()));
      // Offsets without a position do nothing in the browser either.
      else if (OFFSETS.includes(name) && (position === undefined || position === "static")) continue;
      else if (name === "font-weight" && surface && ignoresFontWeight) continue;
      else reasons.add(`card_mod \`${key}\` ${shown()} isn't supported here`);
      continue;
    }
    if (!checkable) continue;
    const problem = (asCard || asStack) && name.startsWith("margin") && cardMarginUndrawn(value) ? "isn't drawn natively" : asCard || (asStack && name !== "display") ? checkCardValue(name, value, pinned, position, shown, notes) : asCascade || asStack ? checkCascadeValue(sheet, name, value, position, shown, notes) : null;
    if (problem) reasons.add(`card_mod \`${key}\` ${shown()} ${problem}`);
  }
}

/** Why a card-surface value can't be drawn, or null when it can. */
function checkCardValue(name: string, value: string, pinned: boolean, position: string | undefined, shown: () => string, notes: Set<string>): string | null {
  switch (name) {
    case "background":
    case "background-image":
      return backgroundProblem(value, true);
    case "text-shadow":
      return drawsTextShadow(value) ? null : "isn't drawn natively";
    case "border":
    case "border-top":
    case "border-right":
    case "border-bottom":
    case "border-left":
    case "border-style":
    case "border-top-style":
    case "border-right-style":
    case "border-bottom-style":
    case "border-left-style":
      if (value.split(/\s+/).some((w) => BORDER_STYLE_WORDS.has(w))) return "isn't drawn natively (only solid borders)";
      return name === "border" || readableSideBorder(name, value, CSS_NAMED_COLORS) ? null : SIDE_BORDER_PROBLEM;
    case "border-top-width":
    case "border-right-width":
    case "border-bottom-width":
    case "border-left-width":
    case "border-top-color":
    case "border-right-color":
    case "border-bottom-color":
    case "border-left-color":
      return readableSideBorder(name, value, CSS_NAMED_COLORS) ? null : SIDE_BORDER_PROBLEM;
    case "position":
      return ["fixed", "absolute", "static", "relative", "initial", "unset", "inherit"].includes(value) ? null : "isn't drawn natively";
    case "top":
    case "right":
    case "bottom":
    case "left":
      if (pinned) return UNSET.has(value) || PINNED_SIZE.test(value) ? null : "isn't drawn natively (a pinned offset is px, rem or %)";
      if (position !== undefined && position !== "static") notes.add(gap("position: relative", shown()));
      return null;
    case "width":
      if (["auto", "100%", "initial", "unset"].includes(value)) return null;
      if (!pinned) return "only applies to pinned (`position: fixed`) cards";
      if (!PINNED_SIZE.test(value)) return "isn't drawn natively (a pinned width is px, rem or %)";
      // As the engine reads it: a number that doesn't parse counts as positive, and zero or less is refused.
      const n = Number(value.replace(/[a-z%]+$/, ""));
      return (Number.isNaN(n) ? 1 : n) <= 0 ? "isn't drawn natively (a pinned width of zero)" : null;
    case "height":
      return ["auto", "100%", "initial", "unset", "inherit", "fit-content"].includes(value) ? null : "isn't drawn natively (only `auto` and `100%`)";
    case "transform":
      if (value === "none" || (pinned && centeredAxes(value) !== null)) return null;
      return "isn't drawn natively (only centering a pinned card at `left: 50%` / `top: 50%`)";
    case "box-shadow":
      if (value === "none") return null;
      if (shadowKind(value) === "browser") return "isn't drawn natively (a length or a color only a browser reads)";
      if (GLOW.test(value)) notes.add(gap("box-shadow: glow", shown()));
      return null;
    default:
      return null;
  }
}

/** Which axes a pinned card's transform centers, or null for a transform the overlay can't apply. */
function centeredAxes(value: string): [boolean, boolean] | null {
  if (value === "none") return [false, false];
  let x = 0;
  let y = 0;
  for (const fn of splitTopLevel(value, " ").filter((f) => f.trim() !== "")) {
    const m = fn.match(TRANSLATE);
    if (!m) return null;
    const args = splitTopLevel(m[2], ",").map((a) => a.trim());
    const maxArgs = m[1] === "translate" ? 2 : 1;
    if (args.length < 1 || args.length > maxArgs || args.some((a) => !CENTER_OR_ZERO.has(a))) return null;
    if (m[1] === "translate") {
      if (args[0] === "-50%") x++;
      if (args[1] === "-50%") y++;
    } else if (m[1] === "translatex" && args[0] === "-50%") x++;
    else if (m[1] === "translatey" && args[0] === "-50%") y++;
  }
  return x > 1 || y > 1 ? null : [x === 1, y === 1];
}

/** Why the overlay can't place a pinned card the way HA does, or null when it can. */
function pinnedGeometryProblem(placement: Record<string, string>): string | null {
  const inset = (n: string) => (placement[n] !== undefined && !UNSET.has(placement[n]) ? placement[n] : null);
  const left = inset("left");
  const right = inset("right");
  const top = inset("top");
  const bottom = inset("bottom");
  const [cx, cy] = (placement.transform !== undefined ? centeredAxes(placement.transform) : null) ?? [false, false];
  if ((cx && (left !== "50%" || right !== null)) || (cy && (top !== "50%" || bottom !== null))) {
    return "isn't drawn natively (only centering a pinned card at `left: 50%` / `top: 50%`)";
  }
  if (top !== null && bottom !== null) return "`top` and `bottom` stretch it between them, which the overlay doesn't draw";
  return null;
}

const isClock = (sheet: Sheet): boolean => sheet === "clockCard" || sheet === "clockDigital";

/** Why a value in a Markdown or clock sheet can't be drawn, or null when it can. */
function checkCascadeValue(sheet: Sheet, name: string, value: string, position: string | undefined, shown: () => string, notes: Set<string>): string | null {
  switch (name) {
    case "display":
      return sheet === "clockCard" || sheet === "clockDigital" || MARKDOWN_DISPLAY.has(value) ? null : "isn't laid out natively";
    case "background":
    case "background-color":
      return backgroundProblem(value, false);
    // Markdown draws these; the clock's lines don't, so there they are notes, and a clamp isn't drawn at all.
    case "white-space":
      if (value === "nowrap" && isClock(sheet)) notes.add(gap("white-space: nowrap", shown()));
      return null;
    case "text-overflow":
      if (isClock(sheet)) notes.add(gap("text-overflow", shown()));
      return null;
    case "-webkit-line-clamp":
    case "-webkit-box-orient":
      return isClock(sheet) ? "isn't drawn natively" : null;
    case "position":
      if (value === "static" || value === "initial" || value === "unset") return null;
      if (value === "relative") {
        notes.add(gap("position: relative", shown()));
        return null;
      }
      return "isn't laid out natively";
    case "top":
    case "right":
    case "bottom":
    case "left":
      return position === undefined || position === "static" || position === "relative" ? null : "isn't laid out natively";
    case "overflow":
    case "overflow-x":
    case "overflow-y":
      return ["hidden", "clip", "visible", "initial", "unset"].includes(value) ? null : "isn't drawn natively (no scrolling inside a card)";
    default:
      return null;
  }
}

function backgroundProblem(value: string, allowGradient: boolean): string | null {
  if (value.includes("url(") || value.includes("image-set(")) return "isn't drawn natively (background images)";
  if (value.includes("radial-gradient") || value.includes("conic-gradient") || value.includes("repeating-")) return "isn't drawn natively (only linear gradients)";
  if (!allowGradient && value.includes("gradient")) return "isn't drawn natively (no gradients inside Markdown)";
  if (splitTopLevel(value, ",").length > 1) return "isn't drawn natively (layered backgrounds)";
  return null;
}

const GRADIENT_FN = /^(repeating-)?(linear|radial)-gradient\(([\s\S]*)\)$/i;
const GRADIENT_LEN = /^(-?[\d.]+)(px|%)?$/;

function isGradientColor(token: string): boolean {
  const t = token.trim().toLowerCase();
  if (!t) return false;
  if (t === "transparent" || t === "currentcolor") return true;
  if (/^#(?:[0-9a-f]{3}|[0-9a-f]{4}|[0-9a-f]{6}|[0-9a-f]{8})$/.test(t)) return true;
  if (/^(?:rgb|rgba|hsl|hsla|hwb|oklch|oklab|lab|lch|color|color-mix)\(/.test(t)) return true;
  if (t.startsWith("var(")) return true;
  return /^[a-z]+$/.test(t) && !["to", "at", "circle", "ellipse", "closest-side", "closest-corner", "farthest-side", "farthest-corner", "left", "right", "top", "bottom", "center"].includes(t);
}

function validGradientStops(args: string[]): boolean {
  let stops = 0;
  let lastWasHint = false;
  for (const a of args) {
    const toks = splitTopLevel(a.trim(), " ").map((x) => x.trim()).filter(Boolean);
    if (!toks.length) continue;
    if (isGradientColor(toks[0])) {
      if (toks.length > 3) return false;
      for (const p of toks.slice(1)) if (!GRADIENT_LEN.test(p)) return false;
      stops++;
      lastWasHint = false;
    } else if (toks.length === 1 && GRADIENT_LEN.test(toks[0]) && stops > 0 && !lastWasHint) {
      lastWasHint = true;
    } else {
      return false;
    }
  }
  return stops >= 2 && !lastWasHint;
}

function validRadialPosition(pos: string): boolean {
  const toks = pos.trim().split(/\s+/).filter(Boolean);
  if (toks.length === 0 || toks.length > 2) return false;
  const ok = (t: string) => t === "left" || t === "center" || t === "right" || t === "top" || t === "bottom" || GRADIENT_LEN.test(t);
  return toks.every(ok);
}

function validLinearGradient(body: string): boolean {
  const args = splitTopLevel(body, ",").map((x) => x.trim());
  const first = args[0].toLowerCase();
  const hasDir =
    /^(-?[\d.]+)(deg|turn|rad)$/.test(first) ||
    (first.startsWith("to ") && first.slice(3).trim().split(/\s+/).every((w) => ["top", "bottom", "left", "right"].includes(w)));
  return validGradientStops(hasDir ? args.slice(1) : args);
}

function validRadialGradient(body: string): boolean {
  const args = splitTopLevel(body, ",").map((x) => x.trim());
  const head = args[0].toLowerCase();
  const firstTok = splitTopLevel(head, " ")[0]?.trim() ?? "";
  const isShape = !isGradientColor(head) && !isGradientColor(firstTok);
  if (isShape) {
    const atIdx = head.startsWith("at ") ? 0 : head.indexOf(" at ");
    const shapePart = (atIdx === 0 ? "" : atIdx > 0 ? head.slice(0, atIdx) : head).trim();
    const posPart = (atIdx === 0 ? head.slice(3) : atIdx > 0 ? head.slice(atIdx + 4) : "").trim();
    for (const tok of shapePart.split(/\s+/).filter(Boolean)) {
      if (tok !== "circle" && tok !== "ellipse" && tok !== "closest-side" && tok !== "closest-corner" && tok !== "farthest-side" && tok !== "farthest-corner" && !GRADIENT_LEN.test(tok)) {
        return false;
      }
    }
    if (posPart && !validRadialPosition(posPart)) return false;
  }
  return validGradientStops(isShape ? args.slice(1) : args);
}

function isSupportedStrictGradient(raw: string): boolean {
  const s = raw.replace(/\s+/g, " ").trim();
  const parts = splitTopLevel(s, ",");
  let layers = 0;
  for (let i = 0; i < parts.length; i++) {
    let p = parts[i].trim();
    if (!p) return false;
    let m = GRADIENT_FN.exec(p);
    let layerColor = false;
    if (!m && i === parts.length - 1) {
      const toks = splitTopLevel(p, " ").map((x) => x.trim()).filter(Boolean);
      const image = toks.find((t) => GRADIENT_FN.test(t));
      const others = toks.filter((t) => t !== image);
      if (others.length > 1) return false;
      if (others.length === 1) {
        if (!isGradientColor(others[0])) return false;
        layerColor = true;
      }
      if (image) {
        p = image;
        m = GRADIENT_FN.exec(p);
      }
    }
    if (!m) {
      if (!layerColor) return false;
      continue;
    }
    if (m[1]) return false;
    const ok = m[2].toLowerCase() === "linear" ? validLinearGradient(m[3]) : validRadialGradient(m[3]);
    if (!ok) return false;
    layers++;
  }
  return layers > 0;
}

function selectorMatchesClockClasses(rawSelector: string, classes: Set<string>): boolean {
  return splitTopLevel(rawSelector, ",").some((raw) => {
    const s = raw.trim().toLowerCase().replace(/\s+/g, " ");
    if (!isHostSelector(s)) return false;
    const needed = [...s.matchAll(/\.([\w-]+)/g)].map((m) => m[1]);
    return needed.every((c) => classes.has(c));
  });
}

/** True when an analog clock's static `card_mod` paints `--ha-clock-card-analog-face-background` with an unsupported image or gradient. */
function hasUnsupportedAnalogFaceBackground(card: Obj): boolean {
  const cm = card.card_mod;
  if (!cm || typeof cm !== "object" || Array.isArray(cm)) return false;
  const style = (cm as Obj).style;
  const css = typeof style === "string" ? style : style && typeof style === "object" && !Array.isArray(style) ? (style as Obj)["."] : undefined;
  if (typeof css !== "string" || css.includes("{{") || css.includes("{%")) return false;
  const classes = new Set<string>(card.no_background === true ? ["no-background"] : []);
  let last: string | null = null;
  for (const { selector, decls } of cssRules(css)) {
    if (!selectorMatchesClockClasses(selector, classes)) continue;
    for (const d of decls) {
      if (d.name === "--ha-clock-card-analog-face-background") last = d.value.trim();
    }
  }
  if (!last) return false;
  const lower = last.toLowerCase();
  if (hasCssVar(last)) return false;
  if (lower.includes("url(") || lower.includes("image-set(") || lower.includes("conic-gradient") || lower.includes("repeating-")) return true;
  return lower.includes("gradient(") && !isSupportedStrictGradient(last);
}

/** The engine's NamedIcons.NOTE: what a native card with an icon of another set than MDI is native on. */
export const NAMED_ICON_NOTE =
  "its icon comes from another icon set, which Vitro reads on the panel: a set it can't find or read opens the view in Home Assistant's frontend";
const NAMED_ICON = /^\s*(?!(?:mdi|hass|hassio|hademo):)[a-z][a-z0-9_-]*:[a-z0-9_-]+\s*$/i;
const SENT = new Set(["data", "service_data"]);

/** NamedIcons.own: an `icon` in a card's own config, not in a card it holds or in what an action sends. */
function namesIcon(o: Obj): boolean {
  return Object.entries(o).some(([key, value]) => {
    if (SENT.has(key) || key.endsWith("_action")) return false;
    if (typeof value === "string") return (key === "icon" || key.endsWith("_icon")) && NAMED_ICON.test(value);
    if (Array.isArray(value)) return key !== "cards" && value.some((v) => isObj(v) && namesIcon(v));
    return key !== "card" && isObj(value) && namesIcon(value);
  });
}

/** The checker sees the dashboard, not what's in a theme it names. */
const THEME_CARD_MOD_NOTE = "card-mod styles from your theme: only the card's own are drawn (`card-mod-card`, or `.` in `card-mod-card-yaml`). Check on the panel";
const namesTheme = (o: Obj) => typeof o.theme === "string" && !["", "default", "Backend-selected"].includes(o.theme.trim());

// ---- The dashboard (CompatChecker.walk) ----

/**
 * Walks one card the way the engine's checker does: an island draws everything inside it, so its cards aren't
 * listed; a native card's children are. A container that builds its children natively isn't counted itself.
 * `holdsGenerated`: the card is auto-entities' inner card under `card_param: cards`, whose first `holdsGenerated`
 * cards are the explicit `entities:` entries (the ones its filter adds depend on live states).
 */
function walkCard(card: Obj, loc: string, view: ViewAudit, holdsGenerated = -1) {
  const type = cardType(card);
  if (!("type" in card) || card.type === null || card.type === "") view.warnings.push(`${loc}: no \`type\`, so Vitro draws it as an entities card`);
  const v = verdict(card);
  for (const note of v.notes) view.warnings.push(`${loc}: ${note}`);
  if (!v.native) {
    view.tier3++;
    const reasons = v.frontend ? v.reasons.map((r) => `${FRONTEND} ${r}`) : v.reasons;
    view.triggers.push({ view: view.name, path: loc, type, reasons });
    return;
  }
  if (!drawsNothing(card) && namesIcon(card)) view.warnings.push(`${loc}: ${NAMED_ICON_NOTE}`);
  if (NATIVE_OPTIONS.themedCards?.includes(type) && namesTheme(card)) view.warnings.push(`${loc}: ${THEME_CARD_MOD_NOTE}`);
  for (const note of cardGridNotes(NATIVE_OPTIONS, type, card)) view.warnings.push(`${loc}: ${note}`);
  // What a closed pop-up holds isn't part of its view.
  if (drawsNothing(card)) {
    view.tier2++;
    return;
  }
  if (type === "iframe" && card.url) {
    // The view stays native, but the frame's own page runs in a GeckoView island: it isn't browser-free.
    view.tier3++;
    view.triggers.push({ view: view.name, path: loc, type, reasons: [IFRAME_PAGE] });
    return;
  }
  if (holdsGenerated >= 0 && CARDS_FIELD.has(type)) {
    for (const [i, child] of producedCards(card, false)) if (i < holdsGenerated) walkCard(child, `${loc}.entities[${i}]`, view);
    return;
  }
  const children = producedCards(card, false);
  if (!(CONTAINERS.has(type) && children.length > 0)) {
    if (CORE.has(type) || isUnknownBuiltIn(type)) view.tier1++;
    else view.tier2++;
  }
  const param = type === "custom:auto-entities" ? generatedParam(card) : undefined;
  let explicit = -1;
  if (param) {
    // The cards a filter rule's `options` build aren't listed (they depend on live states), but the engine routes them,
    // so one Vitro can't draw sends the view to HA's frontend or itself to an island, as listed cards do.
    // The explicit entries come first, and the inner card's walk below lists them.
    if (param === "cards") explicit = Array.isArray(card.entities) ? card.entities.filter((e) => typeof e === "string" || isObj(e)).length : 0;
    // Every generated card at any depth: one that needs HA's frontend decides, whatever comes before it.
    const off: [Obj, Verdict][] = [];
    const grids = new Set<string>();
    const scan = (c: Obj) => {
      const v = verdict(c);
      if (v.native) for (const note of cardGridNotes(NATIVE_OPTIONS, cardType(c), c)) grids.add(note);
      if (!v.native) off.push([c, v]);
      // An iframe's page runs in a GeckoView island, as a listed one's does.
      else if (cardType(c) === "iframe" && c.url) off.push([c, { native: false, reasons: [IFRAME_PAGE], notes: [] }]);
      else for (const [, inner] of producedCards(c, true)) scan(inner);
    };
    for (const [, g] of producedCards(card, true).slice(children.length + Math.max(0, explicit))) scan(g);
    for (const note of grids) view.warnings.push(`${loc}.generated: ${note}`);
    const first = off.find(([, v]) => v.frontend) ?? off[0];
    if (first) {
      const [g, gv] = first;
      view.tier3++;
      view.triggers.push({ view: view.name, path: `${loc}.generated`, type: cardType(g), reasons: gv.frontend ? gv.reasons.map((r) => `${FRONTEND} ${r}`) : gv.reasons });
      // The whole view goes to HA's frontend. An island for a generated card leaves the inner card and its explicit
      // entries to check below, since one of them may still send the view there.
      if (gv.frontend) return;
    }
    // Its rows are picked at run time, so no config check can claim them: the engine checks what it matched (WebFallback).
    view.warnings.push(`${loc}: ${MATCHED_ROWS_NOTE}`);
  }
  for (const [i, child] of children) {
    const where = type === "custom:auto-entities" || type === "entity-filter" ? `${loc}.card` : `${loc}.${type}[${i}]`;
    walkCard(child, where, view, explicit);
  }
}

/** The engine's WebFallback.MATCHED_ROWS_NOTE: what a native auto-entities card is native on. */
export const MATCHED_ROWS_NOTE =
  "auto-entities picks its rows at run time: the view is native if the rows it matches are, and a row Vitro doesn't draw natively opens the view in Home Assistant's frontend";

/** Error shown when the dashboard itself uses a top-level strategy (`WebFallback.dashboardReason`, `GeneratedDashboards`). */
export const AUTO_GENERATED_DASHBOARD_ERROR =
  "This dashboard is auto-generated, so it has no views to check. Check it on the panel (Settings → Home Assistant & dashboard → Vitro details), or take control of it in Home Assistant first and check the raw configuration.";

/** What a view generated by `strategy: original-states` is native on (OriginalStatesStrategy / GeneratedDashboards). */
export const ORIGINAL_STATES_NOTE =
  "original-states generates its cards at run time from your Home Assistant entities: Vitro builds the view, but a generated card like map opens it in Home Assistant's frontend — check this view on the panel under Settings → Home Assistant & dashboard → Vitro details";

function isOriginalStates(v: Obj): boolean {
  return isObj(v.strategy) && v.strategy.type === "original-states";
}

/** How a reason that sends the whole view to Home Assistant's frontend (WebFallback) starts. */
export const FRONTEND = "Home Assistant's frontend draws this view:";

/** Finds the `{ views: [...] }` object in a pasted Lovelace config or a lovelace/config response. */
function unwrap(data: unknown): unknown {
  let d = data;
  for (let i = 0; i < 3; i++) {
    if (!isObj(d) || Array.isArray(d.views)) break;
    const inner = isObj(d.result) ? d.result : isObj(d.config) ? d.config : isObj(d.data) && isObj(d.data.config) ? d.data.config : null;
    if (!inner) break;
    d = inner;
  }
  return d;
}

/** The view's type as the engine infers it: its `type`, else `panel` with `panel: true`, `sections` with sections. */
function viewType(v: Obj): string {
  const explicit = optString(v, "type", "");
  if (explicit) return explicit;
  // `panel` as org.json's optBoolean reads it: true, or the text "true" in any case.
  if (v.panel === true || (typeof v.panel === "string" && v.panel.toLowerCase() === "true")) return "panel";
  // getViewType sees even an empty array. original-states supplies cards at runtime.
  return v.sections || (!v.cards && !isOriginalStates(v)) ? "sections" : "masonry";
}

/** The result for a template, from what filling it in gave. */
export function auditTemplate(input: string, filled: Filled): VitroAuditResult {
  if (!filled.ok) {
    const line = (filled.reason === "error" && filled.line) || templateLine(input) || 1;
    return { ...fail(templateError(line)), templateLine: line, template: filled };
  }
  const result = auditDashboard(filled.text, filled.missing);
  if (result.ok) return { ...result, filled: true };
  return { ...result, template: { reason: "unreadable", detail: result.error ?? "" } };
}

/** Whether one of `tags`, the texts the reader left for something the dashboard doesn't have, is anywhere in it. */
function hasTag(v: unknown, tags: Set<string>): boolean {
  if (typeof v === "string") return tags.has(v);
  return tags.size > 0 && typeof v === "object" && v !== null && Object.values(v).some((x) => hasTag(x, tags));
}

/** `missing`: names and files a template needed and the text didn't have. */
export function auditDashboard(input: string, missing?: string[]): VitroAuditResult {
  let data: unknown;
  let unchecked: Unchecked[];
  let tags: Set<string>;
  try {
    const read = parseDashboardText(input);
    data = unwrap(read.data);
    tags = new Set(read.tags.map(({ what }) => what));
    // a line of the filled-in text says nothing about the pasted one
    unchecked = missing ? [...new Set([...missing, ...tags])].map((what) => ({ what })) : read.tags;
  } catch (e) {
    // the text of a filled-in template still has lovelace_gen's first line
    const line = missing ? 0 : templateLine(input);
    if (line) return { ...fail(templateError(line)), templateLine: line };
    return fail(e instanceof Error ? e.message : "Couldn't read that as JSON or YAML.");
  }
  // A dashboard-level strategy comes first, views or not: HA's frontend and Vitro (WebFallback.dashboardReason,
  // GeneratedDashboards) generate the dashboard from it and ignore any `views` list.
  if (isObj(data) && isObj(data.strategy)) {
    return fail(AUTO_GENERATED_DASHBOARD_ERROR);
  }
  if (!isObj(data) || !Array.isArray(data.views)) {
    // `views: !include views.yaml`
    if (hasTag(isObj(data) ? data.views : data, tags)) return { ...fail(""), ok: true, error: undefined, unchecked };
    return fail("Expected a Lovelace dashboard with a top-level `views` list.");
  }

  buttonCardTemplates = isObj(data.button_card_templates) ? data.button_card_templates : {};
  buttonCardTemplatesUrl = hasButtonCardTemplateUrls(data.button_card_templates_url);
  const views: ViewAudit[] = [];
  // a missing value or button-card template can be used in any view
  const anywhere = !!missing?.length || hasTag({ ...data, views: null }, tags);
  (expandButtonCards(data.views, buttonCardTemplates) as unknown[]).forEach((v, vi) => {
    if (!isObj(v)) return;
    const name = String(v.path ?? v.title ?? `view_${vi}`);
    const sections = objects(v.sections);
    const type = viewType(v);
    const view: ViewAudit = { name, type, tier1: 0, tier2: 0, tier3: 0, native: true, unchecked: anywhere || hasTag(v, tags), checkOnPanel: false, triggers: [], warnings: [] };
    // The view's own config (its header, sections, badges): what Vitro doesn't draw as HA does sends it to HA.
    // A view with `strategy: original-states` is expanded natively by the engine (OriginalStatesStrategy) before
    // view option checks run, replacing any saved `cards`. Generated cards can still send the view to HA's frontend
    // (`map` when a `geo_location` exists),
    // so report it as "check on the panel" instead of PASS.
    if (namesTheme(v)) view.warnings.push(`${name}: ${THEME_CARD_MOD_NOTE}`);
    const originalStates = isOriginalStates(v);
    let viewForCheck = v;
    if (originalStates) {
      viewForCheck = { ...v };
      delete viewForCheck.strategy;
      view.warnings.push(`${name}: ${ORIGINAL_STATES_NOTE}`);
    }
    const own = viewOptionReasons(NATIVE_OPTIONS, viewForCheck, HA_READS);
    if (own.length > 0) {
      view.tier3++;
      view.triggers.push({ view: name, path: name, type: "view", reasons: own.map((r) => `${FRONTEND} ${r}`) });
    } else if (v.type === "custom:grid-layout") {
      for (const note of gridNotes(NATIVE_OPTIONS, v.layout, v.cards)) view.warnings.push(`${name}: ${note}`);
    }
    const roots: [Obj, string][] = [];
    const root = (card: Obj, loc: string) => {
      roots.push([card, loc]);
      walkCard(card, loc, view);
    };
    const each = (list: unknown, loc: (i: number) => string) => {
      (Array.isArray(list) ? list : []).forEach((card, i) => {
        if (isObj(card)) root(card, loc(i));
        // a card from another file is already among the missing parts
        else if (!hasTag(card, tags)) view.warnings.push(`${loc(i)}: not a card (expected a map with a type), skipped`);
      });
    };
    // The cards the engine builds for a view: a panel view's first card, a sections view's section cards (its
    // sidebar's after them, then its header's card), or else the view's own cards. For `original-states`, the engine
    // replaces saved `cards` with the generated ones, so saved `cards` are skipped.
    const cards = !originalStates && Array.isArray(v.cards) ? v.cards : [];
    const cardObjects = cards.filter(isObj);
    if (type === "panel" && cardObjects.length > 0) {
      // The engine parses only the objects in `cards:`, so a panel view's card is the first of those.
      const first = cards.indexOf(cardObjects[0]);
      root(cardObjects[0], `${name}/card[${first}]`);
      if (cardObjects.length > 1) {
        view.warnings.push(`${name}: a panel view shows only its first card, so the other ${cardObjects.length - 1} aren't checked`);
      }
    } else if (type === "sections") {
      sections.forEach((sec, si) => each(sec.cards, (ci) => `${name}/section[${si}]/card[${ci}]`));
      const sidebar = isObj(v.sidebar) ? objects(v.sidebar.sections) : [];
      sidebar.forEach((sec, si) => each(sec.cards, (ci) => `${name}/sidebar/section[${si}]/card[${ci}]`));
      if (isObj(v.header) && isObj(v.header.card)) root(v.header.card, `${name}/header/card`);
      if (isObj(v.footer) && isObj(v.footer.card)) root(v.footer.card, `${name}/footer/card`);
    } else {
      each(cards, (ci) => `${name}/card[${ci}]`);
    }
    // NamedIcons.of: a panel view draws no badges, nor does a layout of layout-card's.
    if (type !== "panel" && !type.startsWith("custom:")) {
      (Array.isArray(v.badges) ? v.badges : []).forEach((badge, bi) => {
        if (isObj(badge) && namesIcon(badge)) view.warnings.push(`${name}/badge[${bi}]: ${NAMED_ICON_NOTE}`);
      });
    }
    // A `#…` link is Vitro's when a pop-up anywhere on the view answers it (WebFallback.viewDecision).
    const hashes = new Set(roots.flatMap(([card]) => popUpHashes(card)));
    const stray = roots.find(([card]) => hasStrayLink(card, hashes));
    if (stray) {
      view.tier3++;
      view.triggers.push({ view: name, path: stray[1], type: cardType(stray[0]), reasons: [`${FRONTEND} ${MISSING_POP_UP}`] });
    }
    view.checkOnPanel = view.tier3 === 0 && originalStates;
    view.native = view.tier3 === 0 && !originalStates && !view.unchecked;
    views.push(view);
  });
  if (!views.length && unchecked.length > 0) return { ...fail(""), ok: true, error: undefined, unchecked };
  if (!views.length) return fail("Expected at least one view in the dashboard's `views` list.");

  const totals = { tier1: 0, tier2: 0, tier3: 0 };
  for (const v of views) {
    totals.tier1 += v.tier1;
    totals.tier2 += v.tier2;
    totals.tier3 += v.tier3;
  }
  const checkOnPanel = totals.tier3 === 0 && views.some((v) => v.checkOnPanel);
  return {
    ok: true,
    isFullyNative: totals.tier3 === 0 && !checkOnPanel && unchecked.length === 0,
    checkOnPanel,
    totals,
    views,
    triggers: views.flatMap((v) => v.triggers),
    warnings: views.flatMap((v) => v.warnings),
    unchecked,
  };
}

/** A short dashboard to try the checker with: one custom card (the last) is on purpose. */
export const SAMPLE_DASHBOARD = `# Paste your own from Settings > Dashboards > ⋮ > Raw configuration editor
title: Home
views:
  - title: Living room
    path: living-room
    type: sections
    sections:
      - cards:
          - type: heading
            heading: Lights
          - type: grid
            columns: 2
            cards:
              - type: tile
                entity: light.lamp # drawn by Vitro
                features:
                  - type: light-brightness
              - type: custom:mushroom-light-card # drawn by Vitro
                entity: light.shelf
          - type: conditional
            conditions:
              - condition: state
                entity: input_boolean.guests
                state: "on"
            card:
              type: markdown
              content: |
                Guests are here.
                Quiet mode is on.
  - title: Wall panel
    path: wall
    panel: true
    cards:
      - type: custom:button-card # opens in a browser view
        entity: light.lamp
        card_mod:
          style: |
            ha-card::before { content: ""; }
`;
