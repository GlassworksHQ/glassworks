import { readFileSync } from "node:fs";
import path from "node:path";
import { REPO } from "@/lib/docs/sources";
import { ALL_POSTS, POSTS } from "@/lib/blog/posts";
import { tileImage } from "@/lib/ogTile";

/* Use the hero for link previews when available. Coverless posts share the fallback tile with the blog. */
export function generateStaticParams() {
  // every folder, so the route has at least one page; a draft this build hides renders the 404
  return ALL_POSTS.map((p) => ({ slug: p.slug }));
}

export async function GET(_req: Request, { params }: RouteContext<"/blog/[slug]/card.png">) {
  const { slug } = await params;
  const p = POSTS.find((x) => x.slug === slug);
  if (!p) return new Response("Not found", { status: 404 });
  if (p.cover) {
    const png = path.join(/* turbopackIgnore: true */ REPO, path.dirname(p.cover), "card.png");
    return new Response(new Uint8Array(readFileSync(png)), { headers: { "Content-Type": "image/png" } });
  }
  return tileImage({ label: p.draft ? "Blog · Draft" : "Blog", name: p.title, line: p.summary });
}
