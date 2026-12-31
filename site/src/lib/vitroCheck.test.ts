import { mkdtempSync, readFileSync, readdirSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, relative } from "node:path";
import { Worker } from "node:worker_threads";
import { rolldown } from "rolldown";
import { afterAll, beforeAll, describe, expect, it, vi } from "vitest";
import { CHECK_LIMITS, checkDashboard } from "./vitroCheck";
import { options, runCheck } from "./vitroCheckRun";
import { auditDashboard } from "./vitroCompat";
import { BROWSER_VIEWS } from "./vitroSummary";

const NATIVE = "views:\n  - title: Home\n    path: home\n    cards:\n      - type: tile\n        entity: light.kitchen\n";
const SECRET = "hunter2_do_not_repeat";

/** `depth` stacks, each holding the one before it ten times: a short text that describes 10^depth cards. */
const bomb = (depth: number) =>
  `x0: &a0\n  type: tile\n` +
  Array.from({ length: depth }, (_, i) => `x${i + 1}: &a${i + 1}\n  type: vertical-stack\n  cards:\n${`    - *a${i}\n`.repeat(10)}`).join("") +
  `views:\n  - title: Home\n    cards:\n      - *a${depth}\n`;

// the worker as the build makes it: one file
let dir: string;
let file: string;
beforeAll(async () => {
  dir = mkdtempSync(join(tmpdir(), "vitro-check-"));
  file = join(dir, "worker.mjs");
  const bundle = await rolldown({ input: join(__dirname, "vitroCheckWorker.ts"), platform: "node" });
  await bundle.write({ file, format: "esm" });
  await bundle.close();
});
afterAll(() => { rmSync(dir, { recursive: true, force: true }); });

const worker = (text: string) => new Worker(file, options(text));
const run = async (text: string, ms?: number) => {
  const { status, body } = await runCheck(text, { worker, ms });
  return { status, body: JSON.parse(body) as Record<string, unknown> };
};

