import { panesIn as catalogIn, paneById, paneSupport, type FrameDesign, type PaneSupport, type Support } from "@glassworks/frame-card";
import { frameIn, textFor, type T } from "@/i18n/text";
import { frameById } from "./frames";
import { support } from "./paneSupport";
import { panes, type Pane } from "./site";

/* The panes, and what a frame says about them, in a page's language. English comes from the same catalog as the rest. */

/** "a microphone and a speaker", from the words a pane `requires` and a frame `provides`. */
export function capabilitiesIn(lang: string, words: readonly string[]) {
  const t = textFor(lang);
  return new Intl.ListFormat(lang, { type: "conjunction" }).format(words.map((w) => t(`cap.${w}`)));
}

const sentence = (lang: string, text: string) => text.charAt(0).toLocaleUpperCase(lang) + text.slice(1);

/** Every pane, with its name, line and needs in [lang] (words/<lang>.json beside its pane.json). */
export function panesIn(lang: string): Pane[] {
  if (lang === "en") return panes;
  const t = textFor(lang);
  const words = new Map(catalogIn(lang).map((p) => [p.id, p]));
  return panes.map((p) => {
    const { name, does, requires } = words.get(p.id)!;
    const needs = requires.length ? capabilitiesIn(lang, requires) : t("pane.noNeeds");
    return { ...p, name, does, needs, requires: sentence(lang, needs) };
  });
}

/** What a pane needs, as a sentence; nothing for one that needs no special hardware. */
export const needsLine = (t: T, p: Pick<Pane, "id" | "needs">) =>
  paneById(p.id)?.requires.length ? t("pane.needs", { needs: p.needs }) : undefined;

function because(lang: string, s: PaneSupport): string | undefined {
  const t = textFor(lang);
  const b = s.because;
  if (!b) return s.reason;
  switch (b.kind) {
    case "only":
      return t("why.only", { frame: frameById(b.frame)?.name ?? b.frame });
    case "nothing":
      return t("why.nothing");
    case "needs":
      return t("why.needs", { needs: capabilitiesIn(lang, b.words) });
    case "has":
      return t("why.has", { needs: capabilitiesIn(lang, b.words) });
  }
}

/** `support` (src/lib/paneSupport.ts), its note in [lang]. */
export function supportIn(lang: string, d: FrameDesign, id: string): { support: Support; note?: string } {
  const s = support(d, id);
  if (lang === "en") return s;
  if (s.derived && s.support === "no" && d.base) {
    // the base app's own limit, which `support` takes over
    const base = frameById(d.base);
    const own = base && paneSupport(frameIn(base, lang), paneById(id)!);
    if (own && !own.derived && own.support === "no") return { support: s.support, note: own.note };
  }
  const here = paneSupport(frameIn(d, lang), paneById(id)!);
  return { support: s.support, note: here.derived ? because(lang, here) : here.note };
}
