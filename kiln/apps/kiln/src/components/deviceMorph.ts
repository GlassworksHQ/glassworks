// Real-geometry spring morph engine for Kiln's device stage.
// One piece of hardware flows smoothly from the old frame's dimensions, corner radii, bezels, finish and side
// buttons into the new frame's exact geometry: old screen goes dark, glass warms and softens at its edges,
// flows with a light single-overshoot spring, cools, and wakes the new screen (~520 ms total).
import { isSilvered, type FrameModel } from '@glassworks/frame-card';

type ButtonPart = Extract<NonNullable<FrameModel['parts']>[number], { kind: 'button' }>;

export interface ButtonSpec {
  /** Gap from the body's right edge, in stage px. */
  right: number;
  /** Top offset as a fraction of body height (0..1). */
  topFrac: number;
  /** Height as a fraction of body height (0..1). */
  heightFrac: number;
  /** Width in stage px. */
  width: number;
  /** Corner radius in stage px. */
  radius: number;
  /** Per-button opacity (0..1) so differing button counts crossfade smoothly without jumping. */
  opacity: number;
  /** Indicator pinhole positions as fractions [xFrac, yFrac] inside the button. */
  dots: readonly (readonly [number, number])[];
}

export interface DevicePose {
  id: string;
  width: number;
  height: number;
  radius: number;
  bezelTop: number;
  bezelRight: number;
  bezelBottom: number;
  bezelLeft: number;
  screenRadius: number;
  slitWidth: number;
  /** 0 for obsidian glass, 1 for silvered reflective glass (frame.json `finish`). */
  silvered: number;
  /** 0 for dark front glass, 1 for a light-bezel front (frame.json `face`). */
  faceLight: number;
  /** 0 when the frame has no front face buttons, 1 when it does. */
  buttonPresence: number;
  buttons: readonly ButtonSpec[];
}

export interface MorphFrame {
  width: number;
  height: number;
  radius: number;
  bezelTop: number;
  bezelRight: number;
  bezelBottom: number;
  bezelLeft: number;
  screenRadius: number;
  slitWidth: number;
  silvered: number;
  faceLight: number;
  buttonPresence: number;
  buttons: readonly ButtonSpec[];
  /** 0..1: molten edge warmth while the glass flows. */
  heat: number;
  /** 0..1: outgoing screen opacity (darkens rapidly at morph start). */
  oldScreenOpacity: number;
  /** 0..1: incoming screen opacity (wakes up as the glass cools). */
  newScreenOpacity: number;
  /** 0..0.2: subtle Uplight lamp boost while the glass warms. */
  lampBoost: number;
  activeId: string;
  outgoingId: string | null;
  settled: boolean;
}

export interface StageBounds {
  wideMaxW: number;
  stdMaxW: number;
  tallMaxH: number;
  uprightMaxH: number;
  squareMaxH: number;
  landMaxH: number;
  slitMin: number;
  slitMax: number;
}

export const DESKTOP_STAGE: StageBounds = {
  wideMaxW: 330,
  stdMaxW: 300,
  tallMaxH: 262,
  uprightMaxH: 236,
  squareMaxH: 196,
  landMaxH: 206,
  slitMin: 124,
  slitMax: 236,
};

export const COMPACT_STAGE: StageBounds = {
  wideMaxW: 224,
  stdMaxW: 204,
  tallMaxH: 132,
  uprightMaxH: 124,
  squareMaxH: 114,
  landMaxH: 120,
  slitMin: 88,
  slitMax: 168,
};

const clamp = (v: number, lo: number, hi: number) => Math.max(lo, Math.min(hi, v));
const round2 = (n: number) => Math.round(n * 100) / 100;
const smoothstep = (edge0: number, edge1: number, x: number) => {
  const t = clamp((x - edge0) / (edge1 - edge0), 0, 1);
  return t * t * (3 - 2 * t);
};

