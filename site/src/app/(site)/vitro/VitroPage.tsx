import Link from "next/link";
import { JsonLd } from "@/components/JsonLd";
import { KilnGlyph } from "@/components/Glyphs";
import { VitroAudit } from "@/components/VitroAudit";
import { VitroBlindTest } from "@/components/blog/VitroBlindTest";
import { ClarityChart } from "@/components/clarity/ClarityChart";
import { ComparisonFilm } from "@/components/vitro/ComparisonFilm";
import { VitroStory } from "@/components/vitro/VitroStory";
import { clarityFor, rubric, vitroFor } from "@/lib/clarity";
import { frames, installLink, KILN } from "@/lib/frames";
import { POSTS } from "@/lib/blog/posts";
import { links } from "@/lib/site";
import { breadcrumbLd, pageMetadata } from "@/lib/seo";
import { NATIVE_CORE_CARDS, NATIVE_HACS_CARDS, storyFacts, timeText } from "@/lib/vitroPage";
import { ClientText } from "@/i18n/ClientText";
import { linkIn } from "@/i18n/langs";
import { decimal } from "@/i18n/numbers";
import { lines, rich } from "@/i18n/rich";
import { textFor } from "@/i18n/text";
import s from "./vitro.module.css";

export function vitroMetadata(lang: string) {
  const t = textFor(lang);
  return pageMetadata({ title: t("vitro.seo.title"), description: t("vitro.seo.description"), path: "/vitro", lang });
}

/** The repo's files the page points at, on GitHub. */
const repoFile = (path: string) => `${links.s1}/blob/main/${path}`;

/** How a HACS card reads in the list: its name without `custom:`, and a note where Vitro draws part of it. */
const HACS_NOTES: Record<string, string> = {
  "custom:clock-weather-card": "weather",
  "custom:bubble-card": "bubble",
  "custom:button-card": "button",
};

