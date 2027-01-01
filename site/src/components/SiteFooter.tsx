import Link from "next/link";
import { KILN, links } from "@/lib/links";
import { linkIn } from "@/i18n/langs";
import { textFor } from "@/i18n/text";
import chrome from "./chrome.module.css";
import { ThemeToggle } from "./shell/ThemeToggle";
import { themeLabels } from "./shell/themeLabels";
import f from "./SiteFooter.module.css";

export function SiteFooter({ layout = "sidebar", lang = "en" }: { layout?: "sidebar" | "quiet"; lang?: string }) {
  const t = textFor(lang);
  if (layout === "sidebar") {
    return (
      <footer className={chrome.foot}>
        <span>{t("foot.notice")}</span>
        <span className={chrome.footLinks}>
          <a href={links.discord}>Discord</a>
          <a href="/blog/feed.xml">{t("foot.feed")}</a>
          <a href={links.contact}>{t("foot.contact")}</a>
        </span>
      </footer>
    );
  }

  return (
    <footer className={f.footer}>
      <div className={f.inner}>
        <p className={f.notice}>
          {t("foot.notice")}
        </p>
        <nav className={f.links} aria-label={t("foot.label")}>
          <Link href={linkIn(lang, "/frames")}>{t("nav.frames")}</Link>
          <Link href={linkIn(lang, "/buying-guide")}>{t("nav.guide")}</Link>
          <Link href={linkIn(lang, "/panes")}>{t("nav.panes")}</Link>
          <Link href={linkIn(lang, "/shards")}>{t("nav.shards")}</Link>
          <Link href={linkIn(lang, "/dashboards")}>{t("gallery.title")}</Link>
          <Link href={linkIn(lang, "/vitro")}>{t("nav.vitro")}</Link>
          <Link href="/blueprints">{t("foot.blueprints")}</Link>
          <Link href="/developers">{t("nav.developers")}</Link>
          <Link href="/docs">{t("nav.docs")}</Link>
          <Link href="/research">{t("foot.research")}</Link>
          <Link href="/blog">{t("nav.blog")}</Link>
          <Link href="/brand">{t("foot.brand")}</Link>
          <Link href="/trademarks">{t("foot.trademarks")}</Link>
          <Link href="/privacy">{t("foot.privacy")}</Link>
          <a href={KILN}>Kiln ↗</a>
          <a href={links.discord}>Discord ↗</a>
          <a href="/blog/feed.xml">{t("foot.feed")}</a>
          <a href={links.contact}>{t("foot.contact")}</a>
          <ThemeToggle labels={themeLabels(t)} />
        </nav>
      </div>
    </footer>
  );
}
