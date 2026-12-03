"use client";

import { useState } from "react";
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
  avgDelta: string;
  note: string;
}

export const VITRO_BLIND_ROUNDS: readonly BlindRound[] = [
  {
    id: "r1",
    label: "Thermostat dial (heat/cool)",
    aSrc: "/blog/vitro-game/r1-a.webp",
    bSrc: "/blog/vitro-game/r1-b.webp",
    diffSrc: "/blog/vitro-game/r1-diff.webp",
    aIsVitro: true,
    initialSwap: false,
    matchPct: "98.8%",
    avgDelta: "0.65 / 255",
    note: "Native Kotlin Canvas dual-setpoint arc, knob handles, and Roboto typography against real Home Assistant in GeckoView.",
  },
  {
    id: "r2",
    label: "Weather forecast (German locale)",
    aSrc: "/blog/vitro-game/r2-a.webp",
    bSrc: "/blog/vitro-game/r2-b.webp",
    diffSrc: "/blog/vitro-game/r2-diff.webp",
    aIsVitro: false,
    initialSwap: false,
    matchPct: "97.5%",
    avgDelta: "1.75 / 255",
    note: "Localized German condition strings, comma decimal formatting, and native vector weather icons.",
  },
  {
    id: "r3",
    label: "Statistics graph (min / mean / max)",
    aSrc: "/blog/vitro-game/r3-a.webp",
    bSrc: "/blog/vitro-game/r3-b.webp",
    diffSrc: "/blog/vitro-game/r3-diff.webp",
    aIsVitro: true,
    initialSwap: true,
    matchPct: "95.5%",
    avgDelta: "0.94 / 255",
    note: "Native Kotlin Canvas chart lines and shaded range bands against Home Assistant's ECharts canvas.",
  },
  {
    id: "r4",
    label: "Bubble Card dashboard (HACS)",
    aSrc: "/blog/vitro-game/r4-a.webp",
    bSrc: "/blog/vitro-game/r4-b.webp",
    diffSrc: "/blog/vitro-game/r4-diff.webp",
    aIsVitro: false,
    initialSwap: true,
    wide: true,
    matchPct: "99.4%",
    avgDelta: "0.32 / 255",
    note: "Popular HACS Bubble Card sections, sliders, lock state, and cover pills drawn natively with zero browser process.",
  },
  {
    id: "r5",
    label: "Full wall-panel dashboard",
    aSrc: "/blog/vitro-game/r5-a.webp",
    bSrc: "/blog/vitro-game/r5-b.webp",
    diffSrc: "/blog/vitro-game/r5-diff.webp",
    aIsVitro: true,
    initialSwap: false,
    wide: true,
    matchPct: "97.6%",
    avgDelta: "1.03 / 255",
    note: "Mushroom title and chips, stack-in-card, glowing thermostat dial, tile sliders, and light buttons rendered natively end to end.",
  },
];

export function scoreVerdict(correct: number, total: number): string {
  if (correct <= 2) {
    return `${correct}/${total}. Right at coin-flip odds: even side by side, native Android fooled you.`;
  }
  if (correct === 3) {
    return `${correct}/${total}. Barely above a coin flip. Good luck telling them apart on a wall.`;
  }
  if (correct === total - 1) {
    return `${correct}/${total}. Sharp eyes! You caught the tiny sub-pixel antialiasing differences.`;
  }
  return `${correct}/${total}. Either you have font-rasterizer vision or you got very lucky.`;
}

export function buildShareText(results: boolean[]): string {
  const correct = results.filter(Boolean).length;
  const squares = results.map((ok) => (ok ? "🟩" : "🟥")).join("");
  return [
    `Browser or Vitro? ${correct}/${results.length}`,
    squares,
    "Can you tell native Android from Home Assistant's browser?",
    "https://www.glassworks.dev/blog/vitro#browser-or-vitro",
  ].join("\n");
}

