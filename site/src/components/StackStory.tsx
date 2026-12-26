"use client";

import Link from "next/link";
import { useRef, useState, type CSSProperties } from "react";
import { GitHubGlyph, MicGlyph, MusicGlyph, RadioGlyph, SensorGlyph, TimerGlyph, ChipGlyph } from "./Glyphs";
import { KILN, links } from "@/lib/links";
import s from "./StackStory.module.css";

const ENTRIES = [
  { id: "panes", name: "Panes" },
  { id: "api", name: "Pane API" },
  { id: "core", name: "Glassworks Core" },
  { id: "frame", name: "Frame" },
  { id: "hardware", name: "Hardware" },
  { id: "kiln", name: "Kiln" },
] as const;
type LayerId = (typeof ENTRIES)[number]["id"];

const guides: Record<LayerId, { text: string; href: string; link: string }> = {
  panes: {
    text: "A pane adds a feature like voice control or synced audio. It declares the hardware it needs.",
    href: "/panes", link: "Explore panes",
  },
  api: {
    text: "The Pane API lets your feature expose entities, settings and overlays without changing core.",
    href: "/docs/core/pane-api", link: "Read the API",
  },
  core: {
    text: "Core runs the dashboard, handles setup and updates, and exposes the device to Home Assistant over ESPHome.",
    href: "/docs/why-glassworks", link: "See how it works",
  },
  frame: {
    text: "A frame connects one device’s sensors, display controls and installation steps to Glassworks.",
    href: "/docs/frames", link: "Write a frame",
  },
  hardware: {
    text: "Start with an Android tablet, wall panel or mirror. See what’s inside each device and which features it supports.",
    href: "/research", link: "Read the hardware notes",
  },
  kiln: {
    text: "Kiln runs in your browser and installs Glassworks over USB. It’s separate from the software running on the device.",
    href: KILN, link: "Open Kiln",
  },
};

const icons = [MicGlyph, TimerGlyph, RadioGlyph, SensorGlyph, ChipGlyph, MusicGlyph];
const width = 268;
const depth = 178;
const step = 58;
const height = 548;
const projection = "matrix(.866 -.5 .866 .5 18 146)";

// Each drawing uses the same 30° plane and six connection points as the mark.
function Surface({ id }: { id: LayerId }) {
  if (id === "kiln") return (
    <g stroke="#ff9261" fill="none">
      {Array.from({ length: 12 }, (_, i) => (
        <rect key={i} x={10 + i * 4} y={10 + i * 4} width={248 - i * 8} height={158 - i * 8} rx="9" opacity={0.74 - i * .05} />
      ))}
    </g>
  );
  if (id === "hardware") return (
    <g stroke="currentColor" fill="none">
      {Array.from({ length: 11 }, (_, n) => (
        <g key={n}>
          <path d={`M${14 + n * 7} 167v-22l27-27V${42 + n * 3}`} opacity=".6" />
          <circle cx={14 + n * 7} cy={167} r="2" />
          <path d={`M${174 + n * 6} 135v${10 + n}h35`} />
        </g>
      ))}
      {[[22,18,42,38],[99,43,75,74],[204,18,48,34],[202,80,39,46],[18,115,30,20]].map(([x,y,w,h]) => (
        <g key={x}>
          <rect x={x - 3} y={y - 3} width={w + 6} height={h + 6} strokeWidth="4" strokeDasharray="2 4" />
          <rect x={x} y={y} width={w} height={h} rx="3" fill="#0a1724" />
          <circle cx={x + 6} cy={y + 6} r="1.7" />
        </g>
      ))}
    </g>
  );
  if (id === "frame") return (
    <g stroke="currentColor" fill="none">
      <rect x="12" y="12" width="244" height="154" rx="8" />
      <rect x="26" y="26" width="216" height="126" rx="6" strokeDasharray="4 4" />
      {[19,249].flatMap((x) => [20,158].map((y) => <circle key={x + "-" + y} cx={x} cy={y} r="3" />))}
      <rect x="99" y="155" width="70" height="8" rx="4" fill="currentColor" />
    </g>
  );
  return icons.map((Icon, i) => (
    <g key={i} transform={`translate(${13 + (i % 3) * 83} ${13 + Math.floor(i / 3) * 80})`}>
      {id === "panes" ? (
        <>
          <rect y="4" width="76" height="72" rx="12" fill="#225ba0" />
          <rect width="76" height="72" rx="12" fill="url(#dev-tile)" stroke="#d1f6ff" strokeWidth="1.3" />
          <Icon x="21" y="19" width="34" height="34" color="#0b2753" />
        </>
      ) : id === "api" ? (
        <rect width="76" height="72" rx="9" stroke="currentColor" strokeWidth="1.8" strokeDasharray="5 4" fill="#81c5ff12" />
      ) : (
        <g stroke="currentColor" fill="#152c4c">
          <rect width="76" height="72" rx="7" />
          {[0,1,2,3].map((j) => <path key={j} d={`M11 ${13 + j * 10}h${j % 2 ? 32 : 53}`} />)}
          <circle cx="14" cy="60" r="3" fill="currentColor" />
        </g>
      )}
    </g>
  ));
}

