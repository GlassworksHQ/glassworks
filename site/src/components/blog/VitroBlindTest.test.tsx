// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { ClientText } from "@/i18n/ClientText";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { buildShareText, ENABLED_BONUS_ROUNDS, VITRO_BLIND_ROUNDS, VitroBlindTest } from "./VitroBlindTest";

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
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
const click = (node: HTMLElement) => act(() => node.click());
const buttonByText = (needle: string) => {
  const found = [...host.querySelectorAll("button")].find(
    (b) => b.textContent?.includes(needle) || b.getAttribute("aria-label")?.includes(needle),
  );
  expect(found, needle).toBeDefined();
  return found!;
};

describe("VitroBlindTest", () => {
  it("plays through all 5 still rounds + scrolling and app-restart bonus rounds, toggles 10x pixel diff, and reports final score", () => {
    render(<ClientText lang="en" ns="blind"><VitroBlindTest /></ClientText>);
    expect(host.textContent).toContain("Browser or Vitro?");
    expect(host.textContent).toContain("Thermostat");

    // Round 1: pick Option A (Vitro on initial order)
    click(buttonByText("Option A"));
    expect(host.textContent).toContain("Nice catch.");
    expect(host.textContent).toContain("98.8% match");

    // Toggle 10x pixel diff
    click(buttonByText("10× pixel diff"));
    expect(host.querySelector('img[src="/blog/vitro-game/r1-diff.webp"]')).not.toBeNull();

    // Advance through remaining still rounds
    for (let i = 1; i < VITRO_BLIND_ROUNDS.length; i++) {
      click(buttonByText("Next"));
      click(buttonByText("Option A"));
    }

    // Bonus round 1: scrolling (~23 fps on screen / 3.6 fps page redraws vs 58 fps)
    expect(ENABLED_BONUS_ROUNDS).toEqual(["scroll", "restart"]);
    click(buttonByText("Bonus rounds"));
    expect(host.textContent).toContain("watch them scroll");
    click(buttonByText("Option B")); // Vitro is Option B initially for bonus 1
    expect(host.textContent).toContain("58 fps");
    expect(host.textContent).toContain("~23 fps");
    expect(host.textContent).toContain("3.6");

    // Bonus round 2: app restart (2.8 s vs 15.5 s, process start to usable)
    click(buttonByText("Next bonus"));
    expect(host.textContent).toContain("App restart");
    click(buttonByText("Option A")); // Vitro is Option A initially for bonus 2
    expect(host.textContent).toContain("2.8 s");
    expect(host.textContent).toContain("15.5 s");

    click(buttonByText("Score"));
    expect(host.textContent).toContain("3/5");
    expect(host.textContent).toContain("Copy result");
  });

  it("formats share text with score, squares, bonus icons, and anchor URL", () => {
    const share = buildShareText("Browser or Vitro?", [true, false, true, true, false], [true, true]);
    expect(share).toContain("Browser or Vitro? 3/5 (+ ⚡⚡)");
    expect(share).toContain("🟩🟥🟩🟩🟥 ⚡⚡");
    expect(share).toContain("https://www.glassworks.dev/blog/vitro#browser-or-vitro");
  });
});
