import Link from "next/link";
import { paneById, paneIn } from "@glassworks/frame-card";
import { ListCard, manage as m } from "@/components/Manage";
import { type Blueprint, blueprints } from "@/lib/blueprints";
import { textFor } from "@/i18n/text";
import s from "./Blueprints.module.css";

/** Blueprints as Manage rows: name and summary, the Add pill and the file. */
export function BlueprintRows({ list, lang = "en" }: { list: Blueprint[]; lang?: string }) {
  const t = textFor(lang);
  return list.map((b) => (
    <div key={b.path} className={`${m.row} ${s.row}`}>
      <span className={m.rt}>
        <b>{b.name}</b>
        <span>{b.summary}</span>
      </span>
      <span className={s.acts}>
        <a className={m.btn} href={b.add} target="_blank" rel="noopener noreferrer">
          {t("blueprint.add")}
        </a>
        <a className={s.file} href={b.source} target="_blank" rel="noopener noreferrer">
          {t("blueprint.file")}
        </a>
      </span>
    </div>
  ));
}

/** A pane page's Blueprints card, or nothing when the release has none for [pane]. */
export async function PaneBlueprints({ pane, lang }: { pane: string; lang: string }) {
  const t = textFor(lang);
  const list = (await blueprints()).list.filter((b) => b.pane === pane);
  if (list.length === 0) return null;
  // the newest release's list is in English; the pane's words translate the lines it still has (docs/i18n.md)
  const info = paneById(pane);
  const translated = info && paneIn(info, lang).blueprints;
  const summaries = new Map(info?.blueprints?.map((b, i) => [b.summary, translated?.[i]?.summary]));
  return (
    <ListCard id="blueprints" title={t("blueprint.title")} aside={<Link href="/blueprints">{t("blueprint.all")}</Link>}>
      <BlueprintRows list={list.map((b) => ({ ...b, summary: summaries.get(b.summary) ?? b.summary }))} lang={lang} />
    </ListCard>
  );
}