export function VitroBlindTest() {
  const [swaps, setSwaps] = useState<boolean[]>(() => VITRO_BLIND_ROUNDS.map((r) => r.initialSwap));
  const [index, setIndex] = useState(0);
  const [picked, setPicked] = useState<("left" | "right" | null)[]>(() => VITRO_BLIND_ROUNDS.map(() => null));
  const [showDiff, setShowDiff] = useState(false);
  const [done, setDone] = useState(false);
  const [copied, setCopied] = useState(false);

  const round = VITRO_BLIND_ROUNDS[index];
  const swapped = swaps[index];
  const left = swapped
    ? { src: round.bSrc, isVitro: !round.aIsVitro }
    : { src: round.aSrc, isVitro: round.aIsVitro };
  const right = swapped
    ? { src: round.aSrc, isVitro: round.aIsVitro }
    : { src: round.bSrc, isVitro: !round.aIsVitro };

  const currentPick = picked[index];
  const currentCorrect =
    currentPick === "left" ? left.isVitro : currentPick === "right" ? right.isVitro : null;

  const roundResults = VITRO_BLIND_ROUNDS.map((r, i) => {
    const p = picked[i];
    if (!p) return null;
    const leftIsVitro = swaps[i] ? !r.aIsVitro : r.aIsVitro;
    return p === "left" ? leftIsVitro : !leftIsVitro;
  });

  const handlePick = (side: "left" | "right") => {
    if (currentPick !== null) return;
    setPicked((prev) => prev.map((v, i) => (i === index ? side : v)));
  };

  const handleNext = () => {
    setShowDiff(false);
    if (index + 1 < VITRO_BLIND_ROUNDS.length) {
      setIndex(index + 1);
    } else {
      setDone(true);
    }
  };

  const handleReset = () => {
    setSwaps(VITRO_BLIND_ROUNDS.map(() => Math.random() < 0.5));
    setIndex(0);
    setPicked(VITRO_BLIND_ROUNDS.map(() => null));
    setShowDiff(false);
    setDone(false);
    setCopied(false);
  };

  const handleCopy = async () => {
    const finals = roundResults.map((r) => Boolean(r));
    const text = buildShareText(finals);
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
          <span className={s.eyebrow}>Blind A/B test</span>
          <h3 className={s.title}>Browser or Vitro?</h3>
          <p className={s.sub}>
            Five real pairs captured on Android: Home Assistant in GeckoView vs. native Kotlin Vitro. Pick the native Android render.
          </p>
        </div>
        <div className={s.pips} aria-label="Progress">
          <span className={s.pipLabel}>
            {done ? `${finalScore}/${VITRO_BLIND_ROUNDS.length}` : `${index + 1}/${VITRO_BLIND_ROUNDS.length}`}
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
        </div>
      </div>

      {!done ? (
        <>
          <div className={s.roundHead}>
            <span className={s.roundName}>
              Round {index + 1}: {round.label}
            </span>
            <span className={s.roundPrompt}>
              {currentPick === null ? "Click whichever one is native Vitro" : "Revealed"}
            </span>
          </div>

          <div className={`${s.grid} ${round.wide ? s.gridWide : ""}`}>
            {(
              [
                { side: "left" as const, label: round.wide ? "Top (Option A)" : "Option A", data: left },
                { side: "right" as const, label: round.wide ? "Bottom (Option B)" : "Option B", data: right },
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
                  aria-label={`${label}: choose as Vitro`}
                >
                  <div className={s.imgFrame}>
                    {/* eslint-disable-next-line @next/next/no-img-element */}
                    <img src={data.src} alt={`${round.label}, ${label}`} loading="eager" />
                  </div>
                  <div className={s.choiceBar}>
                    <span>{label}</span>
                    {revealed ? (
                      <span className={data.isVitro ? s.badgeVitro : s.badgeWeb}>
                        {data.isVitro ? "Vitro (native Android)" : "Home Assistant (GeckoView)"}
                      </span>
                    ) : (
                      <span>Pick as Vitro</span>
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
                  {currentCorrect ? "Nice catch! You spotted native Vitro." : "Fooled you! That one was GeckoView."}
                </span>
                <span className={s.stat}>
                  {round.matchPct} pixels within ±8 · avg Δ {round.avgDelta}
                </span>
              </div>
              <p className={s.note}>{round.note}</p>

              {showDiff && (
                <div className={s.diffBox}>
                  {/* eslint-disable-next-line @next/next/no-img-element */}
                  <img src={round.diffSrc} alt={`10x amplified pixel diff for ${round.label}`} />
                  <span className={s.diffCap}>
                    10× amplified pixel diff between GeckoView and Vitro (proving they really are two different engines)
                  </span>
                </div>
              )}

              <div className={s.actions}>
                <button type="button" className={s.btnPrimary} onClick={handleNext}>
                  {index + 1 < VITRO_BLIND_ROUNDS.length ? "Next round →" : "See final score →"}
                </button>
                <button type="button" className={s.btnGhost} onClick={() => setShowDiff((v) => !v)}>
                  {showDiff ? "Hide 10× pixel diff" : "Show 10× pixel diff"}
                </button>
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
              {finalResults.map((ok) => (ok ? "🟩" : "🟥")).join("")}
            </span>
          </div>
          <p className={s.summaryVerdict}>{scoreVerdict(finalScore, VITRO_BLIND_ROUNDS.length)}</p>
          <div className={s.actions}>
            <button type="button" className={s.btnPrimary} onClick={handleCopy}>
              {copied ? "Copied result!" : "Copy result"}
            </button>
            <button type="button" className={s.btnGhost} onClick={handleReset}>
              Play again (reshuffle)
            </button>
          </div>
          <span className={s.footHint}>
            Every pair above came straight from our on-device Android parity CI run (real GeckoView vs. real Vitro).
          </span>
        </div>
      )}
    </section>
  );
}
