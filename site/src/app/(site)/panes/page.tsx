import { frames } from "@/lib/frames";
import { panesForDevice } from "@/lib/site";
import { support } from "@/lib/paneSupport";
import { pageMetadata } from "@/lib/seo";
import { FeatureGuide } from "./FeatureGuide";
import { FeatureHero } from "./FeatureHero";

export const metadata = pageMetadata({
  title: "Features and panes for Home Assistant displays",
  description: "Explore voice control, music and doorbell alerts. Check what your tablet, wall panel or mirror supports.",
  path: "/panes",
});

export default function PanesPage() {
  return (
    <>
      <FeatureHero />
      <FeatureGuide devices={frames.map(f => ({
        id: f.id, name: f.name,
        features: Object.fromEntries(panesForDevice(f.id).map(p => [p.id, support(f, p.id)])),
      }))} />
    </>
  );
}
