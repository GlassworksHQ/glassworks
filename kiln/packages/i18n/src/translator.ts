// A catalog lookup: the language's text when it has the key, else English's, so a half-translated language still works.
import { argumentsOf, format, MessageError, type Args } from './message';

/** One language's text by key, in the subset `format` reads. */
export type Catalog = Readonly<Record<string, string>>;

/**
 * A name a sentence can inflect, like a frame's `the` ("the panel", "das Panel"): its text in the translator's language,
 * its forms by name (languages.json `forms`: German's `dat` is "dem Panel"), and English's text, for a message that
 * falls back to English. A translation asks for a form as `{the.dat}`; English never does.
 */
export interface Noun {
  readonly text: string;
  readonly forms?: Readonly<Record<string, string>>;
  readonly en: string;
}

/** A message's arguments as a caller gives them: a Noun where a sentence names something it may inflect. */
export type TArgs = Readonly<Record<string, string | number | Noun>>;

export interface Translator {
  /** The language this translator speaks (a BCP 47 tag). */
  readonly lang: string;
  /** The text for [key] with [args] filled in. */
  t: (key: string, args?: TArgs) => string;
}

const isNoun = (v: unknown): v is Noun => typeof v === 'object' && v !== null;

const used = new Map<string, readonly string[]>();
const namesIn = (message: string): readonly string[] => {
  let names = used.get(message);
  if (!names) used.set(message, (names = [...argumentsOf(message)]));
  return names;
};

/**
 * [args] as [message] reads them: a Noun as its text (English's when [english]), and a form it asks for (`{the.dat}`) as
 * the Noun's form, its plain text when the Noun has no such form, or the plain argument when it isn't a Noun.
 */
function resolve(message: string, args: TArgs | undefined, english: boolean): Args {
  if (!args) return {};
  const out: Record<string, string | number> = {};
  for (const name of namesIn(message)) {
    if (Object.hasOwn(args, name)) {
      const v = args[name]!;
      out[name] = isNoun(v) ? (english ? v.en : v.text) : v;
      continue;
    }
    const dot = name.indexOf('.');
    if (dot < 0) continue;
    const base = name.slice(0, dot);
    if (!Object.hasOwn(args, base)) continue;
    const v = args[base]!;
    const form = name.slice(dot + 1);
    out[name] = !isNoun(v) ? v : english ? v.en : v.forms && Object.hasOwn(v.forms, form) ? v.forms[form]! : v.text;
  }
  return out;
}

/**
 * A translator for [lang]: [catalog]'s text where it has the key and the message is good, else [english]'s with English
 * rules. A key English doesn't have either comes back as the key itself, after [onMissing] (CI's catalog check is what
 * keeps that from shipping).
 */
export function translator(lang: string, catalog: Catalog | undefined, english: Catalog, onMissing: (key: string) => void = () => {}): Translator {
  return {
    lang,
    t(key, args) {
      const own = catalog === english || !catalog || !Object.hasOwn(catalog, key) ? undefined : catalog[key];
      if (own !== undefined) {
        try {
          return format(own, resolve(own, args, lang === 'en'), lang);
        } catch (e) {
          if (!(e instanceof MessageError)) throw e;
        }
      }
      const en = Object.hasOwn(english, key) ? english[key] : undefined;
      if (en === undefined) {
        onMissing(key);
        return key;
      }
      return format(en, resolve(en, args, true), 'en');
    },
  };
}
