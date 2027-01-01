// Kiln's instruction player. One timeline controls the case,
// touchscreen, rear USB close-up and browser chooser. The board drawing shows a device
// face down at the brand's 30° angle and animates the steps into recovery mode from data alone, so
// every frame gets this without its own art. Moves: screws (in the back or a side face, and a stand
// that comes off with its screws), cover, uart, hold, plug, power (a switch in a side face); between them it
// adds its own transitions (light over the board, a spotlight on the button, then on the port).
// Buttons, the plug and the switch are drawn to the device's scale. On a big device that makes them
// small, so the camera goes in close for them, and pulls back between two close-ups far apart.
import type { Mm, RecoveryData, Rect, Screw, Shown } from '@glassworks/kiln-core';
import { MATERIAL as M } from './materials';
import { rearFace, rubberLip } from './rearFace';

export type { RecoveryData, Screw } from '@glassworks/kiln-core';

import { PLAYER_WORDS, type PlayerWords } from './labels';

export { LABELS, PLAYER_WORDS, type PlayerWords } from './labels';

const C = Math.cos(Math.PI / 6);
const SN = 0.5;
const S = 0.78;
const VB = { w: 640, h: 400 };
/** Pixels per mm at and above which parts draw at full size; a panel-sized frame draws at about 2.4, about real size. */
const FULL = 2.3;

const clamp = (v: number) => Math.max(0, Math.min(1, v));
const seg = (t: number, a: number, b: number) => (b <= a ? (t >= b ? 1 : 0) : clamp((t - a) / (b - a)));
const ease = (x: number) => x * x * (3 - 2 * x);
const outBack = (x: number) => 1 + 2.5 * Math.pow(x - 1, 3) + 1.5 * Math.pow(x - 1, 2);
const lerp = (a: number, b: number, k: number) => a + (b - a) * k;

/**
 * The camera between two views (middle `c`, width `w`) at `e` (0 to 1): van Wijk and Nuij's smooth
 * zoom-and-pan path, which zooms out just enough to keep a long move readable.
 */
function zoomPath(a: { c: Mm; w: number }, b: { c: Mm; w: number }, e: number): { c: Mm; w: number } {
  const rho = Math.SQRT2;
  const dx = b.c[0] - a.c[0], dy = b.c[1] - a.c[1];
  const d2 = dx * dx + dy * dy, d = Math.sqrt(d2);
  if (d < 1e-6) {
    const S = Math.log(b.w / a.w) / rho;
    return { c: [a.c[0] + dx * e, a.c[1] + dy * e], w: a.w * Math.exp(rho * e * S) };
  }
  const b0 = (b.w * b.w - a.w * a.w + rho ** 4 * d2) / (2 * a.w * rho * rho * d);
  const b1 = (b.w * b.w - a.w * a.w - rho ** 4 * d2) / (2 * b.w * rho * rho * d);
  const r0 = Math.log(Math.sqrt(b0 * b0 + 1) - b0), r1 = Math.log(Math.sqrt(b1 * b1 + 1) - b1);
  const S = (r1 - r0) / rho, sv = e * S;
  const coshr0 = Math.cosh(r0);
  const u = (a.w / (rho * rho)) * (coshr0 * Math.tanh(rho * sv + r0) - Math.sinh(r0));
  return { c: [a.c[0] + (dx * u) / d, a.c[1] + (dy * u) / d], w: (a.w * coshr0) / Math.cosh(rho * sv + r0) };
}

/** The drawing's scale, `k` px per mm, and `g`, how much smaller than full size parts are drawn. */
function fit(f: RecoveryData) {
  const st = f.stand;
  const out = st ? Math.max(st.depth ?? 0, st.tube?.reach ?? 0) : 0;
  const w = f.body.w + (st?.edge === 'right' ? out : 0), h = f.body.h + (st?.edge === 'bottom' ? out : 0);
  const k = Math.min(520 / w, 300 / h);
  return { k, g: Math.min(1, (k * S) / FULL) };
}

/** Whether a screw is one of the stand's: in the face the stand is fixed to. */
const onStand = (f: RecoveryData, [x, y, z]: Screw) => !!f.stand && z !== undefined && (f.stand.edge === 'right' ? x >= f.body.w : y >= f.body.h);

interface Span { start: number; end: number }
interface Timeline {
  beats: [start: number, end: number][];
  turn?: Span; returnTurn?: Span;
  screws?: { starts: number[]; dur: number };
  stand?: Span;
  cover?: Span; reveal?: Span; focus?: Span; hold?: Span; toPort?: Span; plug?: Span; click?: Span;
  toUart?: Span; uart?: Span;
  toCord?: Span; cordIn?: Span; cordClick?: Span;
  toSwitch?: Span; flip?: Span; back?: Span;
  ready?: { start: number };
  out: number;
  T: number;
}

/** The timeline, built from the frame's steps. Each move gets a window; transitions are folded in. */
export function timeline(f: RecoveryData): Timeline {
  const tl: Timeline = { beats: [], out: 0, T: 0 };
  const far = fit(f).g < 1;
  // On a big device the camera travels further, so its moves take longer.
  const pan = () => (far ? 1.5 : 0.8);
  // The move that switches the device on: the later of plug, power, and cord.
  // Inserting a data cable into a rear socket doesn't turn on an already running device.
  const rear = f.port?.edge === 'back';
  const powers = f.steps.filter(st => (st === 'plug' && !rear) || st === 'power' || st === 'cord').pop();
  // A short wait plays faster, as a quick button always has; a longer hold plays in real time, so the
  // animation never says "let go" before the device is ready (a 5 s hold).
  const seconds = f.ready?.seconds ?? 2;
  const wait = seconds <= 2 ? seconds * 0.4 + 0.2 : seconds;
  const firstStep = f.steps.at(0);
  const lastStep = f.steps.at(-1);
  let t = firstStep && (rear || isDetail(firstStep)) ? 0 : 0.3;
  for (const step of f.steps) {
    const start = t;
    if (rear && !tl.turn && (step === 'cover' || step === 'plug')) {
      tl.turn = { start: t, end: t + 1 };
    }
    if (step === 'screws') {
      const screws = f.cover?.screws ?? [];
      const last = screws.map((s) => onStand(f, s)).lastIndexOf(true);
      let shift = 0;
      if (f.stand) {
        const from = last >= 0 ? t + last * 0.32 + 0.6 : t;
        tl.stand = { start: from, end: from + 0.8 };
        shift = tl.stand.end - (t + (last + 1) * 0.32);
      }
      tl.screws = { starts: screws.map((_, i) => t + i * 0.32 + (i > last ? shift : 0)), dur: 0.6 };
      t += screws.length * 0.32 + 0.6 + shift;
    } else if (step === 'cover') {
      // A recessed insert needs time to bring a tool to its lip before lifting.
      const pry = rear ? 1.6 : 0;
      tl.cover = { start: t + pry, end: t + pry + (rear ? 1.9 : 1.6) };
      tl.reveal = { start: t + (rear ? 2.5 : 1.4), end: t + (rear ? 3 : 2.2) };
      t += rear ? 4.8 : 1.8;
    } else if (step === 'uart') {
      tl.toUart = { start: t, end: t + pan() };
      t = tl.toUart.end;
      tl.uart = { start: t, end: t + 2.1 };
      t = tl.uart.end + 2;
    } else if (step === 'hold') {
      const d = pan();
      tl.focus = { start: t, end: t + d };
      tl.hold = { start: t + d - 0.2, end: 0 };
      t += d + (f.button?.bridge ? 4.2 : 1.8);
    } else if (step === 'cord') {
      const d = pan();
      tl.toCord = { start: t, end: t + d };
      tl.cordIn = { start: t + d, end: t + d + 0.7 };
      tl.cordClick = { start: t + d + 0.65, end: t + d + 1.2 };
      t += d + 1.2;
    } else if (step === 'plug') {
      const d = rear ? 2.2 : pan();
      tl.toPort = { start: tl.turn ? Math.max(t, tl.turn.end) : t, end: t + d };
      tl.plug = { start: t + d, end: t + d + (rear ? 0.9 : 0.7) };
      tl.click = { start: t + d + (rear ? 0.85 : 0.65), end: t + d + (rear ? 1.4 : 1.2) };
      t += d + (rear ? 2.2 : 0.7);
      if (rear) tl.returnTurn = { start: t - 0.9, end: t };
    } else if (step === 'corner' || step === 'menu') {
      t += 6;
    } else if (step === 'pick') {
      t += 5;
    } else if (step === 'trust' || step === 'allow') {
      t += 3;
    } else if (step === 'power') {
      const d = pan();
      tl.toSwitch = { start: t, end: t + d };
      tl.flip = { start: t + d, end: t + d + 0.5 };
      t += d + 0.5;
      // Back to the button that's still held, while the device starts.
      if (far && f.button) tl.back = { start: t + 0.3, end: t + 0.3 + d };
    }
    if (step === powers) {
      tl.ready = { start: t + wait };
      t += wait + 1.3;
    }
    tl.beats.push([start, t]);
  }
  if (tl.hold) tl.hold.end = tl.ready ? tl.ready.start : t;
  tl.out = t;
  tl.T = lastStep && (rear || isDetail(lastStep)) ? t : t + 0.6;
  return tl;
}

