// What a `box-shadow` is to Vitro, as the engine's CssShadow says it (box-shadow-cases.json).
import manifest from "../../public/vitro-compat.json";
import { cssPaint } from "./vitroCssPaint";
import { hasCssVar, splitTopLevel, stripCssComments } from "./vitroCss";

/** One Vitro draws, one only a browser works out, or one no browser takes, whose declaration is dropped. */
export type ShadowKind = "read" | "browser" | "invalid";

const NUMBER = "(?:\\d+(?:\\.\\d+)?|\\.\\d+)(?:e[+-]?\\d+)?";
const TOKEN = new RegExp(`(?<![\\w.)])[+-]?(${NUMBER})([a-z]*)(?![\\w.])|[a-z-]+`, "g");
const UNITS = new Set(["px", "em", "rem", "in", "cm", "mm", "q", "pt", "pc"]);
const BROWSER_UNITS = /^(?:[sld]?v(?:w|h|i|b|min|max)|r?(?:ex|ch|cap|ic|lh)|cq(?:w|h|i|b|min|max))$/;
const BROWSER_MATH = /\b(?:round|mod|rem|abs|hypot|sign|sqrt|pow|exp|log|sin|cos|tan|env)\(/;
const NAMES: ReadonlySet<string> = new Set(manifest.nativeOptions.defs.cssNamedOpaque.values);
const NONE = new Set(["", "none", "initial", "inherit", "unset", "revert", "revert-layer"]);
const SYSTEM = new Set(
  "canvas canvastext linktext visitedtext activetext buttonface buttontext buttonborder field fieldtext highlight highlighttext selecteditem selecteditemtext mark marktext graytext accentcolor accentcolortext".split(" "),
);

/** What `word` is as a length: null when it's none. */
function lengthKind(word: string): "read" | "browser" | null {
  if (word.includes("%")) return null;
  if (/^[a-z-]+\(/.test(word) && BROWSER_MATH.test(word)) return /^(?:calc|min|max|clamp|round|mod|rem|abs|hypot|env)\(/.test(word) ? "browser" : null;
  const inFunc = /^[a-z-]+\(/.test(word);
  let kind: "read" | "browser" = "read";
  let bad = false;
  // Each number a N, each length an L; M marks min/max and C marks clamp.
  let s = word.replace(TOKEN, (all: string, n: string | undefined, unit: string) => {
    if (n === undefined) {
      if (all === "calc") return "";
      if (all === "min" || all === "max") return "M";
      if (all === "clamp") return "C";
      if (["pi", "e"].includes(all)) return "N";
      if (["infinity", "nan"].includes(all)) kind = "browser";
      else if (/[a-z]/.test(all)) bad = true;
      return /[a-z]/.test(all) ? "N" : all;
    }
    if (!unit) return Number(n) === 0 ? (inFunc ? "Z" : "L") : "N";
    if (BROWSER_UNITS.test(unit)) {
      if (Number(n) !== 0) kind = "browser";
    } else if (!UNITS.has(unit)) bad = true;
    return "L";
  });
  // `*` and `/` first, then sums from the left, each between two of a kind and with spaces round its sign; min/max/clamp take same-kind args.
  // `Z` tracks literal zero numbers so division by zero (non-finite in the engine) stays `"browser"`.
  for (let before = ""; before !== s; ) {
    before = s;
    if (/([LN])\s*\/\s*Z/.test(s)) { kind = "browser"; s = s.replace(/([LN])\s*\/\s*Z/, "$1"); }
    if (/Z\s*\/\s*Z/.test(s)) { kind = "browser"; s = s.replace(/Z\s*\/\s*Z/, "N"); }
    s = s
      .replace(/(?<![MC])\(\s*([LNZ])\s*\)/g, "$1")
      .replace(/M\(\s*([LN])(?:\s*,\s*\1)*\s*\)/g, "$1")
      .replace(/C\(\s*([LN])\s*,\s*\1\s*,\s*\1\s*\)/g, "$1")
      .replace(/Z\s*\*\s*[NZ]|[NZ]\s*\*\s*Z|Z\s*\/\s*N/, "Z")
      .replace(/Z\s*\*\s*L|L\s*\*\s*Z/, "L")
      .replace(/N\s*[*/]\s*N/, "N")
      .replace(/N\s*\*\s*L|L\s*[*/]\s*N/, "L");
    if (s === before) s = s.replace(/([,(]\s*)Z\s+[+-]\s+Z(?!\s*[*/])/, "$1Z");
    if (s === before) s = s.replace(/([,(]\s*)([LN])\s+[+-]\s+\2(?!\s*[*/])/, "$1$2");
    if (s === before && s.includes("Z")) s = s.replace(/Z/g, "N");
  }
  return !bad && s === "L" ? kind : null;
}

function colorKind(word: string): ShadowKind {
  if (word === "currentcolor" || word === "transparent" || cssPaint(word, "color", NAMES)) return "read";
  const open = word.indexOf("(");
  if (open < 0) return SYSTEM.has(word) ? "browser" : "invalid";
  const inner = word.slice(open + 1).replace(/\)$/, "").trim();
  const parts = splitTopLevel(inner, ",").map((p) => p.trim());
  const channels = inner.split(/[\s/]+/).filter(Boolean).length;
  const isColor = (c: string) => colorKind(c) !== "invalid";
  const takes = (() => {
    switch (word.slice(0, open)) {
      case "rgb":
      case "rgba":
      case "hsl":
      case "hsla":
      case "hwb":
        return /^from\s|\b(?:calc|min|max|clamp|round|abs|env|attr)\(/.test(inner);
      case "lab":
      case "lch":
      case "oklab":
      case "oklch":
        return parts.length === 1 && channels >= 3;
      case "color":
        return channels >= 4;
      case "light-dark":
        return parts.length === 2 && parts.every(isColor);
      case "color-mix": {
        const colors = parts.filter((p) => !p.startsWith("in "));
        return colors.length >= 2 && colors.every((c) => isColor(c.replace(/^\d+(?:\.\d+)?%\s+|\s+\d+(?:\.\d+)?%$/, "").trim()));
      }
      case "contrast-color":
      case "attr":
      case "env":
      case "if":
        return inner !== "";
      default:
        return false;
    }
  })();
  return takes ? "browser" : "invalid";
}

/** `css`'s kind. What a variable stands for shows only on the page: it counts as read. */
export function shadowKind(css: string): ShadowKind {
  const value = stripCssComments(css).trim().toLowerCase();
  if (NONE.has(value) || hasCssVar(css)) return "read";
  let kind: ShadowKind = "read";
  for (const layer of splitTopLevel(value, ",")) {
    const words = splitTopLevel(layer.trim().replace(/\s+/g, " "), " ").filter(Boolean);
    const lengths = words.map(lengthKind);
    const at = lengths.flatMap((l, i) => (l ? [i] : []));
    const colors = words.filter((w, i) => !lengths[i] && w !== "inset");
    if (at.length < 2 || at.length > 4 || at[at.length - 1] - at[0] !== at.length - 1) return "invalid";
    if (words.filter((w) => w === "inset").length > 1 || colors.length > 1) return "invalid";
    // A blur can't be below zero; a calculation that comes to less counts as zero.
    if (at.length > 2 && /^-(?![0.]+(?![\d.]))/.test(words[at[2]])) return "invalid";
    const color = colors.length ? colorKind(colors[0]) : "read";
    if (color === "invalid") return "invalid";
    if (color === "browser" || lengths.includes("browser")) kind = "browser";
  }
  return kind;
}
