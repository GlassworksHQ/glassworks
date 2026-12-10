"use client";

import { useEffect, useRef, useState, type ReactNode } from "react";
import s from "./VitroStory.module.css";

/*
 * /vitro's hero as one scroll. A wall panel scrolls a dashboard the whole way down. Scrolling first
 * puts the usual stack under it (Home Assistant's web frontend in a browser engine), and the panel's
 * dashboard steps along at the page-redraw rate Clarity measured; then the browser drops out, Vitro
 * takes its place and the same dashboard glides. Next the cards light up by the tier that draws them,
 * and last the two Clarity grades. Every number is the story frame's committed Clarity summary
 * (src/lib/vitroPage.ts), passed in from the server.
 *
 * Everything is driven by one number, p (0 → 1 through the section), eased toward the scroll
 * position each frame, as in StackStory.
 */

export type StoryEngine = { grade: string; ramMb: number; restart: string; usable: string; updates: string; scrollFps: number };

export type VitroStoryProps = {
  frame: string;
  web: StoryEngine;
  vitro: StoryEngine;
  /** "17×" faster to usable on the heavy dashboard */
  usableFactor: string;
  /** "74%" less idle RAM */
  ramSaved: string;
  coreCards: number;
  hacsCards: number;
  /** the two engines' Clarity seals, drawn on the server */
  seals: { web: ReactNode; vitro: ReactNode };
  frameHref: string;
};

const clamp = (v: number, a = 0, b = 1) => Math.min(b, Math.max(a, v));
const ease = (a: number, b: number, v: number) => {
  const t = clamp((v - a) / (b - a));
  return t * t * (3 - 2 * t);
};
const lerp = (a: number, b: number, t: number) => a + (b - a) * t;
/** a beat's words: in over [a, a + 0.04], out over [b - 0.04, b] */
const beat = (a: number, b: number, p: number) => (a <= 0 ? 1 : ease(a, a + 0.04, p)) * (b >= 1 ? 1 : 1 - ease(b - 0.04, b, p));

/* the beats, as ranges of p */
const BEATS: [number, number][] = [
  [0, 0.11],
  [0.13, 0.37],
  [0.39, 0.59],
  [0.61, 0.8],
  [0.82, 1],
];

/* the panel's dashboard: three columns of cards, one block tall, drawn twice so it loops */
type Kind = "tile" | "graph" | "camera" | "gauge" | "buttons" | "chart";
type Card = { col: number; y: number; h: number; tier: 1 | 2 | 3; kind: Kind };
const COL_X = [64, 184, 304];
const COL_W = 112;
const BLOCK = 312;
const CARDS: Card[] = [
  { col: 0, y: 0, h: 44, tier: 1, kind: "tile" },
  { col: 0, y: 52, h: 92, tier: 1, kind: "graph" },
  { col: 0, y: 152, h: 44, tier: 2, kind: "tile" },
  { col: 0, y: 204, h: 100, tier: 1, kind: "camera" },
  { col: 1, y: 0, h: 100, tier: 1, kind: "camera" },
  { col: 1, y: 108, h: 44, tier: 1, kind: "tile" },
  { col: 1, y: 160, h: 92, tier: 2, kind: "gauge" },
  { col: 1, y: 260, h: 44, tier: 1, kind: "tile" },
  { col: 2, y: 0, h: 44, tier: 2, kind: "buttons" },
  { col: 2, y: 52, h: 44, tier: 1, kind: "tile" },
  { col: 2, y: 104, h: 120, tier: 3, kind: "chart" },
  { col: 2, y: 232, h: 72, tier: 1, kind: "tile" },
];
const TIER_CLASS = { 1: s.t1, 2: s.t2, 3: s.t3 } as const;