export interface Player {
  draw(t: number): void;
  play(): void;
  seek(index: number): void;
  stop(): void;
  setVisible(visible: boolean): void;
  duration: number;
  beat(t: number): number;
}

export type RecoveryPose = 'play' | 'waiting' | 'found' | 'stopped';
export interface MountOptions {
  /** Transparent Uplight ground, bottom-aligned to sit directly above the lit line, full-device framing. */
  uplight?: boolean;
  /** Static pose matching Connect's non-playing states (Waiting, Found, Nothing found). */
  pose?: RecoveryPose;
  /** Follow the model from its screen (0) to the rear hardware (1). */
  onTurn?: (amount: number) => void;
}

/** Where the camera looks: `f` (pre-zoom) shows at `a` on screen, zoomed `z`; a spotlight of radius `r`, dimming `dim`. */
interface Cam { f: Mm; a: Mm; z: number; r: number; dim: number }

/** One molded connector, cable and strain relief, in plug-local coordinates. */
function plugDrawing() {
  const gradient = `<linearGradient id="kr-plugG" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="${M.plugA}"/><stop offset=".5" stop-color="${M.plugB}"/><stop offset="1" stop-color="${M.plugC}"/></linearGradient>`;
  const body = `<path d="M42 0 C 87 0, 112 26, 182 40" stroke="${M.cable}" stroke-width="9" fill="none" stroke-linecap="round"/>
         <path d="M30 -4.5 L42 -3.6 L42 3.6 L30 4.5 Z" fill="${M.boot}"/>
         <rect x="-10" y="-3.2" width="11" height="6.4" rx="1.6" fill="${M.pins}"/>
         <rect x="0" y="-6.5" width="31" height="13" rx="3.5" fill="url(#kr-plugG)" style="stroke:var(--s-fg)" stroke-opacity=".25" stroke-width=".6"/>`;
  return { gradient, body };
}

/** The socket pulses while the tip approaches, then goes quiet as it seats. */
function socketGlow(t: number, approach: Span, insertion: Span) {
  return t > approach.start + 0.1 && t < insertion.start + 0.55
    ? 0.35 + 0.6 * (Math.sin((t - approach.start) * 7) + 1) / 2
    : 0;
}

const connector = plugDrawing();
// A plug on its cable, pointing in along +x of its own frame; `id` names its parts (the USB's has none).
const plugArt = (id: string, [x, y]: Mm, angle: number, scale: number, flip = false) => `<g transform="translate(${x} ${y}) rotate(${angle})${scale !== 1 || flip ? ` scale(${scale}${flip ? ` ${-scale}` : ''})` : ''}"><clipPath id="kr-out${id}"><rect x="0" y="-60" width="400" height="120"/></clipPath>
       <path id="kr-guide${id}" d="M8 0H8" style="stroke:var(--ember-a)" stroke-opacity=".55" stroke-width="1" stroke-dasharray="4 4" fill="none"/>
       <g clip-path="url(#kr-out${id})"><g id="kr-plug${id}">
         ${connector.body}
       </g></g></g>`;

const portRings = ([x, y]: Mm, g: number) => `<ellipse id="kr-portGlow" cx="${x}" cy="${y}" rx="${16 * g}" ry="${9 * g}" fill="none" style="stroke:var(--ember-b)" stroke-width="${1.6 * g}"/>
  <ellipse id="kr-click" cx="${x}" cy="${y}" rx="${9 * g}" ry="${5 * g}" fill="none" style="stroke:var(--ember-a)" stroke-width="${1.5 * g}"/>`;

const SVG_NS = 'http://www.w3.org/2000/svg';
const drawingParts = new Set([
  'g', 'defs', 'path', 'rect', 'circle', 'ellipse', 'polygon', 'text',
  'clipPath', 'mask', 'pattern', 'linearGradient', 'radialGradient', 'stop',
]);

/** Read the player's two SVG templates as passive drawing primitives. Labels are assigned as text
 * after mounting. The cable's one local <use> reference belongs to the React stage, outside this art. */
export function drawingNodes(source: string) {
  const root = new DOMParser().parseFromString(source, 'image/svg+xml').documentElement;
  if (root.namespaceURI !== SVG_NS || root.localName !== 'svg') throw new Error('Invalid guide drawing');
  for (const part of root.querySelectorAll('*')) {
    if (part.namespaceURI !== SVG_NS || !drawingParts.has(part.localName)
      || part.getAttributeNames().some(name => /^on|:|^href$/i.test(name))) {
      throw new Error('Unsupported guide drawing element');
    }
  }
  return Array.from(root.childNodes);
}

/** Bind the shared connector motion to the drawing that owns the socket. */
function bindDrawing(svg: SVGSVGElement, drawing: string, tl: Timeline, prefix = 'kr-') {
  const markup = drawing.replaceAll('id="kr-', 'id="' + prefix).replaceAll('url(#kr-', 'url(#' + prefix);
  svg.replaceChildren(...drawingNodes(markup));
  const $ = (id: string) => svg.querySelector('#' + prefix + id);
  const set = (id: string, a: string, v: string | number) => { $(id)?.setAttribute(a, String(v)); };
  // A plug: its guide line while the camera gets there, the glow on its socket, sliding in, the click.
  const plugIn = (t: number, id: string, glow: string, click: string, [cx, cy]: Mm, tp: Span, pl: Span, cl: Span) => {
    const gd = ease(seg(t, tp.start + 0.1, tp.end));
    set('guide' + id, 'd', `M8 0H${(8 + 122 * gd).toFixed(1)}`);
    set('guide' + id, 'opacity', t > tp.start && t < pl.start + 0.5 ? 1 - seg(t, pl.start + 0.2, pl.start + 0.5) : 0);
    const strength = socketGlow(t, tp, pl);
    set(glow, 'opacity', strength ? strength.toFixed(3) : 0);
    const pp = seg(t, pl.start, pl.end);
    const d = t < pl.start - 0.3 ? 170 : t < pl.start ? lerp(170, 120, ease(seg(t, pl.start - 0.3, pl.start))) : 120 * (1 - outBack(pp));
    set('plug' + id, 'transform', `translate(${d.toFixed(2)} 0)`);
    const out = ease(seg(t, tl.out - 0.8, tl.out));
    set('plug' + id, 'opacity', (t > pl.start - 0.3 && t < tl.T ? ease(seg(t, pl.start - 0.3, pl.start + 0.3)) * (1 - out) : 0).toFixed(3));
    const kc = seg(t, cl.start, cl.end);
    const scl = 1 + 2.4 * kc;
    set(click, 'transform', `translate(${cx} ${cy}) scale(${scl}) translate(${-cx} ${-cy})`);
    set(click, 'opacity', t > cl.start && t < cl.end ? (1 - kc).toFixed(3) : 0);
  };
  return { $, set, plugIn };
}

