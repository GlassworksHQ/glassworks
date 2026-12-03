import { svgResponse } from "@/lib/clarityBadge";
import { frameCatalogSvg } from "@/lib/frameCatalog";

/* Every frame and its status, for the repository's README, on light: worked out here, never listed there. */
export function GET() {
  return svgResponse(frameCatalogSvg("light"));
}
