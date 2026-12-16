import { clarityFor, ms, taskNumber, vitroFor, type Clarity } from "./clarity";
import { frames } from "./frames";
import manifest from "../../public/vitro-compat.json";

/*
 * The /vitro page's numbers. Each one is read from the repository at build time, never typed in:
 * the card counts from public/vitro-compat.json (which a test keeps equal to the engine's
 * VitroSupport.kt), the grades and measurements from the frames' committed Clarity summaries
 * (frames/<id>/clarity/{clarity.json, vitro/clarity.json}), the same files the frame pages grade.
 */

/** The cards Vitro draws itself from Home Assistant's own set. `iframe` has a native frame, but its page runs in an island. */
export const NATIVE_CORE_CARDS = manifest.nativeCoreTypes.filter((t) => t !== "iframe");
/** The HACS cards Vitro draws natively (Tier 2). */
export const NATIVE_HACS_CARDS = manifest.nativeHacsTypes;

/** The frame whose two runs tell the story: the Aqara S1 Plus, the panel Clarity graded first. */
export const STORY_FRAME = "aqara-s1-plus";

export type EngineFacts = {
  grade: string | null;
  /** idle PSS, every process of the app, in MB */
  ramMb: number;
  restartMs: number;
  /** the heavy dashboard, navigation to usable */
  usableMs: number;
  /** the heavy dashboard's live-change p95 */
  updatesMs: number;
  /** the heavy dashboard's page redraws per second while scrolling */
  scrollFps: number;
};

export type StoryFacts = { frame: string; web: EngineFacts; vitro: EngineFacts };

function facts(c: Clarity | null, where: string): EngineFacts {
  // A protocol change retires the letter. The two published runs still describe these measurements.
  if (c?.state !== "graded" && c?.state !== "re-measure") throw new Error(`/vitro: ${where} has no Clarity measurements`);
  const heavy = c.summary.pages?.heavy;
  const ram = c.summary.ram?.idle_app_pss_kb;
  const restart = (c.summary as { restart_ms?: number | null }).restart_ms;
  const usable = heavy?.usable_ms;
  const updates = taskNumber(heavy, "updates");
  const scroll = taskNumber(heavy, "scroll");
  if (ram == null || restart == null || usable == null || updates == null || scroll == null) {
    throw new Error(`/vitro: ${where}'s Clarity summary is missing idle RAM, restart, or a heavy-dashboard number`);
  }
  return { grade: c.state === "graded" ? c.grade.grade : null, ramMb: Math.round(ram / 1024), restartMs: restart, usableMs: usable, updatesMs: updates, scrollFps: +scroll.toFixed(1) };
}

/** The story frame's two engines side by side. Stops the build if either summary can't tell it. */
export function storyFacts(): StoryFacts {
  const f = frames.find((x) => x.id === STORY_FRAME);
  if (!f) throw new Error(`/vitro: frames/${STORY_FRAME} is missing`);
  return {
    frame: f.name,
    web: facts(clarityFor(f.id), `frames/${f.id} (web engine)`),
    vitro: facts(vitroFor(f), `frames/${f.id} (Vitro)`),
  };
}

/** "41.9 s", "50 ms": Clarity's own words for a time. */
export const timeText = ms;

/** How many times faster `to` is than `from`, in words: "17×". */
export const timesText = (from: number, to: number) => {
  const x = from / to;
  return `${x >= 10 ? Math.round(x) : +x.toFixed(1)}×`;
};
