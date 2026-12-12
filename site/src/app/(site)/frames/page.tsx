import { FrameItem, AddCard } from "@/components/FrameGrid";
import { frames } from "@/lib/frames";
import { hardwareTier, tierLabel } from "@/lib/frameText";
import { generalPanes } from "@/lib/site";
import { support } from "@/lib/paneSupport";
import { pageMetadata } from "@/lib/seo";
import { Comparison, Showroom, Catalog } from "./Devices";

export const metadata = pageMetadata({
  title: "Home Assistant tablets and wall panels",
  description: "Browse Glassworks devices and compare installation steps, hardware requirements and Home Assistant features side by side.",
  path: "/frames",
});

export default function DevicesPage() {
  const hardware = frames.filter(f => hardwareTier(f) !== null);
  return (
    <>
      <Showroom frames={hardware} />
      <Catalog items={hardware.map((f) => ({
        id: f.id, kind: hardwareTier(f),
        easy: f.ratings.difficulty.value === "easy",
        noRoot: f.ratings.root.value === "none",
        card: <FrameItem f={f} />,
      }))}>
        <AddCard href="/docs/frames" title="Bring your own panel">
          Read the porting guide to bring Glassworks to another device.
        </AddCard>
      </Catalog>
      <Comparison devices={frames.map(f => ({ id: f.id, name: f.name, tier: tierLabel(f), status: f.status, ratings: f.ratings }))}
        features={generalPanes.map(({ id, name }) => ({
          id, name, byDevice: Object.fromEntries(frames.map(f => [f.id, support(f, id)])),
        }))} />
    </>
  );
}
