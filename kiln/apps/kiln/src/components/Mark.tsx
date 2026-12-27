import { kilnPlates, markPlates } from '@glassworks/brand';

/**
 * Kiln's mark: the Glassworks plates with the bottom one fired. Drawn from the brand's own geometry
 * (packages/brand/src/mark.ts, synced from glassworks.dev), like the site's <Mark variant="ember">.
 */
export function Mark({ width = 26, title }: { width?: number; title?: string }) {
  const a11y = title ? { role: 'img', 'aria-label': title } : { 'aria-hidden': true };
  return (
    <svg viewBox="0 0 120 120" width={width} {...a11y}>
      {kilnPlates(width < 40 ? 'small' : 'full').map((p, i) =>
        p.lit ? (
          <path key={i} d={p.d} fill="url(#gw-ember)" />
        ) : (
          <path key={i} d={p.d} fill="none" stroke="currentColor" strokeOpacity={p.opacity} strokeWidth={p.strokeWidth} strokeLinejoin="round" />
        ),
      )}
    </svg>
  );
}

/** Glassworks' own 3-plate mark with the top plate lit in sky-to-violet (panel preview, Android phone screen). */
export function GlassworksMark({ width = 52 }: { width?: number }) {
  return (
    <svg viewBox="0 0 120 120" width={width} aria-hidden="true">
      {markPlates(width < 40 ? 'small' : 'full').map((p, i) =>
        p.lit ? (
          <path key={i} d={p.d} fill="url(#gw-lit)" />
        ) : (
          <path key={i} d={p.d} fill="none" stroke="currentColor" strokeOpacity={p.opacity} strokeWidth={width > 56 ? 2.4 : p.strokeWidth} strokeLinejoin="round" />
        ),
      )}
    </svg>
  );
}

/** The brand's gradients, from the tokens. Render once, in the root layout. */
export function MarkDefs() {
  return (
    <svg aria-hidden="true" focusable="false" style={{ position: 'absolute', width: 0, height: 0, overflow: 'hidden' }}>
      <defs>
        <linearGradient id="gw-lit" x1="0" y1="0" x2="1" y2="1">
          <stop offset="0" style={{ stopColor: 'var(--sky)' }} />
          <stop offset="1" style={{ stopColor: 'var(--violet)' }} />
        </linearGradient>
        <linearGradient id="gw-ember" x1="0" y1="0" x2="1" y2="1">
          <stop offset="0" style={{ stopColor: 'var(--ember-a)' }} />
          <stop offset="1" style={{ stopColor: 'var(--ember-b)' }} />
        </linearGradient>
        <linearGradient id="gw-keep" x1="0" y1="0" x2="1" y2="1">
          <stop offset="0" style={{ stopColor: 'var(--s-fg)' }} />
          <stop offset="1" style={{ stopColor: 'color-mix(in srgb, var(--s-mu) 76%, var(--sky))' }} />
        </linearGradient>
        <filter id="gw-soft" x="-50%" y="-50%" width="200%" height="200%">
          <feGaussianBlur stdDeviation="10" />
        </filter>
      </defs>
    </svg>
  );
}