/** Compute real front-elevation stage geometry (px) purely from a frame's `FrameModel` millimetres. */
export function poseFromModel(id: string, model: FrameModel, bounds: StageBounds = DESKTOP_STAGE): DevicePose {
  const { width: wMm, height: hMm, radius: rMm } = model.body;
  const aspect = wMm / hMm;
  const maxW = aspect > 1.4 ? bounds.wideMaxW : bounds.stdMaxW;
  const maxH = aspect < 0.5
    ? bounds.tallMaxH
    : aspect < 0.92
      ? bounds.uprightMaxH
      : aspect <= 1.08
        ? bounds.squareMaxH
        : bounds.landMaxH;
  const g = Math.min(maxW / wMm, maxH / hMm);

  const width = Math.round(wMm * g);
  const height = Math.round(hMm * g);
  const radius = round2(rMm * g);

  const swMm = model.screen.width ?? (wMm - 2 * model.bezel);
  const shMm = model.screen.height ?? (hMm - 2 * model.bezel);
  const topMm = model.screen.top ?? model.bezel;
  const leftMm = model.screen.left ?? (wMm - swMm) / 2;
  const rightMm = Math.max(0, wMm - leftMm - swMm);
  const bottomMm = Math.max(0, hMm - topMm - shMm);

  const bezelTop = round2(topMm * g);
  const bezelRight = round2(rightMm * g);
  const bezelBottom = round2(bottomMm * g);
  const bezelLeft = round2(leftMm * g);
  const screenRadius = round2(model.screen.radius * g);
  const slitWidth = round2(clamp(width * 0.72, bounds.slitMin, bounds.slitMax));

  const buttonParts = (model.parts ?? []).filter((p): p is ButtonPart => p.kind === 'button');
  const buttons: ButtonSpec[] = buttonParts.map((b) => ({
    right: round2(Math.max(0, (wMm - (b.x + b.width)) * g)),
    topFrac: clamp(b.y / hMm, 0, 1),
    heightFrac: clamp(b.height / hMm, 0, 1),
    width: round2(b.width * g),
    radius: round2((b.radius ?? 0) * g),
    opacity: 1,
    dots: (b.dots ?? []).map(([dx, dy]) => [clamp(dx / b.width, 0, 1), clamp(dy / b.height, 0, 1)] as const),
  }));

  return {
    id,
    width,
    height,
    radius,
    bezelTop,
    bezelRight,
    bezelBottom,
    bezelLeft,
    screenRadius,
    slitWidth,
    silvered: isSilvered(model.finish) ? 1 : 0,
    faceLight: model.face ? 1 : 0,
    buttonPresence: buttons.length > 0 ? 1 : 0,
    buttons,
  };
}

interface SpringChannel {
  x: number;
  v: number;
  target: number;
}

/**
 * Exact analytical step for an underdamped harmonic oscillator (zeta < 1) over dt seconds.
 * Frame-rate independent: stays identical and unconditionally stable even under 4x CPU slowdown.
 */
function stepSpring(ch: SpringChannel, dt: number, omega: number, zeta: number): void {
  const d0 = ch.x - ch.target;
  const v0 = ch.v;
  if (Math.abs(d0) < 1e-5 && Math.abs(v0) < 1e-5) {
    ch.x = ch.target;
    ch.v = 0;
    return;
  }
  const alpha = zeta * omega;
  const omegaD = omega * Math.sqrt(Math.max(1e-6, 1 - zeta * zeta));
  const decay = Math.exp(-alpha * dt);
  const cos = Math.cos(omegaD * dt);
  const sin = Math.sin(omegaD * dt);
  const a = d0;
  const b = (v0 + alpha * d0) / omegaD;
  ch.x = ch.target + decay * (a * cos + b * sin);
  ch.v = decay * ((b * omegaD - a * alpha) * cos - (a * omegaD + b * alpha) * sin);
}

// Geometry spring: ~61% traveled at 150 ms, arrives with one gentle ~3.8% overshoot at ~345 ms,
// and settles quietly around ~620-660 ms with zero repeat bounce.
const GEOM_OMEGA = 13.8;
const GEOM_ZETA = 0.72;
// Material spring: near-critically damped so opacity / finish channels never overshoot [0, 1].
const MAT_OMEGA = 12.5;
const MAT_ZETA = 0.94;