export function VitroPage({ lang }: { lang: string }) {
  const t = textFor(lang);
  const at = (href: string) => linkIn(lang, href);
  const time = (ms: number) => decimal(lang, timeText(ms));
  const post = POSTS.find((p) => p.slug === "vitro" && !p.draft);
  const facts = storyFacts();
  const letters = [...rubric.grade.letters.map((l) => l.letter), rubric.grade.fallback.letter];
  const engineRows = frames
    .map((f) => ({ id: f.id, name: f.name, web: clarityFor(f.id), vitro: vitroFor(f) }))
    .filter((r) => r.vitro && (r.web.state === "graded" || r.vitro.state === "graded"));

  // Generic Android's install: Kiln's Android page, as on its frame page
  const generic = frames.find((f) => f.id === "generic-android");
  const androidInstall = generic ? installLink(generic) : undefined;

  const mushroom = NATIVE_HACS_CARDS.filter((type) => type.startsWith("custom:mushroom-"));
  const others = NATIVE_HACS_CARDS.filter((type) => !type.startsWith("custom:mushroom-"));
  const measurements = [
    [t("vitro.metric.ready"), time(facts.web.usableMs), time(facts.vitro.usableMs)],
    [t("vitro.metric.updates"), time(facts.web.updatesMs), time(facts.vitro.updatesMs)],
    [t("vitro.metric.restart"), time(facts.web.restartMs), time(facts.vitro.restartMs)],
    [t("vitro.metric.memory"), `${facts.web.ramMb.toLocaleString(lang)} MB`, `${facts.vitro.ramMb} MB`],
  ];

  return (
    <div className={s.page}>
      <JsonLd nodes={[breadcrumbLd([{ name: "Vitro", path: "/vitro" }], lang, t("nav.home.short"))]} />
      <VitroStory facts={facts} lang={lang} />

      <div className={s.compat}>
        <ClientText lang={lang} ns="audit"><VitroAudit featured /></ClientText>
        <details className={s.coverage}>
          <summary>{t("vitro.cards", { core: NATIVE_CORE_CARDS.length, hacs: NATIVE_HACS_CARDS.length })}</summary>
          <div className={s.lists}>
            <div>
              <h3>Home Assistant</h3>
              <p>{t("vitro.cards.core")}</p>
              <ul className={s.chips}>
                {NATIVE_CORE_CARDS.map((type) => <li key={type}>{type}</li>)}
              </ul>
            </div>
            <div>
              <h3>{t("vitro.cards.community")}</h3>
              <p>{t("vitro.cards.hacs", { mushroom: mushroom.length, others: others.length })}</p>
              <ul className={s.chips}>
                <li>
                  Mushroom <small>{t("vitro.hacs.mushroom")}</small>
                </li>
                {others.map((type) => (
                  <li key={type}>
                    {type.replace(/^custom:/, "")}
                    {HACS_NOTES[type] && <small>{t(`vitro.hacs.${HACS_NOTES[type]}`)}</small>}
                  </li>
                ))}
              </ul>
              <p><a href={repoFile(".agents/skills/vitro-native-dashboard/SKILL.md")}>{t("vitro.cards.skill")} ↗</a></p>
            </div>
          </div>
        </details>
      </div>

      <section id="comparison" className={s.comparison} aria-labelledby="video-heading">
        <div className={s.intro}>
          <h2 id="video-heading">{lines(t("vitro.film.title"))}</h2>
          <p>{t("vitro.film.lede", { frame: facts.frame })}</p>
        </div>
        <div className={s.experiment}>
          <ClientText lang={lang} ns="film"><ComparisonFilm /></ClientText>
          <div className={s.data}>
            <table>
              <caption>{facts.frame}</caption>
              <thead>
                <tr><th scope="col">{t("vitro.metric")}</th><th scope="col">{t("vitro.browser")}</th><th scope="col">Vitro</th></tr>
              </thead>
              <tbody>
                {measurements.map(([metric, before, after]) => (
                  <tr key={metric}><th scope="row">{metric}</th><td>{before}</td><td>{after}</td></tr>
                ))}
              </tbody>
            </table>
            <p>{t("vitro.film.redraws", { web: decimal(lang, String(facts.web.scrollFps)), vitro: decimal(lang, String(facts.vitro.scrollFps)) })}</p>
            {post && <Link href={post.url}>{t("vitro.built")}</Link>}
          </div>
        </div>
      </section>

      <section className={s.blind} aria-labelledby="blind-heading">
        <div className={s.intro}>
          <h2 id="blind-heading">{t("vitro.blind.title")}</h2>
          <p>{t("vitro.blind.lede")}</p>
        </div>
        <ClientText lang={lang} ns="blind"><VitroBlindTest /></ClientText>
      </section>

      {engineRows.length > 0 && (
        <section className={s.grades} aria-labelledby="clarity-heading">
          <div>
            <h2 id="clarity-heading">{t("vitro.grades.title")}</h2>
            <p>{t("vitro.grades.lede", { frame: facts.frame, web: facts.web.grade, vitro: facts.vitro.grade })}</p>
            <div className={s.links}>
              <Link href="/docs/clarity">{t("clarity.how")}</Link>
              <Link href={at("/frames")}>{t("home.devices.all")} →</Link>
            </div>
          </div>
          <ClarityChart lang={lang} rows={engineRows} letters={letters} />
        </section>
      )}

      <section id="try" className={s.try} aria-labelledby="try-heading">
        <div>
          <h2 id="try-heading">{t("vitro.try.title")}</h2>
          <p>{t("vitro.try.lede")}</p>
          <div className={s.links}>
            {androidInstall && (
              <a href={androidInstall.href} className={s.install}><KilnGlyph /> {t("vitro.try.install")} ↗</a>
            )}
            <Link href="/docs/vitro">{t("vitro.try.guide")}</Link>
            <Link href={at("/dashboards")}>{t("gallery.title")} →</Link>
          </div>
        </div>
        <ol>
          <li><h3>{t("vitro.try.1")}</h3><p>{rich(t, "vitro.try.1.sub", { checker: <a href="#vitro-check">{t("vitro.try.checker")}</a> })}</p></li>
          <li><h3>{t("vitro.try.2")}</h3><p>{rich(t, "vitro.try.2.sub", { app: <Link href={at("/frames/generic-android")}>{t("vitro.try.app")}</Link>, kiln: <a href={KILN}>Kiln</a> })}</p></li>
          <li><h3>{t("vitro.try.3")}</h3><p>{rich(t, "vitro.try.3.sub", { page: <b>{t("vitro.try.page")}</b>, vitro: <b>{t("vitro.try.switch")}</b>, restart: <b>{t("vitro.try.restart")}</b> })}</p></li>
        </ol>
      </section>

      <div className={s.more}>
        <span>{t("vitro.more")}</span>
        <Link href={at("/buying-guide")}>{t("nav.guide")}</Link>
        <a href={repoFile("engines/engine-vitro/README.md")}>{t("vitro.more.source")} ↗</a>
        <Link href="/docs/engine-contract">{t("vitro.more.engine")}</Link>
        <a href={`${links.s1}/discussions`}>{t("vitro.more.feedback")} ↗</a>
      </div>
    </div>
  );
}
