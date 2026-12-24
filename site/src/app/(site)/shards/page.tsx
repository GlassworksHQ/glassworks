import { ShardsPage, shardsMetadata } from "./ShardsPage";

export const metadata = shardsMetadata("en");

export default function Page() {
  return <ShardsPage lang="en" />;
}
