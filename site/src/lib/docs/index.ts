import { execFileSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { cacheLife } from "next/cache";
import { imageSize } from "image-size";
import { anchorsOf, cutSection, render, type Image, type Link, type Rendered, type Toc } from "./render";
import { REPO, SECTIONS, SOURCES, siteUrl, type Section, type Source } from "./sources";
import { links } from "../links";
import { frontMatter } from "../frontMatter";
import { noteMeta, type Evidence, type Topic } from "./notes";
import { POSTS, type PostSource } from "../blog/posts";

export { SECTIONS, type Section, type Source, type Toc };

/** A research note's front matter (src/lib/docs/notes.ts); absent until the note has it. */
type NoteMeta = { topic: Topic; evidence: Evidence };

export type Doc = Source &
  Partial<NoteMeta> &
  Omit<Rendered, "ids" | "lead"> & {
    /** one line for cards and search: the tagline, else the first paragraph */
    summary: string;
    edit: string;
    /** the last commit's date, when the build has the repo's history */
    updated?: string;
  };

/** A doc as lists and menus name it: everything but its text. */
export type DocItem = Omit<Doc, (typeof TEXT)[number]>;
const TEXT = ["titleId", "tagline", "badges", "html", "toc"] as const;

/** A post, rendered: everything but its Markdown, plus the HTML. */
export type Post = Omit<PostSource, "body"> & {
  html: string;
  /** an H1 in the Markdown is dropped for the front matter's title, which keeps its id so #links to it land */
  titleId: string;
  toc: Toc[];
  minutes: number;
  edit: string;
  /** published in the 30 days before this build: the home page and sidebar call it new */
  fresh: boolean;
};

const DAY = 86_400_000;

function isFresh(post: Pick<PostSource, "date" | "draft">) {
  const age = Date.now() - Date.parse(post.date);
  return age >= 0 ? age < 30 * DAY : post.draft;
}

const GH = links.s1;

/*
 * The last commit date of a file. A build without the full history (a shallow clone, or a CLI
 * deploy that uploads files without .git) would give wrong dates, so it gives none. Production is
 * built from a full clone (site/README.md → Deploying).
 */
const history = (() => {
  try {
    return execFileSync("git", ["-C", REPO, "rev-parse", "--is-shallow-repository"], { encoding: "utf8" }).trim() === "false";
  } catch {
    return false;
  }
})();
export const lastChanged = (file: string) => {
  if (!history) return undefined;
  try {
    return execFileSync("git", ["-C", REPO, "log", "-1", "--format=%cs", "--", file], { encoding: "utf8" }).trim() || undefined;
  } catch {
    return undefined;
  }
};

/*
 * The build checks every link and fails on a bad one. A deployed function can render a doc again
 * (a revalidation) with only the Markdown and images in its bundle (next.config.ts), so there a
 * file it can't see is one the build already checked: it links to GitHub instead of failing.
 */
const BUILDING = process.env.NEXT_PHASE === "phase-production-build";

const inRepo = (p: string) => fs.existsSync(path.join(/* turbopackIgnore: true */ REPO, p));
const isDir = (p: string) => inRepo(p) && fs.statSync(path.join(/* turbopackIgnore: true */ REPO, p)).isDirectory();

/** Every image a doc uses is served under this, by its repo path (app/doc-assets). */
export const ASSET_PREFIX = "/doc-assets/";

const short = (t: string, n = 150) => (t.length <= n ? t : `${t.slice(0, t.lastIndexOf(" ", n))}…`);
const plain = (html: string) =>
  html.replace(/<[^>]+>/g, "").replace(/&amp;/g, "&").replace(/&#x27;|&#39;/g, "'").replace(/&quot;/g, '"').replace(/\s+/g, " ").trim();

async function build(): Promise<{ docs: Doc[]; posts: Post[]; assets: string[] }> {
  const assets = new Set<string>();
  const errors: string[] = [];
  const read = (s: Source) => {
    // a note's front matter (topic, evidence) is data, not text
    const { data, body } = frontMatter(s.file, fs.readFileSync(path.join(/* turbopackIgnore: true */ REPO, s.file), "utf8"));
    const doc: Source & Partial<NoteMeta> = { ...s };
    if (s.section === "notes") {
      const meta = noteMeta(s.file, data);
      errors.push(...meta.errors);
      if (meta.topic) doc.topic = meta.topic;
      if (meta.evidence) doc.evidence = meta.evidence;
    }
    return { url: s.url, file: s.file, src: s.cut ? cutSection(body, s.cut) : body, doc };
  };

  // docs and posts render the same way, with the same link rules
  const inputs = [
    ...SOURCES.map(read),
    ...POSTS.map((p) => ({ url: p.url, file: p.file, src: p.body, post: p })),
  ];

  // first pass: the ids on every page, so the second can check #anchors
  const idle = { link: (href: string): Link => ({ href, kind: "site" }), image: (src: string): Image => ({ src }) };
  const ids = new Map<string, Set<string>>();
  for (const i of inputs) ids.set(i.url, (await render(i.src, idle)).ids);
  const publishedAt = (file: string) => siteUrl(file) ?? POSTS.find((p) => p.file === file)?.url;

  const anchors: Record<string, Set<string>> = {};
  const docs: Doc[] = [];
  const posts: Post[] = [];
  for (const s of inputs) {
    const dir = path.posix.dirname(s.file);
    const full = SOURCES.find((o) => o.file === s.file && !o.cut);
    const link = (href: string): Link => {
      const site = href.match(/^https?:\/\/(?:www\.)?glassworks\.dev(\/[^#]*)?(#.*)?$/);
      if (site) {
        // a full glassworks.dev link to a doc: its #anchor is checked like a relative one's
        const [url, hash] = [site[1] || "/", site[2]?.slice(1)];
        if (hash && BUILDING && ids.has(url) && !ids.get(url)!.has(decodeURIComponent(hash))) errors.push(`${s.file}: ${href}: ${url} has no #${hash}`);
        return { href: url + (site[2] ?? ""), kind: "site" };
      }
      if (/^(https?:)?\/\//.test(href)) return { href, kind: "external" };
      if (/^(mailto|tel):/.test(href)) return { href, kind: "site" };
      if (href.startsWith("#")) {
        const id = decodeURIComponent(href.slice(1));
        if (ids.get(s.url)?.has(id)) return { href, kind: "anchor" };
        // a cut section linking to the rest of its file
        if (full && ids.get(full.url)?.has(id)) return { href: `${full.url}${href}`, kind: "site" };
        errors.push(`${s.file}: ${href}: no such anchor on the page`);
        return { href, kind: "anchor" };
      }
      const [p, hash] = href.split("#");
      const target = path.posix.normalize(p.startsWith("/") ? p.slice(1) : path.posix.join(dir, decodeURIComponent(p))).replace(/\/$/, "");
      const url = publishedAt(target);
      const anchor = hash ? `#${hash}` : "";
      if (url && (!hash || ids.get(url)?.has(decodeURIComponent(hash)))) return { href: url + anchor, kind: "site" };
      if (url && ids.has(url)) {
        errors.push(`${s.file}: ${href}: ${target} has no #${hash}`);
        return { href: url, kind: "site" };
      }
      // a Markdown file the site doesn't publish: its #anchor is checked as GitHub would see it
      if (hash && BUILDING && target.endsWith(".md") && inRepo(target)) {
        const own = (anchors[target] ??= anchorsOf(fs.readFileSync(path.join(/* turbopackIgnore: true */ REPO, target), "utf8")));
        if (!own.has(decodeURIComponent(hash))) errors.push(`${s.file}: ${href}: ${target} has no #${hash}`);
      }
      if (target === "." || inRepo(target) || !BUILDING) {
        const kind = target === "." || isDir(target) ? "tree" : "blob";
        return { href: `${GH}/${kind}/main/${target === "." ? "" : target}${anchor}`, kind: "source" };
      }
      errors.push(`${s.file}: ${href}: no such file (${target})`);
      return { href, kind: "source" };
    };
    const image = (src: string): Image => {
      const brand = src.match(/^https?:\/\/(?:www\.)?glassworks\.dev(\/.*)$/);
      if (brand) return { src: brand[1] };
      if (/^(https?:|data:)/.test(src)) return { src };
      const target = path.posix.normalize(src.startsWith("/") ? src.slice(1) : path.posix.join(dir, decodeURIComponent(src)));
      if (!inRepo(target)) {
        errors.push(`${s.file}: image ${src}: no such file (${target})`);
        return { src };
      }
      assets.add(target);
      try {
        const { width, height } = imageSize(fs.readFileSync(path.join(/* turbopackIgnore: true */ REPO, target)));
        return { src: ASSET_PREFIX + target, width, height };
      } catch {
        return { src: ASSET_PREFIX + target };
      }
    };
    const r = await render(s.src, { link, image });
    if ("post" in s) {
      const { body, ...meta } = s.post;
      if (meta.cover) assets.add(meta.cover);
      posts.push({
        ...meta,
        html: r.html,
        titleId: r.titleId,
        toc: r.toc,
        minutes: Math.max(1, Math.round(body.split(/\s+/).length / 220)),
        edit: `${GH}/edit/main/${s.file}`,
        fresh: isFresh(meta),
      });
      continue;
    }
    const d = s.doc;
    docs.push({
      ...d,
      titleId: r.titleId,
      tagline: r.tagline,
      badges: r.badges,
      html: r.html,
      toc: r.toc,
      title: r.title || d.label || path.posix.basename(s.file, ".md"),
      summary: short(plain(r.tagline) || r.lead),
      edit: `${GH}/edit/main/${s.file}`,
      updated: lastChanged(s.file),
    });
  }
  if (errors.length && BUILDING) throw new Error(`Docs: ${errors.length} problem(s) in the Markdown (bad links or front matter):\n${errors.join("\n")}`);
  return { docs, posts, assets: [...assets] };
}

let memo: ReturnType<typeof build> | undefined;

/*
 * Rendered once per build worker: the docs change only with a deploy. Throws when a link can't be resolved, which
 * fails the build.
 *
 * Next keeps every "use cache" value a page reads with that page, and a build worker sends all its pages back as one
 * string, which fails at 512 MB. All the docs' HTML is about 4 MB a page, so this isn't cached itself and isn't
 * exported: each function below caches only what its pages need.
 */
function rendered() {
  // a failed build isn't kept: the next call tries again
  return (memo ??= build().catch((e) => {
    memo = undefined;
    throw e;
  }));
}

/** Every published doc, without its text. */
export async function getDocs(): Promise<DocItem[]> {
  "use cache";
  cacheLife("max");
  return (await rendered()).docs.map((d) => {
    const item: Partial<Doc> = { ...d };
    for (const key of TEXT) delete item[key];
    return item as DocItem;
  });
}

/** One doc, with its text. */
export async function getDoc(url: string): Promise<Doc | undefined> {
  "use cache";
  cacheLife("max");
  return (await rendered()).docs.find((d) => d.url === url);
}

/** The posts this build shows, newest first, with their text. A page that only names a post reads POSTS (blog/posts.ts). */
export async function getPosts(): Promise<Post[]> {
  "use cache";
  cacheLife("max");
  return (await rendered()).posts;
}

/** One post, with its text. */
export async function getPost(slug: string): Promise<Post | undefined> {
  "use cache";
  cacheLife("max");
  return (await rendered()).posts.find((p) => p.slug === slug);
}

/** Whether the blog has a post new enough for the navigation's dot. */
export async function hasFreshPost(): Promise<boolean> {
  "use cache";
  cacheLife("max");
  return POSTS.some(isFresh);
}

/** A frame's guides, as its page lists them, and how many research notes it has. */
export async function frameDocs(id: string) {
  "use cache";
  cacheLife("max");
  const own = (await rendered()).docs.filter((d) => d.frame === id);
  return {
    guides: own
      .filter((d) => d.section !== "notes" && d.url !== `/docs/frames/${id}`)
      .map((d) => ({
        url: d.url,
        title: d.label ?? d.title,
        covers: d.toc.filter((t) => t.depth === 2).slice(0, 3).map((t) => t.text.replace(/\s*\(.*?\)/g, "")).join(", "),
      })),
    notes: own.filter((d) => d.section === "notes").length,
  };
}

/** Every image the docs and posts use, by repo path. */
export async function docAssets(): Promise<string[]> {
  "use cache";
  cacheLife("max");
  return (await rendered()).assets;
}
