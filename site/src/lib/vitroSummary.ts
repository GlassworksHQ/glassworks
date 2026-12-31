// What the checker's result (vitroCompat.ts) means for the person who pasted it: who draws each view, and what keeps
// cards from being drawn by Vitro, the most frequent first. Everything here but a view's own name is free of the
// dashboard's text, so it can be posted anywhere: only card types, options and counts.
import { FRONTEND, IFRAME_PAGE, MISSING_POP_UP, NO_BUILT_IN, NO_RENDERER, VITRO_COMPAT, type ViewAudit, type VitroAuditResult } from "./vitroCompat";

/** The most browser views one view opens: below about 1.5 GB of memory, on a 2 GB panel, and with more (the engine's IslandBudget). With more cards that need one, the whole view opens in Home Assistant's page. */
export const BROWSER_VIEWS = { small: 4, medium: 6, large: 12 };

export interface ViewSummary {
  /** `panel`: Vitro picks its cards on the panel. `partial`: part of it isn't in the text. */
  drawnBy: "vitro" | "browser" | "page" | "panel" | "partial";
  /** Cards that need a browser view of their own, and the most a panel opens when that's why the whole view goes to Home Assistant. */
  browser: number;
  most?: number;
  /** The panels with too little memory for that many: their whole view opens in Home Assistant's page. In GB. */
  notBelow?: 1.5 | 2;
}

export interface ReasonGroup {
  /** The card's type, or null for the view's own settings. */
  type: string | null;
  /** In the checker's English, or null for a card Vitro doesn't have. */
  reason: string | null;
  cards: number;
  /** One such card is enough for its whole view to open in Home Assistant's page. */
  wholeView: boolean;
}

export interface DashboardSummary {
  cards: { all: number; vitro: number; browser: number; page: number };
  views: ViewSummary[];
  groups: ReasonGroup[];
  /** Some cards are in more than one group. */
  overlap: boolean;
  /** One option behind at least a third of the cards that Vitro doesn't draw. */
  option?: { name: string; cards: number };
}

type Trigger = ViewAudit["triggers"][number];
const wholeView = (t: Trigger) => t.reasons.some((r) => r.startsWith(FRONTEND));
const plain = (reason: string) => (reason.startsWith(FRONTEND) ? reason.slice(FRONTEND.length).trim() : reason);
/** The card's own entry: a view's settings aren't a card, and one with a link nothing answers is counted already. */
const isCard = (t: Trigger) => t.type !== "view" && plain(t.reasons[0] ?? "") !== MISSING_POP_UP;

function summarizeView(view: ViewAudit): ViewSummary {
  const page = view.triggers.some(wholeView);
  const browser = view.triggers.filter((t) => !wholeView(t)).length;
  if (page) return { drawnBy: "page", browser };
  if (browser > BROWSER_VIEWS.large) return { drawnBy: "page", browser, most: BROWSER_VIEWS.large };
  if (browser > 0) return { drawnBy: "browser", browser, ...(browser > BROWSER_VIEWS.medium ? { notBelow: 2 as const } : browser > BROWSER_VIEWS.small ? { notBelow: 1.5 as const } : {}) };
  return { drawnBy: view.checkOnPanel ? "panel" : view.unchecked ? "partial" : "vitro", browser };
}

/** Every option, property and value name the rules themselves have. Anything else in a reason is the dashboard's own. */
const KNOWN = new Set<string>(["ha-card", "ha-markdown", "shadow", "before", "after", "hover", "media", "keyframes", "supports", "import", "has", "not", "nth-child", "first-child", "last-child", "browser"]);
/** The rules' own explanations, which never quote the dashboard. */
const EXPLANATIONS = new Set<string>();
(function read(value: unknown, key: string) {
  if (Array.isArray(value)) for (const v of value) read(v, key);
  else if (typeof value === "object" && value !== null) {
    for (const [k, v] of Object.entries(value)) {
      read(k, "");
      read(v, k);
    }
  } else if (typeof value === "string") {
    if (key === "why" || key === "gap") EXPLANATIONS.add(value);
    else if (key !== "note" && !value.includes(" ")) for (const [word] of value.matchAll(/[A-Za-z_-][\w-]+/g)) KNOWN.add(word);
  }
})(VITRO_COMPAT, "");

