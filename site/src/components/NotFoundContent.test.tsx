// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot, hydrateRoot, type Root } from "react-dom/client";
import { renderToString } from "react-dom/server";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

let mockPathname = "/";
vi.mock("next/navigation", () => ({
  usePathname: () => mockPathname,
  useRouter: () => ({ push: () => {} }),
}));

import SiteNotFound from "../app/(site)/not-found";
import DocsNotFound from "../app/docs/not-found";
import ResearchNotFound from "../app/research/not-found";
import RootNotFound from "../app/not-found";
import { SkipLink } from "./SkipLink";

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  mockPathname = "/";
  vi.stubGlobal("IS_REACT_ACT_ENVIRONMENT", true);
  host = document.body.appendChild(document.createElement("div"));
  root = createRoot(host);
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
});

const render = (node: ReactNode) => act(() => root.render(node));

/** A page's own element, holding what the server sent for it. */
function serve(served: string): HTMLDivElement {
  const page = document.body.appendChild(document.createElement("div"));
  page.replaceChildren(...new DOMParser().parseFromString(served, "text/html").body.childNodes);
  return page;
}

describe("nested 404 pages", () => {
  it.each([
    ["(site)", SiteNotFound],
    ["docs", DocsNotFound],
    ["research", ResearchNotFound],
  ])("%s not-found renders 404 copy without duplicate layout chrome", (_label, Component) => {
    render(<Component />);
    expect(host.querySelectorAll("main")).toHaveLength(0);
    expect(host.querySelectorAll("footer")).toHaveLength(0);
    expect(host.querySelectorAll("nav")).toHaveLength(0);
    expect(host.querySelector("h1")?.textContent).toBe("Page not found");
  });

  it("localizes 404 heading and links for non-English URLs", () => {
    mockPathname = "/de/does-not-exist-404";
    render(<SiteNotFound />);
    expect(host.querySelector("h1")?.textContent).toBe("Seite nicht gefunden");
    const hrefs = [...host.querySelectorAll("a")].map((a) => a.getAttribute("href"));
    expect(hrefs).toEqual(["/de", "/de/frames", "/de/panes", "/docs"]);
  });

  it("puts the bar and the footer of the root 404 in the address's language too, without a hydration error", () => {
    window.matchMedia = ((media: string) => ({ matches: false, media, addEventListener() {}, removeEventListener() {} })) as never;
    mockPathname = "/_not-found";
    const hydrateHost = serve(renderToString(<RootNotFound />));
    expect(hydrateHost.querySelector("footer")?.textContent).toContain("Buying guide");

    mockPathname = "/de/does-not-exist-404";
    const errors: unknown[] = [];
    let hRoot!: Root;
    act(() => {
      hRoot = hydrateRoot(hydrateHost, <RootNotFound />, { onRecoverableError: (err) => errors.push(err) });
    });
    expect(errors).toEqual([]);
    const footer = hydrateHost.querySelector("footer");
    expect(footer?.textContent).toContain("Kaufberatung");
    expect(footer?.textContent).toContain("Datenschutz");
    expect(footer?.textContent).not.toContain("Buying guide");
    expect([...hydrateHost.querySelectorAll("footer a")].map((a) => a.getAttribute("href"))).toContain("/de/buying-guide");
    expect(hydrateHost.querySelector("header")?.textContent).toContain("Geräte");
    expect(hydrateHost.querySelectorAll("footer")).toHaveLength(1);
    expect(hydrateHost.querySelectorAll("#not-found > header")).toHaveLength(1);
    act(() => { hRoot.unmount(); });
    hydrateHost.remove();
  });

  it("builds SkipLink in the page's own language on a translated page", () => {
    mockPathname = "/de/frames";
    expect(renderToString(<SkipLink texts={{ en: "Skip to content", de: "Zum Inhalt springen" }} />)).toContain("Zum Inhalt springen");
  });

  it("hydrates SkipLink on a non-English 404 without a mismatch error", () => {
    const texts = { en: "Skip to content", de: "Zum Inhalt springen" };
    // Server prerenders /_not-found with pathname "/_not-found"
    mockPathname = "/_not-found";
    const ssr = renderToString(<SkipLink texts={texts} />);
    expect(ssr).toContain("Skip to content");

    // Client hydrates on /de/does-not-exist-404
    const hydrateHost = serve(ssr);
    const errors: unknown[] = [];
    mockPathname = "/de/does-not-exist-404";
    let hRoot!: Root;
    act(() => {
      hRoot = hydrateRoot(hydrateHost, <SkipLink texts={texts} />, {
        onRecoverableError: (err) => errors.push(err),
      });
    });
    expect(errors).toEqual([]);
    expect(hydrateHost.textContent).toBe("Zum Inhalt springen");
    act(() => { hRoot.unmount(); });
    hydrateHost.remove();
  });
});
