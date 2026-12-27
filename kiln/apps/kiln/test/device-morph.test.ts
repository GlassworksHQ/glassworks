import { describe, expect, it } from 'vitest';
import { FRAMES } from '../src/frames/catalog';
import {
  COMPACT_STAGE,
  DESKTOP_STAGE,
  DeviceMorphEngine,
  poseFromModel,
  type MorphFrame,
} from '../src/components/deviceMorph';

const frameById = (id: string) => {
  const f = FRAMES.find((x) => x.id === id);
  if (!f) throw new Error(`missing frame ${id}`);
  return f;
};

/** Assert every intermediate frame obeys physical geometry invariants (no inverted bezels or oversized radii). */
function assertGeometryValid(f: MorphFrame, label: string) {
  expect(f.width, `${label} width`).toBeGreaterThanOrEqual(24);
  expect(f.height, `${label} height`).toBeGreaterThanOrEqual(24);
  expect(f.radius, `${label} radius >= 0`).toBeGreaterThanOrEqual(0);
  expect(f.radius, `${label} radius <= min/2`).toBeLessThanOrEqual(Math.min(f.width, f.height) / 2 + 0.01);
  expect(f.bezelTop, `${label} bezelTop`).toBeGreaterThanOrEqual(0);
  expect(f.bezelRight, `${label} bezelRight`).toBeGreaterThanOrEqual(0);
  expect(f.bezelBottom, `${label} bezelBottom`).toBeGreaterThanOrEqual(0);
  expect(f.bezelLeft, `${label} bezelLeft`).toBeGreaterThanOrEqual(0);
  const screenW = f.width - f.bezelLeft - f.bezelRight;
  const screenH = f.height - f.bezelTop - f.bezelBottom;
  expect(screenW, `${label} screenW`).toBeGreaterThanOrEqual(8 - 0.02);
  expect(screenH, `${label} screenH`).toBeGreaterThanOrEqual(8 - 0.02);
  expect(f.screenRadius, `${label} screenRadius >= 0`).toBeGreaterThanOrEqual(0);
  expect(f.screenRadius, `${label} screenRadius <= minScreen/2`).toBeLessThanOrEqual(Math.min(screenW, screenH) / 2 + 0.02);
  expect(f.heat, `${label} heat`).toBeGreaterThanOrEqual(0);
  expect(f.heat, `${label} heat <= 1`).toBeLessThanOrEqual(1);
  expect(f.oldScreenOpacity, `${label} oldScreenOpacity`).toBeGreaterThanOrEqual(0);
  expect(f.oldScreenOpacity, `${label} oldScreenOpacity <= 1`).toBeLessThanOrEqual(1);
  expect(f.newScreenOpacity, `${label} newScreenOpacity`).toBeGreaterThanOrEqual(0);
  expect(f.newScreenOpacity, `${label} newScreenOpacity <= 1`).toBeLessThanOrEqual(1);
  expect(f.slitWidth, `${label} slitWidth`).toBeGreaterThan(40);
}

function runToSettle(engine: DeviceMorphEngine, dtMs = 16, maxMs = 1500): { frames: MorphFrame[]; totalMs: number } {
  const frames: MorphFrame[] = [];
  let elapsed = 0;
  while (elapsed < maxMs) {
    elapsed += dtMs;
    const f = engine.step(dtMs);
    frames.push(f);
    if (f.settled) break;
  }
  return { frames, totalMs: elapsed };
}

