import Link from "next/link";
import { JsonLd } from "@/components/JsonLd";
import { ClientText } from "@/i18n/ClientText";
import { linkIn } from "@/i18n/langs";
import { textFor } from "@/i18n/text";
import { GUIDE_DEVICES, REQUEST_DEVICE_ISSUE_URL } from "@/lib/buyingGuide";
import { frameById } from "@/lib/frames";
import { breadcrumbLd, pageMetadata } from "@/lib/seo";
import { Finder, type FinderFrameAsset } from "./Finder";
import s from "./finder.module.css";

export function buyingGuideMetadata(lang: string) {
  const t = textFor(lang);
  return pageMetadata({
    title: t("guide.seo.title"),
    description: t("guide.seo.description"),
    path: "/buying-guide",
    lang,
  });
}

function buildFrameAssets(): Partial<Record<string, FinderFrameAsset>> {
  const out: Partial<Record<string, FinderFrameAsset>> = {};
  for (const dev of GUIDE_DEVICES) {
    if (dev.frameId in out) continue;
    const frame = frameById(dev.frameId);
    if (!frame) throw new Error(`buying-guide: unknown frame "${dev.frameId}" for "${dev.id}"`);
    out[dev.frameId] = {
      id: frame.id,
      name: frame.name,
      model: frame.model,
      screen: frame.render ? `/frames/${frame.id}/render.webp` : undefined,
    };
  }
  return out;
}

export function BuyingGuidePage({ lang }: { lang: string }) {
  const t = textFor(lang);
  const at = (href: string) => linkIn(lang, href);
  const frameAssets = buildFrameAssets();

  const catalogContent = (
    <>
      <h2>{t("guide.catalog.heading")}</h2>
      <p>{t("guide.catalog.intro")}</p>
      <div className={s.catalogGrid}>
        {GUIDE_DEVICES.map((dev) => (
          <article key={dev.id} className={s.catalogCard}>
            <h3>
              <Link href={at(`/frames/${dev.frameId}`)}>{t(`guide.device.${dev.id}.name`)}</Link>
            </h3>
            <div className={s.catMeta}>{t(`guide.device.${dev.id}.size`)}</div>
            <p>{t(`guide.device.${dev.id}.card`)}</p>
            <ul>
              <li>
                <strong>{t("guide.dialog.model")}:</strong> {t(`guide.device.${dev.id}.models`)}
              </li>
              <li>
                <strong>{t("guide.dialog.box")}:</strong> {t(`guide.device.${dev.id}.box`)}
              </li>
              <li>
                <strong>{t("guide.dialog.depth")}:</strong> {t(`guide.device.${dev.id}.depth`)}
              </li>
              <li>
                <strong>{t("guide.dialog.power")}:</strong> {t(`guide.device.${dev.id}.power`)}
              </li>
              <li>
                <strong>{t("guide.dialog.relays")}:</strong> {t(`guide.device.${dev.id}.relays`)}
              </li>
            </ul>
          </article>
        ))}
      </div>
    </>
  );

  const otherDevices = (
    <details className={s.fold} data-other-devices="true">
      <summary>{t("guide.other.summary")}</summary>
      <ul className={s.otherList}>
        <li>
          <strong>{t("guide.other.portal.name")}</strong> {t("guide.other.portal.body")}
        </li>
        <li>
          <strong>{t("guide.other.echo.name")}</strong> {t("guide.other.echo.body")}
        </li>
        <li>
          <strong>{t("guide.other.nest.name")}</strong> {t("guide.other.nest.body")}
        </li>
        <li>
          <strong>{t("guide.other.ipad.name")}</strong> {t("guide.other.ipad.body")}
        </li>
      </ul>
      <p className={s.otherAsk}>
        {t("guide.other.ask")}{" "}
        <a href={REQUEST_DEVICE_ISSUE_URL} target="_blank" rel="noopener noreferrer">
          {t("guide.other.tellUs")}
        </a>
      </p>
    </details>
  );

  return (
    <>
      <JsonLd nodes={[breadcrumbLd([{ name: t("guide.seo.title"), path: "/buying-guide" }], lang, t("nav.home.short"))]} />
      <ClientText lang={lang} ns="guide">
        <Finder frames={frameAssets} catalogContent={catalogContent} otherDevices={otherDevices} />
      </ClientText>
    </>
  );
}
