"use client";

import Link from "next/link";
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, useSyncExternalStore, type CSSProperties, type ReactNode } from "react";
import { DeviceModel, type FrameModel } from "@glassworks/frame-card";
import {
  BOXES,
  GUIDE_DEVICES,
  GUIDE_KEYS,
  NEUTRALS,
  PLACES,
  REGIONS,
  buildPositiveVerdict,
  deviceModelKey,
  evaluateAll,
  evaluateDevice,
  getJobOptions,
  hasShownPrice,
  isConcretePrice,
  marketInfo,
  neutralHintKind,
  nextStep,
  packCircles,
  parseGuideHash,
  resolveDone,
  serializeGuideHash,
  usesUsVariant,
  type AnswerKey,
  type ChoiceOption,
  type GuideAnswers,
  type GuideDevice,
  type GuideDeviceId,
  type PositiveEvaluation,
  type StepId,
} from "@/lib/buyingGuide";
import { useAt, useT } from "@/i18n/client";
import { ChoiceIcon, NeutralTabletArt } from "./Icons";
import s from "./finder.module.css";

export type FinderFrameAsset = {
  id: string;
  name: string;
  model: FrameModel;
  screen?: string;
};

type Props = {
  frames: Partial<Record<string, FinderFrameAsset>>;
  catalogContent: ReactNode;
  otherDevices: ReactNode;
};

function artClass(dev: GuideDevice): string {
  if (!dev.usesDeviceModel) return s.art;
  if (dev.modelAspect < 1) return `${s.art} ${s.artTall}`;
  if (dev.modelAspect <= 1.25) return `${s.art} ${s.artSquare}`;
  return `${s.art} ${s.artWide}`;
}

function DeviceArtwork({
  dev,
  frame,
  idSuffix,
  label,
}: {
  dev: GuideDevice;
  frame?: FinderFrameAsset;
  idSuffix: string;
  label: string;
}) {
  if (!dev.usesDeviceModel || !frame) {
    return (
      <div className={s.art}>
        <NeutralTabletArt />
      </div>
    );
  }
  return (
    <div className={artClass(dev)}>
      <DeviceModel
        id={`guide-${dev.id}-${idSuffix}`}
        model={frame.model}
        screen={frame.screen}
        aspect={dev.modelAspect}
        label={label}
      />
    </div>
  );
}

const GUIDE_HASH_EVENT = "glassworks-guide-hash";
const noopSubscribe = () => () => {};

function subscribeHash(cb: () => void) {
  window.addEventListener("popstate", cb);
  window.addEventListener("hashchange", cb);
  window.addEventListener(GUIDE_HASH_EVENT, cb);
  return () => {
    window.removeEventListener("popstate", cb);
    window.removeEventListener("hashchange", cb);
    window.removeEventListener(GUIDE_HASH_EVENT, cb);
  };
}

