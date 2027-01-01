import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

const withoutComments = (css: string) => css.replace(/\/\*[\s\S]*?\*\//g, "");

describe("site layout CSS guards", () => {
  it("prevents Hardware spec row labels (.fact .rt) from collapsing to 0 px on phones", () => {
    const css = withoutComments(readFileSync("src/components/Manage.module.css", "utf8"));
    expect(css).toMatch(/\.fact\s+\.rt\s*\{[^}]*flex:\s*0\s+0\s+auto/);
    expect(css).toMatch(/\.fact\s+em\s*\{[^}]*min-width:\s*0/);
  });

  it("keeps inline code in docs tables readable so tables scroll horizontally instead of breaking letter by letter", () => {
    const css = withoutComments(readFileSync("src/components/docs/prose.css", "utf8"));
    expect(css).toMatch(/\.md :is\(td, th\) > code:not\(\.md-code-long\)[^}]*white-space:\s*nowrap/);
    expect(css).toMatch(/\.md :is\(td, th\) > code:not\(\.md-code-long\)[^}]*overflow-wrap:\s*normal/);
  });

  it("breaks a docs page's file path so it can't push the page sideways on phones", () => {
    expect(withoutComments(readFileSync("src/components/docs/Docs.module.css", "utf8"))).toMatch(/\.meta code\s*\{[^}]*min-width:\s*0;[^}]*overflow-wrap:\s*anywhere/);
  });

  it("expands touch hit areas to 44 px on buying-guide orbs and /frames comparison links without growing drawn controls", () => {
    const finderCss = withoutComments(readFileSync("src/app/(site)/buying-guide/finder.module.css", "utf8"));
    const finderTsx = withoutComments(readFileSync("src/app/(site)/buying-guide/Finder.tsx", "utf8"));
    const framesCss = withoutComments(readFileSync("src/app/(site)/frames/frames.module.css", "utf8"));
    expect(finderCss).toMatch(/\.orb::after\s*\{[^}]*var\(--hit/);
    expect(finderTsx).toMatch(/setProperty\("--hit",\s*Math\.max\(1,\s*44\s*\//);
    expect(framesCss).toMatch(/\.table\s+a::after\s*\{[^}]*max\(100%,\s*44px\)/);
  });
});
