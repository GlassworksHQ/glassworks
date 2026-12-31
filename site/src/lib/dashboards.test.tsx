import { existsSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { renderToReadableStream, renderToStaticMarkup } from "react-dom/server";
import { expect, it } from "vitest";
import Dashboard, { generateMetadata } from "../app/(site)/dashboards/[slug]/page";
import { PanesPage } from "../app/(site)/panes/PanesPage";
import { SiteFooter } from "../components/SiteFooter";
import { dashboardPrompt, dashboards, skillUrl } from "./dashboards";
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
  const expectedViews: Record<string, number> = {
    rooms: 5, loft: 5, forma: 5, harbor: 7, nightshift: 5, postmark: 6,
  };
  expect(audit.views).toHaveLength(expectedViews["family" in d ? d.family : d.slug] ?? 1);
  expect(audit.isFullyNative).toBe(true);
  const prompt = html.match(/<pre[^>]*><code>([\s\S]*?)<\/code><\/pre>/)?.[1] ?? "";
  for (const file of ["dashboard.yaml", d.theme, "README.md"]) {
    expect(prompt).toContain(`/examples/${d.slug}/${file}`);
  }
  expect(prompt).toContain("https://www.glassworks.dev/vitro#vitro-check");
  // a theme file does nothing until Home Assistant loads the folder: said in the prompt and in the manual steps
  for (const text of [prompt, html.replace(prompt, "")]) expect(text).toContain("themes: !include_dir_merge_named themes");
  expect(prompt).toContain(d.slug === "lake-house" ? "custom:grid-layout" : "view_columns");
});

it.each(dashboards)("gives an assistant with tools the skill and everything its audit reads, for $title", async d => {
  const prompt = dashboardPrompt(d);
  const repo = join(__dirname, "../../..");
  const paths = prompt.match(/sparse-checkout set --no-cone (.+)/)?.[1].replaceAll('"', "").split(/\s+/).filter(Boolean) ?? [];
  const fetched = (file: string) => paths.some(p => file.startsWith(p.replace(/\*$/, "")));
  const skill = ".agents/skills/vitro-native-dashboard";
  const auditor = `${skill}/scripts/audit_vitro_dashboard.py`;
  // what the audit opens in a checkout: a rules file that moves or joins them must be fetched too
  const rules = [...readFileSync(join(repo, auditor), "utf8").matchAll(/parents\[4\] \/ "([^"]+)"/g)].map(m => m[1]);
  expect(rules.length).toBeGreaterThanOrEqual(3);
  for (const file of [`${skill}/SKILL.md`, auditor, ...rules]) {
    expect(existsSync(join(repo, file)), file).toBe(true);
    expect(fetched(file), file).toBe(true);
  }
  for (const [script] of prompt.matchAll(/\w+\.py/g)) {
    expect(existsSync(join(repo, skill, "scripts", script)), script).toBe(true);
    expect(fetched(`${skill}/scripts/${script}`), script).toBe(true);
  }
  expect(prompt).toContain("panel_manage.py enroll with --scopes diagnostics");
  // the audit and the preview are only for an assistant that did step 1
  expect(prompt.match(/If you have the skill from step 1:\n- Audit [^\n]+\n- [^\n]*vitro_sim\.py[^\n]+\nTell me/)).not.toBeNull();
  expect(prompt).toContain("If you can’t run commands, skip to step 2.");
  expect(prompt).toContain("Never ask me to paste a password or token here.");
  expect(prompt).toContain("Always ask first before you enroll, reload a panel or save a dashboard.");

  const stream = await renderToReadableStream(<Dashboard params={Promise.resolve({ slug: d.slug })} />);
  await stream.allReady;
  expect(await new Response(stream).text()).toContain(`href="${skillUrl}"`);
});

it("links all four Lake House dependencies to their repositories", async () => {
  const stream = await renderToReadableStream(<Dashboard params={Promise.resolve({ slug: "lake-house" })} />);
  await stream.allReady;
  const html = await new Response(stream).text();
  for (const repo of ["custom-cards/button-card", "kalkih/mini-graph-card", "kalkih/mini-media-player", "thomasloven/lovelace-layout-card"]) {
    expect(html.includes(`href="https://github.com/${repo}"`), repo).toBe(true);
  }
});

it.each([["loft", "wall panel"], ["dollhouse", "wall panel"], ["rooms", "wall panel"], ["lake-house", "tablet"]])("names the intended screen for %s in search results", async (slug, screen) => {
  const meta = await generateMetadata({ params: Promise.resolve({ slug }) });
  expect(String(meta.title).toLowerCase()).toContain(screen + " dashboard");
});

it("links Features to the shards, and Features and the footer to the gallery, including on translated pages", () => {
  for (const lang of ["en", "de"]) {
    const features = renderToStaticMarkup(<PanesPage lang={lang} />);
    const footer = renderToStaticMarkup(<SiteFooter layout="quiet" lang={lang} />);
    expect(features.includes(`href="${lang === "en" ? "" : "/de"}/shards"`)).toBe(true);
    expect(features.includes(`href="${lang === "en" ? "" : "/de"}/dashboards"`)).toBe(true);
    expect(footer.includes(`href="${lang === "en" ? "" : "/de"}/dashboards"`)).toBe(true);
    for (const { slug, cover } of dashboards.slice(0, 2)) {
      expect(features).toContain(encodeURIComponent(`/dashboards/examples/${slug}/${cover}.jpg`));
    }
  }
});
