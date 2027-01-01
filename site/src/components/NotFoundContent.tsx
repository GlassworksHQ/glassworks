import type { Metadata } from "next";
import { LANGS } from "@/i18n/langs";
import { textFor } from "@/i18n/text";
import { NotFoundBody, type NotFoundCopies, type NotFoundCopy } from "./NotFoundBody";

/* No canonical and no index: Next adds `noindex` to a not-found page, and the title says what happened. */
export const NOT_FOUND_METADATA: Metadata = {
  title: "Page not found",
  description: "There's no page at this address on glassworks.dev.",
};

function copyIn(lang: string): NotFoundCopy {
  const t = textFor(lang);
  return {
    title: t("notFound.title"),
    lede: t("notFound.lede"),
    home: t("notFound.home"),
    frames: t("nav.frames"),
    panes: t("nav.panes"),
    docs: t("nav.docs"),
  };
}

const COPY: NotFoundCopies = { ...Object.fromEntries(LANGS.map((lang) => [lang, copyIn(lang)])), en: copyIn("en") };

export function NotFoundContent() {
  return <NotFoundBody copy={COPY} />;
}
