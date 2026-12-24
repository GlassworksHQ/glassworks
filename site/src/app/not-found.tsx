import { TopNav } from "@/components/TopNav";
import { SiteFooter } from "@/components/SiteFooter";
import { NOT_FOUND_METADATA, NotFoundContent } from "@/components/NotFoundContent";
import { ClientText } from "@/i18n/ClientText";
import siteLayout from "../components/SiteShell.module.css";

export const metadata = NOT_FOUND_METADATA;

export default function NotFound() {
  return (
    <div className={siteLayout.shell}>
      <ClientText lang="en" ns="nav">
        <TopNav />
      </ClientText>
      <main id="content" className={siteLayout.main}>
        <NotFoundContent />
      </main>
      <SiteFooter layout="quiet" />
    </div>
  );
}
