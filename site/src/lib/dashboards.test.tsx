import { readFileSync } from "node:fs";
import { join } from "node:path";
import { renderToReadableStream, renderToStaticMarkup } from "react-dom/server";
import { expect, it } from "vitest";
import Dashboard, { generateMetadata } from "../app/(site)/dashboards/[slug]/page";
import { PanesPage } from "../app/(site)/panes/PanesPage";
import { SiteFooter } from "../components/SiteFooter";
import { dashboards } from "./dashboards";
import { auditDashboard } from "./vitroCompat";

it.each(dashboards)("offers one prompt, the original $title YAML and a manual setup option", async d => {
  const stream = await renderToReadableStream(<Dashboard params={Promise.resolve({ slug: d.slug })} />);
  await stream.allReady;
  const html = await new Response(stream).text();
  expect(html.match(/Copy prompt/g)).toHaveLength(1);
  expect(html).toContain("Do it by hand");
  expect(html).toContain(`download="${d.slug}.yaml"`);
  const path = `/dashboards/examples/${d.slug}/dashboard.yaml`;
  expect(html).toContain(`href="${path}"`);
  const audit = auditDashboard(readFileSync(join(__dirname, "../../public", path), "utf8"));
  expect(audit.views).toHaveLength(d.slug === "rooms" ? 5 : 1);
  expect(audit.isFullyNative).toBe(true);
  const prompt = html.match(/<pre[^>]*><code>([\s\S]*?)<\/code><\/pre>/)?.[1] ?? "";
  for (const file of ["dashboard.yaml", d.theme, "README.md"]) {
    expect(prompt).toContain(`/examples/${d.slug}/${file}`);
  }
  expect(prompt).toContain("https://www.glassworks.dev/vitro#vitro-check");
  // a theme file does nothing until Home Assistant loads the folder: said in the prompt and in the manual steps
  for (const text of [prompt, html.replace(prompt, "")]) expect(text).toContain("themes: !include_dir_merge_named themes");
  expect(prompt).toContain(d.slug === "rooms" ? "view_columns" : "custom:grid-layout");
});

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

it("links Features to the shards, and Features and the footer to the gallery, including on translated pages", () => {
  for (const lang of ["en", "de"]) {
    const features = renderToStaticMarkup(<PanesPage lang={lang} />);
    const footer = renderToStaticMarkup(<SiteFooter layout="quiet" lang={lang} />);
    expect(features.includes(`href="${lang === "en" ? "" : "/de"}/shards"`)).toBe(true);
    expect(features.includes('href="/dashboards"')).toBe(true);
    expect(footer.includes('href="/dashboards"')).toBe(true);
    for (const { cover } of dashboards.slice(0, 2)) expect(features).toContain(`${cover}.jpg`);
  }
});
