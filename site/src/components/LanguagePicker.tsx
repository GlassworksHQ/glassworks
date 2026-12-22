"use client";

import { languageName } from "@glassworks/i18n";
import { usePathname, useRouter } from "next/navigation";
import { useSyncExternalStore } from "react";
import { useLang, useT } from "@/i18n/client";
import { LANGS, LANG_KEY, isTranslated, linkIn, splitPath } from "@/i18n/langs";
import { GlobeGlyph } from "./Glyphs";
import s from "./TopNav.module.css";

const never = () => () => {};
const read = () => {
  try {
    const picked = localStorage.getItem(LANG_KEY);
    return picked && LANGS.includes(picked) ? picked : "en";
  } catch {
    return "en";
  }
};

/** The language picked here before, for links from the pages that are in English only; English before hydration. */
export const usePickedLang = () => useSyncExternalStore(never, read, () => "en");

/** The page in another language, each by its own name. Only where the page has one. */
export function LanguagePicker() {
  const t = useT();
  const lang = useLang();
  const router = useRouter();
  const [, path] = splitPath(usePathname());
  if (!isTranslated(path)) return null;
  return (
    <span className={s.lang}>
      <GlobeGlyph />
      <select
        aria-label={t("nav.language")}
        title={languageName(lang)}
        value={lang}
        onChange={(e) => {
          const next = e.target.value;
          try {
            localStorage.setItem(LANG_KEY, next);
          } catch {
            // not remembered, still opened
          }
          router.push(linkIn(next, path) + window.location.hash);
        }}
      >
        {LANGS.map((l) => (
          <option key={l} value={l} lang={l}>
            {languageName(l)}
          </option>
        ))}
      </select>
    </span>
  );
}