/** Hardware on the model's rear surface. The model itself stays in the scene throughout. */
function rearDrawing(svg: SVGSVGElement, at: Parameters<typeof rearFace>[0], tl: Timeline) {
  const { w, h, x, y, art } = rearFace(at, !!tl.cover);
  const port: Mm = [x, y];
  svg.setAttribute('viewBox', `0 0 ${w} ${h}`);
  svg.setAttribute('preserveAspectRatio', 'none');
  const drawing = `<svg xmlns="${SVG_NS}"><defs>${connector.gradient}
    <g id="kr-axis">${plugArt('', [0, 0], 0, 1, at === 'pedestal')}</g>
  </defs>${art}${portRings(port, 1)}</svg>`;
  // Reading guides can mount several chapters at once. Keep paint and clips local.
  const owner = svg.parentElement?.closest('[id]')?.id.replace(/[^a-zA-Z0-9_-]/g, '');
  const { $, set, plugIn } = bindDrawing(svg, drawing, tl, owner ? 'kr-' + owner + '-' : undefined);
  const lead = svg.parentElement?.querySelector<SVGSVGElement>('svg[data-lead]');
  const axis = $('axis');
  if (lead && axis) {
    lead.style.left = `${x / w * 100}%`;
    lead.style.top = `${y / h * 100}%`;
    lead.querySelector('use')?.setAttribute('href', '#' + axis.id);
  }
  return (t: number) => {
    if (tl.cover && tl.reveal) {
      const { cover, reveal } = tl;
      const contact = cover.start - 0.32;
      const approach = ease(seg(t, cover.start - 0.87, contact));
      const slide = ease(seg(t, contact, cover.start));
      const lever = ease(seg(t, cover.start, reveal.start - 0.25));
      const release = ease(seg(t, reveal.start, reveal.end));
      const withdraw = ease(seg(t, reveal.start + 0.1, cover.end - 0.18));
      const pull = ease(seg(t, (reveal.start + reveal.end) / 2, cover.end));

      // The tip slides behind the straight lower lip, then rises with it.
      // The ends stay seated until they spring free and catch up with the center.
      const lift = 24;
      const reach = 1 - approach + withdraw;
      const x = 5 * (1 - slide) - 0.7 * lift * lever + 30 * reach;
      const y = 38 - 9 * slide - lift * lever + 155 * reach;
      set('driver', 'transform', `translate(${x} ${y}) rotate(${78 + 13 * (lever - withdraw)}) scale(1.2)`);
      set('driver', 'opacity', Math.min(1, approach * 3) * (1 - withdraw));
      set('edge', 'opacity', 1 - slide);
      const flex = lever - release;
      set('lip', 'd', rubberLip(lift * flex));
      set('lipSide', 'd', rubberLip((lift - 5) * flex));
      set('insert', 'transform', `translate(${-0.7 * lift * release - 120 * pull} ${-lift * release - 168 * pull})`);
      set('insert', 'opacity', 1 - pull);
    }
    if (tl.toPort && tl.plug && tl.click) plugIn(t, '', 'portGlow', 'click', port, tl.toPort, tl.plug, tl.click);
  };
}