// Choreography timings (ms)
const DARKEN_MS = 85;
const SOFTEN_LEAD_MS = 25;
const HEAT_RISE_MS = 140;
const HEAT_COOL_START_MS = 230;
const HEAT_COOL_END_MS = 520;
const WAKE_START_MS = 370;
const WAKE_END_MS = 600;
const REDUCED_FADE_MS = 160;

type NumericKey =
  | 'width'
  | 'height'
  | 'radius'
  | 'bezelTop'
  | 'bezelRight'
  | 'bezelBottom'
  | 'bezelLeft'
  | 'screenRadius'
  | 'slitWidth'
  | 'silvered'
  | 'faceLight'
  | 'buttonPresence';

const GEOM_KEYS: readonly NumericKey[] = [
  'width',
  'height',
  'radius',
  'bezelTop',
  'bezelRight',
  'bezelBottom',
  'bezelLeft',
  'screenRadius',
  'slitWidth',
];

const MAT_KEYS: readonly NumericKey[] = ['silvered', 'faceLight', 'buttonPresence'];
const ALL_KEYS: readonly NumericKey[] = [...GEOM_KEYS, ...MAT_KEYS];

function interpolateButtons(a: readonly ButtonSpec[], b: readonly ButtonSpec[], t: number): readonly ButtonSpec[] {
  if (b.length === 0) return a;
  if (a.length === 0) return b;
  const count = Math.max(a.length, b.length);
  const out: ButtonSpec[] = [];
  for (let i = 0; i < count; i++) {
    const start: ButtonSpec | undefined = i < a.length ? a[i] : undefined;
    const end: ButtonSpec | undefined = i < b.length ? b[i] : undefined;
    if (start && end) {
      out.push({
        right: round2(start.right + (end.right - start.right) * t),
        topFrac: start.topFrac + (end.topFrac - start.topFrac) * t,
        heightFrac: start.heightFrac + (end.heightFrac - start.heightFrac) * t,
        width: round2(start.width + (end.width - start.width) * t),
        radius: round2(start.radius + (end.radius - start.radius) * t),
        opacity: round2(start.opacity + (end.opacity - start.opacity) * t),
        dots: t < 0.5 ? start.dots : end.dots,
      });
    } else if (start) {
      out.push({
        ...start,
        opacity: round2(start.opacity * (1 - t)),
      });
    } else if (end) {
      out.push({
        ...end,
        opacity: round2(end.opacity * t),
      });
    }
  }
  return out;
}

export class DeviceMorphEngine {
  private channels: Record<NumericKey, SpringChannel>;
  private target: DevicePose;
  private fromButtons: readonly ButtonSpec[];
  private activeId: string;
  private outgoingId: string | null = null;
  private elapsedMs = 0;
  private leadMs = 0;
  private heat = 0;
  private peakHeat = 0;
  private oldScreenStart = 0;
  private newScreenStart = 0;
  private oldScreenOpacity = 0;
  private newScreenOpacity = 1;
  private reducedMotion = false;
  private settled = true;

  constructor(initial: DevicePose) {
    this.target = initial;
    this.activeId = initial.id;
    this.fromButtons = initial.buttons;
    this.channels = Object.fromEntries(
      ALL_KEYS.map((k) => [k, { x: initial[k], v: 0, target: initial[k] }]),
    ) as Record<NumericKey, SpringChannel>;
  }

  private currentButtons(): readonly ButtonSpec[] {
    if (this.settled) return this.target.buttons;
    if (this.channels.buttonPresence.x < 0.02) return [];
    const live = interpolateButtons(this.fromButtons, this.target.buttons, smoothstep(0, WAKE_START_MS, this.elapsedMs));
    return live.filter((b) => b.opacity >= 0.01);
  }

  /** Jump immediately to a pose (used when viewport bounds resize without changing device). */
  snap(pose: DevicePose): MorphFrame {
    this.target = pose;
    this.activeId = pose.id;
    this.outgoingId = null;
    this.fromButtons = pose.buttons;
    for (const k of ALL_KEYS) {
      this.channels[k] = { x: pose[k], v: 0, target: pose[k] };
    }
    this.elapsedMs = 0;
    this.leadMs = 0;
    this.heat = 0;
    this.peakHeat = 0;
    this.oldScreenStart = 0;
    this.newScreenStart = 0;
    this.oldScreenOpacity = 0;
    this.newScreenOpacity = 1;
    this.settled = true;
    return this.snapshot();
  }

