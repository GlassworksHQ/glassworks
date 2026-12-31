import { rich } from "@/i18n/rich";
import type { T } from "@/i18n/text";
import { designCredits, loftSource, type Dashboard } from "@/lib/dashboards";

export function LoftCredit({ t }: { t: T }) {
  return rich(t, "gallery.loftCredit", {
    author: <a href={loftSource.url}>{loftSource.author} (LazyAdmin.nl)</a>,
    design: <a href={loftSource.design}>Handj</a>,
    license: <a href={loftSource.license}>MIT</a>,
  });
}


export function DesignCredit({ d, t }: { d: Extract<Dashboard, { family: string }>; t: T }) {
  const sources = designCredits[d.family];
  if (!sources.length) return null;
  return (
    <>{" "}{rich(t, "gallery.designCredit", {
      source: <>{sources.map(({ url, author }, i) => (
        <span key={url}>{i > 0 && " · "}<a href={url}>{author}</a></span>
      ))}</>,
    }, { title: d.title })}</>
  );
}
