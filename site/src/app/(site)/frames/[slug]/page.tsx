import { Suspense } from "react";
import { frames } from "@/lib/frames";
import { DevicePage, deviceMetadata } from "./DevicePage";
import s from "./device.module.css";

type Props = PageProps<"/frames/[slug]">;

export function generateStaticParams() {
  return frames.map((x) => ({ slug: x.id }));
}

export async function generateMetadata({ params }: Props) {
  return deviceMetadata("en", (await params).slug);
}

async function Found({ params }: Pick<Props, "params">) {
  return <DevicePage lang="en" slug={(await params).slug} />;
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
