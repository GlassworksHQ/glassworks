import type { Metadata } from "next";
import { LANGS } from "@/i18n/langs";
import { textFor } from "@/i18n/text";
import { NotFoundBody, type NotFoundCopy } from "./NotFoundBody";

/* No canonical and no index: Next adds `noindex` to a not-found page, and the title says what happened. */
export const NOT_FOUND_METADATA: Metadata = {
  title: "Page not found",
  description: "There's no page at this address on glassworks.dev.",
};

const COPY: Record<string, NotFoundCopy> = Object.fromEntries(
  LANGS.map((lang) => {
    const t = textFor(lang);
    return [
      lang,
      {
        title: t("notFound.title"),
        lede: t("notFound.lede"),
        home: t("notFound.home"),
        frames: t("nav.frames"),
        panes: t("nav.panes"),
        docs: t("nav.docs"),
      },
    ];
  }),
);

export function NotFoundContent() {
  return <NotFoundBody copy={COPY} />;
}
