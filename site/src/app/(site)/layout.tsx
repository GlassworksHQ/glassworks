import { SiteShell } from "@/components/SiteShell";

export default function SiteLayout({ children }: LayoutProps<"/">) {
  return <SiteShell lang="en">{children}</SiteShell>;
}
