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
  title: "Vitro: your Home Assistant dashboard, without the browser",
  description:
    "Vitro is an optional Labs mode in Glassworks that draws your existing Home Assistant dashboard right on any wall panel or tablet, without a web browser. Nothing to install in Home Assistant.",
  path: "/vitro",
});

/** The repo's files the page points at, on GitHub. */
const repoFile = (path: string) => `${links.s1}/blob/main/${path}`;

/** How a HACS card reads in the list: its name without `custom:`, and a note where Vitro draws part of it. */
const HACS_NOTES: Record<string, string> = {
  "custom:clock-weather-card": "still weather icons",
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
              Same panel, same dashboard, no browser
            </h2>
            <p className={home.sectionLede}>
              Both sides are the same panel running the same dashboard: scrolling through 120 cards and four live cameras, then restarting and tapping into More
              info. On the left, the browser looks like about 23 frames a second on screen while the page only repaints {facts.web.scrollFps} times a second. On
              the right, Vitro runs at {facts.vitro.scrollFps} frames a second, roughly 2.5× smoother on screen.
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
              aria-label="Side-by-side comparison of the web browser and Vitro on the same panel: scrolling 120 cards and four live cameras, restarting the app, and opening More info"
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
              Vitro is built to look just like Home Assistant in a browser. Every update runs 2,500+ side-by-side comparison checks against Home Assistant on 12
              test machines. See if you can spot which screenshot is Vitro.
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
                Every panel tested both ways, graded honestly
              </h2>
              <p className={home.sectionLede}>
                {CLARITY} tests each panel on the same dashboards, both in the browser and with Vitro: tap speed, scrolling, live updates, cameras, and memory.
                The hollow dot is the browser, and the glowing dot is Vitro. Not every panel gets an A+, and each report explains why.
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
            <span className={home.eyebrow}>WHAT VITRO DRAWS</span>
            <h2 id="coverage-heading" className={home.sectionH2}>
              The cards real dashboards actually use
            </h2>
            <p className={home.sectionLede}>
              Vitro uses your existing Home Assistant dashboard, themes, custom fonts, and templates as they are. Cards it doesn&rsquo;t draw itself run in a
              small built-in web view instead of guessing, and when every card on a screen is native, no browser opens at all.
            </p>
          </div>

          <div className={s.stats}>
            <div className={`glass ${s.stat}`}>
              <b>{NATIVE_CORE_CARDS.length}</b>
              <span>built-in Home Assistant cards, plus the Home overview</span>
            </div>
            <div className={`glass ${s.stat}`}>
              <b>{NATIVE_HACS_CARDS.length}</b>
              <span>popular HACS custom cards</span>
            </div>
            <div className={`glass ${s.stat}`}>
              <b>15</b>
              <span>tile features, inline ones included</span>
            </div>
            <div className={`glass ${s.stat}`}>
              <b>7,447</b>
              <span>Material Design icons</span>
            </div>
          </div>

          <div className={s.tiers}>
            <article className={`glass ${s.tier}`}>
              <span className={`${s.tierKey} ${s.k1}`}>Built-in cards</span>
              <h3>Home Assistant&rsquo;s own cards</h3>
              <p>
                Sections, masonry, panel, and sidebar layouts, grids, stacks, visibility rules, {NATIVE_CORE_CARDS.length} built-in cards (plus webpage iframes
                via a small web view), More info popups, and live cameras. No browser needed.
              </p>
            </article>
            <article className={`glass ${s.tier}`}>
              <span className={`${s.tierKey} ${s.k2}`}>Popular HACS cards</span>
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
                {mushroom.length} Mushroom cards and {others.length} others. Templates stay live automatically through Home Assistant.
              </p>
            </article>
            <article className={`glass ${s.tier}`}>
              <span className={`${s.tierKey} ${s.k3}`}>Automatic fallback</span>
              <h3>Everything else still works</h3>
              <p>
                Cards Vitro doesn&rsquo;t draw itself still work: they run in a small built-in web view just for that card, keeping your theme and live data.
                Every other card on the screen stays fast and native.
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
              Vitro is in Labs and off by default. If anything goes wrong on startup, Glassworks automatically switches back to the browser, and you can turn
              Vitro off yourself anytime without touching Home Assistant.
            </p>
          </div>

          <ol className={`glass ${home.pipeline}`} aria-label="How to try Vitro">
            <li className={home.pipelineStep}>
              <span className={s.stepNum}>01</span>
              <div className={home.stepBody}>
                <h3>Check your dashboard</h3>
                <p>
                  Paste your dashboard into the <a href="#vitro-check">checker above</a> to see card by card what Vitro draws itself. Want to go 100%
                  browser-free? The <a href={repoFile(".agents/skills/vitro-native-dashboard/SKILL.md")}>vitro-native-dashboard skill</a> spots cards that still
                  need a web view and helps swap them.
                </p>
              </div>
            </li>
            <li className={home.pipelineStep}>
              <span className={s.stepNum}>02</span>
              <div className={home.stepBody}>
                <h3>Install Glassworks</h3>
                <p>
                  Any Android 6+ tablet works with no rooting required: start from <Link href="/frames/generic-android">Generic Android</Link>. Supported wall
                  panels install right from <a href={androidInstall?.href ?? KILN}>Kiln</a>. Already running Glassworks? Update under Settings → Updates in Home
                  Assistant.
                </p>
              </div>
            </li>
            <li className={home.pipelineStep}>
              <span className={s.stepNum}>03</span>
              <div className={home.stepBody}>
                <h3>Turn it on in Labs</h3>
                <p>
                  On your panel, tablet, or its Manage page, open <b>Settings → Labs</b>, turn on <b>Vitro renderer</b>, and tap <b>Restart now</b>.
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
            <h2>Nothing to install in Home Assistant, nothing to rebuild</h2>
            <p>
              Vitro is built right into open-source Glassworks. Home Assistant stays the brain, and your dashboard stays in Home Assistant right where it is.
              Spot a card that looks a little off? Let us know.
            </p>
          </div>
          <div className={home.devActions}>
            <a href={`${links.s1}/discussions`} className={home.devPrimary}>
              Share feedback ↗
            </a>
            <Link href="/docs/engine-contract" className={home.textLink}>
              Technical details →
            </Link>
          </div>
        </div>
      </div>
    </>
  );
}
