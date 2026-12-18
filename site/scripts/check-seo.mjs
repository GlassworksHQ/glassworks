/**
 * Checks the built site's search and link-preview tags. Run after `npm run build`:
 *
 *   npm run check:seo -w site
 *
 * Starts `next start` on a free port (reads .next/ only, writes nothing), then fails when:
 *   - a prerendered page is missing from /sitemap.xml, or the sitemap lists a page that isn't built
 *     (prerendered, or a static .html file in public/, as the libraries' API reference is);
 *   - a page in the sitemap doesn't answer 200, or lacks one <title>, a meta description, a canonical
 *     equal to its own URL, og:url, og:image or twitter:image (and each image must load as a PNG);
 *   - two pages share a title or a description;
 *   - a JSON-LD block doesn't parse;
 *   - robots.txt doesn't allow crawling and name the sitemap;
 *   - an unknown address, plain or under any dynamic route (an unknown doc, post, frame or pane), doesn't
 *     answer 404 with the noindex 404 page. With Partial Prefetching such a page can answer 200 (the
 *     route's App Shell) before notFound() runs, so the status is checked, not only the robots tag.
 * Set SEO_BASE_URL to check a running site instead (e.g. http://localhost:3000).
 */
import { spawn } from "node:child_process";
import { existsSync, readdirSync, readFileSync } from "node:fs";
import { createRequire } from "node:module";
import { createServer } from "node:net";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const site = join(dirname(fileURLToPath(import.meta.url)), "..");
const SITE = "https://www.glassworks.dev";

const freePort = () =>
  new Promise((resolve) => {
    const s = createServer().listen(0, () => {
      const { port } = s.address();
      s.close(() => resolve(port));
    });
  });

let server;
let base = process.env.SEO_BASE_URL;
if (!base) {
  const port = await freePort();
  base = `http://127.0.0.1:${port}`;
  const next = createRequire(import.meta.url).resolve("next/dist/bin/next");
  server = spawn(process.execPath, [next, "start", "-p", String(port)], {
    cwd: site,
    stdio: "ignore",
  }).on("error", () => {});
  server.on("exit", (code) => code && !done && console.error(`next start exited with ${code}`));
}
let done = false;

const errors = [];
const fail = (where, why) => errors.push(`${where}: ${why}`);
const get = (path, init) => fetch(base + path, { redirect: "manual", ...init });

