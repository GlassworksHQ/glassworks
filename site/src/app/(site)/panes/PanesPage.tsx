import { listedFrames } from "@/lib/frames";
import { panesForDevice } from "@/lib/site";
import { needsLine, panesIn, supportIn } from "@/lib/paneText";
import { ClientText } from "@/i18n/ClientText";
import { textFor } from "@/i18n/text";
import { pageMetadata } from "@/lib/seo";
import { FeatureGuide } from "./FeatureGuide";
import { FeatureHero } from "./FeatureHero";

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
    </>
  );
}
