// Text made outside React: the sessions, a radio plan, an error a person reads. It is made in English, as before, so
// state, logs and tests read the same; each text also remembers the key and arguments it came from, so a screen shows
// it in the person's language (useText, I18n.tsx), and again in another one when they pick it.
import { translator, type Catalog, type TArgs } from '@glassworks/i18n';
import type { Namespace } from './I18n';

/** `nested`: the arguments that are texts made here too, shown translated; every other argument is shown as it is. */
interface Made { ns: Namespace; key: string; args?: TArgs; nested?: readonly string[]; cap?: boolean }

/** How many texts are remembered: far more than any screen shows; the oldest goes first. */
const MAX = 5000;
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
  return (key, args, nested) => remember(en.t(key, args), { ns, key, args, ...(nested?.length ? { nested } : {}) });
}

function remember(s: string, m: Made): string {
  made.delete(s);
  made.set(s, m);
  if (made.size > MAX) made.delete(made.keys().next().value!);
  return s;
}

const upperFirst = (s: string) => s.charAt(0).toLocaleUpperCase() + s.slice(1);

/**
 * [s] with its first letter a capital: a sentence that starts with the device's name (`{the} joins the network`). A
 * text `textFor` made stays translatable, a capital in every language.
 */
export function cap(s: string): string {
  const c = upperFirst(s);
  const m = made.get(s);
  return m && c !== s ? remember(c, { ...m, cap: true }) : c;
}

export { upperFirst };

/** Where [s] came from, if a `textFor` made it. */
export function madeFrom(s: string): Made | undefined {
  return made.get(s);
}
