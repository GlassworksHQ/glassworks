import { expect, it } from "vitest";
import { SOURCES } from "./docs/sources";
import libraries from "./libraries.json";
import { buildLlmsTxt } from "./llms";

it("includes live frames, panes, libraries, and technical overview links", () => {
  const txt = buildLlmsTxt();
  expect(txt).toContain("# Glassworks");
  expect(txt).toContain("https://www.glassworks.dev/docs/why-glassworks");
  expect(txt).toContain("https://www.glassworks.dev/frames/aqara-s1-plus");
  expect(txt).toContain("https://www.glassworks.dev/frames/lululemon-mirror");
  expect(txt).toContain("https://www.glassworks.dev/panes/assist");
  expect(txt).toContain("https://www.glassworks.dev/docs/libraries/esphome-api");
  expect(txt).toContain("Clarity D");
  expect(txt).toContain("https://github.com/GlassworksHQ/glassworks/issues/790");
});

it("links a library only to a docs page that exists, and still lists it", () => {
  const txt = buildLlmsTxt();
  const pages = new Set(SOURCES.map((s) => s.url));
  for (const [, name] of txt.matchAll(/www\.glassworks\.dev\/docs\/libraries\/([\w-]+)\)/g)) {
    expect(pages.has(`/docs/libraries/${name}`), name).toBe(true);
  }
  for (const lib of libraries) expect(txt).toContain(`${lib.name}`);
  expect(txt).toContain("https://www.glassworks.dev/docs/libraries/urlcast"); // its README is here now
});
