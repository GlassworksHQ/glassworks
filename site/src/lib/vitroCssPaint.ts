// A color of a card's own CSS (Bubble Card's `styles`), as the Vitro engine takes one (theme/CssPaint.kt): a CSS color name,
// hex, `rgb()`, `hsl()`, `hwb()`, a `var()` of one, or `rgba(var(--x), .4)`. Read once, front to back.

const SPACE = " \t\n\r\f";
const LETTERS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
const DIGITS = "0123456789";

class Reader {
  at = 0;
  constructor(
    readonly text: string,
    private readonly names: ReadonlySet<string>,
    private readonly fn: RegExp,
  ) {}

  run(chars: string): string {
    const start = this.at;
    while (this.at < this.text.length && chars.includes(this.text[this.at]!)) this.at++;
    return this.text.slice(start, this.at);
  }

  until(chars: string): string {
    const start = this.at;
    while (this.at < this.text.length && !chars.includes(this.text[this.at]!)) this.at++;
    return this.text.slice(start, this.at);
  }

  eat(s: string): boolean {
    if (!this.text.startsWith(s, this.at)) return false;
    this.at += s.length;
    return true;
  }

  done(): boolean {
    this.run(SPACE);
    return this.at === this.text.length;
  }

  private name(): boolean {
    return this.eat("--") && this.run(LETTERS + DIGITS + "-_") !== "";
  }

  paint(depth: number): boolean {
    this.run(SPACE);
    const start = this.at;
    if (this.eat("#")) return [3, 4, 6, 8].includes(this.run(DIGITS + "abcdefABCDEF").length);
    const word = this.run(LETTERS).toLowerCase();
    if (!this.eat("(")) return word === "transparent" || this.names.has(word);
    if (word === "var") return this.variable(depth);
    this.run(SPACE);
    if ((word === "rgb" || word === "rgba") && this.eat("var(")) {
      this.run(SPACE);
      if (!this.name()) return false;
      this.run(SPACE);
      if (!this.eat(")")) return false;
      this.run(SPACE);
      if (!this.eat(",")) return false;
      this.run(SPACE);
      if (!/^(?:[0-9]{1,6}(?:\.[0-9]{1,6})?|\.[0-9]{1,6})$/.test(this.run(DIGITS + "."))) return false;
      this.run(SPACE);
      return this.eat(")");
    }
    this.until("()");
    return this.eat(")") && this.fn.test(this.text.slice(start, this.at));
  }

  private variable(depth: number): boolean {
    this.run(SPACE);
    if (depth >= 5 || !this.name()) return false;
    this.run(SPACE);
    if (this.eat(",")) {
      if (!this.paint(depth + 1)) return false;
      this.run(SPACE);
    }
    return this.eat(")");
  }
}

/** Whether a `paint` spec takes `text`: a "color", a "background" or a "border". */
export function cssPaint(text: string, kind: string, names: ReadonlySet<string>, fn: RegExp): boolean {
  const bare = text.trim().toLowerCase();
  if ((kind !== "color" && bare === "none") || (kind === "border" && bare === "0")) return true;
  const r = new Reader(text, names, fn);
  if (kind === "border") {
    r.run(SPACE);
    if (!/^(?:[0-9](?:\.[0-9]{1,6})?|\.[0-9]{1,6})px$/.test(r.until(SPACE))) return false;
    r.run(SPACE);
    if (r.run(LETTERS).toLowerCase() !== "solid" || r.at === text.length || !SPACE.includes(text[r.at]!)) return false;
  }
  return r.paint(0) && r.done();
}
