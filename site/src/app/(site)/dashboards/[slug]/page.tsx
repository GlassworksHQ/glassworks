import { Suspense } from "react";
import { dashboards } from "@/lib/dashboards";
import { DashboardDetailPage, dashboardDetailMetadata } from "./DashboardDetailPage";

type Props = Pick<PageProps<"/dashboards/[slug]">, "params">;

export function generateStaticParams() {
  return dashboards.map(({ slug }) => ({ slug }));
}

export async function generateMetadata({ params }: Props) {
  return dashboardDetailMetadata("en", (await params).slug);
}

async function Dashboard({ params }: Props) {
  return <DashboardDetailPage lang="en" slug={(await params).slug} />;
}

// Resolve the slug inside Suspense so unknown URLs get the site's full 404, including its title.
export default function DashboardPage({ params }: Props) {
  return <Suspense fallback={null}><Dashboard params={params} /></Suspense>;
}
