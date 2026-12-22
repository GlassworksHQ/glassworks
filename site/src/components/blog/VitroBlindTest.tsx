"use client";

import { useEffect, useRef, useState } from "react";
import { useLang, useT } from "@/i18n/client";
import { decimal } from "@/i18n/numbers";
import s from "./VitroBlindTest.module.css";

export interface BlindRound {
  id: string;
  /** what it shows: its text is `blind.round.<label>` */
  label: string;
  aSrc: string;
  bSrc: string;
  diffSrc: string;
  aIsVitro: boolean;
  initialSwap: boolean;
  wide?: boolean;
  /** how much of the two pictures is the same, in percent */
  match: string;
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
    label: "thermostat",
    aSrc: "/blog/vitro-game/r1-a.webp",
    bSrc: "/blog/vitro-game/r1-b.webp",
    diffSrc: "/blog/vitro-game/r1-diff.webp",
    aIsVitro: true,
    initialSwap: false,
    match: "98.8",
  },
  {
    id: "r2",
    label: "weather",
    aSrc: "/blog/vitro-game/r2-a.webp",
    bSrc: "/blog/vitro-game/r2-b.webp",
    diffSrc: "/blog/vitro-game/r2-diff.webp",
    aIsVitro: false,
    initialSwap: false,
    match: "97.5",
  },
  {
    id: "r3",
    label: "graph",
    aSrc: "/blog/vitro-game/r3-a.webp",
    bSrc: "/blog/vitro-game/r3-b.webp",
    diffSrc: "/blog/vitro-game/r3-diff.webp",
    aIsVitro: true,
    initialSwap: true,
    match: "95.5",
  },
  {
    id: "r4",
    label: "bubble",
    aSrc: "/blog/vitro-game/r4-a.webp",
    bSrc: "/blog/vitro-game/r4-b.webp",
    diffSrc: "/blog/vitro-game/r4-diff.webp",
    aIsVitro: false,
    initialSwap: true,
    wide: true,
    match: "99.4",
  },
  {
    id: "r5",
    label: "panel",
    aSrc: "/blog/vitro-game/r5-a.webp",
    bSrc: "/blog/vitro-game/r5-b.webp",
    diffSrc: "/blog/vitro-game/r5-diff.webp",
    aIsVitro: true,
    initialSwap: false,
    wide: true,
    match: "97.6",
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
  const t = useT();
  const trackRef = useRef<HTMLDivElement>(null);
  const imgRef = useRef<HTMLImageElement>(null);
  const lagCurtainRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (typeof window === "undefined") return;
    if (window.matchMedia?.("(prefers-reduced-motion: reduce)").matches) return;

    let rafId = 0;
    let startMs: number | null = null;
    let lastScreenPaintMs = 0;
    let lastPageRedrawMs = 0;
    let pageTick = 0;
    let nextPageStepMs = Math.round(WEB_PAGE_REDRAW_MS);

    const frame = (now: number) => {
      if (startMs === null) {
        startMs = now;
        lastScreenPaintMs = now;
        lastPageRedrawMs = now;
      }
      const stripH = imgRef.current?.offsetHeight || 1600;
      const elapsedSec = (now - startMs) / 1000;
      const y = (elapsedSec * SCROLL_SPEED_PX_PER_SEC) % stripH;

      if (smooth) {
        if (trackRef.current) {
          trackRef.current.style.transform = `translate3d(0, ${-y.toFixed(2)}px, 0)`;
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
      <div ref={trackRef} className={s.scrollTrack}>
        {/* eslint-disable-next-line @next/next/no-img-element */}
        <img ref={imgRef} src={SCROLL_SRC} alt={t("blind.scrolling")} loading="eager" />
        {/* eslint-disable-next-line @next/next/no-img-element */}
        <img src={SCROLL_SRC} alt="" aria-hidden="true" loading="eager" />
      </div>
      {!smooth && <div ref={lagCurtainRef} className={s.scrollLagCurtain} aria-hidden="true" />}
      <div className={s.scrollFadeBottom} />
    </div>
  );
}

function RestartPreview({ isVitro, replayKey }: { isVitro: boolean; replayKey: number }) {
  const t = useT();
  const lang = useLang();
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

  let statusText = t("blind.starting");
  if (isReady) {
    statusText = t("blind.usable", { time: decimal(lang, usableAt.toFixed(1)) });
  } else if (isVitro) {
    statusText = elapsedSec < ttidAt ? t("blind.starting") : t("blind.connecting");
  } else if (elapsedSec < ttidAt) {
    statusText = t("blind.starting");
  } else if (elapsedSec < RESTART_WEB_ENGINE_S) {
    statusText = t("blind.engine");
  } else if (elapsedSec < 9.5) {
    statusText = t("blind.loading");
  } else if (elapsedSec < 13.0) {
    statusText = t("blind.still");
  } else {
    statusText = t("blind.almost");
  }

  return (
    <div className={s.bootViewport}>
      {isReady ? (
        <div className={s.bootReady}>
          {/* eslint-disable-next-line @next/next/no-img-element */}
          <img
            src={isVitro ? RESTART_VITRO_IMG : RESTART_WEB_IMG}
            alt={t("blind.loaded")}
            loading="eager"
          />
          <span className={s.bootReadyPill}>{statusText}</span>
        </div>
      ) : (
        <div className={s.bootWaiting}>
          <div className={elapsedSec >= ttidAt ? s.bootSpinner : s.bootBlankDot} aria-hidden="true" />
          <span className={s.bootClock}>{decimal(lang, shownClock)} s</span>
          <span className={s.bootStatus}>{statusText}</span>
        </div>
      )}
      <span className={s.bootScaleTag} aria-hidden="true">
        {t("blind.realTime")}
      </span>
    </div>
  );
}

/** The text that goes with a score: `blind.verdict.<this>`. */
export function scoreVerdict(correct: number, total: number): string {
  if (correct <= 2) return "coin";
  if (correct === 3) return "barely";
  if (correct === total - 1) return "sharp";
  return "lucky";
}

export function buildShareText(title: string, results: boolean[], bonusResults?: boolean | boolean[]): string {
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
    `${title} ${correct}/${results.length}${bonusTag}`,
    `${squares}${bonusSuffix}`,
    "https://www.glassworks.dev/blog/vitro#browser-or-vitro",
  ].join("\n");
}

export function VitroBlindTest() {
  const t = useT();
  const lang = useLang();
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
  const roundName = round ? t(`blind.round.${round.label}`) : "";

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
    const text = buildShareText(t("blind.title"), finals, bonusFinals.length ? bonusFinals : undefined);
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
  const bonusLabel = bonusCount > 1 ? `${t("blind.bonus")} ${bonusPos + 1}/${bonusCount}` : t("blind.bonus");

  const nextButtonLabel = (() => {
    if (index + 1 >= totalSteps) return `${t("blind.next.score")} →`;
    if (index + 1 === stillCount) return `${t("blind.next.bonuses", { count: bonusCount })} →`;
    if (isBonus) return `${t("blind.next.bonus")} →`;
    return `${t("blind.next")} →`;
  })();

  const bonusPrompt =
    bonusKind === "scroll"
      ? t("blind.scroll.pick")
      : t("blind.restart.pick");

  const bonusBadgeText = (isVitro: boolean) => {
    if (bonusKind === "scroll") {
      return isVitro ? "Vitro · 58 fps" : t("blind.badge.scroll");
    }
    return isVitro ? `Vitro · ${decimal(lang, "2.8 s")}` : t("blind.badge.restart");
  };

  const bonusVerdictText = () => {
    if (bonusKind === "scroll") {
      return currentCorrect
        ? t("blind.scroll.right")
        : t("blind.scroll.wrong");
    }
    return currentCorrect
      ? t("blind.restart.right")
      : t("blind.restart.wrong");
  };

  const bonusStatText =
    bonusKind === "scroll"
      ? t("blind.scroll.stat")
      : t("blind.restart.stat");

  return (
    <section id="browser-or-vitro" className={s.wrap} aria-label={t("blind.label")}>
      <div className={s.top}>
        <div>
          <h3 className={s.title}>{t("blind.title")}</h3>
          {!done && (
            <p className={s.sub}>
              {isBonus ? (
                <>
                  <span className={s.bonusBadge}>{bonusLabel}</span>
                  {bonusPrompt}
                </>
              ) : (
                `${roundName} · ${t("blind.pick")}`
              )}
            </p>
          )}
        </div>
        <div className={s.pips} aria-label={t("blind.progress")}>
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
                title={kind === "scroll" ? t("blind.bonus.scroll") : t("blind.bonus.restart")}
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
                  aria-label={t("blind.option.choose", { option: label })}
                >
                  {bonusKind === "scroll" ? (
                    <ScrollPreview smooth={data.isVitro} />
                  ) : bonusKind === "restart" ? (
                    <RestartPreview isVitro={data.isVitro} replayKey={restartReplayKey} />
                  ) : (
                    <div className={s.imgFrame}>
                      {/* eslint-disable-next-line @next/next/no-img-element */}
                      <img src={data.src} alt={t("blind.option", { round: roundName, option: label })} loading="eager" />
                    </div>
                  )}
                  <div className={s.choiceBar}>
                    <span>{label}</span>
                    {revealed && (
                      <span className={data.isVitro ? s.badgeVitro : s.badgeWeb}>
                        {isBonus ? bonusBadgeText(data.isVitro) : data.isVitro ? "Vitro" : t("blind.browser")}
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
                {t("blind.measured")}
              </span>
              <button
                type="button"
                className={s.btnGhost}
                onClick={() => setRestartReplayKey((k) => k + 1)}
              >
                {t("blind.replay")}
              </button>
            </div>
          )}

          {currentPick !== null && (
            <div className={s.reveal} role="status" aria-live="polite">
              <div className={s.revealHead}>
                <span className={currentCorrect ? s.verdictOk : s.verdictMiss}>
                  {isBonus ? bonusVerdictText() : currentCorrect ? t("blind.right") : t("blind.wrong")}
                </span>
                <span className={s.stat}>{isBonus ? bonusStatText : t("blind.match", { percent: decimal(lang, round!.match) })}</span>
              </div>

              {!isBonus && showDiff && (
                <div className={s.diffBox}>
                  {/* eslint-disable-next-line @next/next/no-img-element */}
                  <img src={round!.diffSrc} alt={t("blind.diff.of", { round: roundName })} />
                  <span className={s.diffCap}>{t("blind.diff")}</span>
                </div>
              )}

              <div className={s.actions}>
                <button type="button" className={s.btnPrimary} onClick={handleNext}>
                  {nextButtonLabel}
                </button>
                {!isBonus && (
                  <button type="button" className={s.btnGhost} onClick={() => setShowDiff((v) => !v)}>
                    {showDiff ? t("blind.diff.hide") : t("blind.diff")}
                  </button>
                )}
                {bonusKind === "restart" && (
                  <button
                    type="button"
                    className={s.btnGhost}
                    onClick={() => setRestartReplayKey((k) => k + 1)}
                  >
                    {t("blind.replay")}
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
          <p className={s.summaryVerdict}>{t(`blind.verdict.${scoreVerdict(finalScore, stillCount)}`)}</p>
          <div className={s.actions}>
            <button type="button" className={s.btnPrimary} onClick={handleCopy}>
              {copied ? t("blind.copied") : t("blind.copy")}
            </button>
            <button type="button" className={s.btnGhost} onClick={handleReset}>
              {t("blind.again")}
            </button>
          </div>
        </div>
      )}
    </section>
  );
}
