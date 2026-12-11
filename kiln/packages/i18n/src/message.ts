// The ICU MessageFormat subset every Glassworks catalog uses, on the panel (pane-api, Kotlin) and on the web: an
// argument `{name}`, a number `{n, number}`, `{n, plural, =0 {…} one {# …} other {# …}}` and `{x, select, a {…} other {…}}`.
// Nothing else, so the two sides can't drift: a message that parses here parses there, and says the same.
//
// Apostrophes follow ICU's default (DOUBLE_OPTIONAL): `''` is one apostrophe, and a single one starts quoted text only
// before `{`, `}` (or `#` inside a plural), so English like "don't" needs no escaping.

export type Args = Readonly<Record<string, string | number>>;

type Node =
  | string
  | { kind: 'arg'; name: string }
  | { kind: 'number'; name: string }
  | { kind: 'pound' }
  | { kind: 'plural'; name: string; options: ReadonlyMap<string, Node[]> }
  | { kind: 'select'; name: string; options: ReadonlyMap<string, Node[]> };

/** A message that isn't in the subset, with where it went wrong. */
export class MessageError extends Error {
  override name = 'MessageError';
  constructor(message: string, readonly source: string, readonly at: number) {
    super(`${message} at ${at} in ${JSON.stringify(source)}`);
  }
}

const PLURAL_KEYS = new Set(['zero', 'one', 'two', 'few', 'many', 'other']);

class Parser {
  i = 0;
  constructor(readonly src: string) {}

  fail(what: string): never {
    throw new MessageError(what, this.src, this.i);
  }

  ws() {
    while (this.i < this.src.length && /\s/.test(this.src[this.i]!)) this.i++;
  }

  word(): string {
    const start = this.i;
    while (this.i < this.src.length && !/[\s,{}]/.test(this.src[this.i]!)) this.i++;
    if (this.i === start) this.fail('expected a name');
    return this.src.slice(start, this.i);
  }

  /** Text and arguments up to the end, or (nested) up to the `}` that closes this option, which it leaves in place. */
  message(nested: boolean, inPlural: boolean): Node[] {
    const out: Node[] = [];
    let text = '';
    const flush = () => { if (text) { out.push(text); text = ''; } };
    while (this.i < this.src.length) {
      const c = this.src[this.i]!;
      if (c === "'") {
        const next = this.src[this.i + 1];
        if (next === "'") { text += "'"; this.i += 2; continue; }
        if (next === '{' || next === '}' || (inPlural && next === '#')) {
          this.i++;
          for (;;) {
            if (this.i >= this.src.length) this.fail('unclosed quote');
            const q = this.src[this.i]!;
            if (q === "'") {
              if (this.src[this.i + 1] === "'") { text += "'"; this.i += 2; continue; }
              this.i++;
              break;
            }
            text += q;
            this.i++;
          }
          continue;
        }
        text += c;
        this.i++;
        continue;
      }
      if (c === '}') {
        if (nested) { flush(); return out; }
        this.fail('unmatched }');
      }
      if (c === '#' && inPlural) { flush(); out.push({ kind: 'pound' }); this.i++; continue; }
      if (c === '{') { flush(); out.push(this.argument(inPlural)); continue; }
      text += c;
      this.i++;
    }
    if (nested) this.fail('unclosed {');
    flush();
    return out;
  }

