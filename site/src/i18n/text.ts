// The site's text on the server: each language's catalog (catalogs/site/<lang>.json, docs/i18n.md), and the words of the
// repo's own data (data/<lang>.json, by the English they translate). Only server code imports this: client components
// get the keys they use from <ClientText>.
import { translator, type Catalog, type TArgs } from "@glassworks/i18n";
import type { FrameDesign } from "@glassworks/frame-card";
import { catalogs, data } from "./load";

export type T = (key: string, args?: TArgs) => string;

const missing = (key: string) => {
  throw new Error(`site/src/i18n: no text for "${key}" in catalogs/site/en.json`);
};

const made = new Map<string, T>();

/** [lang]'s `t`. A key it doesn't have yet is in English; one English doesn't have stops the build. */
export function textFor(lang: string): T {
  let t = made.get(lang);
  if (!t) made.set(lang, (t = translator(lang, catalogs[lang], catalogs.en, missing).t));
  return t;
}

/** The texts whose keys start with one of [ns] ("nav", "story"), for a client component. */
export function textsIn(lang: string, ns: readonly string[]): Catalog {
  const wanted = (key: string) => ns.some((n) => key.startsWith(`${n}.`));
  return Object.fromEntries(Object.entries({ ...catalogs.en, ...catalogs[lang] }).filter(([k]) => wanted(k)));
}

const words = new Map(Object.entries(data).map(([lang, texts]) => [lang, new Map(Object.entries(texts))]));

/** [english], a text from the repo's data (a frame's, a shard's), in [lang]; as it is when it isn't translated. */
export const said = (lang: string, english: string): string => words.get(lang)?.get(english) ?? english;

function deep<V>(lang: string, value: V): V {
  if (typeof value === "string") return said(lang, value) as V;
  if (Array.isArray(value)) return value.map((v) => deep(lang, v)) as V;
  if (value && typeof value === "object") return Object.fromEntries(Object.entries(value).map(([k, v]) => [k, deep(lang, v)])) as V;
  return value;
}

/**
 * [f] with the text a page shows in [lang], field by field. Its ids, model and a spec's label (which picks its icon)
 * stay as they are, and so do its credits: they quote other people.
 */
export function frameIn(f: FrameDesign, lang: string): FrameDesign {
  if (lang === "en") return f;
  const text = <K extends keyof FrameDesign>(k: K) => (f[k] === undefined ? {} : { [k]: deep(lang, f[k]) });
  return {
    ...f,
    ...text("aka"), ...text("summary"), ...text("notice"), ...text("legacy"), ...text("ratingsNote"),
    ...text("install"), ...text("ratings"), ...text("panes"),
    specs: f.specs.map((s) => ({ ...s, value: said(lang, s.value) })),
  };
}