/** The isometric case and exposed board. Static poses share the same parts and dimensions. */
function caseDrawing(
  svg: SVGSVGElement,
  f: RecoveryData,
  tl: Timeline,
  words: PlayerWords,
  options?: MountOptions,
) {
  if (f.port?.edge === 'back') return rearDrawing(svg, f.port.at, tl);
  const uplight = Boolean(options?.uplight);
  const pose: RecoveryPose = options?.pose ?? 'play';
  const W = f.body.w, H = f.body.h;
  const st = f.stand;
  const baseFit = fit(f);
  const s = S;
  let k = baseFit.k;
  let g = baseFit.g;
  if (uplight) {
    const outMm = st ? Math.max(st.depth ?? 0, st.tube?.reach ?? 0) : 0;
    const wTot = W + (st?.edge === 'right' ? outMm : 0);
    const hTot = H + (st?.edge === 'bottom' ? outMm : 0);
    const rawW = C * s * (wTot + hTot);
    const rawH = SN * s * (wTot + hTot) + f.body.thickness * s * 0.4;
    // Leave generous vertical clearance above for cover lift / callouts and margin for bottom plugs.
    const bottomReserve = f.port?.edge === 'bottom' ? 36 : 0;
    k = Math.min(520 / rawW, (282 - bottomReserve) / rawH);
    g = Math.min(1, (k * s) / FULL);
  }
  const u = (mm: number) => mm * k;
  const Wu = u(W), Hu = u(H);
  const Du = st ? u(st.depth ?? 0) : 0;
  const Ou = st ? u(Math.max(st.depth ?? 0, st.tube?.reach ?? 0)) : 0;
  const Wx = Wu + (st?.edge === 'right' ? Ou : 0), Hx = Hu + (st?.edge === 'bottom' ? Ou : 0);
  const depth = f.body.thickness * k * s * 0.4;
  const proj0 = (x: number, y: number) => [C * s * (x - y), SN * s * (x + y)] as const;
  const cs = [proj0(0, 0), proj0(Wx, 0), proj0(Wx, Hx), proj0(0, Hx)];
  const xs = cs.map((c) => c[0]), ys = cs.map((c) => c[1]);
  const OX = VB.w / 2 - (Math.min(...xs) + Math.max(...xs)) / 2;
  const OY = uplight
    ? VB.h - (f.port?.edge === 'bottom' ? 28 : 16) - (Math.max(...ys) + depth)
    : VB.h / 2 + 14 - (Math.min(...ys) + Math.max(...ys) + depth) / 2;
  const P = (x: number, y: number): Mm => [OX + C * s * (x - y), OY + SN * s * (x + y)];
  const MX = `matrix(${C * s} ${SN * s} ${-C * s} ${SN * s} ${OX} ${OY})`;
  const R = u(f.body.radius ?? 3);
  // A side face's own axes on screen, per mm: along the face, and down from the back.
  const face = (edge: Shown) => (edge === 'right' ? [-C * s * k, SN * s * k] : [C * s * k, SN * s * k]) as Mm;
  const down = 0.4 * s * k;

  const BTN = f.button ? (f.button.at.map(u) as Mm) : null;
  const bridge = f.button?.bridge;
  const pads = bridge && BTN ? [BTN, bridge.to.map(u) as Mm] as const : null;
  // Each screw's place on screen, and which way it comes out: up from the back, or out of its side face
  // (a stand's screws from the stand's outer face).
  const SCREWS = (f.cover?.screws ?? []).map((sc) => {
    const [x, y, z] = sc;
    const out = onStand(f, sc) ? Du : 0;
    const [X, Y] = P(u(x) + (st?.edge === 'right' ? out : 0), u(y) + (st?.edge === 'bottom' ? out : 0));
    if (z === undefined) return { back: [u(x), u(y)] as Mm, at: [X, Y] as Mm, out: [0, -16] as Mm, stand: false };
    const [nx, ny] = x >= W ? [1, 0] : [0, 1];
    return { at: [X, Y + u(z) * s * 0.4] as Mm, out: [16 * C * (nx - ny), 16 * SN * (nx + ny)] as Mm, stand: onStand(f, sc) };
  });

  let PORT: { top: Mm; at: Mm; angle: number; visible: boolean } | null = null;
  if (f.port) {
    const a = u(f.port.at);
    const inset = u(f.port.inset ?? 0);
    const edge = { top: [a, inset, -30, false], bottom: [a, Hu - inset, 150, true], left: [inset, a, -150, false], right: [Wu - inset, a, 30, true] }[f.port.edge] as [number, number, number, boolean];
    const [x, y, angle, visible] = edge;
    const [px, py] = P(x, y);
    PORT = { top: [px, py], at: [px, inset ? py : py + depth / 2], angle, visible: visible || inset > 0 };
  }
  const SW = f.power ? (() => {
    const [px, py] = f.power.edge === 'right' ? P(Wu, u(f.power.at)) : P(u(f.power.at), Hu);
    return [px, py + depth / 2] as Mm;
  })() : null;

  const rect = (r: Rect, extra: string) => `<rect x="${u(r.at[0])}" y="${u(r.at[1])}" width="${u(r.size[0])}" height="${u(r.size[1])}" rx="${u(1)}" ${extra}/>`;
  const cap = ([x, y]: Mm, id = '') => `<rect x="${x - 6 * g}" y="${y - 6 * g}" width="${12 * g}" height="${12 * g}" rx="${2 * g}" fill="${M.buttonCap}"/><circle ${id} cx="${x}" cy="${y}" r="${3.6 * g}" style="fill:${M.button}"/>`;
  const pad = ([x, y]: Mm) => `<circle cx="${x}" cy="${y}" r="${3.6 * g}" fill="${M.buttonCap}"/>`;
  const board = (f.board ?? []).map((b) => {
    if (b.kind === 'pad') return pad(b.at.map(u) as Mm);
    if (b.kind === 'button') return cap(b.at.map(u) as Mm);
    if (b.kind === 'window' && 'r' in b) return `<circle cx="${u(b.at[0])}" cy="${u(b.at[1])}" r="${u(b.r)}" fill="${M.dark}" style="stroke:var(--s-fg)" stroke-opacity=".14"/>`;
    const r = b as Rect;
    if (r.kind === 'socket') return rect(r, `fill="${M.pins}" fill-opacity=".65" style="stroke:var(--s-fg)" stroke-opacity=".6"`);
    if (r.kind === 'pcb') return rect(r, `fill="${M.pcb}"`);
    if (r.kind === 'shield') return rect(r, `style="fill:var(--s-fg);stroke:var(--s-fg)" fill-opacity=".1" stroke-opacity=".15"`);
    if (r.kind === 'speaker') return rect(r, `fill="${M.dark}" style="stroke:var(--s-fg)" stroke-opacity=".1"`);
    return rect(r, `style="fill:var(--s-fg)" fill-opacity=".08"`);
  }).join('');
  const edge = 'style="stroke:var(--s-fg)" stroke-opacity=".1"';
  const coverArt = (f.cover?.features ?? []).map((c) => {
    if (c.kind === 'ribs') return rect(c, 'fill="url(#kr-rib)"');
    if (c.kind === 'plate') return rect(c, `fill="${M.plate}" ${edge}`);
    if (c.kind === 'hole') return `<ellipse cx="${u(c.at[0])}" cy="${u(c.at[1])}" rx="${u(c.size[0]) / 2}" ry="${u(c.size[1]) / 2}" fill="${M.hole}" ${edge}/>`;
    if (c.kind === 'clip') return rect(c, `fill="${M.clip}"`);
    if (c.kind === 'grille') return rect(c, `fill="url(#kr-grille)" ${edge}`);
    return ''; // a recess is the body's: drawn under the cover, through a hole in it
  }).join('');
  const recesses = (f.cover?.features ?? []).filter((c) => c.kind === 'recess');
  const recessArt = recesses.map((c) => rect(c, `fill="${M.dark}" style="stroke:var(--s-fg)" stroke-opacity=".2"`)).join('');
  const coverHoles = recesses.length
    ? `<mask id="kr-holes" maskUnits="userSpaceOnUse" x="${-Wu}" y="${-Hu}" width="${3 * Wu}" height="${3 * Hu}"><rect x="${-Wu}" y="${-Hu}" width="${3 * Wu}" height="${3 * Hu}" fill="white"/>${recesses.map((c) => rect(c, 'fill="black"')).join('')}</mask>`
    : '';

  // The header lies in the board plane. The jumpers approach vertically, then stay seated.
  const uart = f.uart;
  const header = uart && P(u(uart.at[0]), u(uart.at[1]));
  const pitch = 2.54;
  const uartPad = (i: number, square = false) => `<g transform="translate(${i * pitch * C} ${i * pitch * SN})">
    ${square
      ? `<polygon points="0,-.82 1.42,0 0,.82 -1.42,0" fill="${M.brass}"/>`
      : `<ellipse rx=".95" ry=".55" fill="${M.brass}"/>`}<ellipse rx=".48" ry=".27" fill="${M.dark}"/></g>`;
  const supply = uart?.supply === 'before' ? -2 : 2;
  const squareIndex = uart?.square === 'supply'
    ? (uart.supply ? supply : null)
    : uart?.square
      ? uart.pins.indexOf(uart.square) - 1
      : null;
  const headerIndices = uart ? [-1, 0, 1, ...(uart.supply ? [supply] : [])] : [];
  const headerOutline = (() => {
    if (!headerIndices.length) return '';
    const x0 = Math.min(...headerIndices) * pitch - 1.35;
    const x1 = Math.max(...headerIndices) * pitch + 1.35;
    const y0 = -1.35, y1 = 1.35;
    const iso = (x: number, y: number) => `${((x - y) * C).toFixed(2)},${((x + y) * SN).toFixed(2)}`;
    return `<polygon points="${iso(x0, y0)} ${iso(x1, y0)} ${iso(x1, y1)} ${iso(x0, y1)}" fill="none" stroke="${M.sweep}" stroke-opacity=".28" stroke-width=".18"/>`;
  })();
  const row = uart?.adjacent;
  const uartArt = uart && header ? `<g transform="translate(${header.join(' ')}) scale(${k * s})">
    ${row ? `<g transform="translate(${-row.offset * C} ${row.offset * SN})" opacity=".8">
      ${headerOutline}
      ${headerIndices.map((idx) => uartPad(idx, idx === squareIndex)).join('')}
      <text id="kr-adjacent" x="-7.1" y="-2.5" text-anchor="end" font-size=".95" fill="${M.sweep}"/>
    </g>` : ''}
    ${headerOutline}
    ${uart.supply ? `${uartPad(supply, supply === squareIndex)}<text x="${supply * pitch * C}" y="${supply * pitch * SN - 1.35}" font-size=".95" text-anchor="middle" fill="${M.sweep}">VCC</text>` : ''}
    ${uart.pins.map((pin, i) => {
      const idx = i - 1;
      const x = idx * pitch * C, y = idx * pitch * SN;
      const colour = M.lead[pin];
      return `${uartPad(idx, idx === squareIndex)}<g transform="translate(${x} ${y})">
        <path d="M0 0V-2.6" stroke="${M.brass}" stroke-width=".45"/>
        <g id="kr-lead${i}" opacity="0">
          <path d="M0 -4 C0 -10 ${x * 3} -10 ${x * 4} -24" fill="none" stroke="${colour}" stroke-width=".78"/>
          <rect x="-.77" y="-4.4" width="1.54" height="4.4" rx=".2" fill="${M.caseSide}" stroke="${M.slot}" stroke-width=".08"/>
          <rect x="-.76" y="-3.9" width="1.52" height=".45" fill="${colour}"/>
        </g>
        <text x="0" y="2.05" text-anchor="middle" font-size=".88" font-weight="600" fill="${colour}"/>
      </g>`;
    }).join('')}
  </g>` : '';
  const uartNote = uart ? `<g id="kr-uartNote" opacity="0" text-anchor="middle" font-family="var(--f-sans)">
    <rect x="100" y="300" width="440" height="82" rx="16" style="fill:var(--night);stroke:var(--ember-a)" stroke-opacity=".5"/>
    <text id="kr-uartTitle" x="320" y="325" font-size="18" font-weight="600" style="fill:var(--ember-b)"/>
    <text x="320" y="348" font-size="16" style="fill:var(--s-fg)"/>
    <text x="320" y="369" font-size="15" style="fill:var(--s-fg)"/>
  </g>` : '';

  const plug = PORT ? plugArt('', PORT.at, PORT.angle, g < 1 ? g : 1) : '';
  // The power cord: its socket on the body under the back, the cord lying toward its face. A mains plug
  // is about twice a USB plug. Its cable bends the other way to the USB's, clear of a switch beside it.
  const CORD = f.cord ? (P(u(f.cord.at[0]), u(f.cord.at[1]))) : null;
  const cordArt = CORD && f.cord
    ? `<g transform="${MX}"><rect x="${u(f.cord.at[0]) - u(6)}" y="${u(f.cord.at[1]) - u(10)}" width="${u(12)}" height="${u(20)}" rx="${u(2)}" fill="${M.clip}" style="stroke:var(--s-fg)" stroke-opacity=".3"/></g>
  ${plugArt('C', CORD, f.cord.toward === 'right' ? 30 : 150, 2 * g, true)}
  <ellipse id="kr-cordGlow" cx="${CORD[0]}" cy="${CORD[1]}" rx="${24 * g}" ry="${14 * g}" fill="none" style="stroke:var(--ember-b)" stroke-width="${1.6 * g}" opacity="0"/>
  <ellipse id="kr-cordClick" cx="${CORD[0]}" cy="${CORD[1]}" rx="${14 * g}" ry="${8 * g}" fill="none" style="stroke:var(--ember-a)" stroke-width="${1.5 * g}" opacity="0"/>`
    : '';
  const sideHalo = ([X, Y]: Mm) => `<circle class="kr-halo" cx="${X}" cy="${Y}" r="9" fill="none" style="stroke:var(--ember-b)" stroke-width="1.5"/>`;
  // The stand: a block on its face, as deep as the body, drawn like the body (top, and its side below).
  const standRect = st ? (st.edge === 'right' ? `x="${Wu}" y="0" width="${Du}" height="${Hu}"` : `x="0" y="${Hu}" width="${Wu}" height="${Du}"`) : '';
  // Its tube, as a line through points on screen: out along the face's normal, across along the face.
  const tube = st?.tube ? (() => {
    const { reach, inset, z, diameter, bend, closed } = st.tube!;
    const top = (st.depth ?? 0) + (closed ? diameter / 2 : 0);
    const across = st.edge === 'right' ? H : W;
    const at = (o: number, a: number): Mm => {
      const [x, y] = st.edge === 'right' ? P(Wu + u(o), u(a)) : P(u(a), Hu + u(o));
      return [x, y + u(z) * s * 0.4];
    };
    const arc = (co: number, ca: number, from: number, to: number) => Array.from({ length: 9 }, (_, i) => {
      const th = from + ((to - from) * i) / 8;
      return at(co + bend * Math.cos(th), ca + bend * Math.sin(th));
    });
    const pts = [
      at(top, inset), ...arc(reach - bend, inset + bend, -Math.PI / 2, 0),
      ...arc(reach - bend, across - inset - bend, 0, Math.PI / 2), at(top, across - inset),
    ];
    const d = 'M' + pts.map(([x, y]) => `${x.toFixed(2)} ${y.toFixed(2)}`).join('L') + (closed ? 'Z' : '');
    const wd = u(diameter) * s;
    return `<path d="${d}" fill="none" stroke="${M.tube}" stroke-width="${wd}" stroke-linejoin="round" stroke-linecap="round"/>
      <path d="${d}" fill="none" style="stroke:var(--s-fg)" stroke-opacity=".22" stroke-width="${wd * 0.3}" transform="translate(0 ${-wd * 0.25})" stroke-linejoin="round"/>`;
  })() : '';
  const bar = st?.depth
    ? `<g transform="translate(0 ${depth})"><g transform="${MX}"><rect ${standRect} rx="${R}" fill="${M.caseSide}" style="stroke:var(--s-fg)" stroke-opacity=".16"/></g></g>
       <g transform="${MX}"><rect ${standRect} rx="${R}" fill="${M.stand}" style="stroke:var(--s-fg)" stroke-opacity=".3"/></g>`
    : '';
  const stand = st
    ? `<g id="kr-stand">${bar}${tube}
       ${SCREWS.filter((x) => x.stand).map((x) => sideHalo(x.at)).join('')}</g>`
    : '';
  // A rocker switch in its face, drawn in mm on the face's own axes; its raised half moves when it flips.
  const switchArt = SW && f.power
    ? (() => {
      const [ax, ay] = face(f.power.edge);
      return `<g transform="matrix(${ax} ${ay} 0 ${down} ${SW[0]} ${SW[1]})">
        <rect x="-11" y="-8" width="22" height="16" rx="2" fill="${M.dark}" style="stroke:var(--s-fg)" stroke-opacity=".3" stroke-width=".8"/>
        <rect x="-9" y="-6" width="18" height="12" rx="1.5" fill="${M.button}"/>
        <rect id="kr-rocker" x="-9" y="-6" width="9" height="12" rx="1.5" fill="${M.buttonCap}"/></g>`;
    })()
    : '';

  const midpoint = (a: Mm, b: Mm): Mm => [(a[0] + b[0]) / 2, (a[1] + b[1]) / 2];
  const [bx, by] = pads ? P(...midpoint(...pads)) : BTN ? P(...BTN) : [VB.w / 2, VB.h / 2];
  // Keep the two contact rings tight so a pad between them never looks selected, and draw the bridge arc between them.
  const contacts = pads ? `${pads.map(pad).join('')}<g id="kr-bridge" opacity="0">
    <path d="M${pads[0][0]} ${pads[0][1]} L${pads[1][0]} ${pads[1][1]}" fill="none" style="stroke:var(--ember-b)" stroke-width="${2 * g}" stroke-linecap="round" stroke-dasharray="${bridge?.resistor ? `${3 * g} ${1.5 * g}` : 'none'}"/>
    ${pads.map(([x, y]) => `<circle cx="${x}" cy="${y}" r="${3.6 * g}" style="fill:var(--ember-a)"/>
      <circle cx="${x}" cy="${y}" r="${5.4 * g}" fill="none" style="stroke:var(--ember-a)" stroke-width="${g}"/>`).join('')}
  </g>` : '';
  const padWidths = (bridge?.labels ?? []).map((label) => Math.max(84, Math.ceil(label.length * 10 + 26)));
  const callouts = pads?.map((_, i) => {
    const w = padWidths.at(i) ?? 84;
    const x = i ? 46 : -(46 + w);
    const tx = x + w / 2;
    return `<g id="kr-pad${i}" opacity="0">
    <path d="M0 0h${i ? 46 : -46}" style="stroke:var(--ember-a)" stroke-width="1.5"/>
    <rect x="${x}" y="-16" width="${w}" height="32" rx="9" style="fill:var(--night);stroke:var(--ember-a)"/>
    <text x="${tx}" y="5" text-anchor="middle" font-family="var(--f-sans)" font-size="16" font-weight="600" style="fill:var(--ember-a)"></text>
  </g>`;
  }).join('') ?? '';
  const resistorText = bridge?.resistor ?? '';
  const resistorW = resistorText ? Math.max(76, Math.ceil(resistorText.length * 9 + 26)) : 0;
  const resistorTag = resistorText
    ? `<g id="kr-resistor" opacity="0"><rect x="${-resistorW / 2}" y="-14" width="${resistorW}" height="28" rx="14" style="fill:var(--night);stroke:var(--ember-b)" stroke-width="1.5"/><text x="0" y="5" text-anchor="middle" font-family="var(--f-mono)" font-size="13" font-weight="600" style="fill:var(--ember-b)"></text></g>`
    : '';
  const says = f.ready?.says ?? 'Ready.';
  svg.setAttribute('viewBox', `0 0 ${VB.w} ${VB.h}`);
  const drawing = `<svg xmlns="${SVG_NS}">
<defs>
  <linearGradient id="kr-case" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="${M.caseA}"/><stop offset="1" stop-color="${M.caseB}"/></linearGradient>
  <pattern id="kr-rib" width="5" height="10" patternUnits="userSpaceOnUse"><rect width="5" height="10" fill="${M.rib}"/><rect width="1.6" height="10" fill="${M.ribLine}"/></pattern>${f.cover?.features.some((c) => c.kind === 'grille') ? `
  <pattern id="kr-grille" width="${u(7)}" height="${u(7)}" patternUnits="userSpaceOnUse"><rect width="${u(7)}" height="${u(7)}" fill="${M.plate}"/><circle cx="${u(3.5)}" cy="${u(3.5)}" r="${u(2)}" fill="${M.dark}"/></pattern>` : ''}
  ${connector.gradient}
  <linearGradient id="kr-sweepG" x1="0" y1="0" x2="1" y2="0"><stop offset="0" stop-color="${M.sweep}" stop-opacity="0"/><stop offset=".5" stop-color="${M.sweep}" stop-opacity=".09"/><stop offset="1" stop-color="${M.sweep}" stop-opacity="0"/></linearGradient>
  <radialGradient id="kr-spot" gradientUnits="userSpaceOnUse" cx="${bx}" cy="${by}" r="80"><stop offset=".45" style="stop-color:var(--${uplight ? 'bg' : 'night'})" stop-opacity="0"/><stop offset="1" style="stop-color:var(--${uplight ? 'bg' : 'night'})" stop-opacity="${uplight ? '.62' : '.78'}"/></radialGradient>
  <radialGradient id="kr-warm" cx=".5" cy=".5" r=".5"><stop offset="0" style="stop-color:var(--ember-b)" stop-opacity=".14"/><stop offset="1" style="stop-color:var(--ember-b)" stop-opacity="0"/></radialGradient>
  <clipPath id="kr-board"><rect x="${u(3)}" y="${u(3)}" width="${Wu - u(6)}" height="${Hu - u(6)}" rx="${R * 0.6}"/></clipPath>
</defs>
${uplight ? '' : `<rect width="${VB.w}" height="${VB.h}" style="fill:var(--night)"/>
<ellipse cx="${VB.w / 2}" cy="${VB.h * 0.58}" rx="300" ry="170" fill="url(#kr-warm)"/>`}
<g id="kr-all"><g id="kr-zoom">
  ${PORT && !PORT.visible ? plug : ''}
  <g transform="translate(0 ${depth})"><g transform="${MX}"><rect width="${Wu}" height="${Hu}" rx="${R}" fill="${M.caseSide}" style="stroke:var(--s-fg)" stroke-opacity=".16"/></g></g>
  <g transform="${MX}">
    <rect width="${Wu}" height="${Hu}" rx="${R}" fill="url(#kr-case)" style="stroke:var(--s-fg)" stroke-opacity=".22"/>
    <rect x="${u(3)}" y="${u(3)}" width="${Wu - u(6)}" height="${Hu - u(6)}" rx="${R * 0.6}" fill="${M.boardBed}" style="stroke:var(--s-fg)" stroke-opacity=".08"/>
    <g clip-path="url(#kr-board)">${board}<rect id="kr-sweep" x="-200" y="-60" width="160" height="${Hu + 120}" fill="url(#kr-sweepG)" transform="rotate(20 ${Wu / 2} ${Hu / 2})"/></g>
    ${pads ? contacts : BTN ? `${[0, 1, 2].map((i) => `<circle id="kr-r${i}" cx="${BTN[0]}" cy="${BTN[1]}" r="${10 * g}" fill="none" style="stroke:var(--ember-b)" stroke-width="${2 * g}"/>`).join('')}
    ${cap(BTN, 'id="kr-btn"')}` : ''}${recessArt}
  </g>
  ${uartArt}
  ${cordArt}
  ${switchArt}
  ${PORT ? portRings(PORT.top, g) : ''}
  ${SW ? `<ellipse id="kr-swGlow" cx="${SW[0]}" cy="${SW[1]}" rx="${16 * g}" ry="${9 * g}" fill="none" style="stroke:var(--ember-b)" stroke-width="${1.6 * g}" opacity="0"/>
  <ellipse id="kr-swClick" cx="${SW[0]}" cy="${SW[1]}" rx="${9 * g}" ry="${5 * g}" fill="none" style="stroke:var(--ember-a)" stroke-width="${1.5 * g}" opacity="0"/>` : ''}
  ${PORT && PORT.visible ? plug : ''}
  ${f.cover ? `<g id="kr-cover"><g transform="${MX}">${coverHoles}
    <rect width="${Wu}" height="${Hu}" rx="${R}" fill="url(#kr-case)" style="stroke:var(--s-fg)" stroke-opacity=".28"${coverHoles ? ' mask="url(#kr-holes)"' : ''}/>${coverArt}
    ${SCREWS.map(({ back }) => back ? `<circle class="kr-halo" cx="${back[0]}" cy="${back[1]}" r="12" fill="none" style="stroke:var(--ember-b)" stroke-width="1.5"/>` : '').join('')}
  </g></g>
  ${stand}
  <g>${SCREWS.map((x) => x.back || x.stand ? '' : sideHalo(x.at)).join('')}${SCREWS.map(({ at: [X, Y] }, i) => `<g id="kr-s${i}"><ellipse cx="${X}" cy="${Y}" rx="6.5" ry="4" fill="${M.screw}" stroke="${M.screwEdge}"/><path id="kr-slot${i}" d="M${X - 4} ${Y}H${X + 4}" stroke="${M.slot}" stroke-width="1.4"/></g>`).join('')}</g>` : stand}
  <rect id="kr-spotRect" x="${-2 * VB.w}" y="${-2 * VB.h}" width="${5 * VB.w}" height="${5 * VB.h}" fill="url(#kr-spot)"/>
</g>
${callouts}
${resistorTag}
${uartNote}
<g id="kr-hold" opacity="0"><rect x="0" y="-16" width="132" height="32" rx="16" style="fill:var(--night);stroke:var(--ember-a)" fill-opacity=".92" stroke-opacity=".45"/><circle cx="16" cy="0" r="4" style="fill:var(--ember-a)"/><text x="28" y="4.5" font-family="var(--f-sans)" font-size="12.5" style="fill:var(--s-fg)"/></g>
<g id="kr-ready" opacity="0"><rect x="0" y="-16" width="132" height="32" rx="16" style="fill:var(--night);stroke:var(--green)" fill-opacity=".92" stroke-opacity=".5"/><circle cx="16" cy="0" r="4" style="fill:var(--green)"/><text x="28" y="4.5" font-family="var(--f-sans)" font-size="12.5" style="fill:var(--s-fg)"/></g>
</g></svg>`;

  const { $, set, plugIn } = bindDrawing(svg, drawing, tl);
  bridge?.labels.forEach((label, i) => { $('pad' + i)!.querySelector('text')!.textContent = label; });
  if (resistorText) { const rt = $('resistor')?.querySelector('text'); if (rt) rt.textContent = resistorText; }
  if (uart) {
    uart.pins.forEach((pin, i) => {
      const label = $('lead' + i)?.nextElementSibling;
      if (label) label.textContent = pin;
    });
    const lines = [words.uartTitle(uart.label, uart.voltage), words.wiring, words.vcc];
    $('uartNote')?.querySelectorAll('text').forEach((line, i) => { line.textContent = lines.at(i) ?? ''; });
  }
  // Each note's pill fits its text, which is much longer in some languages than others. Tests have no text to measure.
  const pill = (id: string, text: string) => {
    const label = svg.querySelector<SVGTextElement>(`#kr-${id} text`);
    if (label) label.textContent = text;
    const drawn = typeof label?.getComputedTextLength === 'function' ? label.getComputedTextLength() : 0;
    const width = Math.ceil(28 + Math.max(6.6 * text.length, drawn) + 14);
    svg.querySelector(`#kr-${id} rect`)?.setAttribute('width', String(width));
    return width;
  };
  const holdW = pill('hold', words.hold), readyW = pill('ready', says);
  const adjacent = $('adjacent');
  if (adjacent && row) adjacent.textContent = row.label;
  const never: Span = { start: 1e9, end: 1e9 };

  // The camera: where it starts, then each move to a close-up, in order. Full-size parts zoom a little
  // around what they look at (a panel); small ones zoom in to full size and put it in the middle.
  // In Uplight mode on wall panels, keep the entire device framed on the lit line without cropping edges.
  const CEN: Mm = [VB.w / 2, VB.h / 2];
  const zoom = 1 / g;
  const closeUp = (p: Mm, z: number, r: number): Cam => (g < 1 ? { f: p, a: CEN, z: z * zoom, r: r * g, dim: 1 } : { f: p, a: p, z, r, dim: 1 });
  const cam0: Cam = { f: [bx, by], a: [bx, by], z: 1, r: 700, dim: 0 };
  const moves: { span: Span; to: Cam }[] = [];
  if (tl.toUart && header) moves.push({ span: tl.toUart, to: { f: header, a: [320, 185], z: 16 / (k * s), r: 20 * k * s, dim: 1 } });
  // Keep camera moves for UART frames so the view moves on from the UART close-up to the USB port and power switch.
  if (!uplight || uart) {
    if (tl.focus) moves.push({ span: tl.focus, to: closeUp([bx, by], pads ? 4.5 : 1.16, 90) });
    if (tl.toCord && CORD) moves.push({ span: tl.toCord, to: closeUp(CORD, 1.1, 190) });
    if (tl.toPort && PORT) {
      if (pads) {
        // Frame both the bridged pins and the incoming USB plug/cable with comfortable margin inside 640×400.
        const rad = (PORT.angle * Math.PI) / 180;
        const plugTip: Mm = [PORT.at[0] + Math.cos(rad) * 125, PORT.at[1] + Math.sin(rad) * 125];
        const minX = Math.min(bx, PORT.top[0], plugTip[0]) - 110;
        const maxX = Math.max(bx, PORT.top[0], plugTip[0]) + 35;
        const minY = Math.min(by, PORT.top[1], plugTip[1]) - 75;
        const maxY = Math.max(by, PORT.top[1], plugTip[1]) + 35;
        const fitZoom = Math.min(1.5, Math.max(0.82, Math.min(VB.w / (maxX - minX), VB.h / (maxY - minY))));
        const center: Mm = [(minX + maxX) / 2, (minY + maxY) / 2];
        moves.push({ span: tl.toPort, to: { f: center, a: CEN, z: fitZoom, r: 700, dim: 0 } });
      } else {
        const center = BTN && g === 1 ? midpoint([bx, by], PORT.top) : PORT.top;
        moves.push({ span: tl.toPort, to: closeUp(center, 1.1, 190) });
      }
    }
    if (tl.toSwitch && SW) moves.push({ span: tl.toSwitch, to: closeUp(SW, 1.1, 150) });
    if (tl.back) moves.push({ span: tl.back, to: closeUp([bx, by], 1.16, 90) });
  }
  moves.sort((a, b) => a.span.start - b.span.start);
  const last = moves.length ? moves[moves.length - 1]!.to : cam0;
  moves.push({ span: { start: tl.out - 0.8, end: tl.out }, to: { ...last, a: last.f, z: 1, dim: 0 } });
  // What a camera shows: the middle of the view (pre-zoom) and how wide it is.
  const view = (c: Cam) => ({ c: [c.f[0] + (CEN[0] - c.a[0]) / c.z, c.f[1] + (CEN[1] - c.a[1]) / c.z] as Mm, w: VB.w / c.z });
  const mix = (c: Cam, d: Cam, e: number): Cam => {
    if (g === 1) {
      return {
        f: [lerp(c.f[0], d.f[0], e), lerp(c.f[1], d.f[1], e)], a: [lerp(c.a[0], d.a[0], e), lerp(c.a[1], d.a[1], e)],
        z: lerp(c.z, d.z, e), r: lerp(c.r, d.r, e), dim: lerp(c.dim, d.dim, e),
      };
    }
    // Close-ups far apart: zoom out and back in along the path that keeps the motion on screen
    // smooth (van Wijk and Nuij, "Smooth and efficient zooming and panning", 2003; d3's interpolateZoom).
    const v = zoomPath(view(c), view(d), e);
    return { f: v.c, a: CEN, z: VB.w / v.w, r: lerp(c.r, d.r, e), dim: lerp(c.dim, d.dim, e) };
  };
  const camera = (t: number) => moves.reduce((c, m) => mix(c, m.to, ease(seg(t, m.span.start, m.span.end))), cam0);

  function draw(t: number) {
    const sc = tl.screws;
    SCREWS.forEach(({ at: [X, Y], out }, i) => {
      const kk = sc ? ease(seg(t, sc.starts[i]!, sc.starts[i]! + sc.dur)) : 1;
      set('s' + i, 'transform', `translate(${out[0] * kk} ${out[1] * kk})`);
      set('s' + i, 'opacity', (1 - kk).toFixed(3));
      set('slot' + i, 'transform', `rotate(${-540 * kk} ${X} ${Y})`);
    });
    if (st) {
      const e = ease(seg(t, (tl.stand ?? never).start, (tl.stand ?? never).end));
      const [dx, dy] = st.edge === 'right' ? [C, SN] : [-C, SN];
      set('stand', 'transform', `translate(${dx * 60 * e} ${dy * 60 * e})`);
      set('stand', 'opacity', (1 - e).toFixed(3));
    }
    const coverStart = tl.cover ? tl.cover.start : 0;
    svg.querySelectorAll('.kr-halo').forEach((h) => h.setAttribute('opacity', sc && t < coverStart ? '0.8' : '0'));
    if (tl.cover) {
      const c = ease(seg(t, tl.cover.start, tl.cover.end));
      set('cover', 'transform', `translate(${(uplight ? 24 : 40) * c} ${(uplight ? -68 : -110) * c})`);
      set('cover', 'opacity', (1 - c).toFixed(3));
    }
    const rv = tl.reveal ?? never;
    set('sweep', 'x', lerp(-200, Wu + 40, ease(seg(t, rv.start, rv.end))).toFixed(1));
    const cam = camera(t);
    const { f: [fx, fy], a: [ax, ay], z } = cam;
    const spot = $('spot')!;
    spot.setAttribute('cx', fx.toFixed(1)); spot.setAttribute('cy', fy.toFixed(1));
    spot.setAttribute('r', cam.r.toFixed(1));
    set('spotRect', 'opacity', cam.dim.toFixed(3));
    set('zoom', 'transform', `translate(${ax} ${ay}) scale(${z.toFixed(4)}) translate(${-fx} ${-fy})`);
    if (uart && tl.uart) {
      const { start, end } = tl.uart;
      const duration = (end - start) / uart.pins.length;
      uart.pins.forEach((_, i) => {
        const progress = seg(t, start + i * duration, start + (i + 1) * duration);
        set('lead' + i, 'opacity', seg(progress, 0, 0.25));
        set('lead' + i, 'transform', `translate(0 ${-7 * (1 - ease(progress))})`);
      });
      set('uartNote', 'opacity', ease(seg(t, start - 0.3, start)) * (1 - ease(seg(t, end + 2, end + 2.3))));
    }
    const hd = tl.hold ?? never;
    const holding = t > hd.start && t < hd.end;
    if (pads) {
      set('bridge', 'opacity', holding ? 1 : 0);
      pads.forEach((p, i) => {
        const [px, py] = P(...p);
        const w = padWidths.at(i) ?? 84;
        const sx = ax + (px - fx) * z;
        const sy = ay + (py - fy) * z;
        const minX = i ? 8 : 46 + w + 8;
        const maxX = i ? VB.w - 46 - w - 8 : VB.w - 8;
        const cx = Math.min(Math.max(sx, minX), maxX);
        const cy = Math.min(Math.max(sy, 22), VB.h - 22);
        set('pad' + i, 'transform', `translate(${cx.toFixed(1)} ${cy.toFixed(1)})`);
        set('pad' + i, 'opacity', holding ? 1 : 0);
      });
      if (resistorText) {
        const rx = Math.min(Math.max(ax + (bx - fx) * z, resistorW / 2 + 8), VB.w - resistorW / 2 - 8);
        const ry = Math.min(Math.max(ay + (by - fy) * z - 34, 20), VB.h - 20);
        set('resistor', 'transform', `translate(${rx.toFixed(1)} ${ry.toFixed(1)})`);
        set('resistor', 'opacity', holding ? 1 : 0);
      }
    } else {
      [0, 1, 2].forEach((i) => {
        const ph = ((((t - hd.start) / 1.5 + i / 3) % 1) + 1) % 1; // also before the hold starts, so r stays positive
        set('r' + i, 'r', ((8 + 30 * ph) * g).toFixed(1));
        set('r' + i, 'opacity', holding ? (0.9 * (1 - ph)).toFixed(3) : 0);
      });
      ($('btn') as SVGElement | null)?.style.setProperty('fill', holding ? 'var(--ember-b)' : M.button);
    }
    if (PORT && tl.plug && tl.click) plugIn(t, '', 'portGlow', 'click', PORT.top, tl.toPort ?? never, tl.plug, tl.click);
    if (CORD && tl.toCord && tl.cordIn && tl.cordClick) plugIn(t, 'C', 'cordGlow', 'cordClick', CORD, tl.toCord, tl.cordIn, tl.cordClick);
    if (SW && tl.toSwitch && tl.flip) {
      const ts = tl.toSwitch, fl = tl.flip;
      set('swGlow', 'opacity', t > ts.start + 0.1 && t < fl.start + 0.1 ? (0.35 + 0.6 * (Math.sin((t - ts.start) * 7) + 1) / 2).toFixed(3) : 0);
      const on = ease(seg(t, fl.start, fl.start + 0.15));
      set('rocker', 'x', (-9 + 9 * on).toFixed(2));
      ($('rocker') as SVGElement | null)?.style.setProperty('fill', on > 0.5 ? 'var(--ember-b)' : M.buttonCap);
      const kc = seg(t, fl.start + 0.1, fl.end);
      const [cx, cy] = SW, scl = 1 + 2.4 * kc;
      set('swClick', 'transform', `translate(${cx} ${cy}) scale(${scl}) translate(${-cx} ${-cy})`);
      set('swClick', 'opacity', t > fl.start + 0.1 && t < fl.end ? (1 - kc).toFixed(3) : 0);
    }
    // Beside the button; kept in view while the camera is on something else far away (the switch).
    const lx = ax + (bx - fx) * z + 46, ly = ay + (by - fy) * z - (pads ? 100 : 56);
    const inView = (x: number, y: number, w: number) => `translate(${Math.min(Math.max(x, 8), VB.w - w - 8)} ${Math.min(Math.max(y, 24), VB.h - 24)})`;
    set('hold', 'transform', inView(lx, ly, holdW));
    set('ready', 'transform', inView(lx, ly, readyW));
    set('hold', 'opacity', holding ? 1 : 0);
    set('ready', 'opacity', tl.ready && t >= tl.ready.start && t < tl.out - 0.2 ? 1 : 0);
    set('all', 'opacity', (t < 0.4 ? seg(t, 0, 0.4) : 1 - seg(t, tl.out, tl.T)).toFixed(3));
  }

  function drawStaticPose(kind: Exclude<RecoveryPose, 'play'>) {
    // Show the full device standing on the lit line with cover/screws/stand already off.
    SCREWS.forEach(({ out }, i) => {
      set('s' + i, 'transform', `translate(${out[0]} ${out[1]})`);
      set('s' + i, 'opacity', '0');
    });
    if (st) set('stand', 'opacity', '0');
    svg.querySelectorAll('.kr-halo').forEach((h) => { h.setAttribute('opacity', '0'); });
    if (tl.cover) set('cover', 'opacity', '0');
    set('sweep', 'x', String(Wu + 40));
    set('spotRect', 'opacity', '0');
    set('zoom', 'transform', '');
    if (uart) {
      uart.pins.forEach((_, i) => {
        set('lead' + i, 'opacity', '1');
        set('lead' + i, 'transform', 'translate(0 0)');
      });
      set('uartNote', 'opacity', '0');
    }
    const pressed = kind === 'waiting';
    if (pads) {
      set('bridge', 'opacity', pressed ? '1' : '0');
      pads.forEach((_, i) => { set('pad' + i, 'opacity', '0'); });
      if (resistorText) {
        if (pressed) {
          const rx = Math.min(Math.max(bx, resistorW / 2 + 8), VB.w - resistorW / 2 - 8);
          const ry = Math.min(Math.max(by - 34, 20), VB.h - 20);
          set('resistor', 'transform', `translate(${rx.toFixed(1)} ${ry.toFixed(1)})`);
          set('resistor', 'opacity', '1');
        } else {
          set('resistor', 'opacity', '0');
        }
      }
    } else if (BTN) {
      [0, 1, 2].forEach((i) => {
        set('r' + i, 'r', ((14 + i * 7) * g).toFixed(1));
        set('r' + i, 'opacity', pressed && i === 0 ? '0.75' : '0');
      });
      const btnEl = $('btn');
      if (btnEl && 'style' in btnEl) {
        (btnEl as { style: CSSStyleDeclaration }).style.setProperty('fill', pressed ? 'var(--ember-b)' : M.button);
      }
    }
    if (PORT) {
      const approached = kind === 'stopped';
      set('guide', 'd', approached ? 'M8 0H54' : 'M8 0H8');
      set('guide', 'opacity', approached ? '0.45' : '0');
      set('portGlow', 'opacity', pressed ? '0.55' : '0');
      set('click', 'opacity', '0');
      set('plug', 'transform', `translate(${approached ? '34' : '0'} 0)`);
      set('plug', 'opacity', '1');
    }
    if (CORD) {
      set('guideC', 'opacity', '0');
      set('cordGlow', 'opacity', '0');
      set('cordClick', 'opacity', '0');
      set('plugC', 'transform', 'translate(0 0)');
      set('plugC', 'opacity', '1');
    }
    if (SW) {
      set('swGlow', 'opacity', '0');
      set('swClick', 'opacity', '0');
    }
    set('hold', 'opacity', '0');
    set('ready', 'opacity', '0');
    set('all', 'opacity', '1');
  }

  if (pose !== 'play') drawStaticPose(pose);
  return draw;
}

