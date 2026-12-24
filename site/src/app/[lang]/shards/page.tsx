import { Suspense } from "react";
import { ShardsPage, shardsMetadata } from "@/app/(site)/shards/ShardsPage";
import { langParams } from "@/i18n/params";

/* Every page here is built ahead of time, so nothing waits on the address. */
export const instant = false;

export async function generateMetadata({ params }: PageProps<"/[lang]/shards">) {
  return shardsMetadata((await langParams(params)).lang);
}

async function Found({ params }: Pick<PageProps<"/[lang]/shards">, "params">) {
  return <ShardsPage lang={(await langParams(params)).lang} />;
}

/* Inside <Suspense>, so an unknown address gets the whole 404 page, its title included. */
export default function Page({ params }: PageProps<"/[lang]/shards">) {
  return (
    <Suspense>
      <Found params={params} />
    </Suspense>
  );
}
