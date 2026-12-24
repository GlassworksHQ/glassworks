import { globSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";

const SITE_ROOT = join(__dirname, "../..");

describe("site engineering invariants", () => {
  it("never installs @typescript/typescript6 or calls bare tsc in package.json", () => {
    const pkg = JSON.parse(readFileSync(join(SITE_ROOT, "package.json"), "utf8")) as {
      dependencies?: Record<string, string>;
      devDependencies?: Record<string, string>;
      scripts?: Record<string, string>;
    };
    const allDeps = { ...pkg.dependencies, ...pkg.devDependencies };
    expect(allDeps["@typescript/typescript6"]).toBeUndefined();

    const bareTsc = Object.entries(pkg.scripts ?? {})
      .filter(([, cmd]) => /(^|[;&|\s])tsc(\s|$)/.test(cmd))
      .map(([name, cmd]) => `${name}: ${cmd}`);
    expect(bareTsc).toEqual([]);
  });

  it("pairs every prefers-color-scheme: dark CSS rule with a data-theme selector", () => {
    const cssFiles = globSync("src/**/*.css", { cwd: SITE_ROOT });
    expect(cssFiles.length).toBeGreaterThan(3);
    const unpaired = cssFiles.filter((rel) => {
      const text = readFileSync(join(SITE_ROOT, rel), "utf8");
      return text.includes("prefers-color-scheme: dark") && !text.includes("data-theme");
    });
    expect(unpaired).toEqual([]);
  });
});
