import Image from "next/image";
import Link from "next/link";
import { JsonLd } from "@/components/JsonLd";
import { ListCard, PageHead, manage as m } from "@/components/Manage";
import { linkIn } from "@/i18n/langs";
import { rich } from "@/i18n/rich";
import { textFor } from "@/i18n/text";
import { CREDIT, dollhouseInspiration, galleryEntries, loftSource } from "@/lib/dashboards";
import { links } from "@/lib/links";
import { breadcrumbLd, pageMetadata } from "@/lib/seo";
import { DesignCredit, LoftCredit } from "./DashboardCredits";
import s from "./gallery.module.css";

export function galleryMetadata(lang: string) {
  const t = textFor(lang);
  return pageMetadata({
    title: t("gallery.seo.title"),
    description: t("gallery.seo.description"),
    path: "/dashboards",
    lang,
  });
}

export function GalleryPage({ lang }: { lang: string }) {
  const t = textFor(lang);
  const at = (href: string) => linkIn(lang, href);

  return (
    <>
      <JsonLd nodes={[breadcrumbLd([{ name: t("gallery.title"), path: "/dashboards" }], lang, t("nav.home.short"))]} />
      <PageHead
        crumbsLabel={t("nav.breadcrumb")}
        crumbs={<Link href="/blueprints#recipes">{t("gallery.crumbs")}</Link>}
        title={t("gallery.heading")}
        lede={t("gallery.lede")}
      />
      <div className={m.cols2}>
        {galleryEntries.map(d => (
          <Link key={d.slug} href={at(`/dashboards/${d.slug}`)} className={`${m.tile} ${s.entry}`}>
            <Image
              src={`/dashboards/examples/${d.slug}/${d.cover}.jpg`}
              unoptimized
              width={1280}
              height={"family" in d ? 809 : 800}
              alt={t("gallery.card.alt", { title: d.title })}
            />
            <small>{t(`gallery.item.${"family" in d ? "panel" : d.slug}.screen`)}{d.slug === "loft" && ` · ${loftSource.author}`}</small>
            <h2>{d.title} ›</h2>
            <p>{t(`gallery.item.${d.slug}.description`)}</p>
            <small>{t(`gallery.item.${"family" in d ? "panel" : d.slug}.cards`)}</small>
          </Link>
        ))}
      </div>
      <p className={s.note}>
        <LoftCredit t={t} />{" "}
        {rich(t, "gallery.note", { license: <a href="/dashboards/LICENSE.txt">{t("gallery.license")}</a> }, { credit: CREDIT })}{" "}
        {rich(t, "gallery.inspiration", { author: <a href={dollhouseInspiration.url}>{dollhouseInspiration.author}</a> })}
        {galleryEntries.map(d => "family" in d && <DesignCredit key={d.slug} d={d} t={t} />)}
      </p>
      <ListCard title={t("gallery.contribute.title")} id="contribute">
        <p className={s.body}>
          {rich(t, "gallery.contribute.body", { pr: <a href={`${links.s1}/pulls`}>{t("gallery.contribute.pr")}</a> })}
        </p>
      </ListCard>
    </>
  );
}
