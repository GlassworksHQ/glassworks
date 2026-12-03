import { TopNav } from "@/components/TopNav";
import { SiteFooter } from "@/components/SiteFooter";
import { NOT_FOUND_METADATA, NotFoundContent } from "@/components/NotFoundContent";
import siteLayout from "./(site)/layout.module.css";

export const metadata = NOT_FOUND_METADATA;

export default function NotFound() {
  return (
    <div className={siteLayout.shell}>
      <TopNav />
      <main id="content" className={siteLayout.main}>
        <NotFoundContent />
      </main>
      <SiteFooter layout="quiet" />
    </div>
  );
}
