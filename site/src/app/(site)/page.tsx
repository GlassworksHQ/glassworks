import Link from "next/link";
import { MorphStory } from "@/components/home/MorphStory";
import { ListCard, Tile, Tiles, manage as m } from "@/components/Manage";
import { FrameGrid } from "@/components/FrameGrid";
import { PaneRows } from "@/components/PaneRows";
import { KilnGlyph } from "@/components/Glyphs";
import { CLARITY, clarityFor, rubric } from "@/lib/clarity";
import { blueprints } from "@/lib/blueprints";
import { frames, KILN } from "@/lib/frames";
import { release } from "@/lib/release";
import { panes } from "@/lib/site";
import { JsonLd } from "@/components/JsonLd";
import { SITE_DESCRIPTION, organizationLd, pageMetadata, softwareLd, websiteLd } from "@/lib/seo";
import { DraftFlag, PostCover, longDate } from "@/components/blog/PostBits";
import { getPosts } from "@/lib/docs";
import b from "@/components/blog/Blog.module.css";
import s from "./page.module.css";

export const metadata = pageMetadata({
  title: "Glassworks: open-source Home Assistant wall panels",
  absoluteTitle: true,
  description: SITE_DESCRIPTION,
  path: "/",
});

const KILN_STAGES = [
  {
    num: "01",
    title: "Backup",
    detail: "Saves stock firmware to your computer before changing anything on panels that support it. On the Studio Mirror, the stock-software install saves a restore point first; the full image replaces lululemon's software with no stock backup.",
  },
  {
    num: "02",
    title: "Verify",
    detail: "Checks every download before flashing. On supported wall panels, Kiln also reads back every written partition to confirm it matches byte for byte.",
  },
  {
    num: "03",
    title: "Flash",
    detail: "Installs Glassworks and walks you through Wi-Fi and Home Assistant setup right in the browser.",
  },
  {
    num: "04",
    title: "Restore",
    detail: "Return supported wall panels to your saved stock backup with a guided restore. On the Studio Mirror, switch back to Lemon Glass Panes anytime, or use your restore point to return a stock-software install to lululemon's system.",
  },
] as const;