  /** Retarget from whatever shape and velocity the glass currently has. Nothing queues or jumps. */
  retarget(next: DevicePose, reducedMotion = false): MorphFrame {
    if (next.id === this.activeId && this.settled) {
      return this.snap(next);
    }
    const prevId = this.activeId;
    const prevOutgoing = this.outgoingId;
    const prevOldVisible = this.oldScreenOpacity;
    const prevScreenVisible = this.newScreenOpacity;
    const liveButtons = this.currentButtons();
    this.reducedMotion = reducedMotion;

    if (reducedMotion) {
      this.target = next;
      this.activeId = next.id;
      this.fromButtons = next.buttons;
      for (const k of ALL_KEYS) {
        this.channels[k] = { x: next[k], v: 0, target: next[k] };
      }
      this.heat = 0;
      this.peakHeat = 0;
      if (prevId !== next.id) {
        if (prevOutgoing === next.id && prevOldVisible > 0.01) {
          // Reversing back to the screen that is still on screen: continue from its current opacity.
          this.outgoingId = prevScreenVisible > 0.01 ? prevId : null;
          this.oldScreenStart = prevScreenVisible > 0.01 ? prevScreenVisible : 0;
          this.oldScreenOpacity = this.oldScreenStart;
          this.newScreenStart = prevOldVisible;
          this.newScreenOpacity = prevOldVisible;
        } else if (prevOutgoing && prevOldVisible > prevScreenVisible) {
          // Keep the screen that is actually dominant on screen right now rather than swapping in a dim intermediate.
          this.outgoingId = prevOutgoing;
          this.oldScreenStart = prevOldVisible;
          this.oldScreenOpacity = prevOldVisible;
          this.newScreenStart = 0;
          this.newScreenOpacity = 0;
        } else {
          this.outgoingId = prevScreenVisible > 0.01 ? prevId : null;
          this.oldScreenStart = prevScreenVisible > 0.01 ? prevScreenVisible : 0;
          this.oldScreenOpacity = this.oldScreenStart;
          this.newScreenStart = 0;
          this.newScreenOpacity = 0;
        }
        this.elapsedMs = 0;
        this.settled = false;
      } else {
        this.outgoingId = null;
        this.oldScreenStart = 0;
        this.newScreenStart = 0;
        this.oldScreenOpacity = 0;
        this.newScreenOpacity = 1;
        this.settled = true;
      }
      return this.snapshot();
    }

    // Preserve live geometry and velocity; compute how large the shape flow is to scale edge warmth.
    const deltaShape =
      Math.abs(next.width - this.channels.width.x) +
      Math.abs(next.height - this.channels.height.x) +
      Math.abs(next.radius - this.channels.radius.x) * 2 +
      Math.abs(next.bezelRight - this.channels.bezelRight.x) * 2;
    this.peakHeat = clamp(0.55 + deltaShape / 260, 0.55, 1);

    // Always start from the buttons currently visible on screen so neither rapid retargeting nor count changes jump.
    if (next.buttons.length === 0) {
      this.fromButtons = liveButtons;
    } else if (liveButtons.length > 0) {
      this.fromButtons = liveButtons;
    } else {
      this.fromButtons = next.buttons;
    }

    this.target = next;
    for (const k of ALL_KEYS) {
      this.channels[k].target = next[k];
    }

    if (prevId !== next.id) {
      // Keep fading out whichever screen is actually visible on screen; stay dark cleanly during rapid scrubbing.
      if (prevScreenVisible > 0.08 && prevScreenVisible >= prevOldVisible) {
        this.outgoingId = prevId;
        this.oldScreenStart = prevScreenVisible;
        this.oldScreenOpacity = prevScreenVisible;
      } else if (prevOutgoing && prevOldVisible > 0.05 && prevOutgoing !== next.id) {
        this.outgoingId = prevOutgoing;
        this.oldScreenStart = prevOldVisible;
        this.oldScreenOpacity = prevOldVisible;
      } else if (prevScreenVisible > 0.05) {
        this.outgoingId = prevId;
        this.oldScreenStart = prevScreenVisible;
        this.oldScreenOpacity = prevScreenVisible;
      } else {
        this.outgoingId = null;
        this.oldScreenStart = 0;
        this.oldScreenOpacity = 0;
      }
      // Brief edge-softening beat only when starting from rest; mid-flight retargeting flows immediately.
      this.leadMs = this.settled ? SOFTEN_LEAD_MS : 0;
      this.activeId = next.id;
      this.newScreenStart = 0;
      this.newScreenOpacity = 0;
      this.elapsedMs = 0;
      this.settled = false;
    }

    return this.snapshot();
  }

