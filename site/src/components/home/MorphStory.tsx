"use client";

import Image from "next/image";
import Link from "next/link";
import { type CSSProperties, type RefObject, useEffect, useMemo, useRef, useState } from "react";
import { DeviceModel, geometry, type FrameDesign, type FrameModel, type View } from "@glassworks/frame-card";
import { links } from "@/lib/links";
import { VitroDemo } from "./VitroDemo";
import { DownloadGlyph, GitHubGlyph, MusicGlyph, RadioGlyph, SensorGlyph } from "../Glyphs";
import { useLang, useT } from "@/i18n/client";
import { linkIn } from "@/i18n/langs";
import { decimal } from "@/i18n/numbers";
import { lines, rich } from "@/i18n/rich";
import s from "./MorphStory.module.css";
import { blendModels, blendViews } from "./storyBlend";
import { WIDE_DISPLAY } from "./storyModels";

// Each scene pairs an interactive Home Assistant dashboard with a device model.
type ShapeId = "wall" | "tablet" | "mirror" | "kitchen";
const beats = ["vitro", "voice", "alerts", "presence", "timers", "shards"] as const;
type Beat = typeof beats[number];
const tabletIndex = beats.indexOf("timers");
type AssistPhase = "listening" | "thinking" | "speaking";
/** Spark's run, as the demo steps through it: it listens, thinks, then speaks the reply, and starts over */
const nextAssistPhase = (p: AssistPhase): AssistPhase => (p === "listening" ? "thinking" : p === "thinking" ? "speaking" : "listening");

const DESKTOP_W: Record<ShapeId, number> = {
  wall: 500, tablet: 446, mirror: 144, kitchen: 440,
};

/* the phone layout's bodies: px wide, before they shrink to fit a narrow screen */
const MOBILE_W: Record<ShapeId, number> = {
  wall: 336,
  tablet: 330,
  mirror: 105,
  kitchen: 336,
};


const clamp = (v: number, a = 0, b = 1) => Math.min(b, Math.max(a, v));
type StoryModel = { id: string; label: string; model: FrameModel; aspect: number; view: View };

function stageWidth(sm: StoryModel, width: number) {
  return width * 100 / parseFloat(geometry(sm.model, sm.aspect, sm.view).vars["--wp"] ?? "100");
}

function Backdrop({ scene }: { scene: "sunset" | "moonlight" | "neighborhood" }) {
  // Next Image calls onLoad after decode, even for a cached preload. Starting
  // the fade at markup time can spend the entire animation on an empty image.
  const [ready, setReady] = useState(false);
  return (
    <Image
      src={`/${scene}.webp`}
      alt=""
      fill
      unoptimized
      loading={scene === "sunset" ? "eager" : "lazy"}
      fetchPriority={scene === "sunset" ? "high" : "low"}
      className={s.backdrop}
      data-scene={scene}
      data-ready={ready || undefined}
      onLoad={() => { setReady(true); }}
    />
  );
}

// Keep animation frames inside the device. The dashboard and the rest of the page
// only change when the nearest chapter changes or someone uses a control.
function TouringDevice({ chapters, stops, onChapter, lifted, children, face, controls }: {
  chapters: RefObject<HTMLDivElement | null>;
  stops: { device: StoryModel; width: number }[];
  onChapter: (index: number) => void;
  lifted: boolean;
  children: React.ReactNode;
  face: React.ReactNode;
  controls: React.ReactNode;
}) {
  const [position, setPosition] = useState(0);
  useEffect(() => {
    const column = chapters.current;
    if (!column) return;
    let frame = 0;
    let last = -1;
    const update = () => {
      frame = 0;
      const rect = column.getBoundingClientRect();
      if (!rect.height) return;
      const step = rect.height / stops.length;
      const offset = clamp(((window.innerHeight + 72) / 2 - rect.top) / step - 0.5, 0, stops.length - 1);
      const index = Math.floor(offset);
      // Leave a still interval around each chapter for the interactive demo.
      const t = clamp((offset - index - 0.24) / 0.52);
      const next = index + t * t * (3 - 2 * t);
      if (next === last) return;
      if (Math.round(next) !== Math.round(last)) {
        onChapter(Math.round(next));
      }
      last = next;
      setPosition(next);
    };
    const schedule = () => {
      if (!frame) frame = requestAnimationFrame(update);
    };
    const resize = new ResizeObserver(schedule);
    resize.observe(column);
    window.addEventListener("resize", schedule);
    window.addEventListener("scroll", schedule, { passive: true });
    update();
    return () => {
      resize.disconnect();
      cancelAnimationFrame(frame);
      window.removeEventListener("resize", schedule);
      window.removeEventListener("scroll", schedule);
    };
  }, [chapters, stops.length, onChapter]);

  // A tap changes the final stop without moving the story.
  const finalStop = stops.at(-1);
  if (!finalStop || stops.length < 2) throw new Error("The device tour needs at least two stops.");
  const { device, width } = finalStop;
  const [current, setCurrent] = useState({ device, width });
  const previous = useRef(current);
  useEffect(() => {
    const from = previous.current;
    if (from.device === device && from.width === width) return;
    let frame = 0;
    let start: number | undefined;
    const tick = (now: number) => {
      start ??= now;
      const t = 1 - (1 - clamp((now - start) / 420)) ** 3;
      const next = t === 1 ? { device, width } : {
        width: from.width + (width - from.width) * t,
        device: {
          ...device,
          model: blendModels(from.device.model, device.model, t),
          view: blendViews(from.device.view, device.view, t),
          aspect: from.device.aspect + (device.aspect - from.device.aspect) * t,
        },
      };
      previous.current = next;
      setCurrent(next);
      if (t < 1) frame = requestAnimationFrame(tick);
    };
    frame = requestAnimationFrame(tick);
    return () => { cancelAnimationFrame(frame); };
  }, [device, width]);
  const index = Math.floor(position);
  const t = position - index;
  const stop = (i: number) => i >= stops.length - 1 ? current : stops.at(i) ?? current;
  const from = stop(index);
  const to = stop(index + 1);
  const a = from.device;
  const b = to.device;
  const bodyWidth = from.width + (to.width - from.width) * t;
  // Models use real millimeters. Weight the blend by their on-page scale so
  // a two-meter mirror doesn't reach its full height halfway through the turn.
  const scaleA = from.width / a.model.body.width;
  const scaleB = to.width / b.model.body.width;
  const mix = t * scaleB / ((1 - t) * scaleA + t * scaleB);
  const sm = t === 0 ? a : {
    ...a,
    model: blendModels(a.model, b.model, mix),
    aspect: a.aspect + (b.aspect - a.aspect) * t,
    view: blendViews(a.view, b.view, t),
  };
  const tablet = Math.round(position) === tabletIndex;
  const proximity = Math.abs(position - Math.round(position));
  return (
    <>
      <div className={s.arch} aria-hidden="true">
        <div className={s.skyline} style={{ transform: `translateX(calc(${position / (stops.length - 1)} * (100cqw - 100%)))` }}>
          <Backdrop scene="neighborhood" />
        </div>
      </div>
      <div className={s.canvas} data-turning={proximity >= 1 / 3 || undefined} style={{ "--detail": clamp(1 - proximity * 3) } as CSSProperties}>
        <div
          className={s.beatModel}
          style={{
            width: stageWidth(sm, bodyWidth),
            translate: `0 ${-50 * Math.max(0, 1 - Math.abs(position - tabletIndex))}px`,
            "--story-undock": tablet && lifted ? 1 : 0,
          } as CSSProperties}
        >
          <DeviceModel id="home-tour" model={sm.model} label={t < 0.5 ? a.label : b.label} aspect={sm.aspect} view={sm.view} face={face}>
            {children}
          </DeviceModel>
        </div>
        {controls}
      </div>
    </>
  );
}

