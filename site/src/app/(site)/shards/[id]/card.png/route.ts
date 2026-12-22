import { tileImage } from "@/lib/ogTile";
import { shardById, shardLine, shards } from "@/lib/shards";

/* The shard's link preview, /shards/<id>/card.png: the Glass Tile with its name, made at build time. */
export function generateStaticParams() {
  return shards.map((s) => ({ id: s.id }));
}

export async function GET(_req: Request, { params }: RouteContext<"/shards/[id]/card.png">) {
  const { id } = await params;
  const x = shardById(id);
  if (!x) return new Response("Not found", { status: 404 });
  return tileImage({ label: "Shard", name: x.name, line: shardLine("en", id) });
}
