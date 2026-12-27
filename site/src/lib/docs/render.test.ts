import fs from "node:fs";
import path from "node:path";
import { beforeAll, describe, expect, it } from "vitest";
import { frames, installLink } from "../frames";
import { pageIds, render, type Resolver } from "./render";

const REPO = path.resolve(process.cwd(), "..");
const identity: Resolver = {
  link: (href) => ({ href, kind: href.startsWith("#") ? "anchor" : "external" }),
  image: (src) => ({ src }),
};

describe("docs render header extraction", () => {
  // The first render loads shiki's highlighter, which takes over 5 s cold on CI runners.
  // Pay that once here so the tests below are timed on rendering alone.
  beforeAll(async () => {
    await render("```ts\nconst warm = true;\n```", identity);
  }, 30_000);

  it("keeps a centered CTA link bar below badges in the body instead of merging it into tagline", async () => {
    const md = [
      `<h1 align="center">Aqara S1 Plus</h1>`,
      ``,
      `<p align="center"><b>A 6.9-inch in-wall smart panel</b><br>Installs from your browser with Kiln.</p>`,
      ``,
      `<p align="center"><a href="https://www.glassworks.dev"><img alt="Built on Glassworks" src="https://www.glassworks.dev/brand/badge-on-light.svg" height="30"></a></p>`,
      ``,
      `<p align="center"><a href="https://www.glassworks.dev/frames/aqara-s1-plus">Frame page on glassworks.dev</a> · <a href="https://kiln.glassworks.dev/aqara-s1-plus">Install with Kiln</a></p>`,
      ``,
      `Intro paragraph.`,
    ].join("\n");

    const rendered = await render(md, identity);
    expect(rendered.title).toBe("Aqara S1 Plus");
    expect(rendered.tagline).toContain("A 6.9-inch in-wall smart panel");
    expect(rendered.tagline).not.toContain("Frame page on glassworks.dev");
    expect(rendered.badges).toContain("badge-on-light.svg");
    expect(rendered.html).toContain("Frame page on glassworks.dev");
    expect(rendered.html).toContain("Install with Kiln");
  });

  it("keeps the opening paragraph as lead when a top [!TIP] callout precedes it", async () => {
    const src = fs.readFileSync(path.join(REPO, "docs/getting-started.md"), "utf8");
    const rendered = await render(src, identity);
    expect(rendered.lead).toMatch(/^Glassworks turns a wall panel or Android tablet/);
    expect(rendered.html).toContain("md-callout md-tip");
    expect(rendered.html).toContain("https://www.glassworks.dev/frames");
    expect(rendered.html).toContain("https://kiln.glassworks.dev/android/tablet");
  });

  it("checks links against exactly the anchors kept by the rendered page", async () => {
    const src = [
      "# Example",
      '- <a id="removed" href="#part">Part</a>\n- [Next](#part-1)\n- [End](#end)',
      "## Part",
      '<a name="old"></a>',
      "~~~js\nconst text = '## Hidden';\n~~~",
      "## Part",
      "## End",
    ].join("\n\n");
    const ids = pageIds(src);
    expect(ids).toEqual(new Set(["example", "part", "old", "part-1", "end"]));
    expect(ids).toEqual((await render(src, identity)).ids);
  });

  it("highlights fenced code on demand and falls back to text for an unknown language", async () => {
    const { html } = await render(
      "~~~js\nconst answer = 42\n~~~\n\n~~~unknown-example-language\nplain example\n~~~",
      identity,
    );
    expect(html).toContain('data-lang="js"');
    expect(html).toMatch(/<span style="[^"]*--shiki-light[^"]*">const<\/span>/);
    expect(html).toContain("plain example");
    expect(html).not.toContain('data-lang="unknown-example-language"');
  });

  it("links every frame README to its verified glassworks.dev frame page and Kiln route without polluting tagline", async () => {
    for (const f of frames) {
      const readme = path.join(REPO, "frames", f.id, "README.md");
      const src = fs.readFileSync(readme, "utf8");
      const rendered = await render(src, identity);
      const install = installLink(f);

      expect(rendered.tagline, f.id).not.toContain("Frame page on glassworks.dev");
      expect(rendered.html, f.id).toContain(`https://www.glassworks.dev/frames/${f.id}`);
      if (install) {
        expect(rendered.html, f.id).toContain(install.href);
      }
    }
  }, 30_000);
});
