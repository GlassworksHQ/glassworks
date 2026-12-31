"use client";
// The site's text in client components: a page hands over the keys they use (<ClientText>), so no catalog is bundled.
import { translator, type Catalog } from "@glassworks/i18n";
import { createContext, useContext, useEffect, useMemo, type ReactNode } from "react";
import { linkIn } from "./langs";
import type { T } from "./text";

const missing = (key: string) => {
  throw new Error(`site/src/i18n: "${key}" isn't in this page's <ClientText>`);
};

const TextContext = createContext<{ lang: string; texts: Catalog }>({ lang: "en", texts: {} });

export function TextProvider({ lang, texts, children }: { lang: string; texts: Catalog; children: ReactNode }) {
  const outer = useContext(TextContext);
  const value = useMemo(() => ({ lang, texts: { ...outer.texts, ...texts } }), [lang, texts, outer.texts]);
  return <TextContext value={value}>{children}</TextContext>;
}

export const useLang = () => useContext(TextContext).lang;

/** Where an English address of the site is in this page's language. */
export function useAt() {
  const lang = useLang();
  return (href: string) => linkIn(lang, href);
}

export function useT(): T {
  const { lang, texts } = useContext(TextContext);
  // no English apart from [texts]: the same catalog for both would count by English's plural rules in every language
  return useMemo(() => translator(lang, texts, {}, missing).t, [lang, texts]);
}

/** <html lang> after a navigation inside the site: the head's script (langs.ts) only runs on a full load. */
export function PageLang({ lang }: { lang: string }) {
  useEffect(() => {
    document.documentElement.lang = lang;
    return () => { document.documentElement.lang = "en"; };
  }, [lang]);
  return null;
}