function Diagram({ active, select }: { active: LayerId; select: (id: LayerId) => void }) {
  return (
    <div className={s.diagram} role="group" aria-label="Explore the Glassworks stack">
      <svg viewBox={`0 0 605 ${height}`} aria-hidden="true">
        <defs>
          <linearGradient id="dev-tile" x2=".65" y2="1">
            <stop stopColor="#97efff" /><stop offset=".52" stopColor="#63baff" /><stop offset="1" stopColor="#a59aff" />
          </linearGradient>
          <linearGradient id="dev-edge">
            <stop stopColor="#2567a6" /><stop offset=".39" stopColor="#88dcff" /><stop offset=".41" stopColor="#336abb" /><stop offset="1" stopColor="#7a61eb" />
          </linearGradient>
          <linearGradient id="dev-plane" x2="1" y2=".5">
            <stop stopColor="#172b44" /><stop offset=".55" stopColor="#0c1b30" /><stop offset="1" stopColor="#263653" />
          </linearGradient>
          <radialGradient id="dev-heat"><stop stopColor="#fb633b" stopOpacity=".52" /><stop offset="1" stopColor="#e83262" stopOpacity="0" /></radialGradient>
        </defs>
        <ellipse cx="209" cy="434" rx="220" ry="112" fill="url(#dev-heat)" />
        <g stroke="#84cfff" opacity=".45" strokeDasharray="3 6">
          <path d="M18 146v290M250 12v290M404 101v290M172 235v290" />
        </g>
        {ENTRIES.map(({ id }, i) => (
          <g key={id} className={s.level} data-selected={id === active} data-layer={id} style={{ "--lift": `${(ENTRIES.length - 1 - i) * 46}px` } as CSSProperties}>
            <g transform={`translate(0 ${i * step})`}>
              <g className={s.surface} onClick={() => { select(id); }}>
                <g transform={`translate(0 7) ${projection}`}>
                  <rect width={width} height={depth} rx="14" fill={id === "kiln" ? "#fa5731" : "url(#dev-edge)"} />
                </g>
                <g transform={projection}>
                  <rect width={width} height={depth} rx="14" fill={id === "kiln" ? "#481b21" : "url(#dev-plane)"} stroke="currentColor" strokeWidth="2" />
                  <Surface id={id} />
                </g>
                <path className={s.signal} d="M22 148 163 230Q172 236 182 230L399 105" stroke="#e7fcff" strokeWidth="2.5" fill="none" />
              </g>
            </g>
          </g>
        )).reverse()}
        {ENTRIES.map(({ id }, i) => (
          <g key={id} className={s.lead} data-selected={id === active} data-layer={id} transform={`translate(0 ${i * step})`}>
            <path d="M366 120h40l24-18h22" fill="none" stroke="currentColor" />
            <circle cx="366" cy="120" r="3.5" fill="currentColor" />
          </g>
        ))}
      </svg>
      {ENTRIES.map(({ id, name }, index) => (
        <button type="button" key={id} style={{ top: `${(102 + step * index) / height * 100}%` }}
          aria-label={id === "core" ? "Core" : name} aria-pressed={id === active} aria-controls="layer-guide" onClick={() => { select(id); }}>
          {id === "core" ? "Core" : name}
        </button>
      ))}
    </div>
  );
}

export function StackStory({ release }: { release: { version: string; href: string } }) {
  const [active, setActive] = useState<LayerId>("panes");
  const guide = guides[active];
  const explorer = useRef<HTMLDivElement>(null);

  function selectLayer(id: LayerId) {
    setActive(id);
    // Wait for the new description to wrap. Desktop uses display: contents,
    // so only the mobile explorer has a box to bring into view.
    requestAnimationFrame(() => {
      const box = explorer.current;
      if (!box?.offsetHeight) return;
      const target = box.offsetHeight + 96 <= window.innerHeight ? box : box.querySelector("#layer-guide");
      target?.scrollIntoView({
        block: "nearest",
        behavior: window.matchMedia("(prefers-reduced-motion: reduce)").matches ? "instant" : "smooth",
      });
    });
  }
  return (
    <section className={s.hero} aria-labelledby="developer-title">
      <div className={s.copy}>
        <a className={s.release} href={release.href}>Glassworks {release.version} ↗</a>
        <h1 id="developer-title">Build on<br />Glassworks.</h1>
        <p>Bring a new Android device to Home Assistant, build a pane, or use our libraries in your own app.</p>
        <div className={s.actions}>
          <a href="#libraries">Browse libraries ↓</a>
          <a href={links.s1}><GitHubGlyph width="19" height="19" /> GitHub ↗</a>
        </div>
      </div>
      <div ref={explorer} className={s.explorer}>
        <Diagram active={active} select={selectLayer} />
        <div id="layer-guide" aria-live="polite" className={s.guide}>
          <div><span>{ENTRIES.find((entry) => entry.id === active)?.name}</span><Link href={guide.href}>{guide.link} →</Link></div>
          <p>{guide.text}</p>
        </div>
      </div>
    </section>
  );
}
