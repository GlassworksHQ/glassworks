import Image from "next/image";
import Link from "next/link";
import { ListCard, PageHead, manage as m } from "@/components/Manage";
import { dashboards } from "@/lib/dashboards";
import { links } from "@/lib/links";
import { pageMetadata } from "@/lib/seo";
import s from "./gallery.module.css";

export const metadata = pageMetadata({
  title: "Home Assistant dashboard gallery",
  description: "Preview dashboards for phones, tablets and wall panels. Match your own entities in your browser and download editable Home Assistant YAML.",
  path: "/dashboards",
});

export default function Gallery() {
  return (
    <>
      <PageHead
        crumbs={<Link href="/blueprints#recipes">Dashboard starter prompts</Link>}
        title="Home Assistant dashboard gallery"
        lede="Pick a design for your screen. Match your entities here and keep editing the YAML in Home Assistant. You don’t need Glassworks or a sign-in to try it."
      />
      <div className={m.cols2}>
        {dashboards.map(d => (
          <Link key={d.slug} href={`/dashboards/${d.slug}`} className={`${m.tile} ${s.entry}`}>
            <Image src={`/dashboards/examples/${d.slug}/${d.cover}.jpg`} unoptimized width={d.slug === "rooms" ? 1280 : 1620}
              height={d.slug === "rooms" ? 800 : 1080} alt={`${d.title} in Vitro on an Android emulator with sample data`} />
            <small>{d.screen}</small>
            <h2>{d.title} ›</h2>
            <p>{d.description}</p>
            <small>{d.cards}</small>
          </Link>
        ))}
      </div>
      <p className={s.note}>
        Vitro previews on an Android emulator with sample data. Dashboards and artwork by aguilaair
        {" "}(<a href="/dashboards/LICENSE.txt">MIT license</a>).
      </p>
      <ListCard title="Share a dashboard" id="contribute">
        <p className={s.body}>
          Open a <a href={`${links.s1}/pulls`}>pull request on GitHub</a> using either example as a guide.
          Include the creator’s credit, source, license for the YAML and artwork, and screenshots with sample data.
          List screen sizes, Home Assistant versions, dependencies, setup and removal steps. Label emulator shots
          and report tests on physical panels separately.
        </p>
      </ListCard>
    </>
  );
}
