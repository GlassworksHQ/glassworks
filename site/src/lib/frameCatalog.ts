import { FRAME_KINDS, KIND_TEXT, STAGE_TEXT, testedText, type FrameDesign } from "@glassworks/frame-card";
import { frameCatalog } from "../../scripts/brand/catalog.mjs";
import { THEMES } from "../../scripts/brand/draw.mjs";
import { frames } from "./frames";

/*
 * The frame catalog card for the repository's README (scripts/brand/catalog.mjs), worked out from every
 * frame.json at build time and served at /frames/catalog-on-dark.svg and -on-light.svg. The README
 * links it and lists no frame by hand, so a new frame or a change of stage reaches it with the deploy.
 */

/** A frame's line on the card: a tested device says who tested it, any other its banner's tagline. */
export const catalogLine = (f: FrameDesign) => (f.kind === "tested" && f.tested ? testedText(f.tested) : (f.tagline ?? f.summary));

/** The card's sections: full frames, device frames, tested devices, each in the catalog's order (stage, then name). */
export const catalogSections = (all: FrameDesign[] = frames) =>
  FRAME_KINDS.map((kind) => ({
    title: `${KIND_TEXT[kind]}s`,
    rows: all
      .filter((f) => f.kind === kind)
      .map((f) => ({ id: f.id, name: f.name, brand: f.brand, line: catalogLine(f), status: f.status, stage: STAGE_TEXT[f.status].toUpperCase(), model: f.model })),
  }));

export const frameCatalogSvg = (theme: "dark" | "light", all: FrameDesign[] = frames): string => frameCatalog(THEMES[theme], catalogSections(all));
