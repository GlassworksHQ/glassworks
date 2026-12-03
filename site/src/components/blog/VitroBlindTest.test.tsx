// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { buildShareText, VITRO_BLIND_ROUNDS, VitroBlindTest } from "./VitroBlindTest";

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
  const found = [...host.querySelectorAll("button")].find((b) => b.textContent?.includes(needle));
  expect(found, needle).toBeDefined();
  return found!;
};

describe("VitroBlindTest", () => {
  it("plays through all 5 still rounds + bonus FPS round, toggles 10x pixel diff, and reports final score", () => {
    render(<VitroBlindTest />);
    expect(host.textContent).toContain("Browser or Vitro?");
    expect(host.textContent).toContain("Round 1:");

    // Round 1: pick Option A (which is Vitro on initial order)
    click(buttonByText("Option A"));
    expect(host.textContent).toContain("Nice catch!");
    expect(host.textContent).toContain("Vitro (native Android)");

    // Toggle 10x pixel diff
    click(buttonByText("Show 10× pixel diff"));
    expect(host.querySelector('img[src="/blog/vitro-game/r1-diff.webp"]')).not.toBeNull();

    // Advance through remaining still rounds picking Option A each time
    for (let i = 1; i < VITRO_BLIND_ROUNDS.length; i++) {
      click(buttonByText("Next round"));
      click(buttonByText("Option A"));
    }

    // Bonus joke round (5.7 fps vs 57.8 fps; Vitro is Option B initially)
    click(buttonByText("Bonus round"));
    expect(host.textContent).toContain("Okay, here’s an easy one");
    click(buttonByText("Option B"));
    expect(host.textContent).toContain("57.8 fps");
    expect(host.textContent).toContain("Turns out you can tell Vitro from a browser");

    click(buttonByText("See final score"));
    expect(host.textContent).toContain("3/5");
    expect(host.textContent).toContain("Copy result");
  });

  it("formats share text with score, squares, bonus icon, and anchor URL", () => {
    const share = buildShareText([true, false, true, true, false], true);
    expect(share).toContain("Browser or Vitro? 3/5 (+ ⚡ bonus)");
    expect(share).toContain("🟩🟥🟩🟩🟥 ⚡");
    expect(share).toContain("https://www.glassworks.dev/blog/vitro#browser-or-vitro");
  });
});
