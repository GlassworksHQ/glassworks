import type { Metadata } from "next";
import Link from "next/link";
import { notFound } from "next/navigation";
import { HeroModel } from "@/components/FrameCard";
import { RatingLabel, RatingValue, SpecLabel, paneIcon } from "@/components/DeviceBits";
import { FactRow, ListCard, Row, Sq, StageChip, manage as m } from "@/components/Manage";
import { BaseGlyph, BookGlyph, CreditGlyph, DownloadGlyph, KilnGlyph, SensorGlyph, DeviceGlyph, AppsGlyph, UndoGlyph, KeyGlyph } from "@/components/Glyphs";
import { ClarityChipLink } from "@/components/clarity/ClarityChipLink";
import { ClarityPanel } from "@/components/clarity/Clarity";
import { StarOnGitHub } from "@/components/StarOnGitHub";
import { RecipeList } from "@/components/Recipes";
import { clarityFor, lostDecides, ms, vitroFor, type Clarity } from "@/lib/clarity";
import { NATIVE_CORE_CARDS, NATIVE_HACS_CARDS } from "@/lib/vitroPage";
import { downloadLink, frameById, installLink } from "@/lib/frames";
import { obtainiumLink } from "@/lib/obtainium";
import { recipesForFrame } from "@/lib/recipes";
import { POSTS } from "@/lib/blog/posts";
import { getDocs } from "@/lib/docs";
import { researchUrl } from "@/lib/docs/research";
import { testedLine, tierLabel, frameSeo, ratingKeys, ships, type Support } from "@/lib/frameText";
import { JsonLd } from "@/components/JsonLd";
import { breadcrumbLd, pageMetadata } from "@/lib/seo";
import { panesForDevice } from "@/lib/site";
import { panesIn, supportIn } from "@/lib/paneText";
import { ClientText } from "@/i18n/ClientText";
import { linkIn } from "@/i18n/langs";
import { decimal } from "@/i18n/numbers";
import { rich } from "@/i18n/rich";
import { frameIn, textFor } from "@/i18n/text";
import s from "./device.module.css";

export function deviceMetadata(lang: string, slug: string): Metadata {
  const found = frameById(slug);
  if (!found) notFound();
  const d = frameIn(found, lang);
  const t = textFor(lang);
  return pageMetadata({
    ...frameSeo(t, lang, d),
    lang,
    path: `/frames/${d.id}`,
    image: { path: `/frames/${d.id}/card.png`, alt: t("device.card", { name: d.name }) },
  });
}

const RANK: Record<Support, number> = { stable: 0, beta: 1, alpha: 2, development: 3, planned: 4, depends: 5, unknown: 6, no: 7 };

function usableTime(c: Clarity | null) {
  const page = c?.state === "graded" ? c.summary.pages?.heavy : undefined;
  return page && !lostDecides(page) ? page.usable_ms : undefined;
}

