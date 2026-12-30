import { Suspense } from "react";
import { GalleryPage, galleryMetadata } from "@/app/(site)/dashboards/GalleryPage";
import { langParams } from "@/i18n/params";

/* Every page here is built ahead of time, so nothing waits on the address. */
export const instant = false;

export async function generateMetadata({ params }: PageProps<"/[lang]/dashboards">) {
  return galleryMetadata((await langParams(params)).lang);
}

async function Found({ params }: Pick<PageProps<"/[lang]/dashboards">, "params">) {
  return <GalleryPage lang={(await langParams(params)).lang} />;
}

/* Inside <Suspense>, so an unknown address gets the whole 404 page, its title included. */
export default function Page({ params }: PageProps<"/[lang]/dashboards">) {
  return (
    <Suspense>
      <Found params={params} />
    </Suspense>
  );
}