  /** Advance the simulation by `dtMs` milliseconds (clamped safely for tab switches). */
  step(dtMs: number): MorphFrame {
    if (this.settled) return this.snapshot();
    const dt = clamp(dtMs, 0, 64);
    this.elapsedMs += dt;

    if (this.reducedMotion) {
      const u = clamp(this.elapsedMs / REDUCED_FADE_MS, 0, 1);
      const eased = 1 - (1 - u) * (1 - u);
      this.oldScreenOpacity = this.oldScreenStart * (1 - eased);
      this.newScreenOpacity = this.newScreenStart + (1 - this.newScreenStart) * eased;
      if (u >= 1) {
        this.outgoingId = null;
        this.oldScreenStart = 0;
        this.newScreenStart = 0;
        this.oldScreenOpacity = 0;
        this.newScreenOpacity = 1;
        this.settled = true;
      }
      return this.snapshot();
    }

    const prevElapsed = this.elapsedMs - dt;
    const springStart = Math.max(prevElapsed, this.leadMs);
    const springDtMs = Math.max(0, this.elapsedMs - springStart);
    const dtSec = springDtMs / 1000;
    if (dtSec > 0) {
      for (const k of GEOM_KEYS) stepSpring(this.channels[k], dtSec, GEOM_OMEGA, GEOM_ZETA);
      for (const k of MAT_KEYS) stepSpring(this.channels[k], dtSec, MAT_OMEGA, MAT_ZETA);
    }

    // 1. Outgoing screen powers down quickly.
    if (this.oldScreenOpacity > 0) {
      this.oldScreenOpacity = Math.max(0, this.oldScreenOpacity - (dt / DARKEN_MS) * Math.max(0.5, this.oldScreenStart));
      if (this.oldScreenOpacity <= 0.005) {
        this.oldScreenOpacity = 0;
        this.outgoingId = null;
      }
    }

    // 2. Kiln glass warms at its edges as it softens and flows, then cools smoothly as it settles.
    const rise = smoothstep(0, HEAT_RISE_MS, this.elapsedMs);
    const cool = 1 - smoothstep(HEAT_COOL_START_MS, HEAT_COOL_END_MS, this.elapsedMs);
    const envelopeHeat = this.peakHeat * rise * cool;
    const speed = (Math.abs(this.channels.width.v) + Math.abs(this.channels.height.v)) / 900;
    const targetHeat = Math.max(envelopeHeat, clamp(speed * 0.45, 0, this.peakHeat * 0.65));
    // Smooth continuous approach so retargeting mid-flight never causes a heat pop.
    const heatAlpha = 1 - Math.exp(-dt / 45);
    this.heat = clamp(this.heat + (targetHeat - this.heat) * heatAlpha, 0, 1);

    // 3. Incoming screen wakes up once the glass is cooling into its new shape.
    const geomDelta =
      Math.abs(this.channels.width.x - this.target.width) +
      Math.abs(this.channels.height.x - this.target.height);
    if (this.elapsedMs >= WAKE_START_MS && geomDelta < 36) {
      const u = clamp((this.elapsedMs - WAKE_START_MS) / (WAKE_END_MS - WAKE_START_MS), 0, 1);
      const eased = 1 - (1 - u) ** 3;
      this.newScreenOpacity = Math.max(this.newScreenOpacity, eased);
    }

    // 4. Exact settle check so zero rAF work runs at rest and final geometry matches frame.json exactly.
    const geomSettled = GEOM_KEYS.every(
      (k) => Math.abs(this.channels[k].x - this.target[k]) < 0.45 && Math.abs(this.channels[k].v) < 2.2,
    );
    const matSettled = MAT_KEYS.every(
      (k) => Math.abs(this.channels[k].x - this.target[k]) < 0.01 && Math.abs(this.channels[k].v) < 0.15,
    );

    if (geomSettled && matSettled && this.heat < 0.02 && this.oldScreenOpacity < 0.005 && this.newScreenOpacity > 0.992) {
      return this.snap(this.target);
    }

    return this.snapshot();
  }

