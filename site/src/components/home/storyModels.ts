import type { FrameModel } from "@glassworks/frame-card";

/*
 * A made-up device for the home page's story (MorphStory), drawn by the same @glassworks/frame-card model as
 * the real frames. It is an illustration, not a frame: no frames/<id>/design/frame.json, and nothing lists it.
 * Sizes in mm, as in frame.json's `model` (frames/README.md).
 */

/*
 * Each one follows the page's theme, as the Pixel Tablet does: chalk on a light page, graphite with a
 * black glass front on a dark one (the model's `dark` look, drawn as CSS light-dark()).
 */
const chalk = { dark: "#c5c8ce", light: "#f6f7f9" };
const night = { face: "#07080b", sides: { dark: "#1b1d22", light: "#4a4e57" } };
const look = { sides: chalk, face: "#f1f2f4", dark: night };

/** A wide display on a fabric speaker base, on a kitchen counter */
export const WIDE_DISPLAY: FrameModel = {
  body: { shape: "rect", width: 220, height: 120, depth: 10, radius: 7 },
  bezel: 6,
  screen: { radius: 2 },
  ...look,
  finish: "glass",
  mount: "desk",
  lean: 12,
  parts: [{ kind: "dock", width: 150, depth: 62, height: 72, gap: 4, sides: { dark: "#b9bcc2", light: "#e9ebee" }, dark: { sides: { dark: "#2a2c31", light: "#5b5f68" } } }],
};
