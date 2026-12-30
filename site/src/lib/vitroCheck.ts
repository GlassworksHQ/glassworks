// The online Vitro check's answer (#5460): what auditDashboard says about a dashboard, as JSON for programs. The names
// are those of the panel's own report where it has the same thing (`engine` in docs/manage-api.md). It runs in a worker
// that is stopped when it takes too much (vitroCheckRun.ts), as it reads text from anyone.
import { AUTO_GENERATED_DASHBOARD_ERROR, EXPORT_COMMAND, FRONTEND, auditDashboard, isTemplate, templateLine, type VitroAuditResult } from "./vitroCompat";

export const CHECK_LIMITS = {
  /** of the text sent */
  bytes: 1_000_000,
  /** to check it. A 1 MB dashboard with 6,800 cards took 0.1 s on an M-series Mac */
  ms: 5000,
  /** the worker's memory */
  memoryMb: 192,
  /** checks at once in one server */
  atOnce: 3,
};

/** At most this many of each in an answer; the counts are of all of them. */
const MOST = { views: 100, islands: 200, warnings: 200, unchecked: 100, chars: 400 };

type Mode = "native" | "mixed" | "frontend" | "unknown";

export type CheckAnswer = { status: number; body: Record<string, unknown> };

/** A problem in our own words: the dashboard's text is never repeated in one. */
export const problem = (status: number, code: string, text: string, more: Record<string, unknown> = {}): CheckAnswer => ({ status, body: { ok: false, code, problem: text, ...more } });

export const TOO_COMPLEX = problem(422, "too_complex", "This dashboard takes too much work to check here. Check it on your own computer, or on a panel.");

const clip = (s: string) => (s.length > MOST.chars ? `${s.slice(0, MOST.chars)}…` : s);

/** A list's first `most`, and `<name>_truncated` when that isn't all. */
function first<T, U>(name: string, list: T[], most: number, as: (item: T) => U): Record<string, unknown> {
  return { [name]: list.slice(0, most).map(as), ...(list.length > most ? { [`${name}_truncated`]: true } : {}) };
}

function unreadable(result: VitroAuditResult): CheckAnswer {
  if (result.templateLine) return template(result.templateLine);
  if (result.error === AUTO_GENERATED_DASHBOARD_ERROR) return problem(422, "generated_dashboard", AUTO_GENERATED_DASHBOARD_ERROR);
  // The reader's own message can quote the text, so only its line is passed on.
  if (/call stack/.test(result.error ?? "")) return TOO_COMPLEX;
  const line = Number(result.error?.match(/^YAML line (\d+):/)?.[1]);
  if (line) return problem(422, "invalid_yaml", `Line ${line} can't be read as YAML.`, { line });
  return problem(422, "not_a_dashboard", "This isn't a dashboard with a top-level `views` list and at least one view.");
}

const template = (line: number) =>
  problem(
    422,
    "template",
    "This dashboard has template code, such as lovelace_gen's. Home Assistant fills it in, and this check doesn't. Open the dashboard in Home Assistant, run `export_command` in the browser's console, and check what it prints.",
    { ...(line ? { line } : {}), export_command: EXPORT_COMMAND },
  );

export function checkDashboard(text: string): CheckAnswer {
  if (text.trim() === "") return problem(400, "empty", "Send the dashboard's YAML or JSON as the request's body.");
  if (isTemplate(text)) return template(templateLine(text));
  const result = auditDashboard(text);
  if (!result.ok) return unreadable(result);

  const views = first("views", result.views, MOST.views, (v) => {
    const reasons = v.triggers.flatMap((t) => t.reasons);
    const frontend = reasons.find((r) => r.startsWith(FRONTEND));
    const islands = v.triggers.filter((t) => !t.reasons.some((r) => r.startsWith(FRONTEND)));
    const mode: Mode = frontend ? "frontend" : islands.length > 0 ? "mixed" : v.native ? "native" : "unknown";
    return {
      name: clip(v.name),
      mode,
      ...(frontend ? { fallback_reason: clip(frontend.slice(FRONTEND.length).trim()) } : {}),
      island_count: islands.length,
      ...first("islands", islands, MOST.islands, (t) => ({ where: clip(t.path), type: clip(t.type), why: clip(t.reasons.join("; ")) })),
      ...(v.checkOnPanel ? { check_on_panel: true } : {}),
      ...(v.unchecked ? { incomplete: true } : {}),
    };
  });
  const verdict = result.totals.tier3 > 0 ? "not_native" : result.unchecked.length > 0 ? "incomplete" : result.checkOnPanel ? "check_on_panel" : "native";
  return {
    status: 200,
    body: {
      ok: true,
      verdict,
      cards: { built_in: result.totals.tier1, hacs: result.totals.tier2, not_native: result.totals.tier3 },
      ...views,
      ...first("warnings", result.warnings, MOST.warnings, clip),
      ...first("unchecked", result.unchecked, MOST.unchecked, (u) => ({ what: clip(u.what), ...(u.line ? { line: u.line } : {}) })),
    },
  };
}