  snapshot(): MorphFrame {
    const width = Math.max(24, this.channels.width.x);
    const height = Math.max(24, this.channels.height.x);

    // Subtle corner softening while the glass is molten; returns to exact target radius when cool.
    const baseRadius = clamp(this.channels.radius.x, 0, Math.min(width, height) / 2);
    const heatSoften = this.settled ? 0 : this.heat * Math.max(0, 5.5 - baseRadius) * 0.72;
    const radius = clamp(baseRadius + heatSoften, 0, Math.min(width, height) / 2);

    // Clamp bezels so the screen inset never inverts or clips at any intermediate shape.
    let bezelLeft = Math.max(0, this.channels.bezelLeft.x);
    let bezelRight = Math.max(0, this.channels.bezelRight.x);
    const maxHoriz = Math.max(0, width - 8);
    if (bezelLeft + bezelRight > maxHoriz && bezelLeft + bezelRight > 0) {
      const s = maxHoriz / (bezelLeft + bezelRight);
      bezelLeft *= s;
      bezelRight *= s;
    }

    let bezelTop = Math.max(0, this.channels.bezelTop.x);
    let bezelBottom = Math.max(0, this.channels.bezelBottom.x);
    const maxVert = Math.max(0, height - 8);
    if (bezelTop + bezelBottom > maxVert && bezelTop + bezelBottom > 0) {
      const s = maxVert / (bezelTop + bezelBottom);
      bezelTop *= s;
      bezelBottom *= s;
    }

    const screenW = Math.max(8, width - bezelLeft - bezelRight);
    const screenH = Math.max(8, height - bezelTop - bezelBottom);
    const screenRadius = clamp(this.channels.screenRadius.x, 0, Math.min(screenW, screenH) / 2);
    const buttonPresence = clamp(this.channels.buttonPresence.x, 0, 1);

    const buttons = this.settled
      ? this.target.buttons
      : interpolateButtons(this.fromButtons, this.target.buttons, smoothstep(0, WAKE_START_MS, this.elapsedMs));

    return {
      width: this.settled ? this.target.width : round2(width),
      height: this.settled ? this.target.height : round2(height),
      radius: this.settled ? this.target.radius : round2(radius),
      bezelTop: this.settled ? this.target.bezelTop : round2(bezelTop),
      bezelRight: this.settled ? this.target.bezelRight : round2(bezelRight),
      bezelBottom: this.settled ? this.target.bezelBottom : round2(bezelBottom),
      bezelLeft: this.settled ? this.target.bezelLeft : round2(bezelLeft),
      screenRadius: this.settled ? this.target.screenRadius : round2(screenRadius),
      slitWidth: this.settled ? this.target.slitWidth : round2(Math.max(48, this.channels.slitWidth.x)),
      silvered: this.settled ? this.target.silvered : clamp(this.channels.silvered.x, 0, 1),
      faceLight: this.settled ? this.target.faceLight : clamp(this.channels.faceLight.x, 0, 1),
      buttonPresence: this.settled ? this.target.buttonPresence : buttonPresence,
      buttons,
      heat: this.settled ? 0 : round2(this.heat),
      oldScreenOpacity: this.settled ? 0 : round2(this.oldScreenOpacity),
      newScreenOpacity: this.settled ? 1 : round2(this.newScreenOpacity),
      lampBoost: this.settled ? 0 : round2(this.heat * 0.18),
      activeId: this.activeId,
      outgoingId: this.outgoingId,
      settled: this.settled,
    };
  }
}
