import { expect, it } from "vitest";
import { agentGuides } from "./agentGuides";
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
  expect(txt).toContain("https://www.glassworks.dev/docs/airplay");
  expect(txt).toContain("https://www.glassworks.dev/docs/video");
  expect(txt).toContain("https://www.glassworks.dev/docs/blueprints");
  expect(txt).toContain("https://play.google.com/store/apps/details?id=dev.glassworks.play");
  expect(txt).toContain("1.2 (shipped) - Shards (beta)");
});

it("points agents at the Vitro page and its checker, with the card counts the checker uses", () => {
  const txt = buildLlmsTxt();
  expect(txt).toContain("(https://www.glassworks.dev/vitro)");
  expect(txt).toContain("https://www.glassworks.dev/vitro#vitro-check");
  expect(txt).toContain("Settings → Home Assistant & dashboard → Vitro (Beta)");
  expect(txt).toMatch(/draws 79 built-in Home Assistant cards/);
  expect(txt).toMatch(/draws 34 popular HACS cards/);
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

it("points an agent with only a panel's address at the guides, and never at an install", () => {
  const txt = buildLlmsTxt();
  for (const g of agentGuides) expect(txt).toContain(`(https://www.glassworks.dev${g.url})`);
  for (const path of ["/manage/api/hello", "/manage/api/clients/enroll", "/manage/api/clients/enroll/poll", "/security"]) expect(txt).toContain(`http://<panel>:8099${path}\``);
  const pages = new Set(SOURCES.map((s) => s.url));
  for (const page of ["/docs/manage-api", "/docs/mcp"]) {
    expect(txt).toContain(`(https://www.glassworks.dev${page})`);
    expect(pages.has(page), page).toBe(true);
  }
  expect(txt).not.toContain("skills add");
  // where the dashboard goes is said before the command that sends it
  expect(txt.indexOf("This sends the dashboard to us")).toBeGreaterThan(0);
  expect(txt.indexOf("This sends the dashboard to us")).toBeLessThan(txt.indexOf("https://www.glassworks.dev/api/vitro/check"));
});