const PROSE_DETAILS = new Set(["an object or a list", "not a number in range", "this entity", "not an object", "missing", "null", "not text"]);

/** Quoted text with each word that isn't the rules' own left out: `light.kitchen` is `light.…`. */
const known = (quoted: string) =>
  quoted
    .replace(/\[\d+\]/g, "[]")
    .replace(/[^\s.,:;>~+*'"()[\]{}<>@$&=|^/!#%]+/gu, (word) => (KNOWN.has(word) ? word : "…"))
    .replace(/…(?:[^\p{L}`]*…)+/gu, "…");

const CARD_TYPE = /^(?:custom:)?[A-Za-z0-9][A-Za-z0-9_-]{0,63}$/;
export const cardName = (type: string) => (CARD_TYPE.test(type) ? type : "…");

/** A reason without anything of the dashboard's own in it, nor its card's type, which stands beside it. */
export function generic(reason: string, type: string): string {
  let text = plain(reason);
  // the declaration's own words, after what they're about
  const why = [...EXPLANATIONS].find((e) => text.endsWith(`: ${e}`));
  if (why) text = text.slice(0, -why.length);
  // `… (detail) isn't drawn natively`: a detail that isn't one of ours is a value
  text = text.replace(/ \(([^()`]*)\) isn't drawn natively/, (all, detail: string) =>
    PROSE_DETAILS.has(detail) || Object.values(VITRO_COMPAT.undrawnMarkdownTags).includes(detail) ? all : ` (${known(detail)}) isn't drawn natively`);
  text = text
    .split("`")
    .map((part, i) => (i % 2 === 0 ? part : part === type ? cardName(type) : known(part)))
    .join("`");
  const own = `\`${cardName(type)}\` `;
  return (text.startsWith(own) ? text.slice(own.length) : text) + (why ?? "");
}

/** The one option a reason is about, or null when it's about the card itself. */
function optionOf(reason: string): string | null {
  if (reason.startsWith("card_mod")) return "card_mod";
  if (reason.startsWith("button-card JavaScript templates")) return "[[[ ]]]";
  return reason.match(/^(?:[a-z-]+-(?:card|player)(?:'s)? )?`([a-z]\w*)[`.:[]/)?.[1] ?? null;
}

export function summarize(result: VitroAuditResult): DashboardSummary {
  const cards = { all: 0, vitro: 0, browser: 0, page: 0 };
  const views = result.views.map((view) => {
    const summary = summarizeView(view);
    const drawn = view.tier1 + view.tier2;
    const others = view.triggers.filter(isCard).length;
    cards.all += drawn + others;
    if (summary.drawnBy === "page") cards.page += drawn + others;
    else {
      cards.vitro += drawn;
      cards.browser += others;
    }
    return summary;
  });

  const groups = new Map<string, ReasonGroup>();
  const options = new Map<string, number>();
  let overlap = false;
  for (const t of result.triggers) {
    const reasons = new Set(t.reasons.map((r) => ([NO_RENDERER(t.type), NO_BUILT_IN(t.type)].includes(plain(r)) ? null : generic(r, t.type))));
    overlap ||= reasons.size > 1;
    for (const reason of reasons) {
      const type = t.type === "view" ? null : cardName(t.type);
      const key = JSON.stringify([type, reason, wholeView(t)]);
      const group = groups.get(key) ?? { type, reason, cards: 0, wholeView: wholeView(t) };
      group.cards++;
      groups.set(key, group);
    }
    for (const option of new Set([...reasons].map((r) => (r === null || r === IFRAME_PAGE ? null : optionOf(r))))) {
      if (option !== null) options.set(option, (options.get(option) ?? 0) + 1);
    }
  }
  const most = [...options].sort((a, b) => b[1] - a[1])[0];
  return {
    cards,
    views,
    // as many of both: first what costs a whole view
    groups: [...groups.values()].sort((a, b) => b.cards - a.cards || Number(b.wholeView) - Number(a.wholeView)),
    overlap,
    ...(most && most[1] >= 3 && most[1] * 3 >= result.triggers.length ? { option: { name: most[0], cards: most[1] } } : {}),
  };
}
