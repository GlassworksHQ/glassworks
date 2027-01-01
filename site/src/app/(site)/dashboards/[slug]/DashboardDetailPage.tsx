import Image from "next/image";
import Link from "next/link";
import { notFound } from "next/navigation";
import { JsonLd } from "@/components/JsonLd";
import { ListCard, PageHead, Tile, Tiles, manage as m } from "@/components/Manage";
import { CopyPromptButton } from "@/components/Recipes";
import recipe from "@/components/Recipes.module.css";
import { ClientText } from "@/i18n/ClientText";
import { linkIn } from "@/i18n/langs";
import { rich } from "@/i18n/rich";
import { textFor, type T } from "@/i18n/text";
import { CREDIT, dashboardPrompt, dashboards, designCredits, postmarkStyles, skillUrl, themeRepo } from "@/lib/dashboards";
import { breadcrumbLd, pageMetadata } from "@/lib/seo";
import { DesignCredit, LoftCredit } from "../DashboardCredits";
import { DashboardDemo } from "../DashboardDemo";
import { loadExample } from "../loadExample";
import s from "../gallery.module.css";

function findDashboard(slug: string) {
  return dashboards.find(d => d.slug === slug) ?? notFound();
}

export function dashboardDetailMetadata(lang: string, slug: string) {
  const d = findDashboard(slug);
  const t = textFor(lang);
  return pageMetadata({
    title: "family" in d ? t("gallery.item.panel.searchTitle", { title: d.title }) : t(`gallery.item.${d.slug}.searchTitle`),
    description: "family" in d ? t(`gallery.item.${d.slug}.description`) : t(`gallery.item.${d.slug}.searchDescription`),
    path: `/dashboards/${d.slug}`,
    lang,
  });
}

function Previews({ rooms, t }: { rooms: boolean; t: T }) {
  const picture = (file: string, alt: string, width: number, height: number) => {
    const src = `/dashboards/examples/${rooms ? "rooms" : "lake-house"}/${file}.jpg`;
    return (
      <a href={src} aria-label={t("gallery.detail.openFull", { alt })}>
        <Image src={src} unoptimized alt={alt} width={width} height={height} />
      </a>
    );
  };
  return (
    <div className={`${m.cols2} ${s.previews}`}>
      {rooms ? (["light", "dark"] as const).map(mode => {
        const cap = mode === "light" ? "Light" : "Dark";
        return (
          <figure key={mode}>
            <div className={s.rooms}>
              {picture(`phone-home-${mode}`, t(`gallery.detail.rooms.phone${cap}`), 1080, 2340)}
              <div>
                {picture(`s1-home-${mode}`, t(`gallery.detail.rooms.s1${cap}`), 1440, 720)}
                {picture(`xl-home-${mode}`, t(`gallery.detail.rooms.xl${cap}`), 1280, 800)}
              </div>
            </div>
            <figcaption>{t(`gallery.detail.rooms.caption${cap}`)}</figcaption>
          </figure>
        );
      }) : (
        <>
          <figure>
            {picture("dusk", t("gallery.detail.lake.duskAlt"), 1620, 1080)}
            <figcaption>{t("gallery.detail.lake.duskCaption")}</figcaption>
          </figure>
          <figure>
            {picture("sleep", t("gallery.detail.lake.sleepAlt"), 1620, 1080)}
            <figcaption>{t("gallery.detail.lake.sleepCaption")}</figcaption>
          </figure>
        </>
      )}
    </div>
  );
}

