import { artworkBytes } from "@/lib/community";
import { shardById, shards } from "@/lib/shards";

/* The official shard's 480×204 card artwork, /shards/<id>/art.webp: served directly from core's resources so panels can
 * show artwork for newly published official shards without waiting for an app release. */
export function generateStaticParams() {
  return shards.filter((s) => artworkBytes(s.id) !== undefined).map((s) => ({ id: s.id }));
}

export async function GET(_req: Request, { params }: RouteContext<"/shards/[id]/art.webp">) {
  const { id } = await params;
  const shard = shardById(id);
  const body = shard ? artworkBytes(shard.id) : undefined;
  if (!body) return new Response("Not found", { status: 404 });
  return new Response(Buffer.from(body), {
    headers: {
      "content-type": "image/webp",
      "cache-control": "public, max-age=86400, stale-while-revalidate=604800",
      "access-control-allow-origin": "*",
    },
  });
}
