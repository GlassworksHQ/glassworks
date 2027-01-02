import Link from "next/link";
import { StackStory } from "@/components/StackStory";
import { JsonLd } from "@/components/JsonLd";
import { FrameGlyph, PaneGlyph, ChipGlyph } from "@/components/Glyphs";
import { apiReferences } from "@/lib/apiDocs";
import { getDocs } from "@/lib/docs";
import libraries from "@/lib/libraries.json";
import { release } from "@/lib/release";
import { breadcrumbLd, pageMetadata } from "@/lib/seo";
import { LibraryBrowser } from "./LibraryBrowser";
import s from "./developers.module.css";

export const metadata = pageMetadata({
  title: "Developers",
  description: "Explore the Glassworks stack, add Android hardware, write a pane or use standalone MIT libraries in your own Home Assistant project.",
  path: "/developers",
});

const paths = [
  { href: "/docs/frames", title: "Add a device", Icon: FrameGlyph, text: "Write a frame for a panel, tablet or mirror." },
  { href: "/docs/core/pane-api", title: "Build a pane", Icon: PaneGlyph, text: "Add entities, setup steps or overlays." },
  { href: "#libraries", title: "Use a library", Icon: ChipGlyph, text: "Bring one feature into your own app." },
];

export default async function DevelopersPage() {
  const [docs, latest] = await Promise.all([getDocs(), release()]);
  const libraryDocs = docs.filter((doc) => doc.url.startsWith("/docs/libraries/"));
  const meta = new Map<string, { description: string; status?: string }>(libraries.map((lib) => [lib.name, lib]));
  const order = new Map(libraries.map((lib, index) => [lib.name, index]));
  const refs = apiReferences();
  const packages = libraryDocs
    .filter((doc) => {
      const name = doc.url.slice("/docs/libraries/".length);
      const api = refs.get(name);
      const publishedLibrary = Boolean(api && api.kind !== "unreleased") && !name.endsWith("-cli");
      return publishedLibrary || meta.has(name);
    })
    .sort((a, b) => {
      const nameA = a.url.slice("/docs/libraries/".length);
      const nameB = b.url.slice("/docs/libraries/".length);
      const orderA = order.get(nameA) ?? Number.MAX_SAFE_INTEGER;
      const orderB = order.get(nameB) ?? Number.MAX_SAFE_INTEGER;
      return orderA - orderB || nameA.localeCompare(nameB);
    })
    .map((doc) => {
      const name = doc.url.slice("/docs/libraries/".length);
      const known = meta.get(name);
      const api = refs.get(name);
      const coordinate = api?.kind === "site" ? api.coordinate : undefined;
      return {
        name,
        description: known?.description ?? doc.summary,
        status: known?.status,
        href: doc.url,
        api: api && api.kind !== "unreleased" ? api.href : undefined,
        platform: doc.file.startsWith("libs/") ? "Kotlin" : "TypeScript",
        install: coordinate && (coordinate.startsWith("@") ? `npm install ${coordinate}` : `implementation("${coordinate}")`),
      };
    });

  return (
    <>
      <JsonLd nodes={[breadcrumbLd([{ name: "Developers", path: "/developers" }])]} />
      <StackStory release={{ version: latest.version, href: latest.href }} />
      <nav className={s.paths} id="build" aria-label="Build with Glassworks">
        {paths.map(({ href, title, Icon, text }) => (
          <Link key={href} href={href}>
            <Icon width={28} height={28} />
            <span><b>{title} <span aria-hidden="true">→</span></b>{text}</span>
          </Link>
        ))}
      </nav>
      <LibraryBrowser packages={packages} />
      <section className={s.foundation} aria-labelledby="why">
        <div>
          <h2 id="why">What stays open?</h2>
          <p>The core uses MPL-2.0. If you distribute changes to its files, share those changes under the same license. Your own frames and panes can remain private. The standalone libraries use MIT.</p>
          <Link href="/docs/core/pane-api#licence">Licensing guide →</Link>
        </div>
        <nav aria-label="Architecture and research">
          <Link href="/docs/why-glassworks">Technical overview →</Link>
          <Link href="/docs/principles">Project principles →</Link>
          <Link href="/docs/frame-agent">The frame agent →</Link>
          <Link href="/research">Hardware research →</Link>
        </nav>
      </section>
    </>
  );
}