function CardBody({ c, x, y }: { c: Card; x: number; y: number }) {
  const w = COL_W;
  switch (c.kind) {
    case "tile":
      return (
        <>
          <circle cx={x + 18} cy={y + 22} r="9" className={s.ico} />
          <rect x={x + 33} y={y + 15} width={w * 0.42} height="5" rx="2.5" className={s.line} />
          <rect x={x + 33} y={y + 25} width={w * 0.26} height="4" rx="2" className={s.lineFaint} />
        </>
      );
    case "graph":
      return (
        <>
          <rect x={x + 10} y={y + 11} width={w * 0.38} height="5" rx="2.5" className={s.line} />
          <path
            d={`M${x + 8} ${y + 70} C ${x + 28} ${y + 50}, ${x + 40} ${y + 76}, ${x + 58} ${y + 56} S ${x + 88} ${y + 38}, ${x + w - 8} ${y + 48}`}
            className={s.spark}
          />
        </>
      );
    case "camera":
      return (
        <>
          <rect x={x + 4} y={y + 4} width={w - 8} height={c.h - 8} rx="7" className={s.cam} />
          <path d={`M${x + w / 2 - 6} ${y + c.h / 2 - 8} l14 8 -14 8z`} className={s.play} />
          <circle cx={x + 14} cy={y + 14} r="3" className={s.live} />
        </>
      );
    case "gauge":
      return (
        <>
          <path d={`M${x + 26} ${y + 66} A 30 30 0 1 1 ${x + w - 26} ${y + 66}`} className={s.arcBg} />
          <path d={`M${x + 26} ${y + 66} A 30 30 0 0 1 ${x + w / 2 + 18} ${y + 28}`} className={s.arc} />
          <rect x={x + w / 2 - 12} y={y + 52} width="24" height="7" rx="3.5" className={s.line} />
        </>
      );
    case "buttons":
      return (
        <>
          {[0, 1, 2].map((i) => (
            <circle key={i} cx={x + 22 + i * 34} cy={y + 22} r="11" className={i === 0 ? s.icoOn : s.ico} />
          ))}
        </>
      );
    case "chart":
      return (
        <>
          <rect x={x + 10} y={y + 11} width={w * 0.44} height="5" rx="2.5" className={s.line} />
          {[0, 1, 2, 3, 4, 5, 6].map((i) => {
            const bh = [30, 48, 22, 60, 40, 70, 52][i];
            return <rect key={i} x={x + 12 + i * 13.5} y={y + c.h - 14 - bh} width="8" height={bh} rx="2" className={s.bar} />;
          })}
        </>
      );
  }
}

function Dashboard({ tierO }: { tierO: number }) {
  return (
    <>
      {[0, BLOCK].map((off) => (
        <g key={off}>
          {CARDS.map((c, i) => {
            const x = COL_X[c.col];
            const y = 56 + off + c.y;
            return (
              <g key={i}>
                <rect x={x} y={y} width={COL_W} height={c.h} rx="10" className={s.card} />
                <rect
                  x={x}
                  y={y}
                  width={COL_W}
                  height={c.h}
                  rx="10"
                  className={`${s.tint} ${TIER_CLASS[c.tier]}`}
                  style={{ opacity: tierO }}
                />
                <CardBody c={c} x={x} y={y} />
                {c.tier === 3 && (
                  <text x={x + COL_W - 8} y={y + 16} textAnchor="end" className={s.islandTag} style={{ opacity: tierO }}>
                    127.0.0.1
                  </text>
                )}
              </g>
            );
          })}
        </g>
      ))}
    </>
  );
}

const MB = (v: number) => `${Math.round(v).toLocaleString("en-US")} MB`;
const FPS = (v: number) => `${v.toFixed(1)} fps`;

