import { DevicesPage, devicesMetadata } from "./DevicesPage";

export const metadata = devicesMetadata("en");

export default function Page() {
  return <DevicesPage lang="en" />;
}
