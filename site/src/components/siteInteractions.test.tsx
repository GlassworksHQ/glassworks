// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ClientText } from "../i18n/ClientText";
import { LibraryBrowser } from "../app/(site)/developers/LibraryBrowser";
import { EntityMatcher } from "../app/(site)/dashboards/[slug]/EntityMatcher";
import { ComparisonFilm } from "./vitro/ComparisonFilm";
import { VitroDemo } from "./home/VitroDemo";
import { DocsLandingTabs } from "./docs/DocsLandingTabs";
import { DocsTree } from "./docs/DocsTree";
import { RecipeList } from "./Recipes";
import type { NavTrack } from "../lib/docs/nav";
import { RECIPES } from "../lib/recipes";

const pathname = vi.hoisted(() => vi.fn(() => "/docs"));
vi.mock("next/navigation", () => ({ usePathname: pathname }));
vi.mock("./Manage", () => ({ manage: { card: "card" } }));

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  vi.stubGlobal("IS_REACT_ACT_ENVIRONMENT", true);
  pathname.mockReturnValue("/docs");
  host = document.body.appendChild(document.createElement("div"));
  root = createRoot(host);
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

const render = (node: ReactNode) => act(() => root.render(node));
const element = <T extends HTMLElement = HTMLElement>(selector: string) => {
  const found = host.querySelector<T>(selector);
  expect(found, selector).not.toBeNull();
  return found!;
};
const button = (label: string) => {
  const found = [...host.querySelectorAll("button")].find((node) =>
    node.getAttribute("aria-label") === label || node.textContent?.trim() === label,
  );
  expect(found, label).toBeDefined();
  return found!;
};
const click = (node: HTMLElement) => act(() => node.click());

describe("Developer libraries", () => {
  it("shows the example only with its library and filters install commands by language", () => {
    render(<LibraryBrowser packages={[
      { name: "esphome-api", description: "ESPHome", platform: "Kotlin", href: "/docs/libraries/esphome-api" },
      { name: "serial", description: "Connect", platform: "TypeScript", href: "/serial", install: "npm install serial" },
    ]} />);
    click(button("Kotlin"));
    expect(element("li a[href$='#use']").textContent).toContain("Example");
    expect(host.querySelector("details")).toBeNull();
    click(button("TypeScript"));
    expect(element("details code").textContent).toBe("npm install serial");
    expect(host.querySelector("li a[href$='#use']")).toBeNull();
    click(button("All"));
    expect(host.querySelectorAll("li")).toHaveLength(2);
  });
});

describe("Vitro comparison", () => {
  it("seeks the recording by chapter and tracks native player scrubbing", () => {
    render(<ClientText lang="en" ns="film"><ComparisonFilm /></ClientText>);
    const video = element<HTMLVideoElement>("video");
    const play = vi.spyOn(video, "play").mockResolvedValue();
    click(button("0:25 Taps"));
    expect(video.currentTime).toBe(25);
    expect(play).toHaveBeenCalledOnce();

    video.currentTime = 13;
    act(() => { video.dispatchEvent(new Event("timeupdate")); });
    expect(button("0:12 Cold start").getAttribute("aria-current")).toBe("true");
    click(button("0:00 Scrolling"));
    expect(video.currentTime).toBe(0);
  });

  it("starts and replays without IntersectionObserver", () => {
    vi.useFakeTimers();
    vi.stubGlobal("IntersectionObserver", undefined);
    render(<ClientText lang="en" ns="home.demo"><VitroDemo benchmark={{ web: "5 s", vitro: "1 s", webMs: 5000, vitroMs: 1000 }} /></ClientText>);
    const advance = () => { act(() => { vi.advanceTimersToNextFrame(); }); };
    advance();
    const first = element('[aria-label*="at 1× speed"]');
    expect(first.hasAttribute("data-playing")).toBe(true);

    click(button("10×"));
    advance();
    const fast = element('[aria-label*="at 10× speed"]');
    expect(fast.hasAttribute("data-playing")).toBe(true);
    click(button("↻ Replay"));
    advance();
    expect(fast.isConnected).toBe(false);
    expect(element('[aria-label*="at 10× speed"]').hasAttribute("data-playing")).toBe(true);
  });
});