export function VitroStory(props: VitroStoryProps) {
  const { frame, web, vitro, usableFactor, ramSaved, coreCards, hacsCards, seals, frameHref } = props;
  const ref = useRef<HTMLElement>(null);
  const [p, setP] = useState(0);

  useEffect(() => {
    const reduce = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
    let cur = 0;
    let raf = 0;
    const target = () => {
      const el = ref.current;
      if (!el) return 0;
      const r = el.getBoundingClientRect();
      return clamp(-r.top / Math.max(1, r.height - window.innerHeight));
    };
    // ease toward the scroll position, then stop: no frames while nothing moves
    const tick = () => {
      const t = target();
      cur = reduce ? t : cur + (t - cur) * 0.14;
      const settled = Math.abs(t - cur) < 0.0005;
      if (settled) cur = t;
      setP(cur);
      raf = settled ? 0 : requestAnimationFrame(tick);
    };
    const kick = () => {
      if (!raf) raf = requestAnimationFrame(tick);
    };
    kick();
    window.addEventListener("scroll", kick, { passive: true });
    window.addEventListener("resize", kick);
    return () => {
      cancelAnimationFrame(raf);
      window.removeEventListener("scroll", kick);
      window.removeEventListener("resize", kick);
    };
  }, []);

  /* jump to a beat */
  const goTo = (i: number) => {
    const el = ref.current;
    if (!el) return;
    const span = el.offsetHeight - window.innerHeight;
    const [a, b] = BEATS[i];
    const reduce = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
    window.scrollTo({ top: el.offsetTop + span * ((a + b) / 2), behavior: reduce ? "instant" : "smooth" });
  };

  const stackO = ease(0.09, 0.17, p); // the layers under the panel, and the meters
  const dropO = ease(0.39, 0.5, p); // 0 the browser, 1 Vitro
  const tierO = ease(0.6, 0.68, p) * (1 - ease(0.82, 0.88, p) * 0.55);
  const browser = stackO > 0.5 && dropO < 0.5;
  const o = BEATS.map(([a, b]) => beat(a, b, p));
  const active = o.indexOf(Math.max(...o));

  const ram = lerp(web.ramMb, vitro.ramMb, dropO);
  const fps = lerp(web.scrollFps, vitro.scrollFps, dropO);
  const ramMax = Math.max(web.ramMb, vitro.ramMb) * 1.06;

  return (
    <section ref={ref} className={s.story} aria-label="Vitro, and why it's faster">
      <div className={s.sticky}>
        <div className={s.text}>
          {/* 0. hero */}
          <div className={s.beat} style={{ opacity: o[0], transform: `translateY(${-24 * (1 - o[0])}px)` }} inert={o[0] < 0.5}>
            <span className={s.status}>
              <span className={s.statusChip}>
                {/* eslint-disable-next-line @next/next/no-img-element -- the brand's own SVG, drawn as is */}
                <img src="/brand/vitro.svg" alt="" width={16} height={16} />
                <b>Vitro</b>
              </span>
              <span className={`${s.statusChip} ${s.labs}`}>Labs · off by default</span>
            </span>
            <h1 className={s.h1}>Your Home Assistant dashboard, minus the browser</h1>
            <p className={s.lede}>
              Vitro is an optional renderer built into Glassworks. It reads the dashboard you already have and draws it with native Android views: no browser process, nothing installed in Home Assistant, nothing to rebuild.
            </p>
            <div className={s.ctas}>
              <a className={s.primary} href="#try">
                Try Vitro
              </a>
              <a className={s.secondary} href="#vitro-check">
                Check your dashboard
              </a>
            </div>
            <span className={s.scrollHint} aria-hidden="true">
              Scroll to drop the browser
            </span>
          </div>

          {/* 1. the browser */}
          <div className={s.beat} style={{ opacity: o[1] }} inert={o[1] < 0.5}>
            <span className={s.label}>The usual way</span>
            <h2 className={s.h2}>A whole browser, just to draw your cards</h2>
            <p className={s.body}>
              Nearly every Home Assistant wall panel runs the web frontend inside a browser. On the {frame}, that browser sits at <b>{MB(web.ramMb)}</b> at idle.
              On a heavy dashboard the picture slides at about 23 fps, but the page underneath redraws only <b>{web.scrollFps} times a second</b>, so values and new cards
              lag behind your finger.
            </p>
            <dl className={s.pair}>
              <div>
                <dt>Heavy dashboard usable</dt>
                <dd>{web.usable}</dd>
              </div>
              <div>
                <dt>App restart</dt>
                <dd>{web.restart}</dd>
              </div>
            </dl>
          </div>

          {/* 2. Vitro */}
          <div className={s.beat} style={{ opacity: o[2] }} inert={o[2] < 0.5}>
            <span className={`${s.label} ${s.labelLit}`}>Vitro</span>
            <h2 className={s.h2}>So we took the browser out</h2>
            <p className={s.body}>
              Vitro talks to Home Assistant over the same WebSocket API, reads your Lovelace config, themes, fonts and templates, and draws every card with native
              views. It holds <b>{FPS(vitro.scrollFps)}</b> page and screen alike, about 2.5× smoother on screen, at <b>{MB(vitro.ramMb)}</b> idle.
            </p>
            <dl className={s.pair}>
              <div>
                <dt>Heavy dashboard usable</dt>
                <dd className={s.lit}>{vitro.usable}</dd>
              </div>
              <div>
                <dt>App restart</dt>
                <dd className={s.lit}>{vitro.restart}</dd>
              </div>
            </dl>
          </div>

          {/* 3. tiers */}
          <div className={s.beat} style={{ opacity: o[3] }} inert={o[3] < 0.5}>
            <span className={s.label}>Three tiers, picked per card</span>
            <h2 className={s.h2}>Every card takes the fastest faithful path</h2>
            <ol className={s.tiers}>
              <li>
                <i className={s.k1} aria-hidden="true" />
                <div>
                  <b>Native core</b>
                  <span>
                    {coreCards} built-in cards, the Home overview, 15 tile features and 7,447 icons, in native views.
                  </span>
                </div>
              </li>
              <li>
                <i className={s.k2} aria-hidden="true" />
                <div>
                  <b>Native HACS</b>
                  <span>{hacsCards} popular HACS cards, from Mushroom to button-card, redrawn in Kotlin.</span>
                </div>
              </li>
              <li>
                <i className={s.k3} aria-hidden="true" />
                <div>
                  <b>Micro-islands</b>
                  <span>Anything else gets a tiny GeckoView island on 127.0.0.1, for that card alone. No islands, no browser at all.</span>
                </div>
              </li>
            </ol>
          </div>

          {/* 4. graded */}
          <div className={s.beat} style={{ opacity: o[4] }} inert={o[4] < 0.5}>
            <span className={s.label}>Clarity, same panel, same dashboards</span>
            <h2 className={s.h2}>
              From {web.grade} to {vitro.grade}, on a 2 GB light switch
            </h2>
            <div className={s.seals}>
              <figure>
                {seals.web}
                <figcaption>Web engine</figcaption>
              </figure>
              <span className={s.arrow} aria-hidden="true">
                →
              </span>
              <figure>
                {seals.vitro}
                <figcaption>Vitro</figcaption>
              </figure>
            </div>
            <dl className={s.grid}>
              <div>
                <dt>Heavy dashboard usable</dt>
                <dd>
                  {web.usable} → <b>{vitro.usable}</b> <em>{usableFactor} faster</em>
                </dd>
              </div>
              <div>
                <dt>Idle RAM</dt>
                <dd>
                  {MB(web.ramMb)} → <b>{MB(vitro.ramMb)}</b> <em>{ramSaved} less</em>
                </dd>
              </div>
              <div>
                <dt>Live update (p95)</dt>
                <dd>
                  {web.updates} → <b>{vitro.updates}</b>
                </dd>
              </div>
              <div>
                <dt>App restart</dt>
                <dd>
                  {web.restart} → <b>{vitro.restart}</b>
                </dd>
              </div>
            </dl>
            <a className={s.more} href={frameHref}>
              The full {frame} report →
            </a>
          </div>
        </div>

        <div className={s.stage}>
          <svg viewBox="0 0 480 560" className={s.svg} role="img" aria-label={`A wall panel scrolling a dashboard: first through a browser engine, then drawn natively by Vitro`}>
            <defs>
              <linearGradient id="vs-lit" x1="0" y1="0" x2="1" y2="1">
                <stop offset="0" stopColor="var(--sky)" />
                <stop offset="1" stopColor="var(--violet)" />
              </linearGradient>
              <linearGradient id="vs-curtain" x1="0" y1="0" x2="0" y2="1">
                <stop offset="0" className={s.curtainStop} stopOpacity="0" />
                <stop offset="0.45" className={s.curtainStop} stopOpacity="1" />
              </linearGradient>
              <radialGradient id="vs-glow">
                <stop offset="0" stopColor="var(--sky)" stopOpacity="0.22" />
                <stop offset="1" stopColor="var(--violet)" stopOpacity="0" />
              </radialGradient>
              <clipPath id="vs-screen">
                <rect x="54" y="24" width="372" height="262" rx="12" />
              </clipPath>
            </defs>

            {/* Vitro's light under the panel */}
            <ellipse cx="240" cy="200" rx="250" ry="190" fill="url(#vs-glow)" style={{ opacity: 0.35 + 0.65 * dropO }} />

            {/* the panel */}
            <rect x="40" y="10" width="400" height="290" rx="24" className={s.bezel} />
            <g clipPath="url(#vs-screen)">
              <rect x="54" y="24" width="372" height="262" className={s.screen} />
              <g className={`${s.scroller} ${browser ? s.choppy : ""}`}>
                <Dashboard tierO={tierO} />
              </g>
              {/* a browser's unpainted edge: what a fling reaches before the page redraws */}
              <rect x="54" y="226" width="372" height="60" fill="url(#vs-curtain)" style={{ opacity: browser ? stackO * (1 - dropO) : 0 }} className={s.curtain} />
              {/* the view's header */}
              <rect x="54" y="24" width="372" height="28" className={s.header} />
              <rect x="66" y="34" width="44" height="8" rx="4" className={s.line} />
              <rect x="120" y="34" width="30" height="8" rx="4" className={s.lineFaint} />
              <rect x="158" y="34" width="30" height="8" rx="4" className={s.lineFaint} />
            </g>
            <rect x="54" y="24" width="372" height="262" rx="12" className={s.glassEdge} />

            {/* what draws it */}
            <g style={{ opacity: stackO }}>
              <line x1="240" y1="300" x2="240" y2="470" className={s.wireRail} />
              <line x1="240" y1="300" x2="240" y2="470" className={`${s.wire} ${dropO > 0.5 ? s.wireFast : ""}`} />

              <g style={{ opacity: 1 - dropO, transform: `translateY(${dropO * 46}px)` }}>
                <rect x="70" y="318" width="340" height="40" rx="11" className={s.plate} />
                <text x="88" y="343" className={s.plateText}>
                  HA web frontend
                </text>
                <text x="392" y="343" textAnchor="end" className={s.plateSub}>
                  JavaScript
                </text>
                <rect x="70" y="368" width="340" height="40" rx="11" className={s.plate} />
                <text x="88" y="393" className={s.plateText}>
                  Browser engine
                </text>
                <text x="392" y="393" textAnchor="end" className={s.plateSub}>
                  GeckoView or WebView
                </text>
              </g>

              <g style={{ opacity: dropO, transform: `translateY(${(1 - dropO) * -20}px)` }}>
                <rect x="70" y="338" width="340" height="52" rx="13" className={s.vitroPlate} />
                <image href="/brand/vitro.svg" x="86" y="352" width="24" height="24" />
                <text x="120" y="369" className={s.vitroText}>
                  Vitro
                </text>
                <text x="392" y="369" textAnchor="end" className={s.plateSub}>
                  native Android views
                </text>
              </g>

              <rect x="70" y="424" width="340" height="40" rx="11" className={s.plateHa} />
              <text x="88" y="449" className={s.plateText}>
                Home Assistant
              </text>
              <text x="392" y="449" textAnchor="end" className={s.plateSub}>
                your dashboard, unchanged
              </text>
            </g>

            {/* the meters */}
            <g style={{ opacity: stackO }} className={s.meters}>
              <text x="70" y="496" className={s.meterLabel}>
                Idle RAM
              </text>
              <text x="410" y="496" textAnchor="end" className={`${s.meterValue} ${dropO > 0.5 ? s.meterLit : ""}`}>
                {MB(ram)}
              </text>
              <rect x="70" y="503" width="340" height="6" rx="3" className={s.meterBg} />
              <rect x="70" y="503" width={(340 * ram) / ramMax} height="6" rx="3" className={dropO > 0.5 ? s.meterVitro : s.meterWeb} />

              <text x="70" y="532" className={s.meterLabel}>
                Page redraws, heavy scroll
              </text>
              <text x="410" y="532" textAnchor="end" className={`${s.meterValue} ${dropO > 0.5 ? s.meterLit : ""}`}>
                {FPS(fps)}
              </text>
              <rect x="70" y="539" width="340" height="6" rx="3" className={s.meterBg} />
              <rect x="70" y="539" width={(340 * fps) / 60} height="6" rx="3" className={dropO > 0.5 ? s.meterVitro : s.meterWeb} />
            </g>
          </svg>
        </div>

        <nav className={s.dots} aria-label="Story steps">
          {BEATS.map((_, i) => (
            <button key={i} type="button" className={`${s.dot} ${active === i ? s.dotOn : ""}`} onClick={() => goTo(i)} aria-label={`Step ${i + 1} of ${BEATS.length}`} aria-current={active === i} />
          ))}
        </nav>
      </div>
    </section>
  );
}
