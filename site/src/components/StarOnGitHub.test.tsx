// @vitest-environment jsdom
// The quiet star ask on glassworks.dev: Kiln's own words, linking to the repository, on the home page, every frame
// page and Getting started.
import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { StarOnGitHub } from "./StarOnGitHub";
// the sources as text, through the bundler: Kiln's line, the two pages and Getting started
import KILN from "../../../kiln/apps/kiln/src/components/StarOnGitHub.tsx?raw";
import HOME from "../app/(site)/page.tsx?raw";
import FRAME from "../app/(site)/frames/[slug]/page.tsx?raw";
import START from "../../../docs/getting-started.md?raw";

const WORDS = "Enjoying Glassworks? Star it on GitHub to help others find it.";
const REPO = "https://github.com/GlassworksHQ/glassworks";


beforeEach(() => vi.stubGlobal("IS_REACT_ACT_ENVIRONMENT", true));
afterEach(() => vi.unstubAllGlobals());

describe("Star on GitHub", () => {
  it("says Kiln's words, with Star it on GitHub linking to the repository", () => {
    const host = document.body.appendChild(document.createElement("div"));
    const root = createRoot(host);
    act(() => { root.render(<StarOnGitHub />); });
    expect(host.textContent).toBe(WORDS);
    const a = host.querySelector("a");
    expect(a?.textContent).toBe("Star it on GitHub");
    expect(a?.getAttribute("href")).toBe(REPO);
    act(() => { root.unmount(); });
    host.remove();
    // Kiln's Done line has the same words around its link
    expect(KILN).toContain("Enjoying Glassworks? ");
    expect(KILN).toContain(">Star it on GitHub<");
    expect(KILN).toContain(" to help others find it.");
  });

  it("is on the home page and every frame page", () => {
    expect(HOME).toContain("<StarOnGitHub />");
    expect(FRAME).toContain("<StarOnGitHub />");
  });

  it("ends Getting started's install steps, in the same words", () => {
    const install = START.slice(START.indexOf("## 1. Install Glassworks with Kiln"), START.indexOf("## 2."));
    expect(install).toContain(`Enjoying Glassworks? [Star it on GitHub](${REPO}) to help others find it.`);
  });
});
