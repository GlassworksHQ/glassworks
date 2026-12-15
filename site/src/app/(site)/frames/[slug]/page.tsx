import type { Metadata } from "next";
import Link from "next/link";
import { notFound } from "next/navigation";
import { Suspense } from "react";
import { HeroModel } from "@/components/FrameCard";
import { RatingLabel, RatingValue, SpecLabel, paneIcon } from "@/components/DeviceBits";
import { FactRow, ListCard, Row, Sq, StageChip, manage as m } from "@/components/Manage";
import { BaseGlyph, BookGlyph, CreditGlyph, DownloadGlyph, KilnGlyph, SensorGlyph, DeviceGlyph, AppsGlyph, UndoGlyph, KeyGlyph } from "@/components/Glyphs";
import { ClarityChipLink } from "@/components/clarity/ClarityChipLink";
import { ClarityPanel } from "@/components/clarity/Clarity";
import { CompletenessPanel } from "@/components/completeness/Completeness";
import { StarOnGitHub } from "@/components/StarOnGitHub";
import { RecipeList } from "@/components/Recipes";
import { clarityFor, lostDecides, ms, vitroFor, type Clarity } from "@/lib/clarity";
import { NATIVE_CORE_CARDS, NATIVE_HACS_CARDS } from "@/lib/vitroPage";
import { downloadLink, frameById, frames, installLink } from "@/lib/frames";
import { obtainiumLink } from "@/lib/obtainium";
import { recipesForFrame } from "@/lib/recipes";
import { getDocs } from "@/lib/docs";
import { researchUrl } from "@/lib/docs/research";
import { completeness, testedText } from "@glassworks/frame-card";
import { tierLabel, frameSeo, ratingKeys, ships, type Support } from "@/lib/frameText";
import { JsonLd } from "@/components/JsonLd";
import { breadcrumbLd, pageMetadata } from "@/lib/seo";
import { panesForDevice } from "@/lib/site";
import { support } from "@/lib/paneSupport";
import s from "./device.module.css";

export function generateStaticParams() {
  return frames.map((f) => ({ slug: f.id }));
}

export async function generateMetadata(props: PageProps<"/frames/[slug]">): Promise<Metadata> {
  const { slug } = await props.params;
  const d = frameById(slug);
  if (!d) notFound();
  return pageMetadata({
    ...frameSeo(d),
    path: `/frames/${d.id}`,
    image: { path: `/frames/${d.id}/card.png`, alt: `${d.name}, a Glassworks frame` },
  });
}

type Params = PageProps<"/frames/[slug]">["params"];

/* The slug is URL data, so it's read inside <Suspense> to keep navigations
   instant. All frames are prerendered, so the fallback only shows briefly on
   an unprefetched client navigation. */
export default function DevicePage(props: PageProps<"/frames/[slug]">) {
  return (
    <Suspense fallback={<div className={s.fallback} aria-busy="true" />}>
      <Device params={props.params} />
    </Suspense>
  );
}

const RANK: Record<Support, number> = { stable: 0, beta: 1, alpha: 2, development: 3, planned: 4, depends: 5, unknown: 6, no: 7 };

function usableTime(c: Clarity | null) {
  const page = c?.state === "graded" ? c.summary.pages?.heavy : undefined;
  return page && !lostDecides(page) ? page.usable_ms : undefined;
}

