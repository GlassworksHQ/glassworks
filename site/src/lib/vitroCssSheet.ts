// A card's own flat CSS (Bubble Card's `styles`) as the Vitro engine reads it (theme/CssSheet.kt): its rules in order, or
// why the text isn't read. Same steps, same order, same words as the engine and the audit script.

export interface CssRule {
  selectors: string[];
  /** Property (lower case, a custom property's as written) and value, without its `!important`. */
  declarations: [string, string][];
}

const MAX_LENGTH = 4000;
const MAX_DECLARATIONS = 200;
const trim = (s: string) => s.replace(/^[ \t\n\r\f]+/, "").replace(/[ \t\n\r\f]+$/, "");

export function cssSheet(text: string): CssRule[] | string {
  if (text.length > MAX_LENGTH) return "too long";
  if (["${", "{{", "{%", "{#", "[[["].some((t) => text.includes(t))) return "a template";
  let css = "";
  for (let i = 0; i < text.length; ) {
    if (text.startsWith("/*", i)) {
      const end = text.indexOf("*/", i + 2);
      if (end < 0) return "a comment that doesn't end";
      css += " ";
      i = end + 2;
      continue;
    }
    const c = text[i]!;
    if ("@\\\"'`<".includes(c)) return c === "@" ? "an `@` rule" : "a character it doesn't read";
    css += c;
    i++;
  }
  const rules: CssRule[] = [];
  let count = 0;
  for (let at = 0; ; ) {
    const open = css.indexOf("{", at);
    if (open < 0) return trim(css.slice(at)) ? "text outside a rule" : rules;
    const close = css.indexOf("}", open);
    if (close < 0) return "a rule that doesn't end";
    const nested = css.indexOf("{", open + 1);
    if (nested >= 0 && nested < close) return "a rule in a rule";
    const selectors = css.slice(at, open).split(",").map(trim);
    if (selectors.some((s) => !s || s.includes("}") || s.includes(";"))) return "a selector it doesn't read";
    const declarations: [string, string][] = [];
    for (const part of css.slice(open + 1, close).split(";")) {
      if (!trim(part)) continue;
      if ((count += selectors.length) > MAX_DECLARATIONS) return "too many declarations";
      const colon = part.indexOf(":");
      const name = trim(part.slice(0, Math.max(colon, 0)));
      let value = trim(part.slice(colon + 1));
      const bang = value.lastIndexOf("!");
      if (bang >= 0) value = trim(value.slice(bang + 1)).toLowerCase() === "important" ? trim(value.slice(0, bang)) : "";
      if (colon < 0 || !/^-{0,2}[A-Za-z][A-Za-z0-9_-]{0,63}$/.test(name) || !value || value.length > 200 || value.includes("!")) return "a declaration it doesn't read";
      declarations.push([name.startsWith("--") ? name : name.toLowerCase(), value]);
    }
    rules.push({ selectors, declarations });
    at = close + 1;
  }
}
