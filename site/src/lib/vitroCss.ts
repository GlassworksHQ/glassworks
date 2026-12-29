// CSS text helpers the compat checker (vitroCompat.ts) and the button-card checker (vitroButtonCard.ts) share, as
// the engine's ThemeResolver does.

/**
 * The sheet with each comment replaced by a space, as the browser reads it (ThemeResolver.stripCssComments): a
 * slash-star inside a quoted string doesn't open one, so it can't hide the rules after it. A string ends at its closing
 * quote or at a newline, a backslash and the character after it are copied as they are, and a comment that is never
 * closed runs to the end.
 */
export function stripCssComments(css: string): string {
  if (!css.includes("/*")) return css;
  let out = "";
  let quote = "";
  let i = 0;
  while (i < css.length) {
    const c = css[i];
    if (c === "\\" && i + 1 < css.length) {
      out += c + css[i + 1];
      i += 2;
      continue;
    }
    if (quote) {
      if (c === quote || c === "\n") quote = "";
    } else if (c === '"' || c === "'") {
      quote = c;
    } else if (c === "/" && css[i + 1] === "*") {
      const end = css.indexOf("*/", i + 2);
      out += " ";
      i = end < 0 ? css.length : end + 2;
      continue;
    }
    out += c;
    i++;
  }
  return out;
}

/** Splits `s` at `sep` outside brackets, parentheses and quotes. */
export function splitTopLevel(s: string, sep: string): string[] {
  const out: string[] = [];
  let depth = 0;
  let quote = "";
  let b = 0;
  for (let k = 0; k < s.length; k++) {
    const c = s[k];
    if (quote) {
      if (c === quote) quote = "";
    } else if (c === '"' || c === "'") quote = c;
    else if (c === "(" || c === "[") depth++;
    else if (c === ")" || c === "]") depth--;
    else if (c === sep && depth === 0) {
      out.push(s.slice(b, k));
      b = k + 1;
    }
  }
  out.push(s.slice(b));
  return out;
}

/** Kotlin's Char.isWhitespace() (Character.isWhitespace || Character.isSpaceChar): includes NBSP, excludes BOM and NEL. */
export function isKotlinWhitespace(c: number): boolean {
  return (
    c === 0x20 ||
    (c >= 0x09 && c <= 0x0d) ||
    (c >= 0x1c && c <= 0x1f) ||
    c === 0xa0 ||
    c === 0x1680 ||
    (c >= 0x2000 && c <= 0x200a) ||
    c === 0x2028 ||
    c === 0x2029 ||
    c === 0x202f ||
    c === 0x205f ||
    c === 0x3000
  );
}

const isCssSpace = (c: number) => c === 0x20 || c === 0x09 || c === 0x0a || c === 0x0d || c === 0x0c;
const isCssNewline = (c: number) => c === 0x0a || c === 0x0d || c === 0x0c;
const isHexDigit = (c: number) => (c >= 0x30 && c <= 0x39) || (c >= 0x61 && c <= 0x66) || (c >= 0x41 && c <= 0x46);
const hexValue = (c: number) => (c <= 0x39 ? c - 0x30 : c <= 0x46 ? c - 0x41 + 10 : c - 0x61 + 10);
const isIdentChar = (c: number) =>
  (c >= 0x61 && c <= 0x7a) ||
  (c >= 0x41 && c <= 0x5a) ||
  (c >= 0x30 && c <= 0x39) ||
  c === 0x5f ||
  c === 0x2d ||
  c >= 0x80;

function skipEscape(s: string, slash: number, end = s.length): number {
  if (slash + 1 >= end) return end;
  return s.charCodeAt(slash + 1) === 0x0d && slash + 2 < end && s.charCodeAt(slash + 2) === 0x0a ? slash + 3 : slash + 2;
}

/** True when `s` starts with ASCII case-insensitive `var(` at `offset` (CssVarCalls.startsWith). */
export function startsWithCssVar(s: string, offset = 0): boolean {
  if (offset + 3 >= s.length) return false;
  const c0 = s.charCodeAt(offset);
  const c1 = s.charCodeAt(offset + 1);
  const c2 = s.charCodeAt(offset + 2);
  return (c0 === 0x76 || c0 === 0x56) && (c1 === 0x61 || c1 === 0x41) && (c2 === 0x72 || c2 === 0x52) && s.charCodeAt(offset + 3) === 0x28;
}

function isVarAt(s: string, i: number): boolean {
  return startsWithCssVar(s, i) && (i === 0 || !isIdentChar(s.charCodeAt(i - 1)));
}

