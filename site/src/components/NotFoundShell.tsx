"use client";

import type { ReactNode } from "react";
import { useAddressLang } from "@/i18n/useAddressLang";
import s from "./SiteShell.module.css";

const ID = "not-found";

/** The bar and the footer around the root 404, in the address's language like the other pages (SiteShell). */
export function NotFoundShell({ bars, footers, children }: { bars: Record<string, ReactNode>; footers: Record<string, ReactNode>; children: ReactNode }) {
  const lang = useAddressLang(ID);
  return (
    <div id={ID} className={s.shell} lang={lang}>
      {bars[lang] ?? bars.en}
      <main id="content" className={s.main}>
        {children}
      </main>
      {footers[lang] ?? footers.en}
    </div>
  );
}
