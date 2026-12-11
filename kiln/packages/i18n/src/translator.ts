// A catalog lookup: the language's text when it has the key, else English's, so a half-translated language still works.
import { format, MessageError, type Args } from './message';

/** One language's text by key, in the subset `format` reads. */
export type Catalog = Readonly<Record<string, string>>;

export interface Translator {
  /** The language this translator speaks (a BCP 47 tag). */
  readonly lang: string;
  /** The text for [key] with [args] filled in. */
  t: (key: string, args?: Args) => string;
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
          return format(own, args, lang);
        } catch (e) {
          if (!(e instanceof MessageError)) throw e;
        }
      }
      const en = Object.hasOwn(english, key) ? english[key] : undefined;
      if (en === undefined) {
        onMissing(key);
        return key;
      }
      return format(en, args, 'en');
    },
  };
}
