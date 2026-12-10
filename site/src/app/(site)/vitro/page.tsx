import Link from "next/link";
import { JsonLd } from "@/components/JsonLd";
import { KilnGlyph } from "@/components/Glyphs";
import { VitroAudit } from "@/components/VitroAudit";
import { VitroBlindTest } from "@/components/blog/VitroBlindTest";
import { Seal } from "@/components/clarity/Clarity";
import { ClarityChart } from "@/components/clarity/ClarityChart";
import { VitroStory } from "@/components/vitro/VitroStory";
import { CLARITY, clarityFor, rubric, vitroFor } from "@/lib/clarity";
import { frames, installLink, KILN } from "@/lib/frames";
import { getPosts } from "@/lib/docs";
import { links } from "@/lib/site";
import { breadcrumbLd, pageMetadata } from "@/lib/seo";
import { NATIVE_CORE_CARDS, NATIVE_HACS_CARDS, STORY_FRAME, storyFacts, timeText, timesText } from "@/lib/vitroPage";
import home from "../page.module.css";
import s from "./vitro.module.css";

export const metadata = pageMetadata({
  title: "Vitro: your Home Assistant dashboard, minus the browser",
  description:
    "Vitro is Glassworks' optional native Android renderer for the Home Assistant dashboard you already have. No browser process, nothing installed in Home Assistant. In Labs.",
  path: "/vitro",
});

/** The repo's files the page points at, on GitHub. */
const repoFile = (path: string) => `${links.s1}/blob/main/${path}`;

/** How a HACS card reads in the list: its name without `custom:`, and a note where Vitro draws part of it. */
const HACS_NOTES: Record<string, string> = {
  "custom:clock-weather-card": "with still icons",
  "custom:bubble-card": "separator and buttons",
  "custom:button-card": "without JS templates",
};

