/**
 * The frame catalog card, for the repository's README: every frame in frames/, grouped by kind, each
 * with its face, its name, its line and its status. The site serves it at /frames/catalog-on-dark.svg
 * and -on-light.svg, worked out from the frames' frame.json files at build time
 * (src/app/(site)/frames/catalog-on-*.svg), so the README links the card and never lists a frame or
 * a status by hand: a new frame, or a frame that changes stage, shows up with the next deploy.
 *
 * The rows come in ready to draw (src/lib/frameCatalog.ts words them from frame-card), so this file
 * only lays them out.
 */
import { markIcon } from "./banner.mjs";
import { field, svg } from "./draw.mjs";
import { faceThumb, splitName } from "./frame.mjs";
import { statusMarker } from "./status.mjs";
import { measure, text } from "./text.mjs";

export const CATALOG_W = 760;
const PAD = 24;
const HEAD = 58; // the header, down to the first section
const SECTION = 30; // a section's label, down to its first row
const ROW = 58;
const GAP = 10; // after a section's last row
const THUMB = { w: 76, h: 40 };
const TX = PAD + THUMB.w + 18; // where the words start
const CAPS = { font: "medium", size: 9.5, ls: 1.5 };
const CAPS_B = { font: "semibold", size: 9.5, ls: 1.5 };
const NAME = { size: 14.5, ls: -0.2 };
const LINE = { size: 11.5 };

/**
 * @param t a theme from draw.mjs
 * @param {{ title: string, rows: { id: string, name: string, brand?: string, line: string, status: string,
 *   stage: string, model: object }[] }[]} sections  `stage` is the status in the card's words (STABLE, BETA)
 */
export function frameCatalog(t, sections) {
  sections = sections.filter((s) => s.rows.length);
  if (!sections.length) throw new Error("the frame catalog has no frames");
  const H = HEAD + sections.reduce((h, s) => h + SECTION + s.rows.length * ROW + GAP, 0) + PAD - GAP;
  const right = CATALOG_W - PAD;

  let body =
    markIcon(t, PAD, 22, 14) +
    text("GLASSWORKS · FRAMES", { ...CAPS, x: PAD + 20, y: 33, fill: t.fa }) +
    text("glassworks.dev/frames", { font: "mono", size: 10.5, x: right, y: 33, fill: t.fa, anchor: "end" });

  let y = HEAD;
  for (const s of sections) {
    body += text(s.title.toUpperCase(), { ...CAPS, x: PAD, y: y + 12, fill: t.mu });
    y += SECTION;
    for (const r of s.rows) {
      const mid = y + ROW / 2;
      body += `<path d="M${PAD} ${y}H${right}" stroke="${t.edge}" stroke-width=".8"/>`;
      body += faceThumb(t, r.model, PAD, mid - THUMB.h / 2, THUMB.w, THUMB.h);

      const marker = statusMarker(t, r.status, 0, mid);
      const sw = marker.w + measure(r.stage, CAPS_B);
      const sx = right - sw;
      body += statusMarker(t, r.status, sx, mid).svg + text(r.stage, { ...CAPS_B, x: sx + marker.w, y: mid + 3.5, fill: t.fg });

      const [a, b] = splitName(r);
      const aw = measure(a, { font: b ? "light" : "semibold", ...NAME });
      const words = TX + Math.max(aw + (b ? 5 + measure(b, { font: "semibold", ...NAME }) : 0), measure(r.line, LINE));
      if (words > sx - 16) throw new Error(`${r.id}: its name or line runs into its status on the frame catalog card; shorten it`);
      body += text(a, { font: b ? "light" : "semibold", ...NAME, x: TX, y: mid - 3, fill: t.fg });
      if (b) body += text(b, { font: "semibold", ...NAME, x: TX + aw + 5, y: mid - 3, fill: t.fg });
      body += text(r.line, { ...LINE, x: TX, y: mid + 15, fill: t.mu });
      y += ROW;
    }
    y += GAP;
  }

  const label = `Glassworks frames: ${sections.flatMap((s) => s.rows.map((r) => `${r.name} (${r.stage.toLowerCase()})`)).join(", ")}`;
  return svg(CATALOG_W, H, label, field(CATALOG_W, H, t, 16, body, { haze: "haze" }), t);
}