function formatTimer(totalSec: number) {
  const m = Math.floor(totalSec / 60);
  const sec = totalSec % 60;
  return `${m}:${String(sec).padStart(2, "0")}`;
}

export function MorphStory({
  androidDownload,
  benchmark,
  frames,
  blueprints,
}: {
  androidDownload: string;
  benchmark: { frame: string; web: string; vitro: string; webMs: number; vitroMs: number; speedup: string; memorySaved: number };
  /** the frames whose models the story draws: the S1, the Mirror and the Pixel Tablet */
  frames: { s1: FrameDesign; mirror: FrameDesign; tablet: FrameDesign };
  blueprints: readonly string[];
}) {
  const t = useT();
  const lang = useLang();
  const at = (href: string) => linkIn(lang, href);
  const chapters = useRef<HTMLDivElement>(null);
  const assistRef = useRef<HTMLDivElement>(null);
  const timerRef = useRef<HTMLDivElement>(null);
  const [active, setActive] = useState(0);
  const [mounted, setMounted] = useState(false);
  const [compact, setCompact] = useState(true);
  const [reducedMotion, setReducedMotion] = useState(false);
  const [assistInView, setAssistInView] = useState(false);
  const [timerInView, setTimerInView] = useState(false);
  // the two official shards on the panel: Photos while it's idle, then a call on Intercom
  const [call, setCall] = useState<"none" | "ringing" | "answered">("none");
  const photosRef = useRef<HTMLButtonElement>(null);
  // the window's width, for the phone layout's models
  const [vw, setVw] = useState(390);

  // Interactive Home Assistant entities (persist live across every shape)
  const [kitchenOn, setKitchenOn] = useState(true);
  const [livingOn, setLivingOn] = useState(false);
  const [sendspinOn, setSendspinOn] = useState(true);
  const [temp, setTemp] = useState(70);
  const [doorLocked, setDoorLocked] = useState(true);

  // Real Assist Voice Overlay phase cycle (Thinking -> Speaking -> Done)
  const [assistPhase, setAssistPhase] = useState<AssistPhase>("listening");

  // Real NotificationOverlay card dismissed/collapsed state
  const [notifDismissed, setNotifDismissed] = useState(false);
  // the control that takes focus when the focused one goes with the card (Close or Dismiss) or the pill (Show)
  const notifFocus = useRef<string | null>(null);
  const showNotif = (shown: boolean, e: React.MouseEvent<HTMLElement>) => {
    if (e.currentTarget === document.activeElement) notifFocus.current = shown ? "notif-close" : "notif-show";
    setNotifDismissed(!shown);
  };
  useEffect(() => {
    const ctl = notifFocus.current;
    if (!ctl) return;
    notifFocus.current = null;
    document.querySelector<HTMLElement>(`[data-story-ctl="${ctl}"]`)?.focus();
  }, [notifDismissed]);

  // Studio Mirror presence collapse — tap to toggle
  const [mirrorPresent, setMirrorPresent] = useState(false);

  // Real TimerDock + RingView live countdown (Pasta 4:12)
  const [timerSec, setTimerSec] = useState(252);
  const [timerPaused, setTimerPaused] = useState(false);

  useEffect(() => {
    const mqNarrow = window.matchMedia("(max-width: 900px)");
    const mqShort = window.matchMedia("(max-height: 620px)");
    const mqReduce = window.matchMedia("(prefers-reduced-motion: reduce)");
    const syncCompact = () => {
      setVw(window.innerWidth);
      setCompact(mqNarrow.matches || mqShort.matches || mqReduce.matches);
      setReducedMotion(mqReduce.matches);
      setMounted(true);
    };
    syncCompact();
    window.addEventListener("resize", syncCompact);
    mqNarrow.addEventListener("change", syncCompact);
    mqShort.addEventListener("change", syncCompact);
    mqReduce.addEventListener("change", syncCompact);
    return () => {
      window.removeEventListener("resize", syncCompact);
      mqNarrow.removeEventListener("change", syncCompact);
      mqShort.removeEventListener("change", syncCompact);
      mqReduce.removeEventListener("change", syncCompact);
    };
  }, []);

  useEffect(() => {
    if (!mounted || typeof IntersectionObserver === "undefined") return;
    const assistEl = assistRef.current;
    const timerEl = timerRef.current;
    const obs = new IntersectionObserver(
      (entries) => {
        for (const entry of entries) {
          if (entry.target === assistEl) setAssistInView(entry.isIntersecting);
          if (entry.target === timerEl) setTimerInView(entry.isIntersecting);
        }
      },
      { threshold: 0.15 },
    );
    if (assistEl) obs.observe(assistEl);
    if (timerEl) obs.observe(timerEl);
    return () => obs.disconnect();
  }, [compact, mounted]);

  const models = useMemo<Record<ShapeId, StoryModel>>(() => ({
    wall: { id: "s1", label: t("story.model.wall", { name: frames.s1.name }), model: frames.s1.model, aspect: 2, view: { rx: 6, ry: -16 } },
    kitchen: { id: "wide", label: t("story.model.wide"), model: WIDE_DISPLAY, aspect: 1.8, view: { rx: 9, ry: 18 } },
    mirror: { id: "mirror", label: t("story.model.mirror", { name: frames.mirror.name }), model: frames.mirror.model, aspect: 0.45, view: { rx: 3, ry: 16 } },
    tablet: { id: "tablet", label: t("story.model.tablet", { name: frames.tablet.name }), model: frames.tablet.model, aspect: 1.6, view: { rx: 9, ry: -18 } },
  }), [frames, t]);

  const assistVisible = assistInView && (compact || beats[active] === "voice");
  const [assistShown, setAssistShown] = useState(assistVisible);
  if (assistShown !== assistVisible) {
    setAssistShown(assistVisible);
    if (!assistVisible) setAssistPhase("listening");
  }
  useEffect(() => {
    if (!assistVisible || reducedMotion || assistPhase === "speaking") return;
    const ms = 2400;
    const id = window.setTimeout(() => setAssistPhase(nextAssistPhase), ms);
    return () => window.clearTimeout(id);
  }, [assistVisible, assistPhase, reducedMotion]);

  const toggleMirrorPresence = () => {
    setMirrorPresent((present) => !present);
  };

  // Tick real TimerDock RingView live while the timer beat is in view
  const timerVisible = timerInView && (compact || beats[active] === "timers");
  useEffect(() => {
    if (!timerVisible || timerPaused) return;
    const id = window.setInterval(() => {
      setTimerSec((prev) => (prev > 1 ? prev - 1 : 252));
    }, 1000);
    return () => window.clearInterval(id);
  }, [timerVisible, timerPaused]);

  const [tabletLifted, setTabletLifted] = useState(false);

  const activeLightsCount = (kitchenOn ? 2 : 0) + (livingOn ? 1 : 0);
  const haHeatRatio = clamp((temp - 60) / 20);
  const haHeating = temp >= 68;
  const timerFraction = clamp(timerSec / 300, 0.02, 1);
  const ringCircumference = 2 * Math.PI * 36.5;

  /*
   * ONE live, responsive Home Assistant Lovelace Sections dashboard powered by
   * CSS Grid + @container size queries so actual HA cards reflow as the glass morphs.
   */
  const renderLiveLovelace = (
    shape: ShapeId,
    highlightSendspin = false,
    collapsed = false,
    isInert = false,
    idScope = "d",
  ) => {
    return (
      <div
        className={`${s.haRoot} ${collapsed ? s.haRootCollapsed : ""}`}
        data-shape={shape}
        data-sendspin={highlightSendspin || undefined}
        inert={isInert || undefined}
      >
        {/* Top Home Assistant Badges / Chips Bar */}
        <div className={s.haBadges}>
          <span className={s.haBadge}>
            <span className={`${s.haBadgeDot} ${s.dotAmber}`} aria-hidden="true" />
            71°F
          </span>
          <span className={s.haBadge}>
            <span className={`${s.haBadgeDot} ${activeLightsCount > 0 ? s.dotAmber : s.dotMuted}`} aria-hidden="true" />
            {t("story.ha.lights", { count: activeLightsCount })}
          </span>
          <span className={s.haBadge}>
            <span className={`${s.haBadgeDot} ${doorLocked ? s.dotGreen : s.dotOrange}`} aria-hidden="true" />
            {doorLocked ? t("story.ha.locked") : t("story.ha.unlocked")}
          </span>
          <span className={`${s.haBadge} ${s.haBadgeExtra}`}>
            <span className={`${s.haBadgeDot} ${s.dotBlue}`} aria-hidden="true" />
            {highlightSendspin ? "Sendspin" : t("story.ha.armed")}
          </span>
        </div>

        {/* Live Responsive HA Sections Grid */}
        <div className={s.haGrid}>
          {/* Weather & Clock Card */}
          <div className={`${s.haCard} ${s.haWeatherCard}`}>
            <div className={s.haWeatherLeft}>
              <span className={s.haClock}>19:40</span>
              <span className={s.haWeatherCond}>71°F · {t("story.ha.clear")}</span>
            </div>
            <div className={s.haWeatherRight}>
              <span className={s.haSunIcon} aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round">
                  <circle cx="12" cy="12" r="4" fill="#ffc107" stroke="#ffc107" />
                  <path
                    d="M12 3v2M12 19v2M3 12h2M19 12h2M5.6 5.6 7 7M17 17l1.4 1.4M5.6 18.4 7 17M17 7l1.4-1.4"
                    stroke="#ffc107"
                  />
                </svg>
              </span>
              <span className={s.haHiLo}>H:74° L:61°</span>
            </div>
          </div>

          {/* Authentic HA Thermostat / Climate Dial Card */}
          <div className={`${s.haCard} ${s.haClimateCard}`}>
            <div className={s.haClimateHead}>
              <span className={s.haCardTitle}>{t("story.ha.living")}</span>
              <span className={`${s.haModePill} ${haHeating ? s.haModeHeat : s.haModeCool}`}>
                {haHeating ? t("story.ha.heating") : t("story.ha.cooling")}
              </span>
            </div>

            <div className={s.haDialStage}>
              <svg viewBox="0 0 110 110" className={s.haDialSvg} aria-hidden="true">
                <circle
                  cx="55"
                  cy="55"
                  r="43"
                  className={s.haDialTrack}
                  strokeDasharray="202 68"
                  strokeDashoffset="-34"
                />
                <circle
                  cx="55"
                  cy="55"
                  r="43"
                  className={haHeating ? s.haDialHeat : s.haDialCool}
                  strokeDasharray={`${(202 * haHeatRatio).toFixed(1)} 270`}
                  strokeDashoffset="-34"
                />
              </svg>
              <div className={s.haDialCenter}>
                <span className={s.haDialTemp}>{temp}°</span>
                <span className={s.haDialSub}>{t("story.ha.inside", { temp: "69°" })}</span>
              </div>
            </div>

            <div className={s.haDialControls}>
              <button
                type="button"
                className={s.haStepBtn}
                data-story-ctl="temp-down"
                onClick={() => { setTemp((deg) => Math.max(60, deg - 1)); }}
                aria-label={t("story.ha.down")}
              >
                −
              </button>
              <span className={s.haDialTarget}>{t("story.ha.target")}</span>
              <button
                type="button"
                className={s.haStepBtn}
                data-story-ctl="temp-up"
                onClick={() => { setTemp((deg) => Math.min(80, deg + 1)); }}
                aria-label={t("story.ha.up")}
              >
                +
              </button>
            </div>
          </div>

          {/* Interactive HA Tile Card: Kitchen Lights with brightness slider */}
          <button
            type="button"
            className={`${s.haCard} ${s.haTile} ${s.haKitchenTile} ${kitchenOn ? s.haTileAmber : ""}`}
            onClick={() => setKitchenOn((v) => !v)}
            aria-pressed={kitchenOn}
          >
            <div className={s.haTileRow}>
              <span className={`${s.haCircle} ${kitchenOn ? s.haCircleAmber : s.haCircleOff}`} aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.9" strokeLinecap="round" strokeLinejoin="round">
                  <path d="M9 18h6M10 21h4M12 3a6 6 0 0 0-4 10.5c.8.7 1.2 1.5 1.3 2.5h5.4c.1-1 .5-1.8 1.3-2.5A6 6 0 0 0 12 3Z" />
                </svg>
              </span>
              <span className={s.haTileMeta}>
                <b>{t("story.ha.kitchen")}</b>
                <small>{kitchenOn ? "80%" : t("story.ha.off")}</small>
              </span>
            </div>
            <span className={s.haSlider} aria-hidden="true">
              <span className={s.haSliderFillAmber} style={{ width: kitchenOn ? "80%" : "0%" }} />
            </span>
          </button>

          {/* Interactive HA Tile Card: Living Room Lights */}
          <button
            type="button"
            className={`${s.haCard} ${s.haTile} ${s.haLivingTile} ${livingOn ? s.haTileAmber : ""}`}
            onClick={() => setLivingOn((v) => !v)}
            aria-pressed={livingOn}
          >
            <div className={s.haTileRow}>
              <span className={`${s.haCircle} ${livingOn ? s.haCircleAmber : s.haCircleOff}`} aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.9" strokeLinecap="round" strokeLinejoin="round">
                  <path d="M8 5h8l2 7H6l2-7ZM12 12v8M9 20h6" />
                </svg>
              </span>
              <span className={s.haTileMeta}>
                <b>{t("story.ha.living")}</b>
                <small>{livingOn ? "55%" : t("story.ha.off")}</small>
              </span>
            </div>
            <span className={s.haSlider} aria-hidden="true">
              <span className={s.haSliderFillAmber} style={{ width: livingOn ? "55%" : "0%" }} />
            </span>
          </button>

          {/* Interactive HA Tile Card: Front Door Lock */}
          <button
            type="button"
            className={`${s.haCard} ${s.haTile} ${s.haLockTile}`}
            onClick={() => setDoorLocked((l) => !l)}
            aria-pressed={!doorLocked}
          >
            <div className={s.haTileRow}>
              <span className={`${s.haCircle} ${doorLocked ? s.haCircleGreen : s.haCircleOrange}`} aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.9" strokeLinecap="round" strokeLinejoin="round">
                  <rect x="5" y="11" width="14" height="10" rx="2" />
                  <path d={doorLocked ? "M8 11V7a4 4 0 0 1 8 0v4" : "M8 11V7a4 4 0 0 1 7.6-1.6"} />
                </svg>
              </span>
              <span className={s.haTileMeta}>
                <b>{t("story.ha.door")}</b>
                <small>{doorLocked ? t("story.ha.locked") : t("story.ha.unlocked")}</small>
              </span>
            </div>
          </button>

          {/* Interactive HA Tile Card: Sendspin Audio (highlighted on Kitchen/Bedside) */}
          <button
            type="button"
            className={`${s.haCard} ${s.haTile} ${s.haMediaTile} ${highlightSendspin && sendspinOn ? s.haTileBlue : ""}`}
            onClick={() => setSendspinOn((v) => !v)}
            aria-pressed={sendspinOn}
          >
            <div className={s.haTileRow}>
              <span className={`${s.haCircle} ${sendspinOn ? s.haCircleBlue : s.haCircleOff}`} aria-hidden="true">
                <MusicGlyph />
              </span>
              <span className={s.haTileMeta}>
                <b>Sendspin</b>
                <small>{sendspinOn ? t("story.ha.playing") : t("story.ha.paused")}</small>
              </span>
            </div>
          </button>

          {/* HA Energy Sparkline Card */}
          <div className={`${s.haCard} ${s.haSparkCard}`}>
            <div className={s.haSparkHead}>
              <span className={s.haSparkLabel}>{t("story.ha.power")}</span>
              <b className={s.haSparkVal}>{decimal(lang, "1.4 kW")}</b>
            </div>
            <svg viewBox="0 0 180 42" className={s.haSparkSvg} preserveAspectRatio="none" aria-hidden="true">
              <defs>
                <linearGradient id={`ha-spark-${idScope}-${shape}-${highlightSendspin ? "s" : "n"}`} x1="0" y1="0" x2="0" y2="1">
                  <stop offset="0" stopColor="#03a9f4" stopOpacity="0.32" />
                  <stop offset="1" stopColor="#03a9f4" stopOpacity="0" />
                </linearGradient>
              </defs>
              <path
                d="M0 32 L20 28 L42 30 L64 20 L86 23 L108 14 L132 18 L156 10 L180 15 L180 42 L0 42 Z"
                fill={`url(#ha-spark-${idScope}-${shape}-${highlightSendspin ? "s" : "n"})`}
              />
              <path
                d="M0 32 L20 28 L42 30 L64 20 L86 23 L108 14 L132 18 L156 10 L180 15"
                fill="none"
                stroke="#03a9f4"
                strokeWidth="2"
                strokeLinecap="round"
                strokeLinejoin="round"
              />
            </svg>
          </div>

          {/* HA Front Porch Live Camera Card */}
          <div className={`${s.haCard} ${s.haCamCard}`}>
            <svg viewBox="0 0 220 96" className={s.haCamSvg} preserveAspectRatio="xMidYMid slice" aria-hidden="true">
              <rect width="220" height="96" fill="#131720" />
              <path d="M0 68 L220 68 L220 96 L0 96 Z" fill="#1a1f2d" />
              <path d="M64 68 L156 68 L184 96 L36 96 Z" fill="#232a3c" />
              <rect x="28" y="16" width="44" height="52" rx="3" fill="#191e2b" stroke="rgba(255,255,255,0.06)" />
              <rect x="148" y="16" width="44" height="52" rx="3" fill="#191e2b" stroke="rgba(255,255,255,0.06)" />
              <circle cx="110" cy="24" r="22" fill="#ffc107" fillOpacity="0.08" />
            </svg>
            <div className={s.haCamOverlay}>
              <span className={s.haCamBadge}>
                <span className={s.liveDot} />
                {t("story.ha.porch")}
              </span>
              <span className={s.haCamFps}>{t("story.ha.live")}</span>
            </div>
          </div>
        </div>
      </div>
    );
  };

  /* A beat's device as its 3D model (frame.json's, or storyModels.ts), with the live screen on it */
  const renderModel = (sm: StoryModel, id: string, shape: ShapeId, content: React.ReactNode, face?: React.ReactNode) => (
    <DeviceModel key={sm.id} id={id} model={sm.model} label={sm.label} aspect={sm.aspect} view={sm.view} face={face}>
      <div className={s.modelScreen} data-mirror={shape === "mirror" || undefined}>
        {content}
      </div>
    </DeviceModel>
  );

  /*
   * the Mirror's presence sensor in its forehead, on the model's front: it lights, and a ring ripples
   * out, when someone steps up. The lens fades in as the device becomes the Mirror; its place is the middle
   * of the frame above the screen, wherever that is on the body as it morphs
   */
  const renderMirrorSensor = (m: FrameModel) => {
    const lit = mirrorPresent;
    const top = ((m.screen.top ?? m.bezel) / 2 / m.body.height) * 100;
    return (
      <div className={s.mirrorSensor} aria-hidden="true" style={{ top: `${top.toFixed(2)}%` }}>
        <span className={`${s.sensorLens} ${lit ? s.sensorLensLit : ""}`} />
        {lit && <span className={s.sensorPulse} />}
      </div>
    );
  };

  /*
   * Assist as Spark, the edge glow (EdgeGlow.kt + EdgeGlowOverlay.kt). The dashboard stays in view under a
   * light dim; the theme's two lights (Glassworks: sky on the left, violet on the right) ignite at the mic in the middle
   * of the top edge and run both ways round the screen's edge to meet at the bottom. Listening, the mic glows with the
   * voice and ripples run along the top; thinking, the lights shuttle along the top and bottom edges; speaking, the edge
   * breathes calmly with the reply. A glass caption at the bottom shows what was heard and the reply. A tap moves on.
   */
  const renderRealVoiceOverlay = () => {
    const nextPhase = () => setAssistPhase(nextAssistPhase);

    // what the caption says, for a screen reader: a button's own text is not read, so it is announced here
    const said =
      assistPhase === "listening"
        ? t("story.voice.said.listening")
        : assistPhase === "thinking"
          ? t("story.voice.said.thinking")
          : t("story.voice.said.speaking");
    return (
      <>
        <div
          className={s.spark}
          data-playing={assistVisible || undefined}
          data-phase={assistPhase}
          style={{
            pointerEvents: "auto",
          }}
          data-story-ctl="voice-overlay"
          onClick={nextPhase}
          role="button"
          tabIndex={0}
          aria-label={t("story.voice.label")}
          onKeyDown={(e) => {
            if (e.key === "Enter" || e.key === " ") {
              e.preventDefault();
              nextPhase();
            }
          }}
        >
          <div className={s.sparkDim} aria-hidden="true" />
          {/* keyed by phase, so the lights ignite again when listening starts over */}
          <div key={assistPhase === "listening" ? "lit" : "on"} className={s.sparkRing} aria-hidden="true">
            <span className={s.sparkHaze} />
            <span className={s.sparkGlow} />
            <span className={s.sparkEdge} />
          </div>
          <span className={s.sparkMic} aria-hidden="true" />
          {assistPhase === "listening" && (
            <span className={s.sparkRipples} aria-hidden="true">
              <i />
              <i />
            </span>
          )}
          {assistPhase === "thinking" && (
            <span className={s.sparkShuttles} aria-hidden="true">
              <i />
              <i />
              <i />
              <i />
            </span>
          )}
          <div className={s.sparkCaption} aria-hidden="true">
            {assistPhase === "listening" && (
              <>
                <span className={`${s.sparkLabel} ${s.sparkLabelLit}`}>{t("story.voice.listening")}</span>
                <p className={`${s.sparkMain} ${s.sparkMuted}`}>{t("story.voice.help")}</p>
              </>
            )}
            {assistPhase === "thinking" && (
              <>
                <span className={`${s.sparkLabel} ${s.sparkFaint}`}>{t("story.voice.thinking")}</span>
                <p className={s.sparkMain}>{t("story.voice.heard")}</p>
              </>
            )}
            {assistPhase === "speaking" && (
              <>
                <span className={s.sparkHeard}>{t("story.voice.heard")}</span>
                <p className={s.sparkMain}>{t("story.voice.reply")}</p>
              </>
            )}
          </div>
        </div>
        <span className="visually-hidden" role="status">
          {said}
        </span>
      </>
    );
  };

  /*
   * Doorbell notification (NotificationOverlay.kt + Glass.kt)
   */
  const renderRealNotificationOverlay = () => {

    return (
      <div className={s.overlaySlot} style={{ pointerEvents: "none" }}>
        {!notifDismissed ? (
          <div
            className={s.gwNotifCard}
            style={{
              pointerEvents: "auto",
            }}
          >
            <div className={s.gwNotifHead}>
              <span className={s.gwNotifLabel}>{t("story.notif.head")}</span>
              <button
                type="button"
                className={s.gwNotifClose}
                data-story-ctl="notif-close"
                onClick={(e) => showNotif(false, e)}
                aria-label={t("story.notif.close")}
              >
                ×
              </button>
            </div>
            <div className={s.gwNotifTitle}>{t("story.ha.door")}</div>
            <div className={s.gwNotifBody}>
              {doorLocked ? t("story.notif.person") : t("story.notif.unlocked")}
            </div>
            <div className={s.gwNotifPic} aria-hidden="true">
              <svg viewBox="0 0 220 82" className={s.gwNotifPicSvg} preserveAspectRatio="xMidYMid slice">
                <rect width="220" height="82" fill="#12151f" />
                <path d="M0 56 L220 56 L220 82 L0 82 Z" fill="#181c28" />
                <path d="M68 56 L152 56 L178 82 L42 82 Z" fill="#212738" />
                <circle cx="110" cy="31" r="8" fill="#38bdf8" fillOpacity="0.32" stroke="#38bdf8" strokeOpacity="0.65" />
                <path d="M96 55 C96 43 124 43 124 55 Z" fill="#a78bfa" fillOpacity="0.28" stroke="#a78bfa" strokeOpacity="0.6" />
              </svg>
            </div>
            <div className={s.gwNotifActions}>
              <button
                type="button"
                className={`${s.gwPillBtn} ${!doorLocked ? s.gwPillBtnOk : ""}`}
                data-story-ctl="notif-lock"
                onClick={() => setDoorLocked((l) => !l)}
              >
                {doorLocked ? t("story.notif.unlock") : t("story.notif.lock")}
              </button>
              <button
                type="button"
                className={s.gwPillBtn}
                data-story-ctl="notif-dismiss"
                onClick={(e) => showNotif(false, e)}
              >
                {t("story.notif.dismiss")}
              </button>
            </div>
            <div className={s.gwTimeLeftTrack} aria-hidden="true">
              <div className={s.gwTimeLeftFill} />
            </div>
          </div>
        ) : (
          <button
            type="button"
            className={s.gwNotifPill}
            data-story-ctl="notif-show"
            style={{ pointerEvents: "auto" }}
            onClick={(e) => showNotif(true, e)}
          >
            <b>{t("story.notif.count")}</b>
            <span> · {t("story.notif.show")}</span>
          </button>
        )}
      </div>
    );
  };

  const renderMirrorPresenceOverlay = () => {
    const active = mirrorPresent;
    return (
      <button
        type="button"
        className={s.presenceLayer}
        onClick={toggleMirrorPresence}
        aria-pressed={active}
        aria-label={active ? t("story.mirror.on") : t("story.mirror.off")}
      >
        <span className={`${s.mirrorReflectGlass} ${active ? s.mirrorReflectGlassOn : ""}`} aria-hidden="true" />
        <span className={`${s.presenceChip} ${active ? s.presenceChipDetected : ""}`}>
          <span className={`${s.presenceDot} ${active ? s.presenceDotLit : ""}`} />
          {active ? t("story.mirror.near") : t("story.mirror.clear")}
        </span>
        <span className={`${s.mirrorSidePill} ${active ? s.mirrorSidePillOn : ""}`} aria-hidden="true">
          <span className={s.sidePillTime}>19:40</span>
          <span className={s.sidePillSep} aria-hidden="true" />
          <span className={s.sidePillItem}>
            <svg viewBox="0 0 24 24" className={s.sidePillIcon} aria-hidden="true">
              <circle cx="12" cy="12" r="4" fill="#ffc107" />
              <path d="M12 3v2M12 19v2M3 12h2M19 12h2M5.6 5.6 7 7M17 17l1.4 1.4M5.6 18.4 7 17M17 7l1.4-1.4" stroke="#ffc107" strokeWidth="1.8" strokeLinecap="round" />
            </svg>
            71°
          </span>
          {sendspinOn && (
            <>
              <span className={s.sidePillSep} aria-hidden="true" />
              <span className={s.sidePillEq} aria-hidden="true">
                <i />
                <i />
                <i />
              </span>
            </>
          )}
          <span className={s.sidePillSep} aria-hidden="true" />
          <span className={`${s.sidePillItem} ${activeLightsCount > 0 ? s.sidePillLightOn : ""}`}>
            <span className={s.sidePillLight} aria-hidden="true" />
            {activeLightsCount}
          </span>
        </span>
      </button>
    );
  };

  /*
   * Timer dock and ring (TimerDock.kt + RingView.kt)
   */
  const renderRealTimerOverlay = () => {

    return (
      <div className={s.overlaySlot} style={{ pointerEvents: "none" }}>
        <button
          type="button"
          className={`${s.timerDock} ${timerPaused ? s.timerDockPaused : ""}`}
          data-story-ctl="timer-dock"
          style={{
            pointerEvents: "auto",
          }}
          onClick={() => setTimerPaused((v) => !v)}
          aria-label={timerPaused ? t("story.timer.paused", { time: formatTimer(timerSec) }) : t("story.timer.running", { time: formatTimer(timerSec) })}
        >
          <span className={s.ringWrap}>
            <span className={s.ringHalo} aria-hidden="true" />
            <span className={s.ringGlow} aria-hidden="true" />
            <svg viewBox="0 0 80 80" className={s.ringSvg} aria-hidden="true">
              <circle cx="40" cy="40" r="36.5" className={s.ringTrack} />
              <circle
                cx="40"
                cy="40"
                r="36.5"
                className={timerPaused ? s.ringArcPaused : s.ringArc}
                strokeDasharray={`${(ringCircumference * timerFraction).toFixed(1)} ${ringCircumference.toFixed(1)}`}
              />
            </svg>
            <span className={s.ringSphere}>
              <span className={s.ringCore} aria-hidden="true" />
              <span className={s.ringShine} aria-hidden="true" />
              {timerPaused && (
                <span className={s.ringPauseBars} aria-hidden="true">
                  <span />
                  <span />
                </span>
              )}
              <span className={s.ringDigits}>{formatTimer(timerSec)}</span>
            </span>
          </span>
          <span className={s.ringTag}>{t("story.timer.name")}</span>
        </button>
      </div>
    );
  };

  /* Photos and Intercom, the official shards: a tap on the idle clock has the kitchen call. */
  const renderShards = () => {
    const end = () => {
      setCall("none");
      photosRef.current?.focus();
    };
    return (
      <div className={s.photos}>
        <button
          ref={photosRef}
          type="button"
          className={s.photosScreen}
          data-story-ctl="shards-photos"
          onClick={() => { setCall((now) => (now === "none" ? "ringing" : now)); }}
          aria-disabled={call !== "none"}
          aria-label={t("story.shards.tap")}
        >
          <span aria-hidden="true">
            <b>19:30</b>
            {t("shards.scene.date")}
          </span>
        </button>
        <div role="status">
          {call !== "none" && (
            <div className={s.callCard}>
              <small>{call === "ringing" ? t("shards.scene.incoming") : t("story.shards.inCall")}</small>
              <b>{t("shards.scene.caller")}</b>
              <div className={s.gwNotifActions}>
                {call === "ringing" && (
                  <button type="button" className={`${s.gwPillBtn} ${s.gwPillBtnOk}`} data-story-ctl="shards-answer" onClick={() => { setCall("answered"); }}>
                    {t("shards.scene.answer")}
                  </button>
                )}
                <button type="button" className={s.gwPillBtn} data-story-ctl="shards-end" onClick={end}>
                  {call === "ringing" ? t("shards.scene.decline") : t("story.shards.hangUp")}
                </button>
              </div>
            </div>
          )}
        </div>
      </div>
    );
  };

  const shapes: Record<Beat, ShapeId> = {
    vitro: "wall", voice: "kitchen", alerts: "wall", presence: "mirror", timers: "tablet", shards: "wall",
  };
  const renderDemo = (beat: Beat) => {
    const shape = shapes[beat];
    const sm = models[shape];
    const isTablet = shape === "tablet";
    const collapsed = shape === "mirror" && mirrorPresent;
    const covered = beat === "presence" || beat === "voice" || beat === "vitro" || (beat === "alerts" && !notifDismissed);
    const content = (
      <div className={s.screenInner} data-dimmed={isTablet && tabletLifted || undefined}>
        {(!compact || beat !== "vitro") && beat !== "shards" && renderLiveLovelace(
          shape, isTablet, collapsed, covered, beat,
        )}
        {beat === "vitro" && <VitroDemo benchmark={benchmark} />}
        {beat === "voice" && renderRealVoiceOverlay()}
        {beat === "alerts" && renderRealNotificationOverlay()}
        {beat === "presence" && renderMirrorPresenceOverlay()}
        {isTablet && renderRealTimerOverlay()}
        {beat === "shards" && renderShards()}
      </div>
    );
    if (!compact) {
      return (
        <TouringDevice
          chapters={chapters}
          stops={beats.map((key) => ({ device: models[shapes[key]], width: DESKTOP_W[shapes[key]] }))}
          onChapter={setActive}
          controls={extras(beat)}
          lifted={tabletLifted}
          face={shape === "mirror" ? renderMirrorSensor(sm.model) : undefined}
        >
          <div className={s.modelScreen} data-mirror={shape === "mirror" || undefined}>
            {content}
          </div>
        </TouringDevice>
      );
    }
    const width = stageWidth(sm, MOBILE_W[shape]);
    return (
      <div
        key={sm.id}
        className={s.modelCompact}
        data-still={!isTablet || undefined}
        style={{
          width: `min(calc(100vw - 32px), ${width}px)`,
          "--screen-zoom": Math.min(1, (vw - 32) / width),
          "--story-undock": isTablet && tabletLifted ? 1 : 0,
        } as CSSProperties}
      >
        {renderModel(sm, `home-${beat}`, shape, content, shape === "mirror" ? renderMirrorSensor(sm.model) : undefined)}
      </div>
    );
  };

  const installChoices = (
    <div className={s.ctas}>
      <a href={androidDownload} className={s.install}><DownloadGlyph /> {t("story.get")}</a>
      <Link href="#devices" className={s.quietLink}>{t("story.find")}</Link>
    </div>
  );

  const copy: Record<Beat, React.ReactNode> = {
    vitro: (
      <>
        <span className={`${s.eyebrow} ${s.vitroMark}`}>
          <Image src="/brand/vitro.svg" width={26} height={26} alt="" />
          Vitro · {t("story.beta")}
        </span>
        <h2 className={s.h2}>{t("story.vitro.title")}</h2>
        <p className={s.lede}>
          {rich(t, "story.vitro.lede", { settings: <strong>{t("story.vitro.settings")}</strong> })}
        </p>
        <div className={s.benchmark}>
          <span>{rich(t, "story.vitro.load", { factor: <b>{benchmark.speedup}</b> })}</span>
          {/* Published on-screen comparison from /vitro, distinct from Clarity’s page redraw rate. */}
          <span>{rich(t, "story.vitro.scroll", { factor: <b>{decimal(lang, "2.5×")}</b> })}</span>
          <span>{rich(t, "story.vitro.memory", { factor: <b>{benchmark.memorySaved}%</b> })}</span>
          <small>{rich(t, "story.vitro.measured", { frame: <span className={s.frameName}>{benchmark.frame}</span> })}</small>
        </div>
        <div className={s.ctas}>
          <Link href={at("/vitro#vitro-check")} className={s.check}>{t("story.vitro.check")}</Link>
          <Link href="/blog/vitro" className={s.quietLink}>{t("story.vitro.test")}</Link>
        </div>
      </>
    ),
    voice: <>
      <span className={s.eyebrow}>{t("story.voice.eyebrow")}</span>
      <h2 className={s.h2}>{t("story.voice.title")}</h2>
      <p className={s.lede}>
        {t("story.voice.lede")}
      </p>
      <div className={s.ctas}>
        <Link href={at("/panes/assist")} className={s.quietLink}>
          {t("story.voice.setup")}
        </Link>
      </div>
    </>,
    alerts: <>
      <span className={s.eyebrow}>{t("story.notif.eyebrow")}</span>
      <h2 className={s.h2}>{t("story.notif.title")}</h2>
      <p className={s.lede}>
        {t("story.notif.lede")}
      </p>
      <div className={s.ctas}>
        <Link href="/docs/notifications" className={s.quietLink}>
          {t("story.notif.docs")}
        </Link>
        {blueprints.includes("panes/notifications/blueprints/doorbell-panels.yaml") && (
          <Link href="/blueprints#bp-notifications" className={s.quietLink}>{t("story.notif.blueprint")}</Link>
        )}
      </div>
    </>,
    presence: <>
      <span className={s.eyebrow}>{t("story.mirror.eyebrow")}</span>
      <h2 className={s.h2}>{t("story.mirror.title")}</h2>
      <p className={s.lede}>
        {t("story.mirror.lede")}
      </p>
      <div className={s.ctas}>
        <Link href="/blueprints#recipe-two-way-mirror-presence" className={s.quietLink}>{t("story.mirror.prompt")}</Link>
      </div>
    </>,
    timers: <>
      <span className={s.eyebrow}>{t("story.dock.eyebrow")}</span>
      <h2 className={s.h2}>{t("story.dock.title")}</h2>
      <p className={s.lede}>
        {t("story.dock.lede")}
      </p>
      <div className={s.ctas}>
        <Link href="/docs/esphome#docked" className={s.quietLink}>{t("story.dock.sensors")}</Link>
      </div>
    </>,
    shards: <>
      <span className={s.eyebrow}>Shards · {t("story.beta")}</span>
      <h2 className={s.h2}>{t("story.shards.title")}</h2>
      <p className={s.lede}>{t("story.shards.lede")}</p>
      <div className={s.ctas}>
        <Link href={at("/shards")} className={s.quietLink}>{t("story.shards.link")}</Link>
      </div>
      {installChoices}
    </>,
  };

  const hero = (
    <>
      <section className={s.kitchen} data-lit={kitchenOn} aria-labelledby="home-title">
        <div className={s.room} aria-hidden="true">
          <Backdrop scene="sunset" />
          <Backdrop scene="moonlight" />
        </div>
        <div className={s.counter}>
          <div className={s.intro}>
            <a href={links.s1} className={s.release}>
              <GitHubGlyph /> {t("story.free")}
            </a>
            <h1 id="home-title" className={s.h1}>{lines(t("story.title"))}</h1>
            <p className={s.lede}>
              {t("story.lede")}
            </p>
            {installChoices}
            <p className={s.compat}>{t("story.compat")}</p>
          </div>
          <div className={s.heroDevice} inert={!mounted}>
            <div className={s.tablet} data-still>
              {renderModel(models.tablet, "home-kitchen", "tablet",
                <div className={s.screenInner}>{renderLiveLovelace("tablet", false, false, false, "hero")}</div>
              )}
            </div>
            <button type="button" className={s.tryLight} onClick={() => { setKitchenOn((on) => !on); }} aria-pressed={kitchenOn}>
              <span aria-hidden="true" />
              {kitchenOn ? t("story.lights.off") : t("story.lights.on")}
            </button>
          </div>
        </div>
      </section>
      <div className={s.benefits}>
        <Link href="#vitro">
          <Image src="/brand/vitro.svg" alt="" width={32} height={32} />
          <div><b>{t("story.benefit.vitro")}</b><span>{t("story.benefit.vitro.sub")}</span></div>
        </Link>
        <Link href={at("/panes/camera")}>
          <SensorGlyph />
          <div><b>{t("story.benefit.wake")}</b><span>{t("story.benefit.wake.sub")}</span></div>
        </Link>
        <Link href="/docs/esphome">
          <RadioGlyph />
          <div><b>{t("story.benefit.local")}</b><span>{t("story.benefit.local.sub")}</span></div>
        </Link>
      </div>
    </>
  );

  const extras = (beat: Beat) => {
    if (beat === "timers") return (
      <div className={compact ? s.compactRays : s.wireRays}>
        <div className={s.rayText}>
          <small>{t("story.dock.example")}</small>
          <b aria-live="polite">{tabletLifted ? t("story.dock.off") : t("story.dock.on")}</b>
        </div>
        <button type="button" className={s.dockToggle} aria-pressed={tabletLifted} onClick={() => { setTabletLifted(!tabletLifted); }}>
          {tabletLifted ? t("story.dock.back") : t("story.dock.lift")}
        </button>
      </div>
    );
  };

  // Keep one keyed sticky device as the chapter changes. Its DOM position
  // puts the current demo immediately after its links in the tab order.
  const tour = beats.map((beat) => (
    <div
      key={beat}
      id={beat === "vitro" ? "vitro" : undefined}
      className={s.chapter}
      ref={beat === "voice" ? assistRef : beat === "timers" ? timerRef : undefined}
      onFocus={(event) => {
        if (!compact && event.target.matches(":focus-visible")) {
          event.currentTarget.scrollIntoView({ block: "center", behavior: "instant" });
        }
      }}
    >
      <div className={s.chapterCopy}>{copy[beat]}</div>
      {compact && (
        <div className={s.inlineDemo} inert={!mounted}>
          <div className={s.compactStage}>
            <div className={s.arch} aria-hidden="true"><Backdrop scene="neighborhood" /></div>
            {renderDemo(beat)}
          </div>
          {extras(beat)}
        </div>
      )}
    </div>
  ));
  if (!compact) {
    tour.splice(active + 1, 0,
      <div key="stage" className={s.stage} style={{ gridRow: `1 / span ${beats.length}` }}>
        {renderDemo(beats.at(active) ?? beats[0])}
      </div>,
    );
  }

  return (
    <>
      {hero}
      <section className={s.story} aria-label={t("story.label")}>
        <div ref={chapters} className={s.chapters}>{tour}</div>
      </section>
    </>
  );
}
