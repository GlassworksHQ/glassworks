import { describe, expect, it } from "vitest";
import { TASK_NAME, TASKS, clarityFor, frameGradeSummary, measured, taskFactor, vitroFor, vitroSummary, type ClaritySummary } from "./clarity";
import { frameById } from "./frames";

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

  it("keeps the published web measurements when the protocol changes", () => {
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
    expect(vitroFor({ id: "aqara-s1-plus", engines })?.state).toBe("re-measure");
    expect(vitroFor({ id: "generic-android", engines })?.state).toBe("none");
    // the web grade is still the top-level copy's
    const web = clarityFor("aqara-s1-plus");
    expect(web.state !== "none" && (web.summary.engine ?? "web")).toBe("web");
  });

  it("requires a new visible playback run for both engines on the launch frames", () => {
    for (const id of ["aqara-s1-plus", "shelly-wall-display-xl", "google-pixel-tablet", "lululemon-mirror"]) {
      expect(clarityFor(id).state, `${id} web`).toBe("re-measure");
      const frame = frameById(id);
      expect(frame, id).toBeDefined();
      expect(vitroFor(frame!)?.state, `${id} Vitro`).toBe("re-measure");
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

  it("words the more-info dialog from its own runs, never another task's", () => {
    const page = { updates: { latency_p95_ms: 1500 }, dialog: { runs: [{ n: 3, failed: 0, settled_ms: 320 }, { n: 3, failed: 0, settled_ms: 340 }, { n: 3, failed: 0, settled_ms: 310 }] } };
    expect(measured(page, "dialog")).toBe("settled in 320 ms");
    expect(measured({ dialog: { settled_ms: null, runs: [{ n: 3, failed: 2, settled_ms: null }] } }, "dialog")).toBe("didn't settle");
  });
});
