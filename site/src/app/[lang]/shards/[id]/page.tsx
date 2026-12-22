import { Suspense } from "react";
import { ShardPage, shardMetadata } from "@/app/(site)/shards/[id]/ShardPage";
import { shards } from "@/lib/shards";
import s from "@/app/(site)/panes/[id]/pane.module.css";
import { langParams } from "@/i18n/params";

/* Every page here is built ahead of time, so nothing waits on the address. */
export const instant = false;

type Props = PageProps<"/[lang]/shards/[id]">;

export function generateStaticParams() {
  return shards.map((x) => ({ id: x.id }));
}

export async function generateMetadata({ params }: Props) {
  const { lang, id } = await langParams(params);
  return shardMetadata(lang, id);
}

async function Found({ params }: Pick<Props, "params">) {
  const { lang, id } = await langParams(params);
  return <ShardPage lang={lang} id={id} />;
}

export default function Page({ params }: Props) {
  return (
    <Suspense fallback={<div className={s.fallback} aria-busy="true" />}>
      <Found params={params} />
    </Suspense>
  );
}
