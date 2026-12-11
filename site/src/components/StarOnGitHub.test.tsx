// The quiet star ask on glassworks.dev: Kiln's own words, linking to the repository, on the home page, every frame
// page and Getting started.
import { readFileSync } from "node:fs";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { StarOnGitHub } from "./StarOnGitHub";

const WORDS = "Enjoying Glassworks? Star it on GitHub to help others find it.";
const REPO = "https://github.com/GlassworksHQ/glassworks";
const read = (p: string) => readFileSync(new URL(p, import.meta.url), "utf8");

describe("Star on GitHub", () => {
  it("says Kiln's words, with Star it on GitHub linking to the repository", () => {
    const html = renderToStaticMarkup(<StarOnGitHub />);
    expect(html.replace(/<[^>]+>/g, "")).toBe(WORDS);
    expect(html).toContain(`<a href="${REPO}">Star it on GitHub</a>`);
    // the same words as Kiln's Done line
    expect(read("../../../kiln/apps/kiln/src/components/StarOnGitHub.tsx")).toContain("Enjoying Glassworks? <a className=\"link\" href={REPO} target=\"_blank\" rel=\"noopener\">Star it on GitHub</a> to help others find it.");
  });

  it("is on the home page and every frame page", () => {
    for (const page of ["../app/(site)/page.tsx", "../app/(site)/frames/[slug]/page.tsx"]) {
      expect(read(page)).toMatch(/<StarOnGitHub \/>/);
    }
  });

  it("ends Getting started's install steps, in the same words", () => {
    const md = read("../../../docs/getting-started.md");
    const install = md.slice(md.indexOf("## 1. Install Glassworks with Kiln"), md.indexOf("## 2."));
    expect(install).toContain(`Enjoying Glassworks? [Star it on GitHub](${REPO}) to help others find it.`);
  });
});
