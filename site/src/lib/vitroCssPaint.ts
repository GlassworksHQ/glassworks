// A color of a card's own CSS (Bubble Card's `styles`), as the Vitro engine takes one (theme/CssPaint.kt): a CSS color name,
// hex, `rgb()`, `hsl()`, `hwb()`, a `var()` of one, `rgba(var(--x), .4)`, or a `color-mix()` of two. Read once, front to
// back.

import { startsWithCssVar } from "./vitroCss";
import { trim } from "./vitroCssSheet";

const SPACE = " \t\n\r\f";
const LETTERS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
const DIGITS = "0123456789";

const MIX = "color-mix(";
/** The spaces Vitro mixes in, and whether each has a hue. */
const MIX_SPACES: Record<string, boolean> = { srgb: false, "srgb-linear": false, oklab: false, oklch: true, hsl: true, hwb: true };

type Component = "number" | "percentage" | "none";

class Reader {
  at = 0;
  /** Whether a `var()` was read. */
  themed = false;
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

  eatVar(): boolean {
    if (!startsWithCssVar(this.text, this.at)) return false;
    this.at += 4;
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
    if (this.text.slice(this.at, this.at + MIX.length).toLowerCase() === MIX) return this.mix(depth);
    const word = this.run(LETTERS).toLowerCase();
    if (!this.eat("(")) return word === "transparent" || this.names.has(word);
    if (word === "var") return this.variable(depth);
    this.run(SPACE);
    if ((word === "rgb" || word === "rgba") && this.eatVar()) {
      this.themed = true;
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

  /** `color-mix(in <space> [<way> hue], <paint> [<%>], <paint> [<%>])`, whose shares may stand before the paints too. */
  private mix(depth: number): boolean {
    if (depth >= 5) return false;
    this.at += MIX.length;
    const how = this.until(",()")
      .toLowerCase()
      .split(/[ \t\n\r\f]+/)
      .filter(Boolean);
    if (how[0] !== "in" || !Object.hasOwn(MIX_SPACES, how[1])) return false;
    const plain = how.length === 2;
    if (!plain && !(how.length === 4 && MIX_SPACES[how[1]] && ["shorter", "longer", "increasing", "decreasing"].includes(how[2]!) && how[3] === "hue")) return false;
    let none = 0;
    for (let i = 0; i < 2; i++) {
      if (!this.eat(",")) return false;
      this.run(SPACE);
      let share = this.percent();
      const before = share !== null;
      if (before && this.run(SPACE) === "") return false;
      if (!this.paint(depth + 1)) return false;
      const gap = this.text[this.at - 1] === ")" || SPACE.includes(this.text[this.at] ?? "x");
      this.run(SPACE);
      if (!before) {
        share = this.percent();
        if (share !== null && !gap) return false;
      }
      if (share === 0) none++;
      this.run(SPACE);
    }
    return this.eat(")") && none < 2;
  }

  /** A share from 0 to 100, or null and nothing read. */
  private percent(): number | null {
    const from = this.at;
    this.eat("+");
    const share = this.run(DIGITS + ".");
    if (/^(?:[0-9]{1,6}(?:\.[0-9]{1,6})?|\.[0-9]{1,6})$/.test(share) && Number(share) <= 100 && this.eat("%")) return Number(share);
    this.at = from;
    return null;
  }

  private variable(depth: number): boolean {
    this.themed = true;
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

/** Whether a `paint` spec takes `text`: a "color", a "background", a "border", or a "mix": a `color-mix()` of plain colors. */
export function cssPaint(text: string, kind: string, names: ReadonlySet<string>): boolean {
  const bare = trim(text).toLowerCase();
  if (kind === "mix") {
    const mixed = new Reader(text, names);
    return bare.startsWith(MIX) && mixed.paint(0) && mixed.done() && !mixed.themed;
  }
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
