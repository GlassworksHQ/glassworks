import { preload } from "react-dom";
import Link from "next/link";
import { MorphStory } from "@/components/home/MorphStory";
import { Tile, Tiles, manage as m } from "@/components/Manage";
import { FrameGrid } from "@/components/FrameGrid";
import { PaneRows } from "@/components/PaneRows";
import { KilnGlyph } from "@/components/Glyphs";
import { StarOnGitHub } from "@/components/StarOnGitHub";
import { CLARITY, clarityFor, rubric, vitroFor } from "@/lib/clarity";
import { ClarityChart } from "@/components/clarity/ClarityChart";
import { blueprints } from "@/lib/blueprints";
import { downloadLink, frames, installLink, KILN } from "@/lib/frames";
import { release } from "@/lib/release";
import { panes } from "@/lib/site";
import { JsonLd } from "@/components/JsonLd";
import { SITE_DESCRIPTION, organizationLd, pageMetadata, softwareLd, websiteLd } from "@/lib/seo";
import { PostCover, longDate } from "@/components/blog/PostBits";
import { getPosts } from "@/lib/docs";
import { storyFacts, timeText, timesText } from "@/lib/vitroPage";
import b from "@/components/blog/Blog.module.css";
import s from "./page.module.css";

export const metadata = pageMetadata({
  title: "Glassworks: Home Assistant for Android tablets and wall panels",
  absoluteTitle: true,
  description: SITE_DESCRIPTION,
  path: "/",
});

const KILN_STAGES = [
  {
    num: "01",
    title: "Choose your device",
    detail: "Kiln shows the installation and recovery options for your model. Check what you can restore before you start.",
  },
  {
    num: "02",
    title: "Save your backup",
    detail: "If your device supports a backup or restore point, Kiln creates one before making changes. Keep a copy somewhere safe.",
  },
  {
    num: "03",
    title: "Connect to Home Assistant",
    detail: "Kiln checks the download and installs Glassworks. Follow the prompts to connect to Wi-Fi and open your dashboard.",
  },
] as const;

