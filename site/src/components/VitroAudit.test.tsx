// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { ClientText } from "@/i18n/ClientText";
import { LANGS } from "@/i18n/langs";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { VitroAudit } from "./VitroAudit";

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  vi.stubGlobal("IS_REACT_ACT_ENVIRONMENT", true);
  host = document.body.appendChild(document.createElement("div"));
  root = createRoot(host);
});
afterEach(() => {
  act(() => { root.unmount(); });
  host.remove();
  vi.unstubAllGlobals();
});

const render = (node: ReactNode) => {
  act(() => { root.render(node); });
};
/** What's there, or a failed test that says what isn't. */
function there<T>(found: T | null | undefined, what: string): T {
  if (found === null || found === undefined) throw new Error(`no ${what}`);
  return found;
}
const first = <T extends Element>(selector: string, inside: Element = host) => there(inside.querySelector<T>(selector), selector);
const paste = (text: string) =>
  act(async () => {
    const input = first("textarea");
    // past React's own setter on the element, so it sees a change
    Reflect.set(there(Reflect.getPrototypeOf(input), "prototype"), "value", text, input);
    input.dispatchEvent(new Event("input", { bubbles: true }));
  });
const cards = (n: number, type: string) => Array.from({ length: n }, () => ({ type, entity: "light.alex" }));
const DASHBOARD = JSON.stringify({
  views: [
    { title: "Alex's kitchen", type: "masonry", cards: cards(3, "tile") },
    { title: "Hall", type: "masonry", cards: [...cards(2, "tile"), ...cards(8, "custom:xyz-card")] },
    { title: "Garden", type: "masonry", cards: [...cards(1, "tile"), ...cards(13, "custom:xyz-card")] },
    { title: "Map", type: "masonry", cards: [{ type: "map" }] },
  ],
});

it("starts with what works, then says who draws each view", async () => {
  render(<ClientText lang="en" ns="audit"><VitroAudit /></ClientText>);
  await paste(DASHBOARD);
  const result = first("[role=status]");
  expect(result.firstElementChild?.textContent).toBe("Vitro draws 5 of your 28 cards itself. The others work too.");
  const views = there([...result.querySelectorAll("ul")].find((list) => list.textContent.includes("Alex")), "list of views");
  expect([...views.children].map((li) => li.textContent)).toEqual([
    "Alex's kitchenAll drawn by Vitro",
    "Hall8 cards in browser viewsOn a panel with 2 GB of memory or less, this view opens in Home Assistant’s own page instead.",
    "GardenOpens in Home Assistant’s own page13 cards need a browser view. One view can have 12 at most.",
    "MapOpens in Home Assistant’s own page",
  ]);
  const groups = [...result.querySelectorAll("ol > li")].map((li) => li.textContent);
  expect(groups).toEqual([
    "custom:xyz-card21 cardsVitro doesn’t have this card.",
    "map1 cardVitro doesn’t have this card.One is enough for the whole view to open in Home Assistant’s own page.",
  ]);
  // the long list is there, closed, after the groups
  const long = first<HTMLDetailsElement>("details", result);
  expect(long.open).toBe(false);
  expect(long.querySelectorAll("li")).toHaveLength(22);
  expect(first("ol", result).compareDocumentPosition(long) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
});

it("copies the summary without the dashboard's names, and gives it to select when the browser won't", async () => {
  const writeText = vi.fn<(text: string) => Promise<void>>().mockResolvedValueOnce().mockRejectedValueOnce(new Error("no"));
  vi.stubGlobal("navigator", { ...navigator, clipboard: { writeText } });
  render(<ClientText lang="en" ns="audit"><VitroAudit featured /></ClientText>);
  await paste(DASHBOARD);
  const button = there([...host.querySelectorAll("button")].find((b) => b.textContent === "Copy result"), "Copy result");
  await act(async () => { button.click(); });
  expect(button.textContent).toBe("Copied");
  const text = writeText.mock.calls[0][0];
  expect(text).toContain("- 21 × `custom:xyz-card`: Vitro doesn’t have this card.");
  expect(text).not.toMatch(/alex|kitchen|hall|garden|light\./i);
  await act(async () => { button.click(); });
  expect(first<HTMLTextAreaElement>("textarea[readonly]").value).toBe(text);
});

it("counts by the page's own language's rules, which in Polish aren't English's", async () => {
  render(<ClientText lang="pl" ns="audit"><VitroAudit featured /></ClientText>);
  await paste(JSON.stringify({ views: [{ title: "A", type: "masonry", cards: cards(2, "custom:abc-card") }, { title: "B", type: "masonry", cards: cards(13, "custom:xyz-card") }] }));
  expect([...host.querySelectorAll("ol > li b")].map((b) => b.textContent)).toEqual(["13 kart", "2 karty"]);
});

it.each(LANGS)("has no old words, on either page (%s)", async (lang) => {
  for (const featured of [true, false]) {
    render(<ClientText lang={lang} ns="audit"><VitroAudit featured={featured} /></ClientText>);
    await paste(DASHBOARD);
    expect(host.textContent).toMatch(/Vitro/);
    expect(host.textContent).not.toMatch(/gecko|\btier\b|\bPASS\b|\bFAIL\b|\{\w+\}/i);
  }
});
