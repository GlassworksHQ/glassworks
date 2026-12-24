"use client";

import Link from "next/link";
import { useState } from "react";
import { paneIcon } from "@/components/DeviceBits";
import { StageChip } from "@/components/Manage";
import { useAt, useT } from "@/i18n/client";
import { panesForDevice, type Pane } from "@/lib/site";
import type { Support } from "@/lib/frameText";
import s from "./panes.module.css";

type Device = { id: string; name: string; features: Partial<Record<string, { support: Support; note?: string }>> };

type Feature = Pick<Pane, "id" | "name" | "does" | "status" | "frame"> & { needs?: string };

export function FeatureGuide({ devices, panes }: { devices: Device[]; panes: Feature[] }) {
  const t = useT();
  const at = useAt();
  const [selected, setSelected] = useState("");
  const device = devices.find(d => d.id === selected);

  return (
    <section className={s.section} aria-labelledby="guide">
      <div className={s.head}>
        <div>
          <h2 id="guide">{t("features.guide")}</h2>
          <p>{t("features.guide.lede")}</p>
        </div>
        <div className={s.choice}>
          <select value={selected} aria-label={t("features.guide.check")} onChange={e => { setSelected(e.target.value); }}>
            <option value="">{t("features.guide.all")}</option>
            {devices.map(d => <option key={d.id} value={d.id}>{d.name}</option>)}
          </select>
          <Link href={at("/frames#compare")}>{t("features.guide.compare")}</Link>
        </div>
      </div>
      <ul className={s.features} id="general">
        {panesForDevice(device?.id, undefined, panes).map(p => {
          const Icon = paneIcon[p.id];
          const match = device?.features[p.id];
          if (match?.support === "no") return null;
          const note = match?.note ?? p.needs;
          return (
            <li key={p.id}>
              <Link href={at(`/panes/${p.id}`)}>
                <div className={s.meta}>
                  <Icon />
                  <StageChip support={device ? match?.support ?? "unknown" : p.status} t={t} />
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
