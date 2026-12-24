import { HomePage, homeMetadata } from "./HomePage";

export const metadata = homeMetadata("en");

export default function Page() {
  return <HomePage lang="en" />;
}
