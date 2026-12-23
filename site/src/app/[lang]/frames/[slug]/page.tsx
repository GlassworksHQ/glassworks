import { Suspense } from "react";
import { DevicePage, deviceMetadata } from "@/app/(site)/frames/[slug]/DevicePage";
import { frames } from "@/lib/frames";
import s from "@/app/(site)/frames/[slug]/device.module.css";
import { langParams } from "@/i18n/params";

/* Every page here is built ahead of time, so nothing waits on the address. */
export const instant = false;

type Props = PageProps<"/[lang]/frames/[slug]">;

export function generateStaticParams() {
  return frames.map((x) => ({ slug: x.id }));
}

export async function generateMetadata({ params }: Props) {
  const { lang, slug } = await langParams(params);
  return deviceMetadata(lang, slug);
}

async function Found({ params }: Pick<Props, "params">) {
  const { lang, slug } = await langParams(params);
  return <DevicePage lang={lang} slug={slug} />;
}

export default function Page({ params }: Props) {
  return (
    <Suspense fallback={<div className={s.fallback} aria-busy="true" />}>
      <Found params={params} />
    </Suspense>
  );
}
