"use client";

import Link from "next/link";
import { Fragment, useState, type ReactNode } from "react";
import { FRAME_KINDS, type FrameDesign, type FrameKind, type Support } from "@glassworks/frame-card";
import { HeroModel } from "@/components/FrameCard";
import { RatingLabel, RatingValue, SupportTag, paneIcon } from "@/components/DeviceBits";
import { deviceTier, tierLabel, difficultyHelp, ratingKeys, ships } from "@/lib/frameText";
import { panesForDevice } from "@/lib/site";
import grid from "@/components/FrameGrid.module.css";
import s from "./frames.module.css";

export function Showroom({ frames }: { frames: FrameDesign[] }) {
  const [index, select] = useState(() => Math.max(0, frames.findIndex(f => f.id === "google-pixel-tablet")));
  const device = frames[index];
  return (
    <header className={s.hero}>
      <div className={s.copy}>
        <p className={s.kicker}>Devices</p>
        <h1>Find your <br />display.</h1>
        <p>Turn an Android tablet into a Home Assistant display, or bring Glassworks to a wall panel or smart mirror.</p>
        <div className={s.actions}>
          <Link href="/frames/generic-android">Get the Android app →</Link>
          <a href="#compare">Compare devices ↓</a>
        </div>
      </div>
      <div className={s.showroom}>
        <div className={s.stage} key={device.id}><HeroModel f={device} /></div>
        <div className={s.controls}>
          <button aria-label="Previous device" onClick={() => { select((index + frames.length - 1) % frames.length); }}>←</button>
          <span aria-live="polite"><Link href={`/frames/${device.id}`}>{device.name} ↗</Link><small>{tierLabel(device)}</small></span>
          <button aria-label="Next device" onClick={() => { select((index + 1) % frames.length); }}>→</button>
        </div>
      </div>
    </header>
  );
}

const descriptions: Record<FrameKind, string> = {
  full: "Glassworks has a dedicated build for this hardware, with deep integration for features like built-in radios or relays.",
  device: "Glassworks has verified the guided install on this hardware. Some models use the standard Android app.",
  tested: "Community members have reported running the standard Android app on these devices. No model-specific setup is needed.",
};

const filters = { all: "All devices", easy: "Easy setup", noRoot: "App install only" };
type Filter = keyof typeof filters;

export function Catalog({ items, children }: {
  items: { id: string; kind: FrameKind | null; easy: boolean; noRoot: boolean; card: ReactNode }[];
  children: ReactNode;
}) {
  const [filter, set] = useState<Filter>("all");
  return (
    <section className={s.section} aria-labelledby="frames">
      <div className={s.head}>
        <h2 id="frames">Browse devices</h2>
        <div className={s.filters} role="group" aria-label="Filter devices">
          {(Object.keys(filters) as Filter[]).map(k => (
            <button key={k} aria-pressed={filter === k} onClick={() => { set(k); }}>{filters[k]}</button>
          ))}
        </div>
      </div>
      {FRAME_KINDS.map(kind => {
        const matches = items.filter(item => item.kind === kind && (filter === "all" || item[filter]));
        if (!matches.length) return null;
        return (
          <div className={s.tier} key={kind}>
            <div>
              <h3 id={`tier-${kind}`}>{deviceTier[kind]}</h3>
              <p>{descriptions[kind]}</p>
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

export function Comparison({ devices }: { devices: Device[] }) {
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
      <h2 id="compare-title">Compare devices</h2>
      <div className={s.pickers}>
        <span>Choose two devices</span>
        {pair.map((device, i) => (
          <select key={i} aria-label={i ? "Second device" : "First device"} value={device.id} onChange={e => { choose(i, e.target.value); }}>
            {devices.map(d => <option key={d.id} value={d.id}>{d.name}</option>)}
          </select>
        ))}
      </div>
      <h3 id="changes">What installing changes</h3>
      <table className={s.table} aria-labelledby="changes">
        <thead><tr><th scope="col">Installation</th>{pair.map(d => (
          <th key={d.id} scope="col"><Link href={`/frames/${d.id}`}>{d.name} →</Link>{!ships(d.status) && " (expected)"}</th>
        ))}</tr></thead>
        <tbody>
          <tr>
            <th scope="row">Integration</th>
            {pair.map(d => <td key={d.id}>{d.tier}</td>)}
          </tr>
          {ratingKeys.map(k => (
            <tr key={k}>
              <th scope="row"><RatingLabel field={k} /></th>
              {pair.map(d => <td key={d.id}><RatingValue field={k} rating={d.ratings[k]} /></td>)}
            </tr>
          ))}
        </tbody>
      </table>
      <details className={s.help}>
        <summary>How we rate installation difficulty</summary>
        <dl className={s.legend}>
          {difficultyHelp.map(h => <div key={h.name}><dt>{h.name}</dt><dd>{h.means}</dd></div>)}
        </dl>
      </details>
      <h3 id="matrix">Feature support</h3>
      <table className={s.table} aria-labelledby="matrix">
        <thead><tr><th scope="col">Pane</th>{pair.map(d => <th key={d.id} scope="col">{d.name}</th>)}</tr></thead>
        <tbody>
          {panesForDevice(pair[0].id, pair[1].id).map(({ id, name }) => {
            const Icon = paneIcon[id];
            return (
              <tr key={id}>
                <th scope="row"><Link href={`/panes/${id}`}><Icon className={s.paneIcon} />{name}</Link></th>
                {pair.map(d => {
                  const value = d.features[id];
                  return <td key={d.id}><SupportTag support={value?.support ?? "unknown"} />{value?.note && <p>{value.note}</p>}</td>;
                })}
              </tr>
            );
          })}
        </tbody>
      </table>
      <p className={s.note}>“Depends” means the feature needs hardware only some devices include. “Not checked” means we haven’t verified it on that device yet.</p>
    </section>
  );
}
