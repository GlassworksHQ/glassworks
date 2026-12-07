"use client";

import { useEffect, useRef, useState } from "react";
import s from "./VitroBlindTest.module.css";

export interface BlindRound {
  id: string;
  label: string;
  aSrc: string;
  bSrc: string;
  diffSrc: string;
  aIsVitro: boolean;
  initialSwap: boolean;
  wide?: boolean;
  matchPct: string;
}

export type BonusRoundKind = "scroll" | "restart";

/**
 * Bonus rounds shown after the 5 visual-parity rounds.
 * Remove either entry to drop that round cleanly.
 */
export const ENABLED_BONUS_ROUNDS: readonly BonusRoundKind[] = ["scroll", "restart"];

export const VITRO_BLIND_ROUNDS: readonly BlindRound[] = [
  {
    id: "r1",
    label: "Thermostat",
    aSrc: "/blog/vitro-game/r1-a.webp",
    bSrc: "/blog/vitro-game/r1-b.webp",
    diffSrc: "/blog/vitro-game/r1-diff.webp",
    aIsVitro: true,
    initialSwap: false,
    matchPct: "98.8% match",
  },
  {
    id: "r2",
    label: "Weather forecast",
    aSrc: "/blog/vitro-game/r2-a.webp",
    bSrc: "/blog/vitro-game/r2-b.webp",
    diffSrc: "/blog/vitro-game/r2-diff.webp",
    aIsVitro: false,
    initialSwap: false,
    matchPct: "97.5% match",
  },
  {
    id: "r3",
    label: "Statistics graph",
    aSrc: "/blog/vitro-game/r3-a.webp",
    bSrc: "/blog/vitro-game/r3-b.webp",
    diffSrc: "/blog/vitro-game/r3-diff.webp",
    aIsVitro: true,
    initialSwap: true,
    matchPct: "95.5% match",
  },
  {
    id: "r4",
    label: "Bubble Card",
    aSrc: "/blog/vitro-game/r4-a.webp",
    bSrc: "/blog/vitro-game/r4-b.webp",
    diffSrc: "/blog/vitro-game/r4-diff.webp",
    aIsVitro: false,
    initialSwap: true,
    wide: true,
    matchPct: "99.4% match",
  },
  {
    id: "r5",
    label: "Wall panel",
    aSrc: "/blog/vitro-game/r5-a.webp",
    bSrc: "/blog/vitro-game/r5-b.webp",
    diffSrc: "/blog/vitro-game/r5-diff.webp",
    aIsVitro: true,
    initialSwap: false,
    wide: true,
    matchPct: "97.6% match",
  },
];

// Real compiled Aqara S1 Plus Clarity medians (app 1.0.1-33a683a, 3 runs each)
const SCROLL_SRC = "/blog/vitro-game/bonus-scroll.webp";
const SCROLL_SPEED_PX_PER_SEC = 140;
const WEB_ONSCREEN_SCROLL_MS = 1000 / 22.9; // ~23 fps SurfaceFlinger median on heavy swipe
const WEB_PAGE_REDRAW_MS = 1000 / 3.6; // 3.6 fps page redraws (p95 483 ms)

const RESTART_VITRO_IMG = "/blog/vitro-game/r5-a.webp";
const RESTART_WEB_IMG = "/blog/vitro-game/r5-b.webp";
const RESTART_VITRO_TTID_S = 1.5; // Android TTID 1508 ms
const RESTART_VITRO_USABLE_S = 2.8; // Restart usable 2769 ms
const RESTART_WEB_TTID_S = 1.6; // Android TTID 1585 ms
const RESTART_WEB_ENGINE_S = 3.4; // GeckoView engine ready 3433 ms
const RESTART_WEB_USABLE_S = 15.5; // Restart usable 15519 ms
const RESTART_CYCLE_S = 18.5; // Hold 3 s after both are ready, then loop

