"use client";

import { useAddressLang } from "@/i18n/useAddressLang";
import chrome from "./chrome.module.css";

const ID = "skip-link";

/** The first link on every page, in the address's language: the root layout around it can't know which that is. */
export function SkipLink({ texts }: { texts: Partial<Record<string, string>> }) {
  const lang = useAddressLang(ID);
  return (
    <a href="#content" id={ID} lang={lang} className={chrome.skip}>
      {texts[lang] ?? texts.en}
    </a>
  );
}
