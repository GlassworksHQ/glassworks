// @vitest-environment jsdom
import { act } from "react";
import { createRoot, hydrateRoot, type Root } from "react-dom/client";
import { renderToString } from "react-dom/server";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ClientText } from "../i18n/ClientText";
import { LANG_KEY, OTHER_LANGS, linkIn } from "../i18n/langs";
import { SOURCES } from "../lib/routes";
import { SiteFooter } from "./SiteFooter";
import { TopNav } from "./TopNav";

const pathname = vi.hoisted(() => vi.fn(() => "/"));
vi.mock("next/navigation", () => ({ usePathname: pathname, useRouter: () => ({ push: vi.fn() }) }));
vi.mock("../lib/apiDocs", () => ({ apiReferences: () => new Map() }));
vi.mock("../lib/docs", () => ({ lastChanged: () => undefined }));

let host: HTMLDivElement;
let root: Root;

/** [found], or an error that says [what] is missing. */
function must<V>(found: V | null | undefined, what: string): V {
  if (found === null || found === undefined) throw new Error(`Missing: ${what}`);
  return found;
}

// jsdom has no popovers: this set stands in for the browser's open state, and toggle() for its button
const opened = new Set<Element>();
const toggle = (el: HTMLElement) => {
  act(() => {
    if (!opened.delete(el)) opened.add(el);
    el.dispatchEvent(new Event("toggle"));
  });
};
const ownMatches = must(Object.getOwnPropertyDescriptor(Element.prototype, "matches"), "Element.prototype.matches");

beforeEach(() => {
  vi.stubGlobal("IS_REACT_ACT_ENVIRONMENT", true);
  vi.stubGlobal("matchMedia", () => ({ matches: false, addEventListener: vi.fn(), removeEventListener: vi.fn() }));
  const matches = ownMatches.value as (this: Element, selector: string) => boolean;
  Object.defineProperty(Element.prototype, "matches", {
    ...ownMatches,
    value(this: Element, selector: string) {
      return selector === ":popover-open" ? opened.has(this) : matches.call(this, selector);
    },
  });
  HTMLElement.prototype.hidePopover = function () {
    opened.delete(this);
    this.dispatchEvent(new Event("toggle"));
  };
  opened.clear();
  localStorage.clear();
  host = document.body.appendChild(document.createElement("div"));
  root = createRoot(host);
});