  argument(inPlural: boolean): Node {
    this.i++; // {
    this.ws();
    const name = this.word();
    this.ws();
    if (this.src[this.i] === '}') { this.i++; return { kind: 'arg', name }; }
    if (this.src[this.i] !== ',') this.fail('expected , or }');
    this.i++;
    this.ws();
    const type = this.word();
    this.ws();
    if (type === 'number') {
      if (this.src[this.i] !== '}') this.fail('a number takes no style');
      this.i++;
      return { kind: 'number', name };
    }
    if (type !== 'plural' && type !== 'select') this.fail(`unknown type ${type}`);
    if (this.src[this.i] !== ',') this.fail('expected ,');
    this.i++;
    const options = new Map<string, Node[]>();
    for (;;) {
      this.ws();
      if (this.src[this.i] === '}') { this.i++; break; }
      if (this.i >= this.src.length) this.fail('unclosed {');
      const word = this.word();
      const exact = type === 'plural' && /^=\d+$/.test(word);
      if (type === 'plural' && !exact && !PLURAL_KEYS.has(word)) this.fail(`not a plural form: ${word}`);
      // `=01` is `=1`: the value it's compared with is a number
      const key = exact ? `=${Number(word.slice(1))}` : word;
      if (options.has(key)) this.fail(`${key} twice`);
      this.ws();
      if (this.src[this.i] !== '{') this.fail('expected {');
      this.i++;
      options.set(key, this.message(true, type === 'plural' || inPlural));
      this.i++; // }
    }
    if (!options.has('other')) this.fail(`${type} needs other`);
    return { kind: type, name, options };
  }
}

const parsed = new Map<string, Node[]>();

function parse(src: string): Node[] {
  let nodes = parsed.get(src);
  if (!nodes) {
    nodes = new Parser(src).message(false, false);
    parsed.set(src, nodes);
  }
  return nodes;
}

const pluralRules = new Map<string, Intl.PluralRules>();
const numberFormats = new Map<string, Intl.NumberFormat>();
const rulesFor = (lang: string) => pluralRules.get(lang) ?? pluralRules.set(lang, new Intl.PluralRules(lang)).get(lang)!;
const numbersFor = (lang: string) => numberFormats.get(lang) ?? numberFormats.set(lang, new Intl.NumberFormat(lang)).get(lang)!;

/** The argument [name] the caller gave, never one an object inherits (`{toString}` stays as written). */
const arg = (args: Args, name: string) => (Object.hasOwn(args, name) ? args[name] : undefined);

function render(nodes: readonly Node[], args: Args, lang: string, n: number | undefined): string {
  let out = '';
  for (const node of nodes) {
    if (typeof node === 'string') { out += node; continue; }
    switch (node.kind) {
      case 'arg': {
        const v = arg(args, node.name);
        out += v === undefined ? `{${node.name}}` : String(v);
        break;
      }
      case 'number': {
        const v = arg(args, node.name);
        out += v === undefined ? `{${node.name}}` : numbersFor(lang).format(Number(v));
        break;
      }
      case 'pound':
        out += n === undefined ? '#' : numbersFor(lang).format(n);
        break;
      case 'plural': {
        const raw = arg(args, node.name);
        if (raw === undefined) { out += `{${node.name}}`; break; }
        const v = Number(raw);
        const pick = node.options.get(`=${v}`) ?? node.options.get(rulesFor(lang).select(v)) ?? node.options.get('other')!;
        out += render(pick, args, lang, v);
        break;
      }
      case 'select': {
        const v = arg(args, node.name);
        const pick = (v === undefined ? undefined : node.options.get(String(v))) ?? node.options.get('other')!;
        out += render(pick, args, lang, n);
        break;
      }
    }
  }
  return out;
}

/** [message] with [args] filled in, plurals and numbers in [lang]'s rules. Throws [MessageError] if it isn't in the subset. */
export function format(message: string, args: Args = {}, lang = 'en'): string {
  return render(parse(message), args, lang, undefined);
}

/** The argument names [message] uses (`#` excluded), for checking a translation against English. Throws like [format]. */
export function argumentsOf(message: string): Set<string> {
  const names = new Set<string>();
  const walk = (nodes: readonly Node[]) => {
    for (const node of nodes) {
      if (typeof node === 'string' || node.kind === 'pound') continue;
      names.add(node.name);
      if (node.kind === 'plural' || node.kind === 'select') for (const o of node.options.values()) walk(o);
    }
  };
  walk(parse(message));
  return names;
}
