'use client';
// Kiln in the person's language (docs/i18n.md): the browser's, or the one they picked, remembered on this browser. The
// panel's own setup page (/setup) uses the same screens and the browser's language.
//
// Text lives in catalogs by namespace (catalogs/<namespace>/<lang>.json): `setup`, everything the panel's /setup page
// can show, and `kiln`, the rest. Each namespace has its own hook (setup.ts, kiln.ts), so /setup never bundles Kiln's
// text. English is always there, imported; another language loads when it's needed.
import type { FrameWordsIn } from '@glassworks/frames/words';
import { pickLanguage, translator, type Catalog, type Noun, type TArgs } from '@glassworks/i18n';
import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { AVAILABLE, LANG_KEY, PENDING_ATTR } from './available';
import { PENDING_MS } from './early';
import { ENGLISH, madeFrom, upperFirst } from './made';

export type Namespace = 'setup' | 'kiln';
export type Loader = (lang: string) => Promise<Catalog>;
export interface FrameNames {
  the: ReadonlyMap<string, Noun>;
  short?: ReadonlyMap<string, Noun>;
  frames?: ReadonlyMap<string, FrameWordsIn>;
  /** a frame's own sentences that a session hands on in English (what Undo did), by that English */
  said?: ReadonlyMap<string, string>;
}
type Loaders = Partial<Record<Namespace, Loader>> & { names?: (lang: string) => Promise<FrameNames> };
type Catalogs = Partial<Record<Namespace, Catalog>> & { names?: FrameNames };

/** Only frame arguments are looked up. Keep the English even for an uninflected name if the message falls back. */
function frameArgs(args: TArgs | undefined, names?: FrameNames): TArgs | undefined {
  if (!args || !names) return args;
  const the = typeof args.the === 'string' && names.the.get(args.the);
  const short = typeof args.short === 'string' && names.short?.get(args.short);
  if (!the && !short) return args;
  return { ...args, ...(the && { the }), ...(short && { short }) };
}

interface Value {
  lang: string;
  /** The language last asked for, shown in the picker at once, while its text may still be loading. */
  picked: string;
  catalogs: Catalogs;
  choose?: (lang: string) => void;
}

const I18nContext = createContext<Value>({ lang: 'en', picked: 'en', catalogs: {} });

/** The language this browser gets: the one picked here before, else the browser's, among those Kiln has. Browser only. */
export function browserLanguage(): string {
  let picked: string | null = null;
  try {
    picked = localStorage.getItem(LANG_KEY);
  } catch {
    // storage blocked: the browser's language
  }
  const wanted = picked ? [picked] : navigator.languages?.length ? navigator.languages : [navigator.language];
  return pickLanguage(wanted, AVAILABLE);
}

/**
 * The catalogs and frame names for [lang]. One that fails, or takes longer than [timeoutMs] (as long as the page may stay
 * hidden), is left out and its text stays English; the others still apply.
 */
export async function loadCatalogs(lang: string, loaders: Loaders, timeoutMs = PENDING_MS): Promise<Catalogs> {
  if (lang === 'en') return {};
  const late = () => new Promise<undefined>((resolve) => setTimeout(() => resolve(undefined), timeoutMs));
  const entries = await Promise.all(
    Object.entries(loaders).map(async ([ns, load]) => [ns, await Promise.race([load(lang).catch(() => undefined), late()])] as const),
  );
  return Object.fromEntries(entries.filter(([, c]) => c !== undefined));
}

function settle(lang: string) {
  if (typeof document === 'undefined') return;
  document.documentElement.lang = lang;
  document.documentElement.removeAttribute(PENDING_ATTR);
}

/**
 * The language for everything under it. `initial`: already chosen and loaded (the /setup page loads before it draws).
 * Without it, the first render is English, matching the server's HTML, and the browser's language follows at once; the
 * page stays hidden meanwhile (early.ts), so nobody sees English flash first.
 */
export function I18nProvider({ loaders, initial, timeoutMs, children }: {
  loaders: Loaders;
  initial?: { lang: string; catalogs: Catalogs };
  /** How long a namespace may take to load before its text stays English (tests shorten it). */
  timeoutMs?: number;
  children: ReactNode;
}) {
  const [state, setState] = useState<{ lang: string; catalogs: Catalogs }>(initial ?? { lang: 'en', catalogs: {} });
  const [picked, setPicked] = useState(state.lang);
  // the newest request wins: a slow language that finishes after a newer pick doesn't replace it
  const latest = useRef(0);
  const load = useCallback(async (lang: string) => {
    const n = ++latest.current;
    setPicked(lang);
    const catalogs = await loadCatalogs(lang, loaders, timeoutMs);
    if (n !== latest.current) return;
    setState({ lang, catalogs });
    settle(lang);
  }, [loaders, timeoutMs]);
  useEffect(() => {
    if (initial) { settle(initial.lang); return; }
    void load(browserLanguage());
    // once, on the first render in the browser
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);
  const choose = useCallback((lang: string) => {
    try {
      localStorage.setItem(LANG_KEY, lang);
    } catch {
      // not remembered, still shown
    }
    void load(lang);
  }, [load]);
  const value = useMemo<Value>(() => ({ ...state, picked, choose }), [state, picked, choose]);
  return <I18nContext.Provider value={value}>{children}</I18nContext.Provider>;
}

/** A namespace's `t`, in the current language, falling back to [english] key by key. */
export function hookFor(ns: Namespace, english: Catalog): () => (key: string, args?: TArgs) => string {
  ENGLISH[ns] = english;
  return function useT() {
    const { lang, catalogs } = useContext(I18nContext);
    const own = catalogs[ns];
    const names = catalogs.names;
    return useMemo(() => {
      const { t } = translator(lang, own, english);
      if (!names || lang === 'en') return t;
      return (key: string, args?: TArgs) => t(key, frameArgs(args, names));
    }, [lang, own, names]);
  };
}

/**
 * Shows a text a session made (made.ts) in the current language: one `textFor` made is translated, and so are the
 * arguments it named as made (`nested`) and frame names. So is a frame's own sentence about Undo (`said`). Other text (the panel's own words, a network's name) stays as is.
 */
export function useText(): <T extends string | undefined>(s: T) => T {
  const { lang, catalogs } = useContext(I18nContext);
  return useMemo(() => {
    if (lang === 'en') return <T extends string | undefined>(s: T) => s;
    const show = (s: string): string => {
      const m = madeFrom(s);
      const english = m && ENGLISH[m.ns];
      if (!m || !english) return catalogs.names?.said?.get(s) ?? s;
      const args = m.args && Object.fromEntries(Object.entries(m.args).map(([k, v]) => [k, typeof v === 'string' && m.nested?.includes(k) ? show(v) : v]));
      const out = translator(lang, catalogs[m.ns], english).t(m.key, frameArgs(args, catalogs.names));
      return m.cap ? upperFirst(out) : out;
    };
    return <T extends string | undefined>(s: T) => (s === undefined ? s : show(s)) as T;
  }, [lang, catalogs]);
}

/** The language shown, the one last picked (the same once it has loaded), and how to pick another (absent outside a provider). */
export function useLanguage(): { lang: string; picked: string; choose?: (lang: string) => void } {
  const { lang, picked, choose } = useContext(I18nContext);
  return { lang, picked, choose };
}

export function useEveryFrameWords(): ReadonlyMap<string, FrameWordsIn> | undefined {
  return useContext(I18nContext).catalogs.names?.frames;
}

export function useFrameWords(id: string): FrameWordsIn | undefined {
  return useContext(I18nContext).catalogs.names?.frames?.get(id);
}

export { cap } from './made';
