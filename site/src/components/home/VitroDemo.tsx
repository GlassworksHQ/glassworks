import Image from "next/image";
import { type CSSProperties, useEffect, useRef, useState } from "react";
import { useT } from "@/i18n/client";
import s from "./VitroDemo.module.css";

type Timing = { web: string; vitro: string; webMs: number; vitroMs: number };

function LoadRace({ benchmark, speed }: { benchmark: Timing; speed: number }) {
  const t = useT();
  const race = useRef<HTMLDivElement>(null);
  const [playing, setPlaying] = useState(false);
  useEffect(() => {
    const el = race.current;
    if (!el) return;
    if (typeof IntersectionObserver === "undefined") {
      const frame = requestAnimationFrame(() => { setPlaying(true); });
      return () => { cancelAnimationFrame(frame); };
    }
    const observer = new IntersectionObserver(([entry]) => {
      if (entry.intersectionRatio >= 0.75) {
        setPlaying(true);
        observer.disconnect();
      }
    }, { threshold: 0.75 });
    observer.observe(el);
    return () => { observer.disconnect(); };
  }, []);

  return (
    <div ref={race} className={s.compare} data-playing={playing || undefined} role="group" aria-label={t("home.demo.label", { speed })}>
      {[
        { name: t("home.demo.browser"), time: benchmark.web, ms: benchmark.webMs },
        { name: "Vitro", time: benchmark.vitro, ms: benchmark.vitroMs },
      ].map(({ name, time, ms }) => (
        <figure key={name} style={{ "--duration": `${ms / speed}ms` } as CSSProperties}>
          <figcaption>{name} <strong>{time}</strong></figcaption>
          <div className={s.screen}>
            <Image unoptimized src="/frames/aqara-s1-plus/render.webp" alt="" fill />
            <div className={s.loading} aria-hidden="true"><span /></div>
          </div>
        </figure>
      ))}
    </div>
  );
}

export function VitroDemo({ benchmark }: { benchmark: Timing }) {
  const t = useT();
  const [speed, setSpeed] = useState(1);
  const [replay, setReplay] = useState(0);
  return (
    <div className={s.demo}>
      <LoadRace key={`${replay}-${speed}`} benchmark={benchmark} speed={speed} />
      <div className={s.playback} role="group" aria-label={t("home.demo.controls")}>
        {[1, 10].map((rate) => (
          <button key={rate} type="button" aria-pressed={speed === rate} onClick={() => { setSpeed(rate); }}>
            {rate}×
          </button>
        ))}
        <button type="button" onClick={() => { setReplay(replay + 1); }}>↻ {t("home.demo.replay")}</button>
      </div>
    </div>
  );
}
