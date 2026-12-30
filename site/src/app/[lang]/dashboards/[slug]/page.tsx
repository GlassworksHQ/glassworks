import { Suspense } from "react";
import { DashboardDetailPage, dashboardDetailMetadata } from "@/app/(site)/dashboards/[slug]/DashboardDetailPage";
import { langParams } from "@/i18n/params";
import { dashboards } from "@/lib/dashboards";

/* Every page here is built ahead of time, so nothing waits on the address. */
export const instant = false;

type Props = PageProps<"/[lang]/dashboards/[slug]">;

export function generateStaticParams() {
  return dashboards.map(({ slug }) => ({ slug }));
}

export async function generateMetadata({ params }: Props) {
  const { lang, slug } = await langParams(params);
  return dashboardDetailMetadata(lang, slug);
}

async function Found({ params }: Pick<Props, "params">) {
  const { lang, slug } = await langParams(params);
  return <DashboardDetailPage lang={lang} slug={slug} />;
}

export default function Page({ params }: Props) {
  return (
    <Suspense>
      <Found params={params} />
    </Suspense>
  );
}
