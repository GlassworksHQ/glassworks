import { readFileSync } from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { gradeSummary, limits } from "../../../tools/perf/grade";
import { PAGES, TASK_NAME, TASKS, clarityFor, frameGradeSummary, goal, lostDecides, measured, rubric, taskFactor, vitroFor, vitroSummary, type ClaritySummary, type Page } from "./clarity";
import { frameById, frames } from "./frames";

describe("frameGradeSummary", () => {
  const web = { schema: "glassworks.perf-summary/3", frame: { id: "x", name: "X" } } as unknown as ClaritySummary;

  it("keeps the web engine's summary, with or without an engine field", () => {
    expect(frameGradeSummary(web)).toBe(web);
    const said = { ...web, engine: "web" };
    expect(frameGradeSummary(said)).toBe(said);
  });

  it("never shows another engine's summary as the frame's grade", () => {
    expect(frameGradeSummary({ ...web, engine: "vitro" })).toBeNull();
    expect(frameGradeSummary(null)).toBeNull();
  });

  it("leaves the published frames' grades as they are", () => {
    // The S1's clarity.json is the web engine's: still graded.
    expect(clarityFor("aqara-s1-plus").state).not.toBe("none");
  });
});

describe("Vitro's grade", () => {
  const web = { schema: "glassworks.perf-summary/3", frame: { id: "x", name: "X" } } as unknown as ClaritySummary;

  it("reads only a summary that says it measured Vitro", () => {
    expect(vitroSummary({ ...web, engine: "vitro" })?.engine).toBe("vitro");
    expect(vitroSummary(web)).toBeNull();
    expect(vitroSummary({ ...web, engine: "web" })).toBeNull();
  });

  it("is kept off the site while frame.json says published: false", () => {
    expect(vitroFor({ id: "aqara-s1-plus", engines: [{ id: "web", default: true }, { id: "vitro", maturity: "labs", published: false }] })).toBeNull();
    expect(vitroFor({ id: "aqara-s1-plus", engines: [{ id: "web", default: true }] })).toBeNull();
  });

  it("is shown once published, from the frame's vitro/ folder; a frame without a run says not measured", () => {
    const engines = [{ id: "web" as const, default: true as const }, { id: "vitro" as const, maturity: "labs" as const }];
    expect(vitroFor({ id: "aqara-s1-plus", engines })?.state).toBe("graded");
    expect(vitroFor({ id: "generic-android", engines })?.state).toBe("none");
    // the web grade is still the top-level copy's
    const web = clarityFor("aqara-s1-plus");
    expect(web.state === "graded" ? web.summary.engine : undefined).toBeUndefined();
  });

  it("shows the launch frames' published grades, web and Vitro, from their frame.json", () => {
    const letter = (c: ReturnType<typeof clarityFor> | null) => (c?.state === "graded" ? c.grade.grade : c?.state);
    const want: [string, string, string][] = [
      ["aqara-s1-plus", "D", "A+"],
      ["shelly-wall-display-xl", "D", "A+"],
      ["shelly-wall-display-x2i", "D", "A+"],
      ["dahua-vth5341g", "none", "A"],
      ["sonoff-nspanel-pro-120", "none", "C"],
      ["google-pixel-tablet", "B", "A+"],
      ["lululemon-mirror", "E", "B"],
    ];
    for (const [id, web, vitro] of want) {
      expect(letter(clarityFor(id)), `${id} web`).toBe(web);
      const frame = frameById(id);
      expect(frame, id).toBeDefined();
      expect(letter(vitroFor(frame!)), `${id} Vitro`).toBe(vitro);
    }
  });

  it("compares a task as a factor, scroll by frames and the rest by time", () => {
    expect(taskFactor("tap", 400, 100)).toBe(4);
    expect(taskFactor("scroll", 4, 60)).toBe(15);
    expect(taskFactor("tap", null, 100)).toBeNull();
  });
});

describe("tasks", () => {
  it("names every task the rubric grades", () => {
    for (const t of TASKS) expect(TASK_NAME[t], t).toBeTruthy();
  });

  it("words sensors' numbers and what switches apart, once the runs time them so", () => {
    const run = { latency_p95_ms: 240, numbers_p95_ms: 240, switches_p95_ms: 60 };
    expect(measured({ updates: { latency_p95_ms: 240, runs: [run, run, run] } }, "updates")).toBe("switches in 60 ms, sensors' numbers in 240 ms");
    expect(measured({ updates: { latency_p95_ms: 98.8, runs: [{ latency_p95_ms: 98.8 }] } }, "updates")).toBe("99 ms");
  });

  it("words the more-info dialog from its own runs, never another task's", () => {
    const page = { updates: { latency_p95_ms: 1500 }, dialog: { runs: [{ n: 3, failed: 0, settled_ms: 320 }, { n: 3, failed: 0, settled_ms: 340 }, { n: 3, failed: 0, settled_ms: 310 }] } };
    expect(measured(page, "dialog")).toBe("settled in 320 ms");
    expect(measured({ dialog: { settled_ms: null, runs: [{ n: 3, failed: 2, settled_ms: null }] } }, "dialog")).toBe("didn't settle");
  });
});