export function Finder({ frames, catalogContent, otherDevices }: Props) {
  const t = useT();
  const at = useAt();

  const mounted = useSyncExternalStore(
    noopSubscribe,
    () => true,
    () => false,
  );
  const hash = useSyncExternalStore(
    subscribeHash,
    () => window.location.hash,
    () => "",
  );
  const ans = useMemo(() => parseGuideHash(hash), [hash]);
  const [prevActiveIds, setPrevActiveIds] = useState<readonly GuideDeviceId[]>(() => GUIDE_DEVICES.map((d) => d.id));
  const [infoDevId, setInfoDevId] = useState<GuideDeviceId | null>(null);

  const wrapRef = useRef<HTMLDivElement>(null);
  const cloudRef = useRef<HTMLDivElement>(null);
  const doneRef = useRef<HTMLElement>(null);
  const lostRef = useRef<HTMLElement>(null);
  const headingRef = useRef<HTMLHeadingElement>(null);
  const catalogRef = useRef<HTMLDetailsElement>(null);
  const dialogRef = useRef<HTMLDialogElement>(null);
  const orbRefs = useRef<Map<GuideDeviceId, HTMLButtonElement>>(new Map());
  const lastInputWasKeyboardRef = useRef(false);
  const pendingFocusRef = useRef(false);

  const step: StepId = useMemo(() => nextStep(ans), [ans]);
  const evaluated = useMemo(() => evaluateAll(ans), [ans]);
  const doneSummary = useMemo(() => (step === "done" ? resolveDone(ans) : null), [ans, step]);

  const goneIds: GuideDeviceId[] = useMemo(() => {
    if (step === "done" && doneSummary) {
      const docked = new Set(doneSummary.cards.map((c) => c.dev.id));
      return GUIDE_DEVICES.filter((d) => !docked.has(d.id)).map((d) => d.id);
    }
    return evaluated.gone.map((d) => d.id);
  }, [step, doneSummary, evaluated.gone]);

  const dockedIds: GuideDeviceId[] = useMemo(
    () => (step === "done" && doneSummary ? doneSummary.cards.map((c) => c.dev.id) : []),
    [step, doneSummary],
  );

  const writeHash = useCallback((next: GuideAnswers, replace = false) => {
    const nextHash = serializeGuideHash(next);
    if (window.location.hash === nextHash) return;
    const url = nextHash || window.location.pathname + window.location.search;
    if (replace) window.history.replaceState(null, "", url);
    else window.history.pushState(null, "", url);
    window.dispatchEvent(new Event(GUIDE_HASH_EVENT));
  }, []);

  // Collapse the SSR no-JS catalog once client JS boots (the reader can re-open it anytime)
  useEffect(() => {
    if (catalogRef.current) catalogRef.current.open = false;
  }, []);

  const positionOrbs = useCallback(() => {
    const wrap = wrapRef.current;
    if (!wrap) return;
    const wrapRect = wrap.getBoundingClientRect();
    const isFinal = step === "done";

    if (!isFinal) {
      const cloud = cloudRef.current;
      if (cloud) {
        const cloudRect = cloud.getBoundingClientRect();
        const packed = packCircles(evaluated.active, cloudRect.width, cloudRect.height);
        for (const dev of evaluated.active) {
          const btn = orbRefs.current.get(dev.id);
          const pos = packed.get(dev.id);
          if (!btn || !pos) continue;
          const scale = (pos.r * 2) / 150;
          const x = cloudRect.left - wrapRect.left + pos.x - 75;
          const y = cloudRect.top - wrapRect.top + pos.y - 75;
          btn.style.transform = `translate3d(${x.toFixed(1)}px, ${y.toFixed(1)}px, 0) scale(${scale.toFixed(3)})`;
          btn.style.setProperty("--inv", (1 / Math.max(0.45, scale)).toFixed(2));
          btn.style.setProperty("--hit", Math.max(1, 44 / Math.max(1, pos.r * 2)).toFixed(3));
          btn.style.opacity = "1";
        }
      }
    } else if (doneRef.current) {
      for (const id of dockedIds) {
        const btn = orbRefs.current.get(id);
        const target = doneRef.current.querySelector<HTMLElement>(`[data-target-id="${id}"]`);
        if (!btn || !target) continue;
        const r = target.getBoundingClientRect();
        const scale = r.width / 150;
        const x = r.left - wrapRect.left + r.width / 2 - 75;
        const y = r.top - wrapRect.top + r.height / 2 - 75;
        btn.style.transform = `translate3d(${x.toFixed(1)}px, ${y.toFixed(1)}px, 0) scale(${scale.toFixed(3)})`;
        btn.style.setProperty("--hit", Math.max(1, 44 / Math.max(1, r.width)).toFixed(3));
        btn.style.opacity = "1";
      }
    }

    if (lostRef.current) {
      for (const id of goneIds) {
        const btn = orbRefs.current.get(id);
        const slot = lostRef.current.querySelector<HTMLElement>(`[data-slot-id="${id}"]`);
        if (!btn || !slot) continue;
        const r = slot.getBoundingClientRect();
        const scale = r.width / 150;
        const x = r.left - wrapRect.left + r.width / 2 - 75;
        const y = r.top - wrapRect.top + r.height / 2 - 75;
        btn.style.transform = `translate3d(${x.toFixed(1)}px, ${y.toFixed(1)}px, 0) scale(${scale.toFixed(3)})`;
        btn.style.setProperty("--inv", (1 / Math.max(0.24, scale)).toFixed(2));
        btn.style.setProperty("--hit", Math.max(1, 44 / Math.max(1, r.width)).toFixed(3));
        btn.style.opacity = "1";
      }
    }
  }, [step, evaluated.active, dockedIds, goneIds]);

  useLayoutEffect(() => {
    if (!mounted) return;
    positionOrbs();
    const raf = requestAnimationFrame(positionOrbs);
    if (pendingFocusRef.current) {
      pendingFocusRef.current = false;
      headingRef.current?.focus({ preventScroll: true });
    }
    return () => {
      cancelAnimationFrame(raf);
    };
  }, [mounted, positionOrbs]);

  useEffect(() => {
    if (!mounted) return;
    let raf = 0;
    const schedule = () => {
      cancelAnimationFrame(raf);
      raf = requestAnimationFrame(positionOrbs);
    };
    window.addEventListener("resize", schedule);
    const ro = typeof ResizeObserver !== "undefined" ? new ResizeObserver(schedule) : null;
    if (ro && wrapRef.current) ro.observe(wrapRef.current);
    const fonts = (document as { fonts?: FontFaceSet }).fonts;
    if (fonts) {
      void fonts.ready.then(schedule).catch(() => {});
    }
    return () => {
      cancelAnimationFrame(raf);
      window.removeEventListener("resize", schedule);
      ro?.disconnect();
    };
  }, [mounted, positionOrbs]);

  // Open/close native <dialog> when infoDevId changes
  useEffect(() => {
    const dlg = dialogRef.current;
    if (!dlg) return;
    if (infoDevId) {
      if (!dlg.open) {
        if (typeof dlg.showModal === "function") dlg.showModal();
        else dlg.setAttribute("open", "");
      }
    } else if (dlg.open) {
      dlg.close();
    }
  }, [infoDevId]);

  const choose = useCallback(
    (key: AnswerKey, value: string) => {
      setPrevActiveIds(evaluateAll(ans).active.map((d) => d.id));
      const next: GuideAnswers = {};
      for (const k of GUIDE_KEYS) {
        if (k === key) {
          (next as Record<string, string>)[k] = value;
          break;
        }
        const existing = ans[k];
        if (existing) (next as Record<string, string>)[k] = existing;
      }
      pendingFocusRef.current = true;
      writeHash(next);
    },
    [ans, writeHash],
  );

  const goBackTo = useCallback(
    (key: AnswerKey) => {
      setPrevActiveIds(evaluateAll(ans).active.map((d) => d.id));
      const next: GuideAnswers = {};
      for (const k of GUIDE_KEYS) {
        if (k === key) break;
        const existing = ans[k];
        if (existing) (next as Record<string, string>)[k] = existing;
      }
      pendingFocusRef.current = true;
      writeHash(next);
    },
    [ans, writeHash],
  );

  const resetAll = useCallback(() => {
    setPrevActiveIds(GUIDE_DEVICES.map((d) => d.id));
    pendingFocusRef.current = true;
    writeHash({});
  }, [writeHash]);

  const chipText = (key: AnswerKey, val: string): string => {
    if (key === "region") return t(`guide.region.${val}.label`);
    if (key === "place") return t(`guide.place.${val}.label`);
    if (key === "box") return t(`guide.box.${val}.label`);
    if (key === "neutral") return t(`guide.neutral.chip.${val}`);
    return t(`guide.job.chip.${val}`);
  };

  const cardBodyText = (dev: GuideDevice, ev: PositiveEvaluation): string => {
    const base = t(`guide.device.${dev.id}.${ev.cardTextKey}`);
    if (ev.extraTextKey) {
      return `${base} ${t(`guide.device.${dev.id}.${ev.extraTextKey}`)}`;
    }
    return base;
  };

  const deviceModelText = (dev: GuideDevice): string => {
    const modelKey = deviceModelKey(dev, ans);
    if (modelKey) return t(`guide.device.${dev.id}.models.${modelKey}`);
    return t(`guide.device.${dev.id}.models`);
  };

  const answeredKeys = GUIDE_KEYS.filter((k) => Boolean(ans[k]));

  // Build current step question metadata
  let stepHeading = "";
  let stepHint = "";
  let stepOptions: (ChoiceOption & { label: string; sub: string; badge?: string })[] = [];
  let tallOptions = false;

  if (step === "region") {
    stepHeading = t("guide.step.region.title");
    stepHint = t("guide.step.region.hint");
    stepOptions = REGIONS.map((o) => ({
      ...o,
      label: t(`guide.region.${o.id}.label`),
      sub: t(`guide.region.${o.id}.sub`),
    }));
  } else if (step === "place") {
    stepHeading = t("guide.step.place.title");
    tallOptions = true;
    stepOptions = PLACES.map((o) => ({
      ...o,
      label: t(`guide.place.${o.id}.label`),
      sub: t(`guide.place.${o.id}.sub`),
    }));
  } else if (step === "box") {
    stepHeading = t("guide.step.box.title");
    stepHint = t("guide.step.box.hint");
    const usual = REGIONS.find((x) => x.id === ans.region)?.usualBox;
    const sorted = [...BOXES].sort((a, b) => (a.id === usual ? -1 : b.id === usual ? 1 : 0));
    stepOptions = sorted.map((o) => ({
      ...o,
      label: t(`guide.box.${o.id}.label`),
      sub: t(`guide.box.${o.id}.sub`),
      badge: o.id === usual && usual !== "unsure" ? t("guide.step.box.common") : undefined,
    }));
  } else if (step === "neutral") {
    stepHeading = t("guide.step.neutral.title");
    stepHint = t(`guide.neutral.hint.${neutralHintKind(ans.region)}`);
    tallOptions = true;
    stepOptions = NEUTRALS.map((o) => ({
      ...o,
      label: t(`guide.neutral.${o.id}.label`),
      sub: "",
    }));
  } else if (step === "job") {
    stepHeading = t("guide.step.job.title");
    tallOptions = true;
    stepOptions = getJobOptions(ans, evaluated.active).map((o) => {
      const isTableCal = ans.place === "table" && o.id === "calendar";
      return {
        ...o,
        label: isTableCal ? t("guide.job.calendar.tableLabel") : t(`guide.job.${o.id}.label`),
        sub: o.hasSub ? (isTableCal ? t("guide.job.calendar.tableSub") : t(`guide.job.${o.id}.sub`)) : "",
      };
    });
  }

  // Live count / reason line next to the panels
  const reasonLine = (() => {
    if (!ans.region) {
      return { lead: "", tail: t("guide.count.start") };
    }
    if (evaluated.active.length === 0) {
      return { lead: t("guide.count.noneLead"), tail: t("guide.count.noneTail") };
    }
    if (evaluated.active.length === 1) {
      return { lead: t("guide.count.one"), tail: "" };
    }
    const prevSet = new Set(prevActiveIds);
    const newlyOut = evaluated.gone.filter((d) => prevSet.has(d.id));
    const whys: string[] = [
      ...new Set(
        newlyOut
          .map((d) => {
            const ev = evaluated.results.get(d.id);
            return ev && ev.status === "out" ? ev.shortWhyKey : "";
          })
          .filter((k): k is string => k.length > 0),
      ),
    ];
    const singleWhy = whys.length === 1 ? whys[0] : undefined;
    return {
      lead: t("guide.count.many", { count: evaluated.active.length }),
      tail: singleWhy ? t(`guide.why.${singleWhy}`) : "",
    };
  })();

  const liveAnnouncement =
    step === "done" && doneSummary
      ? `${t(`guide.done.${doneSummary.headingKey}.title`)}. ${doneSummary.cards
          .map((c) => `${t(`guide.device.${c.dev.id}.name`)}: ${t(`guide.verdict.${c.ev.labelKey}`)}`)
          .join(". ")}.`
      : `${stepHeading} ${[reasonLine.lead, reasonLine.tail].filter(Boolean).join(" ")}`;

  const infoDev = infoDevId ? GUIDE_DEVICES.find((d) => d.id === infoDevId) ?? null : null;
  const infoEval = useMemo(() => {
    if (!infoDev) return null;
    const isFallbackTable = step === "done" && evaluated.active.length === 0 && infoDev.id === "any-android-tablet";
    return isFallbackTable
      ? buildPositiveVerdict(infoDev, { region: ans.region, place: "table" })
      : evaluateDevice(infoDev, ans);
  }, [infoDev, step, evaluated.active.length, ans]);

  const verdictClass = (kind: PositiveEvaluation["verdictKind"]) =>
    kind === "ok" ? s.verdictOk : kind === "warn" ? s.verdictWarn : s.verdictCheck;

  const dockedSet = useMemo(() => new Set(dockedIds), [dockedIds]);
  const goneSet = useMemo(() => new Set(goneIds), [goneIds]);

  return (
    <div ref={wrapRef} className={s.wrap}>
      <div id="experience" hidden={!mounted}>
        <div className={s.topbar}>
          <nav aria-label={t("guide.nav.answers")} className={s.crumbs}>
            {answeredKeys.map((k) => {
              const val = ans[k];
              if (!val) return null;
              const label = chipText(k, val);
              return (
                <button
                  key={k}
                  type="button"
                  className={s.chip}
                  aria-label={t("guide.nav.change", { value: label })}
                  onClick={() => {
                    goBackTo(k);
                  }}
                >
                  <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                    <path d="M10 3.5L5.5 8 10 12.5" />
                  </svg>
                  <span>{label}</span>
                </button>
              );
            })}
          </nav>
          <button type="button" className={s.resetBtn} disabled={answeredKeys.length === 0} onClick={resetAll}>
            {t("guide.nav.reset")}
          </button>
        </div>

        <div className={`${s.play} ${step === "done" ? s.playFinal : ""}`} data-final={step === "done" ? "true" : "false"}>
          {step !== "done" ? (
            <>
              <section className={s.ask} data-step={step}>
                <h1 ref={headingRef} tabIndex={-1}>
                  {stepHeading}
                </h1>
                {stepHint ? <p className={s.hint}>{stepHint}</p> : <div className={s.spacer} />}
                <fieldset className={s.fieldset}>
                  <legend className={s.sr}>{stepHeading}</legend>
                  <div className={`${s.options} ${tallOptions ? s.optionsTall : ""}`} role="radiogroup" aria-label={stepHeading}>
                    {stepOptions.map((opt) => (
                      <label
                        key={`${step}-${opt.id}`}
                        onPointerDown={() => {
                          lastInputWasKeyboardRef.current = false;
                        }}
                      >
                        <input
                          type="radio"
                          name={`step-${step}`}
                          value={opt.id}
                          onClick={(e) => {
                            if (lastInputWasKeyboardRef.current && e.detail === 0) return;
                            choose(step, opt.id);
                          }}
                          onKeyDown={(e) => {
                            if (["ArrowUp", "ArrowDown", "ArrowLeft", "ArrowRight"].includes(e.key)) {
                              lastInputWasKeyboardRef.current = true;
                            } else if (e.key === "Enter" || e.key === " ") {
                              e.preventDefault();
                              lastInputWasKeyboardRef.current = true;
                              choose(step, opt.id);
                            }
                          }}
                        />
                        <ChoiceIcon name={opt.icon} />
                        <span>
                          {opt.label}
                          {opt.badge && <span className={s.usual}>{opt.badge}</span>}
                          {opt.sub && <small>{opt.sub}</small>}
                        </span>
                      </label>
                    ))}
                  </div>
                </fieldset>
              </section>

              <section className={s.sky} aria-label={t("guide.sky.label")}>
                <div ref={cloudRef} className={s.cloud} data-cloud="true" />
                <div className={s.count}>
                  {reasonLine.lead && <b>{reasonLine.lead}</b>}
                  {reasonLine.lead && reasonLine.tail ? " " : ""}
                  {reasonLine.tail}
                </div>
              </section>
            </>
          ) : (
            doneSummary && (
              <section ref={doneRef} className={s.done} data-done="true">
                <h1 ref={headingRef} tabIndex={-1}>
                  {t(`guide.done.${doneSummary.headingKey}.title`)}
                </h1>
                <p>{t(`guide.done.${doneSummary.headingKey}.intro`)}</p>

                <div
                  className={`${s.cards} ${
                    doneSummary.cards.length === 1 ? s.cardsOne : doneSummary.cards.length === 2 ? s.cardsTwo : ""
                  }`}
                >
                  {doneSummary.cards.map(({ dev, ev }, idx) => {
                    const isSurface = ans.place === "surface" && !doneSummary.isInwallFallback;
                    const devName = t(`guide.device.${dev.id}.name`);
                    const devSize = t(`guide.device.${dev.id}.size`);

                    if (dev.id === "any-android-tablet") {
                      return (
                        <article
                          key={dev.id}
                          className={`${s.card} ${s.cardTablet} ${idx === 0 ? s.cardBest : ""}`}
                          data-card-id={dev.id}
                        >
                          {idx === 0 && <div className={s.toptag}>{t("guide.card.pick")}</div>}
                          <div className={s.tabletLayout}>
                            <div className={s.tabletLead}>
                              <div className={s.headcard}>
                                <div className={s.target} data-target-id={dev.id} aria-hidden="true" />
                                <div>
                                  <h2>{devName}</h2>
                                  <small>{devSize}</small>
                                </div>
                              </div>
                              <div className={`${s.verdictPill} ${s.verdictOk}`}>{t(`guide.verdict.${ev.labelKey}`)}</div>
                              <p>{cardBodyText(dev, ev)}</p>
                            </div>
                            <div className={s.tabletList}>
                              <h3>{t("guide.card.tablet.needs")}</h3>
                              <ul className={s.checklist}>
                                <li>{t("guide.card.tablet.needAndroid")}</li>
                                <li>{t("guide.card.tablet.needRam")}</li>
                              </ul>
                            </div>
                            <div className={s.tabletList}>
                              <h3>{t("guide.card.tablet.buying")}</h3>
                              <ul className={s.checklist}>
                                <li>{t("guide.card.tablet.buyRam")}</li>
                                <li>{t("guide.card.tablet.buyAndroid")}</li>
                                <li>{t("guide.card.tablet.buySize")}</li>
                                <li>{isSurface ? t("guide.card.tablet.buyStandSurface") : t("guide.card.tablet.buyStandTable")}</li>
                              </ul>
                            </div>
                          </div>
                          <div className={s.factline}>
                            <span>{t("guide.price.anyRange")}</span>
                            <Link className={s.more} href={at("/frames/generic-android")}>
                              {t("guide.card.install")}
                            </Link>
                          </div>
                          <div className={s.bar}>
                            <button
                              type="button"
                              className={s.more}
                              onClick={() => {
                                setInfoDevId(dev.id);
                              }}
                            >
                              {t("guide.card.details")}
                            </button>
                          </div>
                        </article>
                      );
                    }

                    const m = marketInfo(dev, ans.region);
                    const showOurPick = idx === 0 && ev.clearFit;
                    const showDepth =
                      ans.place === "inwall" && !doneSummary.isInwallFallback && dev.hasDepthLine && !usesUsVariant(dev, ans);

                    return (
                      <article key={dev.id} className={`${s.card} ${showOurPick ? s.cardBest : ""}`} data-card-id={dev.id}>
                        {showOurPick && <div className={s.toptag}>{t("guide.card.pick")}</div>}
                        <div className={s.headcard}>
                          <div className={s.target} data-target-id={dev.id} aria-hidden="true" />
                          <div>
                            <h2>{devName}</h2>
                            <small>{devSize}</small>
                          </div>
                        </div>
                        <div className={`${s.verdictPill} ${verdictClass(ev.verdictKind)}`}>{t(`guide.verdict.${ev.labelKey}`)}</div>
                        <p>{cardBodyText(dev, ev)}</p>
                        {showDepth && <p className={s.fine}>{t(`guide.device.${dev.id}.depthLine`)}</p>}
                        <div className={s.factline}>
                          <span>{m.noteKey ? t(`guide.stock.${m.noteKey}`) : "\u00a0"}</span>
                          <b>{t(`guide.price.${m.priceKey}`)}</b>
                        </div>
                        <div className={s.bar}>
                          <button
                            type="button"
                            className={s.more}
                            onClick={() => {
                              setInfoDevId(dev.id);
                            }}
                          >
                            {t("guide.card.details")}
                          </button>
                          <Link className={s.more} href={at(`/frames/${dev.frameId}`)}>
                            {t("guide.card.setup")}
                          </Link>
                        </div>
                      </article>
                    );
                  })}
                </div>

                {(() => {
                  const showPrices = hasShownPrice(doneSummary.cards, ans.region);
                  const needsWiring = ans.place === "inwall" && !doneSummary.isInwallFallback;
                  if (!showPrices && !needsWiring) return null;
                  const footKind = showPrices ? (needsWiring ? "wiring" : "plain") : "wiringOnly";
                  return <p className={s.foot}>{t(`guide.foot.${footKind}`)}</p>;
                })()}
              </section>
            )
          )}
        </div>

        {goneIds.length > 0 && (
          <section ref={lostRef} className={s.lost} data-lost="true">
            <div className={s.lostTitle}>{t("guide.lost.title")}</div>
            <div className={s.trail}>
              {goneIds.map((id) => (
                <div key={id} className={s.slot} data-slot-id={id} aria-hidden="true" />
              ))}
            </div>
          </section>
        )}

        <div className={s.orbs} aria-label={t("guide.orbs.label")} role="group" data-orbs="true">
          {GUIDE_DEVICES.map((dev, idx) => {
            const devName = t(`guide.device.${dev.id}.name`);
            const devShort = t(`guide.device.${dev.id}.short`);
            const ev = evaluated.results.get(dev.id);
            const isGone = goneSet.has(dev.id);
            const isDocked = dockedSet.has(dev.id);
            const reasonText = ev && ev.status === "out" ? t(`guide.reason.${ev.reasonKey}`) : "";
            const ariaLabel = isGone
              ? t("guide.orbs.out", { name: devName, reason: reasonText })
              : t("guide.orbs.open", { name: devName });

            return (
              <button
                key={dev.id}
                ref={(el) => {
                  if (el) orbRefs.current.set(dev.id, el);
                  else orbRefs.current.delete(dev.id);
                }}
                type="button"
                className={`${s.orb} ${isGone ? s.orbGone : ""} ${isDocked ? s.orbDocked : ""}`}
                data-orb-id={dev.id}
                data-state={isGone ? "gone" : isDocked ? "docked" : "active"}
                aria-label={ariaLabel}
                style={{ "--tint": dev.tint, "--delay": `${-(idx * 0.65).toFixed(2)}s` } as CSSProperties}
                onClick={() => {
                  setInfoDevId(dev.id);
                }}
              >
                <div className={s.lens} aria-hidden="true">
                  <DeviceArtwork dev={dev} frame={frames[dev.frameId]} idSuffix="orb" label={devName} />
                </div>
                <span className={s.orbLabel}>{devShort}</span>
              </button>
            );
          })}
        </div>

        <div className={s.sr} role="status" aria-atomic="true">
          {liveAnnouncement}
        </div>
      </div>

      <details
        ref={catalogRef}
        className={s.fold}
        open
        onToggle={() => {
          requestAnimationFrame(positionOrbs);
        }}
      >
        <summary>{t("guide.catalog.summary")}</summary>
        {catalogContent}
      </details>

      {otherDevices}

      <dialog
        ref={dialogRef}
        className={s.dialog}
        aria-labelledby="guide-info-name"
        onClose={() => {
          setInfoDevId(null);
        }}
        onClick={(e) => {
          if (e.target === dialogRef.current) setInfoDevId(null);
        }}
      >
        {infoDev && infoEval && (
          <>
            <form method="dialog">
              <button type="submit" className={s.close} aria-label={t("guide.dialog.close")} autoFocus>
                ×
              </button>
            </form>
            <div className={s.inside}>
              <div className={s.portrait}>
                <div className={s.lens} style={{ "--tint": infoDev.tint } as CSSProperties} aria-hidden="true">
                  <DeviceArtwork
                    dev={infoDev}
                    frame={frames[infoDev.frameId]}
                    idSuffix="dialog"
                    label={t(`guide.device.${infoDev.id}.name`)}
                  />
                </div>
              </div>

              <h2 id="guide-info-name">{t(`guide.device.${infoDev.id}.name`)}</h2>
              <span className={s.modelno}>{t(`guide.device.${infoDev.id}.size`)}</span>

              <div style={{ marginTop: 12 }}>
                {infoEval.status === "out" ? (
                  <div className={s.reason}>
                    <b>{t("guide.lost.title")}</b>
                    {t(`guide.reason.${infoEval.reasonKey}`)}
                  </div>
                ) : (
                  <>
                    <div className={`${s.verdictPill} ${verdictClass(infoEval.verdictKind)}`}>
                      {t(`guide.verdict.${infoEval.labelKey}`)}
                    </div>
                    <p>{cardBodyText(infoDev, infoEval)}</p>
                  </>
                )}
              </div>

              {(() => {
                const m = marketInfo(infoDev, ans.region);
                return (
                  <div className={s.factline}>
                    <span>{m.noteKey ? t(`guide.stock.${m.noteKey}`) : t("guide.dialog.price")}</span>
                    <b>{t(`guide.price.${m.priceKey}`)}</b>
                  </div>
                );
              })()}

              <dl className={s.specsDl}>
                <div>
                  <dt>{t("guide.dialog.model")}</dt>
                  <dd>{deviceModelText(infoDev)}</dd>
                </div>
                <div>
                  <dt>{t("guide.dialog.box")}</dt>
                  <dd>{t(`guide.device.${infoDev.id}.box`)}</dd>
                </div>
                <div>
                  <dt>{t("guide.dialog.depth")}</dt>
                  <dd>{t(`guide.device.${infoDev.id}.depth`)}</dd>
                </div>
                <div>
                  <dt>{t("guide.dialog.power")}</dt>
                  <dd>{t(`guide.device.${infoDev.id}.power`)}</dd>
                </div>
                <div>
                  <dt>{t("guide.dialog.relays")}</dt>
                  <dd>{t(`guide.device.${infoDev.id}.relays`)}</dd>
                </div>
              </dl>

              <p className={s.dialogNote}>{t(`guide.device.${infoDev.id}.note`)}</p>

              <div className={s.bar}>
                <Link className={s.more} href={at(`/frames/${infoDev.frameId}`)}>
                  {infoDev.id === "any-android-tablet" ? t("guide.card.install") : t("guide.card.setup")}
                </Link>
              </div>

              {(() => {
                const showPrice = isConcretePrice(marketInfo(infoDev, ans.region).priceKey);
                const needsWiring = infoDev.placements.includes("inwall");
                if (!showPrice && !needsWiring) return null;
                const footKind = showPrice ? (needsWiring ? "wiring" : "plain") : "wiringOnly";
                return (
                  <p className={s.fine} style={{ marginTop: 10 }}>
                    {t(`guide.foot.${footKind}`)}
                  </p>
                );
              })()}
            </div>
          </>
        )}
      </dialog>
    </div>
  );
}
