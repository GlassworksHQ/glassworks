// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ClientText } from "@/i18n/ClientText";
import { REQUEST_DEVICE_ISSUE_URL } from "@/lib/buyingGuide";
import BuyingGuidePage from "./page";

vi.mock("next/link", () => ({
  default: ({ href, children, ...rest }: { href: string; children: ReactNode }) => (
    <a href={href} {...rest}>
      {children}
    </a>
  ),
}));

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  vi.stubGlobal("IS_REACT_ACT_ENVIRONMENT", true);
  vi.stubGlobal(
    "ResizeObserver",
    class {
      observe() {}
      unobserve() {}
      disconnect() {}
    },
  );
  window.history.replaceState(null, "", "/buying-guide");
  host = document.body.appendChild(document.createElement("div"));
  root = createRoot(host);
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
});

const render = (node: ReactNode) => act(() => root.render(node));

function clickRadio(value: string) {
  const input = host.querySelector<HTMLInputElement>(`input[type="radio"][value="${value}"]`);
  expect(input, `radio ${value}`).not.toBeNull();
  act(() => {
    input!.click();
  });
}

describe("BuyingGuidePage", () => {
  it("walks US On the wall to the Studio Mirror and exposes the unsupported-devices fold-out", () => {
    render(
      <ClientText lang="en" ns="guide">
        <BuyingGuidePage />
      </ClientText>,
    );

    expect(host.textContent).toContain("Twelve screens. Let's find yours.");
    expect(host.textContent).toContain("Where do you live?");

    clickRadio("us");
    expect(host.textContent).toContain("Where do you want it?");

    clickRadio("surface");
    expect(host.textContent).toContain("An everyday dashboard");
    expect(host.textContent).toContain("A mirror with your home in it");

    clickRadio("mirror");
    expect(host.textContent).toContain("lululemon Studio Mirror");
    expect(host.textContent).toContain("This one hangs on your wall");
    expect(host.querySelectorAll("article[data-card-id]").length).toBe(1);

    // Chip goes back cleanly
    const backChip = [...host.querySelectorAll<HTMLButtonElement>("nav button")].find((b) => b.textContent?.includes("On the wall"));
    expect(backChip).toBeDefined();
    act(() => {
      backChip!.click();
    });
    expect(host.textContent).toContain("Where do you want it?");

    // Fold-out under All panels has Echo Show, Nest Hub, Meta Portal, iPad and issue #2305 link
    const other = host.querySelector<HTMLDetailsElement>('[data-other-devices="true"]');
    expect(other).not.toBeNull();
    expect(other!.textContent).toContain("What about an Echo Show, Nest Hub, Meta Portal or iPad?");
    expect(other!.textContent).toContain("Meta Portal:");
    expect(other!.textContent).toContain("Echo Show:");
    expect(other!.textContent).toContain("Nest Hub:");
    expect(other!.textContent).toContain("iPad:");
    const link = other!.querySelector<HTMLAnchorElement>(`a[href="${REQUEST_DEVICE_ISSUE_URL}"]`);
    expect(link).not.toBeNull();
    expect(link!.textContent).toBe("Tell us.");
  });

  it("shows Any Android tablet first (with Amazon Fire note) and Google Pixel Tablet second on the table route", () => {
    render(
      <ClientText lang="en" ns="guide">
        <BuyingGuidePage />
      </ClientText>,
    );

    clickRadio("uk");
    clickRadio("table");

    const cards = [...host.querySelectorAll<HTMLElement>("article[data-card-id]")].map((el) => el.dataset.cardId);
    expect(cards).toEqual(["any-android-tablet", "pixel-tablet"]);
    expect(host.textContent).toContain("Amazon Fire tablets count too.");
    expect(host.textContent).toContain("Home Assistant can tell when it's docked.");
    expect(host.textContent).toContain("Our pick");
    // No card on the table route has a concrete price, so the price date line is hidden
    const doneSection = host.querySelector<HTMLElement>('[data-done="true"]');
    expect(doneSection?.textContent).not.toContain("Prices from December 29, 2026.");
  });

  it("shows the price date line when a visible card displays a real price, and hides it when none does", () => {
    window.history.replaceState(null, "", "/buying-guide#r=uk&p=inwall&b=86&n=yes&j=any");
    render(
      <ClientText lang="en" ns="guide">
        <BuyingGuidePage />
      </ClientText>,
    );
    const ukDone = host.querySelector<HTMLElement>('[data-done="true"]');
    expect(ukDone?.textContent).toContain("£470");
    expect(ukDone?.textContent).toContain("Prices from December 29, 2026. Have an electrician do the wiring.");

    // In-wall path with no concrete prices keeps wiring advice without the price date
    window.history.replaceState(null, "", "/buying-guide#r=other&p=inwall&b=unsure&n=yes&j=any");
    act(() => {
      window.dispatchEvent(new Event("hashchange"));
    });
    const otherDone = host.querySelector<HTMLElement>('[data-done="true"]');
    expect(otherDone?.textContent).not.toContain("Prices from December 29, 2026.");
    expect(otherDone?.textContent).toContain("Have an electrician do the wiring.");
  });
});
