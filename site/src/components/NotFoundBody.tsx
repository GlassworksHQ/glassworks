"use client";

import Link from "next/link";
import { linkIn } from "@/i18n/langs";
import { useAddressLang } from "@/i18n/useAddressLang";
import s from "../app/not-found.module.css";

export type NotFoundCopy = {
  title: string;
  lede: string;
  home: string;
  frames: string;
  panes: string;
  docs: string;
};

const ID = "not-found-body";

/** The copy by language. English is always there, for a language that isn't. */
export type NotFoundCopies = { en: NotFoundCopy } & Partial<Record<string, NotFoundCopy>>;

/** What the 404 says, in the address's language. */
export function NotFoundBody({ copy }: { copy: NotFoundCopies }) {
  const lang = useAddressLang(ID);
  const text = copy[lang] ?? copy.en;
  return (
    <div id={ID} className={s.page} lang={lang}>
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