function isUrlAt(s: string, i: number): boolean {
  if (i + 3 >= s.length) return false;
  const c0 = s.charCodeAt(i);
  const c1 = s.charCodeAt(i + 1);
  const c2 = s.charCodeAt(i + 2);
  return (
    (c0 === 0x75 || c0 === 0x55) &&
    (c1 === 0x72 || c1 === 0x52) &&
    (c2 === 0x6c || c2 === 0x4c) &&
    s.charCodeAt(i + 3) === 0x28 &&
    (i === 0 || !isIdentChar(s.charCodeAt(i - 1)))
  );
}

function skipString(s: string, start: number): number {
  const quote = s.charCodeAt(start);
  let i = start + 1;
  while (i < s.length) {
    const c = s.charCodeAt(i);
    if (c === 0x5c) {
      i = skipEscape(s, i);
      continue;
    }
    if (c === quote || isCssNewline(c)) return i + 1;
    i++;
  }
  return s.length;
}

function skipComment(s: string, start: number): number {
  let i = start + 2;
  while (i + 1 < s.length) {
    if (s.charCodeAt(i) === 0x2a && s.charCodeAt(i + 1) === 0x2f) return i + 2;
    i++;
  }
  return s.length;
}

function skipSpaceAndComments(s: string, start: number, end = s.length): number {
  let i = start;
  while (i < end) {
    const c = s.charCodeAt(i);
    if (isKotlinWhitespace(c)) {
      i++;
    } else if (c === 0x2f && i + 1 < end && s.charCodeAt(i + 1) === 0x2a) {
      i = Math.min(skipComment(s, i), end);
    } else {
      break;
    }
  }
  return i;
}

function skipUrl(s: string, afterOpen: number): number {
  const len = s.length;
  let i = afterOpen;
  while (i < len && isCssSpace(s.charCodeAt(i))) i++;
  if (i < len && (s.charCodeAt(i) === 0x22 || s.charCodeAt(i) === 0x27)) {
    i = skipString(s, i);
    let depth = 1;
    while (i < len && depth > 0) {
      const c = s.charCodeAt(i);
      if (c === 0x22 || c === 0x27) i = skipString(s, i);
      else if (c === 0x2f && i + 1 < len && s.charCodeAt(i + 1) === 0x2a) i = skipComment(s, i);
      else if (c === 0x5c) i = skipEscape(s, i);
      else if (c === 0x28) { depth++; i++; }
      else if (c === 0x29) { depth--; i++; }
      else i++;
    }
    return i;
  }
  while (i < len) {
    const c = s.charCodeAt(i);
    if (c === 0x5c) i = skipEscape(s, i);
    else if (c === 0x29) return i + 1;
    else i++;
  }
  return len;
}

/** Index of the next CSS `var(` call at or after `from` outside strings, comments, and `url(...)`, or -1. */
export function indexOfCssVar(s: string, from = 0): number {
  const len = s.length;
  if (len - from < 4) return -1;
  let i = from;
  while (i < len) {
    const c = s.charCodeAt(i);
    if (c === 0x22 || c === 0x27) i = skipString(s, i);
    else if (c === 0x2f && i + 1 < len && s.charCodeAt(i + 1) === 0x2a) i = skipComment(s, i);
    else if (c === 0x5c) i = skipEscape(s, i);
    else if ((c === 0x75 || c === 0x55) && isUrlAt(s, i)) i = skipUrl(s, i + 4);
    else if ((c === 0x76 || c === 0x56) && isVarAt(s, i)) return i;
    else i++;
  }
  return -1;
}

/** True when `s` contains a CSS `var(` call outside strings, comments, and `url(...)` (CssVarCalls.contains). */
export function hasCssVar(s: string): boolean {
  return indexOfCssVar(s, 0) >= 0;
}

/** Index of the closing `)` matching an opening `(` right before `afterOpen`, or -1. */
export function findCssVarClose(s: string, afterOpen: number): number {
  const len = s.length;
  let i = afterOpen;
  let depth = 1;
  while (i < len) {
    const c = s.charCodeAt(i);
    if (c === 0x22 || c === 0x27) i = skipString(s, i);
    else if (c === 0x2f && i + 1 < len && s.charCodeAt(i + 1) === 0x2a) i = skipComment(s, i);
    else if (c === 0x5c) i = skipEscape(s, i);
    else if ((c === 0x75 || c === 0x55) && isUrlAt(s, i)) i = skipUrl(s, i + 4);
    else if (c === 0x28) { depth++; i++; }
    else if (c === 0x29) {
      depth--;
      if (depth === 0) return i;
      i++;
    } else i++;
  }
  return -1;
}

