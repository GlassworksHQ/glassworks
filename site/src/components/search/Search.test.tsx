// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot, hydrateRoot, type Root } from "react-dom/client";
import { renderToString } from "react-dom/server";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

vi.mock("next/navigation", () => ({
  useRouter: () => ({ push: vi.fn() }),
}));

import { SearchButton } from "./SearchButton";
import { SearchDialog, orderSearchGroups, type Data } from "./SearchDialog";

let host: HTMLDivElement;
let root: Root;
const origPlatform = Object.getOwnPropertyDescriptor(navigator, "platform");
const origUa = Object.getOwnPropertyDescriptor(navigator, "userAgent");

function setPlatform(platform: string, ua: string) {
  Object.defineProperty(navigator, "platform", { configurable: true, value: platform });
  Object.defineProperty(navigator, "userAgent", { configurable: true, value: ua });
}

beforeEach(() => {
  vi.stubGlobal("IS_REACT_ACT_ENVIRONMENT", true);
  host = document.body.appendChild(document.createElement("div"));
  root = createRoot(host);
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  if (origPlatform) Object.defineProperty(navigator, "platform", origPlatform);
  if (origUa) Object.defineProperty(navigator, "userAgent", origUa);
  vi.unstubAllGlobals();
});

const render = (node: ReactNode) => act(() => root.render(node));

describe("docs search", () => {
  it("hydrates SearchButton without mismatch on Windows/Linux and switches shortcut to Ctrl K", () => {
    setPlatform("Win32", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)");
    const ssr = renderToString(<SearchButton />);
    expect(ssr).toContain("⌘K");

    const hydrateHost = document.body.appendChild(document.createElement("div"));
    hydrateHost.innerHTML = ssr;
    const errors: unknown[] = [];
    let hRoot!: Root;
    act(() => {
      hRoot = hydrateRoot(hydrateHost, <SearchButton />, {
        onRecoverableError: (err) => errors.push(err),
      });
    });
    expect(errors).toEqual([]);
    expect(hydrateHost.querySelector("kbd")?.textContent).toBe("Ctrl K");
    act(() => hRoot.unmount());
    hydrateHost.remove();
  });

  it("keeps ⌘K on macOS", () => {
    setPlatform("MacIntel", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7)");
    render(<SearchButton />);
    expect(host.querySelector("kbd")?.textContent).toBe("⌘K");
  });

  it("orders User Guide hits before Hardware Research and caps total hits", () => {
    const items: Data[] = [
      ...Array.from({ length: 8 }, (_, i) => ({
        url: `/docs/research/note-${i}.html`,
        excerpt: "research match",
        meta: { title: `Research ${i}`, section: "Hardware Research" },
        sub_results: [],
      })),
      {
        url: "/docs/getting-started.html",
        excerpt: "guide match",
        meta: { title: "Getting Started", section: "User Guide" },
        sub_results: [],
      },
      {
        url: "/docs/manage.html",
        excerpt: "manage match",
        meta: { title: "Manage", section: "User Guide" },
        sub_results: [],
      },
    ];
    const groups = orderSearchGroups(items, 10);
    expect(groups.map((g) => g.section)).toEqual(["User Guide", "Hardware Research"]);
    expect(groups[0]!.hits.map((h) => h.title)).toEqual(["Getting Started", "Manage"]);
    expect(groups.reduce((n, g) => n + g.hits.length, 0)).toBe(10);
  });

  it("shows every hit it read, so a strong match in Hardware Research isn't dropped behind many guide pages", () => {
    const hit = (title: string, section: string): Data => ({ url: `/docs/${title}.html`, excerpt: "", meta: { title, section }, sub_results: [] });
    const items = [hit("zigbee2mqtt", "Hardware Research"), ...Array.from({ length: 15 }, (_, i) => hit(`guide-${i}`, "User Guide"))];
    const groups = orderSearchGroups(items);
    expect(groups.map((g) => g.section)).toEqual(["User Guide", "Hardware Research"]);
    expect(groups[1]!.hits.map((h) => h.title)).toEqual(["zigbee2mqtt"]);
  });

  it("shows a quiet Searching… state while waiting for results", () => {
    HTMLDialogElement.prototype.showModal = function () { this.setAttribute("open", ""); };
    HTMLDialogElement.prototype.close = function () { this.removeAttribute("open"); };
    render(<SearchDialog />);
    act(() => { window.dispatchEvent(new Event("gw:search")); });
    const input = host.querySelector('input[type="search"]') as HTMLInputElement;
    expect(input).toBeTruthy();
    const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")!.set!;
    act(() => {
      setter.call(input, "Vitro");
      input.dispatchEvent(new Event("input", { bubbles: true }));
    });
    expect(host.textContent).toContain("Searching…");
  });
});
