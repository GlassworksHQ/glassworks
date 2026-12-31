import { rich } from "@/i18n/rich";
import type { T } from "@/i18n/text";
import { loftSource } from "@/lib/dashboards";

export function LoftCredit({ t }: { t: T }) {
  return rich(t, "gallery.loftCredit", {
    author: <a href={loftSource.url}>{loftSource.author} (LazyAdmin.nl)</a>,
    design: <a href={loftSource.design}>Handj</a>,
    license: <a href={loftSource.license}>MIT</a>,
  });
}
