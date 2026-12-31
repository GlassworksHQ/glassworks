import { PANES, STAGE_TEXT } from "@glassworks/frame-card";
import type { ReactNode } from "react";
import { Row, manage as m } from "@/components/Manage";
import { DocsLandingTabs } from "@/components/docs/DocsLandingTabs";
import { SearchButton } from "@/components/search/SearchButton";
import { getDocs, type DocItem } from "@/lib/docs";
import { researchUrl } from "@/lib/docs/research";
import { frames, listedFrames } from "@/lib/frames";
import { pageMetadata } from "@/lib/seo";
import d from "@/components/docs/Docs.module.css";
import "@/components/docs/prose.css";

export const metadata = pageMetadata({
  title: "Docs",
  description: "Glassworks documentation: user guides for setting up and running a panel, developer references for building frames and panes, and hardware research notes.",
  path: "/docs",
});

function Icon({ name }: { name: string }) {
  return (
    <span className={d.cardIcon} aria-hidden="true">
      {/* eslint-disable-next-line @next/next/no-img-element */}
      <img className="md-on-light" src={`/brand/icon-${name}-on-light.svg`} alt="" width={30} height={30} />
      {/* eslint-disable-next-line @next/next/no-img-element */}
      <img className="md-on-dark" src={`/brand/icon-${name}-on-dark.svg`} alt="" width={30} height={30} />
    </span>
  );
}

function Card({ id, icon, title, lede, children, wide = false }: { id: string; icon: string; title: string; lede: string; children: ReactNode; wide?: boolean }) {
  return (
    <section className={`${m.card} ${m.list}`} aria-labelledby={id} style={wide ? { marginBottom: 16 } : { marginBottom: 0 }}>
      <div className={d.cardHead}>
        <Icon name={icon} />
        <h2 id={id}>{title}</h2>
      </div>
      <p className={d.cardLede}>{lede}</p>
      {wide ? <div className={d.wideRows}>{children}</div> : children}
    </section>
  );
}

const rows = (docs: DocItem[]) => docs.map((doc) => <Row key={doc.url} href={doc.url} title={doc.label ?? doc.title} />);

export default async function DocsHome() {
  const docs = await getDocs();
  const of = (section: string) => docs.filter((x) => x.section === section);
  const byUrls = (urls: string[]) => urls.map((u) => docs.find((x) => x.url === u)).filter((x): x is DocItem => Boolean(x));

  const dailyFeatures = of("user").filter((x) => !x.frame && x.url !== "/docs/getting-started");
  const architectureDocs = byUrls(["/docs/principles", "/docs/what-makes-a-pane", "/docs/frames", "/docs/frame-agent", "/docs/core/pane-api", "/docs/manage-api", "/docs/mcp"]);
  const kilnDocs = byUrls(["/docs/kiln", "/docs/kiln/design", "/docs/kiln/images"]);
  const opsDocs = byUrls(["/docs/secrets", "/docs/perf", "/docs/frames/aqara-s1-plus/radio", "/docs/size", "/docs/ci", "/docs/releasing", "/docs/branding", "/docs/legal", "/changelog"]);
  const libraries = docs.filter((x) => x.url.startsWith("/docs/libraries/"));
  const notes = of("notes").filter((n) => n.url !== "/docs/notes");
  const frameNotes = frames
    .map((f) => ({ frame: f, count: notes.filter((n) => n.frame === f.id).length }))
    .filter((x) => x.count > 0);

  return (
    <>
      <header className={d.landingHead}>
        <span className="label">Docs</span>
        <h1 className={d.landingH1}>Glassworks documentation</h1>
        <p className={m.lede}>Pick a track below to set up your wall panel, build a new frame or pane, or browse our hardware research.</p>
        <SearchButton variant="big" />
      </header>

      <DocsLandingTabs
        user={
          <>
            <div className={d.trackHead}>
              <span className="label">User Guide</span>
              <p>Everything you need to install Glassworks, pair your panel with Home Assistant, and get the most out of it every day.</p>
            </div>
            <div className={d.cards}>
              <Card id="start" icon="frame" title="Get started & supported devices" lede="Follow the quickstart or jump straight to your hardware's install guide.">
                <Row href="/docs/getting-started" title="Getting Started" end={<em>Start here</em>} />
                {listedFrames.map((f) => {
                  const guides = of("user").filter((x) => x.frame === f.id).length - 1;
                  return (
                    <Row
                      key={f.id}
                      href={`/docs/frames/${f.id}`}
                      title={f.name}
                      end={<em>{[STAGE_TEXT[f.status], guides > 0 ? `${guides} guides` : ""].filter(Boolean).join(" · ")}</em>}
                    />
                  );
                })}
                <Row href="/blueprints#recipes" title="Dashboard starter prompts" end={<em>Copy &amp; customize</em>} />
              </Card>
              <Card id="features" icon="core" title="Daily features" lede="Manage your panel, use voice and timers, stream music, and automate with Home Assistant.">
                {rows(dailyFeatures)}
              </Card>
            </div>
          </>
        }
        developers={
          <>
            <div className={d.trackHead}>
              <span className="label">Developers &amp; Hardware Makers</span>
              <p>Design principles, architecture, standalone libraries, Kiln recipes, security, and project operations.</p>
            </div>
            <div className={d.cards}>
              <Card id="build" icon="pane" title="Architecture, frames & panes" lede="Port a new wall panel, build a pane plugin, or reuse our MIT libraries.">
                {rows(architectureDocs)}
                <Row href="/docs/panes" title="Panes" end={<em>{PANES.length}</em>} />
                <Row href="/docs/libraries" title="Standalone libraries" end={<em>{libraries.length} · MIT</em>} />
                {rows(kilnDocs)}
              </Card>
              <Card id="ops" icon="core" title="Security & project operations" lede="Keystore security, APK budgets, CI workflows, releases, brand assets, and legal notes.">
                {rows(opsDocs)}
              </Card>
            </div>
          </>
        }
        research={
          <>
            <div className={d.trackHead}>
              <span className="label">Hardware Research</span>
              <p>Teardowns, bring-up playbooks, protocol captures, and dated hardware measurements straight from our bench.</p>
            </div>
            <div className={d.cards}>
              <Card id="notes-general" icon="kiln" title="General research & history" lede="How the project started, general bring-up guides, and shared protocol investigations.">
                <Row href="/docs/notes" title="How we got here" end={<em>Overview</em>} />
                {rows(notes.filter((n) => !n.frame).slice(0, 6))}
                <Row href="/research" title={`Browse all ${notes.length} research notes`} />
              </Card>
              <Card id="notes-frames" icon="frame" title="Research by device" lede="Boot chains, teardowns, board revisions, and dead ends per hardware frame.">
                {frameNotes.map(({ frame, count }) => (
                  <Row key={frame.id} href={researchUrl(frame.id)} title={frame.name} end={<em>{count} notes</em>} />
                ))}
              </Card>
            </div>
          </>
        }
      />
    </>
  );
}
