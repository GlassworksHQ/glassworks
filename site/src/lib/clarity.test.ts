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