/** Index of the first top-level comma in `s.slice(start, end)`, or -1. */
export function findCssVarComma(s: string, start: number, end: number): number {
  let i = start;
  let depth = 0;
  while (i < end) {
    const c = s.charCodeAt(i);
    if (c === 0x22 || c === 0x27) i = Math.min(skipString(s, i), end);
    else if (c === 0x2f && i + 1 < end && s.charCodeAt(i + 1) === 0x2a) i = Math.min(skipComment(s, i), end);
    else if (c === 0x5c) i = skipEscape(s, i, end);
    else if ((c === 0x75 || c === 0x55) && isUrlAt(s, i)) i = Math.min(skipUrl(s, i + 4), end);
    else if (c === 0x28) { depth++; i++; }
    else if (c === 0x29) { depth--; i++; }
    else if (c === 0x2c && depth === 0) return i;
    else i++;
  }
  return -1;
}

function readCustomName(s: string, start: number, end: number): [string, number] | null {
  if (start + 2 >= end || s.charCodeAt(start) !== 0x2d || s.charCodeAt(start + 1) !== 0x2d) return null;
  let i = start + 2;
  let out: string | null = null;
  while (i < end) {
    const c = s.charCodeAt(i);
    if (isIdentChar(c)) {
      if (out !== null) out += s[i];
      i++;
    } else if (c === 0x5c && i + 1 < end && !isCssNewline(s.charCodeAt(i + 1))) {
      if (out === null) out = s.slice(start + 2, i);
      const next = s.charCodeAt(i + 1);
      if (isHexDigit(next)) {
        let hexEnd = i + 1;
        let cp = 0;
        while (hexEnd < end && hexEnd < i + 7 && isHexDigit(s.charCodeAt(hexEnd))) {
          cp = (cp << 4) | hexValue(s.charCodeAt(hexEnd));
          hexEnd++;
        }
        if (hexEnd < end && isCssSpace(s.charCodeAt(hexEnd))) {
          hexEnd += s.charCodeAt(hexEnd) === 0x0d && hexEnd + 1 < end && s.charCodeAt(hexEnd + 1) === 0x0a ? 2 : 1;
        }
        out += cp >= 1 && cp <= 0x10ffff && (cp < 0xd800 || cp > 0xdfff) ? String.fromCodePoint(cp) : "\ufffd";
        i = hexEnd;
      } else {
        out += s[i + 1];
        i += 2;
      }
    } else {
      break;
    }
  }
  if (i === start + 2) return null;
  return [out ?? s.slice(start + 2, i), i];
}

/** Custom property name (without `--`, preserving exact case) if `s.slice(start, end)` is solely `--<ident>` plus whitespace/comments. */
export function cssCustomPropertyName(s: string, start = 0, end = s.length): string | null {
  const nameStart = skipSpaceAndComments(s, start, end);
  const read = readCustomName(s, nameStart, end);
  if (!read) return null;
  return skipSpaceAndComments(s, read[1], end) === end ? read[0] : null;
}

/** Custom property names (without `--`, preserving exact case) referenced by `var(...)` in `s`, including nested fallbacks. */
export function cssVarNames(s: string): string[] {
  const out: string[] = [];
  let i = 0;
  while (i < s.length) {
    const at = indexOfCssVar(s, i);
    if (at < 0) break;
    const start = skipSpaceAndComments(s, at + 4);
    const read = readCustomName(s, start, s.length);
    if (read) {
      const after = skipSpaceAndComments(s, read[1]);
      if (after === s.length || s[after] === "," || s[after] === ")") out.push(read[0]);
      i = read[1];
      continue;
    }
    i = at + 4;
  }
  return out;
}

/** Custom property names (without `--`, preserving exact case) declared as `--<ident>:` in `s`. */
export function cssDeclaredVarNames(s: string): string[] {
  const out: string[] = [];
  const len = s.length;
  let i = 0;
  while (i < len) {
    const c = s.charCodeAt(i);
    if (c === 0x22 || c === 0x27) i = skipString(s, i);
    else if (c === 0x2f && i + 1 < len && s.charCodeAt(i + 1) === 0x2a) i = skipComment(s, i);
    else if (c === 0x5c) i = skipEscape(s, i);
    else if (c === 0x2d && i + 2 < len && s.charCodeAt(i + 1) === 0x2d && (i === 0 || !isIdentChar(s.charCodeAt(i - 1)))) {
      const read = readCustomName(s, i, len);
      if (read) {
        const after = skipSpaceAndComments(s, read[1], len);
        if (after < len && s[after] === ":") out.push(read[0]);
        i = read[1];
      } else {
        i += 2;
      }
    } else i++;
  }
  return out;
}
