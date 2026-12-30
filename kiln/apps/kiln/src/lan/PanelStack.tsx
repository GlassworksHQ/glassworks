import { markPlates } from '@glassworks/brand';
import type { CSSProperties } from 'react';

/**
 * How one plate of the panel's stack looks, as on the panel's own setup screen (StackView.Look): not set
 * yet (dashed), set (outlined), or lit (sky to violet, the top plate when setup is done).
 */
export type PlateLook = 'ghost' | 'outline' | 'lit';
export type Looks = readonly [PlateLook, PlateLook, PlateLook];

/** The plates' outline strength, top first (StackView's weights). */
const WEIGHT = [0.7, 0.45, 0.2];
/** The mark's three plates, top first. */
const PLATES = [...markPlates('full')].reverse();

/**
 * The panel beside (on a phone, above) the steps, standing on the one lamp, which shows how far along setup is
 * (`at` of 0 to 1) and is dark while the panel can't be reached. Its glass shows what the real one does then: the code,
 * then the stack filling step by step. It's no particular device: this page is in the shared app and can't know.
 */
export function PanelPicture({ looks, at, code, lost }: { looks: Looks; at: number; code: boolean; lost: boolean }) {
  return (
    <div className="stage" aria-hidden="true">
      <div className={`uplight-lamp${lost ? ' off' : ''}`} style={{ '--h': (0.4 + 0.6 * at).toFixed(2) } as CSSProperties} />
      <div className="panel">
        {code ? <span className="code">{[0, 1, 2, 3, 4, 5].map((i) => <i key={i} />)}</span> : <PanelStack looks={looks} width={92} />}
      </div>
    </div>
  );
}

/**
 * The Glassworks stack the panel's setup screen shows beside its steps (#63): the mark's plates, which set
 * one per step. Kiln's own page shows its furnace (../components/Stack.tsx) instead.
 */
export function PanelStack({ looks, width }: { looks: Looks; width: number }) {
  return (
    <svg className="stack" viewBox="4 6 112 108" width={width} aria-hidden="true">
      {[2, 1, 0].map((i) => (
        <path key={i} d={PLATES[i]!.d} className={`ps-${looks[i]}`} strokeOpacity={looks[i] === 'outline' ? WEIGHT[i] : undefined} />
      ))}
    </svg>
  );
}
