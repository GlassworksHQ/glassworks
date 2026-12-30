// How often an install was tried, and where it stopped last, by frame. Only this open page knows it: nothing is stored,
// and a reload starts again. So it can't recognize anyone, and an install after a reload counts as a new one.
import type { InstallStep, Outcome } from '../../../../../gather/worker/public/install-stats.mjs';

export type TryRange = NonNullable<Outcome['try']>;

const tries = new Map<string, number>();

/**
 * The one place that knows the number of tries. `next`: another one begins, and this is which. `none`: it wasn't one
 * after all, the browser's list was closed. `over`: the install finished, the next one starts at the 1st again.
 */
export function tryOf(frame: string, what: 'next' | 'none' | 'over'): TryRange | undefined {
  const before = tries.get(frame) ?? 0;
  const now = what === 'next' ? before + 1 : what === 'none' ? before - 1 : 0;
  if (now > 0) tries.set(frame, now); else tries.delete(frame);
  if (what !== 'next') return undefined;
  return now === 1 ? 1 : now === 2 ? 2 : now <= 5 ? 3 : 4;
}

/** Opting out forgets them. */
export function forgetTries(): void { tries.clear(); stops.clear(); }

export interface Stop { reason: string; step?: InstallStep; try?: TryRange }

// For offering the private report after a second stop. Kept with sharing off too, as nothing of it is ever sent by itself.
const stops = new Map<string, { row: number; last: Stop }>();

export function noteStop(frame: string, last: Stop): void { stops.set(frame, { row: stopsInRow(frame) + 1, last }); }
export function noteFinish(frame: string): void { stops.delete(frame); }
/** How many tries of this frame stopped since the last finished install. */
export const stopsInRow = (frame: string): number => stops.get(frame)?.row ?? 0;
export const lastStop = (frame: string): Stop | undefined => stops.get(frame)?.last;
