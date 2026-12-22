"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import { Mark } from "./Mark";
import { DiscordGlyph, GitHubGlyph, KilnGlyph } from "./Glyphs";
import { LanguagePicker, usePickedLang } from "./LanguagePicker";
import { ThemeToggle } from "./shell/ThemeToggle";
import { useLang, useT } from "@/i18n/client";
import { isTranslated, linkIn, splitPath } from "@/i18n/langs";
import { KILN, links } from "@/lib/links";
import s from "./TopNav.module.css";

const NAV = [
  ["overview", "/"],
  ["frames", "/frames"],
  ["panes", "/panes"],
  ["shards", "/shards"],
  ["vitro", "/vitro"],
  ["docs", "/docs"],
  ["developers", "/developers"],
  ["blog", "/blog"],
] as const;

export function TopNav({ hasFreshPost = false }: { hasFreshPost?: boolean }) {
  const t = useT();
  const lang = useLang();
  const picked = usePickedLang();
  const [, path] = splitPath(usePathname());
  // a page in English only still leads back to the language picked before
  const at = (href: string) => linkIn(isTranslated(path) ? lang : picked, href);
  const items = NAV.map(([key, href]) => ({ href, label: t(`nav.${key}`) }));
  const [open, setOpen] = useState(false);
  const [shownOn, setShownOn] = useState(path);
  const menuBtnRef = useRef<HTMLButtonElement>(null);
  const drawerRef = useRef<HTMLDivElement>(null);

  if (shownOn !== path) {
    setShownOn(path);
    setOpen(false);
  }

  useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        const focusInDrawer = drawerRef.current?.contains(document.activeElement);
        setOpen(false);
        if (focusInDrawer) {
          menuBtnRef.current?.focus();
        }
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [open]);

  useEffect(() => {
    const mq = window.matchMedia("(min-width: 1241px)");
    const close = () => {
      if (mq.matches) setOpen(false);
    };
    mq.addEventListener("change", close);
    return () => mq.removeEventListener("change", close);
  }, []);

  const isActive = (href: string) => (href === "/" ? path === "/" : path === href || path.startsWith(`${href}/`));

  return (
    <header className={`${s.bar} ${path === "/" ? s.home : isActive("/frames") || ["/vitro", "/developers", "/panes"].includes(path) ? s.ink : ""}`}>
      <div className={s.inner}>
        <Link href={at("/")} className={s.brand} aria-label={t("nav.home")}>
          <Mark cut="small" className={s.mark} />
          <span className={s.word}>Glassworks</span>
        </Link>

        <nav className={s.nav} aria-label={t("nav.primary")}>
          {items.map((item) => {
            const active = isActive(item.href);
            return (
              <Link
                key={item.href}
                href={at(item.href)}
                className={`${s.link} ${active ? s.active : ""}`}
                aria-current={active ? "page" : undefined}
              >
                {item.label}
                {item.href === "/blog" && hasFreshPost && <span className={s.freshDot} aria-label={t("nav.newPost")} />}
              </Link>
            );
          })}
        </nav>

        <div className={s.actions}>
          <LanguagePicker />
          <ThemeToggle />
          <a href={links.discord} className={s.iconLink} aria-label={t("nav.discord")} title="Discord">
            <DiscordGlyph />
          </a>
          <a href={links.org} className={s.iconLink} aria-label={t("nav.github")} title="GitHub">
            <GitHubGlyph />
          </a>
          <a href={KILN} className={s.kilnPill}>
            <KilnGlyph />
            <span>{t("nav.install")}</span>
            <span className={s.arrow} aria-hidden="true">
              ↗
            </span>
          </a>
        </div>

        <div className={s.mobileActions}>
          <LanguagePicker />
          <ThemeToggle />
          <button
            ref={menuBtnRef}
            type="button"
            className={s.menuBtn}
            aria-label={open ? t("nav.close") : t("nav.open")}
            aria-expanded={open}
            aria-controls="topnav-drawer"
            onClick={() => setOpen((v) => !v)}
          >
            <svg viewBox="0 0 24 24" aria-hidden="true" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round">
              {open ? <path d="M6 6l12 12M18 6 6 18" /> : <path d="M4 8h16M4 16h16" />}
            </svg>
          </button>
        </div>
      </div>

      <div ref={drawerRef} id="topnav-drawer" className={`${s.drawer} ${open ? s.drawerOpen : ""}`} hidden={!open}>
        <nav className={s.drawerNav} aria-label={t("nav.mobile")}>
          {items.map((item) => {
            const active = isActive(item.href);
            return (
              <Link
                key={item.href}
                href={at(item.href)}
                className={`${s.drawerLink} ${active ? s.drawerActive : ""}`}
                aria-current={active ? "page" : undefined}
                onClick={() => setOpen(false)}
              >
                <span>{item.label}</span>
                {item.href === "/blog" && hasFreshPost && <span className={s.freshPill}>{t("nav.new")}</span>}
              </Link>
            );
          })}
          <div className={s.drawerDivider} />
          <a href={links.discord} className={s.drawerLink} onClick={() => setOpen(false)}>
            <span className={s.drawerGitHub}>
              <DiscordGlyph />
              Discord
            </span>
            <span className={s.drawerMeta}>{t("nav.community")} ↗</span>
          </a>
          <a href={links.org} className={s.drawerLink} onClick={() => setOpen(false)}>
            <span className={s.drawerGitHub}>
              <GitHubGlyph />
              GitHub
            </span>
            <span className={s.drawerMeta}>GlassworksHQ ↗</span>
          </a>
          <a href={KILN} className={s.drawerKiln} onClick={() => setOpen(false)}>
            <KilnGlyph />
            <span>{t("nav.install")} ↗</span>
          </a>
        </nav>
      </div>
    </header>
  );
}
