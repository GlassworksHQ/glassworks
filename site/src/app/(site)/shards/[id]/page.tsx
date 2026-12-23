import { Suspense } from "react";
import { shards } from "@/lib/shards";
import { ShardPage, shardMetadata } from "./ShardPage";
import s from "../../panes/[id]/pane.module.css";

type Props = PageProps<"/shards/[id]">;

export function generateStaticParams() {
  return shards.map((x) => ({ id: x.id }));
}

export async function generateMetadata({ params }: Props) {
  return shardMetadata("en", (await params).id);
}

async function Found({ params }: Pick<Props, "params">) {
  return <ShardPage lang="en" id={(await params).id} />;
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
