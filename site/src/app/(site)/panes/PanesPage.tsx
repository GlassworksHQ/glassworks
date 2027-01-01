import Image from "next/image";
import Link from "next/link";
import { manage as m } from "@/components/Manage";
import { dashboards } from "@/lib/dashboards";
import { listedFrames } from "@/lib/frames";
import { panesForDevice } from "@/lib/site";
import { needsLine, panesIn, supportIn } from "@/lib/paneText";
import { ClientText } from "@/i18n/ClientText";
import { linkIn } from "@/i18n/langs";
import { textFor } from "@/i18n/text";
import { pageMetadata } from "@/lib/seo";
import { FeatureGuide } from "./FeatureGuide";
import { FeatureHero } from "./FeatureHero";
import s from "./panes.module.css";

export function panesMetadata(lang: string) {
  const t = textFor(lang);
  return pageMetadata({ title: t("features.seo.title"), description: t("features.seo.description"), path: "/panes", lang });
}

export function PanesPage({ lang }: { lang: string }) {
  const t = textFor(lang);
  const panes = panesIn(lang);
  return (
    <>
      <FeatureHero lang={lang} />
      <ClientText lang={lang} ns="features support">
      <FeatureGuide panes={panes.map((p) => ({ id: p.id, name: p.name, does: p.does, status: p.status, frame: p.frame, needs: needsLine(t, p) }))} devices={listedFrames.map(f => ({
        id: f.id, name: f.name,
        features: Object.fromEntries(panesForDevice(f.id).map(p => [p.id, supportIn(lang, f, p.id)])),
      }))} />
      </ClientText>
      <Link className={`${m.card} ${s.gallery} ${s.shards}`} href={linkIn(lang, "/shards")}>
        <div>
          <h2>{t("nav.shards")} <span aria-hidden="true">→</span></h2>
          <p>{t("shards.lede")}</p>
        </div>
        {["photos", "intercom"].map(id => (
          <Image key={id} src={`/shards/${id}/art.webp`} unoptimized width={480} height={204} alt="" />
        ))}
      </Link>
      <Link className={`${m.card} ${s.gallery}`} href={linkIn(lang, "/dashboards")}>
        <div>
          <h2>{t("gallery.title")} <span aria-hidden="true">→</span></h2>
          <p>{t("gallery.try")}</p>
          <small>{t("gallery.caption")}</small>
        </div>
        {dashboards.slice(0, 2).map(d => (
          <Image key={d.slug} src={`/dashboards/examples/${d.slug}/${d.cover}.jpg`}
            width={320} height={200} sizes="(max-width: 560px) 45vw, 240px" alt="" />
        ))}
      </Link>
    </>
  );
}
