import { paneIcon } from "./DeviceBits";
import { Row, Sq, StageChip } from "./Manage";
import { linkIn } from "@/i18n/langs";
import { textFor } from "@/i18n/text";
import { needsLine } from "@/lib/paneText";
import type { Pane } from "@/lib/site";

/** The panes as Manage rows: icon, what it does and needs, stage. */
export function PaneRows({ panes, lang = "en" }: { panes: (Pane & { href?: string })[]; lang?: string }) {
  const t = textFor(lang);
  return panes.map((p) => {
    const Icon = paneIcon[p.id];
    return (
      <Row
        key={p.id}
        href={p.href ?? linkIn(lang, `/panes/${p.id}`)}
        lead={
          <Sq>
            <Icon />
          </Sq>
        }
        title={p.name}
        sub={`${p.does} ${needsLine(t, p) ?? t("why.nothing")}`}
        end={<StageChip support={p.status} t={t} />}
      />
    );
  });
}
