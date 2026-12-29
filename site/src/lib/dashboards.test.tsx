import { renderToReadableStream, renderToStaticMarkup } from "react-dom/server";
import { expect, it } from "vitest";
import Dashboard, { generateMetadata } from "../app/(site)/dashboards/[slug]/page";
import { PanesPage } from "../app/(site)/panes/PanesPage";
import { SiteFooter } from "../components/SiteFooter";
import { dashboards } from "./dashboards";

it("links all four Lake House dependencies to their repositories", async () => {
  const stream = await renderToReadableStream(<Dashboard params={Promise.resolve({ slug: "lake-house" })} />);
  await stream.allReady;
  const html = await new Response(stream).text();
  for (const repo of ["custom-cards/button-card", "kalkih/mini-graph-card", "kalkih/mini-media-player", "thomasloven/lovelace-layout-card"]) {
    expect(html.includes(`href="https://github.com/${repo}"`), repo).toBe(true);
  }
});

it.each([["rooms", "wall panel"], ["lake-house", "tablet"]])("names the intended screen for %s in search results", async (slug, screen) => {
  const meta = await generateMetadata({ params: Promise.resolve({ slug }) });
  expect(String(meta.title).toLowerCase()).toContain(screen + " dashboard");
});

it("links Features and the footer to the gallery, including on translated pages", () => {
  for (const lang of ["en", "de"]) {
    const features = renderToStaticMarkup(<PanesPage lang={lang} />);
    const footer = renderToStaticMarkup(<SiteFooter layout="quiet" lang={lang} />);
    expect(features.includes('href="/dashboards"')).toBe(true);
    expect(footer.includes('href="/dashboards"')).toBe(true);
    for (const { cover } of dashboards.slice(0, 2)) expect(features).toContain(`${cover}.jpg`);
  }
});