describe("the online check's answer", () => {
  it("says what auditDashboard says, view by view", () => {
    const text = `views:
  - title: Home
    path: home
    cards:
      - type: tile
        entity: light.kitchen
      - type: custom:unknown-thing
  - title: Map
    cards:
      - type: map
        entities: [zone.home]
`;
    const { status, body } = checkDashboard(text);
    const audit = auditDashboard(text);
    expect(status).toBe(200);
    expect(body).toMatchObject({
      ok: true,
      verdict: "not_native",
      cards: { built_in: audit.totals.tier1, hacs: audit.totals.tier2, not_native: audit.totals.tier3 },
      views: [
        { name: "home", mode: "mixed", island_count: 1, islands: [{ where: audit.triggers[0].path, type: "custom:unknown-thing", why: audit.triggers[0].reasons.join("; ") }] },
        { name: "Map", mode: "frontend", island_count: 0, islands: [] },
      ],
    });
    expect((body.views as { fallback_reason?: string }[])[1].fallback_reason).toContain("map");
  });

  it("says who draws a view on panels that open 4, 6 or 12 browser views, and leaves `mode` as it was", () => {
    const view = (n: number, more = "") => `  - title: V${n}\n    cards:\n      - type: tile\n        entity: light.a\n${"      - type: custom:x\n".repeat(n)}${more}`;
    const { body } = checkDashboard(`views:\n${[0, 4, 5, 6, 7, 12, 13].map((n) => view(n)).join("")}${view(1, "      - type: map\n")}`);
    const views = body.views as { mode: string; island_count: number; mode_by_limit: Record<string, string> }[];
    expect(views.map((v) => [v.island_count, v.mode, ...["4", "6", "12"].map((limit) => v.mode_by_limit[limit])])).toEqual([
      [0, "native", "native", "native", "native"],
      [4, "mixed", "mixed", "mixed", "mixed"],
      [5, "mixed", "frontend", "mixed", "mixed"],
      [6, "mixed", "frontend", "mixed", "mixed"],
      [7, "mixed", "frontend", "frontend", "mixed"],
      [12, "mixed", "frontend", "frontend", "mixed"],
      [13, "mixed", "frontend", "frontend", "frontend"],
      [1, "frontend", "frontend", "frontend", "frontend"],
    ]);
    // the numbers a program reads are the engine's, which vitroSummary.test.ts holds BROWSER_VIEWS to
    expect(Object.keys(views[0].mode_by_limit).map(Number).sort((a, b) => a - b)).toEqual(Object.values(BROWSER_VIEWS));
    expect(checkDashboard("views:\n  - title: All\n    strategy:\n      type: original-states\n").body).toMatchObject({ views: [{ mode_by_limit: { 4: "unknown", 6: "unknown", 12: "unknown" } }] });
  });

  it("tells a native dashboard from one it can't be sure of", () => {
    expect(checkDashboard(NATIVE).body).toMatchObject({ verdict: "native", views: [{ mode: "native" }] });
    expect(checkDashboard(`${NATIVE}      - !include more.yaml\n`).body).toMatchObject({ verdict: "incomplete", views: [{ mode: "unknown", incomplete: true }], unchecked: [{ what: "!include more.yaml", line: 7 }] });
    expect(checkDashboard("views:\n  - title: All\n    strategy:\n      type: original-states\n").body).toMatchObject({ verdict: "check_on_panel", views: [{ mode: "unknown", check_on_panel: true }] });
  });

  it("doesn't fill in templates, and says how to export the finished dashboard", () => {
    const { status, body } = checkDashboard(`# lovelace_gen\nviews:\n{% for r in rooms %}\n  - title: ${SECRET}\n{% endfor %}\n`);
    expect(status).toBe(422);
    expect(body).toMatchObject({ code: "template", line: 1 });
    expect(body.export_command).toContain("lovelace/config");
  });

  it.each([
    ["an open quote", `views:\n  - title: "${SECRET}\n`, "invalid_yaml"],
    ["text that isn't a map", `views:\n  - a: 1\n${SECRET}\n`, "invalid_yaml"],
    ["an unknown alias", `views: *${SECRET}\n`, "invalid_yaml"],
    ["an alias in a flow list", `views: [*${SECRET}]\n`, "invalid_yaml"],
    ["no views", `${SECRET}: 1\n`, "not_a_dashboard"],
    ["broken JSON", `{"views": [{"${SECRET}": }`, "invalid_yaml"],
    ["a strategy", `strategy:\n  type: ${SECRET}\n`, "generated_dashboard"],
    ["a template", `{% set x = "${SECRET}" %}\nviews:\n  {% if %}\n`, "template"],
  ])("never repeats the dashboard in an error: %s", (_, text, code) => {
    const { status, body } = checkDashboard(text);
    expect(status).toBe(422);
    expect(body.code).toBe(code);
    expect(JSON.stringify(body)).not.toContain(SECRET);
  });

  const bytes = (body: unknown) => Buffer.byteLength(JSON.stringify(body));
  type View = { name: string; mode: string; island_count: number; islands: unknown[]; islands_truncated?: true };

  /** One card, `cards` times in a stack, in one view, `views` times: a few kB of YAML. */
  const multiplied = (cards: number, views: number, type: string, title: string) =>
    `card: &c\n  type: "custom:${type}"\nstack: &s\n  type: vertical-stack\n  title: "${title}"\n  cards:\n${"    - *c\n".repeat(cards)}` +
    `view: &v\n  title: "${title}"\n  cards:\n    - *s\nviews:\n${"  - *v\n".repeat(views)}`;

  it.each([
    ["plain text", "x"],
    ["letters of more than one byte", "\u6f22"],
    ["characters JSON escapes", "\\u0001"],
  ])("keeps the whole answer small when aliases multiply it: %s", (_, char) => {
    const text = multiplied(200, 100, char.repeat(377), char.repeat(400));
    const { status, body } = checkDashboard(text);
    expect(status).toBe(200);
    expect(bytes(body)).toBeLessThan(CHECK_LIMITS.answerBytes);
    // the counts stay true, and what is missing is said
    expect(body).toMatchObject({ verdict: "not_native", cards: { not_native: auditDashboard(text).totals.tier3 } });
    const views = body.views as View[];
    expect(views.length === 100 || body.views_truncated).toBe(true);
    for (const v of views) {
      expect(v).toMatchObject({ mode: "mixed", island_count: 200 });
      expect(v.islands_truncated).toBe(v.islands.length < 200 ? true : undefined);
    }
    expect(views.some((v) => v.islands_truncated)).toBe(true);
  });

  it("keeps the whole answer small with many tiny views", () => {
    const { body } = checkDashboard(`c: &c\n  type: custom:x\nv: &v\n  title: a\n  cards:\n    - *c\n    - *c\nviews:\n${"  - *v\n".repeat(20_000)}`);
    expect(bytes(body)).toBeLessThan(CHECK_LIMITS.answerBytes);
    expect(body).toMatchObject({ views_truncated: true, cards: { not_native: 40_000 } });
  });

  it("keeps the whole answer small with long warnings and parts that aren't there", () => {
    const long = "\u0001".repeat(380); // six bytes each in JSON
    const text = `views:\n  - title: "${"\\u0001".repeat(400)}"\n    cards:\n${"      - 1\n".repeat(2000)}${`      - !include ${long}.yaml\n`.repeat(2000)}`;
    const { body } = checkDashboard(text);
    expect(body).toMatchObject({ verdict: "incomplete", unchecked_truncated: true, warnings_truncated: true });
    expect(bytes(body)).toBeLessThan(CHECK_LIMITS.answerBytes);
  });

  it("answers a large dashboard completely", () => {
    // 30 views, each with 40 cards of which 20 need a browser view
    const text = `views:\n${Array.from({ length: 30 }, (_, v) => `  - title: Room ${v}\n    path: room-${v}\n    cards:\n${`      - type: tile\n        entity: light.lamp\n      - type: custom:some-card-nobody-draws\n`.repeat(20)}`).join("")}`;
    const { body } = checkDashboard(text);
    expect(JSON.stringify(body)).not.toContain("_truncated");
    expect((body.views as View[]).map((v) => v.islands.length)).toEqual(Array(30).fill(20));
  });
});

