import { readCommunity, shardIndex } from "@/lib/community";

/** Every shard, official and community, for programs (docs/shards/marketplace.md, "The list, for programs"). */
export function GET() {
  return Response.json(shardIndex(readCommunity()), { headers: { "access-control-allow-origin": "*" } });
}
