import Link from "next/link";
import { MorphStory } from "@/components/home/MorphStory";
import { ListCard, Tile, Tiles, manage as m } from "@/components/Manage";
import { FrameGrid } from "@/components/FrameGrid";
import { PaneRows } from "@/components/PaneRows";
import { KilnGlyph } from "@/components/Glyphs";
import { CLARITY, clarityFor, rubric, vitroFor } from "@/lib/clarity";
import { ClarityChart } from "@/components/clarity/ClarityChart";
import { blueprints } from "@/lib/blueprints";
import { frames, KILN } from "@/lib/frames";
import { release } from "@/lib/release";
import { panes } from "@/lib/site";
import { JsonLd } from "@/components/JsonLd";
import { SITE_DESCRIPTION, organizationLd, pageMetadata, softwareLd, websiteLd } from "@/lib/seo";
import { DraftFlag, PostCover, longDate } from "@/components/blog/PostBits";
import { getPosts } from "@/lib/docs";
import { NATIVE_CORE_CARDS, NATIVE_HACS_CARDS, storyFacts, timeText } from "@/lib/vitroPage";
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
  // Once any frame publishes its Vitro grade (frame.json's engines), every graded frame on one chart, both engines;
  // until then the list, as before Vitro
  const engineRows = frames
    .map((f) => ({ id: f.id, name: f.name, web: clarityFor(f.id), vitro: vitroFor(f) }))
    .filter((r) => r.web.state === "graded" || r.vitro?.state === "graded");
  const showEngines = engineRows.some((r) => r.vitro);
  // the Vitro spotlight's numbers: the story frame's two committed Clarity runs (src/lib/vitroPage.ts)
  const vitroFacts = storyFacts();
  const mb = (v: number) => `${v.toLocaleString("en-US")} MB`;
  const vitroRows = [
    { label: `${CLARITY} grade`, web: vitroFacts.web.grade, vitro: vitroFacts.vitro.grade },
    { label: "Heavy dashboard ready", web: timeText(vitroFacts.web.usableMs), vitro: timeText(vitroFacts.vitro.usableMs) },
    { label: "Live updates", web: timeText(vitroFacts.web.updatesMs), vitro: timeText(vitroFacts.vitro.updatesMs) },
    { label: "App restart", web: timeText(vitroFacts.web.restartMs), vitro: timeText(vitroFacts.vitro.restartMs) },
    { label: "Memory used", web: mb(vitroFacts.web.ramMb), vitro: mb(vitroFacts.vitro.ramMb) },
  ];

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
              Unlocked wall panels, plus the tablet already in your drawer
            </h2>
            <p className={s.sectionLede}>
              Repurpose locked-down wall switches and smart mirrors, or drop the zero-root APK onto any Android 6+ tablet you already own. Glassworks boots straight into a full-screen dashboard with its own built-in browser (even on older tablets), or draws your dashboard directly with Vitro, now in Labs.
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
              Flash from Chrome, with a real way back
            </h2>
            <p className={s.sectionLede}>
              Plug in over USB and open Kiln in Chrome or Edge. No command-line tools and no vendor cloud (Windows just needs a{" "}
              <Link href="/docs/frames/aqara-s1-plus/install#one-time-setup-for-your-computer">one-time USB driver</Link> for the Aqara S1 Plus). Every supported install has a tested path back.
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
              Home Assistant is the brain
            </h2>
            <p className={s.sectionLede}>
              Home Assistant discovers each panel automatically over the encrypted native ESPHome API, with no HACS, no custom integration, and no cloud in the middle. Automate brightness, volume, dashboards, spoken TTS announcements, video playback (alpha), and sensors like presence and battery. Even updates show up under <em>Settings → Updates</em>.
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

        {/* 4. Vitro (Labs): the native renderer, with the story frame's two runs */}
        <section className={`${s.split} ${s.splitFlip}`} aria-labelledby="vitro-heading">
          <div className={`glass ${s.esphomeCard}`} aria-label="Browser vs. Vitro speed comparison">
            <div className={s.esphomeHead}>
              <div>
                <b>Same panel, same dashboard</b>
                <span>Measured on an {vitroFacts.frame}, one of the panels we test on</span>
              </div>
              <span className={s.statusChip}>
                {/* eslint-disable-next-line @next/next/no-img-element -- the brand's own SVG, drawn as is */}
                <img src="/brand/vitro.svg" alt="" width={14} height={14} />
                Labs
              </span>
            </div>
            <div className={s.esphomeRows}>
              <div className={`${s.esphomeRow} ${s.vitroRow} ${s.vitroRowHead}`}>
                <span />
                <span>Browser</span>
                <span>Vitro</span>
              </div>
              {vitroRows.map((r) => (
                <div key={r.label} className={`${s.esphomeRow} ${s.vitroRow}`}>
                  <span>{r.label}</span>
                  <span className={s.vitroWeb}>{r.web}</span>
                  <b className={s.vitroLit}>{r.vitro}</b>
                </div>
              ))}
            </div>
          </div>

          <div className={s.splitCopy}>
            <span className={`${s.eyebrow} ${s.eyebrowLit}`}>VITRO · LABS</span>
            <h2 id="vitro-heading" className={s.sectionH2}>
              Your dashboard, without the browser
            </h2>
            <p className={s.sectionLede}>
              Vitro is an optional Labs mode that draws your existing Home Assistant dashboard straight on any wall panel or tablet, making it faster, smoother,
              and lighter on memory. It draws the Home overview, {NATIVE_CORE_CARDS.length} built-in cards, and {NATIVE_HACS_CARDS.length} popular HACS cards
              like Mushroom, and runs anything else in a small built-in web view. Nothing to install in Home Assistant. Turn it on under{" "}
              <em>Settings → Labs → Vitro renderer</em>.
            </p>
            <div className={s.actions}>
              <Link href="/vitro" className={s.vitroBtn}>
                Meet Vitro →
              </Link>
              <Link href="/vitro#vitro-check" className={s.textLink}>
                Check your dashboard →
              </Link>
            </div>
          </div>
        </section>

        {/* 5. Honest Speed with Clarity (Dedicated Section) */}
        <section className={s.split} aria-labelledby="clarity-heading">
          <div className={s.splitCopy}>
            <span className={s.eyebrow}>CLARITY BENCHMARK</span>
            <h2 id="clarity-heading" className={s.sectionH2}>
              Real grades, even when they hurt
            </h2>
            <p className={s.sectionLede}>
              We benchmark every panel against real Home Assistant dashboards, measuring tap latency, scroll fps, live state updates, and camera streams so you see how hardware actually behaves before you buy it. Untested devices stay pending until we run the numbers.
            </p>
            {showEngines && (
              <p className={s.sectionLede}>
                Each panel is graded twice: the hollow dot is the default browser, and the glowing dot is <Link href="/vitro">Vitro</Link>, our browser-free mode in Labs.
              </p>
            )}
            <div className={s.actions}>
              <Link href={clarityPost ? clarityPost.url : "/docs/clarity"} className={s.textLink}>
                {clarityPost ? `Introducing ${CLARITY} →` : `How ${CLARITY} grades work →`}
              </Link>
              {showEngines ? (
                <Link href="/vitro" className={s.textLink}>
                  See how Vitro works →
                </Link>
              ) : (
                <Link href="/frames" className={s.textLink}>
                  Compare all devices →
                </Link>
              )}
            </div>
          </div>

          <div className={`glass ${s.clarityCard}`}>
            {showEngines ? (
              <ClarityChart rows={engineRows} letters={clarityLetters} />
            ) : (
              <>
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
              </>
            )}
          </div>
        </section>

        {/* 6. Everything Your Panel Can Do */}
        <section className={s.band} aria-labelledby="panes-heading">
          <div className={s.sectionIntro}>
            <span className={s.eyebrow}>CORE, PANES &amp; BLUEPRINTS</span>
            <h2 id="panes-heading" className={s.sectionH2}>
              One core, hardware features layered on top
            </h2>
            <p className={s.sectionLede}>
              Every panel starts with kiosk mode, display controls, and browser-based management. Hardware and media features plug in as panes matched to what the device actually has. Optional panes like active Bluetooth proxy (for sensors, beacons, locks, and buttons), AirPlay audio, and alpha Video/FCast playback stay off until you turn them on, and blueprints cover common automations.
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
              sub="Change settings, read 7-day logs, and export redacted diagnostics from any browser via Home Assistant sign-in. View all panels in one tab and copy settings between them with no central server."
            />
            <Tile
              href="/docs/esphome"
              value="Bundled engine & display"
              sub="Bundles its own GeckoView engine so you never fight an outdated stock WebView, or draws your dashboard natively with Vitro (Labs). No root needed on Android 6+ (legacy build on 6–7). Includes auto brightness, presence wake, rotation, and dashboard switching."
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

        {/* 7. Latest from the Blog + Builders & Open Core (MPL-2.0) Callout */}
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
              <span className={s.eyebrow}>MPL-2.0 CORE · MIT LIBRARIES</span>
              <h2>Bring up new hardware, or reuse our MIT libraries</h2>
              <p>
                The panel core is MPL-2.0, and the protocol and WebUSB pieces are standalone MIT libraries you can drop into any project: ESPHome native API, Sendspin, Improv Wi-Fi, Bluetooth proxy, Allwinner FEL, RockUSB, Fastboot, and ext4 in the browser.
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
