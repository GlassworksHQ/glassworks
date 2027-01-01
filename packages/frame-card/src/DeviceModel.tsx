'use client';
// A frame's 3D mockup, as on glassworks.dev (`DeviceModel.tsx`, fbfd364): the front glass is one CSS-3D
// plane with the frame's render (or an example dashboard); the body's sides, any parts and a floor shadow are geometry.ts's
// projection of the frame's model, drawn as SVG behind the glass. Light moves, glass doesn't. A dock is drawn on its
// own, behind the body, so the body can lift off it on hover (--undock, DeviceModel.module.css).
// Colours are styles, not attributes: a frame with a dark look paints CSS light-dark() (geometry.ts `either`).
import { Children, useEffect, useMemo, useRef, type CSSProperties, type ReactNode } from 'react';
import type { FrameModel } from './frame';
import { geometry, type Layout, type View } from './geometry';
import { PAINT } from './paint';
import s from './DeviceModel.module.css';

const PAINT_VARS = {
  '--dev-glass': PAINT.glass, '--dev-mirror-a': PAINT.mirrorA, '--dev-mirror-b': PAINT.mirrorB, '--dev-mirror-c': PAINT.mirrorC,
} as CSSProperties;

/**
 * A speaker's cloth, as a tile in stage units: a plain weave, threads over and under in turn, each a little darker or
 * lighter than the next (a melange). Drawn from a fixed seed, so a page rendered twice is the same.
 */
const CLOTH = (() => {
  const n = 20;
  const cell = 0.17;
  const paths = ['', '', ''];
  let seed = 7;
  for (let y = 0; y < n; y++) {
    for (let x = 0; x < n; x++) {
      seed = (seed * 16807) % 2147483647;
      const r = seed / 2147483647 + ((x + y) % 2 ? 0.16 : -0.16);
      const shade = r < 0.22 ? 0 : r < 0.5 ? 1 : r > 0.8 ? 2 : -1;
      if (shade >= 0) paths[shade] += `M${+(x * cell).toFixed(2)} ${+(y * cell).toFixed(2)}h${cell}v${cell}h-${cell}z`;
    }
  }
  const [dark, mid, light] = paths as [string, string, string];
  return {
    size: n * cell,
    threads: [{ d: dark, fill: 'black', opacity: 0.17 }, { d: mid, fill: 'black', opacity: 0.08 }, { d: light, fill: 'white', opacity: 0.26 }],
  };
})();

/**
 * `aspect` is the stage's width / height: 2 by default, as on Kiln's cards; a taller stage, e.g. 0.8, suits a portrait frame's own page.
 * `screen` is the URL of the frame's render (frame.json `render`) to show on the glass; without it, an example dashboard.
 * The render loads lazily; `priority` loads it at once, for a model that is a page's largest paint.
 * `view` turns the camera from the mount's own (geometry.ts `View`), e.g. toward the text beside the model.
 * `children`, if given, are the screen's content instead of the render or the example dashboard, e.g. a live
 * mockup on glassworks.dev's home page. The screen is an inline-size container, so they can size to it. The
 * model is then a labelled group rather than an image, so content that can be used stays reachable.
 * `face` is drawn on the front itself, over the screen and the frame around it, e.g. a sensor in a mirror's
 * forehead; it is placed in the front's box (a percentage of the body) and turns with the model.
 * `rear` puts hardware on the back of the model, or on the back of its speaker if it has one.
 * The slot stays mounted through a turn so a guide can animate its contents in place.
 */
/** A slot holds something to render: not nothing, and not a list of nothing (React renders none of null, a boolean or '') */
const present = (n: ReactNode) => Children.toArray(n).some((c) => c !== '');

