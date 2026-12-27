import Link from "next/link";
import { iconOf } from "@/components/DeviceBits";
import { JsonLd } from "@/components/JsonLd";
import { StageChip, manage as m } from "@/components/Manage";
import { linkIn } from "@/i18n/langs";
import { lines, rich } from "@/i18n/rich";
import { textFor } from "@/i18n/text";
import { capabilitiesIn } from "@/lib/paneText";
import { breadcrumbLd, pageMetadata } from "@/lib/seo";
import { installLink, readCommunity } from "@/lib/community";
import { shardLine, shards } from "@/lib/shards";
import s from "./shards.module.css";

export function shardsMetadata(lang: string) {
  const t = textFor(lang);
  return pageMetadata({ title: t("shards.seo.title"), description: t("shards.seo.description"), path: "/shards", lang });
}

/** The official shards at work: Photos, Gestures, Now Playing, and an Intercom call. */
function Scene({ lang }: { lang: string }) {
  const t = textFor(lang);
  return (
    <div className={s.scene}>
      <div className={s.photos} role="img" aria-label={t("shards.scene.photos")}>
        <span className={s.clock} aria-hidden="true">
          <b>19:30</b>
          {t("shards.scene.date")}
        </span>
        <span className={s.gesture} role="img" aria-label={t("shards.scene.gesture")}>
          <span className={s.dots} aria-hidden="true">
            <span />
            <span />
          </span>
          <span aria-hidden="true">{t("shards.scene.gestureHint")}</span>
        </span>
      </div>
      <div className={s.playing} role="img" aria-label={t("shards.scene.nowPlaying")}>
        <div className={s.playingRow} aria-hidden="true">
          <span className={s.art} />
          <div className={s.track}>
            <small>{t("shards.scene.playing")}</small>
            <b>Afterglow</b>
            <span>{t("shards.scene.player")}</span>
          </div>
        </div>
        <span className={s.bar} aria-hidden="true">
          <span />
        </span>
      </div>
      <div className={s.call} role="img" aria-label={t("shards.scene.call")}>
        <div aria-hidden="true">
          <small>{t("shards.scene.incoming")}</small>
          <b>{t("shards.scene.caller")}</b>
          <span className={s.buttons}>
            <span className={s.answer}>{t("shards.scene.answer")}</span>
            <span className={s.decline}>{t("shards.scene.decline")}</span>
          </span>
        </div>
      </div>
    </div>
  );
}

/** Other people's shards. There's no section until there's one to show. */
function Community({ lang }: { lang: string }) {
  const t = textFor(lang);
  const list = readCommunity();
  if (!list.length) return null;
  return (
    <section className={s.section} aria-labelledby="community">
      <div className={s.head}>
        <div>
          <h2 id="community">{t("shards.community")}</h2>
          <p>{t("shards.community.lede")}</p>
        </div>
      </div>
      <ul className={s.shards}>
        {list.map((x) => (
          <li key={x.id}>
            <a href={x.source} rel="nofollow noopener">
              <h3>
                {x.name} <span aria-hidden="true">↗</span>
              </h3>
              <p>{x.description}</p>
              <p>
                {t("shards.community.by", { publisher: x.publisher, version: x.version })}
                <br />
                {t("shards.community.key", { key: x.key })}
                <br />
                {t("shards.community.unreviewed")}
              </p>
              <small>{x.requires.length ? t("pane.needs", { needs: capabilitiesIn(lang, x.requires) }) : t("why.nothing")}</small>
            </a>
            <code>{installLink(x.id)}</code>
          </li>
        ))}
      </ul>
    </section>
  );
}

export function ShardsPage({ lang }: { lang: string }) {
  const t = textFor(lang);
  const at = (href: string) => linkIn(lang, href);
  return (
    <>
      <JsonLd nodes={[breadcrumbLd([{ name: t("nav.shards"), path: "/shards" }], lang, t("nav.home.short"))]} />
      <header className={s.hero}>
        <div className={s.copy}>
          <p className={s.kicker}>
            {t("nav.shards")} · {t("support.beta")}
          </p>
          <h1>{lines(t("shards.title"))}</h1>
          <p>{t("shards.lede")}</p>
          <a href="#official">{t("shards.jump")} ↓</a>
        </div>
        <Scene lang={lang} />
      </header>

      <section className={s.section} aria-labelledby="official">
        <div className={s.head}>
          <div>
            <h2 id="official">{t("shards.official")}</h2>
            <p>{t("shards.official.lede")}</p>
          </div>
        </div>
        <ul className={s.shards}>
          {shards.map((x) => {
            const Icon = iconOf(`shard "${x.id}"`, x.icon);
            return (
              <li key={x.id}>
                <Link href={at(`/shards/${x.id}`)}>
                  <div className={s.meta}>
                    <Icon />
                    <StageChip support="beta" t={t} />
                  </div>
                  <h3>
                    {x.name} <span aria-hidden="true">↗</span>
                  </h3>
                  <p>{shardLine(lang, x.id)}</p>
                  <small>{x.requires.length ? t("pane.needs", { needs: capabilitiesIn(lang, x.requires) }) : t("why.nothing")}</small>
                </Link>
              </li>
            );
          })}
        </ul>
      </section>

      <Community lang={lang} />

      <section className={s.section} aria-labelledby="add">
        <div className={s.head}>
          <h2 id="add">{t("shards.add")}</h2>
        </div>
        <ol className={s.steps}>
          {[1, 2, 3].map((n) => (
            <li key={n}>
              <h3>{t(`shards.add.${n}`)}</h3>
              <p>{t(`shards.add.${n}.sub`)}</p>
            </li>
          ))}
        </ol>
        <p className={s.note}>{t("shards.play")}</p>
      </section>

      <section className={`${s.section} ${s.pair}`} aria-label={t("shards.more")}>
        <div className={`${m.card} ${s.panel}`}>
          <h2>{t("shards.trust")}</h2>
          <p>{t("shards.trust.access")}</p>
          <p>{t("shards.trust.others")}</p>
        </div>
        <div className={`${m.card} ${s.panel}`}>
          <h2>{t("shards.build")}</h2>
          <p>{rich(t, "shards.build.lede", { example: <a href="https://github.com/GlassworksHQ/glassworks/tree/main/shards/hello">{t("shards.build.example")}</a> })}</p>
          <p>{t("shards.build.preview")}</p>
          <Link href="/docs/shards">{t("shards.build.guide")} →</Link>
        </div>
      </section>
    </>
  );
}
