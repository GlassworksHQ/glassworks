import { RATING_KEYS, STAGE_TEXT, type FrameDesign, type RatingKey, type Support } from "@glassworks/frame-card";

/*
 * The site's words for a frame's data. The data itself is each frame's `frame.json` in this repo
 * (src/lib/frames.ts); its types, the card's tags and the stage names come from
 * @glassworks/frame-card. What's here is how the site's tables and frame pages say it: the nine
 * install ratings, pane support, and the difficulty legend. "unknown" always reads "Not checked".
 */

export type { RatingKey, Support };

// Kiln groups devices by installation recipe. On the site, distinguish a
// verified installation from a community report even when both use the same APK.
export function hardwareTier(f: Pick<FrameDesign, "id" | "kind" | "tested">) {
  if (f.id === "generic-android") return null;
  if (f.kind === "tested" && f.tested?.by === "glassworks") return "device";
  return f.kind;
}

export const deviceTier = {
  full: "Full device frame",
  device: "Frame",
  tested: "Tested",
} satisfies Record<FrameDesign["kind"], string>;

export function tierLabel(f: Pick<FrameDesign, "id" | "kind" | "tested">) {
  const tier = hardwareTier(f);
  return tier ? deviceTier[tier] : "Android app";
}

/** Installable, or runs, now: a frame's stage or a pane's support that is alpha, beta or stable (frame-card's, one copy). */
export { ships } from "@glassworks/frame-card";

/*
 * What installing does to a device, rated on fixed scales so devices compare at a
 * glance. Every device has every field; "unknown" shows as "Not checked".
 */
export const ratingFields = {
  difficulty: {
    label: "Difficulty",
    options: {
      preinstalled: "Pre-installed",
      easy: "Easy",
      medium: "Medium",
      hard: "Hard",
    },
  },
  reversible: {
    label: "Reversible",
    options: { yes: "Yes", partly: "Partly", no: "No" },
  },
  modifiesAndroid: {
    label: "Modifies Android",
    options: { yes: "Yes", no: "No" },
  },
  root: {
    label: "System access",
    options: {
      required: "Handled by Kiln",
      yes: "Handled by Kiln",
      already: "Already enabled",
      none: "Not needed",
    },
  },
  opensDevice: { label: "Opens the device", options: { yes: "Yes", no: "No" } },
  vendorApps: {
    label: "Vendor apps",
    options: {
      kept: "Kept",
      disabled: "Disabled",
      partly: "Partly stopped",
      removed: "Removed",
    },
  },
  wipes: { label: "Wipes the device", options: { yes: "Yes", no: "No" } },
  backup: {
    label: "Backup",
    options: {
      automatic: "Automatic",
      manual: "Manual",
      none: "Not needed",
      unavailable: "Not possible",
      planned: "Planned",
    },
  },
  updates: {
    label: "Updates",
    options: {
      ha: "Through Home Assistant",
      manual: "Manual",
      planned: "Planned",
    },
  },
} as const;

export const ratingKeys = RATING_KEYS;

export const difficultyHelp: { name: string; means: string }[] = [
  { name: "Pre-installed", means: "The device ships with Glassworks." },
  {
    name: "Easy",
    means: "Install from the browser or as an app. The device stays closed.",
  },
  {
    name: "Medium",
    means: "You open the device, for a screw or a hidden button. No soldering.",
  },
  { name: "Hard", means: "Soldering, test pads or a UART adapter." },
];

/** Only answers worth a warning get colour: a harder install, or one you can't fully undo. */
export type Severity = "caution" | "warn" | undefined;

export function severity(key: RatingKey, value: string): Severity {
  if (key === "difficulty")
    return value === "hard"
      ? "warn"
      : value === "medium"
        ? "caution"
        : undefined;
  if (key === "reversible")
    return value === "no" ? "warn" : value === "partly" ? "caution" : undefined;
  if (key === "wipes") return value === "yes" ? "warn" : undefined;
  if (key === "backup") return value === "unavailable" ? "warn" : undefined;
  return undefined;
}

export function ratingText(key: RatingKey, value: string) {
  if (value === "unknown") return "Not checked";
  return (ratingFields[key].options as Record<string, string>)[value] ?? value;
}

export const supportText: Record<Support, string> = {
  development: "In development",
  alpha: "Alpha",
  beta: "Beta",
  stable: "Stable",
  planned: "Planned",
  depends: "Depends",
  unknown: "Not checked",
  no: "No",
};

/* ---------- titles and descriptions for search and link previews (src/lib/seo.ts) ---------- */

/** "Wake word and voice overlay." → "wake word and voice overlay"; leaves "CPU, …" and "BLE …" alone. */
const inline = (t: string) => {
  const s = t.replace(/\.\s*$/, "");
  return /^[A-Z][a-z]/.test(s) ? s.charAt(0).toLowerCase() + s.slice(1) : s;
};

/** Search titles stay under about 60 characters with " · Glassworks" (13) added. */
const TITLE_MAX = 47;

export function frameSeo(f: Pick<FrameDesign, "name" | "status" | "summary">) {
  return {
    title: `${f.name} as a Home Assistant panel`,
    description: `${f.name} as an open Home Assistant wall panel with Glassworks (${STAGE_TEXT[f.status].toLowerCase()}). ${f.summary}`,
  };
}

/**
 * A pane: "Assist pane: wake word and voice overlay". When what it does is too long for a search
 * title, "Bluetooth proxy pane for Home Assistant panels". `frameName` marks a frame pane.
 */
export function paneSeo(p: { name: string; does: string; requires: string }, frameName?: string) {
  const short = `${p.name} pane: ${inline(p.does)}`;
  // "A microphone and a speaker" → "Needs a microphone and a speaker."; "Bluetooth LE" stays as it is
  const needs =
    p.requires === "Nothing special" ? "Runs on any panel." : `Needs ${p.requires.replace(/^(A|An|The) /, (a) => a.toLowerCase())}.`;
  return {
    title: short.length <= TITLE_MAX ? short : `${p.name} pane for Home Assistant panels`,
    description: frameName
      ? `${p.does} Runs only on the ${frameName}.`
      : `${p.does} ${needs} A Glassworks pane for Home Assistant panels.`,
  };
}