export function DeviceModel({ id, model, label, aspect = 2, screen, priority = false, view, children, face, rear }: { id: string; model: FrameModel; label: string; aspect?: number; screen?: string; priority?: boolean; view?: View; children?: ReactNode; face?: ReactNode; rear?: ReactNode }) {
  const stage = useRef<HTMLDivElement>(null);
  const rx = view?.rx;
  const ry = view?.ry;
  const g = useMemo(() => geometry(model, aspect, rx === undefined || ry === undefined ? undefined : { rx, ry }), [model, aspect, rx, ry]);
  // --u = 1% of the stage width, for the depth and perspective lengths
  useEffect(() => {
    const el = stage.current;
    if (!el) return;
    const set = () => el.style.setProperty('--u', `${el.clientWidth / 100}px`);
    set();
    const ro = new ResizeObserver(set);
    ro.observe(el);
    return () => ro.disconnect();
  }, []);
  const blur = `frame-floor-${id}`;
  const weave = `frame-weave-${id}`;
  const heather = `frame-heather-${id}`;
  const cloth = `frame-cloth-${id}`;
  const shade = `frame-shade-${id}`;
  const { dock, pedestal, rear: { visible: turned } } = g;
  const stand = g.parts.map((p, i) => <line key={i} x1={p.x1} y1={p.y1} x2={p.x2} y2={p.y2} style={{ stroke: p.color }} strokeWidth={p.width} strokeLinecap="round" />);
  // live content in either slot makes the model a group that assistive technology can enter; with only a
  // `face`, the screen's own picture stays hidden. Without either, the model is one image
  const live = present(children);
  const open = live || present(face);
  return (
    <div ref={stage} className={s.stage} style={{ ...PAINT_VARS, aspectRatio: aspect }} role={open ? 'group' : 'img'} aria-label={label}>
      <div className={s.model} data-rear={turned ? '' : undefined} data-layout={g.layout} data-finish={g.finish} data-mount={g.mount} data-dock={dock ? '' : undefined} data-pedestal={pedestal ? '' : undefined} data-recess={g.mat?.recess ? '' : undefined} style={{ transform: g.transform, ...g.vars } as CSSProperties}>
        {g.mount === 'wall' && <div className={s.shadow} aria-hidden="true" />}
        {g.floorShadow && (
          <svg className={s.sides} viewBox={`0 0 100 ${g.stageH}`} preserveAspectRatio="none" aria-hidden="true">
            <defs>
              {/* the blur's region is the stage's, not the shadow's: a flat floor shadow's own box would clip it */}
              <filter id={blur} filterUnits="userSpaceOnUse" x="-50" y={-g.stageH / 2} width="200" height={g.stageH * 2}><feGaussianBlur stdDeviation={dock || pedestal ? 1.1 : g.mount === 'desk' ? 1.35 : 1.6} /></filter>
            </defs>
            <polygon points={g.floorShadow} fill="black" fillOpacity={dock || pedestal ? 0.32 : g.mount === 'desk' ? 0.38 : 0.5} filter={`url(#${blur})`} />
          </svg>
        )}
        {(dock || pedestal) && (
          <svg className={s.sides} viewBox={`0 0 100 ${g.stageH}`} preserveAspectRatio="none" aria-hidden="true" style={{ zIndex: turned ? 1 : undefined }}>
            <defs>
              {dock && (
                // the fabric: a fine diagonal twill, drawn as lines so it stays sharp at any size, over a faint heather
                <>
                  <pattern id={weave} width="0.5" height="0.5" patternUnits="userSpaceOnUse" patternTransform="rotate(-32)">
                    <rect width="0.5" height="0.2" fill="black" fillOpacity={0.055} />
                    <rect y="0.25" width="0.5" height="0.1" fill="white" fillOpacity={0.1} />
                  </pattern>
                  <filter id={heather} x="0" y="0" width="100%" height="100%">
                    <feTurbulence type="fractalNoise" baseFrequency="2.4 3.4" numOctaves={2} seed={7} />
                    <feColorMatrix type="matrix" values="0 0 0 0 0  0 0 0 0 0  0 0 0 0 0  -0.5 0 0 0 0.25" />
                    <feComposite in2="SourceGraphic" operator="in" />
                    <feMerge><feMergeNode in="SourceGraphic" /><feMergeNode /></feMerge>
                  </filter>
                </>
              )}
              {pedestal && (
                // the column's own shade: the body hangs over it, so it is darkest at the top
                <linearGradient id={shade} gradientUnits="userSpaceOnUse" x1="0" y1={pedestal.y0} x2="0" y2={pedestal.y1}>
                  <stop offset="0" stopColor="black" stopOpacity={0.2} />
                  <stop offset="0.75" stopColor="black" stopOpacity={0.03} />
                  <stop offset="1" stopColor="black" stopOpacity={0.1} />
                </linearGradient>
              )}
              {pedestal?.fabric && (
                <pattern id={cloth} width={CLOTH.size} height={CLOTH.size} patternUnits="userSpaceOnUse">
                  {CLOTH.threads.map((t, i) => <path key={i} d={t.d} fill={t.fill} fillOpacity={t.opacity} />)}
                </pattern>
              )}
            </defs>
            {pedestal && (
              <>
                <g>{pedestal.foot.map((f, i) => <polygon key={`pf${i}`} points={f.points} style={{ fill: f.fill, stroke: f.fill }} strokeWidth="0.12" strokeLinejoin="round" />)}</g>
                <g>{pedestal.faces.map((f, i) => <polygon key={`pd${i}`} points={f.points} style={{ fill: f.fill, stroke: f.fill }} strokeWidth="0.12" strokeLinejoin="round" />)}</g>
                {pedestal.fabric && <g fill={`url(#${cloth})`}>{pedestal.faces.map((f, i) => <polygon key={`pw${i}`} points={f.points} />)}</g>}
                {pedestal.seam && <line {...pedestal.seam} stroke="black" strokeOpacity={0.13} strokeWidth="0.16" />}
                <g fill={`url(#${shade})`}>{pedestal.faces.map((f, i) => <polygon key={`ps${i}`} points={f.points} />)}</g>
              </>
            )}
            {dock && <g filter={`url(#${heather})`}>{dock.faces.map((f, i) => <polygon key={`d${i}`} points={f.points} style={{ fill: f.fill, stroke: f.fill }} strokeWidth="0.12" strokeLinejoin="round" />)}</g>}
            {dock && <g fill={`url(#${weave})`}>{dock.faces.map((f, i) => <polygon key={`w${i}`} points={f.points} />)}</g>}
            {dock?.plate && <polygon points={dock.plate.points} style={{ fill: dock.plate.fill }} />}
            {dock?.pins?.map((p, i) => <circle key={`n${i}`} cx={p.cx} cy={p.cy} r={p.r} fill={PAINT.pin} />)}
          </svg>
        )}
        {/* the body, which lifts off a dock on hover (--undock) */}
        <div className={s.slab} data-body="">
          <svg className={s.sides} viewBox={`0 0 100 ${g.stageH}`} preserveAspectRatio="none" aria-hidden="true">
            {!turned && stand}
            {g.faces.map((f, i) => <polygon key={i} points={f.points} style={{ fill: f.fill, stroke: f.fill }} strokeWidth="0.12" strokeLinejoin="round" />)}
          </svg>
          {/* a picture, unless the caller's screen content is live and can be used */}
          <div className={s.device} aria-hidden={open ? undefined : 'true'}>
            <div className={s.front}>
              {g.mat && <div className={s.rim} data-grain={g.mat.grain} />}
              <div className={s.screen} aria-hidden={open && !live ? 'true' : undefined}>{live ? children : (screen ? <img className={s.render} src={screen} alt="" decoding="async" loading={priority ? 'eager' : 'lazy'} fetchPriority={priority ? 'high' : undefined} /> : <Dashboard layout={g.layout} />)}</div>
              <div className={s.glare} />
              {g.lenses.map((ln, i) => (
                <span key={`l${i}`} className={s.lens} style={{ left: ln.left, top: ln.top, width: ln.width ?? ln.size, height: ln.size, backgroundColor: ln.color, ...(ln.ring ? { borderColor: ln.ring } : {}) }} aria-hidden="true" />
              ))}
              {g.buttons.map((b, i) => (
                <div key={`b${i}`} className={s.button} data-ring={b.ring ? '' : undefined} style={{ left: b.left, top: b.top, width: b.width, height: b.height, borderRadius: b.radius, backgroundColor: b.color, ...(b.ring ? { borderColor: b.ring } : {}) }} aria-hidden="true">
                  {b.dots.map((d, j) => <span key={`d${j}`} className={s.buttonDot} style={{ left: d.left, top: d.top }} />)}
                </div>
              ))}
              {face}
            </div>
          </div>
          {turned && <div className={s.back} style={g.rear.paint as CSSProperties} aria-hidden="true" />}
          {turned && stand.length > 0 && (
            <svg className={s.podLayer} viewBox={`0 0 100 ${g.stageH}`} preserveAspectRatio="none" aria-hidden="true">{stand}</svg>
          )}
          {g.pods.length > 0 && (
            <svg className={s.podLayer} viewBox={`0 0 100 ${g.stageH}`} preserveAspectRatio="none" aria-hidden="true">
              {g.pods.map((f, i) => <polygon key={`pod${i}`} points={f.points} style={{ fill: f.fill, stroke: f.fill }} strokeWidth="0.12" strokeLinejoin="round" />)}
            </svg>
          )}
        </div>
        {present(rear) && (
          <div className={s.rear} aria-hidden="true" style={g.rear.surface as CSSProperties}>
            <div className={s.surface}>{rear}</div>
          </div>
        )}
      </div>
    </div>
  );
}

/* An example dashboard, in the Glass Tile anatomy. Illustrative values only. */
function Dashboard({ layout }: { layout: Layout }) {
  const tiles = [
    { name: 'Living room', value: '3 lights on', lit: true },
    { name: 'Hallway', value: '21.5°' },
    { name: 'Front door', value: 'Locked' },
    { name: 'Kitchen', value: 'Playing' },
  ];
  const shown = layout === 'square' ? tiles.slice(0, 2) : tiles;
  return (
    <div className={s.dash}>
      <div className={s.clock}>
        <span className={s.time}>21:42</span>
        <span className={s.date}>Wednesday 11 November</span>
        {layout !== 'square' && <span className={s.weather}>12° · Cloudy</span>}
      </div>
      <div className={s.tiles}>
        {shown.map((t) => (
          <div key={t.name} className={`${s.tile} ${t.lit ? s.tileLit : ''}`}>
            <span className={s.tileName}>{t.name}</span>
            <span className={s.tileValue}>{t.value}</span>
          </div>
        ))}
      </div>
    </div>
  );
}
