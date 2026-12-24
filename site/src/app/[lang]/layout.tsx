import { SiteShell } from "@/components/SiteShell";
import { OTHER_LANGS } from "@/i18n/langs";

/* Every page here is built ahead of time, so nothing waits on the address. */
export const instant = false;

/* The site's pages in the other languages: /de, /de/frames … English has no prefix (app/(site)). Each page is the
   same component as the English one, given its language. */
export function generateStaticParams() {
  return OTHER_LANGS.map((lang) => ({ lang }));
}

export default async function LangLayout({ children, params }: LayoutProps<"/[lang]">) {
  const { lang } = await params;
  // an address in no language of the site: its page answers 404 (langParams), inside the English bar and footer
  const shown = OTHER_LANGS.includes(lang) ? lang : "en";
  return <SiteShell lang={shown}>{children}</SiteShell>;
}