export default async function Home() {
  const [posts, latest, catalog] = await Promise.all([getPosts(), release(), blueprints()]);
  const clarityPost = posts.find((p) => p.slug === "clarity");
  // When Clarity launches alongside another post on the same day, feature the other post in the hero
  // because the Clarity section below already links straight to Introducing Clarity.
  const post = posts.find((p) => p.date === posts[0]?.date && p.slug !== "clarity") ?? posts[0];
  // the story draws these frames' own models
  const frame = (id: string) => {
    const f = frames.find((x) => x.id === id);
    if (!f) throw new Error(`frames/${id} is missing: the home page's story draws it`);
    return f;
  };
  const storyFrames = { s1: frame("aqara-s1-plus"), mirror: frame("lululemon-mirror"), tablet: frame("google-pixel-tablet") };

  // every letter Clarity gives, the fallback (E) last
  const clarityLetters = [...rubric.grade.letters.map((l) => l.letter), rubric.grade.fallback.letter];
  const clarityScale = `${clarityLetters[0]} to ${clarityLetters[clarityLetters.length - 1]}`;
  const clarityRows = frames.map((f) => ({
    frame: f,
    clarity: clarityFor(f.id),
  }));

  return (
    <>
      <JsonLd nodes={[organizationLd(), websiteLd(), softwareLd(SITE_DESCRIPTION)]} />

      <MorphStory
        release={{ version: latest.version, href: latest.href }}
        post={post?.fresh ? { title: post.title, href: post.url } : undefined}
        frames={storyFrames}
        blueprints={catalog.list.map((b) => b.path)}
      />

      <div className={s.below}>
        {/* 1. Supported Hardware */}
        <section className={s.band} aria-labelledby="devices-heading">
          <div className={s.sectionIntro}>
            <span className={s.eyebrow}>SUPPORTED HARDWARE</span>
            <h2 id="devices-heading" className={s.sectionH2}>
              Real wall hardware—and the tablet in your drawer
            </h2>
            <p className={s.sectionLede}>
              Turn wall switches, full-length mirrors, and Android 6+ tablets (no root required) into dedicated Home Assistant panels. Glassworks runs as a full-screen kiosk launcher with its own browser engine, even where stock WebView is too old.
            </p>
          </div>
          <FrameGrid
            id="devices"
            title="Supported devices"
            aside={<Link href="/frames">All devices ›</Link>}
            frames={frames}
          />
        </section>

        {/* 2. Install Safely with Kiln (Dedicated 2-Column Section) */}
        <section className={s.split} aria-labelledby="kiln-heading">
          <div className={s.splitCopy}>
            <span className={`${s.eyebrow} ${s.eyebrowEmber}`}>KILN WEB INSTALLER</span>
            <h2 id="kiln-heading" className={s.sectionH2}>
              Install from your browser, with a way back
            </h2>
            <p className={s.sectionLede}>
              Plug in over USB and open Kiln in Chrome or Edge. There are no terminal commands and no vendor cloud—just a{" "}
              <Link href="/docs/frames/aqara-s1-plus/install#one-time-setup-for-your-computer">one-time USB driver</Link> on Windows for the Aqara S1 Plus. Every install has a tested way back.
            </p>
            <div className={s.actions}>
              <a href={KILN} className={s.kilnBtn}>
                <KilnGlyph />
                Open Kiln ↗
              </a>
              <Link href="/docs/kiln" className={s.textLink}>
                How Kiln works →
              </Link>
            </div>
          </div>

          <ol className={`glass ${s.pipeline}`} aria-label="Kiln four-step safety process">
            {KILN_STAGES.map((stage) => (
              <li key={stage.num} className={s.pipelineStep}>
                <span className={s.stepNum}>{stage.num}</span>
                <div className={s.stepBody}>
                  <h3>{stage.title}</h3>
                  <p>{stage.detail}</p>
                </div>
              </li>
            ))}
          </ol>
        </section>

        {/* 3. Built Native for Home Assistant (Dedicated 2-Column Section) */}
        <section className={`${s.split} ${s.splitFlip}`} aria-labelledby="esphome-heading">
          <div className={`glass ${s.esphomeCard}`} aria-label="Example Home Assistant ESPHome device card">
            <div className={s.esphomeHead}>
              <div>
                <b>Glassworks · Kitchen Tablet</b>
                <span>ESPHome Native API · Local</span>
              </div>
              <span className={s.statusChip}>
                <span className={s.dotGreen} aria-hidden="true" />
                Connected
              </span>
            </div>

            <div className={s.esphomeRows}>
              <div className={s.esphomeRow}>
                <span>Update</span>
                <b>{latest.version}</b>
                <span className={s.litBadge}>Up to date</span>
              </div>
              <div className={s.esphomeRow}>
                <span>Docked</span>
                <b>On</b>
                <span className={s.mutedVal}>Binary sensor</span>
              </div>
              <div className={s.esphomeRow}>
                <span>Camera presence</span>
                <b>Clear</b>
                <span className={s.mutedVal}>Motion in view</span>
              </div>
              <div className={s.esphomeRow}>
                <span>Ambient light</span>
                <b>142 lx</b>
                <span className={s.mutedVal}>Auto brightness</span>
              </div>
              <div className={s.esphomeRow}>
                <span>Assist microphone</span>
                <b>Enabled</b>
                <span className={s.toggleOn} aria-hidden="true">
                  <span />
                </span>
              </div>
              <div className={s.esphomeRow}>
                <span>Screen brightness</span>
                <b>80%</b>
                <span className={s.miniBar} aria-hidden="true">
                  <span style={{ width: "80%" }} />
                </span>
              </div>
            </div>
          </div>

          <div className={s.splitCopy}>
            <span className={s.eyebrow}>NATIVE ESPHOME</span>
            <h2 id="esphome-heading" className={s.sectionH2}>
              Updates, sensors, and settings right where they belong
            </h2>
            <p className={s.sectionLede}>
              Home Assistant discovers each panel automatically over the encrypted native ESPHome API—no HACS, no custom integration, and no cloud. Automate brightness, volume, dashboards, spoken TTS announcements, video playback (alpha), and sensors like presence and battery. Even updates appear under <em>Settings → Updates</em>.
            </p>
            <div className={s.actions}>
              <Link href="/docs/esphome" className={s.textLink}>
                See the ESPHome entities →
              </Link>
              <Link href="/docs/principles" className={s.textLink}>
                Read our principles →
              </Link>
            </div>
          </div>
        </section>

        {/* 4. Honest Speed with Clarity (Dedicated Section) */}
        <section className={s.split} aria-labelledby="clarity-heading">
          <div className={s.splitCopy}>
            <span className={s.eyebrow}>CLARITY BENCHMARK</span>
            <h2 id="clarity-heading" className={s.sectionH2}>
              Honest performance grades, nothing hidden
            </h2>
            <p className={s.sectionLede}>
              We test every panel on the real Home Assistant frontend using the same reference dashboards. Clarity measures tap latency, scrolling, live state updates, and camera streams so you know what to expect before you buy. Untested devices stay marked pending.
            </p>
            <div className={s.actions}>
              <Link href={clarityPost ? clarityPost.url : "/docs/clarity"} className={s.textLink}>
                {clarityPost ? `Introducing ${CLARITY} →` : `How ${CLARITY} grades work →`}
              </Link>
              <Link href="/frames" className={s.textLink}>
                Compare all devices →
              </Link>
            </div>
          </div>

          <div className={`glass ${s.clarityCard}`}>
            <div className={s.clarityScale} aria-label={`${CLARITY} grade scale from ${clarityScale}`}>
              <span className={s.clarityScaleLabel}>{CLARITY} scale</span>
              <div className={s.letterStrip}>
                {clarityLetters.map((letter) => (
                  <span key={letter} className={s.letterPill}>
                    {letter}
                  </span>
                ))}
              </div>
            </div>

            <div className={s.clarityRows}>
              {clarityRows.map(({ frame, clarity }) => (
                <Link key={frame.id} href={`/frames/${frame.id}`} className={s.clarityRow}>
                  <div className={s.clarityMeta}>
                    <b>{frame.name}</b>
                    <span>
                      {clarity.state === "graded"
                        ? clarity.grade.meaning ?? `${CLARITY} ${clarity.grade.grade}`
                        : clarity.state === "none"
                          ? "Measurements pending"
                          : clarity.state === "re-measure"
                            ? "Needs a fresh Clarity run"
                            : clarity.state === "not-comparable"
                              ? clarity.grade.why || "Not comparable with current Clarity runs"
                              : "Measured on an older Clarity rubric"}
                    </span>
                  </div>
                  {clarity.state === "graded" ? (
                    <span className={`${s.gradeBadge} ${s.gradeGraded}`}>
                      {clarity.grade.grade}
                    </span>
                  ) : (
                    <span className={s.gradeBadge}>—</span>
                  )}
                </Link>
              ))}
            </div>
          </div>
        </section>

        {/* 5. Everything Your Panel Can Do */}
        <section className={s.band} aria-labelledby="panes-heading">
          <div className={s.sectionIntro}>
            <span className={s.eyebrow}>CORE, PANES &amp; BLUEPRINTS</span>
            <h2 id="panes-heading" className={s.sectionH2}>
              Everything your panel can do
            </h2>
            <p className={s.sectionLede}>
              Every panel includes kiosk mode, display controls, and remote browser management. Hardware and media features ship as modular panes matched to your device—optional ones like active Bluetooth proxy (for sensors, beacons, locks, and buttons), AirPlay audio, and alpha Video/FCast playback stay off until you turn them on. Ready-to-import blueprints cover common automations.
            </p>
          </div>
          <Tiles className={m.trio}>
            <Tile
              href="/docs/getting-started"
              value="Kiosk & home launcher"
              sub="Boots straight into your dashboard as the Android home launcher, hides system bars (and optionally the HA header), pauses hidden dashboards, and keeps settings behind a 5-tap corner."
            />
            <Tile
              href="/docs/manage"
              value="Browser Manage & multi-panel"
              sub="Change settings, read 7-day logs, and export redacted diagnostics from any browser via Home Assistant sign-in. View all panels in one tab and copy settings between them—no central server."
            />
            <Tile
              href="/docs/esphome"
              value="Bundled engine & display"
              sub="Bundles its own GeckoView browser engine—no broken stock WebView and no root on Android 6+ (legacy build on 6–7). Includes auto brightness, presence wake, rotation, and dashboard switching."
            />
          </Tiles>
          <ListCard
            id="panes"
            title="Built-in panes"
            aside={
              <span className={s.cardLinks}>
                <Link href="/blueprints">Blueprints</Link>
                <span aria-hidden="true">·</span>
                <Link href="/panes">All features ›</Link>
              </span>
            }
          >
            <PaneRows panes={panes} />
          </ListCard>
        </section>

        {/* 6. Latest from the Blog + Builders & Open Core (MPL-2.0) Callout */}
        <section className={s.band} aria-label="Blog and developer open core">
          {post && (
            <Link href={post.url} className={`${m.card} ${b.homeCard}`}>
              <PostCover post={post} />
              <div>
                <div className={b.meta}>
                  {post.draft && <DraftFlag />}
                  <span>Blog</span>
                  <time dateTime={post.date}>{longDate(post.date)}</time>
                </div>
                <h2>{post.title}</h2>
                <p>{post.summary}</p>
                <span className={b.read}>Read the post</span>
              </div>
            </Link>
          )}

          <div className={`glass ${s.devCallout}`}>
            <div className={s.devCopy}>
              <span className={s.eyebrow}>OPEN CORE · MPL-2.0</span>
              <h2>Port Glassworks to new hardware, or build with our MIT libraries</h2>
              <p>
                Bringing up a new wall panel or writing your own smart-home software? Read the 6-layer architecture and Pane API docs, drop our standalone protocol libraries into your project, or ship Glassworks on your hardware under MPL-2.0.
              </p>
            </div>
            <div className={s.devActions}>
              <Link href="/developers" className={s.devPrimary}>
                For developers →
              </Link>
              <Link href="/docs/frames" className={s.textLink}>
                Add a device →
              </Link>
            </div>
          </div>
        </section>
      </div>
    </>
  );
}
