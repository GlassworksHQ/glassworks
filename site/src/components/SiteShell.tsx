import type { ReactNode } from "react";
import { SiteFooter } from "@/components/SiteFooter";
import { TopNav } from "@/components/TopNav";
import { ClientText } from "@/i18n/ClientText";
import { PageLang } from "@/i18n/client";
import { getPosts } from "@/lib/docs";
import s from "./SiteShell.module.css";

/** The site's pages in [lang]: the bar, the page and the footer. */
export async function SiteShell({ lang, children }: { lang: string; children: ReactNode }) {
  const fresh = (await getPosts()).some((p) => p.fresh);
  return (
    <div className={s.shell} lang={lang}>
      <PageLang lang={lang} />
      <ClientText lang={lang} ns="nav">
        <TopNav hasFreshPost={fresh} />
      </ClientText>
      <main id="content" className={s.main}>
        {children}
      </main>
      <SiteFooter layout="quiet" lang={lang} />
    </div>
  );
}
