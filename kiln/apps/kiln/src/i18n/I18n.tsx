'use client';
// Kiln in the person's language (docs/i18n.md): the browser's, or the one they picked, remembered on this browser. The
// panel's own setup page (/setup) uses the same screens and the browser's language.
//
// Text lives in catalogs by namespace (catalogs/<namespace>/<lang>.json): `setup`, everything the panel's /setup page
// can show, and `kiln`, the rest. Each namespace has its own hook (setup.ts, kiln.ts), so /setup never bundles Kiln's
// text. English is always there, imported; another language loads when it's needed.
import { pickLanguage, translator, type Args, type Catalog } from '@glassworks/i18n';
import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { AVAILABLE, LANG_KEY, PENDING_ATTR } from './available';

export type Namespace = 'setup' | 'kiln';
export type Loader = (lang: string) => Promise<Catalog>;
type Catalogs = Partial<Record<Namespace, Catalog>>;

interface Value {
  lang: string;
  catalogs: Catalogs;
  choose?: (lang: string) => void;
}

const I18nContext = createContext<Value>({ lang: 'en', catalogs: {} });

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

/** Every namespace's catalog for [lang]; one that fails to load is left out, and its text stays English. */
export async function loadCatalogs(lang: string, loaders: Partial<Record<Namespace, Loader>>): Promise<Catalogs> {
  if (lang === 'en') return {};
  const entries = await Promise.all(
    Object.entries(loaders).map(async ([ns, load]) => [ns, await load!(lang).catch(() => undefined)] as const),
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
export function I18nProvider({ loaders, initial, children }: {
  loaders: Partial<Record<Namespace, Loader>>;
  initial?: { lang: string; catalogs: Catalogs };
  children: ReactNode;
}) {
  const [state, setState] = useState<{ lang: string; catalogs: Catalogs }>(initial ?? { lang: 'en', catalogs: {} });
  const load = useCallback(async (lang: string) => {
    const catalogs = await loadCatalogs(lang, loaders);
    setState({ lang, catalogs });
    settle(lang);
  }, [loaders]);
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
  const value = useMemo<Value>(() => ({ ...state, choose }), [state, choose]);
  return <I18nContext.Provider value={value}>{children}</I18nContext.Provider>;
}

/** A namespace's `t`, in the current language, falling back to [english] key by key. */
export function hookFor(ns: Namespace, english: Catalog): () => (key: string, args?: Args) => string {
  return function useT() {
    const { lang, catalogs } = useContext(I18nContext);
    const own = catalogs[ns];
    return useMemo(() => translator(lang, own ?? english, english).t, [lang, own]);
  };
}

/** The language shown, and how to pick another (absent outside a provider). */
export function useLanguage(): { lang: string; choose?: (lang: string) => void } {
  const { lang, choose } = useContext(I18nContext);
  return { lang, choose };
}
