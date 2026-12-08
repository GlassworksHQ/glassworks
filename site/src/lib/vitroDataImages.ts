// The strict compat rule's `dataImage` spec, as the Vitro engine checks it (compat/DataImages.kt): whether a `data:`
// image is one Vitro draws exactly. A raster (png, jpeg, gif, webp) must be base64 that decodes, within `maxChars`. An
// SVG may hold only the elements, attributes and values the spec's `svg` list names, which are what the engine's SVG
// renderer draws as a browser does (HA's generated person initials are one). Same steps, same order, same words as
// the engine and the audit script, so all three name the same first problem.

type Obj = Record<string, unknown>;

/** True when `value` is a `data:` URI, which this spec checks; anything else goes to its `otherwise` spec. */
export const isDataUri = (value: unknown): value is string => typeof value === "string" && value.slice(0, 5).toLowerCase() === "data:";

// XML's own whitespace (space, tab, CR, LF), spelled out: the three checkers' `\s` differ.
const TAG = /<(\/?)([A-Za-z][A-Za-z0-9:_.-]*)((?:[ \t\r\n]+[^ \t\r\n=/>]+[ \t\r\n]*=[ \t\r\n]*(?:"[^"]*"|'[^']*'))*)[ \t\r\n]*(\/?)>/y;
const ATTR = /([^ \t\r\n=/>]+)[ \t\r\n]*=[ \t\r\n]*(?:"([^"]*)"|'([^']*)')/g;
const PROLOG = /<\?xml(?:[ \t\r\n]+[A-Za-z]+[ \t\r\n]*=[ \t\r\n]*(?:"[^"]*"|'[^']*'))*[ \t\r\n]*\?>/y;
const ENTITY = /&(?:amp|lt|gt|quot|apos|#[0-9]{1,7}|#x[0-9a-fA-F]{1,6});/g;
const SAFE = /^[A-Za-z0-9_:-]{1,32}$/;
const patterns = new Map<string, RegExp>();

const blank = (s: string) => /^[ \t\r\n]*$/.test(s);
const named = (what: string, name: string) => (SAFE.test(name) ? `SVG ${what} \`${name}\`` : `an SVG ${what}`);

/**
 * `uri` as the browser's URL parser leaves it: every tab and newline dropped, and its `#fragment` cut off (a `#` the
 * data doesn't percent-encode ends it).
 */
export function urlOf(uri: string): string {
  const kept = uri.replace(/[\t\n\r]/g, "");
  const hash = kept.indexOf("#");
  return hash < 0 ? kept : kept.slice(0, hash);
}

/** The first reason `rawUri` isn't drawn natively, worded as a reason's detail, or null when it is drawn exactly. */
export function dataImageProblem(rawUri: string, spec: Obj): string | null {
  if (rawUri.length > (spec.maxChars as number)) return "too large";
  const uri = urlOf(rawUri);
  const comma = uri.indexOf(",");
  if (comma < 0) return "not an image Vitro draws";
  const header = uri.slice(0, comma).toLowerCase();
  const body = uri.slice(comma + 1);
  const params = header.slice("data:".length).split(";");
  const type = params[0];
  const base64 = params.length > 1 && params[params.length - 1] === "base64";
  const raster = (spec.raster as string[]).map((r) => `image/${r}`);
  if (raster.includes(type)) {
    if (!base64) return "not base64";
    return decodeBase64(body) === null ? "base64 that doesn't decode" : null;
  }
  if (type !== "image/svg+xml") return "not an image Vitro draws";
  let xml: string;
  if (base64) {
    const bytes = decodeBase64(body);
    if (bytes === null) return "base64 that doesn't decode";
    xml = new TextDecoder("utf-8", { ignoreBOM: true }).decode(bytes);
  } else {
    xml = percentDecode(body);
  }
  return svgProblem(xml, spec.svg as Obj);
}

/** The first problem in `xml` against the `svg` list, or null when the engine draws all of it as a browser does. */
export function svgProblem(xml: string, svg: Obj): string | null {
  const elements = svg.elements as Record<string, string[]>;
  const presentation = new Set(svg.presentation as string[]);
  const containers = new Set(svg.containers as string[]);
  const texts = new Set(svg.texts as string[]);
  const unstyled = new Set(svg.unstyled as string[]);
  const styleProps = new Set(svg.style as string[]);
  const rootStyle = new Set(svg.rootStyle as string[]);
  const values = svg.values as Record<string, string>;
  const valueProblem = (element: string, name: string, value: string): string | null => {
    const pattern = values[`${element} ${name}`] || values[name] || "";
    if (pattern === "") return named("value of", name);
    let re = patterns.get(pattern);
    if (re === undefined) patterns.set(pattern, (re = new RegExp(pattern)));
    return re.test(value) ? null : named("value of", name);
  };

  PROLOG.lastIndex = 0;
  let pos = PROLOG.test(xml) ? PROLOG.lastIndex : 0;
  const stack: { name: string; font: boolean; dash: boolean }[] = [];
  let rootDone = false;
  for (;;) {
    const lt = xml.indexOf("<", pos);
    const chunk = lt < 0 ? xml.slice(pos) : xml.slice(pos, lt);
    if (chunk !== "") {
      const top = stack[stack.length - 1];
      if (top !== undefined && texts.has(top.name)) {
        if (chunk.replace(ENTITY, "").includes("&")) return "malformed SVG";
      } else if (!blank(chunk)) {
        return "malformed SVG";
      }
    }
    if (lt < 0) break;
    TAG.lastIndex = lt;
    const m = TAG.exec(xml);
    if (m === null) return "malformed SVG";
    pos = TAG.lastIndex;
    const [, slash, name, attrs, self] = m;
    const selfClose = self === "/";
    if (slash === "/") {
      if (attrs !== "" || selfClose) return "malformed SVG";
      if (stack.length === 0 || stack[stack.length - 1].name !== name) return "malformed SVG";
      stack.pop();
      if (stack.length === 0) rootDone = true;
      continue;
    }
    if (rootDone) return "malformed SVG";
    const parent = stack[stack.length - 1];
    if (parent === undefined && name !== "svg") return "malformed SVG";
    if (parent !== undefined && !containers.has(parent.name)) return named("element inside text or a shape:", name);
    if (!Object.prototype.hasOwnProperty.call(elements, name) || (name === "svg" && parent !== undefined)) return named("element", name);
    const own = new Set(elements[name]);
    const seen = new Set<string>();
    let font = parent?.font === true;
    let dash = parent?.dash === true;
    for (const a of attrs.matchAll(ATTR)) {
      const attr = a[1];
      const value = a[2] !== undefined && a[2] !== "" ? a[2] : (a[3] ?? "");
      if (seen.has(attr)) return "malformed SVG";
      seen.add(attr);
      if (value.includes("<") || value.includes("&")) return named("value of", attr);
      const allowed = own.has(attr) || (!unstyled.has(name) && presentation.has(attr));
      if (!allowed) return named("attribute", attr);
      if (attr === "style") {
        for (const decl of value.split(";")) {
          if (blank(decl)) continue;
          const colon = decl.indexOf(":");
          if (colon < 0) return named("value of", "style");
          const prop = decl.slice(0, colon).trim();
          const v = decl.slice(colon + 1);
          // An empty declaration is ignored, by the browser and by the engine (a theme without the color).
          if (blank(v)) continue;
          if (!styleProps.has(prop) && !(parent === undefined && rootStyle.has(prop))) return named("style property", prop);
          const p = valueProblem(name, prop, v);
          if (p !== null) return p;
          if (prop === "font-family") font = true;
        }
        continue;
      }
      const p = valueProblem(name, attr, value);
      if (p !== null) return p;
      if (attr === "font-family") font = true;
      if (attr === "stroke-dasharray") dash = value.trim() !== "none";
    }
    if (parent === undefined && !seen.has("xmlns")) return named("attribute missing:", "xmlns");
    if (name === "text" && !font) return "SVG text without a font-family";
    // The engine strokes text solid: a dash pattern it inherits isn't drawn.
    if (name === "text" && dash) return "SVG text with a dashed stroke";
    if (!selfClose) stack.push({ name, font, dash });
    else if (parent === undefined) rootDone = true;
  }
  if (!rootDone || stack.length > 0) return "malformed SVG";
  return null;
}

const ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

/**
 * The browser's forgiving base64 (WHATWG), without its whitespace removal: up to two `=` only at the end of a length
 * that's a multiple of 4, no length of 1 mod 4, and only the base64 alphabet. Null when it doesn't decode.
 */
export function decodeBase64(s: string): Uint8Array | null {
  let t = s;
  if (t.length % 4 === 0) {
    if (t.endsWith("=")) t = t.slice(0, -1);
    if (t.endsWith("=")) t = t.slice(0, -1);
  }
  if (t.length % 4 === 1) return null;
  const out: number[] = [];
  let buf = 0;
  let bits = 0;
  for (const c of t) {
    const v = ALPHABET.indexOf(c);
    if (v < 0) return null;
    buf = ((buf << 6) | v) & 0xffffff;
    bits += 6;
    if (bits >= 8) {
      bits -= 8;
      out.push((buf >> bits) & 0xff);
    }
  }
  return Uint8Array.from(out);
}

const HEX = /^[0-9a-fA-F]{2}$/;

/** Percent-decoding as the browser reads a data URI: `%XX` is a byte, `+` stays a plus, anything else UTF-8. */
export function percentDecode(s: string): string {
  if (!s.includes("%")) return s;
  const bytes: number[] = [];
  const enc = new TextEncoder();
  let i = 0;
  while (i < s.length) {
    if (s[i] === "%" && i + 2 < s.length && HEX.test(s.slice(i + 1, i + 3))) {
      bytes.push(parseInt(s.slice(i + 1, i + 3), 16));
      i += 3;
      continue;
    }
    const cp = s.codePointAt(i)!;
    const ch = String.fromCodePoint(cp);
    for (const b of enc.encode(ch)) bytes.push(b);
    i += ch.length;
  }
  return new TextDecoder("utf-8", { ignoreBOM: true }).decode(Uint8Array.from(bytes));
}
