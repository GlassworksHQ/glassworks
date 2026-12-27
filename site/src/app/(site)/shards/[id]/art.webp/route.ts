import fs from "node:fs";
import { artworkFile } from "@/lib/community";
import { shardById, shards } from "@/lib/shards";

/* The official shard's 480×204 card artwork, /shards/<id>/art.webp: served directly from core's resources so panels can
 * show artwork for newly published official shards without waiting for an app release. */
export function generateStaticParams() {
  return shards.filter((s) => fs.existsSync(artworkFile(s.id))).map((s) => ({ id: s.id }));
}

export async function GET(_req: Request, { params }: RouteContext<"/shards/[id]/art.webp">) {
  const { id } = await params;
  if (!shardById(id)) return new Response("Not found", { status: 404 });
  const file = artworkFile(id);
  if (!fs.existsSync(file)) return new Response("Not found", { status: 404 });
  return new Response(fs.readFileSync(file), {
    headers: {
      "content-type": "image/webp",
      "cache-control": "public, max-age=86400, stale-while-revalidate=604800",
      "access-control-allow-origin": "*",
    },
  });
}
