import type { T } from "@/i18n/text";
import { RATING_KEYS, type FrameDesign, type FrameTested, type RatingKey, type Support } from "@glassworks/frame-card";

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

/** The device's kind as a page names it: "Full device frame", "Tested"; Generic Android is the app itself. */
export const tierLabel = (t: T, f: Pick<FrameDesign, "id" | "kind" | "tested">) => t(`tier.${hardwareTier(f) ?? "app"}`);

/** Who tested a tested device, and on what: "Tested by the community on LineageOS". */
export const testedLine = (t: T, by: FrameTested) => t(`card.tested.${by.by}`, { os: by.os === "stock" ? t("card.stock") : by.os });

/** Installable, or runs, now: a frame's stage or a pane's support that is alpha, beta or stable (frame-card's, one copy). */
export { ships } from "@glassworks/frame-card";

/** The install ratings, in the order pages list them. Every device has every field; "unknown" shows as "Not checked". */
export const ratingKeys = RATING_KEYS;

/** The answers to "Difficulty", easiest first, each with a line that explains it (`rating.difficulty.easy.means`). */
export const difficulties = ["preinstalled", "easy", "medium", "hard"] as const;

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

export const ratingText = (t: T, key: RatingKey, value: string) => t(value === "unknown" ? "support.unknown" : `rating.${key}.${value}`);

/** English, for the pages that are in English only; the others say `support.*` from the site's catalog. */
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

export function frameSeo(t: T, lang: string, f: Pick<FrameDesign, "name" | "status" | "summary">) {
  return {
    title: t("frame.seo.title", { name: f.name }),
    description: t("frame.seo.description", { name: f.name, stage: lang === "en" ? t(`support.${f.status}`).toLowerCase() : t(`support.${f.status}`), summary: f.summary }),
  };
}

/**
 * A pane: "Assist pane: wake word and voice overlay". When what it does is too long for a search
 * title, "Bluetooth proxy pane for Home Assistant panels". `frameName` marks a frame pane; `needs` is its sentence.
 */
export function paneSeo(t: T, lang: string, p: { name: string; does: string }, needs: string | undefined, frameName?: string) {
  const short = t("pane.seo.short", { name: p.name, does: lang === "en" ? inline(p.does) : p.does.replace(/\.\s*$/, "") });
  return {
    title: short.length <= TITLE_MAX ? short : t("pane.seo.title", { name: p.name }),
    description: frameName
      ? t("pane.seo.only", { does: p.does, frame: frameName })
      : t("pane.seo.description", { does: p.does, needs: needs ?? t("pane.seo.any") }),
  };
}
