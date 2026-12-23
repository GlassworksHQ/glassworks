// A color of a card's own CSS (Bubble Card's `styles`), as the Vitro engine takes one (theme/CssPaint.kt): a CSS color name,
// hex, `rgb()`, `hsl()`, `hwb()`, a `var()` of one, or `rgba(var(--x), .4)`. Read once, front to back.

import { trim } from "./vitroCssSheet";

const SPACE = " \t\n\r\f";
const LETTERS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
const DIGITS = "0123456789";

type Component = "number" | "percentage" | "none";

class Reader {
  at = 0;
  constructor(
    readonly text: string,
    private readonly names: ReadonlySet<string>,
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
    return this.colorFunction(word);
  }

  /** After `rgb(`, `hsl(` or `hwb(`: `defs.cssColorFunction`'s arguments, with commas or with spaces. */
  private colorFunction(word: string): boolean {
    const hue = ["hsl", "hsla", "hwb"].includes(word);
    if (!hue && word !== "rgb" && word !== "rgba") return false;
    const first = this.component(hue);
    if (!first) return false;
    const spaced = this.run(SPACE) !== "";
    if (this.eat(",")) return word !== "hwb" && this.commas(hue, first);
    if (!spaced || !this.component(false) || this.run(SPACE) === "" || !this.component(false)) return false;
    this.run(SPACE);
    if (this.eat("/")) {
      this.run(SPACE);
      if (!this.component(false)) return false;
      this.run(SPACE);
    }
    return this.eat(")");
  }

  /** The rest of `rgb(1, 2, 3)`, all numbers or all percentages, or `hsl(1, 2%, 3%)`, and a fourth for the opacity. */
  private commas(hue: boolean, first: Component): boolean {
    if (first === "none" || (hue && first === "percentage")) return false;
    const rest = hue ? "percentage" : first;
    this.run(SPACE);
    if (this.component(false) !== rest) return false;
    this.run(SPACE);
    if (!this.eat(",")) return false;
    this.run(SPACE);
    if (this.component(false) !== rest) return false;
    this.run(SPACE);
    if (this.eat(",")) {
      this.run(SPACE);
      const opacity = this.component(false);
      if (!opacity || opacity === "none") return false;
      this.run(SPACE);
    }
    return this.eat(")");
  }

  /** One argument: a number, a percentage, `none`, or for a [hue] an angle and no percentage. Null for anything else. */
  private component(hue: boolean): Component | null {
    const word = this.run(LETTERS).toLowerCase();
    if (word) return word === "none" ? "none" : null;
    if (!this.eat("+")) this.eat("-");
    const whole = this.run(DIGITS);
    if (whole.length > 6 || (this.eat(".") ? this.run(DIGITS) === "" : whole === "")) return null;
    if (this.eat("%")) return hue ? null : "percentage";
    const unit = this.run(LETTERS).toLowerCase();
    return unit === "" || (hue && ["deg", "rad", "grad", "turn"].includes(unit)) ? "number" : null;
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
export function cssPaint(text: string, kind: string, names: ReadonlySet<string>): boolean {
  const bare = trim(text).toLowerCase();
  if ((kind !== "color" && bare === "none") || (kind === "border" && bare === "0")) return true;
  const r = new Reader(text, names);
  if (kind === "border") {
    r.run(SPACE);
    if (!/^(?:[0-9](?:\.[0-9]{1,6})?|\.[0-9]{1,6})px$/.test(r.until(SPACE))) return false;
    r.run(SPACE);
    if (r.run(LETTERS).toLowerCase() !== "solid" || r.at === text.length || !SPACE.includes(text[r.at]!)) return false;
  }
  return r.paint(0) && r.done();
}
