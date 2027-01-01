"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { useEffect, useState } from "react";
import { linkIn, splitPath } from "@/i18n/langs";
import s from "../app/not-found.module.css";

export type NotFoundCopy = {
  title: string;
  lede: string;
  home: string;
  frames: string;
  panes: string;
  docs: string;
};

/** Renders English during SSR/hydration (matching `/_not-found`), then switches to the URL's language on mount. */
export function NotFoundBody({ copy }: { copy: Record<string, NotFoundCopy> }) {
  const pathname = usePathname();
  const [lang, setLang] = useState("en");

  useEffect(() => {
    const [detected] = splitPath(pathname);
    setLang(detected);
  }, [pathname]);

  const text = copy[lang] ?? copy.en;
  return (
    <div className={s.page}>
      <header className={s.head}>
        <span className="label">404</span>
        <h1 className={s.h1}>{text.title}</h1>
        <p className={s.lede}>{text.lede}</p>
      </header>
      <ul className={s.links}>
        <li>
          <Link href={linkIn(lang, "/")}>{text.home}</Link>
        </li>
        <li>
          <Link href={linkIn(lang, "/frames")}>{text.frames}</Link>
        </li>
        <li>
          <Link href={linkIn(lang, "/panes")}>{text.panes}</Link>
        </li>
        <li>
          <Link href="/docs">{text.docs}</Link>
        </li>
      </ul>
    </div>
  );
}
