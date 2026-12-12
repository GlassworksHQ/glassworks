// Each frame's words in another language (docs/i18n.md, "A frame's words"): frames/<id>/design/words/<lang>.json, over
// the English in its installer.json, text only and in the same shape (tools/i18n/check.py checks both). A language's
// file is loaded when a page in that language needs it, like Kiln's catalogs; a frame without one stays English.
import type { Noun } from '@glassworks/i18n';

/** A frame's words file: installer.json's sections with text, each in installer.json's shape, any part of it. */
export interface FrameWordsIn {
  words?: Readonly<Record<string, unknown>>;
  device?: Readonly<Record<string, unknown>>;
  picker?: Readonly<Record<string, unknown>>;
  flows?: Readonly<Record<string, unknown>>;
  onDevice?: Readonly<Record<string, unknown>>;
}

type Load = () => Promise<{ default: unknown }>;
type Languages = Readonly<Record<string, Load>>;

const panel: Languages = { de: () => import('../../../frames/aqara-s1-plus/design/words/de.json') };

/** By frame id, then language: every words file there is. A test checks this against the folders. */
export const FRAME_WORDS: Readonly<Record<string, Languages>> = {
  'aqara-s1-plus': panel,
  'generic-android': { de: () => import('../../../frames/generic-android/design/words/de.json') },
  'lululemon-mirror': { de: () => import('../../../frames/lululemon-mirror/design/words/de.json') },
  'shelly-wall-display-xl': { de: () => import('../../../frames/shelly-wall-display-xl/design/words/de.json') },
};

/** Frame [id]'s words in [lang], or none: English, a frame or language without a file, or a file that won't load. */
export function frameWordsIn(id: string, lang: string): Promise<FrameWordsIn | undefined> {
  return wordsIn(Object.hasOwn(FRAME_WORDS, id) ? FRAME_WORDS[id] : undefined, lang);
}

/** The setup steps use this when no frame supplied a name, as on the panel's own /setup page. */
export const DEFAULT_PANEL = 'the panel';

/** /setup needs only this noun. Keep installer data and the other frames out of its bundle (DeviceNamesTest). */
export async function panelNoun(lang: string): Promise<Noun> {
  return nounOf(DEFAULT_PANEL, (await wordsIn(panel, lang))?.words);
}

async function wordsIn(langs: Languages | undefined, lang: string): Promise<FrameWordsIn | undefined> {
  const load = langs && Object.hasOwn(langs, lang) ? langs[lang] : undefined;
  if (!load) return undefined;
  try {
    return (await load()).default as FrameWordsIn;
  } catch {
    return undefined; // the page stays in English words rather than failing
  }
}

const plain = (v: unknown): v is Record<string, unknown> =>
  typeof v === 'object' && v !== null && !Array.isArray(v) && Object.getPrototypeOf(v) === Object.prototype;

/**
 * [english] with [patch]'s text over it, wherever both have text at the same place: a string over a string, a list over
 * a list of the same length, item by item, and a plain object into a plain object. Anything else in [english] (code,
 * numbers, a list the patch doesn't match) stays as it is, so a stale or partial file never breaks a frame.
 */
export function overlay<T>(english: T, patch: unknown): T {
  if (typeof english === 'string') return (typeof patch === 'string' && patch.trim() ? patch : english) as T;
  if (Array.isArray(english)) {
    return (Array.isArray(patch) && patch.length === english.length ? english.map((e, i) => overlay(e, patch[i])) : english) as T;
  }
  if (plain(english) && plain(patch)) {
    const out: Record<string, unknown> = { ...english };
    for (const k of Object.keys(patch)) if (Object.hasOwn(english, k)) out[k] = overlay(english[k], patch[k]);
    return out as T;
  }
  return english;
}

/**
 * How a sentence names the frame, as a Noun for a translated message's `{the}`: [section]'s `the` and `theForms` (a words
 * file's `words` or `device`), else English's [the] for both.
 */
export function nounOf(the: string, section?: Readonly<Record<string, unknown>>): Noun {
  const text = typeof section?.the === 'string' && section.the.trim() ? section.the : the;
  const forms: Record<string, string> = {};
  if (plain(section?.theForms)) {
    for (const [k, v] of Object.entries(section.theForms)) if (typeof v === 'string' && v.trim()) forms[k] = v;
  }
  return { text, forms, en: the };
}