describe("limits", () => {
  it("checks a dashboard in its worker", async () => {
    expect(await run(NATIVE)).toEqual(checkDashboard(NATIVE));
  });

  it("stops an alias bomb when its time is up", async () => {
    const began = performance.now();
    expect(await run(bomb(30), 700)).toMatchObject({ status: 422, body: { code: "too_complex" } });
    expect(performance.now() - began).toBeLessThan(5000);
  });

  it("stops a worker that fills its memory, and the server goes on", async () => {
    const greedy = (text: string) =>
      new Worker('require("node:worker_threads").parentPort.postMessage("ready"); const all = []; for (;;) all.push(new Array(1e5).fill(all.length));', { ...options(text), eval: true });
    const began = performance.now();
    expect(JSON.parse((await runCheck(NATIVE, { worker: greedy, ms: 20_000 })).body)).toMatchObject({ code: "too_complex" });
    expect(performance.now() - began, "its memory ended it, not the clock").toBeLessThan(15_000);
    expect((await run(NATIVE)).status).toBe(200);
  }, 30_000);

  const stacks = 20_000;
  it.each([
    ["flow lists", `views: ${"[".repeat(200_000)}${"]".repeat(200_000)}`],
    ["open flow lists", `views: ${"[".repeat(400_000)}`],
    ["JSON", `{"views":${"[".repeat(400_000)}${"]".repeat(400_000)}}`],
    ["cards", `{"views":[{"cards":[${'{"type":"vertical-stack","cards":['.repeat(stacks)}{"type":"tile"}${"]}".repeat(stacks)}]}]}`],
    ["block maps in lists", `views:\n${Array.from({ length: 1300 }, (_, i) => `${" ".repeat(2 * i + 2)}- a:\n`).join("").slice(0, 900_000)}`],
  ])("survives deep nesting: %s", async (_, text) => {
    const { status, body } = await run(text);
    expect([200, 422], JSON.stringify(body)).toContain(status);
    expect((await run(NATIVE)).status).toBe(200);
  });

  it("runs only a few at once", async () => {
    const slow = Array.from({ length: CHECK_LIMITS.atOnce }, () => run(bomb(30), 500));
    expect(await run(NATIVE)).toMatchObject({ status: 503, body: { code: "busy" } });
    for (const r of await Promise.all(slow)) expect(r.body.code).toBe("too_complex");
    expect((await run(NATIVE)).status).toBe(200);
  });

  it("doesn't blame the dashboard when the check itself is broken", async () => {
    const broken = (text: string) => new Worker("throw new Error('no')", { ...options(text), eval: true });
    expect(JSON.parse((await runCheck(NATIVE, { worker: broken })).body)).toMatchObject({ code: "unavailable" });
  });
});

