'use client';
import type { FrameDesign } from '@glassworks/frame-card';
import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { RENDERS } from '../frames/catalog';
import {
  COMPACT_STAGE,
  DESKTOP_STAGE,
  DeviceMorphEngine,
  poseFromModel,
  type ButtonSpec,
  type MorphFrame,
} from './deviceMorph';
import s from './DeviceMorphStage.module.css';

function prefersReducedMotion(): boolean {
  return typeof window !== 'undefined'
    && typeof window.matchMedia === 'function'
    && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
}

export interface DeviceMorphStageProps {
  /** Currently selected device (when undefined, the lamp turns off and the last silhouette dims). */
  design?: FrameDesign;
  /** Compact phone layout sizing. */
  compact?: boolean;
  /** Accessible label for the hardware preview. */
  label?: string;
}

export function DeviceMorphStage({ design, compact = false, label }: DeviceMorphStageProps) {
  const bounds = compact ? COMPACT_STAGE : DESKTOP_STAGE;
  const off = !design;

  // Keep the last valid design when search has 0 matches so the dimmed hardware stays put without jumping.
  const lastDesignRef = useRef<FrameDesign | undefined>(design);
  if (design) lastDesignRef.current = design;
  const shown = design ?? lastDesignRef.current;

  const targetPose = useMemo(
    () => (shown ? poseFromModel(shown.id, shown.model, bounds) : null),
    [shown, bounds],
  );

  const engineRef = useRef<DeviceMorphEngine | null>(null);
  if (targetPose && !engineRef.current) {
    engineRef.current = new DeviceMorphEngine(targetPose);
  }

  const prevIdRef = useRef<string | undefined>(shown?.id);
  const prevCompactRef = useRef<boolean>(compact);

  // React state only for mounting/unmounting the outgoing screen & button slots when a transition starts/ends.
  const [outgoingId, setOutgoingId] = useState<string | null>(null);
  const [renderButtons, setRenderButtons] = useState<readonly ButtonSpec[]>(() => targetPose?.buttons ?? []);

  // Direct DOM refs updated inside rAF with zero React re-renders per frame.
  const lampRef = useRef<HTMLDivElement | null>(null);
  const bodyRef = useRef<HTMLDivElement | null>(null);
  const silveredRef = useRef<HTMLDivElement | null>(null);
  const lightFaceRef = useRef<HTMLDivElement | null>(null);
  const heatRef = useRef<HTMLDivElement | null>(null);
  const screenRef = useRef<HTMLDivElement | null>(null);
  const oldImgRef = useRef<HTMLImageElement | null>(null);
  const newImgRef = useRef<HTMLImageElement | null>(null);
  const btnRefs = useRef<(HTMLSpanElement | null)[]>([]);
  const rafRef = useRef<number>(0);

  const applyFrame = (f: MorphFrame) => {
    const body = bodyRef.current;
    if (body) {
      body.style.width = `${f.width}px`;
      body.style.height = `${f.height}px`;
      body.style.borderRadius = `${f.radius}px`;
    }
    const silvered = silveredRef.current;
    if (silvered) silvered.style.opacity = String(f.silvered);

    const lightFace = lightFaceRef.current;
    if (lightFace) lightFace.style.opacity = String(f.faceLight);

    const heat = heatRef.current;
    if (heat) heat.style.opacity = String(f.heat);

    const screen = screenRef.current;
    if (screen) {
      screen.style.top = `${f.bezelTop}px`;
      screen.style.right = `${f.bezelRight}px`;
      screen.style.bottom = `${f.bezelBottom}px`;
      screen.style.left = `${f.bezelLeft}px`;
      screen.style.borderRadius = `${f.screenRadius}px`;
      if (s.silveredScreen) screen.classList.toggle(s.silveredScreen, f.silvered > 0.5);
    }

    const oldImg = oldImgRef.current;
    if (oldImg) oldImg.style.opacity = String(f.oldScreenOpacity);

    const newImg = newImgRef.current;
    if (newImg) {
      const silveredDim = f.silvered > 0.5 ? 0.92 : 1;
      newImg.style.opacity = String(f.newScreenOpacity * silveredDim);
    }

    const lamp = lampRef.current;
    if (lamp) {
      lamp.style.setProperty('--sl', `${f.slitWidth}px`);
      lamp.style.setProperty('--h', String(Math.min(1.18, 1 + f.lampBoost)));
      const baseGw = compact ? 520 : 720;
      const gw = Math.round(baseGw + (f.width - (compact ? 160 : 220)) * 0.55);
      lamp.style.setProperty('--gw', `${gw}px`);
    }

    f.buttons.forEach((b, i) => {
      const el = btnRefs.current[i];
      if (!el) return;
      const availW = Math.max(0, f.bezelRight - b.right - 2);
      const w = Math.min(b.width, availW);
      el.style.right = `${b.right}px`;
      el.style.top = `${b.topFrac * f.height}px`;
      el.style.height = `${b.heightFrac * f.height}px`;
      el.style.width = `${w}px`;
      el.style.borderRadius = `${b.radius}px`;
      const vis = w > 2 ? Math.max(0, Math.min(1, (f.buttonPresence - 0.12) / 0.8)) : 0;
      el.style.opacity = String(vis);
    });
  };

  // Paint initial pose synchronously before browser paint so SSR/hydration has zero flash.
  useLayoutEffect(() => {
    const engine = engineRef.current;
    if (!engine || !targetPose) return;

    const resized = prevCompactRef.current !== compact;
    const changed = prevIdRef.current !== targetPose.id;
    prevCompactRef.current = compact;
    prevIdRef.current = targetPose.id;

    if (resized && !changed) {
      cancelAnimationFrame(rafRef.current);
      const snap = engine.snap(targetPose);
      setOutgoingId(null);
      setRenderButtons(snap.buttons);
      applyFrame(snap);
      return;
    }

    if (!changed) {
      applyFrame(engine.snapshot());
      return;
    }

    // Retarget from current live geometry & velocity — never jumps or queues.
    const reduced = prefersReducedMotion();
    const first = engine.retarget(targetPose, reduced);
    setOutgoingId(first.outgoingId);
    setRenderButtons(first.buttons);
    applyFrame(first);

    cancelAnimationFrame(rafRef.current);
    if (first.settled) return;

    let lastTime = performance.now();
    const tick = (now: number) => {
      const dt = now - lastTime;
      lastTime = now;
      const frame = engine.step(dt);
      applyFrame(frame);
      if (frame.settled) {
        setOutgoingId(null);
        setRenderButtons(frame.buttons);
        rafRef.current = 0;
        return;
      }
      rafRef.current = requestAnimationFrame(tick);
    };
    rafRef.current = requestAnimationFrame(tick);
  }, [targetPose, compact]);

  // Ensure buttons ref syncs when renderButtons array changes.
  useEffect(() => {
    const engine = engineRef.current;
    if (engine) applyFrame(engine.snapshot());
  }, [renderButtons, outgoingId]);

  useEffect(() => () => cancelAnimationFrame(rafRef.current), []);

  if (!shown || !targetPose) return null;

  const initialFrame = engineRef.current ? engineRef.current.snapshot() : null;
  const initW = initialFrame?.width ?? targetPose.width;
  const initH = initialFrame?.height ?? targetPose.height;
  const initR = initialFrame?.radius ?? targetPose.radius;
  const initSl = initialFrame?.slitWidth ?? targetPose.slitWidth;
  const activeScreen = RENDERS[shown.id];
  const outgoingScreen = outgoingId ? RENDERS[outgoingId] : undefined;

  return (
    <div
      className={`${s.stage} ${compact ? s.compact : ''} ${off ? s.dimmed : ''}`}
      role="img"
      aria-label={label ?? shown.name}
      data-morph-device={shown.id}
    >
      <div className={s.hairline} aria-hidden="true" />
      <div className={s.lampWrap} aria-hidden="true">
        <div
          ref={lampRef}
          className={`uplight-lamp ${s.lampPos} ${off ? 'off' : ''}`}
          style={{ ['--sl' as string]: `${initSl}px` }}
        />
      </div>

      <div
        ref={bodyRef}
        className={s.body}
        style={{ width: `${initW}px`, height: `${initH}px`, borderRadius: `${initR}px` }}
        aria-hidden="true"
      >
        <div ref={silveredRef} className={s.silvered} style={{ opacity: initialFrame?.silvered ?? targetPose.silvered }} />
        <div ref={lightFaceRef} className={s.lightFace} style={{ opacity: initialFrame?.faceLight ?? targetPose.faceLight }} />

        <div
          ref={screenRef}
          className={`${s.screen} ${(initialFrame?.silvered ?? targetPose.silvered) > 0.5 ? s.silveredScreen : ''}`}
          style={{
            top: `${initialFrame?.bezelTop ?? targetPose.bezelTop}px`,
            right: `${initialFrame?.bezelRight ?? targetPose.bezelRight}px`,
            bottom: `${initialFrame?.bezelBottom ?? targetPose.bezelBottom}px`,
            left: `${initialFrame?.bezelLeft ?? targetPose.bezelLeft}px`,
            borderRadius: `${initialFrame?.screenRadius ?? targetPose.screenRadius}px`,
          }}
        >
          {outgoingScreen && (
            <img
              ref={oldImgRef}
              className={s.render}
              src={outgoingScreen}
              alt=""
              style={{ opacity: initialFrame?.oldScreenOpacity ?? 0 }}
            />
          )}
          {activeScreen && (
            <img
              ref={newImgRef}
              className={s.render}
              src={activeScreen}
              alt=""
              loading="eager"
              fetchPriority="high"
              style={{
                opacity: (initialFrame?.newScreenOpacity ?? 1)
                  * ((initialFrame?.silvered ?? targetPose.silvered) > 0.5 ? 0.92 : 1),
              }}
            />
          )}
        </div>

        {renderButtons.map((b, i) => (
          <span
            key={i}
            ref={(el) => { btnRefs.current[i] = el; }}
            className={s.btnPart}
            style={{
              right: `${b.right}px`,
              top: `${b.topFrac * initH}px`,
              height: `${b.heightFrac * initH}px`,
              width: `${b.width}px`,
              borderRadius: `${b.radius}px`,
              opacity: initialFrame?.buttonPresence ?? targetPose.buttonPresence,
            }}
          >
            {b.dots.map(([dx, dy], j) => (
              <span key={j} className={s.btnDot} style={{ left: `${dx * 100}%`, top: `${dy * 100}%` }} />
            ))}
          </span>
        ))}

        <div className={s.sheen} />
        <div ref={heatRef} className={s.heatEdge} style={{ opacity: initialFrame?.heat ?? 0 }} />
      </div>
    </div>
  );
}
