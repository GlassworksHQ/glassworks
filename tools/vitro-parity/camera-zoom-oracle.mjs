#!/usr/bin/env node
// Run the pinned player's actual zoom-pan.ts under Node 24. Pass --check to compare the fixture.
import { haReady, haImport, PIN, writeFixture } from "./lib/hasource.mjs";

const source = "src/components/camera/zoom-pan.ts";
haReady([source]);
const { fitPicture, zoomAtPoint, panBy, refitZoomPan, visiblePart, ZOOM_PAN_IDENTITY } = await haImport(source);
const box = ([width, height, w, h]) => fitPicture({ width, height }, { width: w, height: h });
const rows = [];
for (const size of [[960, 260, 800, 600], [720, 405, 0, 0], [400, 600, 1920, 1080]]) {
  let viewport = box(size);
  let zoom = ZOOM_PAN_IDENTITY;
  const steps = [];
  for (const op of [["zoom", 2, 130, 85], ["pan", 50, -72], ["zoom", 8, 280, 190],
    ["pan", -2300, 2400], ["refit", 721, 421, 1280, 720], ["zoom", 0.8, 80, 365]]) {
    const [type, a, b, c] = op;
    if (type === "refit") {
      const next = box(op.slice(1));
      zoom = refitZoomPan(zoom, viewport, next);
      viewport = next;
    } else if (type === "pan") {
      zoom = panBy(zoom, a, b, viewport);
    } else {
      zoom = zoomAtPoint(zoom, a, { x: b, y: c }, viewport);
    }
    const part = visiblePart(zoom, viewport);
    steps.push({ op, transform: [zoom.scale, zoom.x, zoom.y], area: [part.x, part.y, part.width, part.height] });
  }
  rows.push({ size, steps });
}
writeFixture("camera-zoom.json", JSON.stringify(rows, null, 2) + "\n", `HA ${PIN} camera zoom`);
