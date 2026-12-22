import type { Metadata } from "next";
import Link from "next/link";
import { notFound } from "next/navigation";
import { iconOf } from "@/components/DeviceBits";
import { DownloadGlyph, BookGlyph } from "@/components/Glyphs";
import { JsonLd } from "@/components/JsonLd";
import { FactRow, ListCard, StageChip, Tile, Tiles, manage as m } from "@/components/Manage";
import { PaneLift } from "@/components/PaneLift";
import { TiltStage } from "@/components/TiltStage";
import { linkIn } from "@/i18n/langs";
import { decimal } from "@/i18n/numbers";
import { textFor } from "@/i18n/text";
import { capabilitiesIn } from "@/lib/paneText";
import { breadcrumbLd, pageMetadata } from "@/lib/seo";
import { shardById, shardLine } from "@/lib/shards";
import s from "../../panes/[id]/pane.module.css";
import o from "./shard.module.css";

export function shardMetadata(lang: string, id: string): Metadata {
  const x = shardById(id);
  if (!x) notFound();
  const t = textFor(lang);
  return pageMetadata({
    title: t("shard.seo.title", { name: x.name }),
    description: t("shard.seo.description", { does: shardLine(lang, id), android: x.android }),
    path: `/shards/${id}`,
    lang,
    image: { path: `/shards/${id}/card.png`, alt: t("shard.card", { name: x.name }) },
  });
}

/** "54 KB", "6.0 MB" */
const size = (lang: string, bytes: number) =>
  bytes < 1e6 ? `${Math.round(bytes / 1024)} KB` : decimal(lang, `${(bytes / 1024 / 1024).toFixed(1)} MB`);

/** One official shard, laid out as a pane's page is. */
export function ShardPage({ lang, id }: { lang: string; id: string }) {
  const x = shardById(id);
  if (!x) notFound();
  const t = textFor(lang);
  const at = (href: string) => linkIn(lang, href);
  const needs = x.requires.length ? capabilitiesIn(lang, x.requires) : t("pane.noNeeds");
  return (
    <article>
      <JsonLd nodes={[breadcrumbLd([{ name: t("nav.shards"), path: "/shards" }, { name: x.name, path: `/shards/${id}` }], lang, t("nav.home.short"))]} />
      <header className={`${m.card} ${s.hero}`}>
        <div className={s.heroText}>
          <nav className={m.crumbs} aria-label={t("pane.crumbs")}>
            <Link href={at("/shards")}>{t("nav.shards")}</Link>
            <span aria-hidden="true">/</span>
            <span aria-current="page">{x.name}</span>
          </nav>
          <span className={s.chips}>
            <StageChip support="beta" t={t} />
          </span>
          <h1 className={s.h1}>{x.name}</h1>
          <p className={m.lede}>{shardLine(lang, id)}</p>
          <span className={o.acts}>
            <Link href={`/docs/shards/${id}`} className={m.btn}>
              <BookGlyph />
              {t("shard.guide")}
            </Link>
            {x.download && (
              <a href={x.download.url} className={m.btn}>
                <DownloadGlyph />
                {t("shard.download")}
              </a>
            )}
          </span>
        </div>
        <TiltStage className={s.stage}>
          <PaneLift Icon={iconOf(`shard "${id}"`, x.icon)} lifted />
        </TiltStage>
      </header>

      <Tiles cols={3}>
        <Tile label={t("pane.tile.needs")} value={needs.charAt(0).toLocaleUpperCase(lang) + needs.slice(1)} />
        <Tile label={t("pane.tile.runs")} value={t("shard.android", { version: x.android })} sub={t("shard.app", { version: x.app })} />
        <Tile label={t("shard.version")} value={x.version} sub={x.download && size(lang, x.download.bytes)} />
      </Tiles>

      <div className={m.cols2}>
        <section className={`${m.card} ${o.steps}`} aria-labelledby="add">
          <h2 id="add">{t("shards.add")}</h2>
          <ol>
            {[1, 2, 3].map((n) => (
              <li key={n}>
                <b>{t(`shards.add.${n}`)}</b>
                <span>{t(`shards.add.${n}.sub`)}</span>
              </li>
            ))}
          </ol>
          <p>{t("shards.play")}</p>
        </section>
        <ListCard id="about" title={t("shard.about")}>
          <FactRow label={t("shard.publisher")} value={x.publisher} />
          <FactRow label={t("shard.key")} value={<code className={o.key}>{x.key}</code>} />
          <FactRow label={t("shard.license")} value={x.license} />
          <FactRow label={t("shard.code")} value={<a href={x.source}>GitHub ↗</a>} />
        </ListCard>
      </div>
    </article>
  );
}
