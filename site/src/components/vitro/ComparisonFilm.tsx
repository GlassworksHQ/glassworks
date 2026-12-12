"use client";

import { useRef, useState } from "react";
import s from "./ComparisonFilm.module.css";

const scenes = [
  { title: "Scrolling", start: 0 },
  { title: "Cold start", start: 12 },
  { title: "Taps", start: 25 },
];

export function ComparisonFilm() {
  const film = useRef<HTMLVideoElement>(null);
  const [active, setActive] = useState(0);
  const [failed, setFailed] = useState(false);

  function playFrom(start: number) {
    const video = film.current;
    if (!video) return;
    video.currentTime = start;
    void video.play().catch(() => {
      // Native playback controls remain available if autoplay is blocked.
      if (video.error) setFailed(true);
    });
  }

  return (
    <div className={s.film}>
      <video
        ref={film}
        controls
        playsInline
        muted
        preload="metadata"
        width={1280}
        height={720}
        poster="/blog/vitro/vitro-blog-poster.webp"
        aria-label="Browser on the left and Vitro on the right, scrolling, restarting and opening light controls on the same Aqara S1 Plus"
        onTimeUpdate={(event) => {
          const time = event.currentTarget.currentTime;
          setActive(scenes.reduce((current, scene) => time >= scene.start ? scene.start : current, 0));
        }}
        onError={() => { setFailed(true); }}
        src="/blog/vitro/vitro-blog.mp4"
      />
      {failed ? (
        <a href="/blog/vitro/vitro-blog.mp4">Open the comparison video ↗</a>
      ) : (
        <div className={s.scenes} role="group" aria-label="Play from chapter">
          {scenes.map(({ title, start }) => (
            <button type="button" key={start} onClick={() => { playFrom(start); }} aria-current={active === start ? "true" : undefined}>
              <span>0:{String(start).padStart(2, "0")}</span> {title}
            </button>
          ))}
        </div>
      )}
    </div>
  );
}
