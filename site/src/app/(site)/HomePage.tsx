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
import { downloadLink, frames, installLink, KILN, listedFrames } from "@/lib/frames";
import { release } from "@/lib/release";
import { panes } from "@/lib/site";
import { JsonLd } from "@/components/JsonLd";
import { organizationLd, pageMetadata, softwareLd, websiteLd } from "@/lib/seo";
import { PostCover, longDate } from "@/components/blog/PostBits";
import { POSTS } from "@/lib/blog/posts";
import { storyFacts, timeText, timesText } from "@/lib/vitroPage";
import { ClientText } from "@/i18n/ClientText";
import { linkIn } from "@/i18n/langs";
import { decimal } from "@/i18n/numbers";
import { rich } from "@/i18n/rich";
import { textFor } from "@/i18n/text";
import { panesIn } from "@/lib/paneText";
import b from "@/components/blog/Blog.module.css";
import s from "./page.module.css";

export function homeMetadata(lang: string) {
  const t = textFor(lang);
  return pageMetadata({ title: t("home.seo.title"), absoluteTitle: true, description: t("home.seo.description"), path: "/", lang });
}

export async function HomePage({ lang }: { lang: string }) {
  const t = textFor(lang);
  const at = (href: string) => linkIn(lang, href);
  preload("/sunset.webp", { as: "image", fetchPriority: "high" });
  const [latest, catalog] = await Promise.all([release(), blueprints()]);
  const published = POSTS.filter((post) => !post.draft);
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
  const androidDownload = downloadLink(android)?.href ?? at("/frames/generic-android");
  const androidInstall = installLink(android)?.href ?? at("/frames/generic-android");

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
  const mb = (v: number) => `${v.toLocaleString(lang)} MB`;
  const time = (ms: number) => decimal(lang, timeText(ms));
  const vitroRows = [
    { label: t("vitro.metric.grade"), web: vitroFacts.web.grade, vitro: vitroFacts.vitro.grade },
    { label: t("vitro.metric.ready"), web: time(vitroFacts.web.usableMs), vitro: time(vitroFacts.vitro.usableMs) },
    { label: t("vitro.metric.updates"), web: time(vitroFacts.web.updatesMs), vitro: time(vitroFacts.vitro.updatesMs) },
    { label: t("vitro.metric.restart"), web: time(vitroFacts.web.restartMs), vitro: time(vitroFacts.vitro.restartMs) },
    { label: t("vitro.metric.memory"), web: mb(vitroFacts.web.ramMb), vitro: mb(vitroFacts.vitro.ramMb) },
  ];

  return (
    <>
      <JsonLd nodes={[organizationLd(), websiteLd(lang), softwareLd(t("home.seo.description"))]} />

      <ClientText lang={lang} ns="story shards.scene home.demo">
      <MorphStory
        androidDownload={androidDownload}
        benchmark={{
          frame: vitroFacts.frame,
          web: time(vitroFacts.web.usableMs),
          vitro: time(vitroFacts.vitro.usableMs),
          webMs: vitroFacts.web.usableMs,
          vitroMs: vitroFacts.vitro.usableMs,
          memorySaved: Math.round(100 * (1 - vitroFacts.vitro.ramMb / vitroFacts.web.ramMb)),
          speedup: decimal(lang, timesText(vitroFacts.web.usableMs, vitroFacts.vitro.usableMs)),
        }}
        frames={storyFrames}
        blueprints={catalog.list.map((b) => b.path)}
      />
      </ClientText>

      <div className={`${s.below} ${s.landing}`}>
        {/* 1. Supported Hardware */}
        <section className={s.band} aria-labelledby="devices-heading">
          <div className={s.sectionIntro}>
            <span className={s.eyebrow}>{t("home.devices.eyebrow")}</span>
            <h2 id="devices-heading" className={s.sectionH2}>
              {t("home.devices.title")}
            </h2>
            <p className={s.sectionLede}>
              {t("home.devices.lede")}
            </p>
            <div className={s.actions}>
              <Link href={at("/buying-guide")} className={s.textLink}>{t("devices.guide")} →</Link>
            </div>
          </div>
          <ClientText lang={lang} ns="card stage tier">
          <FrameGrid
            lang={lang}
            id="devices"
            title={t("home.devices.list")}
            aside={<Link href={at("/frames")}>{t("home.devices.all")} ›</Link>}
            frames={[android, ...listedFrames.filter((f) => f !== android)]}
            installNotes={{
              [storyFrames.s1.id]: t("home.devices.note.s1"),
              [storyFrames.mirror.id]: t("home.devices.note.mirror"),
              [android.id]: t("home.devices.note.tablet"),
            }}
          />
          </ClientText>
        </section>

        {/* 2. Install Safely with Kiln (Dedicated 2-Column Section) */}
        <section className={s.split} aria-labelledby="kiln-heading">
          <div className={s.splitCopy}>
            <span className={`${s.eyebrow} ${s.eyebrowEmber}`}>{t("home.kiln.eyebrow")}</span>
            <h2 id="kiln-heading" className={s.sectionH2}>
              {t("home.kiln.title")}
            </h2>
            <p className={s.sectionLede}>
              {rich(t, "home.kiln.lede", {
                download: <a href={androidDownload}>{t("home.kiln.download")}</a>,
                kiln: <a href={androidInstall}>{t("home.kiln.computer")}</a>,
              })}
            </p>
            <p className={s.sectionLede}>
              {t("home.kiln.panel")}
            </p>
            <div className={s.actions}>
              <a href={KILN} className={s.kilnBtn}>
                <KilnGlyph />
                {t("home.kiln.open")}
              </a>
              <Link href="/docs/frames/generic-android#install" className={s.textLink}>
                {t("home.kiln.guide")}
              </Link>
              <Link href="/docs/kiln" className={s.textLink}>
                {t("home.kiln.how")}
              </Link>
            </div>
            <StarOnGitHub lang={lang} />
          </div>

          <ol className={`glass ${s.pipeline}`} aria-label={t("home.kiln.label")}>
            {[1, 2, 3].map((n) => (
              <li key={n} className={s.pipelineStep}>
                <span className={s.stepNum}>0{n}</span>
                <div className={s.stepBody}>
                  <h3>{t(`home.kiln.${n}.title`)}</h3>
                  <p>{t(`home.kiln.${n}.detail`)}</p>
                </div>
              </li>
            ))}
          </ol>
        </section>

        {/* 3. Built Native for Home Assistant (Dedicated 2-Column Section) */}
        <section className={`${s.split} ${s.splitFlip}`} aria-labelledby="esphome-heading">
          <div className={`glass ${s.esphomeCard}`} aria-label={t("home.ha.label")}>
            <div className={s.esphomeHead}>
              <div>
                <b>Glassworks · {t("home.ha.device")}</b>
                <span>{t("home.ha.local")}</span>
              </div>
              <span className={s.statusChip}>
                <span className={s.dotGreen} aria-hidden="true" />
                {t("home.ha.connected")}
              </span>
            </div>

            <div className={s.esphomeRows}>
              <div className={s.esphomeRow}>
                <span>{t("home.ha.update")}</span>
                <b>{latest.version}</b>
                <span className={s.litBadge}>{t("home.ha.upToDate")}</span>
              </div>
              <div className={s.esphomeRow}>
                <span>{t("home.ha.docked")}</span>
                <b>{t("home.ha.on")}</b>
                <span className={s.mutedVal}>{t("home.ha.binary")}</span>
              </div>
              <div className={s.esphomeRow}>
                <span>{t("home.ha.presence")}</span>
                <b>{t("home.ha.clear")}</b>
                <span className={s.mutedVal}>{t("home.ha.motion")}</span>
              </div>
              <div className={s.esphomeRow}>
                <span>{t("home.ha.light")}</span>
                <b>142 lx</b>
                <span className={s.mutedVal}>{t("home.ha.auto")}</span>
              </div>
              <div className={s.esphomeRow}>
                <span>{t("home.ha.mic")}</span>
                <b>{t("home.ha.enabled")}</b>
                <span className={s.toggleOn} aria-hidden="true">
                  <span />
                </span>
              </div>
              <div className={s.esphomeRow}>
                <span>{t("home.ha.brightness")}</span>
                <b>80%</b>
                <span className={s.miniBar} aria-hidden="true">
                  <span style={{ width: "80%" }} />
                </span>
              </div>
            </div>
          </div>

          <div className={s.splitCopy}>
            <span className={s.eyebrow}>{t("home.ha.eyebrow")}</span>
            <h2 id="esphome-heading" className={s.sectionH2}>
              {t("home.ha.title")}
            </h2>
            <p className={s.sectionLede}>
              {rich(t, "home.ha.lede", { updates: <em>{t("home.ha.updates")}</em> })}
            </p>
            <div className={s.actions}>
              <Link href="/docs/esphome" className={s.textLink}>
                {t("home.ha.entities")}
              </Link>
              <Link href="/docs/principles" className={s.textLink}>
                {t("home.ha.principles")}
              </Link>
            </div>
          </div>
        </section>

        {/* Clarity and the measured results behind the Vitro demo */}
        <section className={s.split} aria-labelledby="clarity-heading">
          <div className={s.splitCopy}>
            <span className={s.eyebrow}>{t("home.clarity.eyebrow")}</span>
            <h2 id="clarity-heading" className={s.sectionH2}>
              {t("home.clarity.title")}
            </h2>
            <p className={s.sectionLede}>
              {t("home.clarity.lede")}
            </p>
            {showEngines && (
              <p className={s.sectionLede}>
                {t("home.clarity.dots")}
              </p>
            )}
            <div className={s.actions}>
              <Link href={clarityPost ? clarityPost.url : "/docs/clarity"} className={s.textLink}>
                {clarityPost ? t("home.clarity.intro") : t("clarity.how")}
              </Link>
              {showEngines ? (
                <Link href={at("/vitro")} className={s.textLink}>
                  {t("home.clarity.vitro")}
                </Link>
              ) : (
                <Link href={at("/frames")} className={s.textLink}>
                  {t("home.clarity.compare")}
                </Link>
              )}
            </div>
          </div>

          <div className={`glass ${s.clarityCard}`}>
            {showEngines ? (
              <ClarityChart lang={lang} rows={engineRows} letters={clarityLetters} />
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
              <summary>{t("home.clarity.details", { frame: vitroFacts.frame })}</summary>
              <table>
                <caption>{t("home.clarity.caption")}</caption>
                <thead>
                  <tr><th scope="col">{t("vitro.metric")}</th><th scope="col">{t("vitro.browser")}</th><th scope="col">Vitro</th></tr>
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
            <span className={s.eyebrow}>{t("home.panes.eyebrow")}</span>
            <h2 id="panes-heading" className={s.sectionH2}>
              {t("home.panes.title")}
            </h2>
            <p className={s.sectionLede}>
              {t("home.panes.lede")}
            </p>
          </div>
          <Tiles className={m.trio}>
            <Tile
              href="/docs/getting-started"
              value={t("home.panes.start")}
              sub={t("home.panes.start.sub")}
            />
            <Tile
              href="/docs/manage"
              value={t("home.panes.manage")}
              sub={t("home.panes.manage.sub")}
            />
            <Tile
              href="/docs/esphome"
              value={t("home.panes.display")}
              sub={t("home.panes.display.sub")}
            />
          </Tiles>
          <details id="panes" className={`${m.card} ${m.list} ${s.catalog}`}>
            <summary>{t("home.panes.all", { count: panes.length })}</summary>
            <PaneRows panes={panesIn(lang)} lang={lang} />
          </details>
          <div className={s.actions}>
            <Link href={at("/dashboards")} className={s.textLink}>{t("gallery.title")} →</Link>
            <Link href={at("/shards")} className={s.textLink}>{t("home.panes.shards")}</Link>
            <Link href="/blueprints" className={s.textLink}>{t("home.panes.blueprints")}</Link>
            <Link href={at("/panes")} className={s.textLink}>{t("home.panes.guides")}</Link>
          </div>
        </section>

        {/* 7. Latest from the Blog + Builders & Open Core (MPL-2.0) Callout */}
        <section className={s.band} aria-label={t("home.more")}>
          {post && (
            <Link href={post.url} className={`${m.card} ${b.homeCard}`}>
              <PostCover post={post} />
              <div>
                <div className={b.meta}>
                  <span>{t("nav.blog")}</span>
                  <time dateTime={post.date}>{longDate(post.date, lang)}</time>
                </div>
                <h2 lang="en">{post.title}</h2>
                <p lang="en">{post.summary}</p>
                <span className={b.read}>{t("home.post.read")}</span>
              </div>
            </Link>
          )}

          <div className={`glass ${s.devCallout}`}>
            <div className={s.devCopy}>
              <span className={s.eyebrow}>{t("home.dev.eyebrow")}</span>
              <h2>{t("home.dev.title")}</h2>
              <p>
                {t("home.dev.lede")}
              </p>
            </div>
            <div className={s.devActions}>
              <Link href="/developers" className={s.devPrimary}>
                {t("home.dev.go")}
              </Link>
              <Link href="/docs/frames" className={s.textLink}>
                {t("home.dev.add")}
              </Link>
            </div>
          </div>
        </section>
      </div>
    </>
  );
}
