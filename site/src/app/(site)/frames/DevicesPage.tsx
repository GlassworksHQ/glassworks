import { FrameItem, AddCard } from "@/components/FrameGrid";
import { listedFrames } from "@/lib/frames";
import { hardwareTier, tierLabel } from "@/lib/frameText";
import { panesIn, supportIn } from "@/lib/paneText";
import { ClientText } from "@/i18n/ClientText";
import { frameIn, textFor } from "@/i18n/text";
import { pageMetadata } from "@/lib/seo";
import { Comparison, Showroom, Catalog } from "./Devices";

export function devicesMetadata(lang: string) {
  const t = textFor(lang);
  return pageMetadata({ title: t("devices.seo.title"), description: t("devices.seo.description"), path: "/frames", lang });
}

export function DevicesPage({ lang }: { lang: string }) {
  const t = textFor(lang);
  const panes = panesIn(lang);
  // Generic Android first: it is what most people start with
  const devices = [...listedFrames].sort((a, b) => Number(b.id === "generic-android") - Number(a.id === "generic-android"));
  return (
    <ClientText lang={lang} ns="devices card stage tier rating support">
      <Showroom frames={devices.map((f) => frameIn(f, lang))} />
      <Catalog items={devices.map((f) => ({
        id: f.id, kind: hardwareTier(f) ?? "app",
        easy: f.ratings.difficulty.value === "easy",
        noRoot: f.ratings.root.value === "none",
        card: <FrameItem f={f} lang={lang} />,
      }))}>
        <AddCard href="/docs/frames" title={t("devices.add")}>
          {t("devices.add.sub")}
        </AddCard>
      </Catalog>
      <Comparison panes={panes.map(({ id, name, frame }) => ({ id, name, frame }))} devices={devices.map(f => ({
        id: f.id, name: f.name, tier: tierLabel(t, f), status: f.status, ratings: frameIn(f, lang).ratings,
        features: Object.fromEntries(panes.map(p => [p.id, supportIn(lang, f, p.id)])),
      }))} />
    </ClientText>
  );
}
