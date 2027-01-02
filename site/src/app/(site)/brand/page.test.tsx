// @vitest-environment jsdom
import { readFileSync } from "node:fs";
import { renderToStaticMarkup } from "react-dom/server";
import { expect, it } from "vitest";
import BrandPage from "./page";

it("links the dashboard README badge to the Vitro checker and serves both themes", () => {
  const page = document.createElement("div");
  page.innerHTML = renderToStaticMarkup(<BrandPage />);
  const section = page.querySelector('section[aria-labelledby="vitro-native"]')!;
  const snippet = document.createElement("div");
  snippet.innerHTML = section.querySelector("pre code")!.textContent!;

  expect(snippet.querySelector("a")?.href).toBe("https://www.glassworks.dev/vitro#vitro-check");
  expect(snippet.querySelector("source")?.media).toBe("(prefers-color-scheme: dark)");
  expect(snippet.querySelector("img")?.alt).toBe("Renders natively with Vitro");
  for (const theme of ["dark", "light"]) {
    const path = `/brand/badge-vitro-native-on-${theme}.svg`;
    const src = theme === "dark" ? snippet.querySelector("source")?.srcset : snippet.querySelector("img")?.src;
    expect(src).toBe(`https://www.glassworks.dev${path}`);
    expect(section.querySelector(`img[src="${path}"]`)).toBeTruthy();
    expect(page.querySelector(`a[download][href="${path}"]`)).toBeTruthy();
    expect(readFileSync(`public${path}`, "utf8")).toContain('aria-label="Renders natively with Vitro"');
  }
});
