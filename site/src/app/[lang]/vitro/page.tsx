import { Suspense } from "react";
import { VitroPage, vitroMetadata } from "@/app/(site)/vitro/VitroPage";
import { langParams } from "@/i18n/params";

/* Every page here is built ahead of time, so nothing waits on the address. */
export const instant = false;

export async function generateMetadata({ params }: PageProps<"/[lang]/vitro">) {
  return vitroMetadata((await langParams(params)).lang);
}

async function Found({ params }: Pick<PageProps<"/[lang]/vitro">, "params">) {
  return <VitroPage lang={(await langParams(params)).lang} />;
}

/* Inside <Suspense>, so an unknown address gets the whole 404 page, its title included. */
export default function Page({ params }: PageProps<"/[lang]/vitro">) {
  return (
    <Suspense>
      <Found params={params} />
    </Suspense>
  );
}