export default async function Home() {
  preload("/sunset.webp", { as: "image", fetchPriority: "high" });
  const [posts, latest, catalog] = await Promise.all([getPosts(), release(), blueprints()]);
  const published = posts.filter((post) => !post.draft);
  const clarityPost = published.find((p) => p.slug === "clarity");
  const post = published.find((p) => p.date === published[0]?.date && p.slug !== "clarity") ?? published[0];
  // the story draws these frames' own models
  const frame = (id: string) => {
    const f = frames.find((x) => x.id === id);
    if (!f) throw new Error(`frames/${id} is missing: the home page's story draws it`);
    return f;
  };
  const storyFrames = { s1: frame("aqara-s1-plus"), mirror: frame("lululemon-mirror"), tablet: frame("google-pixel-tablet") };

  const android = frame("generic-android");
  const androidDownload = downloadLink(android)?.href ?? "/frames/generic-android";
  const androidInstall = installLink(android)?.href ?? "/frames/generic-android";

  // every letter Clarity gives, the fallback (E) last
  const clarityLetters = [...rubric.grade.letters.map((l) => l.letter), rubric.grade.fallback.letter];
  const clarityScale = `${clarityLetters[0]} to ${clarityLetters[clarityLetters.length - 1]}`;
  const clarityRows = frames.map((frame) => ({ frame, clarity: clarityFor(frame.id) }));
  // Once any frame publishes its Vitro grade (frame.json's engines), every graded frame on one chart, both engines;
  // until then the list, as before Vitro
  const engineRows = clarityRows
    .map(({ frame, clarity }) => ({ id: frame.id, name: frame.name, web: clarity, vitro: vitroFor(frame) }))
    .filter((r) => r.web.state === "graded" || r.vitro?.state === "graded");
  const showEngines = engineRows.some((r) => r.vitro);
  // the Vitro spotlight's numbers: the story frame's two committed Clarity runs (src/lib/vitroPage.ts)
  const vitroFacts = storyFacts();
  const mb = (v: number) => `${v.toLocaleString("en-US")} MB`;
  const vitroRows = [
    ...(vitroFacts.web.grade && vitroFacts.vitro.grade
      ? [{ label: `${CLARITY} grade`, web: vitroFacts.web.grade, vitro: vitroFacts.vitro.grade }] : []),
    { label: "Dashboard ready", web: timeText(vitroFacts.web.usableMs), vitro: timeText(vitroFacts.vitro.usableMs) },
    { label: "Live updates", web: timeText(vitroFacts.web.updatesMs), vitro: timeText(vitroFacts.vitro.updatesMs) },
    { label: "App restart", web: timeText(vitroFacts.web.restartMs), vitro: timeText(vitroFacts.vitro.restartMs) },
    { label: "Idle memory", web: mb(vitroFacts.web.ramMb), vitro: mb(vitroFacts.vitro.ramMb) },
  ];

  return (
    <>
      <JsonLd nodes={[organizationLd(), websiteLd(), softwareLd(SITE_DESCRIPTION)]} />

      <MorphStory
        androidDownload={androidDownload}
        benchmark={{
          frame: vitroFacts.frame,
          web: timeText(vitroFacts.web.usableMs),
          vitro: timeText(vitroFacts.vitro.usableMs),
          webMs: vitroFacts.web.usableMs,
          vitroMs: vitroFacts.vitro.usableMs,
          memorySaved: Math.round(100 * (1 - vitroFacts.vitro.ramMb / vitroFacts.web.ramMb)),
          speedup: timesText(vitroFacts.web.usableMs, vitroFacts.vitro.usableMs),
        }}
        frames={storyFrames}
        blueprints={catalog.list.map((b) => b.path)}
      />

      <div className={`${s.below} ${s.landing}`}>
        {/* 1. Supported Hardware */}
        <section className={s.band} aria-labelledby="devices-heading">
          <div className={s.sectionIntro}>
            <span className={s.eyebrow}>Supported hardware</span>
            <h2 id="devices-heading" className={s.sectionH2}>
              Start with what you have.
            </h2>
            <p className={s.sectionLede}>
              Your Android tablet or phone doesn’t have to be on this list. The app adapts to its hardware. You can also install Glassworks on supported wall switches and smart mirrors.
            </p>
          </div>
          <FrameGrid
            id="devices"
            title="Supported devices"
            aside={<Link href="/frames">All devices ›</Link>}
            frames={[android, ...frames.filter((f) => f !== android)]}
            installNotes={{
              [storyFrames.s1.id]: "Kiln backs up your panel before installation. Keep the backup to restore the original firmware.",
              [storyFrames.mirror.id]: "Installing on stock software gives you a restore point. The full image permanently replaces lululemon’s system.",
              [storyFrames.tablet.id]: "Install the Android app without root. Kiln’s Undo removes it. The Docked sensor needs a compatible dock.",
            }}
          />
        </section>

        {/* 2. Install Safely with Kiln (Dedicated 2-Column Section) */}
        <section className={s.split} aria-labelledby="kiln-heading">
          <div className={s.splitCopy}>
            <span className={`${s.eyebrow} ${s.eyebrowEmber}`}>Kiln web installer</span>
            <h2 id="kiln-heading" className={s.sectionH2}>
              Install from your tablet or computer.
            </h2>
            <p className={s.sectionLede}>
              <a href={androidDownload}>Download the app on your Android device</a> and sign in to Home Assistant. Or use{" "}
              <a href={androidInstall}>Kiln on your computer</a> to install over USB and set Glassworks as your home screen.
            </p>
            <p className={s.sectionLede}>
              For a dedicated wall panel, open Kiln in Chrome or Edge and follow the steps for your model. On Windows, you may need to install USB drivers.
            </p>
            <div className={s.actions}>
              <a href={KILN} className={s.kilnBtn}>
                <KilnGlyph />
                Open Kiln ↗
              </a>
              <Link href="/docs/frames/generic-android#install" className={s.textLink}>
                Android setup guide →
              </Link>
              <Link href="/docs/kiln" className={s.textLink}>
                How Kiln works →
              </Link>
            </div>
            <StarOnGitHub />
          </div>

          <ol className={`glass ${s.pipeline}`} aria-label="Kiln installation on dedicated panels">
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
                <span className={s.mutedVal}>Motion detection</span>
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
            <span className={s.eyebrow}>Native ESPHome</span>
            <h2 id="esphome-heading" className={s.sectionH2}>
              Your tablet shows up in Home Assistant.
            </h2>
            <p className={s.sectionLede}>
              Add the discovered ESPHome device to control brightness, play announcements, and see sensor readings. Updates appear in <em>Settings → Updates</em>. There’s no custom integration to install.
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

        {/* Clarity and the measured results behind the Vitro demo */}
        <section className={s.split} aria-labelledby="clarity-heading">
          <div className={s.splitCopy}>
            <span className={s.eyebrow}>Clarity benchmark</span>
            <h2 id="clarity-heading" className={s.sectionH2}>
              See how each panel performs.
            </h2>
            <p className={s.sectionLede}>
              Clarity tests how quickly taps register, how smoothly dashboards scroll, and how well live updates and camera feeds keep up. Select a device for its results.
            </p>
            {showEngines && (
              <p className={s.sectionLede}>
                The hollow dot shows the browser grade. The filled dot shows the grade with Vitro, where tested.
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
            <details className={s.results}>
              <summary>{vitroFacts.frame} benchmark details</summary>
              <table>
                <caption>Dashboard ready and live updates were measured with 120 cards and 4 live camera feeds.</caption>
                <thead>
                  <tr><th scope="col">Metric</th><th scope="col">Browser</th><th scope="col">Vitro</th></tr>
                </thead>
                <tbody>
                  {vitroRows.map((row) => (
                    <tr key={row.label}><th scope="row">{row.label}</th><td>{row.web}</td><td>{row.vitro}</td></tr>
                  ))}
                </tbody>
              </table>
            </details>
          </div>
        </section>

        {/* Panes and blueprints */}
        <section className={s.band} aria-labelledby="panes-heading">
          <div className={s.sectionIntro}>
            <span className={s.eyebrow}>Panes &amp; blueprints</span>
            <h2 id="panes-heading" className={s.sectionH2}>
              Put the hardware to work.
            </h2>
            <p className={s.sectionLede}>
              Panes are optional features. Turn on the ones you need, like Bluetooth proxy for nearby sensors or Sendspin for music in sync across rooms.
            </p>
          </div>
          <Tiles className={m.trio}>
            <Tile
              href="/docs/getting-started"
              value="Start on your dashboard"
              sub="Set Glassworks as your Android home screen. Hide the system bars and tap the top-left corner five times to open settings."
            />
            <Tile
              href="/docs/manage"
              value="Manage multiple panels"
              sub="Sign in with Home Assistant to manage all your panels in one browser tab. Copy settings between devices and check recent logs."
            />
            <Tile
              href="/docs/esphome"
              value="Display controls"
              sub="Adjust brightness, rotate the screen, or switch dashboards from Home Assistant. On supported devices, wake the display when someone approaches."
            />
          </Tiles>
          <details id="panes" className={`${m.card} ${m.list} ${s.catalog}`}>
            <summary>Explore all {panes.length} built-in panes</summary>
            <PaneRows panes={panes} />
          </details>
          <div className={s.actions}>
            <Link href="/blueprints" className={s.textLink}>Browse automation blueprints →</Link>
            <Link href="/panes" className={s.textLink}>Feature guides →</Link>
          </div>
        </section>

        {/* 7. Latest from the Blog + Builders & Open Core (MPL-2.0) Callout */}
        <section className={s.band} aria-label="News and developer resources">
          {post && (
            <Link href={post.url} className={`${m.card} ${b.homeCard}`}>
              <PostCover post={post} />
              <div>
                <div className={b.meta}>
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
              <span className={s.eyebrow}>Open source</span>
              <h2>Build for another screen.</h2>
              <p>
                Add support for a new device or use our ESPHome, Sendspin, and WebUSB libraries in your own project. The libraries are MIT licensed and the panel core uses MPL 2.0.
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