export async function DevicePage({ lang, slug }: { lang: string; slug: string }) {
  const found = frameById(slug);
  if (!found) notFound();
  const d = frameIn(found, lang);
  const t = textFor(lang);
  const at = (href: string) => linkIn(lang, href);
  const install = installLink(d);
  const firmwareGuide = d.install.compatibility && POSTS.find(p => p.slug === d.id + "-home-assistant");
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
    .map(key => found.specs.findIndex(spec => spec.label === key && spec.value !== "None"))
    .flatMap(i => d.specs[i] ?? [])
    .slice(0, dock ? 2 : 3);
  const live = ships(d.status);

  const rows = panesForDevice(d.id, undefined, panesIn(lang))
    .map((p) => ({ p, ...supportIn(lang, d, p.id) }))
    .sort((a, b) => RANK[a.support] - RANK[b.support] || a.p.name.localeCompare(b.p.name, lang));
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
            { name: t("nav.frames"), path: "/frames" },
            { name: d.name, path: `/frames/${d.id}` },
          ], lang, t("nav.home.short")),
        ]}
      />
      <header className={s.hero} data-mount-type={d.model.mount}>
        <div className={s.copy}>
          <div className={s.eyebrow}>
            <Link href={at("/frames")}>{t("nav.frames")}</Link> / {tierLabel(t, d)}
            <StageChip support={d.status} t={t} />
          </div>
          <h1>{d.name}</h1>
          {d.aka && <p className={s.aka}>{d.aka}</p>}
          <p className={s.lede}>
            {android ? t("device.android.lede")
              : mirror ? t("device.mirror.lede")
              : dock ? t("device.dock.lede")
              : d.summary}
          </p>
          {d.tested && (
            <p className={s.tested}>
              {testedLine(t, d.tested)}.{d.tested.report && <> <a href={d.tested.report}>{t("device.report")}</a></>}
            </p>
          )}
          {!mirror && d.notice && <p className={s.notice}>{d.notice}</p>}
          {mirror && <p className={s.notice}>{t("device.mirror.notice")}</p>}
          <div className={s.acts}>
            {download ? (
              <a href={download.href} className={`${m.btn} ${s.download}`}><DownloadGlyph />{t("device.download")}</a>
            ) : install && (
              <a href={install.href} className={`${m.btn} ${install.kiln ? m.btnKiln : ""}`}>
                {install.kiln ? <><KilnGlyph />{t("nav.install")}</> : <>{t("device.open", { site: new URL(install.href).host })} ↗</>}
              </a>
            )}
            <a className={s.jump} href="#installation">{download ? t("device.options") : t("device.before")} ↓</a>
          </div>
          {d.install.compatibility && (
            <p className={s.tested}>
              {d.install.compatibility}
              {firmwareGuide && <> <Link href={firmwareGuide.url}>{t("device.guide.read")}</Link></>}
            </p>
          )}
          <StarOnGitHub lang={lang} />
        </div>
        <div className={s.showcase}>
          <div className={s.model}><ClientText lang={lang} ns="card"><HeroModel f={d} /></ClientText></div>
        </div>
        <dl className={s.highlights}>
          {relay ? (
            <>
              <div><dt><BaseGlyph />{t("device.relay")}</dt><dd><Link href={at(`/panes/${relay.p.id}`)}>{t("device.relay.sub")} ↗</Link></dd></div>
              <div><dt><DeviceGlyph />{t("device.buttons")}</dt><dd>{t("device.buttons.sub")}</dd></div>
              <div><dt><SensorGlyph />{t("device.radar")}</dt><dd>{t("device.radar.sub")}</dd></div>
            </>
          ) : android ? (
            <>
              <div><dt><AppsGlyph />{t("device.compat")}</dt><dd>{t("device.compat.sub")}</dd></div>
              <div><dt><KeyGlyph />{t("device.install")}</dt><dd>{t("device.install.sub")}</dd></div>
              <div><dt><UndoGlyph />{t("device.removal")}</dt><dd>{t("device.removal.sub")}</dd></div>
            </>
          ) : (
            <>
              {dock && <div><dt><BaseGlyph />{t("device.dock")}</dt><dd><Link href="/docs/esphome#docked">{t("device.dock.sub")} ↗</Link></dd></div>}
              {featured.map(spec => (
                <div key={spec.label}>
                  <dt><SpecLabel label={spec.label} t={t} /></dt>
                  <dd>{spec.value}</dd>
                </div>
              ))}
            </>
          )}
        </dl>
      </header>

      {d.unverified && <p className={s.notice}>{t("device.unverified")}</p>}

      {hasReport && (
        <section className={s.section} id="performance" aria-labelledby="performance-title">
          <div className={s.performance}>
            <div>
              <h2 className={s.heading} id="performance-title">{t("device.perf")}</h2>
              {webTime && vitroTime ? (
                <p>{t("device.perf.time")}</p>
              ) : <p>{t("device.perf.grades")}</p>}
              {v && (
                <p className={s.vitroNote}>
                  {t("device.perf.cards", { core: NATIVE_CORE_CARDS.length, hacs: NATIVE_HACS_CARDS.length })}
                </p>
              )}
              <div className={s.perfLinks}>
                {c.state === "graded" && v?.state === "graded" && c.grade.grade && v.grade.grade ? (
                  <ClarityChipLink>{t("device.perf.both", { web: c.grade.grade, vitro: v.grade.grade })}</ClarityChipLink>
                ) : v && <Link href={at("/vitro")}>{t("device.perf.vitro")}</Link>}
                {v && <Link href={at("/vitro#vitro-check")}>{t("device.perf.check")}</Link>}
              </div>
            </div>
            {webTime && vitroTime ? (
              <div className={s.timings}>
                {[{ name: t("vitro.browser"), time: webTime }, { name: "Vitro", time: vitroTime }].map(row => (
                  <div key={row.name}>
                    <div className={s.measure}><span>{row.name}</span><strong>{decimal(lang, ms(row.time))}</strong></div>
                    <div className={s.track}><span style={{ width: `${row.time / Math.max(webTime, vitroTime) * 100}%` }} /></div>
                  </div>
                ))}
              </div>
            ) : null}
          </div>
          <ClarityPanel frame={found} lang={lang} vitroHref={at("/vitro#try")} checkHref={at("/vitro#vitro-check")} />
        </section>
      )}

      <section id="installation" className={s.section} aria-labelledby="install-title">
        <div className={s.install}>
          <div>
            <h2 className={s.heading} id="install-title">{t("device.before")}</h2>
            {mirror ? (
              <p>{t("device.mirror.install")}</p>
            ) : (
              <p>{android ? t("device.android.install") : install ? d.install.how : `${t("device.notInKiln")} ${d.install.how}`}
                {base && <> {rich(t, "device.base", { app: <Link href={at(`/frames/${base.id}`)}>{base.name}</Link> })}</>}
              </p>
            )}
          </div>
          <div className={s.acts}>
            {install && (
              <a href={install.href} className={`${m.btn} ${install.kiln ? m.btnKiln : ""}`}>
                {install.kiln ? <><KilnGlyph />{download ? t("device.usb") : t("nav.install")}</> : <>{t("device.open", { site: new URL(install.href).host })} ↗</>}
              </a>
            )}
            {obtainium && (
              <a href={obtainium.href} className={m.btn}>
                <DownloadGlyph />
                {t("device.obtainium")}
              </a>
            )}
            {installGuide && (
              <Link href={installGuide} className={m.btn}>
                <BookGlyph />
                {t("device.guide")}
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
            <h2 id="changes">{live ? t("device.changes") : t("device.willChange")}</h2>
            {d.ratingsNote && <span>{d.ratingsNote}</span>}
          </div>
          <dl className={s.kvs}>
            {ratingKeys.map((k) => (
              <div key={k} className={s.kv}>
                <dt>
                  <RatingLabel field={k} t={t} />
                </dt>
                <dd>
                  <RatingValue field={k} rating={d.ratings[k]} t={t} />
                </dd>
              </div>
            ))}
          </dl>
          {((!live && !d.tested) || d.unverified) && <p className={s.expected}>{t("device.expected")}</p>}
        </section>
      </section>

      <section className={s.section} aria-labelledby="support-heading">
        <h2 id="support-heading" className={s.heading}>{t("device.works")}</h2>
        <div className={m.cols2}>
          <ListCard id="panes" title={t("nav.panes")} aside={<span>{live ? running ? t("device.supported", { count: running }) : t("device.varies") : t("device.planned", { count: runs.length })}</span>}>
            {runs.map(({ p, support: sup, note }) => {
              const Icon = paneIcon[p.id];
              return (
                <Row
                  key={p.id}
                  href={at(`/panes/${p.id}`)}
                  lead={
                    <Sq>
                      <Icon />
                    </Sq>
                  }
                  title={p.name}
                  sub={note ?? p.does}
                  end={<StageChip support={sup} t={t} />}
                />
              );
            })}
          </ListCard>
          <div>
            <ListCard id="hardware" title={t("device.hardware")}>
              {d.specs.map((sp) => (
                <FactRow key={sp.label} label={<SpecLabel label={sp.label} t={t} />} value={sp.value} />
              ))}
            </ListCard>
            <ListCard id="frame-docs" title={t("device.docs")} aside={<Link href={`/docs/frames/${d.id}`}>{t("device.docs.all")} ›</Link>}>
              {guides.map((g) => (
                <Row key={g.url} href={g.url} title={g.label ?? g.title} sub={g.toc.filter((t) => t.depth === 2).slice(0, 3).map((t) => t.text.replace(/\s*\(.*?\)/g, "")).join(", ")} />
              ))}
              {notes.length > 0 && <Row href={researchUrl(d.id)} title={t("foot.research")} sub={t("device.notes", { count: notes.length })} />}
              {!guides.length && !notes.length && <Row href={`/docs/frames/${d.id}`} title={t("device.about")} sub={t("device.about.sub")} />}
            </ListCard>
          </div>
        </div>

        {!hasReport && <ClarityPanel frame={found} lang={lang} />}
      </section>

      {matchingRecipes.length > 0 && (
        <section style={{ marginBottom: 24 }} aria-labelledby="frame-recipes">
          <div className={s.recipeHead}>
            <h2 id="frame-recipes" className={s.heading}>
              {t("device.prompts")}
            </h2>
            <Link href="/blueprints#recipes">
              {t("device.prompts.all")} ›
            </Link>
          </div>
          <div lang="en"><RecipeList recipes={matchingRecipes} compact /></div>
        </section>
      )}

      {d.credits && d.credits.length > 0 && (
        <ListCard id="credits" title={t("device.credits")} aside={<span>{t("device.thanks")}</span>}>
          {d.credits.map((c) => (
            <div key={c.id} lang="en" className={`${m.row} ${s.credit}`}>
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
        <Link href={at("/frames")}>← {t("home.devices.all")}</Link>
        <Link href={at("/frames#compare")}>{t("device.compare")}</Link>
      </p>
    </article>
  );
}