describe('device morph engine', () => {
  const s1 = poseFromModel('aqara-s1-plus', frameById('aqara-s1-plus').model, DESKTOP_STAGE);
  const mirror = poseFromModel('lululemon-mirror', frameById('lululemon-mirror').model, DESKTOP_STAGE);
  const square = poseFromModel('shelly-wall-display-x1i', frameById('shelly-wall-display-x1i').model, DESKTOP_STAGE);
  const xl = poseFromModel('shelly-wall-display-xl', frameById('shelly-wall-display-xl').model, DESKTOP_STAGE);
  const upright = poseFromModel('sonoff-nspanel-pro-120', frameById('sonoff-nspanel-pro-120').model, DESKTOP_STAGE);
  const tablet = poseFromModel('google-pixel-tablet', frameById('google-pixel-tablet').model, DESKTOP_STAGE);

  it('travels ~60% at 150 ms, peaks with one small overshoot at 320-360 ms, settles by ~650 ms, and stops at rest', () => {
    const engine = new DeviceMorphEngine(s1);
    const start = engine.retarget(mirror);
    expect(start.settled).toBe(false);
    expect(start.width).toBe(s1.width);
    expect(start.height).toBe(s1.height);

    const { frames, totalMs } = runToSettle(engine, 16);
    const last = frames.at(-1)!;
    expect(last.settled).toBe(true);
    expect(totalMs).toBeGreaterThanOrEqual(560);
    expect(totalMs).toBeLessThanOrEqual(700);

    // At ~150 ms, width has traveled ~55-70% of the way (not already finished at 110 ms!)
    const at150 = frames[Math.round(150 / 16) - 1]!;
    const frac150 = (s1.width - at150.width) / (s1.width - mirror.width);
    expect(frac150).toBeGreaterThan(0.5);
    expect(frac150).toBeLessThan(0.72);

    // Exact final geometry matches target pose down to the sub-pixel, zero heat, screen fully awake.
    expect(last.width).toBe(mirror.width);
    expect(last.height).toBe(mirror.height);
    expect(last.radius).toBe(mirror.radius);
    expect(last.bezelTop).toBe(mirror.bezelTop);
    expect(last.bezelRight).toBe(mirror.bezelRight);
    expect(last.bezelBottom).toBe(mirror.bezelBottom);
    expect(last.bezelLeft).toBe(mirror.bezelLeft);
    expect(last.screenRadius).toBe(mirror.screenRadius);
    expect(last.slitWidth).toBe(mirror.slitWidth);
    expect(last.silvered).toBe(1);
    expect(last.heat).toBe(0);
    expect(last.oldScreenOpacity).toBe(0);
    expect(last.newScreenOpacity).toBe(1);
    expect(last.outgoingId).toBeNull();

    // One gentle overshoot on height arriving around 320-380 ms (> mirror.height briefly, by < 8%), no repeat bounce.
    let peakHeight = 0;
    let peakMs = 0;
    frames.forEach((f, idx) => {
      if (f.height > peakHeight) {
        peakHeight = f.height;
        peakMs = (idx + 1) * 16;
      }
    });
    expect(peakHeight).toBeGreaterThan(mirror.height);
    expect(peakHeight - mirror.height).toBeLessThan((mirror.height - s1.height) * 0.08);
    expect(peakMs).toBeGreaterThanOrEqual(310);
    expect(peakMs).toBeLessThanOrEqual(385);

    // Kiln choreography: old screen darkens early, glass warms mid-flight, new screen wakes up after cooling begins.
    const early = frames[Math.floor(80 / 16)]!;
    const mid = frames[Math.floor(190 / 16)]!;
    const waking = frames[Math.floor(480 / 16)]!;
    expect(early.oldScreenOpacity).toBeLessThan(0.5);
    expect(mid.heat).toBeGreaterThan(0.3);
    expect(mid.newScreenOpacity).toBe(0);
    expect(waking.newScreenOpacity).toBeGreaterThan(0.3);
    expect(waking.heat).toBeLessThan(mid.heat);

    // Nothing changes at rest after settling.
    const afterRest = engine.step(16);
    expect(afterRest).toEqual(last);
  });

  it('retargets cleanly midway without jumping, queuing, or lagging behind the new selection', () => {
    const engine = new DeviceMorphEngine(s1);
    engine.retarget(mirror);

    // Advance ~144 ms midway from wide S1 to tall Mirror
    let mid!: MorphFrame;
    for (let i = 0; i < 9; i++) mid = engine.step(16);
    expect(mid.width).toBeLessThan(s1.width - 20);
    expect(mid.width).toBeGreaterThan(mirror.width + 20);
    expect(mid.height).toBeGreaterThan(s1.height + 15);
    expect(mid.height).toBeLessThan(mirror.height - 15);

    // Retarget immediately to square Shelly X1i
    const retargeted = engine.retarget(square);
    // Live shape is preserved with zero jump!
    expect(retargeted.activeId).toBe(square.id);
    expect(retargeted.width).toBeCloseTo(mid.width, 1);
    expect(retargeted.height).toBeCloseTo(mid.height, 1);
    expect(retargeted.settled).toBe(false);

    // Rapid second retarget 64 ms later (simulating arrow-key scrubbing) to Shelly XL (with side buttons)
    let afterBurst!: MorphFrame;
    for (let i = 0; i < 4; i++) afterBurst = engine.step(16);
    const burst = engine.retarget(xl);
    expect(burst.activeId).toBe(xl.id);
    expect(burst.width).toBeCloseTo(afterBurst.width, 1);
    expect(burst.height).toBeCloseTo(afterBurst.height, 1);

    const { frames } = runToSettle(engine, 16);
    for (const [i, f] of frames.entries()) assertGeometryValid(f, `retarget frame ${i}`);
    const end = frames.at(-1)!;
    expect(end.settled).toBe(true);
    expect(end.width).toBe(xl.width);
    expect(end.height).toBe(xl.height);
    expect(end.bezelRight).toBe(xl.bezelRight);
    expect(end.buttonPresence).toBe(1);
    expect(end.buttons).toEqual(xl.buttons);
  });

  it.each([
    ['square to wide', square, s1],
    ['wide to mirror', s1, mirror],
    ['mirror to square', mirror, square],
    ['upright to wide with buttons', upright, xl],
    ['buttons to rounded tablet', xl, tablet],
    ['tablet to mirror', tablet, mirror],
  ])('keeps every intermediate frame valid for %s (and under 4x CPU slowdown 64ms steps)', (label, a, b) => {
    for (const dt of [16, 64]) {
      const engine = new DeviceMorphEngine(a);
      engine.retarget(b);
      const { frames } = runToSettle(engine, dt);
      expect(frames.at(-1)!.settled, `${label} dt=${dt}`).toBe(true);
      for (const [i, f] of frames.entries()) assertGeometryValid(f, `${label} dt=${dt} #${i}`);
      expect(frames.at(-1)!.width).toBe(b.width);
      expect(frames.at(-1)!.height).toBe(b.height);
      expect(frames.at(-1)!.slitWidth).toBe(b.slitWidth);
    }
  });

  it('reduced motion: snaps geometry immediately with zero movement and performs only a short crossfade', () => {
    const engine = new DeviceMorphEngine(s1);
    const first = engine.retarget(mirror, true);
    expect(first.width).toBe(mirror.width);
    expect(first.height).toBe(mirror.height);
    expect(first.radius).toBe(mirror.radius);
    expect(first.slitWidth).toBe(mirror.slitWidth);
    expect(first.heat).toBe(0);
    expect(first.lampBoost).toBe(0);
    expect(first.outgoingId).toBe(s1.id);
    expect(first.newScreenOpacity).toBe(0);

    const { frames, totalMs } = runToSettle(engine, 16);
    expect(totalMs).toBeLessThanOrEqual(200);
    for (const f of frames) {
      expect(f.width).toBe(mirror.width);
      expect(f.height).toBe(mirror.height);
      expect(f.heat).toBe(0);
      expect(f.lampBoost).toBe(0);
    }
    const end = frames.at(-1)!;
    expect(end.settled).toBe(true);
    expect(end.oldScreenOpacity).toBe(0);
    expect(end.newScreenOpacity).toBe(1);
    expect(end.outgoingId).toBeNull();
  });

  it('produces valid compact and desktop poses for every frame in the catalog', () => {
    for (const bounds of [DESKTOP_STAGE, COMPACT_STAGE]) {
      for (const f of FRAMES) {
        const pose = poseFromModel(f.id, f.model, bounds);
        const engine = new DeviceMorphEngine(pose);
        assertGeometryValid(engine.snapshot(), `${f.id} ${bounds === COMPACT_STAGE ? 'compact' : 'desktop'}`);
      }
    }
  });
});
