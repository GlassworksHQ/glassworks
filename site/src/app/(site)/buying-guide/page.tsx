import { BuyingGuidePage, buyingGuideMetadata } from "./BuyingGuidePage";

export const metadata = buyingGuideMetadata("en");

export default function Page() {
  return <BuyingGuidePage lang="en" />;
}
