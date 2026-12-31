import { expect, it, vi } from "vitest";
import { sitemapEntries } from "./routes";

// The sitemap normally reads generated API docs and runs git to date every Markdown page.
vi.mock("./apiDocs", () => ({ apiReferences: () => new Map() }));
vi.mock("./docs", () => ({ lastChanged: () => undefined }));

it("lists the dashboard gallery and each example", () => {
  const paths = sitemapEntries().map(({ url }) => new URL(url).pathname);
  expect(paths).toEqual(expect.arrayContaining(["/dashboards", "/dashboards/loft", "/dashboards/rooms", "/dashboards/lake-house", "/dashboards/dollhouse",
    "/dashboards/sidea", "/dashboards/opal", "/dashboards/postmark",
    "/dashboards/postmark-pop", "/dashboards/postmark-linen", "/dashboards/postmark-estate",
    "/dashboards/harbor", "/dashboards/forma", "/dashboards/nightshift"]));
});

it("publishes the Developers landing page once at its canonical URL", () => {
  const developers = sitemapEntries().filter(({ url }) => new URL(url).pathname === "/developers");
  expect(developers).toEqual([{ url: "https://www.glassworks.dev/developers" }]);
});

it("publishes the Vitro page once at its canonical URL", () => {
  const vitro = sitemapEntries().filter(({ url }) => new URL(url).pathname === "/vitro");
  expect(vitro).toEqual([{ url: "https://www.glassworks.dev/vitro" }]);
});
