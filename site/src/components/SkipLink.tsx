"use client";

import { usePathname } from "next/navigation";
import { splitPath } from "@/i18n/langs";
import chrome from "./chrome.module.css";

/** The first link on every page, in the address's language: the root layout around it can't know which that is. */
export function SkipLink({ texts }: { texts: Record<string, string> }) {
  const [lang] = splitPath(usePathname());
  return (
    <a href="#content" className={chrome.skip}>
      {texts[lang]}
    </a>
  );
}
