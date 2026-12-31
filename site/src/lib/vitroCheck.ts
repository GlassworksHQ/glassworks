// The online Vitro check's answer (#5460): what auditDashboard says about a dashboard, as JSON for programs. The names
// are those of the panel's own report where it has the same thing (`engine` in docs/manage-api.md). It runs in a worker
// that is stopped when it takes too much (vitroCheckRun.ts), as it reads text from anyone.
import { AUTO_GENERATED_DASHBOARD_ERROR, EXPORT_COMMAND, FRONTEND, auditDashboard, isTemplate, templateLine, type TriggerItem, type VitroAuditResult } from "./vitroCompat";
import { BROWSER_VIEWS } from "./vitroSummary";

export const CHECK_LIMITS = {
  /** of the text sent */
  bytes: 1_000_000,
  /** to check it. A 1 MB dashboard with 6,800 cards took 0.1 s on an M-series Mac */
  ms: 5000,
  /** the worker's memory */
  memoryMb: 192,
  /** checks at once in one server */
  atOnce: 3,
  /** of the whole answer's JSON: with aliases, 4 kB of YAML can have more to report than fits in 20 MB */
  answerBytes: 256_000,
};

/** Of the answer, for what the dashboard says. The rest is for the fields every answer has. */
const LIST_BYTES = 250_000;
/** A longer name or reason is cut. */
const MOST_CHARS = 400;

type Mode = "native" | "mixed" | "frontend" | "unknown";

type ViewAnswer = {
  name: string;
  /** Whatever the panel: a view that needs more browser views than a panel opens is still `mixed`. */
  mode: Mode;
  /** The mode on a panel that opens at most so many browser views in one view, where more send it to the frontend. */
  mode_by_limit: Record<string, Mode>;
  fallback_reason?: string;
  check_on_panel?: true;
  incomplete?: true;
  island_count: number;
  islands: { where: string; type: string; why: string }[];
  islands_truncated?: true;
};

export type CheckAnswer = { status: number; body: Record<string, unknown> };

/** A problem in our own words: the dashboard's text is never repeated in one. */
export const problem = (status: number, code: string, text: string, more: Record<string, unknown> = {}): CheckAnswer => ({ status, body: { ok: false, code, problem: text, ...more } });

export const TOO_COMPLEX = problem(422, "too_complex", "This dashboard takes too much work to check here. Check it on your own computer, or on a panel.");

const clip = (s: string) => (s.length > MOST_CHARS ? `${s.slice(0, MOST_CHARS)}…` : s);

/** One budget for every list in an answer, in bytes of JSON: a limit on each list would be multiplied by the views. */
function budget(left: number) {
  /** The items of `list` that still fit, in order. */
  return <T, U>(list: T[], as: (item: T) => U): U[] => {
    const kept: U[] = [];
    for (const item of list) {
      const made = as(item);
      left -= Buffer.byteLength(JSON.stringify(made)) + 1; // and its comma
      if (left < 0) break;
      kept.push(made);
    }
    return kept;
  };
}

/** `<name>_truncated` when some didn't fit. The counts are always of all of them. */
const cut = (name: string, kept: unknown[], all: unknown[]) => (kept.length < all.length ? { [`${name}_truncated`]: true } : {});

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

  // Every view's own line first, then why cards aren't native, then the rest.
  const fit = budget(LIST_BYTES);
  const found = new Map<object, TriggerItem[]>();
  const views = fit(result.views, (v) => {
    const frontend = v.triggers.flatMap((t) => t.reasons).find((r) => r.startsWith(FRONTEND));
    const all = v.triggers.filter((t) => !t.reasons.some((r) => r.startsWith(FRONTEND)));
    const mode: Mode = frontend ? "frontend" : all.length > 0 ? "mixed" : v.native ? "native" : "unknown";
    const view: ViewAnswer = {
      name: clip(v.name),
      mode,
      mode_by_limit: Object.fromEntries(Object.values(BROWSER_VIEWS).map((limit) => [limit, mode === "mixed" && all.length > limit ? "frontend" : mode])),
      ...(frontend ? { fallback_reason: clip(frontend.slice(FRONTEND.length).trim()) } : {}),
      ...(v.checkOnPanel ? { check_on_panel: true } : {}),
      ...(v.unchecked ? { incomplete: true } : {}),
      island_count: all.length,
      islands: [],
      // there until they all fit, so its bytes are counted
      ...(all.length > 0 ? { islands_truncated: true } : {}),
    };
    found.set(view, all);
    return view;
  });
  for (const view of views) {
    const all = found.get(view)!;
    view.islands = fit(all, (t) => ({ where: clip(t.path), type: clip(t.type), why: clip(t.reasons.join("; ")) }));
    if (view.islands.length === all.length) delete view.islands_truncated;
  }
  const unchecked = fit(result.unchecked, (u) => ({ what: clip(u.what), ...(u.line ? { line: u.line } : {}) }));
  const warnings = fit(result.warnings, clip);

  const verdict = result.totals.tier3 > 0 ? "not_native" : result.unchecked.length > 0 ? "incomplete" : result.checkOnPanel ? "check_on_panel" : "native";
  return {
    status: 200,
    body: {
      ok: true,
      verdict,
      cards: { built_in: result.totals.tier1, hacs: result.totals.tier2, not_native: result.totals.tier3 },
      views,
      ...cut("views", views, result.views),
      warnings,
      ...cut("warnings", warnings, result.warnings),
      unchecked,
      ...cut("unchecked", unchecked, result.unchecked),
    },
  };
}
