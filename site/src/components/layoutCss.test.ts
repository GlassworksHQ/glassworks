import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

const read = (rel: string) =>
  readFileSync(new URL(rel, import.meta.url), "utf8").replace(/\/\*[\s\S]*?\*\//g, "");

describe("site layout CSS guards", () => {
  it("prevents Hardware spec row labels (.fact .rt) from collapsing to 0 px on phones", () => {
    const css = read("./Manage.module.css");
    expect(css).toMatch(/\.fact\s+\.rt\s*\{[^}]*flex:\s*0\s+0\s+auto/);
    expect(css).toMatch(/\.fact\s+em\s*\{[^}]*min-width:\s*0/);
  });

  it("keeps inline code in docs tables readable so tables scroll horizontally instead of breaking letter by letter", () => {
    const css = read("./docs/prose.css");
    expect(css).toMatch(/\.md\s+td\s*>\s*code[\s\S]*?white-space:\s*nowrap/);
    expect(css).toMatch(/\.md\s+td\s*>\s*code[\s\S]*?overflow-wrap:\s*normal/);
  });
});