/** Front controls and the computer chooser get a straight-on view. */
export function isDetail(step: RecoveryData['steps'][number]) {
  return step === 'corner' || step === 'menu' || step === 'pick' || step === 'trust' || step === 'allow';
}

/** Store the screen pose on the stage so a React step change or a paused seek
 * cannot miss its first frame. Physical actions always use the case drawing. */
function drawDetail(node: HTMLDivElement, f: RecoveryData, tl: Timeline, index: number, t: number, still: boolean) {
  if (index < 0) return;
  const span = tl.beats.at(index);
  if (!span) return;
  const step = f.steps[index];
  const [start, end] = span;
  const u = seg(t, start, end);
  const phase = (a: number, b: number) => ease(seg(u, a, b));
  const set = (part: string, value: string | number) => {
    node.style.setProperty('--' + part, typeof value === 'number' ? value.toFixed(4) : value);
  };
  const shift = (x: number, y: number, unit = 'px') => `translate(${x.toFixed(2)}${unit}, ${y.toFixed(2)}${unit})`;
  const enter = phase(0, 0.09);
  const turning = step === 'menu' && tl.turn;
  set('view-opacity', turning ? 1 : 0.68 + 0.32 * enter - 0.22 * phase(0.95, 1));
  set('view-shift', shift(0, turning ? 0 : 4 * (1 - enter)));

  // A contact approaches the target, compresses on touch and fades as it lifts.
  function tap(part: string, x: number, y: number, at: number, width: number) {
    const since = (u - at) / width;
    const approach = ease(seg(since, -1, -0.4));
    const press = Math.sin(Math.PI * seg(since, -0.4, 0.4));
    const release = ease(seg(since, 0.4, 1));
    set(part + '-opacity', approach * (1 - release));
    set(part, shift(x * (1 - approach), y * (1 - approach), '%') + ` scale(${1 - 0.32 * press + 0.35 * release})`);
  }

  if (step === 'corner') {
    // Five distinct presses inside the launcher's three-second window.
    const press = Math.sin(Math.PI * 5 * seg(t - start, 0.45, 2.55)) ** 2;
    set('corner-touch', `scale(${1.12 - 0.48 * press})`);
    // In a still, show the five-tap shortcut and the menu it opens together.
    set('corner-opacity', still ? 1 : 1 - phase(0.43, 0.51));
    set('drawer', shift(100 * (1 - phase(0.43, 0.54)), 0, '%'));
    tap('tap', -90, 100, 0.76, 0.19);
  } else if (step === 'menu') {
    set('menu-highlight', (100 * phase(0.24, 0.3)).toFixed(1) + '%');
    set('menu-opacity', phase(0.25, 0.34));
    set('menu-shift', shift(6 * (1 - phase(0.25, 0.34)), 0, '%'));
    tap('first-tap', 80, 60, 0.25, 0.17);
    tap('tap', -70, 160, 0.63, 0.21);
  } else if (step === 'trust' || step === 'allow') {
    tap('tap', 0, 0, 0.52, 0.48);
  } else if (step === 'pick') {
    const selected = phase(0.28, 0.32);
    set('selected', (24 * selected).toFixed(1) + '%');
    set('connect-opacity', 0.36 + 0.64 * selected);
    const row = phase(0.07, 0.22), button = phase(0.36, 0.58), away = phase(0.8, 1);
    const press = Math.sin(Math.PI * seg(u, 0.22, 0.34)) + Math.sin(Math.PI * seg(u, 0.6, 0.8));
    set('pointer', shift(10 - 31 * row + 21 * button + 3 * away, -19 + 3 * row + 16 * button + 2 * away, 'cqw')
      + ` scale(${1 - 0.25 * press})`);
  }
}