export default async function VitroPage() {
  const posts = await getPosts();
  const post = posts.find((p) => p.slug === "vitro" && !p.draft);
  const facts = storyFacts();
  const letters = [...rubric.grade.letters.map((l) => l.letter), rubric.grade.fallback.letter];
  const engineRows = frames
    .map((f) => ({ id: f.id, name: f.name, web: clarityFor(f.id), vitro: vitroFor(f) }))
    .filter((r) => r.vitro && (r.web.state === "graded" || r.vitro.state === "graded"));

  // Generic Android's install: Kiln's Android page, as on its frame page
  const generic = frames.find((f) => f.id === "generic-android");
  const androidInstall = generic ? installLink(generic) : undefined;

  const mushroom = NATIVE_HACS_CARDS.filter((t) => t.startsWith("custom:mushroom-"));
  const others = NATIVE_HACS_CARDS.filter((t) => !t.startsWith("custom:mushroom-"));
  const usableFactor = timesText(facts.web.usableMs, facts.vitro.usableMs);
  const ramSaved = `${Math.round((1 - facts.vitro.ramMb / facts.web.ramMb) * 100)}%`;
  const engine = (e: typeof facts.web) => ({
    grade: e.grade,
    ramMb: e.ramMb,
    restart: timeText(e.restartMs),
    usable: timeText(e.usableMs),
    updates: timeText(e.updatesMs),
    scrollFps: e.scrollFps,
  });

  return (
    <>
      <JsonLd nodes={[breadcrumbLd([{ name: "Vitro", path: "/vitro" }])]} />

      <VitroStory
        frame={facts.frame}
        web={engine(facts.web)}
        vitro={engine(facts.vitro)}
        usableFactor={usableFactor}
        ramSaved={ramSaved}
        coreCards={NATIVE_CORE_CARDS.length}
        hacsCards={NATIVE_HACS_CARDS.length}
        seals={{
          web: <Seal letter={facts.web.grade} size={84} quiet id="vitro-story-web" />,
          vitro: <Seal letter={facts.vitro.grade} size={84} id="vitro-story-vitro" />,
        }}
        frameHref={`/frames/${STORY_FRAME}`}
      />

      <div className={home.below}>
        {/* 1. See it move */}
        <section className={home.split} aria-labelledby="video-heading">
          <div className={home.splitCopy}>
            <span className={home.eyebrow}>SIDE BY SIDE, REAL TIME</span>
            <h2 id="video-heading" className={home.sectionH2}>
              Same panel, same dashboard, one less browser
            </h2>
            <p className={home.sectionLede}>
              Both halves are the same {facts.frame}, flicking through 120 cards and four live WebRTC cameras, then restarting and opening More info. On the left, the web
              engine slides at about 23 fps while the page underneath redraws {facts.web.scrollFps} times a second. On the right, Vitro draws every frame.
            </p>
            {post && (
              <div className={home.actions}>
                <Link href={post.url} className={home.textLink}>
                  Read the story behind Vitro →
                </Link>
              </div>
            )}
          </div>
          <div className={`glass ${s.videoCard}`}>
            <video
              controls
              playsInline
              muted
              preload="metadata"
              width={1280}
              height={720}
              poster="/blog/vitro/vitro-blog-poster.webp"
              aria-label={`Side-by-side comparison of the web engine and Vitro on the ${facts.frame}: scrolling 120 cards and four live cameras, a cold start, and More info taps`}
            >
              <source src="/blog/vitro/vitro-blog.mp4" type="video/mp4" />
            </video>
          </div>
        </section>

        {/* 2. Blind test */}
        <section className={home.band} aria-labelledby="blind-heading">
          <div className={home.sectionIntro}>
            <span className={home.eyebrow}>BROWSER OR VITRO?</span>
            <h2 id="blind-heading" className={home.sectionH2}>
              If you can&rsquo;t tell them apart, that&rsquo;s the point
            </h2>
            <p className={home.sectionLede}>
              Home Assistant&rsquo;s own browser render is the spec. Every pull request checks Vitro against it across 2,500+ card, layout and transition cases on 12
              Android CI shards. Try to pick the native one.
            </p>
          </div>
          <VitroBlindTest />
        </section>

        {/* 3. Clarity */}
        {engineRows.length > 0 && (
          <section className={home.split} aria-labelledby="clarity-heading">
            <div className={home.splitCopy}>
              <span className={home.eyebrow}>{CLARITY.toUpperCase()} BENCHMARK</span>
              <h2 id="clarity-heading" className={home.sectionH2}>
                Every panel, both engines, graded honestly
              </h2>
              <p className={home.sectionLede}>
                {CLARITY} runs the same reference dashboards on each panel with each engine: tap latency, scrolling, live updates, cameras and memory. The hollow dot
                is the web engine, the lit one is Vitro. Not every panel reaches A+, and the reports say why.
              </p>
              <div className={home.actions}>
                <Link href="/docs/clarity" className={home.textLink}>
                  How {CLARITY} grades work →
                </Link>
                <Link href="/frames" className={home.textLink}>
                  Compare all devices →
                </Link>
              </div>
            </div>
            <div className={`glass ${home.clarityCard}`}>
              <ClarityChart rows={engineRows} letters={letters} />
            </div>
          </section>
        )}

        {/* 4. Coverage */}
        <section className={home.band} aria-labelledby="coverage-heading">
          <div className={home.sectionIntro}>
            <span className={home.eyebrow}>WHAT DRAWS NATIVELY</span>
            <h2 id="coverage-heading" className={home.sectionH2}>
              The cards real dashboards use, drawn in Kotlin
            </h2>
            <p className={home.sectionLede}>
              Vitro reads your Lovelace config, themes, custom fonts and Jinja templates as they are. Cards it can&rsquo;t match faithfully go to an island instead
              of a guess, and a view whose cards all draw natively never starts a browser at all.
            </p>
          </div>

          <div className={s.stats}>
            <div className={`glass ${s.stat}`}>
              <b>{NATIVE_CORE_CARDS.length}</b>
              <span>built-in Home Assistant cards, plus the Home overview</span>
            </div>
            <div className={`glass ${s.stat}`}>
              <b>{NATIVE_HACS_CARDS.length}</b>
              <span>popular HACS cards</span>
            </div>
            <div className={`glass ${s.stat}`}>
              <b>15</b>
              <span>tile features, inline ones included</span>
            </div>
            <div className={`glass ${s.stat}`}>
              <b>7,447</b>
              <span>Material Design Icons</span>
            </div>
          </div>

          <div className={s.tiers}>
            <article className={`glass ${s.tier}`}>
              <span className={`${s.tierKey} ${s.k1}`}>Tier 1 · Native core</span>
              <h3>Home Assistant&rsquo;s own cards</h3>
              <p>
                Sections, masonry, panel and sidebar views, grids, stacks and visibility, the {NATIVE_CORE_CARDS.length} built-in cards, native More info dialogs, and
                WebRTC, HLS and MJPEG cameras. No JavaScript, no browser.
              </p>
            </article>
            <article className={`glass ${s.tier}`}>
              <span className={`${s.tierKey} ${s.k2}`}>Tier 2 · Native HACS</span>
              <h3>The HACS cards people actually install</h3>
              <ul className={s.chips}>
                <li>
                  Mushroom <small>every card but update</small>
                </li>
                {others.map((t) => (
                  <li key={t}>
                    {t.replace(/^custom:/, "")}
                    {HACS_NOTES[t] && <small>{HACS_NOTES[t]}</small>}
                  </li>
                ))}
              </ul>
              <p className={s.fine}>
                {mushroom.length} Mushroom cards and {others.length} others. Jinja templates stay live through Home Assistant&rsquo;s own template subscriptions.
              </p>
            </article>
            <article className={`glass ${s.tier}`}>
              <span className={`${s.tierKey} ${s.k3}`}>Tier 3 · Micro-islands</span>
              <h3>Everything else still works</h3>
              <p>
                Any other custom card runs in a tiny GeckoView island served from <code>127.0.0.1</code>, with a <code>hass</code> proxy and your theme, for that card
                alone. The rest of the view stays native. Vitro never uses Android&rsquo;s system WebView.
              </p>
            </article>
          </div>
        </section>

        {/* 5. Checker */}
        <VitroAudit />

        {/* 6. Try it */}
        <section id="try" className={home.band} aria-labelledby="try-heading">
          <div className={home.sectionIntro}>
            <span className={home.eyebrow}>TRY VITRO</span>
            <h2 id="try-heading" className={home.sectionH2}>
              Three steps, and one switch back
            </h2>
            <p className={home.sectionLede}>
              Vitro is in Labs: it&rsquo;s off by default, a crash guard drops back to the web engine if it can&rsquo;t start, and you can turn it off again anytime
              without touching Home Assistant.
            </p>
          </div>

          <ol className={`glass ${home.pipeline}`} aria-label="How to try Vitro">
            <li className={home.pipelineStep}>
              <span className={s.stepNum}>01</span>
              <div className={home.stepBody}>
                <h3>Check your dashboard</h3>
                <p>
                  Paste it into the <a href="#vitro-check">checker above</a> to see card by card what draws natively. To go fully native, the{" "}
                  <a href={repoFile(".agents/skills/vitro-native-dashboard/SKILL.md")}>vitro-native-dashboard agent skill</a> finds the blockers and helps convert them.
                </p>
              </div>
            </li>
            <li className={home.pipelineStep}>
              <span className={s.stepNum}>02</span>
              <div className={home.stepBody}>
                <h3>Install Glassworks</h3>
                <p>
                  Any Android 6+ tablet works, with no root: start from <Link href="/frames/generic-android">Generic Android</Link>. Wall panels like the Aqara S1 Plus
                  install from <a href={androidInstall?.href ?? KILN}>Kiln</a>. Already running Glassworks? Update from Settings → Updates in
                  Home Assistant.
                </p>
              </div>
            </li>
            <li className={home.pipelineStep}>
              <span className={s.stepNum}>03</span>
              <div className={home.stepBody}>
                <h3>Turn it on in Labs</h3>
                <p>
                  On the panel or its Manage page, open <b>Settings → Labs → Vitro renderer</b>. The app restarts on Vitro.
                </p>
              </div>
            </li>
          </ol>

          <div className={home.actions}>
            {androidInstall && (
              <a href={androidInstall.href} className={home.kilnBtn}>
                <KilnGlyph />
                Install on Android ↗
              </a>
            )}
            <Link href="/docs/vitro" className={home.textLink}>
              Try Vitro, step by step →
            </Link>
            <a href={repoFile("engines/engine-vitro/README.md")} className={home.textLink}>
              How Vitro works ↗
            </a>
          </div>
        </section>

        <div className={`glass ${home.devCallout}`}>
          <div className={home.devCopy}>
            <span className={home.eyebrow}>MPL-2.0 · NOTHING INSTALLED IN HOME ASSISTANT</span>
            <h2>No integration, no companion server, no rebuilt dashboard</h2>
            <p>
              Vitro is part of the open Glassworks core, behind the same engine contract as the web engine. Home Assistant stays the brain and your dashboard stays
              in Home Assistant. Found a card that looks a pixel off? Tell us.
            </p>
          </div>
          <div className={home.devActions}>
            <a href={`${links.s1}/discussions`} className={home.devPrimary}>
              Share feedback ↗
            </a>
            <Link href="/docs/engine-contract" className={home.textLink}>
              The engine contract →
            </Link>
          </div>
        </div>
      </div>
    </>
  );
}
