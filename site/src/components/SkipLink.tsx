"use client";

import { useEffect, useState } from "react";
import { usePathname } from "next/navigation";
import { splitPath } from "@/i18n/langs";
import chrome from "./chrome.module.css";

/** The first link on every page, in the address's language: updated after mount so `/_not-found` served for `/de/...` hydrates without mismatch. */
export function SkipLink({ texts }: { texts: Record<string, string> }) {
  const pathname = usePathname();
  const [lang, setLang] = useState("en");

  useEffect(() => {
    const [detected] = splitPath(pathname);
    setLang(detected);
  }, [pathname]);

  return (
    <a href="#content" className={chrome.skip}>
      {texts[lang] ?? texts.en}
    </a>
  );
}
