import { Suspense } from "react";
import { panes } from "@/lib/site";
import { PanePage, paneMetadata } from "./PanePage";
import s from "./pane.module.css";

type Props = PageProps<"/panes/[id]">;

export function generateStaticParams() {
  return panes.map((x) => ({ id: x.id }));
}

export async function generateMetadata({ params }: Props) {
  return paneMetadata("en", (await params).id);
}

async function Found({ params }: Pick<Props, "params">) {
  return <PanePage lang="en" id={(await params).id} />;
}

/* The address is read inside <Suspense> to keep navigations instant. Every page is prerendered, so the fallback
   only shows briefly on an unprefetched client navigation. */
export default function Page({ params }: Props) {
  return (
    <Suspense fallback={<div className={s.fallback} aria-busy="true" />}>
      <Found params={params} />
    </Suspense>
  );
}
