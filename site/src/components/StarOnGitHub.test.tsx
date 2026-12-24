// @vitest-environment jsdom
// The quiet star ask on glassworks.dev: Kiln's own words, linking to the repository, on the home page, every frame
// page and Getting started.
import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { StarOnGitHub } from "./StarOnGitHub";
// the sources as text, through the bundler: Kiln's line, the two pages and Getting started
import KILN from "../../../kiln/apps/kiln/src/components/StarOnGitHub.tsx?raw";
// Kiln's words live in its English catalog since #1350; the component reads them from there
import SETUP_EN from "../../../kiln/apps/kiln/src/i18n/catalogs/setup/en.json?raw";
import HOME from "../app/(site)/HomePage.tsx?raw";
import FRAME from "../app/(site)/frames/[slug]/DevicePage.tsx?raw";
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
    // Kiln's Done line has the same words around its link, from its English catalog
    const words = JSON.parse(SETUP_EN) as Record<string, string>;
    expect(KILN).toContain("'star.body'");
    expect(KILN).toContain("t('star.link')");
    expect(words["star.link"]).toBe("Star it on GitHub");
    expect(words["star.body"].replace("{star}", words["star.link"])).toBe(WORDS);
  });

  it("is on the home page and every frame page", () => {
    expect(HOME).toContain("<StarOnGitHub lang={lang} />");
    expect(FRAME).toContain("<StarOnGitHub lang={lang} />");
  });

  it("ends Getting started's install steps, in the same words", () => {
    const install = START.slice(START.indexOf("## 1. Install Glassworks with Kiln"), START.indexOf("## 2."));
    expect(install).toContain(`Enjoying Glassworks? [Star it on GitHub](${REPO}) to help others find it.`);
  });
});