afterEach(() => {
  act(() => { root.unmount(); });
  host.remove();
  Object.defineProperty(Element.prototype, "matches", ownMatches);
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

const page = (lang = "en", fresh = false) => (
  <>
    <ClientText lang={lang} ns="nav"><TopNav hasFreshPost={fresh} /></ClientText>
    <SiteFooter layout="quiet" lang={lang} />
  </>
);

function show(path: string, { lang = "en", fresh = false } = {}) {
  pathname.mockReturnValue(path);
  act(() => { root.render(page(lang, fresh)); });
}

const all = (selector: string) => [...host.querySelectorAll<HTMLElement>(selector)];
const hrefs = (selector: string) => all(`${selector} a`).map((a) => a.getAttribute("href"));
const bar = "header > div > nav";
const buttons = () => all("header button[popovertarget]");
const menuOf = (button: HTMLElement) => {
  const id = must(button.getAttribute("popovertarget"), "popovertarget on a menu button");
  return must(document.getElementById(id), `the menu #${id}`);
};
/** The button of the mobile menu is the last one. */
const mobile = () => menuOf(must(buttons().at(-1), "a menu button in the bar"));

describe("the top bar", () => {
  it("leads to every page of the site, with the footer", () => {
    show("/");
    const linked = new Set([...hrefs("header"), ...hrefs("footer")]);
    // and with the footer alone, where the browser has no popovers: a page it lacks would be out of reach there
    const pages = SOURCES.pages().map((r) => r.path).filter((path) => !path.startsWith("/dashboards/"));
    expect(pages.filter((path) => !linked.has(path))).toEqual([]);
    expect(pages.filter((path) => path !== "/" && !hrefs("footer").includes(path))).toEqual([]);
  });

  it("has the buying guide and the gallery in the bar, the mobile menu and the footer, in every language", () => {
    for (const lang of ["en", ...OTHER_LANGS]) {
      show(lang === "en" ? "/shards" : `/${lang}/shards`, { lang });
      const mobileLinks = [...mobile().querySelectorAll("a")].map((a) => a.getAttribute("href"));
      for (const page of ["/buying-guide", "/dashboards"]) {
        const expected = linkIn(lang, page);
        expect(hrefs(bar), `${lang} bar`).toContain(expected);
        expect(mobileLinks, `${lang} menu`).toContain(expected);
        expect(hrefs("footer"), `${lang} footer`).toContain(expected);
      }
    }
  });

  it("lists the features in one order: the menu, the mobile menu and the footer", () => {
    show("/");
    const order = ["/panes", "/shards", "/dashboards", "/vitro"];
    const inOrder = (links: (string | null)[]) => links.filter((href) => href !== null && order.includes(href));
    expect(inOrder([...document.querySelectorAll("#nav-features a")].map((a) => a.getAttribute("href")))).toEqual(order);
    expect(inOrder([...mobile().querySelectorAll("a")].map((a) => a.getAttribute("href")))).toEqual(order);
    expect(inOrder(hrefs("footer"))).toEqual(order);
  });

  it.each([
    ["/buying-guide", "/buying-guide"],
    ["/de/buying-guide", "/de/buying-guide"],
    ["/frames/aqara-s1-plus", "/frames"],
    ["/dashboards/rooms", "/dashboards"],
    ["/de/panes/assist", "/de/panes"],
  ])("marks the page: %s", (path, href) => {
    show(path, { lang: path.startsWith("/de") ? "de" : "en" });
    const current = new Set(all("header [aria-current=page]").map((a) => a.getAttribute("href")));
    expect([...current]).toEqual([href]);
  });

  it("marks the menu a page is in", () => {
    show("/dashboards/rooms");
    const marked = buttons().filter((b) => /active/.test(b.className)).map((b) => b.textContent);
    expect(marked).toEqual(["Features"]);
  });

  it("marks nothing on the home page", () => {
    show("/");
    expect(all("header [aria-current]")).toEqual([]);
  });

  it("goes back to the picked language from a page in English only", () => {
    localStorage.setItem(LANG_KEY, "fr");
    show("/docs");
    expect(hrefs("header")).toContain("/fr/frames");
    expect(hrefs("header")).toContain("/docs");
  });

  it("points to a fresh post in the bar and in the mobile menu, only while there is one", () => {
    show("/", { fresh: true });
    expect(host.querySelector("header [aria-label='New post']")).not.toBeNull();
    expect(mobile().textContent).toContain("BlogNew");
    show("/");
    expect(host.querySelector("header [aria-label='New post']")).toBeNull();
    expect(mobile().textContent).not.toContain("BlogNew");
  });
});

describe("its menus", () => {
  it("open without JavaScript: each button names its popover", () => {
    show("/");
    expect(buttons().length).toBeGreaterThan(0);
    for (const button of buttons()) {
      expect(menuOf(button).getAttribute("popover")).toBe("auto");
      expect(button.getAttribute("aria-controls")).toBe(menuOf(button).id);
      expect(button.getAttribute("aria-expanded")).toBe("false");
      expect(menuOf(button).querySelectorAll("a[href]").length).toBeGreaterThan(0);
    }
  });

  it("leave aria-expanded to the browser until React runs, then follow a menu opened before that", () => {
    const served = renderToString(page());
    expect(served).toMatch(/popovertarget=/i);
    expect(served).not.toContain("aria-expanded");

    const error = vi.spyOn(console, "error");
    act(() => { root.unmount(); });
    host.replaceChildren(...new DOMParser().parseFromString(served, "text/html").body.childNodes);
    const [first, ...others] = buttons();
    toggle(menuOf(first));
    act(() => { root = hydrateRoot(host, page()); });
    expect(first.getAttribute("aria-expanded")).toBe("true");
    for (const button of others) expect(button.getAttribute("aria-expanded")).toBe("false");
    toggle(menuOf(first));
    expect(first.getAttribute("aria-expanded")).toBe("false");
    expect(error).not.toHaveBeenCalled();
  });

  it("say when they're open, and close on a link, on another page and when focus leaves", () => {
    show("/shards");
    for (const button of buttons()) {
      const menu = menuOf(button);
      const state = () => button.getAttribute("aria-expanded");
      toggle(menu);
      expect(state()).toBe("true");
      act(() => {
        const link = must(menu.querySelector("a"), "a link in the menu");
        link.addEventListener("click", (e) => { e.preventDefault(); }, { once: true });
        link.click();
      });
      expect(state()).toBe("false");

      toggle(menu);
      show("/blog");
      expect(state()).toBe("false");
      show("/shards");

      toggle(menu);
      must(menu.querySelector("a"), "a link in the menu").focus();
      act(() => { menu.querySelectorAll("a")[1].focus(); });
      expect(state()).toBe("true");
      act(() => { must(host.querySelector<HTMLElement>("footer a"), "a link in the footer").focus(); });
      expect(state()).toBe("false");
    }
  });
});
