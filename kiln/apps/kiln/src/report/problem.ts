// A problem report from Kiln, from any step: what happened, in the bug template's words (.github/ISSUE_TEMPLATE/bug.yml,
// its "Web installer" area), with where Kiln was and the browser filled in. It shares everything with the device report
// (./report.ts): the privacy pass, the escaping, the time token, the honeypot and the rate limit. As there, the route
// rebuilds the title and body from these fields alone, so what the preview shows is what GitHub gets.
import { DIAGNOSTICS, isDiagnostic, type Diagnostic } from './diagnostics';
import { PROBLEM_TEMPLATE, cleanContact, contactBlock, CONTACT_EMAIL, hasEmail, encoded, escapeMarkdown, fit, FORM_URL_MAX, LIMITS as DEVICE_LIMITS, oneLine, REPO, textBlock } from './report';

/** A report's kind: a device report (the default) or a problem report from any step. */
export type ReportKind = 'device' | 'problem';

/** The issue form GitHub's own fallback opens, and the labels a sent problem gets (the template's, and Kiln's area). */
export { PROBLEM_TEMPLATE };
export const PROBLEM_LABELS = ['bug', 'area: kiln'] as const;
/** The template's `area` option for Kiln, word for word. */
export const AREA = 'Web installer';

interface Answers {
  /** What happened: what the person did, what they expected, and what they saw instead. */
  what: string;
  /** Steps to reproduce, if they know them. */
  steps: string;
  /** Where Kiln was: the page and its step ("Android device · Install"), as the page says it. */
  where: string;
  /** The browser and OS by name and major version ("Chrome 142 on macOS"), never the whole user agent. */
  browser: string;
  /** Optional: a public name to reach the person by, for a follow-up. Never an email address (report.ts hasEmail). */
  contact: string;
}

export type ProblemFields = Answers & { diagnostic?: Diagnostic };
/** Download failures also prefill an editable description from the public image recipe. */
export type ProblemPrefill = Partial<Pick<ProblemFields, 'what' | 'where' | 'browser'>>;

export const EMPTY_PROBLEM: ProblemFields = { what: '', steps: '', where: '', browser: '', contact: '' };

export const PROBLEM_LIMITS: Record<keyof Answers, number> = { what: 4000, steps: 4000, where: 120, browser: 80, contact: DEVICE_LIMITS.contact };

// The route reads at most the device report's MAX_BYTES; a problem report never needs more (checked in the tests).

