import { renderToReadableStream } from "react-dom/server";
import { expect, it } from "vitest";
import Dashboard, { generateMetadata } from "../app/(site)/dashboards/[slug]/page";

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
