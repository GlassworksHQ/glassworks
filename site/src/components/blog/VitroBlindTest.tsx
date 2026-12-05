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

const BONUS_INDEX = VITRO_BLIND_ROUNDS.length;
const SCROLL_SRC = "/blog/vitro-game/bonus-scroll.webp";
const SCROLL_SPEED_PX_PER_SEC = 140;

function ScrollPreview({ smooth }: { smooth: boolean }) {
  const trackRef = useRef<HTMLDivElement>(null);
  const imgRef = useRef<HTMLImageElement>(null);

  useEffect(() => {
    if (typeof window === "undefined") return;
    if (window.matchMedia?.("(prefers-reduced-motion: reduce)").matches) return;

    let rafId = 0;
    let startMs: number | null = null;
    let lastPaintMs = 0;
    let tickCount = 0;
    let nextStepMs = 200;

    const frame = (now: number) => {
      if (startMs === null) {
        startMs = now;
        lastPaintMs = now;
      }
      const stripH = imgRef.current?.offsetHeight || 1600;
      const elapsedSec = (now - startMs) / 1000;
      const y = (elapsedSec * SCROLL_SPEED_PX_PER_SEC) % stripH;

      if (smooth) {
        if (trackRef.current) {
          trackRef.current.style.transform = `translate3d(0, ${-y.toFixed(2)}px, 0)`;
        }
      } else if (now - lastPaintMs >= nextStepMs) {
        lastPaintMs = now;
        tickCount += 1;
        // ~3.5 fps average (~288 ms/frame) with 550 ms p95 stalls, matching the S1 Plus Clarity run
        nextStepMs = tickCount % 4 === 0 ? 550 : 200;
        if (trackRef.current) {
          trackRef.current.style.transform = `translate3d(0, ${-Math.round(y)}px, 0)`;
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
        <img ref={imgRef} src={SCROLL_SRC} alt="Scrolling dashboard preview" loading="eager" />
        {/* eslint-disable-next-line @next/next/no-img-element */}
        <img src={SCROLL_SRC} alt="" aria-hidden="true" loading="eager" />
      </div>
      <div className={s.scrollFadeBottom} />
    </div>
  );
}

export function scoreVerdict(correct: number, total: number): string {
  if (correct <= 2) return "Coin-flip territory. Native Android fooled you.";
  if (correct === 3) return "Barely above a coin flip.";
  if (correct === total - 1) return "Sharp eyes. You caught the sub-pixel antialiasing.";
  return "Either you have font-rasterizer vision or you got very lucky.";
}

export function buildShareText(results: boolean[], bonusCorrect?: boolean): string {
  const correct = results.filter(Boolean).length;
  const squares = results.map((ok) => (ok ? "🟩" : "🟥")).join("");
  const bonusTag = bonusCorrect === undefined ? "" : bonusCorrect ? " (+ ⚡)" : " (+ 🐢)";
  const bonusIcon = bonusCorrect === undefined ? "" : bonusCorrect ? " ⚡" : " 🐢";
  return [
    `Browser or Vitro? ${correct}/${results.length}${bonusTag}`,
    `${squares}${bonusIcon}`,
    "https://www.glassworks.dev/blog/vitro#browser-or-vitro",
  ].join("\n");
}

export function VitroBlindTest() {
  const [swaps, setSwaps] = useState<boolean[]>(() => VITRO_BLIND_ROUNDS.map((r) => r.initialSwap));
  const [bonusVitroLeft, setBonusVitroLeft] = useState<boolean>(false);
  const [index, setIndex] = useState(0);
  const [picked, setPicked] = useState<("left" | "right" | null)[]>(() => VITRO_BLIND_ROUNDS.map(() => null));
  const [bonusPick, setBonusPick] = useState<"left" | "right" | null>(null);
  const [showDiff, setShowDiff] = useState(false);
  const [done, setDone] = useState(false);
  const [copied, setCopied] = useState(false);

  const isBonus = !done && index === BONUS_INDEX;
  const round = isBonus ? null : VITRO_BLIND_ROUNDS[index];

  const left = round
    ? swaps[index]
      ? { src: round.bSrc, isVitro: !round.aIsVitro }
      : { src: round.aSrc, isVitro: round.aIsVitro }
    : { src: SCROLL_SRC, isVitro: bonusVitroLeft };

  const right = round
    ? swaps[index]
      ? { src: round.aSrc, isVitro: round.aIsVitro }
      : { src: round.bSrc, isVitro: !round.aIsVitro }
    : { src: SCROLL_SRC, isVitro: !bonusVitroLeft };

  const currentPick = isBonus ? bonusPick : picked[index];
  const currentCorrect =
    currentPick === "left" ? left.isVitro : currentPick === "right" ? right.isVitro : null;

  const roundResults = VITRO_BLIND_ROUNDS.map((r, i) => {
    const p = picked[i];
    if (!p) return null;
    const leftIsVitro = swaps[i] ? !r.aIsVitro : r.aIsVitro;
    return p === "left" ? leftIsVitro : !leftIsVitro;
  });

  const bonusCorrect =
    bonusPick === null ? null : bonusPick === "left" ? bonusVitroLeft : !bonusVitroLeft;

  const handlePick = (side: "left" | "right") => {
    if (isBonus) {
      if (bonusPick !== null) return;
      setBonusPick(side);
      return;
    }
    if (picked[index] !== null) return;
    setPicked((prev) => prev.map((v, i) => (i === index ? side : v)));
  };

  const handleNext = () => {
    setShowDiff(false);
    if (index < BONUS_INDEX) {
      setIndex(index + 1);
    } else {
      setDone(true);
    }
  };

  const handleReset = () => {
    setSwaps(VITRO_BLIND_ROUNDS.map(() => Math.random() < 0.5));
    setBonusVitroLeft(Math.random() < 0.5);
    setIndex(0);
    setPicked(VITRO_BLIND_ROUNDS.map(() => null));
    setBonusPick(null);
    setShowDiff(false);
    setDone(false);
    setCopied(false);
  };

  const handleCopy = async () => {
    const finals = roundResults.map((r) => Boolean(r));
    const text = buildShareText(finals, Boolean(bonusCorrect));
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

  return (
    <section id="browser-or-vitro" className={s.wrap} aria-label="Browser or Vitro blind comparison game">
      <div className={s.top}>
        <div>
          <h3 className={s.title}>Browser or Vitro?</h3>
          {!done && (
            <p className={s.sub}>
              {isBonus ? (
                <>
                  <span className={s.bonusBadge}>Bonus</span>
                  Okay, here&rsquo;s an easy one. Pick Vitro.
                </>
              ) : (
                `${round!.label} · Pick Vitro`
              )}
            </p>
          )}
        </div>
        <div className={s.pips} aria-label="Progress">
          <span className={s.pipLabel}>
            {done
              ? `${finalScore}/${VITRO_BLIND_ROUNDS.length}`
              : isBonus
                ? "Bonus"
                : `${index + 1}/${VITRO_BLIND_ROUNDS.length}`}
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
          <span
            className={`${s.pipBonus} ${isBonus || bonusCorrect !== null ? s.pipBonusActive : ""}`}
            title="Bonus round"
            aria-hidden="true"
          >
            ⚡
          </span>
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
                  {isBonus ? (
                    <ScrollPreview smooth={data.isVitro} />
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
                        {isBonus
                          ? data.isVitro
                            ? "Vitro · 58.6 fps"
                            : "Browser · 3.5 fps"
                          : data.isVitro
                            ? "Vitro"
                            : "Browser"}
                      </span>
                    )}
                  </div>
                </button>
              );
            })}
          </div>

          {currentPick !== null && (
            <div className={s.reveal} role="status" aria-live="polite">
              <div className={s.revealHead}>
                <span className={currentCorrect ? s.verdictOk : s.verdictMiss}>
                  {isBonus
                    ? currentCorrect
                      ? "Okay, you got that one. You can tell the second you scroll."
                      : "You picked the 3.5 fps slideshow? Respect the chaos."
                    : currentCorrect
                      ? "Nice catch."
                      : "Fooled you."}
                </span>
                <span className={s.stat}>
                  {isBonus ? "58.6 fps vs. 3.5 fps (S1 Plus)" : round!.matchPct}
                </span>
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
                  {isBonus ? "Score →" : index + 1 === BONUS_INDEX ? "Bonus round →" : "Next →"}
                </button>
                {!isBonus && (
                  <button type="button" className={s.btnGhost} onClick={() => setShowDiff((v) => !v)}>
                    {showDiff ? "Hide diff" : "10× pixel diff"}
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
              {finalScore}/{VITRO_BLIND_ROUNDS.length}
            </span>
            <span className={s.emojiStrip} aria-hidden="true">
              {finalResults.map((ok) => (ok ? "🟩" : "🟥")).join("")} {bonusCorrect ? "⚡" : "🐢"}
            </span>
          </div>
          <p className={s.summaryVerdict}>{scoreVerdict(finalScore, VITRO_BLIND_ROUNDS.length)}</p>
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
