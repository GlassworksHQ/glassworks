'use client';
import { useContext, type CSSProperties, type ReactNode } from 'react';
import { NavContext } from './Nav';
import s from './Outcome.module.css';

const plate = 'M9 26 43 7q5-3 10 0l34 19q8 5 0 10L53 55q-5 3-10 0L9 36q-8-5 0-10Z';
const edge = 'M5 31v5q0 3 4 5l34 19q5 3 10 0l34-19q4-2 4-5v-5';

// The sparks follow the top plate's edges, leaving room for the heading on the right.
const sparks = [
  [-64, -14], [-45, -41], [-18, -50], [12, -54], [40, -41], [59, -17],
  [58, 18], [42, 44], [17, 60], [-17, 63], [-47, 41], [-65, 15],
] as const;

function Celebration() {
  return (
    <g className={s.celebration}>
      <path d={plate} className={s.echo} stroke="currentColor" />
      <path d={plate} className={s.echo} stroke="var(--sky)" />
      {sparks.map(([x, y], i) => (
        <path key={i} d="m48 26 1.3 3.7L53 31l-3.7 1.3L48 36l-1.3-3.7L43 31l3.7-1.3Z"
          className={s.spark} fill={i % 3 === 0 ? 'var(--sky)' : 'currentColor'}
          style={{ '--x': `${x}px`, '--y': `${y}px`, animationDelay: `${990 + (i % 4) * 32}ms` } as CSSProperties} />
      ))}
    </g>
  );
}

export function Outcome({ children, stopped = false, eyebrow }: { children: ReactNode; stopped?: boolean; eyebrow?: string }) {
  const { uplight, outcomeLabels } = useContext(NavContext);
  if (uplight) {
    const label = eyebrow ?? (stopped ? outcomeLabels?.stopped : outcomeLabels?.complete);
    return (
      <>
        {label && (
          <p className="u-eyebrow">
            <i className={stopped ? 'u-dot u-dot-bad' : 'u-dot'} aria-hidden="true" />
            {label}
          </p>
        )}
        <h2 id="h">{children}</h2>
      </>
    );
  }
  return (
    <div className={`outcome ${stopped ? 'stopped' : 'complete'}`}>
      <svg viewBox="0 0 96 88" width="96" height="88" fill="none" aria-hidden="true" className={stopped ? undefined : s.finish}>
        {!stopped && <Celebration />}
        {[22, 11, 0].map((y) => (
          <g key={y} transform={`translate(0 ${y})`}>
            <g className={s.layer} style={{ '--index': 2 - y / 11 } as CSSProperties}>
              <path d={edge} fill="currentColor" opacity={y ? '.22' : '.48'} />
              <path d={plate} stroke="currentColor" fill="var(--bg-2)" />
              {!stopped && <path d={plate} fill="url(#gw-lit)" className={s.glint} />}
            </g>
          </g>
        ))}
        <path className={s.symbol} pathLength="1" d={stopped ? 'M48 19v13m0 9v.5' : 'm32 30 12 8 20-15'} stroke="currentColor" strokeWidth="5" strokeLinecap="round" strokeLinejoin="round" />
      </svg>
      <h2 id="h">{children}</h2>
      {!stopped && <span className={s.trail} aria-hidden="true" />}
    </div>
  );
}
