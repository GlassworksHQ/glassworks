import { TopNav } from "@/components/TopNav";
import { SiteFooter } from "@/components/SiteFooter";
import { NOT_FOUND_METADATA, NotFoundContent } from "@/components/NotFoundContent";
import { NotFoundShell } from "@/components/NotFoundShell";
import { ClientText } from "@/i18n/ClientText";
import { LANGS } from "@/i18n/langs";

export const metadata = NOT_FOUND_METADATA;

const BARS = Object.fromEntries(LANGS.map((lang) => [lang, <ClientText key={`bar-${lang}`} lang={lang} ns="nav"><TopNav /></ClientText>]));
const FOOTERS = Object.fromEntries(LANGS.map((lang) => [lang, <SiteFooter key={`foot-${lang}`} layout="quiet" lang={lang} />]));

export default function NotFound() {
  return (
    <NotFoundShell bars={BARS} footers={FOOTERS}>
      <NotFoundContent />
    </NotFoundShell>
  );
}