function ScrollPreview({ smooth }: { smooth: boolean }) {
  const trackRef = useRef<HTMLDivElement>(null);
  const imgRef = useRef<HTMLImageElement>(null);
  const lagCurtainRef = useRef<HTMLDivElement>(null);
  const [liveWatts, setLiveWatts] = useState(1420);

  useEffect(() => {
    if (typeof window === "undefined") return;
    if (window.matchMedia?.("(prefers-reduced-motion: reduce)").matches) return;

    let rafId = 0;
    let startMs: number | null = null;
    let lastScreenPaintMs = 0;
    let lastPageRedrawMs = 0;
    let pageTick = 0;
    let nextPageStepMs = Math.round(WEB_PAGE_REDRAW_MS);
    let lastSmoothLabelMs = 0;

    const frame = (now: number) => {
      if (startMs === null) {
        startMs = now;
        lastScreenPaintMs = now;
        lastPageRedrawMs = now;
        lastSmoothLabelMs = now;
      }
      const stripH = imgRef.current?.offsetHeight || 1600;
      const elapsedSec = (now - startMs) / 1000;
      const y = (elapsedSec * SCROLL_SPEED_PX_PER_SEC) % stripH;

      if (smooth) {
        if (trackRef.current) {
          trackRef.current.style.transform = `translate3d(0, ${-y.toFixed(2)}px, 0)`;
        }
        if (now - lastSmoothLabelMs >= 80) {
          lastSmoothLabelMs = now;
          setLiveWatts(1400 + Math.round((elapsedSec * 45) % 180));
        }
      } else {
        // Compositor slides on screen at ~23 fps (22.9 fps median), while cards underneath only
        // redraw 3.6 times a second (~278 ms, p95 483 ms), leaving freshly scrolled cards briefly unpainted.
        if (now - lastScreenPaintMs >= WEB_ONSCREEN_SCROLL_MS) {
          lastScreenPaintMs = now;
          if (trackRef.current) {
            trackRef.current.style.transform = `translate3d(0, ${-Math.round(y)}px, 0)`;
          }
          if (lagCurtainRef.current) {
            const sinceRedrawSec = Math.max(0, (now - lastPageRedrawMs) / 1000);
            const unpaintedPx = Math.min(72, Math.round(sinceRedrawSec * SCROLL_SPEED_PX_PER_SEC));
            lagCurtainRef.current.style.height = `${unpaintedPx}px`;
            lagCurtainRef.current.style.opacity = unpaintedPx > 6 ? "1" : "0";
          }
        }
        if (now - lastPageRedrawMs >= nextPageStepMs) {
          lastPageRedrawMs = now;
          pageTick += 1;
          nextPageStepMs = pageTick % 5 === 0 ? 483 : Math.round(WEB_PAGE_REDRAW_MS);
          setLiveWatts(1400 + Math.round((elapsedSec * 45) % 180));
          if (lagCurtainRef.current) {
            lagCurtainRef.current.style.height = "0px";
            lagCurtainRef.current.style.opacity = "0";
          }
        }
      }

      rafId = window.requestAnimationFrame(frame);
    };

    rafId = window.requestAnimationFrame(frame);
    return () => window.cancelAnimationFrame(rafId);
  }, [smooth]);

  return (
    <div className={s.scrollViewport}>
      <div className={s.scrollFadeTop} />
      <div className={s.scrollLiveChip} aria-hidden="true">
        <span className={s.scrollLiveDot} />
        <span>Live power · {liveWatts} W</span>
      </div>
      <div ref={trackRef} className={s.scrollTrack}>
        {/* eslint-disable-next-line @next/next/no-img-element */}
        <img ref={imgRef} src={SCROLL_SRC} alt="Scrolling dashboard preview" loading="eager" />
        {/* eslint-disable-next-line @next/next/no-img-element */}
        <img src={SCROLL_SRC} alt="" aria-hidden="true" loading="eager" />
      </div>
      {!smooth && <div ref={lagCurtainRef} className={s.scrollLagCurtain} aria-hidden="true" />}
      <div className={s.scrollFadeBottom} />
    </div>
  );
}

