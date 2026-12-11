// Text made outside React: the sessions, a radio plan, an error a person reads. It is made in English, as before, so
// state, logs and tests read the same; each text also remembers the key and arguments it came from, so a screen shows
// it in the person's language (useText, I18n.tsx), and again in another one when they pick it.
import { format, type Args, type Catalog } from '@glassworks/i18n';
import type { Namespace } from './I18n';

interface Made { ns: Namespace; key: string; args?: Args }

/** How many texts are remembered: far more than any screen shows; the oldest goes first. */
const MAX = 2000;
const made = new Map<string, Made>();

/** English by namespace, for each namespace this bundle has (/setup has only `setup`). */
export const ENGLISH: Partial<Record<Namespace, Catalog>> = {};

/**
 * A namespace's `t` for code outside React: the English text for [key], remembered with its key. Import it as `t`
 * (`import { setupText as t }`), so the catalog check finds the keys.
 */
export function textFor(ns: Namespace, english: Catalog): (key: string, args?: Args) => string {
  ENGLISH[ns] = english;
  return (key, args) => {
    const s = format(Object.hasOwn(english, key) ? english[key]! : key, args, 'en');
    made.delete(s);
    made.set(s, { ns, key, args });
    if (made.size > MAX) made.delete(made.keys().next().value!);
    return s;
  };
}

/** Where [s] came from, if a `textFor` made it. */
export function madeFrom(s: string): Made | undefined {
  return made.get(s);
}