export function DashboardDetailPage({ lang, slug }: { lang: string; slug: string }) {
  const d = findDashboard(slug);
  const t = textFor(lang);
  const at = (href: string) => linkIn(lang, href);
  const loft = d.slug === "loft";
  const rooms = d.slug === "rooms";
  const lake = d.slug === "lake-house";
  const illustrated = "family" in d;
  const design = illustrated ? d.family : d.slug;
  const panel = illustrated ? "panel" : d.slug;
  const tip = { panel: "tipPanel", rooms: "tipRooms", "lake-house": "tipLake", loft: "tipLoft", dollhouse: "tipDollhouse" } as const;
  const theme = lake ? "lake" : design;
  const example = loadExample(d.slug);
  const source = `${themeRepo}/examples/${d.slug}`;
  const file = `/dashboards/examples/${d.slug}/dashboard.yaml`;
  const prompt = dashboardPrompt(d);
  const copyLabels = {
    copy: t("gallery.detail.ai.copy"),
    copied: t("gallery.detail.ai.copied"),
    failed: t("gallery.detail.ai.copyFailed"),
  };

  return (
    <>
      <JsonLd
        nodes={[
          breadcrumbLd(
            [
              { name: t("gallery.title"), path: "/dashboards" },
              { name: d.title, path: `/dashboards/${d.slug}` },
            ],
            lang,
            t("nav.home.short"),
          ),
        ]}
      />
      <PageHead
        crumbsLabel={t("nav.breadcrumb")}
        crumbs={<Link href={at("/dashboards")}>{t("gallery.title")}</Link>}
        title={d.title}
        lede={t(`gallery.item.${d.slug}.description`)}
      >
        <a className={m.btn} href="#use">{t("gallery.detail.use")}</a>
      </PageHead>
      {loft && <p className={s.note}><LoftCredit t={t} /></p>}
      {"inspiration" in d && (
        <p className={s.note}>
          {rich(t, "gallery.inspiration", { author: <a href={d.inspiration.url}>{d.inspiration.author}</a> })}
        </p>
      )}
      {illustrated && designCredits[d.family].length > 0 && <p className={s.note}><DesignCredit d={d} t={t} /></p>}
      <ListCard id="demo" title={t("gallery.demo.title")}>
        {design === "postmark" && (
          <nav className={s.styles} aria-label={t("gallery.styles")}>
            {postmarkStyles.map(look => (
              <Link key={look.slug} href={at(`/dashboards/${look.slug}`)} scroll={false} prefetch={false}
                aria-current={look.slug === d.slug ? "page" : undefined}>{look.style}</Link>
            ))}
          </nav>
        )}
        <ClientText lang={lang} ns="gallery.demo">
          <DashboardDemo key={d.slug} example={example} />
        </ClientText>
        <details className={s.captures}>
          <summary>{t("gallery.demo.originals")}</summary>
          <p className={s.note}>{t(loft || illustrated ? "gallery.detail.loft.note" : "gallery.detail.note", { sizes: illustrated ? "1080 × 2340, 1280 × 809" : "1080 × 2340, 1280 × 800" })}</p>
          <div className={s.shots}>
            {example.scenes.map(scene => (
              <figure key={scene.id}>
                <div>
                  {(["phone", "tablet"] as const).map(kind => {
                    const src = `/dashboards/examples/${d.slug}/demo/${scene.id}-${kind}.jpg`;
                    const alt = [d.title, t(`gallery.demo.scene.${scene.id}`), t(`gallery.demo.${kind}`)].join(" · ");
                    return (
                      <a key={kind} href={src} aria-label={t("gallery.detail.openFull", { alt })}>
                        <Image src={src} unoptimized alt={alt} width={kind === "phone" ? 1080 : 1280} height={kind === "phone" ? 2340 : illustrated ? 809 : 800} />
                      </a>
                    );
                  })}
                </div>
                <figcaption>{t(`gallery.demo.scene.${scene.id}`)}</figcaption>
              </figure>
            ))}
          </div>
          {(rooms || lake) && (
            <>
              <p className={s.note}>
                {t("gallery.detail.note", { sizes: rooms ? t("gallery.detail.rooms.sizes") : "1620 × 1080" })}
              </p>
              <Previews rooms={rooms} t={t} />
            </>
          )}
        </details>
      </ListCard>
      <Tiles cols={3} className={m.trio}>
        <Tile
          label={t("gallery.detail.tile.screen")}
          value={t(`gallery.item.${panel}.screen`)}
          sub={t(`gallery.detail.${illustrated ? "loft" : theme}.screenSub`)}
        />
        <Tile
          label="Home Assistant"
          value={t(`gallery.item.${panel}.cards`)}
          sub={!lake ? t("gallery.detail.rooms.cardsSub") : rich(t, "gallery.detail.lake.cardsSub", {
            button: <a href="https://github.com/custom-cards/button-card">button-card</a>,
            graph: <a href="https://github.com/kalkih/mini-graph-card">mini-graph-card</a>,
            media: <a href="https://github.com/kalkih/mini-media-player">mini-media-player</a>,
            layout: <a href="https://github.com/thomasloven/lovelace-layout-card">layout-card</a>,
          })}
        />
        <Tile
          label={t("gallery.detail.tile.theme")}
          value={illustrated ? d.title : t(`gallery.detail.${theme}.themeValue`)}
          sub={t(`gallery.detail.${theme}.themeSub`)}
        />
      </Tiles>
      <ListCard id="use" className={s.setup} title={t("gallery.detail.ai.title")} aside={<CopyPromptButton prompt={prompt} labels={copyLabels} />}>
        <div className={s.body}>
          <p>{t("gallery.detail.ai.p1")}</p>
          <p>
            {rich(t, lake ? "gallery.detail.ai.p2Lake" : "gallery.detail.ai.p2Rooms", {
              skill: <a href={skillUrl}>{t("gallery.detail.ai.skill")}</a>,
            })}
          </p>
          <p className={s.privacy}>{t("gallery.detail.ai.privacy")}</p>
          <details>
            <summary>{t("gallery.detail.ai.viewPrompt")}</summary>
            <pre className={recipe.pre}><code>{prompt}</code></pre>
          </details>
          <div className={s.files}>
            <a className={m.btn} href={file} download={`${d.slug}.yaml`}>{t("gallery.detail.ai.download")}</a>
            {illustrated && <a href={`${source.replace("/tree/", "/blob/")}/dashboard-still.yaml`}>{t("gallery.still")}</a>}
            <a href={source}>{t("gallery.detail.ai.source")}</a>
          </div>
          <details>
            <summary>{t("gallery.detail.manual.summary")}</summary>
            <ol className={s.body}>
              <li>
                {rooms
                  ? rich(t, "gallery.detail.manual.step1Rooms", {
                    uplight: <a href={`${themeRepo}#install`}>Glassworks Uplight</a>,
                    artwork: <a href={`${source}/www/${d.artwork}`}>{t("gallery.detail.manual.artwork")}</a>,
                    www: <code>www/{d.artwork}</code>,
                    config: <code>configuration.yaml</code>,
                    wwwDir: <code>www</code>,
                  })
                  : rich(t, "gallery.detail.manual.step1Lake", {
                    artwork: <a href={`${source}/www/${d.artwork}`}>{t("gallery.detail.manual.artwork")}</a>,
                    www: <code>www/{d.artwork}</code>,
                    config: <code>configuration.yaml</code>,
                    wwwDir: <code>www</code>,
                  })}
              </li>
              <li>
                {rich(t, "gallery.detail.manual.step2", {
                  theme: <a href={`${source.replace("/tree/", "/blob/")}/${d.theme}`}>{d.theme}</a>,
                  themesDir: <code>themes</code>,
                  config: <code>configuration.yaml</code>,
                  include: <code>themes: !include_dir_merge_named themes</code>,
                  frontend: <code>frontend:</code>,
                  reload: <strong>{t("gallery.detail.manual.reload")}</strong>,
                })}
                {example.states["sensor.time"] && <>{" "}{rich(t, "gallery.detail.manual.enableTime", {
                  time: <strong>{t("gallery.detail.manual.time")}</strong>,
                })}</>}
              </li>
              <li>
                {rooms
                  ? rich(t, "gallery.detail.manual.step3Rooms", {
                    helpers: <a href={`${source}#helpers`}>{t("gallery.detail.manual.helpers")}</a>,
                    weather: <code>weather.home</code>,
                  })
                  : lake ? rich(t, "gallery.detail.manual.step3Lake", {
                    dateLine: <code>sensor.date_line</code>,
                    houseLine: <code>sensor.house_line</code>,
                    mood: <code>input_select.mood</code>,
                  }) : illustrated ? rich(t, "gallery.detail.manual.step3Panel", {
                    guide: <a href={`${source}#entity-notes`}>{t("gallery.detail.manual.entities")}</a>,
                  }) : loft ? rich(t, "gallery.detail.manual.step3Loft", {
                    helpers: <a href={`${source}#helpers`}>{t("gallery.detail.manual.loftHelpers")}</a>,
                  }) : rich(t, "gallery.detail.manual.step3Dollhouse", {
                    dateLine: <code>sensor.date_line</code>,
                    weatherLine: <code>sensor.weather_line</code>,
                    helpers: <a href={`${source}#helpers`}>{t("gallery.detail.manual.dollhouseHelpers")}</a>,
                  })}
              </li>
              <li>
                {rich(t, "gallery.detail.manual.step4", {
                  settings: <strong>{t("gallery.detail.manual.settings")}</strong>,
                  raw: <strong>{t("gallery.detail.manual.raw")}</strong>,
                })}
              </li>
            </ol>
            <p>{t(`gallery.detail.manual.${tip[panel]}`)}</p>
          </details>
        </div>
      </ListCard>
      <ListCard id="checks" title={t("gallery.detail.checks.title")}>
        <div className={s.body}>
          <p>
            {rich(t, rooms ? "gallery.detail.checks.p1Rooms" : lake ? "gallery.detail.checks.p1Lake" : illustrated ? "gallery.detail.checks.p1Panel" : loft ? "gallery.detail.checks.p1Loft" : "gallery.detail.checks.p1Dollhouse", {
              checker: <Link prefetch={false} href={at("/vitro#vitro-check")}>{t("gallery.detail.checks.checker")}</Link>,
            })}
          </p>
          <p>
            {rich(t, "gallery.detail.checks.hardware", {
              label: <strong>{t("gallery.detail.checks.hardwareLabel")}</strong>,
            })}
          </p>
          <p>{t("gallery.detail.checks.undo")}</p>
          {!loft && (
            <p>{rich(t, "gallery.detail.checks.credit", { license: <a href="/dashboards/LICENSE.txt">{t("gallery.license")}</a> }, { credit: CREDIT })}</p>
          )}
        </div>
      </ListCard>
    </>
  );
}