try {
  for (let i = 0; ; i++) {
    try {
      await get("/robots.txt");
      break;
    } catch {
      if (i > 100) throw new Error(`no server at ${base}`);
      await new Promise((r) => setTimeout(r, 200));
    }
  }

  /* robots.txt */
  const robots = await (await get("/robots.txt")).text();
  if (!/^Allow: \/$/m.test(robots)) fail("/robots.txt", "doesn't allow /");
  if (!robots.includes(`Sitemap: ${SITE}/sitemap.xml`)) fail("/robots.txt", "doesn't name the sitemap");

  /* the sitemap against what was built */
  const xml = await (await get("/sitemap.xml")).text();
  const listed = [...xml.matchAll(/<loc>([^<]+)<\/loc>/g)].map((m) => m[1]);
  const paths = listed.map((u) => {
    if (!u.startsWith(SITE)) fail("/sitemap.xml", `${u} isn't on ${SITE}`);
    return u.slice(SITE.length) || "/";
  });
  const manifest = JSON.parse(readFileSync(join(site, ".next/prerender-manifest.json"), "utf8"));
  // a route prerendered as the 404 (a blog draft this build hides) isn't a page
  const status = (r) => {
    try {
      return JSON.parse(readFileSync(join(site, ".next/server/app", `${r === "/" ? "index" : r}.meta`), "utf8")).status ?? 200;
    } catch {
      return 200;
    }
  };
  const pages = Object.keys(manifest.routes).filter(
    // HTML pages only: not image, feed or file routes, not Next's own error pages
    (r) => !/\.[a-z]+$|\/(opengraph|twitter)-image$|^\/_/.test(r) && !r.endsWith("/manifest.webmanifest") && status(r) !== 404,
  );
  for (const p of pages) if (!paths.includes(p)) fail(p, "built but not in the sitemap (src/lib/routes.ts)");
  const staticPage = (p) => p.endsWith(".html") && existsSync(join(site, "public", p));
  for (const p of paths) if (!pages.includes(p) && !staticPage(p)) fail(p, "in the sitemap but not a built page");

  /* every page's head */
  const attr = (html, re) => html.match(re)?.[1];
  const meta = (html, key, name = "name") => attr(html, new RegExp(`<meta ${name}="${key}" content="([^"]*)"`));
  const seen = { title: new Map(), description: new Map() };
  const images = new Set();
  for (const p of paths) {
    const res = await get(p);
    if (res.status !== 200) {
      fail(p, `answers ${res.status}`);
      continue;
    }
    const html = await res.text();
    const head = html.split("</head>")[0];
    const titles = [...head.matchAll(/<title>([^<]*)<\/title>/g)].map((m) => m[1]);
    if (titles.length !== 1) fail(p, `${titles.length} <title> tags`);
    const url = p === "/" ? `${SITE}/` : SITE + p;
    const description = meta(head, "description");
    if (!description) fail(p, "no meta description");
    const canonical = attr(head, /<link rel="canonical" href="([^"]*)"/);
    // Next writes the home page's URL without its slash; both name the same page
    const same = (u) => u === url || (p === "/" && u === SITE);
    if (!same(canonical)) fail(p, `canonical is ${canonical ?? "missing"}, should be ${url}`);
    if (!same(meta(head, "og:url", "property"))) fail(p, `og:url isn't ${url}`);
    for (const [key, name] of [
      ["og:image", "property"],
      ["twitter:image", "name"],
    ]) {
      const img = meta(head, key, name);
      if (!img) fail(p, `no ${key}`);
      else images.add(img);
    }
    for (const [k, v] of [
      ["title", titles[0]],
      ["description", description],
    ]) {
      if (!v) continue;
      if (seen[k].has(v)) fail(p, `same ${k} as ${seen[k].get(v)}: "${v}"`);
      seen[k].set(v, p);
    }
    for (const m of html.matchAll(/<script type="application\/ld\+json">(.*?)<\/script>/gs)) {
      try {
        JSON.parse(m[1]);
      } catch (e) {
        fail(p, `JSON-LD doesn't parse: ${e.message}`);
      }
    }
  }

  // A title tile is a valid PNG too, so checking the MIME type alone misses lost hero images.
  const covers = new Map();
  for (const dir of readdirSync(join(site, "blog"))) {
    if (!existsSync(join(site, "blog", dir, "cover.webp"))) continue;
    const slug = dir.replace(/^\d{4}-\d{2}-\d{2}-/, "");
    const url = `${SITE}/blog/${slug}/card.png`;
    if (paths.includes(`/blog/${slug}`) && !images.has(url)) fail(url, "missing blog preview");
    covers.set(url, join(site, "blog", dir, "card.png"));
  }

  /* the images the pages point at */
  for (const img of images) {
    const res = await get(img.replace(SITE, ""));
    const type = res.headers.get("content-type") ?? "";
    if (res.status !== 200 || !type.startsWith("image/png")) fail(img, `answers ${res.status} ${type}`);
    else if (covers.has(img) && !readFileSync(covers.get(img)).equals(Buffer.from(await res.arrayBuffer()))) {
      fail(img, "blog preview differs from the generated cover");
    }
  }

  /* unknown addresses get the 404 page, with a 404 status: a plain one, and one under every dynamic route */
  const unknown = [
    "/no-such-page",
    ...Object.keys(manifest.dynamicRoutes).map((r) => r.replace(/\[(?:\.\.\.)?[^\]]+\]/g, "no-such-page")),
  ];
  for (const p of unknown) {
    const res = await get(p);
    if (res.status !== 404) fail(p, `answers ${res.status}, not 404`);
    if (!(res.headers.get("content-type") ?? "").startsWith("text/html")) continue;
    const html = await res.text();
    // the robots meta is a comma-separated list: "noindex", "noindex, follow" …
    const robotsMeta = html.match(/<meta name="robots" content="([^"]*)"/)?.[1] ?? "";
    if (!robotsMeta.split(",").some((d) => d.trim().toLowerCase() === "noindex")) fail(p, "no noindex");
    if (!html.includes("<title>Page not found")) fail(p, "isn't the 404 page");
  }

  if (errors.length) {
    console.error(`SEO check: ${errors.length} problem(s)\n  ${errors.join("\n  ")}`);
    process.exitCode = 1;
  } else {
    console.log(`SEO check: ${paths.length} pages and ${images.size} images OK`);
  }
} finally {
  done = true;
  server?.kill();
}
