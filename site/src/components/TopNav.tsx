"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { useEffect, type FocusEvent, type ReactNode } from "react";
import { Mark } from "./Mark";
import { DiscordGlyph, GitHubGlyph, KilnGlyph } from "./Glyphs";
import { LanguagePicker, usePickedLang } from "./LanguagePicker";
import { closePopover, usePopover } from "./usePopover";
import { useLang, useT } from "@/i18n/client";
import { isTranslated, linkIn, splitPath } from "@/i18n/langs";
import { KILN, links } from "@/lib/links";
import s from "./TopNav.module.css";

/** The bar's two menus: a page's name and a line on what it is, as the names alone mean little on a first visit. */
const MENUS = [
  { id: "nav-devices", label: "nav.frames", items: [
    { href: "/frames", label: "nav.frames.all", sub: "nav.frames.sub" },
    { href: "/buying-guide", label: "nav.guide", sub: "nav.guide.sub" },
  ] },
  { id: "nav-features", label: "nav.panes", items: [
    { href: "/panes", label: "nav.panes.all", sub: "nav.panes.sub" },
    { href: "/dashboards", label: "gallery.title", sub: "nav.gallery.sub" },
    { href: "/vitro", label: "nav.vitro", sub: "nav.vitro.sub" },
    { href: "/shards", label: "nav.shards", sub: "nav.shards.sub" },
  ] },
] as const;

const MENU = "topnav-menu";

/** Closes the popover when Tab leaves it. Its button isn't outside: Shift+Tab goes back there. */
function closeOnLeave(e: FocusEvent<HTMLElement>) {
  const to = e.relatedTarget;
  if (to && !e.currentTarget.contains(to) && to.getAttribute("aria-controls") !== e.currentTarget.id) closePopover(e.currentTarget.id);
}

/** One menu of the bar: its button, and the popover under it. */
function Menu({ id, label, active, path, children }: { id: string; label: string; active: boolean; path: string; children: ReactNode }) {
  const open = usePopover(id, path);
  return (
    <div>
      <button type="button" className={`${s.link} ${active ? s.active : ""}`} popoverTarget={id} aria-expanded={open} aria-controls={id} style={{ anchorName: `--${id}` }}>
        {label}
        <svg viewBox="0 0 12 12" aria-hidden="true" fill="none" stroke="currentColor" strokeWidth="1.4" strokeLinecap="round" strokeLinejoin="round">
          <path d="m3 4.5 3 3 3-3" />
        </svg>
      </button>
      <div id={id} popover="auto" className={s.menu} style={{ positionAnchor: `--${id}` }} onBlur={closeOnLeave}>
        {children}
      </div>
    </div>
  );
}

export function TopNav({ hasFreshPost = false }: { hasFreshPost?: boolean }) {
  const t = useT();
  const lang = useLang();
  const picked = usePickedLang();
  const [, path] = splitPath(usePathname());
  // a page in English only still leads back to the language picked before
  const at = (href: string) => linkIn(isTranslated(path) ? lang : picked, href);
  const open = usePopover(MENU, path);
  const close = () => { closePopover(MENU); };

  useEffect(() => {
    const wide = window.matchMedia("(min-width: 960px)");
    const onChange = () => { if (wide.matches) closePopover(MENU); };
    wide.addEventListener("change", onChange);
    return () => { wide.removeEventListener("change", onChange); };
  }, []);

  const isActive = (href: string) => path === href || path.startsWith(`${href}/`);
  const current = (href: string) => (isActive(href) ? "page" as const : undefined);

  return (
    <header className={`${s.bar} ${path === "/" ? s.home : isActive("/frames") || ["/vitro", "/developers", "/panes"].includes(path) ? s.ink : ""}`}>
      <div className={s.inner}>
        <Link href={at("/")} className={s.brand} aria-label={t("nav.home")}>
          <Mark cut="small" className={s.mark} />
          <span className={s.word}>Glassworks</span>
        </Link>

        <nav className={s.nav} aria-label={t("nav.primary")}>
          {MENUS.map(({ id, label, items }) => (
            <Menu key={id} id={id} label={t(label)} active={items.some(({ href }) => isActive(href))} path={path}>
              {items.map((item) => (
                <Link key={item.href} href={at(item.href)} className={s.item} aria-current={current(item.href)} onClick={() => { closePopover(id); }}>
                  <b>{t(item.label)}</b>
                  <span>{t(item.sub)}</span>
                </Link>
              ))}
            </Menu>
          ))}
          <Link href="/docs" className={s.link} aria-current={current("/docs")}>{t("nav.docs")}</Link>
          <Link href="/blog" className={s.link} aria-current={current("/blog")}>
            {t("nav.blog")}
            {hasFreshPost && <span className={s.freshDot} role="img" aria-label={t("nav.newPost")} />}
          </Link>
        </nav>

        <div className={s.actions}>
          <LanguagePicker />
          <a href={links.discord} className={s.iconLink} aria-label={t("nav.discord")} title="Discord">
            <DiscordGlyph />
          </a>
          <a href={links.org} className={s.iconLink} aria-label={t("nav.github")} title="GitHub">
            <GitHubGlyph />
          </a>
          <a href={KILN} className={s.kilnPill}>
            <KilnGlyph />
            <span>{t("nav.install.short")}</span>
            <span className={s.arrow} aria-hidden="true">
              ↗
            </span>
          </a>
          <button
            type="button"
            className={s.menuBtn}
            popoverTarget={MENU}
            aria-label={open ? t("nav.close") : t("nav.open")}
            aria-expanded={open}
            aria-controls={MENU}
          >
            <svg viewBox="0 0 24 24" aria-hidden="true" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round">
              {open ? <path d="M6 6l12 12M18 6 6 18" /> : <path d="M4 8h16M4 16h16" />}
            </svg>
            {hasFreshPost && !open && <span className={s.freshDot} aria-hidden="true" />}
          </button>
        </div>

        <div
          id={MENU}
          popover="auto"
          className={s.drawer}
          onBlur={closeOnLeave}
        >
          <nav className={s.drawerNav} aria-label={t("nav.mobile")}>
            {MENUS.map(({ id, label, items }) => (
              <div key={id} role="group" aria-labelledby={`${id}-title`} className={s.drawerGroup}>
                <p id={`${id}-title`}>{t(label)}</p>
                {items.map((item) => (
                  <Link key={item.href} href={at(item.href)} className={s.drawerLink} aria-current={current(item.href)} onClick={close}>
                    {t(item.label)}
                  </Link>
                ))}
              </div>
            ))}
            <div className={s.drawerMore}>
              <Link href="/docs" className={s.drawerLink} aria-current={current("/docs")} onClick={close}>{t("nav.docs")}</Link>
              <Link href="/blog" className={s.drawerLink} aria-current={current("/blog")} onClick={close}>
                {t("nav.blog")}
                {hasFreshPost && <span className={s.freshPill}>{t("nav.new")}</span>}
              </Link>
              <a href={links.discord} className={s.drawerLink} onClick={close}>
                <span><DiscordGlyph /> Discord</span>
              </a>
              <a href={links.org} className={s.drawerLink} onClick={close}>
                <span><GitHubGlyph /> GitHub</span>
              </a>
            </div>
            <a href={KILN} className={s.drawerKiln} onClick={close}>
              <KilnGlyph />
              <span>{t("nav.install")} ↗</span>
            </a>
          </nav>
        </div>
      </div>
    </header>
  );
}
