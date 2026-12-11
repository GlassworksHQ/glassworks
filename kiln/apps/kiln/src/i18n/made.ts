// Text made outside React: the sessions, a radio plan, an error a person reads. It is made in English, as before, so
// state, logs and tests read the same; each text also remembers the key and arguments it came from, so a screen shows
// it in the person's language (useText, I18n.tsx), and again in another one when they pick it.
import { translator, type Catalog, type TArgs } from '@glassworks/i18n';
import type { Namespace } from './I18n';

/** `nested`: the arguments that are texts made here too, shown translated; every other argument is shown as it is. */
interface Made { ns: Namespace; key: string; args?: TArgs; nested?: readonly string[] }

/** How many texts are remembered: far more than any screen shows; the oldest goes first. */
const MAX = 2000;
const made = new Map<string, Made>();

/** English by namespace, for each namespace this bundle has (/setup has only `setup`). */
export const ENGLISH: Partial<Record<Namespace, Catalog>> = {};

/**
 * A namespace's `t` for code outside React: the English text for [key], remembered with its key. Import it as `t`
 * (`import { setupText as t }`), so the catalog check finds the keys. [nested]: the arguments that are themselves texts
 * made this way (`t('radio.status', { status }, ['status'])`), so they show translated too. Any other argument
 * (a network's name, the panel's own words) is shown as given, even if it reads like one of Kiln's texts. A Noun
 * argument (a frame's `the`) is English's text here, and its own language's on screen.
 */
export function textFor(ns: Namespace, english: Catalog): (key: string, args?: TArgs, nested?: readonly string[]) => string {
  ENGLISH[ns] = english;
  const en = translator('en', english, english);
  return (key, args, nested) => {
    const s = en.t(key, args);
    made.delete(s);
    made.set(s, { ns, key, args, ...(nested?.length ? { nested } : {}) });
    if (made.size > MAX) made.delete(made.keys().next().value!);
    return s;
  };
}

/** Where [s] came from, if a `textFor` made it. */
export function madeFrom(s: string): Made | undefined {
  return made.get(s);
}