function RestartPreview({ isVitro, replayKey }: { isVitro: boolean; replayKey: number }) {
  const [elapsedSec, setElapsedSec] = useState(0);

  useEffect(() => {
    if (typeof window === "undefined") return;
    const reduced = Boolean(window.matchMedia?.("(prefers-reduced-motion: reduce)").matches);
    let rafId = 0;

    if (reduced) {
      rafId = window.requestAnimationFrame(() => setElapsedSec(RESTART_WEB_USABLE_S));
      return () => window.cancelAnimationFrame(rafId);
    }

    const startMs = performance.now();
    let lastUpdate = -1;

    const tick = (now: number) => {
      if (lastUpdate < 0 || now - lastUpdate >= 60) {
        lastUpdate = now;
        const sec = ((now - startMs) / 1000) % RESTART_CYCLE_S;
        setElapsedSec(sec);
      }
      rafId = window.requestAnimationFrame(tick);
    };

    rafId = window.requestAnimationFrame(tick);
    return () => window.cancelAnimationFrame(rafId);
  }, [replayKey]);

  const usableAt = isVitro ? RESTART_VITRO_USABLE_S : RESTART_WEB_USABLE_S;
  const ttidAt = isVitro ? RESTART_VITRO_TTID_S : RESTART_WEB_TTID_S;
  const isReady = elapsedSec >= usableAt;
  const shownClock = Math.min(elapsedSec, usableAt).toFixed(1);

  let statusText = "Starting app…";
  if (isReady) {
    statusText = `Usable · ${usableAt.toFixed(1)} s`;
  } else if (isVitro) {
    statusText = elapsedSec < ttidAt ? "Starting app…" : "Connecting to Home Assistant…";
  } else if (elapsedSec < ttidAt) {
    statusText = "Starting app…";
  } else if (elapsedSec < RESTART_WEB_ENGINE_S) {
    statusText = "Starting browser engine…";
  } else if (elapsedSec < 9.5) {
    statusText = "Loading Home Assistant…";
  } else if (elapsedSec < 13.0) {
    statusText = "Still loading…";
  } else {
    statusText = "Almost there…";
  }

  return (
    <div className={s.bootViewport}>
      {isReady ? (
        <div className={s.bootReady}>
          {/* eslint-disable-next-line @next/next/no-img-element */}
          <img
            src={isVitro ? RESTART_VITRO_IMG : RESTART_WEB_IMG}
            alt="Dashboard loaded after app restart"
            loading="eager"
          />
          <span className={s.bootReadyPill}>{statusText}</span>
        </div>
      ) : (
        <div className={s.bootWaiting}>
          <div className={elapsedSec >= ttidAt ? s.bootSpinner : s.bootBlankDot} aria-hidden="true" />
          <span className={s.bootClock}>{shownClock} s</span>
          <span className={s.bootStatus}>{statusText}</span>
        </div>
      )}
      <span className={s.bootScaleTag} aria-hidden="true">
        1× real time
      </span>
    </div>
  );
}

export function scoreVerdict(correct: number, total: number): string {
  if (correct <= 2) return "Coin-flip territory. Native Android fooled you.";
  if (correct === 3) return "Barely above a coin flip.";
  if (correct === total - 1) return "Sharp eyes. You caught the sub-pixel antialiasing.";
  return "Either you have font-rasterizer vision or you got very lucky.";
}

export function buildShareText(results: boolean[], bonusResults?: boolean | boolean[]): string {
  const correct = results.filter(Boolean).length;
  const squares = results.map((ok) => (ok ? "🟩" : "🟥")).join("");
  const bonuses =
    bonusResults === undefined
      ? []
      : Array.isArray(bonusResults)
        ? bonusResults
        : [bonusResults];
  const bonusIcons = bonuses.map((ok) => (ok ? "⚡" : "🐢")).join("");
  const bonusTag = bonusIcons ? ` (+ ${bonusIcons})` : "";
  const bonusSuffix = bonusIcons ? ` ${bonusIcons}` : "";
  return [
    `Browser or Vitro? ${correct}/${results.length}${bonusTag}`,
    `${squares}${bonusSuffix}`,
    "https://www.glassworks.dev/blog/vitro#browser-or-vitro",
  ].join("\n");
}

