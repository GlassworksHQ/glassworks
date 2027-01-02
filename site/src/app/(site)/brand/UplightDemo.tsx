"use client";

import { useState, type CSSProperties } from "react";
import { kilnPlates, markPlates } from "@glassworks/brand";
import "@glassworks/brand/uplight.css";
import s from "./brand.module.css";

type PresetId = "full" | "half" | "off" | "kiln";

const PRESETS: {
  id: PresetId;
  label: string;
  height: number;
  off?: boolean;
  ember?: boolean;
  dot: "ok" | "work" | "bad";
  status: string;
  value: string;
  detail: string;
  note: string;
}[] = [
  {
    id: "full",
    label: "100%",
    height: 1,
    dot: "ok",
    status: "Connected",
    value: "21:42",
    detail: "Living room · full brightness",
    note: "class=\"gw-lamp\" style=\"--h: 1\"",
  },
  {
    id: "half",
    label: "50%",
    height: 0.5,
    dot: "ok",
    status: "Connected",
    value: "50%",
    detail: "Sound volume · lower glow, shorter day line",
    note: "class=\"gw-lamp\" style=\"--h: 0.5\"",
  },
  {
    id: "off",
    label: "Off",
    height: 0,
    off: true,
    dot: "bad",
    status: "Home Assistant unreachable",
    value: "21:42",
    detail: "Lamp goes dark; only the dot turns rose",
    note: "class=\"gw-lamp gw-lamp-off\"",
  },
  {
    id: "kiln",
    label: "Kiln",
    height: 0.72,
    ember: true,
    dot: "work",
    status: "Writing system image",
    value: "Step 3 of 4",
    detail: "Ember belongs to Kiln alone",
    note: "class=\"gw-lamp gw-lamp-ember\" style=\"--h: 0.72\"",
  },
];

function PackageMark({ ember }: { ember?: boolean }) {
  const plates = ember ? kilnPlates("small") : markPlates("small");
  return (
    <svg viewBox="0 0 120 120" width={22} height={22} aria-hidden="true" className={s.upMark}>
      {plates.map((p, i) =>
        p.lit ? (
          <path key={i} d={p.d} fill={ember ? "url(#gw-ember)" : "url(#gw-lit)"} />
        ) : (
          <path
            key={i}
            d={p.d}
            fill="none"
            stroke="currentColor"
            strokeOpacity={p.opacity}
            strokeWidth={p.strokeWidth}
            strokeLinejoin="round"
          />
        ),
      )}
    </svg>
  );
}

export function UplightDemo() {
  const [presetId, setPresetId] = useState<PresetId>("full");
  const p = PRESETS.find((x) => x.id === presetId) ?? PRESETS[0];
  const dotCls = p.dot === "work" ? "gw-dot gw-dot-work" : p.dot === "bad" ? "gw-dot gw-dot-bad" : "gw-dot";
  const sharedLamp = `gw-lamp${p.ember ? " gw-lamp-ember" : ""}${p.off ? " gw-lamp-off" : ""}`;
  const lampStyle = { "--h": String(p.height) } as CSSProperties;

  return (
    <div className={s.upWrap}>
      <div className={s.upBar}>
        <div className={s.upSeg} role="group" aria-label="Uplight lamp states">
          {PRESETS.map((item) => (
            <button
              key={item.id}
              type="button"
              aria-pressed={item.id === p.id}
              className={`${s.upBtn} ${item.id === p.id ? s.upBtnOn : ""}`}
              onClick={() => { setPresetId(item.id); }}
            >
              {item.label}
            </button>
          ))}
        </div>
        <code className={s.upCode}>{p.note}</code>
      </div>

      <div className={s.upStages}>
        <div className={`${s.upStage} ${s.upNight}`}>
          <div className={s.upHead}>
            <span className={s.upBrand}>
              <PackageMark ember={p.ember} />
              <span className="label">Night · panel &amp; dark web</span>
            </span>
          </div>
          <div className={s.upCenter}>
            <div className={s.upValue}>{p.value}</div>
            <div className={s.upStatus}>
              <span className={dotCls} aria-hidden="true" />
              <span>{p.status}</span>
            </div>
            <p className={s.upDetail}>{p.detail}</p>
          </div>
          <div className={s.upEdge} aria-hidden="true">
            <div className={`${sharedLamp} gw-lamp-night ${s.upLamp}`} style={lampStyle} />
          </div>
        </div>

        <div className={`${s.upStage} ${s.upDay}`}>
          <div className={s.upHead}>
            <span className={s.upBrand}>
              <PackageMark ember={p.ember} />
              <span className="label">Daylight · web light mode</span>
            </span>
          </div>
          <div className={s.upCenter}>
            <div className={s.upValue}>{p.value}</div>
            <div className={s.upStatus}>
              <span className={dotCls} aria-hidden="true" />
              <span>{p.status}</span>
            </div>
            <p className={s.upDetail}>{p.detail}</p>
          </div>
          <div className={s.upEdge} aria-hidden="true">
            <div className={`${sharedLamp} gw-lamp-day ${s.upLamp}`} style={lampStyle} />
          </div>
        </div>
      </div>
    </div>
  );
}