describe("what holds a grade back", () => {
  const smooth = { p95_ms: 16, jank_pct: 0, frozen_pct: 0, fps: 60, n: 100 };
  /** One run of every task on a page, at its best */
  const best = () => ({
    inp_ms: 50,
    open_ms: 400,
    blocking_ms: 0,
    scroll: { ...smooth },
    updates: { latency_n: 20, latency_p95_ms: 50, numbers_p95_ms: 50, switches_p95_ms: 50, frames: { ...smooth } },
    camera: { first_frame_ms: 500, shown_pct: 100, max_gap_ms: 100, stall_total_ms: 0 },
    dialog: { n: 3, failed: 0, settled_ms: 200 as number | null, frames: { ...smooth } },
  });
  type Run = ReturnType<typeof best>;
  const page = ({ scroll, updates, camera, dialog, ...rest }: Run): Page => ({
    ...rest,
    scroll: { runs: [scroll, scroll, scroll] },
    updates: { runs: [updates, updates, updates] },
    camera: { runs: [camera, camera, camera] },
    dialog: { runs: [dialog, dialog, dialog] },
  });

  /** What a task is judged by: its own metric, or every limit its levels set (a frames band is three). */
  const FRAMES = Object.keys(rubric.metrics).filter((m) => m.startsWith("frame_"));
  const measurements = Object.entries(rubric.grade.tasks).flatMap(([task, key]) => {
    if (key in rubric.metrics) return [`${task}.${key}`];
    const levels = (rubric.grade as unknown as Record<string, Record<string, unknown>[]>)[key];
    const bars = levels.flatMap((l) => Object.keys(l).filter((k) => k !== "level" && !k.startsWith("_")));
    return [...new Set(bars.flatMap((b) => (b === "frames_band" ? FRAMES : [b])))].map((b) => `${task}.${b}`);
  });

  /** Makes only that measurement fail, and how its text says where it is now */
  const fail: Record<string, [(r: Run) => void, string]> = {
    "tap.inp_ms": [(r) => (r.inp_ms = 7000), "7 s"],
    "load.load_ms": [(r) => (r.open_ms = 7000), "7 s"],
    "blocking.blocking_ms": [(r) => (r.blocking_ms = 7000), "7 s"],
    "scroll.frame_p95_ms": [(r) => (r.scroll.p95_ms = 30), "30 ms"],
    "scroll.frame_jank_pct": [(r) => (r.scroll.jank_pct = 23), "23% late"],
    "scroll.frame_frozen_pct": [(r) => (r.scroll.frozen_pct = 3), "3% frozen"],
    // 60 fps frames pass premium whatever the average, so they fail with it, within the next level's bar
    "scroll.fps_min": [(r) => Object.assign(r.scroll, { fps: 7, p95_ms: 30 }), "7 fps"],
    "scroll.p95_max_ms": [(r) => (r.scroll.p95_ms = 400), "400 ms"],
    "updates.latency_p95_max_ms": [(r) => (r.updates.switches_p95_ms = 7000), "7 s"],
    "updates.numbers_p95_max_ms": [(r) => (r.updates.numbers_p95_ms = 7000), "7 s"],
    "updates.frame_p95_ms": [(r) => (r.updates.frames.p95_ms = 30), "30 ms"],
    "updates.frame_jank_pct": [(r) => (r.updates.frames.jank_pct = 23), "23% late"],
    "updates.frame_frozen_pct": [(r) => (r.updates.frames.frozen_pct = 3), "3% frozen"],
    "camera.first_frame_max_ms": [(r) => (r.camera.first_frame_ms = 7000), "7 s"],
    "camera.shown_min_pct": [(r) => (r.camera.shown_pct = 12), "12% shown"],
    "camera.max_gap_max_ms": [(r) => (r.camera.max_gap_ms = 700), "a gap of 700 ms"],
    // stalls are gaps, so the longest gap fails with them
    "camera.stall_total_max_ms": [(r) => Object.assign(r.camera, { max_gap_ms: 7000, stall_total_ms: 7000 }), "7 s"],
    "dialog.settled_max_ms": [(r) => (r.dialog.settled_ms = 7000), "7 s"],
    "dialog.frame_p95_ms": [(r) => (r.dialog.frames.p95_ms = 30), "30 ms"],
    "dialog.frame_jank_pct": [(r) => (r.dialog.frames.jank_pct = 23), "23% late"],
    "dialog.frame_frozen_pct": [(r) => (r.dialog.frames.frozen_pct = 3), "3% frozen"],
  };

  /** The levels the task keeps heavy from, by grade.ts itself */
  const heldFrom = (p: Page, task: string) => {
    const g = gradeSummary({ clarity: rubric.clarity, protocol_version: rubric.protocol_version, measured_on: "2026-12-31", restart_ms: 1000, pages: Object.fromEntries(PAGES.map((n) => [n, p])) }, rubric);
    expect(g.status).toBe("graded");
    return rubric.grade.levels.map((l) => l.level).filter((l) => limits(g.bands!.heavy, l, rubric).includes(task));
  };

  it("knows every measurement in the rubric", () => {
    expect(Object.keys(fail).sort()).toEqual([...measurements].sort());
    // the restart isn't a task: it caps the letter, and the facts under the table say so
    expect(Object.keys(rubric.metrics).filter((m) => !measurements.some((x) => x.endsWith(`.${m}`)))).toEqual(["start_ms"]);
  });

  it.each(measurements)("says what %s needs, at every level it fails", (name) => {
    const [task] = name.split(".");
    const run = best();
    expect(heldFrom(page(run), task)).toEqual([]);
    fail[name][0](run);
    const held = heldFrom(page(run), task);
    expect(held.length).toBeGreaterThan(0);
    const now = held.map((level) => {
      const text = goal(task, level, page(run));
      expect(text, `${name} for ${level}`).not.toBeNull();
      expect(text!.want, `${name} for ${level}`).toMatch(/\d|no frozen frames/);
      expect(text!.now, `${name} for ${level}`).toMatch(/\d/);
      return text!.now;
    });
    // a level may judge by another measurement (premium has no fps bar), but one of them says this one's value
    expect(now.join("; ")).toContain(fail[name][1]);
  });

  it("has a text for a task that wasn't measured", () => {
    for (const task of TASKS) for (const { level } of rubric.grade.levels) expect(goal(task, level, {})?.now, `${task} for ${level}`).toBe("not measured");
  });

  it("says in how many runs a dialog didn't settle, and the level's own time", () => {
    const bad = { n: 3, failed: 1, settled_ms: null };
    const ok = best().dialog;
    expect(goal("dialog", "fluid", { dialog: { runs: [bad, ok, bad] } })).toEqual({ want: "every dialog settled within 2 s", now: "didn't settle in 2 of 3 runs" });
    expect(goal("dialog", "good", { dialog: { runs: [{ timed_out: true }, { lost: true }, ok] } })?.now).toBe("didn't settle in 2 of 3 runs");
    const slow = { ...ok, settled_ms: 1028 };
    expect(goal("dialog", "good", { dialog: { runs: [slow, ok, slow] } })).toEqual({ want: "every dialog settled within 1 s", now: "1.028 s" });
  });

  it("says the Dahua's dialogs open too unevenly for A+, not too slowly", () => {
    const c = clarityFor("dahua-vth5341g", "vitro");
    if (c.state !== "graded") throw new Error(c.state);
    expect(c.grade.limits).toEqual([{ page: "heavy", needs: "premium", tasks: ["dialog"] }]);
    expect(goal("dialog", "premium", c.summary.pages!.heavy)).toEqual({
      want: "dialogs opened at a steady 60 fps: every frame within 17 ms, no more than 5% of frames late",
      now: "1 in 20 frames takes 32 ms or more, 5.4% late",
    });
  });

  it("has a text for everything that holds a published grade back", () => {
    for (const f of frames) for (const engine of ["web", "vitro"] as const) {
      const c = clarityFor(f.id, engine);
      if (c.state !== "graded") continue;
      for (const l of c.grade.limits ?? []) {
        const p = c.summary.pages?.[l.page];
        if (lostDecides(p)) continue; // the table says the page was lost
        for (const task of l.tasks) expect(goal(task, l.needs, p), `${f.id} ${engine} ${l.page} ${task}`).not.toBeNull();
      }
    }
  });

  it("matches the Shelly Wall Display XL README to its published web and Vitro clarity summaries", () => {
    const web = clarityFor("shelly-wall-display-xl");
    const vitro = clarityFor("shelly-wall-display-xl", "vitro");
    if (web.state !== "graded" || vitro.state !== "graded") throw new Error("expected graded XL summaries");
    const readme = readFileSync(path.resolve(process.cwd(), "../frames/shelly-wall-display-xl/README.md"), "utf8");
    const vitroDate = vitro.summary.measured_on;
    const vitroVer = vitro.summary.app_version;
    expect(vitroDate).toBeTruthy();
    expect(vitroVer).toBeTruthy();
    expect(readme).toContain(`Clarity v1: web ${web.grade.grade}, Vitro ${vitro.grade.grade}`);
    expect(readme).toContain(vitroDate!);
    expect(readme).toContain(vitroVer!);
  });
});
