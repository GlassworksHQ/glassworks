import Image from "next/image";
import Link from "next/link";
import { STORY_FRAME, timesText, timeText, type StoryFacts } from "@/lib/vitroPage";
import s from "./VitroStory.module.css";

// The light follows the actual bevels in the artwork. The unlit artwork is
// complete on its own, including with motion disabled.
function Glass() {
  return (
    <div className={s.glass} aria-hidden="true">
      <Image src="/vitro-glass.webp" width={1402} height={1122} alt="" unoptimized loading="eager" fetchPriority="high" />
      <svg viewBox="0 0 1402 1122" fill="none">
        <defs>
          <linearGradient id="vitro-ray">
            <stop stopColor="#b19bff" />
            <stop offset=".45" stopColor="#fff" />
            <stop offset="1" stopColor="#78faff" />
          </linearGradient>
        </defs>
        <g stroke="url(#vitro-ray)" strokeLinecap="round" strokeWidth="4">
          <path pathLength="1" d="M1402 56 1147 236"/>
          <path pathLength="1" d="M1147 236 1274 344 Q1329 393 1243 429 L564 662 Q487 692 435 643 L131 416"/>
          <path pathLength="1" d="M1258 560 Q1244 579 1206 595 L575 809 Q502 836 443 782 L182 595"/>
          <path pathLength="1" d="M1216 739 658 980 Q585 1013 524 964 L196 743"/>
        </g>
      </svg>
    </div>
  );
}

export function VitroStory({ facts }: { facts: StoryFacts }) {
  const { web, vitro, frame } = facts;
  // The browser compositor scrolls faster than the underlying page redraws.
  // The on-screen rate is estimated from the side-by-side recording.
  const browserFps = 23;
  const metrics = [
    [timesText(web.usableMs, vitro.usableMs), "faster to load", timeText(web.usableMs), timeText(vitro.usableMs)],
    [timesText(vitro.scrollFps, browserFps), "smoother scrolling", `~${browserFps} fps`, `${Math.round(vitro.scrollFps)} fps`],
    [`${Math.round((1 - vitro.ramMb / web.ramMb) * 100)}%`, "less idle memory", `${web.ramMb.toLocaleString("en-US")} MB`, `${vitro.ramMb} MB`],
  ];
  return (
    <section className={s.hero} aria-labelledby="vitro-title">
      <div className={s.intro}>
        <div className={s.copy}>
          <div className={s.brand}>
            <Image src="/brand/vitro.svg" alt="" width={42} height={42} />
            Vitro <a href="#try">Experimental in Labs ↓</a>
          </div>
          <h1 id="vitro-title">Your dashboard,<br />at native speed.</h1>
          <p>Vitro draws supported cards directly on your Android tablet or wall panel. Keep building your dashboard in Home Assistant, just as you do today.</p>
          <div className={s.actions}>
            <a href="#vitro-check">Check your dashboard <span aria-hidden="true">↓</span></a>
            <a href="#comparison">
              <svg aria-hidden="true" width="18" height="18" viewBox="0 0 18 18"><path d="M5 3 15 9 5 15Z" stroke="currentColor" strokeWidth="1.5" strokeLinejoin="round" fill="none" /></svg>
              Watch the comparison
            </a>
          </div>
        </div>
        <Glass />
      </div>
      <div className={s.proof}>
        <dl>
          {metrics.map(([gain, label, before, after]) => (
            <div key={label}>
              <dt><strong>{gain}</strong> {label}</dt>
              <dd><span className={s.srOnly}>Browser </span>{before} <span aria-hidden="true">→</span> <b><span className={s.srOnly}>Vitro </span>{after}</b></dd>
            </div>
          ))}
        </dl>
        <p>Browser vs. Vitro on the <Link href={`/frames/${STORY_FRAME}`}>{frame}</Link>. Load and scroll tests used 120 cards and four live cameras.</p>
      </div>
    </section>
  );
}
