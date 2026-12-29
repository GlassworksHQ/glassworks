"use client";

import Link from "next/link";
import { Fragment, useState, type ReactNode } from "react";
import type { FrameDesign, Support } from "@glassworks/frame-card";
import { HeroModel } from "@/components/FrameCard";
import { RatingLabel, RatingValue, SupportTag, paneIcon } from "@/components/DeviceBits";
import { difficulties, tierLabel, ratingKeys, ships } from "@/lib/frameText";
import { panesForDevice, type Pane } from "@/lib/site";
import { useAt, useT } from "@/i18n/client";
import { lines } from "@/i18n/rich";
import grid from "@/components/FrameGrid.module.css";
import s from "./frames.module.css";

export function Showroom({ frames }: { frames: FrameDesign[] }) {
  const t = useT();
  const at = useAt();
  const [index, select] = useState(0);
  const device = frames[index];
  return (
    <header className={s.hero}>
      <div className={s.copy}>
        <p className={s.kicker}>{t("devices.eyebrow")}</p>
        <h1>{lines(t("devices.title"))}</h1>
        <p>{t("devices.lede")}</p>
        <div className={s.actions}>
          <Link href={at("/frames/generic-android")}>{t("devices.get")}</Link>
          <Link href={at("/buying-guide")}>{t("devices.guide")}</Link>
          <a href="#compare">{t("devices.jump")}</a>
        </div>
      </div>
      <div className={s.showroom}>
        <div className={s.stage} key={device.id}><HeroModel f={device} /></div>
        <div className={s.controls}>
          <button aria-label={t("devices.previous")} onClick={() => { select((index + frames.length - 1) % frames.length); }}>←</button>
          <span aria-live="polite"><Link href={at(`/frames/${device.id}`)}>{device.name} ↗</Link><small>{tierLabel(t, device)}</small></span>
          <button aria-label={t("devices.next")} onClick={() => { select((index + 1) % frames.length); }}>→</button>
        </div>
      </div>
    </header>
  );
}

const filters = ["all", "easy", "noRoot"] as const;
type Filter = (typeof filters)[number];

/** The app itself, then the frames; the tested devices run the app and aren't listed (lib/frames.ts). */
const tiers = ["app", "full", "device"] as const;
type Tier = (typeof tiers)[number] | "tested";

export function Catalog({ items, children }: {
  items: { id: string; kind: Tier; easy: boolean; noRoot: boolean; card: ReactNode }[];
  children: ReactNode;
}) {
  const t = useT();
  const [filter, set] = useState<Filter>("all");
  return (
    <section className={s.section} aria-labelledby="frames">
      <div className={s.head}>
        <h2 id="frames">{t("devices.browse")}</h2>
        <div className={s.filters} role="group" aria-label={t("devices.filter")}>
          {filters.map(k => (
            <button key={k} aria-pressed={filter === k} onClick={() => { set(k); }}>{t(`devices.filter.${k}`)}</button>
          ))}
        </div>
      </div>
      {tiers.map(kind => {
        const matches = items.filter(item => item.kind === kind && (filter === "all" || item[filter]));
        if (!matches.length) return null;
        return (
          <div className={s.tier} key={kind}>
            <div>
              <h3 id={`tier-${kind}`}>{t(`tier.${kind}`)}</h3>
              <p>{t(`devices.tier.${kind}`)}</p>
            </div>
            <ul className={grid.grid} aria-labelledby={`tier-${kind}`}>
              {matches.map(item => <Fragment key={item.id}>{item.card}</Fragment>)}
            </ul>
          </div>
        );
      })}
      <ul className={grid.grid}>{children}</ul>
    </section>
  );
}

type Device = Pick<FrameDesign, "id" | "name" | "status" | "ratings"> & {
  tier: string;
  features: Partial<Record<string, { support: Support; note?: string }>>;
};

export function Comparison({ devices, panes }: { devices: Device[]; panes: Pick<Pane, "id" | "name" | "frame">[] }) {
  const t = useT();
  const at = useAt();
  const [pair, setPair] = useState(() => {
    const first = devices.find(d => d.id === "generic-android") ?? devices[0];
    return [first, devices.find(d => d !== first) ?? first];
  });
  function choose(side: number, id: string) {
    const next = devices.find(d => d.id === id);
    if (!next) return;
    setPair(pair.map((current, i) => i === side ? next : current === next ? pair[side] : current));
  }
  return (
    <section id="compare" className={s.section} aria-labelledby="compare-title">
      <h2 id="compare-title">{t("devices.compare")}</h2>
      <div className={s.pickers}>
        <span>{t("devices.choose")}</span>
        {pair.map((device, i) => (
          <select key={i} aria-label={i ? t("devices.second") : t("devices.first")} value={device.id} onChange={e => { choose(i, e.target.value); }}>
            {devices.map(d => <option key={d.id} value={d.id}>{d.name}</option>)}
          </select>
        ))}
      </div>
      <h3 id="changes">{t("devices.changes")}</h3>
      <table className={s.table} aria-labelledby="changes">
        <thead><tr><th scope="col">{t("devices.installation")}</th>{pair.map(d => (
          <th key={d.id} scope="col"><Link href={at(`/frames/${d.id}`)}>{d.name} →</Link>{!ships(d.status) && ` ${t("devices.expected")}`}</th>
        ))}</tr></thead>
        <tbody>
          <tr>
            <th scope="row">{t("devices.integration")}</th>
            {pair.map(d => <td key={d.id}>{d.tier}</td>)}
          </tr>
          {ratingKeys.map(k => (
            <tr key={k}>
              <th scope="row"><RatingLabel field={k} t={t} /></th>
              {pair.map(d => <td key={d.id}><RatingValue field={k} rating={d.ratings[k]} t={t} /></td>)}
            </tr>
          ))}
        </tbody>
      </table>
      <details className={s.help}>
        <summary>{t("devices.how")}</summary>
        <dl className={s.legend}>
          {difficulties.map(d => <div key={d}><dt>{t(`rating.difficulty.${d}`)}</dt><dd>{t(`rating.difficulty.${d}.means`)}</dd></div>)}
        </dl>
      </details>
      <h3 id="matrix">{t("devices.support")}</h3>
      <table className={s.table} aria-labelledby="matrix">
        <thead><tr><th scope="col">{t("devices.pane")}</th>{pair.map(d => <th key={d.id} scope="col">{d.name}</th>)}</tr></thead>
        <tbody>
          {panesForDevice(pair[0].id, pair[1].id, panes).map(({ id, name }) => {
            const Icon = paneIcon[id];
            return (
              <tr key={id}>
                <th scope="row"><Link href={at(`/panes/${id}`)}><Icon className={s.paneIcon} />{name}</Link></th>
                {pair.map(d => {
                  const value = d.features[id];
                  return <td key={d.id}><SupportTag support={value?.support ?? "unknown"} t={t} />{value?.note && <p>{value.note}</p>}</td>;
                })}
              </tr>
            );
          })}
        </tbody>
      </table>
      <p className={s.note}>{t("devices.note")}</p>
    </section>
  );
}
