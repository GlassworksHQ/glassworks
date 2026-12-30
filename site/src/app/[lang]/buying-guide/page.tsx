import { Suspense } from "react";
import { BuyingGuidePage, buyingGuideMetadata } from "@/app/(site)/buying-guide/BuyingGuidePage";
import { langParams } from "@/i18n/params";

/* Every page here is built ahead of time, so nothing waits on the address. */
export const instant = false;

export async function generateMetadata({ params }: PageProps<"/[lang]/buying-guide">) {
  return buyingGuideMetadata((await langParams(params)).lang);
}

async function Found({ params }: Pick<PageProps<"/[lang]/buying-guide">, "params">) {
  return <BuyingGuidePage lang={(await langParams(params)).lang} />;
}

/* Inside <Suspense>, so an unknown address gets the whole 404 page, its title included. */
export default function Page({ params }: PageProps<"/[lang]/buying-guide">) {
  return (
    <Suspense>
      <Found params={params} />
    </Suspense>
  );
}