/** Mount one guide. A case-only guide can use the SVG directly. A guide that
 * also shows the screen can contain that same SVG alongside the active detail. */
export function mount(
  node: SVGSVGElement | HTMLDivElement,
  f: RecoveryData,
  onBeat?: (index: number) => void,
  words: PlayerWords = PLAYER_WORDS,
  options?: MountOptions,
): Player {
  const tl = timeline(f);
  const svg = node instanceof SVGSVGElement ? node : node.querySelector<SVGSVGElement>('svg[data-case]');
  const drawCase = svg && caseDrawing(svg, f, tl, words, options);
  const enabled = !options?.pose || options.pose === 'play';
  let position = tl.beats[0]?.[0] === 0 ? 0 : 0.5;
  let lastBeat = -2;
  let lastTurn = -1;
  let playing = false;
  let visible = true;
  let raf: number | undefined;
  const beat = (t: number) => tl.beats.findIndex(([start, end]) => t >= start && t < end);

  function draw(t: number, still = false) {
    const index = beat(t);
    const step = f.steps[index];
    if (tl.turn) {
      const back = tl.returnTurn;
      const turn = ease(seg(t, tl.turn.start, tl.turn.end)) - (back ? ease(seg(t, back.start, back.end)) : 0);
      if (turn !== lastTurn) {
        lastTurn = turn;
        options?.onTurn?.(turn);
      }
      // A seek can skip the menu entirely. Keep its final screen on the front during the turn.
      if (node instanceof HTMLDivElement && index !== lastBeat && (step === 'cover' || step === 'plug')) {
        drawDetail(node, f, tl, f.steps.indexOf('menu'), tl.turn.start, still);
      }
    }
    if (node instanceof HTMLDivElement && step && isDetail(step)) {
      drawDetail(node, f, tl, index, t, still);
    } else drawCase?.(t);
    if (index !== lastBeat) {
      lastBeat = index;
      onBeat?.(index);
    }
  }

  function schedule() {
    if (raf !== undefined) cancelAnimationFrame(raf);
    raf = undefined;
    if (!playing || !visible) return;
    const start = performance.now() - position * 1000;
    const tick = (now: number) => {
      position = Math.max(0, (now - start) / 1000) % tl.T;
      raf = requestAnimationFrame(tick);
      draw(position);
    };
    raf = requestAnimationFrame(tick);
  }

  function play() {
    if (!enabled || playing) return;
    playing = true;
    schedule();
  }
  function stop() {
    playing = false;
    schedule();
  }
  function setVisible(value: boolean) {
    if (visible === value) return;
    visible = value;
    schedule();
  }
  function seek(index: number) {
    if (!enabled || !Number.isInteger(index) || index < 0) return;
    const span = tl.beats.at(index);
    const step = f.steps.at(index);
    if (!span || !step) return;
    const [start, end] = span;
    // Seek to the start when playing, or show the action itself when paused.
    if (playing) position = start;
    else if (isDetail(step) || f.port?.edge === 'back') {
      const fraction = step === 'corner' ? 0.76 : step === 'menu' || step === 'pick' || step === 'plug' ? 0.57 : 0.5;
      position = lerp(start, end, fraction);
    } else position = Math.min(end - 0.15, tl.ready?.start ? tl.ready.start - 0.4 : tl.out);
    draw(position, !playing);
    schedule();
  }

  if (enabled) draw(position);
  return { draw, play, stop, seek, setVisible, duration: tl.T, beat };
}