describe("documentation navigation", () => {
  it("selects the research track for device notes and resets a manual choice on navigation", () => {
    const tracks: NavTrack[] = [
      { id: "user", label: "User Guide", shortLabel: "Users", groups: [] },
      { id: "developers", label: "Developers", shortLabel: "Developers", groups: [
        { label: "Architecture", items: [{ label: "Libraries", href: "/docs/libraries", children: [
          { label: "Internal API", href: "/docs/libraries/fixture/api", plain: true, deep: true },
        ] }] },
      ] },
      { id: "notes", label: "Hardware Research", shortLabel: "Research", groups: [
        { label: "By device", items: [{ label: "Fixture", href: "/docs/frames/fixture/research", also: "/docs/frames/fixture/notes/" }] },
      ] },
    ];
    pathname.mockReturnValue("/docs/frames/fixture/notes/display");
    render(<DocsTree tracks={tracks} />);
    expect(button("Research").getAttribute("aria-selected")).toBe("true");
    expect(element('a[href="/docs/frames/fixture/research"]').getAttribute("aria-current")).toBe("true");
    click(button("Users"));
    expect(button("Users").getAttribute("aria-selected")).toBe("true");

    pathname.mockReturnValue("/docs/libraries/fixture/api");
    render(<DocsTree tracks={tracks} />);
    expect(button("Developers").getAttribute("aria-selected")).toBe("true");
    expect(element('a[aria-current="page"]').textContent).toBe("Internal API");
  });

  it("defaults to user guides, then reveals every section when All docs is selected", () => {
    render(<DocsLandingTabs user={<span id="guide" />} developers={<span id="dev" />} research={<span id="notes" />} />);
    expect(button("User Guide").getAttribute("aria-selected")).toBe("true");
    expect(element("#dev").closest("[hidden]")).not.toBeNull();
    click(button("Developers"));
    expect(element("#guide").closest("[hidden]")).not.toBeNull();
    expect(element("#dev").closest("[hidden]")).toBeNull();
    click(button("All docs"));
    expect(host.querySelector("[hidden]")).toBeNull();
  });
});

it("leaves ambiguous dashboard matches for review and clears old choices when the list changes", () => {
  const fetch = vi.fn();
  vi.stubGlobal("fetch", fetch);
  render(<EntityMatcher slug="rooms" yaml={"entity: light.kitchen\nentity: sensor.time"} />);
  const input = element<HTMLTextAreaElement>("textarea");
  const paste = (text: string) => act(() => {
    Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value")!.set!.call(input, text);
    input.dispatchEvent(new Event("input", { bubbles: true }));
  });
  paste('light.kitchen_left Küche "Links"\nlight.kitchen_right\nsensor.time');
  const choice = element<HTMLSelectElement>("select");
  expect(choice.value).toBe("");
  expect(host.textContent).toContain("Several matches");
  expect(host.textContent).toContain("1 of 2");
  act(() => {
    choice.value = "light.kitchen_left";
    choice.dispatchEvent(new Event("change", { bubbles: true }));
  });
  expect(host.textContent).toContain("0 of 2");
  paste("sensor.time");
  expect(choice.disabled).toBe(true);
  expect(choice.value).toBe("");
  expect(host.textContent).toContain("1 of 2");
  expect(fetch).not.toHaveBeenCalled();
});

describe("dashboard prompt controls", () => {
  it.each([true, false])("handles clipboard success=%s and restores the copy button", async (succeeds) => {
    vi.useFakeTimers();
    const writeText = vi.fn(async () => {
      if (!succeeds) throw new Error("Clipboard permission denied");
    });
    vi.stubGlobal("navigator", Object.assign(Object.create(window.navigator), { clipboard: { writeText } }));
    const recipe = RECIPES[0];
    render(<RecipeList recipes={[recipe]} compact />);
    await act(async () => button("Copy prompt").click());

    expect(writeText).toHaveBeenCalledExactlyOnceWith(recipe.prompt);
    expect(button(succeeds ? "Copied prompt ✓" : "Expand & copy manually")).toBeDefined();
    expect(element("details pre").textContent).toBe(recipe.prompt);
    act(() => vi.runOnlyPendingTimers());
    expect(button("Copy prompt")).toBeDefined();
  });
});
