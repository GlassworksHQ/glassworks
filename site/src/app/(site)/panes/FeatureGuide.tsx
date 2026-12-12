"use client";

import Link from "next/link";
import { useState } from "react";
import { paneIcon } from "@/components/DeviceBits";
import { StageChip } from "@/components/Manage";
import { panesForDevice } from "@/lib/site";
import type { Support } from "@/lib/frameText";
import s from "./panes.module.css";

type Device = { id: string; name: string; features: Partial<Record<string, { support: Support; note?: string }>> };

export function FeatureGuide({ devices }: { devices: Device[] }) {
  const [selected, setSelected] = useState("");
  const device = devices.find(d => d.id === selected);

  return (
    <section className={s.section} aria-labelledby="guide">
      <div className={s.head}>
        <div>
          <h2 id="guide">What works on your device?</h2>
          <p>Choose a device to see which features it supports. Open a feature for setup instructions.</p>
        </div>
        <div className={s.choice}>
          <select value={selected} aria-label="Check support on a device" onChange={e => { setSelected(e.target.value); }}>
            <option value="">All devices</option>
            {devices.map(d => <option key={d.id} value={d.id}>{d.name}</option>)}
          </select>
          <Link href="/frames#compare">Compare two devices →</Link>
        </div>
      </div>
      <ul className={s.features} id="general">
        {panesForDevice(device?.id).map(p => {
          const Icon = paneIcon[p.id];
          const match = device?.features[p.id];
          if (match?.support === "no") return null;
          const note = match?.note ?? (p.needs !== "nothing special" && `Needs ${p.needs}.`);
          return (
            <li key={p.id}>
              <Link href={`/panes/${p.id}`}>
                <div className={s.meta}>
                  <Icon />
                  <StageChip support={device ? match?.support ?? "unknown" : p.status} />
                </div>
                <h3>{p.name} <span aria-hidden="true">↗</span></h3>
                <p>{p.does}</p>
                {note && <small>{note}</small>}
              </Link>
            </li>
          );
        })}
      </ul>
    </section>
  );
}
