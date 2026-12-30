// The checker's summary as text, to post on Discord or in an issue. It has only what vitroSummary.ts gives: card types,
// options and counts. Views go by how many there are of each kind, never by name.
import type { T } from "@/i18n/text";
import type { DashboardSummary, ReasonGroup } from "./vitroSummary";

/** Discord takes 2,000 characters in a message. */
export const MOST_CHARS = 1900;

/** What works, in one or more sentences: who draws how many of the cards. None without a card. */
export function leadLines(t: T, { cards, views }: DashboardSummary, partial: boolean): string[] {
  if (cards.all === 0) return [];
  const lines: string[] = [];
  if (cards.vitro === cards.all) {
    // with a part missing it can't say all
    if (!partial) lines.push(t("audit.lead.all", { cards: cards.all }));
  } else lines.push(cards.vitro === 0 ? t("audit.lead.none") : t("audit.lead.some", { cards: cards.all, vitro: cards.vitro }));
  if (cards.browser > 0) lines.push(t("audit.browser.count", { count: cards.browser }));
  const pages = views.filter((v) => v.drawnBy === "page").length;
  if (pages > 0) lines.push(t("audit.page.count", { count: pages }));
  return lines;
}

export const groupName = (t: T, { type }: ReasonGroup) => type ?? t("audit.group.view");
export const groupReason = (t: T, { reason }: ReasonGroup) => reason ?? t("audit.group.missing");

export function summaryText(t: T, summary: DashboardSummary, partial: boolean): string {
  const { views, groups, option } = summary;
  const kinds = (["vitro", "browser", "page", "panel", "partial"] as const).map((kind) => [kind, views.filter((v) => v.drawnBy === kind).length] as const);
  const kindName = { vitro: t("audit.view.vitro"), browser: t("audit.view.some"), page: t("audit.view.page"), panel: t("audit.onDevice"), partial: t("audit.partial.view") };
  const head = [
    `**${t("audit.copy.title")}**`,
    ...(partial ? [t("audit.partial")] : []),
    ...leadLines(t, summary, partial),
    "",
    `${t("audit.copy.views")}: ${views.length}`,
    ...kinds.filter(([, n]) => n > 0).map(([kind, n]) => `- ${n} × ${kindName[kind]}`),
  ];
  // why a page of Home Assistant's, where it's for the number of cards: the fullest view stands for them all
  const fullest = views.filter((v) => v.most).sort((a, b) => b.browser - a.browser)[0];
  if (fullest?.most) head.push(t("audit.view.many", { count: fullest.browser, most: fullest.most }));
  if (groups.length > 0) head.push("", `**${t("audit.groups")}**`);
  if (option) head.push(t("audit.option", { count: option.cards, option: `\`${option.name}\`` }));

  const lines = groups.map((g) => `- ${g.cards} × ${g.type === null ? groupName(t, g) : `\`${g.type}\``}: ${groupReason(t, g)}${g.wholeView ? ` (${t("audit.view.page")})` : ""}`);
  const withFirst = (kept: number): string[] => {
    const all = head.concat(lines.slice(0, kept));
    return kept < lines.length ? all.concat(t("audit.copy.more", { count: lines.length - kept })) : all;
  };
  const length = (all: string[]) => all.reduce((sum, line) => sum + line.length + 1, -1);
  // too long for one message: the least frequent are left out
  let kept = lines.length;
  while (kept > 0 && length(withFirst(kept)) > MOST_CHARS) kept--;
  const message = withFirst(kept);
  return message.join("\n").slice(0, MOST_CHARS);
}