export function VitroBlindTest() {
  const stillCount = VITRO_BLIND_ROUNDS.length;
  const bonusCount = ENABLED_BONUS_ROUNDS.length;
  const totalSteps = stillCount + bonusCount;

  const [swaps, setSwaps] = useState<boolean[]>(() => VITRO_BLIND_ROUNDS.map((r) => r.initialSwap));
  const [bonusVitroLeft, setBonusVitroLeft] = useState<boolean[]>(() =>
    ENABLED_BONUS_ROUNDS.map((_, i) => i % 2 === 1),
  );
  const [index, setIndex] = useState(0);
  const [picked, setPicked] = useState<("left" | "right" | null)[]>(() =>
    VITRO_BLIND_ROUNDS.map(() => null),
  );
  const [bonusPicks, setBonusPicks] = useState<("left" | "right" | null)[]>(() =>
    ENABLED_BONUS_ROUNDS.map(() => null),
  );
  const [restartReplayKey, setRestartReplayKey] = useState(0);
  const [showDiff, setShowDiff] = useState(false);
  const [done, setDone] = useState(false);
  const [copied, setCopied] = useState(false);

  const bonusPos = !done && index >= stillCount ? index - stillCount : -1;
  const bonusKind: BonusRoundKind | null = bonusPos >= 0 ? ENABLED_BONUS_ROUNDS[bonusPos] : null;
  const isBonus = bonusKind !== null;
  const round = isBonus ? null : VITRO_BLIND_ROUNDS[index];

  const left = round
    ? swaps[index]
      ? { src: round.bSrc, isVitro: !round.aIsVitro }
      : { src: round.aSrc, isVitro: round.aIsVitro }
    : { src: SCROLL_SRC, isVitro: bonusVitroLeft[bonusPos] ?? false };

  const right = round
    ? swaps[index]
      ? { src: round.aSrc, isVitro: round.aIsVitro }
      : { src: round.bSrc, isVitro: !round.aIsVitro }
    : { src: SCROLL_SRC, isVitro: !(bonusVitroLeft[bonusPos] ?? false) };

  const currentPick = isBonus ? bonusPicks[bonusPos] : picked[index];
  const currentCorrect =
    currentPick === "left" ? left.isVitro : currentPick === "right" ? right.isVitro : null;

  const roundResults = VITRO_BLIND_ROUNDS.map((r, i) => {
    const p = picked[i];
    if (!p) return null;
    const leftIsVitro = swaps[i] ? !r.aIsVitro : r.aIsVitro;
    return p === "left" ? leftIsVitro : !leftIsVitro;
  });

  const bonusResults = ENABLED_BONUS_ROUNDS.map((_, i) => {
    const p = bonusPicks[i];
    if (!p) return null;
    const leftIsVitro = bonusVitroLeft[i] ?? false;
    return p === "left" ? leftIsVitro : !leftIsVitro;
  });

  const handlePick = (side: "left" | "right") => {
    if (isBonus) {
      if (bonusPicks[bonusPos] !== null) return;
      setBonusPicks((prev) => prev.map((v, i) => (i === bonusPos ? side : v)));
      return;
    }
    if (picked[index] !== null) return;
    setPicked((prev) => prev.map((v, i) => (i === index ? side : v)));
  };

  const handleNext = () => {
    setShowDiff(false);
    if (index + 1 < totalSteps) {
      setIndex(index + 1);
    } else {
      setDone(true);
    }
  };

  const handleReset = () => {
    setSwaps(VITRO_BLIND_ROUNDS.map(() => Math.random() < 0.5));
    setBonusVitroLeft(ENABLED_BONUS_ROUNDS.map(() => Math.random() < 0.5));
    setIndex(0);
    setPicked(VITRO_BLIND_ROUNDS.map(() => null));
    setBonusPicks(ENABLED_BONUS_ROUNDS.map(() => null));
    setRestartReplayKey((k) => k + 1);
    setShowDiff(false);
    setDone(false);
    setCopied(false);
  };

  const handleCopy = async () => {
    const finals = roundResults.map((r) => Boolean(r));
    const bonusFinals = bonusResults.map((r) => Boolean(r));
    const text = buildShareText(finals, bonusFinals.length ? bonusFinals : undefined);
    try {
      await navigator.clipboard.writeText(text);
      setCopied(true);
      setTimeout(() => setCopied(false), 2200);
    } catch {
      setCopied(false);
    }
  };

  const finalResults = roundResults.map((r) => Boolean(r));
  const finalScore = finalResults.filter(Boolean).length;
  const bonusLabel = bonusCount > 1 ? `Bonus ${bonusPos + 1}/${bonusCount}` : "Bonus";

  const nextButtonLabel = (() => {
    if (index + 1 >= totalSteps) return "Score →";
    if (index + 1 === stillCount) return bonusCount > 1 ? "Bonus rounds →" : "Bonus round →";
    if (isBonus) return "Next bonus →";
    return "Next →";
  })();

  const bonusPrompt =
    bonusKind === "scroll"
      ? "Okay, watch them scroll. Pick Vitro."
      : "App restart (process start to usable dashboard, 1× real time). Pick Vitro.";

  const bonusBadgeText = (isVitro: boolean) => {
    if (bonusKind === "scroll") {
      return isVitro ? "Vitro · 58 fps" : "Browser · ~23 fps (3.6 page)";
    }
    return isVitro ? "Vitro · 2.8 s" : "Browser · 15.5 s";
  };

  const bonusVerdictText = () => {
    if (bonusKind === "scroll") {
      return currentCorrect
        ? "Easy one. Vitro draws every frame at 58 fps while the browser slides at ~23 fps over cards redrawing 3.6 times a second."
        : "You picked ~23 fps sliding over lagging 3.6 fps card redraws? Respect the chaos.";
    }
    return currentCorrect
      ? "Not even close. Vitro is usable in 2.8 seconds while GeckoView keeps loading for another 12.7 seconds."
      : "You waited 15.5 seconds and still picked the browser? You have the patience of a saint.";
  };

  const bonusStatText =
    bonusKind === "scroll"
      ? "~2.5× smoother on screen · 57.9 vs. 3.6 fps page redraws (S1 Plus)"
      : "5.6× faster app restart · 2.8 s vs. 15.5 s process to usable (S1 Plus)";

  return (
    <section id="browser-or-vitro" className={s.wrap} aria-label="Browser or Vitro blind comparison game">
      <div className={s.top}>
        <div>
          <h3 className={s.title}>Browser or Vitro?</h3>
          {!done && (
            <p className={s.sub}>
              {isBonus ? (
                <>
                  <span className={s.bonusBadge}>{bonusLabel}</span>
                  {bonusPrompt}
                </>
              ) : (
                `${round!.label} · Pick Vitro`
              )}
            </p>
          )}
        </div>
        <div className={s.pips} aria-label="Progress">
          <span className={s.pipLabel}>
            {done ? `${finalScore}/${stillCount}` : isBonus ? bonusLabel : `${index + 1}/${stillCount}`}
          </span>
          {VITRO_BLIND_ROUNDS.map((r, i) => {
            const res = roundResults[i];
            const cls =
              res === true
                ? `${s.pip} ${s.pipCorrect}`
                : res === false
                  ? `${s.pip} ${s.pipMiss}`
                  : !done && i === index
                    ? `${s.pip} ${s.pipCurrent}`
                    : s.pip;
            return <span key={r.id} className={cls} />;
          })}
          {ENABLED_BONUS_ROUNDS.map((kind, i) => {
            const active = bonusPos === i || bonusResults[i] !== null;
            return (
              <span
                key={kind}
                className={`${s.pipBonus} ${active ? s.pipBonusActive : ""}`}
                title={kind === "scroll" ? "Bonus: scrolling" : "Bonus: app restart"}
                aria-hidden="true"
              >
                {kind === "scroll" ? "⚡" : "⏱"}
              </span>
            );
          })}
        </div>
      </div>

      {!done ? (
        <>
          <div className={`${s.grid} ${round?.wide ? s.gridWide : ""}`}>
            {(
              [
                { side: "left" as const, label: "A", data: left },
                { side: "right" as const, label: "B", data: right },
              ] as const
            ).map(({ side, label, data }) => {
              const revealed = currentPick !== null;
              const isPicked = currentPick === side;
              const cardCls = [
                s.choice,
                revealed && data.isVitro ? s.choiceVitro : "",
                revealed && isPicked && !data.isVitro ? s.choicePickedMiss : "",
              ]
                .filter(Boolean)
                .join(" ");
              return (
                <button
                  key={side}
                  type="button"
                  className={cardCls}
                  disabled={revealed}
                  onClick={() => handlePick(side)}
                  aria-label={`Option ${label}: choose as Vitro`}
                >
                  {bonusKind === "scroll" ? (
                    <ScrollPreview smooth={data.isVitro} />
                  ) : bonusKind === "restart" ? (
                    <RestartPreview isVitro={data.isVitro} replayKey={restartReplayKey} />
                  ) : (
                    <div className={s.imgFrame}>
                      {/* eslint-disable-next-line @next/next/no-img-element */}
                      <img src={data.src} alt={`${round!.label}, option ${label}`} loading="eager" />
                    </div>
                  )}
                  <div className={s.choiceBar}>
                    <span>{label}</span>
                    {revealed && (
                      <span className={data.isVitro ? s.badgeVitro : s.badgeWeb}>
                        {isBonus ? bonusBadgeText(data.isVitro) : data.isVitro ? "Vitro" : "Browser"}
                      </span>
                    )}
                  </div>
                </button>
              );
            })}
          </div>

          {bonusKind === "restart" && currentPick === null && (
            <div className={s.bootControls}>
              <span className={s.footHint}>
                Measured on Aqara S1 Plus (app restart, not full Android OS power-on boot). Pick anytime.
              </span>
              <button
                type="button"
                className={s.btnGhost}
                onClick={() => setRestartReplayKey((k) => k + 1)}
              >
                Replay timer
              </button>
            </div>
          )}

          {currentPick !== null && (
            <div className={s.reveal} role="status" aria-live="polite">
              <div className={s.revealHead}>
                <span className={currentCorrect ? s.verdictOk : s.verdictMiss}>
                  {isBonus ? bonusVerdictText() : currentCorrect ? "Nice catch." : "Fooled you."}
                </span>
                <span className={s.stat}>{isBonus ? bonusStatText : round!.matchPct}</span>
              </div>

              {!isBonus && showDiff && (
                <div className={s.diffBox}>
                  {/* eslint-disable-next-line @next/next/no-img-element */}
                  <img src={round!.diffSrc} alt={`10x pixel diff for ${round!.label}`} />
                  <span className={s.diffCap}>10× pixel diff</span>
                </div>
              )}

              <div className={s.actions}>
                <button type="button" className={s.btnPrimary} onClick={handleNext}>
                  {nextButtonLabel}
                </button>
                {!isBonus && (
                  <button type="button" className={s.btnGhost} onClick={() => setShowDiff((v) => !v)}>
                    {showDiff ? "Hide diff" : "10× pixel diff"}
                  </button>
                )}
                {bonusKind === "restart" && (
                  <button
                    type="button"
                    className={s.btnGhost}
                    onClick={() => setRestartReplayKey((k) => k + 1)}
                  >
                    Replay timer
                  </button>
                )}
              </div>
            </div>
          )}
        </>
      ) : (
        <div className={s.summary} role="status" aria-live="polite">
          <div className={s.scoreRow}>
            <span className={s.scoreNum}>
              {finalScore}/{stillCount}
            </span>
            <span className={s.emojiStrip} aria-hidden="true">
              {finalResults.map((ok) => (ok ? "🟩" : "🟥")).join("")}
              {bonusCount > 0 ? ` ${bonusResults.map((ok) => (ok ? "⚡" : "🐢")).join("")}` : ""}
            </span>
          </div>
          <p className={s.summaryVerdict}>{scoreVerdict(finalScore, stillCount)}</p>
          <div className={s.actions}>
            <button type="button" className={s.btnPrimary} onClick={handleCopy}>
              {copied ? "Copied!" : "Copy result"}
            </button>
            <button type="button" className={s.btnGhost} onClick={handleReset}>
              Play again
            </button>
          </div>
        </div>
      )}
    </section>
  );
}