const NOT_WHERE = /[^\p{L}\p{N} ()+.,'&/_·-]/gu;
const NOT_BROWSER = /[^\p{L}\p{N} ().,/_-]/gu;
const WHERE = /^[\p{L}\p{N} ()+.,'&/_·-]*$/u;
const BROWSER = /^[\p{L}\p{N} ().,/_-]*$/u;

/** The fields as the report sends them: cleaned and scrubbed, not escaped. */
export function cleanProblem(f: ProblemFields): ProblemFields {
  return {
    ...(isDiagnostic(f.diagnostic) ? { diagnostic: f.diagnostic } : {}),
    what: textBlock(f.what), steps: textBlock(f.steps),
    where: oneLine(f.where, NOT_WHERE), browser: oneLine(f.browser, NOT_BROWSER), contact: cleanContact(f.contact),
  };
}

export type ProblemProblems = Partial<Record<keyof ProblemFields, string>>;

/** What's wrong with the fields (already cleaned), by field; empty when they can be sent. */
export function problemProblems(f: ProblemFields): ProblemProblems {
  const p: ProblemProblems = {};
  if (!f.what) p.what = 'Tell us what happened.';
  if (hasEmail(f.contact)) p.contact = CONTACT_EMAIL;
  for (const k of Object.keys(PROBLEM_LIMITS) as (keyof Answers)[]) {
    if (f[k].length > PROBLEM_LIMITS[k]) p[k] = `Keep this under ${PROBLEM_LIMITS[k]} characters.`;
  }
  if (!WHERE.test(f.where)) p.where ??= 'Use only letters, numbers, and simple punctuation.';
  if (!BROWSER.test(f.browser)) p.browser ??= 'Use only letters, numbers, and simple punctuation.';
  return p;
}

/** The fields from untrusted JSON: only the known keys, only strings, everything else dropped. */
export function problemFieldsOf(raw: unknown): ProblemFields | undefined {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return undefined;
  const r = raw as Record<string, unknown>;
  const out = { ...EMPTY_PROBLEM };
  for (const k of Object.keys(EMPTY_PROBLEM) as (keyof Answers)[]) {
    const v = r[k];
    if (v === undefined) continue;
    if (typeof v !== 'string') return undefined;
    out[k] = v;
  }
  if (r.diagnostic !== undefined) {
    if (!isDiagnostic(r.diagnostic)) return undefined;
    out.diagnostic = r.diagnostic;
  }
  return out;
}

const NONE = '_No response_';
const val = (s: string) => (s ? escapeMarkdown(s) : NONE);

/** What the bug form calls each field Kiln fills in, by the field's id there. */
export const PROBLEM_FORM_LABELS = { area: 'Area', what: 'What happened', steps: 'Steps to reproduce', browser: 'Browser and OS (installer problems only)' } as const;

/** The issue's title: Kiln and where it was. Plain text on GitHub; never the person's own words. */
const titleOf = (f: ProblemFields) => `Kiln: ${f.where || 'a problem'}`.slice(0, 120);

/** The issue a problem report opens: its title and body, from the cleaned fields only, in the bug form's layout. */
export function problemIssueOf(f: ProblemFields): { title: string; body: string } {
  const sections: [string, string][] = [
    [PROBLEM_FORM_LABELS.area, AREA],
    [PROBLEM_FORM_LABELS.what, val(f.what)],
  ];
  if (f.diagnostic) sections.push(['Diagnostic summary', DIAGNOSTICS[f.diagnostic]]);
  sections.push(
    [PROBLEM_FORM_LABELS.steps, val(f.steps)],
    ['Where in Kiln', val(f.where)],
    [PROBLEM_FORM_LABELS.browser, val(f.browser)],
  );
  const from = 'Sent from Kiln, without a GitHub account.';
  return { title: titleOf(f), body: `${sections.map(([h, v]) => `### ${h}\n\n${v}`).join('\n\n')}\n\n---\n\n_${from}_\n${contactBlock(f.contact)}` };
}

/**
 * The bug template on GitHub with what Kiln can fill in, for someone who'd rather send it themselves or when Kiln can't:
 * the area, what happened, the steps and the browser, cleaned and unescaped. Where Kiln was goes at the end of "What
 * happened" (the template has no field for it). The two answers are cut, as encoded, to keep the address under the
 * limit; `cut` says whether either lost anything.
 */
export function problemGithubForm(raw: ProblemFields, max = FORM_URL_MAX): { url: string; cut: boolean } {
  const f = cleanProblem(raw);
  const q = new URLSearchParams({ template: PROBLEM_TEMPLATE, title: titleOf(f), area: AREA });
  if (f.browser) q.set('browser', f.browser);
  const base = `https://github.com/${REPO}/issues/new?${q.toString()}`;
  const context = [f.diagnostic && `Diagnostic summary: ${DIAGNOSTICS[f.diagnostic]}`, f.where && `Where in Kiln: ${f.where}`].filter(Boolean).join('\n\n');
  const suffix = context && f.what ? `\n\n${context}` : context;
  // Only the person's description can be shortened. Count the encoded suffix without a second "what=".
  const reserved = encoded('what', suffix) - encoded('what', '');
  const left = max - base.length;
  const need = (k: string, v: string) => (v ? encoded(k, v) + 1 : 0);
  const wBudget = Math.max(Math.floor(left / 2), left - need('steps', f.steps));
  const description = fit('what', f.what, wBudget - 1 - reserved);
  const w = description + suffix;
  const s = f.steps ? fit('steps', f.steps, left - need('what', w) - 1) : '';
  const p = new URLSearchParams();
  if (w) p.set('what', w);
  if (s) p.set('steps', s);
  const tail = p.toString();
  return { url: tail ? `${base}&${tail}` : base, cut: description !== f.what || s !== f.steps };
}

/** The problem's fields from what Kiln read, with the rest empty. */
export const problemPrefilled = (p: ProblemPrefill): ProblemFields => ({ ...EMPTY_PROBLEM, what: p.what ?? '', where: p.where ?? '', browser: p.browser ?? '' });

/** The browser and OS by name and major version, from the user agent ("Chrome 142 on macOS"); empty when unknown. */
export function browserLine(ua = typeof navigator === 'undefined' ? '' : navigator.userAgent): string {
  const v = (re: RegExp) => ua.match(re)?.[1];
  const name = v(/Edg(?:A|iOS)?\/(\d+)/) ? `Edge ${v(/Edg(?:A|iOS)?\/(\d+)/)}`
    : v(/OPR\/(\d+)/) ? `Opera ${v(/OPR\/(\d+)/)}`
    : v(/SamsungBrowser\/(\d+)/) ? `Samsung Internet ${v(/SamsungBrowser\/(\d+)/)}`
    : v(/Firefox\/(\d+)/) ? `Firefox ${v(/Firefox\/(\d+)/)}`
    : v(/(?:Chrome|CriOS)\/(\d+)/) ? `Chrome ${v(/(?:Chrome|CriOS)\/(\d+)/)}`
    : /Safari\//.test(ua) && v(/Version\/(\d+)/) ? `Safari ${v(/Version\/(\d+)/)}`
    : '';
  const os = /Android/.test(ua) ? 'Android'
    : /iPhone|iPad|iPod/.test(ua) ? 'iOS'
    : /CrOS/.test(ua) ? 'ChromeOS'
    : /Windows/.test(ua) ? 'Windows'
    : /Mac OS X|Macintosh/.test(ua) ? 'macOS'
    : /Linux/.test(ua) ? 'Linux'
    : '';
  return name && os ? `${name} on ${os}` : name || os;
}

/**
 * Where Kiln is, from the page: its title without " · Kiln" or "Your turn · " (the frame's name, "Android device"), and
 * the step the rail is on; with ", stopped" when the screen is an error.
 */
export function whereLine(title: string, step: string, stopped = false): string {
  const page = title.replace(/\s*·\s*Kiln\s*$/, '').replace(/^Your turn\s*·\s*/, '').trim();
  const at = [page, step].filter(Boolean).join(' · ');
  return stopped && at ? `${at}, stopped` : at;
}
