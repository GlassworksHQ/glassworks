import { links } from "./links";

// Source of the snapshots in public/dashboards (see site/README.md).
export const themeRepo = `${links.org}/glassworks-theme/tree/323596f7197c9afc1d8224d959c45982b95bcbc4`;

export const dashboards = [
  {
    slug: "rooms",
    title: "Rooms",
    description: "Tap a bulb to switch a light, or open a room to dim it and adjust the heat, blinds and music.",
    screen: "Phones, tablets and wide panels",
    cards: "Built-in cards · Home Assistant 2026.12 or later",
    cover: "xl-home-dark",
    theme: "rooms-canvas-theme.yaml",
    artwork: "rooms",
  },
  {
    slug: "lake-house",
    title: "Lake House",
    description: "Tap a window to light up the house and its reflection. Watch the chimney smoke when the stove heats up.",
    screen: "Landscape tablets and panels around 3:2",
    cards: "Four HACS cards · No minimum HA version listed",
    cover: "dusk",
    theme: "lake-house-theme.yaml",
    artwork: "lakehouse",
  },
] as const;
