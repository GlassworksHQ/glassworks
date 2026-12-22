import type { Metadata } from "next";
import Image from "next/image";
import Link from "next/link";
import { notFound } from "next/navigation";
import { PaneBlueprints } from "@/components/Blueprints";
import { paneIcon } from "@/components/DeviceBits";
import { Chip, ListCard, Row, StageChip, Tile, Tiles, manage as m } from "@/components/Manage";
import { PaneLift } from "@/components/PaneLift";
import { TiltStage } from "@/components/TiltStage";
import { frameById, listedFrames } from "@/lib/frames";
import { paneSeo, ships } from "@/lib/frameText";
import { JsonLd } from "@/components/JsonLd";
import { breadcrumbLd, pageMetadata } from "@/lib/seo";
import { linkIn } from "@/i18n/langs";
import { textFor } from "@/i18n/text";
import { needsLine, panesIn, supportIn } from "@/lib/paneText";
import { support } from "@/lib/paneSupport";
import s from "./pane.module.css";

export function paneMetadata(lang: string, id: string): Metadata {
  const p = panesIn(lang).find((x) => x.id === id);
  if (!p) notFound();
  const t = textFor(lang);
  const frame = p.frame ? frameById(p.frame) : undefined;
  return pageMetadata({
    ...paneSeo(t, lang, p, needsLine(t, p), frame?.name),
    path: `/panes/${p.id}`,
    lang,
    image: { path: `/panes/${p.id}/card.png`, alt: t("pane.card", { name: p.name }) },
  });
}

export function PanePage({ lang, id }: { lang: string; id: string }) {
  const p = panesIn(lang).find((x) => x.id === id);
  if (!p) notFound();
  const t = textFor(lang);
  const at = (href: string) => linkIn(lang, href);
  const Icon = paneIcon[p.id];
  const frame = p.frame ? frameById(p.frame) : undefined;
  if (p.frame && !frame) throw new Error(`src/lib/site.ts: pane "${p.id}" names frame "${p.frame}", which no frame.json has`);
  // a frame pane only means something on its own device
  const rows = frame ? [frame] : listedFrames;
  const runsOn = rows.filter((d) => ships(support(d, p.id).support)).length;

  return (
    <article>
      <JsonLd
        nodes={[
          breadcrumbLd([
            { name: t("nav.panes"), path: "/panes" },
            { name: p.name, path: `/panes/${p.id}` },
          ], lang, t("nav.home.short")),
        ]}
      />
      <header className={`${m.card} ${s.hero}`}>
        <div className={s.heroText}>
          <nav className={m.crumbs} aria-label={t("pane.crumbs")}>
            <Link href={at("/panes")}>{t("nav.panes")}</Link>
            <span aria-hidden="true">/</span>
            <span aria-current="page">{p.name}</span>
          </nav>
          <span className={s.chips}>
            <StageChip support={p.status} t={t} />
            {frame && <Chip>{t("pane.frame")}</Chip>}
          </span>
          <h1 className={s.h1}>{p.name}</h1>
          <p className={m.lede}>{p.does}</p>
        </div>
        <TiltStage className={s.stage}>
          <PaneLift Icon={Icon} frame={Boolean(frame)} lifted />
        </TiltStage>
      </header>

      <Tiles cols={3}>
        <Tile label={t("pane.tile.needs")} value={p.requires} />
        <Tile label={t("pane.tile.runs")} value={t("pane.runs", { on: runsOn, count: rows.length })} />
        <Tile label={t("pane.tile.kind")} value={frame ? t("pane.frame") : t("pane.general")} sub={frame ? t("pane.lives", { frame: frame.name }) : t("pane.anywhere")} />
      </Tiles>

      <PaneBlueprints pane={p.id} lang={lang} />

      <ListCard id="where" title={t("pane.where")}>
        {rows.map((d) => {
          const sup = supportIn(lang, d, p.id);
          return (
            <Row
              key={d.id}
              href={at(`/frames/${d.id}`)}
              lead={d.render ? <Image className={m.thumb} src={`/frames/${d.id}/render.webp`} alt="" width={92} height={56} unoptimized /> : undefined}
              title={d.name}
              sub={sup.note}
              end={<StageChip support={sup.support} t={t} />}
            />
          );
        })}
      </ListCard>
    </article>
  );
}