describe("POST /api/vitro/check", () => {
  const post = async (body: BodyInit) => {
    vi.resetModules();
    vi.doMock("@/lib/vitroCheckRun", () => ({ runCheck: (text: string) => runCheck(text, { worker }) }));
    const { POST } = await import("../app/api/vitro/check/route");
    return POST(new Request("https://www.glassworks.dev/api/vitro/check", { method: "POST", body, duplex: "half" } as RequestInit));
  };

  it("answers without caching or logging anything", async () => {
    const said = (["log", "info", "warn", "error", "debug"] as const).map((m) => vi.spyOn(console, m).mockImplementation(() => {}));
    for (const [text, status] of [[NATIVE, 200], [`views: "${SECRET}`, 422], ["", 400], ["#".repeat(CHECK_LIMITS.bytes + 1), 413]] as const) {
      const r = await post(text);
      expect(r.status).toBe(status);
      expect(r.headers.get("cache-control")).toBe("no-store");
      expect(await r.text()).not.toContain(SECRET);
    }
    for (const spy of said) {
      expect(spy).not.toHaveBeenCalled();
      spy.mockRestore();
    }
  });

  it("sends no more than its limit", async () => {
    const r = await post(`c: &c\n  type: custom:${"x".repeat(377)}\nv: &v\n  title: ${"t".repeat(400)}\n  cards:\n${"    - *c\n".repeat(200)}views:\n${"  - *v\n".repeat(100)}`);
    expect(r.status).toBe(200);
    expect((await r.arrayBuffer()).byteLength).toBeLessThan(CHECK_LIMITS.answerBytes);
  });

  it("stops reading a body that is too long, whatever its headers say", async () => {
    let sent = 0;
    const endless = new ReadableStream({ pull(c) { sent += 65_536; c.enqueue(new Uint8Array(65_536)); } });
    expect((await post(endless)).status).toBe(413);
    expect(sent).toBeLessThan(CHECK_LIMITS.bytes + 5 * 65_536);
  });

  it("is never called by the site's own pages: the checker keeps the dashboard in the browser", () => {
    const src = join(__dirname, "..");
    const naming = readdirSync(src, { recursive: true, withFileTypes: true })
      .filter((e) => e.isFile())
      .map((e) => relative(src, join(e.parentPath, e.name)).replaceAll("\\", "/"))
      .filter((f) => /\.(tsx?|json|mjs)$/.test(f) && !/\.test\.tsx?$/.test(f))
      .filter((f) => /api\/vitro|vitroCheck/.test(readFileSync(join(src, f), "utf8")));
    expect(naming.sort()).toEqual(["app/(site)/privacy/page.tsx", "app/api/vitro/check/route.ts", "lib/llms.ts", "lib/vitroCheck.ts", "lib/vitroCheckRun.ts", "lib/vitroCheckWorker.ts"]);
  });
});