async function Device({ params }: { params: Params }) {
  const { slug } = await params;
  const d = frameById(slug);
  if (!d) notFound();
  const install = installLink(d);
  const obtainium = obtainiumLink(d);
  const download = downloadLink(d);
  const base = d.base ? frameById(d.base) : undefined;
  const c = clarityFor(d.id);
  const v = vitroFor(d);
  const webTime = usableTime(c);
  const vitroTime = usableTime(v);
  const hasReport = c.state !== "none" || v != null;
  const android = d.id === "generic-android";
  const mirror = d.id === "lululemon-mirror";
  const dock = d.model.parts?.some(part => part.kind === "dock");
  const featured = ["Radio", "Presence", "Audio", "Screen", "SoC", "Android"]
    .map(key => d.specs.find(spec => spec.label === key && spec.value !== "None"))
    .filter(spec => spec !== undefined)
    .slice(0, dock ? 2 : 3);
  const live = ships(d.status);
  const done = completeness(d, { base, clarity: c.state === "graded" ? (c.grade.grade ?? undefined) : undefined });

  const rows = panesForDevice(d.id)
    .map((p) => ({ p, ...support(d, p.id) }))
    .sort((a, b) => RANK[a.support] - RANK[b.support] || a.p.name.localeCompare(b.p.name, "en"));
  const runs = rows.filter((r) => r.support !== "no");
  const running = rows.filter((r) => ships(r.support)).length;
  const relay = runs.find(row => row.p.frame === d.id && row.p.id === "relay" && ships(row.support));
  const all = await getDocs();
  const guides = all.filter((x) => x.frame === d.id && x.section !== "notes" && x.url !== `/docs/frames/${d.id}`);
  const notes = all.filter((x) => x.frame === d.id && x.section === "notes");
  const installGuide = guides.find(g => g.url.endsWith("/install"))?.url ??
    (download ? "/docs/frames/generic-android#install" : undefined);
  const matchingRecipes = recipesForFrame(d);

  return (
    <article className={s.page}>
      <JsonLd
        nodes={[
          breadcrumbLd([
            { name: "Frames", path: "/frames" },
            { name: d.name, path: `/frames/${d.id}` },
          ]),
        ]}
      />
      <header className={s.hero} data-mount-type={d.model.mount}>
        <div className={s.copy}>
          <div className={s.eyebrow}>
            <Link href="/frames">Devices</Link> / {tierLabel(d)}
            <StageChip support={d.status} />
          </div>
          <h1>{d.name}</h1>
          {d.aka && <p className={s.aka}>{d.aka}</p>}
          <p className={s.lede}>
            {android ? "Give your tablet or phone a dedicated Home Assistant dashboard. Install Glassworks like any other Android app."
              : mirror ? "Put your Home Assistant dashboard behind the glass. The front camera can wake the display as you approach."
              : dock ? "Take your dashboard from the charging dock to the couch. Home Assistant knows when you lift the tablet and when you put it back."
              : d.summary}
          </p>
          {d.tested && (
            <p className={s.tested}>
              {testedText(d.tested)}.{d.tested.report && <> <a href={d.tested.report}>Read the report →</a></>}
            </p>
          )}
          {!mirror && d.notice && <p className={s.notice}>{d.notice}</p>}
          {mirror && <p className={s.notice}>Only the original Qualcomm MSM8916 model is supported. Choose the stock install to keep lululemon’s system. Flashing the full image removes it permanently.</p>}
          <div className={s.acts}>
            {download ? (
              <a href={download.href} className={`${m.btn} ${s.download}`}><DownloadGlyph />Download APK</a>
            ) : install && (
              <a href={install.href} className={`${m.btn} ${install.kiln ? m.btnKiln : ""}`}>
                {install.kiln ? <><KilnGlyph />Install with Kiln</> : <>Open {new URL(install.href).host} ↗</>}
              </a>
            )}
            <a className={s.jump} href="#installation">{download ? "Setup options" : "Before you install"} ↓</a>
          </div>
          <StarOnGitHub />
        </div>
        <div className={s.showcase}>
          <div className={s.model}><HeroModel f={d} /></div>
        </div>
        <dl className={s.highlights}>
          {relay ? (
            <>
              <div><dt><BaseGlyph />Relay &amp; wall switch</dt><dd><Link href={`/panes/${relay.p.id}`}>Control the built-in mains relay and read the wired wall switch in Home Assistant ↗</Link></dd></div>
              <div><dt><DeviceGlyph />4 bezel buttons &amp; LEDs</dt><dd>All 4 physical buttons and their LEDs are supported: configure each as HA press/long-press events, switches, or local relay toggles.</dd></div>
              <div><dt><SensorGlyph />Radar</dt><dd>Wake the screen as you approach and adjust brightness with ambient light.</dd></div>
            </>
          ) : android ? (
            <>
              <div><dt><AppsGlyph />Compatibility</dt><dd>Android 8 and up, with a legacy build for Android 6 and 7.</dd></div>
              <div><dt><KeyGlyph />Installation</dt><dd>Install directly on the device or use Kiln over USB. No root required.</dd></div>
              <div><dt><UndoGlyph />Removal</dt><dd>Uninstall the app to go back to your usual setup.</dd></div>
            </>
          ) : (
            <>
              {dock && <div><dt><BaseGlyph />Charging dock</dt><dd><Link href="/docs/esphome#docked">Run an automation when you lift the tablet ↗</Link></dd></div>}
              {featured.map(spec => (
                <div key={spec.label}>
                  <dt><SpecLabel label={spec.label} /></dt>
                  <dd>{spec.value}</dd>
                </div>
              ))}
            </>
          )}
        </dl>
      </header>

      {d.unverified && <p className={s.notice}>These details come from public writeups and haven’t been verified on hardware yet.</p>}

      {hasReport && (
        <section className={s.section} id="performance" aria-labelledby="performance-title">
          <div className={s.performance}>
            <div>
              <h2 className={s.heading} id="performance-title">Dashboard performance</h2>
              {webTime && vitroTime ? (
                <p>Time until the dashboard was ready to use on this device, with 120 cards and four live camera feeds.</p>
              ) : <p>Clarity grades how quickly dashboards load and respond on this device.</p>}
              {v && (
                <p className={s.vitroNote}>
                  Using custom cards? Vitro draws {NATIVE_CORE_CARDS.length} built-in cards and {NATIVE_HACS_CARDS.length} popular HACS cards natively, with automatic fallback for other custom cards.
                </p>
              )}
              <div className={s.perfLinks}>
                {c.state === "graded" && v?.state === "graded" && c.grade.grade && v.grade.grade ? (
                  <ClarityChipLink>Clarity grades · Browser {c.grade.grade} → Vitro {v.grade.grade}</ClarityChipLink>
                ) : v && <Link href="/vitro">Explore Vitro in Labs →</Link>}
                {v && <Link href="/vitro#vitro-check">Check your dashboard YAML locally →</Link>}
              </div>
            </div>
            {webTime && vitroTime ? (
              <div className={s.timings}>
                {[{ name: "Browser", time: webTime }, { name: "Vitro", time: vitroTime }].map(row => (
                  <div key={row.name}>
                    <div className={s.measure}><span>{row.name}</span><strong>{ms(row.time)}</strong></div>
                    <div className={s.track}><span style={{ width: `${row.time / Math.max(webTime, vitroTime) * 100}%` }} /></div>
                  </div>
                ))}
              </div>
            ) : null}
          </div>
          <ClarityPanel frame={d} vitroHref="/vitro#try" checkHref="/vitro#vitro-check" />
        </section>
      )}

      <section id="installation" className={s.section} aria-labelledby="install-title">
        <div className={s.install}>
          <div>
            <h2 className={s.heading} id="install-title">Before you install</h2>
            {mirror ? (
              <p>The stock install resets app data and creates a restore point for lululemon’s system. The ratings below cover the full image, which permanently replaces the original system. Its recovery option is plain Lemon Glass Panes.</p>
            ) : (
              <p>{android ? "Download the APK on your tablet or connect it to a computer for guided setup with Kiln." : install ? d.install.how : `Not in Kiln yet. ${d.install.how}`}
                {base && <> This model uses the <Link href={`/frames/${base.id}`}>{base.name}</Link> app.</>}
              </p>
            )}
          </div>
          <div className={s.acts}>
            {install && (
              <a href={install.href} className={`${m.btn} ${install.kiln ? m.btnKiln : ""}`}>
                {install.kiln ? <><KilnGlyph />{download ? "Install over USB" : "Install with Kiln"}</> : <>Open {new URL(install.href).host} ↗</>}
              </a>
            )}
            {obtainium && (
              <a href={obtainium.href} className={m.btn}>
                <DownloadGlyph />
                Install with Obtainium
              </a>
            )}
            {installGuide && (
              <Link href={installGuide} className={m.btn}>
                <BookGlyph />
                Install guide
              </Link>
            )}
            {d.project && (
              <a href={d.project.href} className={m.btn}>
                {d.project.name} ↗
              </a>
            )}
          </div>
        </div>
        <section className={`${m.card} ${m.list}`} aria-labelledby="changes">
          <div className={s.changesHead}>
            <h2 id="changes">{live ? "What installing changes" : "What installing will change"}</h2>
            {d.ratingsNote && <span>{d.ratingsNote}</span>}
          </div>
          <dl className={s.kvs}>
            {ratingKeys.map((k) => (
              <div key={k} className={s.kv}>
                <dt>
                  <RatingLabel field={k} />
                </dt>
                <dd>
                  <RatingValue field={k} rating={d.ratings[k]} />
                </dd>
              </div>
            ))}
          </dl>
          {/* a tested device's dated run on a real unit is the install these ratings describe */}
          {((!live && !d.run?.on) || d.unverified) && <p className={s.expected}>Expected—we haven&rsquo;t run this on hardware yet.</p>}
        </section>
      </section>

      <section className={s.section} aria-labelledby="support-heading">
        <h2 id="support-heading" className={s.heading}>What works on this device</h2>
        <div className={m.cols2}>
          <ListCard id="panes" title="Features" aside={<span>{live ? running ? `${running} supported` : "Varies by hardware" : `${runs.length} planned`}</span>}>
            {runs.map(({ p, support: sup, note }) => {
              const Icon = paneIcon[p.id];
              return (
                <Row
                  key={p.id}
                  href={`/panes/${p.id}`}
                  lead={
                    <Sq>
                      <Icon />
                    </Sq>
                  }
                  title={p.name}
                  sub={note ?? p.does}
                  end={<StageChip support={sup} />}
                />
              );
            })}
          </ListCard>
          <div>
            <ListCard id="hardware" title="Hardware">
              {d.specs.map((sp) => (
                <FactRow key={sp.label} label={<SpecLabel label={sp.label} />} value={sp.value} />
              ))}
            </ListCard>
            <ListCard id="frame-docs" title="Guides and research" aside={<Link href={`/docs/frames/${d.id}`}>All docs ›</Link>}>
              {guides.map((g) => (
                <Row key={g.url} href={g.url} title={g.label ?? g.title} sub={g.toc.filter((t) => t.depth === 2).slice(0, 3).map((t) => t.text.replace(/\s*\(.*?\)/g, "")).join(", ")} />
              ))}
              {notes.length > 0 && <Row href={researchUrl(d.id)} title="Research" sub={`${notes.length} engineering notes`} />}
              {!guides.length && !notes.length && <Row href={`/docs/frames/${d.id}`} title="About this frame" sub="What it is and how it's put together" />}
            </ListCard>
          </div>
        </div>

        {!hasReport && <ClarityPanel frame={d} />}
        <details className={s.checklist}>
          <summary>View the hardware and software checklist</summary>
          <CompletenessPanel c={done} community={d.tested?.by === "community"} />
        </details>
      </section>

      {matchingRecipes.length > 0 && (
        <section style={{ marginBottom: 24 }} aria-labelledby="frame-recipes">
          <div className={s.recipeHead}>
            <h2 id="frame-recipes" className={s.heading}>
              Dashboard starter prompts
            </h2>
            <Link href="/blueprints#recipes">
              All blueprints &amp; prompts ›
            </Link>
          </div>
          <RecipeList recipes={matchingRecipes} compact />
        </section>
      )}

      {d.credits && d.credits.length > 0 && (
        <ListCard id="credits" title="Built on community work" aside={<span>Thank you</span>}>
          {d.credits.map((c) => (
            <div key={c.id} className={`${m.row} ${s.credit}`}>
              <Sq>
                <CreditGlyph />
              </Sq>
              <span className={m.rt}>
                <b>
                  <a href={c.project.href}>{c.project.name}</a> · {c.what}
                </b>
                <span>
                  By <a href={c.who.href}>{c.who.name}</a>
                  {c.licence && <> · {c.licence}</>}
                </span>
                <span className={s.uses}>{c.uses}</span>
                {c.quote && (
                  <span className={s.quote}>
                    <q cite={c.quote.href}>{c.quote.text}</q> <a href={c.quote.href}>Their words</a>
                  </span>
                )}
              </span>
            </div>
          ))}
        </ListCard>
      )}

      <p className={s.back}>
        <Link href="/frames">← All devices</Link>
        <Link href="/frames#compare">Compare devices →</Link>
      </p>
    </article>
  );
}
